package sill.protocol

/** Bounds what can wait behind MediaCodec without blocking the TLS reader. */
internal class VideoInbox(
    private val onParameters: (ParameterSets) -> Unit,
    private val onFrame: (Message) -> Unit,
    private val onOverflow: (Int) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Object()
    private val frames = VideoQueue<Message>()
    private var latestParameters: ParameterSets? = null
    private var pendingParameters: ParameterSets? = null
    private var waitingForKeyframe = true
    private var droppedFrames = 0
    private var closed = false
    private val worker = Thread({
        try { drain() } catch (e: Exception) { onFailure(e) }
    }, "sill-video-handoff").apply { isDaemon = true }

    fun start() = worker.start()

    fun parameters(value: ParameterSets) = synchronized(lock) {
        if (closed || value.sameAs(latestParameters)) return@synchronized
        latestParameters = value
        pendingParameters = value
        frames.clear()
        waitingForKeyframe = true
        lock.notifyAll()
    }

    fun offer(frame: Message): Unit = synchronized(lock) {
        if (closed || (waitingForKeyframe && !frame.isKeyframe)) return
        val now = nowMs()
        if (frame.isKeyframe) {
            frames.clear()
            waitingForKeyframe = false
        } else if (frames.wouldOverflow(frame.payload.size, now)) {
            droppedFrames += frames.size + 1
            frames.clear()
            waitingForKeyframe = true
            lock.notifyAll()
            return
        }
        frames.add(frame, frame.payload.size, now)
        lock.notifyAll()
    }

    fun close() = synchronized(lock) {
        closed = true
        frames.clear()
        pendingParameters = null
        lock.notifyAll()
    }

    private fun drain() {
        while (true) {
            val (parameters, dropped, frame) = synchronized(lock) {
                while (!closed && pendingParameters == null && droppedFrames == 0 && frames.isEmpty()) lock.wait()
                if (closed) return
                val format = pendingParameters
                val lost = droppedFrames
                pendingParameters = null
                droppedFrames = 0
                Triple(format, lost, if (format == null && lost == 0) frames.removeFirst() else null)
            }
            parameters?.let(onParameters)
            if (dropped > 0) onOverflow(dropped)
            frame?.let(onFrame)
        }
    }
}

/** Relative arrival delay using a monotonic receiver clock and the least observed offset. */
internal class ReceiveLag {
    private var minimumOffsetMs = Double.POSITIVE_INFINITY
    private var highSinceMs: Long? = null

    fun observe(hostStamp: Double, arrivalMs: Long): Long? {
        if (!hostStamp.isFinite() || hostStamp <= 0) return null
        val offset = arrivalMs - hostStamp * 1000
        minimumOffsetMs = minOf(minimumOffsetMs, offset)
        val delay = (offset - minimumOffsetMs).toLong()
        if (delay < 1500) {
            highSinceMs = null
            return null
        }
        val since = highSinceMs ?: arrivalMs.also { highSinceMs = it }
        return delay.takeIf { arrivalMs - since >= 1200 }
    }
}
