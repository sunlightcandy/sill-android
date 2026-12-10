package sill.android

import java.time.Instant
import java.util.concurrent.TimeUnit

/** Bounded, in-memory video counters. No file or logcat I/O on the video hot path. */
internal class VideoDiagnostics {
    @Volatile var enabled = false
        private set

    /** The off path avoids both the collector lock and building any event strings. */
    inline fun record(action: VideoDiagnostics.() -> Unit) {
        if (enabled) action()
    }

    @Synchronized fun setRecording(on: Boolean) {
        if (enabled == on) return
        enabled = on
        event(if (on) "logging_enabled" else "logging_disabled")
    }

    @Synchronized fun hasRecording(): Boolean = lines.isNotEmpty()

    private val lines = ArrayDeque<String>()
    private val started = System.nanoTime()
    private var lastSample = started
    private var lastReceive = 0L
    private var lastOutput = 0L
    private var received = 0
    private var keyframes = 0
    private var submitted = 0
    private var output = 0
    private var overflows = 0
    private var overflowDropped = 0
    private var waitingDropped = 0
    private var maxQueue = 0
    private var maxReceiveGapMs = 0L
    private var maxOutputGapMs = 0L
    private var maxCodecMs = 0L
    private var waitingSince: Long? = null

    @Synchronized fun startSession() {
        lastSample = System.nanoTime()
        lastReceive = 0
        lastOutput = 0
        waitingSince = null
        event("session_start")
    }

    @Synchronized fun received(keyframe: Boolean) {
        val now = System.nanoTime()
        if (lastReceive != 0L) {
            val gap = ms(now - lastReceive)
            if (gap >= 120 && maxReceiveGapMs < 120) event("receive_gap_ended gap_ms=$gap")
            maxReceiveGapMs = maxOf(maxReceiveGapMs, gap)
        }
        lastReceive = now
        received++
        if (keyframe) keyframes++
    }

    @Synchronized fun queued(depth: Int) {
        maxQueue = maxOf(maxQueue, depth)
    }

    @Synchronized fun submitted() {
        submitted++
    }

    @Synchronized fun output(ptsUs: Long) {
        val now = System.nanoTime()
        if (lastOutput != 0L) {
            val gap = ms(now - lastOutput)
            if (gap >= 120 && maxOutputGapMs < 120) event("codec_output_gap_ended gap_ms=$gap")
            maxOutputGapMs = maxOf(maxOutputGapMs, gap)
        }
        lastOutput = now
        output++
        val codecUs = android.os.SystemClock.elapsedRealtimeNanos() / 1000 - ptsUs
        if (ptsUs > 0 && codecUs >= 0) maxCodecMs = maxOf(maxCodecMs, codecUs / 1000)
    }

    @Synchronized fun overflow(depth: Int) {
        overflows++
        overflowDropped += depth + 1
        maxQueue = maxOf(maxQueue, depth)
        if (overflows == 1) event("queue_overflow depth=$depth dropped=${depth + 1}")
        waitForKeyframe("overflow")
    }

    @Synchronized fun waitForKeyframe(reason: String) {
        if (waitingSince != null) return
        waitingSince = System.nanoTime()
        event("keyframe_wait reason=$reason")
    }

    @Synchronized fun skipWhileWaiting() {
        waitingDropped++
    }

    @Synchronized fun submittedKeyframe() {
        val since = waitingSince ?: return
        waitingSince = null
        event("keyframe_submitted after_ms=${ms(System.nanoTime() - since)}")
    }

    @Synchronized fun sample(rttMs: Int = -1, rttMaxMs: Int = -1) {
        val now = System.nanoTime()
        val waitMs = waitingSince?.let { ms(now - it) } ?: -1
        val rxIdleMs = if (lastReceive == 0L) -1 else ms(now - lastReceive)
        val outIdleMs = if (lastOutput == 0L) -1 else ms(now - lastOutput)
        event("sample interval_ms=${ms(now - lastSample)} rx=$received rx_keys=$keyframes " +
            "codec_in=$submitted codec_out=$output queue_peak=$maxQueue overflows=$overflows " +
            "overflow_drops=$overflowDropped wait_drops=$waitingDropped key_wait_ms=$waitMs " +
            "rx_gap_max_ms=$maxReceiveGapMs out_gap_max_ms=$maxOutputGapMs " +
            "rx_idle_ms=$rxIdleMs out_idle_ms=$outIdleMs codec_max_ms=$maxCodecMs " +
            "rtt_ms=$rttMs rtt_max_ms=$rttMaxMs")
        lastSample = now
        received = 0
        keyframes = 0
        submitted = 0
        output = 0
        overflows = 0
        overflowDropped = 0
        waitingDropped = 0
        maxQueue = 0
        maxReceiveGapMs = 0
        maxOutputGapMs = 0
        maxCodecMs = 0
    }

    @Synchronized fun event(message: String) {
        if (lines.size == 800) lines.removeFirst()
        lines.addLast("${Instant.now()} +${ms(System.nanoTime() - started)}ms $message")
    }

    @Synchronized fun snapshot(): String =
        "Sill Android video diagnostics 1\nTimes: UTC and app-monotonic. -1 means unavailable.\n" +
            "codec_out counts decoded buffers submitted to the Surface, not presentation.\n" +
            lines.joinToString("\n", postfix = "\n")

    private fun ms(nanos: Long) = TimeUnit.NANOSECONDS.toMillis(nanos)
}
