package sill.protocol

import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Where a session goes and how it is trusted. */
data class Target(
    val host: String,
    val port: Int,
    /** The Mac's key to pin, or null for a door that lets any device in (Require pairing off). */
    val pin: ByteArray?,
    /** A plain TCP door (SillHost without --pairing): no TLS at all. */
    val plain: Boolean = false,
) {
    override fun equals(other: Any?) = other is Target && other.host == host && other.port == port &&
        other.plain == plain && (other.pin?.contentEquals(pin ?: ByteArray(0)) ?: (pin == null))
    override fun hashCode() = host.hashCode() * 31 + port
}

/** What a session tells its owner. Called on the session's reader thread unless noted. */
interface SessionListener {
    fun onConnected(session: Session) {}
    fun onWindowList(list: WindowList) {}
    /** Sent from the caller, reader or timer thread according to the request's origin. */
    fun onSourceRequested(source: Source, automatic: Boolean) {}
    fun onParameterSets(sets: ParameterSets) {}
    fun onFrame(payload: ByteArray, keyframe: Boolean, hostTimestamp: Double) {}
    fun onThumbnail(windowID: Long, jpeg: ByteArray) {}
    fun onAppIcon(bundleID: String, png: ByteArray) {}
    fun onAppList(apps: List<AppInfo>) {}
    fun onViewportEvent(message: String) {}
    fun onHostSettings(state: Map<String, Any?>) {}
    /** Once a second, on the session timer thread. */
    fun onVideoStats(rttMs: Int, rttMaxMs: Int) {}
    fun onReceivedFrame(keyframe: Boolean) {}
    fun onVideoInboxOverflow(dropped: Int) {}
    fun onAudio(message: StreamAudio, timestamp: Double) {}
    /** Once, at the end. [goodbye] when the Mac said why; [error] for anything else. */
    fun onEnded(goodbye: Goodbye?, error: Throwable?) {}
}

/**
 * One session with a Mac (ALPN sill/1, or a plain door): the hello first, then the viewport; the
 * Mac sends its window list and starts streaming once something is selected. Liveness is the
 * device's: a ping every 0.25 s, and no byte for max(6 s, 4 × the worst round trip) ends it.
 */
