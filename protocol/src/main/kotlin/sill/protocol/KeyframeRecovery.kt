package sill.protocol

/** Sill's iPhone KeyframeRecovery policy, driven by Android's decoder and session clock. */
internal class KeyframeRecovery {
    private var waiting = false
    private var asked = false
    private var repeats = 0
    private var lastAskMs: Long? = null
    private var backAtMs: Long? = null

    @Synchronized fun interrupted(nowMs: Long) {
        if (waiting) return
        waiting = true
        asked = false
        val back = backAtMs
        repeats = if (back != null && nowMs - back in 0 until 10_000L) minOf(4, repeats + 1) else 0
    }

    @Synchronized fun pictureBack(nowMs: Long) {
        if (!waiting) return
        waiting = false
        backAtMs = nowMs
    }

    @Synchronized fun refreshIfDue(nowMs: Long, worstRttMs: Int, request: () -> Boolean): Boolean {
        if (!waiting) return false
        val last = lastAskMs
        if (last != null) {
            if (asked) {
                if (nowMs - last < maxOf(4_000L, 4L * worstRttMs)) return true
                asked = false
                repeats = minOf(4, repeats + 1)
            }
            if (nowMs - last < (2_000L shl repeats)) return true
        }
        if (request()) {
            asked = true
            lastAskMs = nowMs
        }
        return true
    }
}
