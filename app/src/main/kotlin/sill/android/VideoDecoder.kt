package sill.android

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import sill.protocol.Hevc
import sill.protocol.ParameterSets
import java.nio.ByteBuffer

/**
 * Decodes the Mac's HEVC stream onto a Surface with MediaCodec, as fast as it arrives: no
 * B-frames, no reordering, each decoded frame rendered at once (latency beats smoothness).
 *
 * The session's reader thread only hands frames over ([onFrame] never waits), so a decoder that
 * falls behind never stops the phone reading (the Mac drops a device that stops reading for 4 s).
 * A feeder thread puts them into the codec. When frames pile up, the deltas are dropped and the
 * decoder asks for a fresh keyframe, even if the host picture is no longer changing.
 * The last keyframe is kept, so a decoder made later (the Surface came late) starts from it.
 */
internal class VideoDecoder(
    private val diagnostics: VideoDiagnostics,
    private val onNeedsKeyframe: () -> Unit,
    private val onPictureBack: () -> Unit,
    private val onVideoSize: (width: Int, height: Int) -> Unit,
) {
    private class Frame(val data: ByteArray, val keyframe: Boolean, val ptsUs: Long)

    private val lock = Object()
    private var surface: Surface? = null
    private var sets: ParameterSets? = null
    private var size: Hevc.Size? = null
    private var codec: MediaCodec? = null
    private var generation = 0
    private val queue = ArrayDeque<Frame>()
    private var lastKeyframe: Frame? = null
    private var needKeyframe = true
    private var pictureInterrupted = false
    private var recoveryKeyframeUs: Long? = null
    private var queueRevision = 0
    private var keyframeInFlight = false
    private var lastQueuedUs = 0L
    private var lastOutputUs = 0L
    private var pendingSinceUs: Long? = null
    @Volatile var decoderName: String? = null
        private set
    @Volatile var droppedFrames = 0
        private set

    fun setSurface(s: Surface?): Unit = synchronized(lock) {
        if (s === surface) return
        surface = s
        diagnostics.record { event("surface present=${s != null}") }
        release()
        if (s != null) configure()
    }

    fun onParameterSets(new: ParameterSets): Unit = synchronized(lock) {
        if (new.sameAs(sets)) return
        diagnostics.record { event("codec_parameters_changed") }
        sets = new
        lastKeyframe = null
        size = new.sps()?.let { Hevc.spsSize(it) }
        size?.let { onVideoSize(it.width, it.height) }
        release()
        configure()
    }

    /** From the reader thread; never blocks on the codec. */
    fun onFrame(payload: ByteArray, keyframe: Boolean) {
        val s = synchronized(lock) { sets } ?: return
        val data = Hevc.toAnnexB(payload, s.nalLength)
        synchronized(lock) {
            if (sets !== s) return
            if (data == null) {
                interruptPicture("invalid_frame")
                return
            }
            val f = Frame(data, keyframe, maxOf(nowUs(), lastQueuedUs + 1))
            if (keyframe) {
                lastKeyframe = f
                queue.clear()          // a keyframe makes everything before it moot
            } else if (needKeyframe && !keyframeInFlight && queue.none { it.keyframe }) {
                diagnostics.record { skipWhileWaiting() }
                return
            } else if (queue.size >= MAX_QUEUED) {
                diagnostics.record { overflow(queue.size) }
                droppedFrames += queue.size + 1
                interruptPicture("decoder_overflow")
                return
            }
            if (codec == null) return  // kept as lastKeyframe for when the codec exists
            enqueue(f)
        }
    }

    fun onFramesLost() = synchronized(lock) { interruptPicture("handoff_overflow") }

    private fun enqueue(frame: Frame) {
        queue.addLast(frame)
        lastQueuedUs = frame.ptsUs
        if (pendingSinceUs == null) pendingSinceUs = nowUs()
        diagnostics.record { queued(queue.size) }
        lock.notifyAll()
    }

    private fun interruptPicture(reason: String) {
        queue.clear()
        queueRevision++
        keyframeInFlight = false
        pendingSinceUs = null
        needKeyframe = true
        recoveryKeyframeUs = null
        lastKeyframe = null
        if (!pictureInterrupted) {
            pictureInterrupted = true
            diagnostics.record { waitForKeyframe(reason) }
            onNeedsKeyframe()
        }
    }

    private fun watchOutput(gen: Int) = synchronized(lock) {
        val since = pendingSinceUs ?: return@synchronized
        if (generation == gen && nowUs() - since >= OUTPUT_TIMEOUT_US) {
            interruptPicture("output_timeout")
        }
    }

    private fun outputProgress(gen: Int, ptsUs: Long) = synchronized(lock) {
        if (generation != gen || ptsUs <= lastOutputUs) return@synchronized
        val now = nowUs()
        lastOutputUs = ptsUs
        if (pendingSinceUs != null) pendingSinceUs = if (ptsUs >= lastQueuedUs) null else now
        val recoveryPts = recoveryKeyframeUs
        if (recoveryPts != null && ptsUs >= recoveryPts) {
            recoveryKeyframeUs = null
            pictureInterrupted = false
            onPictureBack()
        }
    }

    fun shutdown() = synchronized(lock) {
        surface = null
        release()
        sets = null
        lastKeyframe = null
        pictureInterrupted = false
    }

    private fun configure() {
        val s = surface ?: return
        val p = sets ?: return
        val w = size?.codedWidth ?: 1920
        val h = size?.codedHeight ?: 1080
        for (name in candidates(w, h)) {
            try {
                val c = MediaCodec.createByCodecName(name)
                val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, w, h)
                f.setByteBuffer("csd-0", ByteBuffer.wrap(p.annexB()))
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(w * h, 2 * 1024 * 1024))
                f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                // Vendor switches for the same thing on older Qualcomm and Exynos decoders.
                f.setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                f.setInteger("vendor.rtc-ext-dec-low-latency.enable", 1)
                c.configure(f, s, null, 0)
                c.start()
                codec = c
                decoderName = name
                needKeyframe = true
                queue.clear()
                val cached = lastKeyframe
                if (cached == null) pendingSinceUs = nowUs() else enqueue(cached.copyForCodec())
                generation++
                diagnostics.record { event("codec_started name=$name width=$w height=$h") }
                diagnostics.record { waitForKeyframe("codec_start") }
                startThreads(c, generation)
                Log.i(TAG, "decoder $name for ${w}x$h")
                return
            } catch (e: Exception) {
                diagnostics.record { event("codec_config_error name=$name type=${e.javaClass.simpleName}") }
                Log.w(TAG, "decoder $name refused ${w}x$h: $e")
            }
        }
        Log.e(TAG, "no HEVC decoder takes ${w}x$h")
    }

    /** HEVC decoders, hardware first, those that say they take the size before the rest. */
    private fun candidates(w: Int, h: Int): List<String> {
        val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
        }
        fun fits(info: MediaCodecInfo) = try {
            info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).videoCapabilities.isSizeSupported(w, h)
        } catch (_: Exception) { false }
        return all.sortedWith(compareByDescending<MediaCodecInfo> { fits(it) }.thenByDescending { it.isHardwareAccelerated })
            .map { it.name }
    }

    private fun alive(gen: Int) = synchronized(lock) { generation == gen && codec != null }

    private fun startThreads(c: MediaCodec, gen: Int) {
        // The feeder: frames from the queue into the codec, in order, waiting as long as it takes.
        Thread({
            while (true) {
                val (f, revision) = synchronized(lock) {
                    while (generation == gen && codec != null && queue.isEmpty()) lock.wait()
                    if (generation != gen || codec == null) null else {
                        val frame = queue.removeFirst()
                        keyframeInFlight = frame.keyframe
                        frame to queueRevision
                    }
                } ?: break
                try {
                    var index = -1
                    while (index < 0 && alive(gen)) index = c.dequeueInputBuffer(20_000)
                    if (index < 0) break
                    val buf = c.getInputBuffer(index)
                    val usable = buf != null && f.data.size <= buf.capacity()
                    if (usable) {
                        checkNotNull(buf).clear()
                        buf.put(f.data)
                    }
                    synchronized(lock) {
                        if (generation != gen) return@synchronized
                        if (revision != queueRevision || (needKeyframe && !f.keyframe)) {
                            c.queueInputBuffer(index, 0, 0, 0, 0)
                            return@synchronized
                        }
                        keyframeInFlight = false
                        if (!usable) {
                            c.queueInputBuffer(index, 0, 0, 0, 0)
                            interruptPicture("unusable_input_buffer")
                            return@synchronized
                        }
                        c.queueInputBuffer(index, 0, f.data.size, f.ptsUs,
                            if (f.keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        needKeyframe = false
                        if (f.keyframe && pictureInterrupted && recoveryKeyframeUs == null) {
                            recoveryKeyframeUs = f.ptsUs
                        }
                        diagnostics.record { submitted() }
                        if (f.keyframe) diagnostics.record { submittedKeyframe() }
                    }
                } catch (e: Exception) {
                    if (!alive(gen)) break
                    diagnostics.record { event("codec_input_error type=${e.javaClass.simpleName}") }
                    Log.w(TAG, "decode: $e")
                    synchronized(lock) { if (generation == gen) interruptPicture("codec_input_error") }
                }
            }
        }, "sill-decoder-in").apply { isDaemon = true }.start()

        // The drain: each decoded frame rendered at once.
        Thread({
            val info = MediaCodec.BufferInfo()
            while (alive(gen)) {
                try {
                    val i = c.dequeueOutputBuffer(info, 10_000)
                    when {
                        i >= 0 -> {
                            val pts = info.presentationTimeUs
                            val hasPicture = pts > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                            c.releaseOutputBuffer(i, hasPicture)
                            if (hasPicture) {
                                outputProgress(gen, pts)
                                diagnostics.record { output(pts) }
                            }
                        }
                        i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = c.outputFormat
                            val cw = cropWidth(f); val ch = cropHeight(f)
                            if (cw > 0 && ch > 0) onVideoSize(cw, ch)
                        }
                    }
                } catch (_: Exception) {
                    if (!alive(gen)) break
                    synchronized(lock) { if (generation == gen) interruptPicture("codec_output_error") }
                    Thread.sleep(5)
                }
                watchOutput(gen)
            }
        }, "sill-decoder-out").apply { isDaemon = true }.start()
    }

    private fun cropWidth(f: MediaFormat): Int =
        if (f.containsKey("crop-right") && f.containsKey("crop-left")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1
        else if (f.containsKey(MediaFormat.KEY_WIDTH)) f.getInteger(MediaFormat.KEY_WIDTH) else 0

    private fun cropHeight(f: MediaFormat): Int =
        if (f.containsKey("crop-bottom") && f.containsKey("crop-top")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1
        else if (f.containsKey(MediaFormat.KEY_HEIGHT)) f.getInteger(MediaFormat.KEY_HEIGHT) else 0

    /** Called with [lock] held. The threads see the generation change and stop before release. */
    private fun release() {
        val c = codec ?: return
        diagnostics.record { event("codec_released") }
        codec = null
        generation++
        queue.clear()
        lock.notifyAll()
        needKeyframe = true
        keyframeInFlight = false
        recoveryKeyframeUs = null
        pendingSinceUs = null
        // MediaCodec calls from the threads that are still inside one fail with
        // IllegalStateException, which they treat as the end.
        try { c.stop() } catch (_: Exception) {}
        try { c.release() } catch (_: Exception) {}
    }

    private fun nowUs() = SystemClock.elapsedRealtimeNanos() / 1_000

    // An old cached frame needs a fresh timestamp after a Surface/codec recreation.
    private fun Frame.copyForCodec() = Frame(data, keyframe, maxOf(nowUs(), lastQueuedUs + 1))

    companion object {
        private const val TAG = "SillDecoder"
        private const val OUTPUT_TIMEOUT_US = 500_000L
        /** Frames waiting for the codec before the deltas are given up (about 50 ms at 60 fps). */
        private const val MAX_QUEUED = 3
    }
}