class Session(
    val target: Target,
    private val identity: DeviceIdentity,
    private val deviceName: String,
    private val appVersion: String,
    private val build: String,
    private val listener: SessionListener,
    private val initialSource: Source? = null,
    private val initialHostLaunchID: String? = null,
    private val audioCodecs: List<String> = emptyList(),
) {
    @Volatile var windowList: WindowList? = null
        private set
    @Volatile var rttMs: Int = -1
        private set
    /** The Mac's key this session saw (the pin, or the key an open door presented). */
    @Volatile var macFingerprint: ByteArray? = null
        private set

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "sill-writer").apply { isDaemon = true } }
    private val timers: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sill-timers").apply { isDaemon = true } }
    private val ended = AtomicBoolean(false)
    @Volatile private var lastReceived = System.nanoTime()
    @Volatile private var goodbye: Goodbye? = null
    @Volatile private var connectedAt = 0L
    private val panel = Fold7Viewport(listener::onViewportEvent)
    private val receiveLag = ReceiveLag()
    private val videoTail = VideoTailRefresh()
    private val keyframeRecovery = KeyframeRecovery()
    private val lastKeyframeRequestMs = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE / 2)
    private val video = VideoInbox(
        onParameters = { if (!ended.get()) listener.onParameterSets(it) },
        onFrame = { if (!ended.get()) listener.onFrame(it.payload, it.isKeyframe, it.timestamp) },
        onOverflow = { dropped ->
            listener.onVideoInboxOverflow(dropped)
        },
        onFailure = { end(null, it) },
    )

    // Once-a-second measurements, for the Mac's log and its menu (kind 12).
    private val statsLock = Any()
    private var framesThisSecond = 0
    private val frameAges = ArrayList<Int>()
    private val rtts = ArrayList<Int>()
    @Volatile private var worstRtt = 0
    @Volatile var lastFps = 0
        private set

    private val desktopFallback = DesktopFallback()
    private val sourceLock = Any()
    @Volatile var autoDesktop = true

    /** Dials and handshakes; blocks. Throws on failure (Tls.PinRefused among them). */
    fun connect() {
        val conn = if (target.plain) Tls.connectPlain(target.host, target.port)
                   else Tls.connect(target.host, target.port, identity, Tls.SESSION_ALPN, target.pin)
        macFingerprint = conn.macFingerprint
        connectedAt = System.nanoTime()
        socket = conn.socket
        out = conn.socket.getOutputStream()
        // The hello is the first message of every session connection.
        sendJson(Kind.HELLO, Payloads.hello(appVersion, build, deviceName, audioCodecs))
    }

    /** Starts the reader and the timers; call after [connect], with the first viewport. */
    fun start(viewport: Map<String, Any?>) {
        if (ended.get()) return          // refused or closed already (the hello's write can end it)
        synchronized(sourceLock) {
            panel.start(viewport)
            sendViewport(viewport)
        }
        lastReceived = System.nanoTime()
        video.start()
        Thread({ readLoop() }, "sill-reader").apply { isDaemon = true }.start()
        try {
            timers.scheduleAtFixedRate({ ping() }, 0, 250, TimeUnit.MILLISECONDS)
            timers.scheduleAtFixedRate({ stats() }, 1, 1, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return                       // it ended meanwhile; onEnded has said why
        }
        listener.onConnected(this)
    }

    // --- Sending ---

    fun send(kind: Int, payload: ByteArray = ByteArray(0)) {
        val bytes = Wire.encode(kind, payload)
        try {
            writer.execute {
                try {
                    out?.write(bytes)
                    out?.flush()
                } catch (e: IOException) {
                    end(null, e)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Ended.
        }
    }

    fun sendJson(kind: Int, value: Any?) = send(kind, Json.bytes(value))

    fun select(source: Source, viewport: Map<String, Any?>? = null) = synchronized(sourceLock) {
        if (ended.get()) return@synchronized
        if (!desktopFallback.pick(source, windowList?.active, sourceClockMs())) {
            viewport?.let { panel.layout(it)?.let(::sendViewport) }
            return@synchronized
        }
        requestSource(source, automatic = false, viewport = viewport)
    }

    private fun requestSource(source: Source, automatic: Boolean, viewport: Map<String, Any?>? = null) {
        panel.picking(source, sourceClockMs(), viewport)
        sendPick(source, automatic)
    }

    private fun sendPick(source: Source, automatic: Boolean) {
        sendJson(Kind.SELECT_SOURCE, source.toJson())
        listener.onSourceRequested(source, automatic)
    }

    fun input(event: Map<String, Any?>) = sendJson(Kind.INPUT, event)

    fun videoInterrupted() = keyframeRecovery.interrupted(System.nanoTime() / 1_000_000)

    fun videoRecovered() = keyframeRecovery.pictureBack(System.nanoTime() / 1_000_000)

    private fun requestKeyframe(): Boolean {
        if (ended.get() || target.plain) return false
        val now = System.nanoTime() / 1_000_000
        val last = lastKeyframeRequestMs.get()
        if (now - last < 2000 || !lastKeyframeRequestMs.compareAndSet(last, now)) return false
        send(Kind.KEYFRAME_REQUEST)
        return true
    }

    /** Layout can fire before start; start sends the measured viewport once. */
    fun viewport(v: Map<String, Any?>, force: Boolean = false) = synchronized(sourceLock) {
        if (ended.get()) return@synchronized
        val current = windowList?.active
        if (force && current is Source.Window && panel.needsRepick(v)) {
            panel.retryPick(v)
            sendPick(current, automatic = false)
        } else {
            panel.layout(v, force)?.let(::sendViewport)
        }
    }

    private fun sendViewport(v: Map<String, Any?>) {
        listener.onViewportEvent("viewport_sent width=${v["width"]} height=${v["height"]} fps=${v["fps"]}")
        sendJson(Kind.VIEWPORT, v)
    }

    fun launchApp(bundleID: String) = synchronized(sourceLock) {
        if (ended.get()) return@synchronized
        panel.cancelCorrection()
        desktopFallback.launch(sourceClockMs())
        sendJson(Kind.LAUNCH_APP, Payloads.launchApp(bundleID))
    }

    fun windowCommand(id: Long, action: String) = sendJson(Kind.WINDOW_COMMAND, Payloads.windowCommand(id, action))

    fun close() = end(null, null)

    val isEnded get() = ended.get()

    // --- Receiving ---

    private fun readLoop() {
        try {
            val s = socket ?: return
            val reader = MessageReader(s.getInputStream()) { lastReceived = System.nanoTime() }
            while (!ended.get()) {
                val m = reader.next() ?: break
                handle(m)
            }
            end(goodbye, if (goodbye == null && !ended.get()) IOException("The Mac closed the connection.") else null)
        } catch (e: Exception) {
            end(goodbye, if (goodbye != null) null else e)
        }
    }

    private fun handle(m: Message) {
        when (m.kind) {
            Kind.FRAME -> {
                synchronized(statsLock) {
                    framesThisSecond++
                    val age = ((Wire.now() - m.timestamp) * 1000).toInt()
                    if (age in 0..60_000) frameAges.add(age)
                }
                videoTail.received(m.isKeyframe, System.nanoTime() / 1_000_000)
                listener.onReceivedFrame(m.isKeyframe)
                val lag = receiveLag.observe(m.timestamp, System.nanoTime() / 1_000_000)
                if (lag != null) end(null, BackloggedVideo(lag)) else video.offer(m)
            }
            Kind.AUDIO -> if (audioCodecs.isNotEmpty()) {
                StreamAudio.parse(m.payload)?.let { listener.onAudio(it, m.timestamp) }
            }
            Kind.PARAMETER_SETS -> ParameterSets.decode(m.payload)?.let(video::parameters)
            Kind.WINDOW_LIST -> WindowList.parse(m.payload)?.let { onWindowList(it) }
            Kind.THUMBNAIL -> ImageBlob.thumbnail(m.payload)?.let { listener.onThumbnail(it.first, it.second) }
            Kind.APP_ICON -> ImageBlob.icon(m.payload)?.let { listener.onAppIcon(it.first, it.second) }
            Kind.APP_LIST -> (Json.parse(m.payload) as? List<*>)?.let { l ->
                listener.onAppList(l.mapNotNull { e ->
                    @Suppress("UNCHECKED_CAST") val a = e as? Map<String, Any?> ?: return@mapNotNull null
                    AppInfo(a.str("name") ?: return@mapNotNull null, a.str("bundleID") ?: return@mapNotNull null)
                })
            }
            Kind.PONG -> if (m.payload.size == 8) {
                val sent = ByteBuffer.wrap(m.payload).double
                val rtt = ((System.nanoTime() / 1e9 - sent) * 1000).toInt()
                if (rtt in 0..60_000) synchronized(statsLock) { rtts.add(rtt); rttMs = rtt }
            }
            Kind.HOST_SETTINGS -> Json.parseObject(m.payload)?.let {
                synchronized(sourceLock) { panel.settings(it)?.let(::sendViewport) }
                listener.onHostSettings(it)
            }
            Kind.GOODBYE -> goodbye = Goodbye.parse(m.payload) ?: Goodbye("unknown", null, null, false)
            else -> {} // tick, cursor shape, Mac info, menus, pointer and kinds this build does not know
        }
    }

    private fun onWindowList(list: WindowList) {
        synchronized(sourceLock) {
            val first = windowList == null
            windowList = list
            desktopFallback.observe(list, sourceClockMs())
            panel.observed(list.active)?.let(::sendViewport)
            panel.catalog(list)
            if (first && initialHostLaunchID != null && initialHostLaunchID == list.launchID
                && initialSource is Source.Window && list.windows.any { it.id == initialSource.id }) {
                select(initialSource)
            } else {
                considerDesktop()
            }
        }
        listener.onWindowList(list)
    }

    private fun sourceClockMs() = System.nanoTime() / 1_000_000

    private fun considerDesktop() = synchronized(sourceLock) {
        val list = windowList ?: return@synchronized
        if (ended.get()) return@synchronized
        panel.expire(sourceClockMs(), list.active)?.let(::sendViewport)
        panel.tick()?.let(::sendViewport)
        if (!ended.get() && autoDesktop && desktopFallback.desktopDue(list, sourceClockMs(), worstRtt)) {
            requestSource(Source.Desktop, automatic = true)
        }
    }

    // --- Timers ---

    private fun ping() {
        if (ended.get()) return
        val silentFor = (System.nanoTime() - lastReceived) / 1_000_000
        val limit = maxOf(6000L, 4L * worstRtt)
        if (silentFor > limit) {
            end(null, IOException("The Mac stopped answering."))
            return
        }
        if (!target.plain) {
            val now = System.nanoTime() / 1_000_000
            if (!keyframeRecovery.refreshIfDue(now, worstRtt, ::requestKeyframe)) {
                videoTail.refreshIfDue(now, ::requestKeyframe)
            }
        }
        considerDesktop()
        val b = ByteBuffer.allocate(8).putDouble(System.nanoTime() / 1e9).array()
        send(Kind.PING, b)
    }

    private fun stats() {
        if (ended.get()) return
        val fps: Int; val age: Int; val ageMax: Int; val rtt: Int; val rttMax: Int
        synchronized(statsLock) {
            fps = framesThisSecond
            framesThisSecond = 0
            age = median(frameAges); ageMax = frameAges.maxOrNull() ?: -1
            rtt = median(rtts); rttMax = rtts.maxOrNull() ?: -1
            if (rttMax > 0) worstRtt = rttMax
            frameAges.clear(); rtts.clear()
        }
        lastFps = fps
        listener.onVideoStats(rtt, rttMax)
        sendJson(Kind.CLIENT_STATS, Payloads.clientStats(fps, age, rtt, deviceName, ageMax, rttMax))
    }

    private fun median(l: List<Int>): Int = if (l.isEmpty()) -1 else l.sorted()[l.size / 2]

    private fun end(bye: Goodbye?, error: Throwable?) {
        if (!ended.compareAndSet(false, true)) return
        timers.shutdownNow()
        video.close()
        writer.shutdown()
        try { socket?.close() } catch (_: Exception) {}
        val said = bye ?: goodbye
        // In TLS 1.3 the device's handshake completes before the Mac has judged its key, so a Mac
        // that no longer trusts this device answers the first read with an alert. A pinned session
        // that dies that way before its first window list was refused, not lost: never redial it.
        // On the device's side that is a TLS alert, or a broken pipe or reset on the hello's write.
        val early = (System.nanoTime() - connectedAt) < 3_000_000_000L
        val refused = said == null && windowList == null && target.pin != null && !target.plain &&
            (error is javax.net.ssl.SSLException || (early && error is IOException))
        listener.onEnded(said, if (said != null) null else if (refused) Refused(error) else error)
    }

    /** The Mac refused this device's key (removed, or it was set up again): pair again. */
    class BackloggedVideo(val lagMs: Long) : IOException("Video transport fell behind by ${lagMs}ms")

    class Refused(cause: Throwable) : IOException("The Mac refused this device's key.", cause)
}
