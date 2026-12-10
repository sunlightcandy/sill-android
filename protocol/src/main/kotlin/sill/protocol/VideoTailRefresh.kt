package sill.protocol

/**
 * Once a burst of deltas goes quiet, ask the host for the current full picture. A final
 * update withheld upstream cannot be detected from the received frames alone. The response
 * is a keyframe, so it does not arm another refresh on a still picture.
 */
internal class VideoTailRefresh {
    private var lastDeltaMs: Long? = null

    @Synchronized fun received(keyframe: Boolean, nowMs: Long) {
        lastDeltaMs = if (keyframe) null else nowMs
    }

    @Synchronized fun refreshIfDue(nowMs: Long, request: () -> Boolean) {
        val last = lastDeltaMs ?: return
        if (nowMs - last >= QUIET_MS && request()) lastDeltaMs = null
    }

    private companion object {
        const val QUIET_MS = 1_000L
    }
}
