package sill.protocol

/**
 * The iPhone client's Desktop fallback: a missing stream is not a closed window.
 * Keep the last watched window across empty lists and wait for a truly missing window
 * to stay absent. The session serializes state changes with source requests.
 */
internal class DesktopFallback {
    private var watchedWindow: Long? = null
    private var pendingPick: Source? = null
    val awaitingPick get() = pendingPick != null
    private var pickedAtMs = 0L
    private var launchedAtMs: Long? = null
    private var missingSinceMs: Long? = null
    private var lastAutoDesktopMs: Long? = null

    fun pick(source: Source, active: Source?, nowMs: Long): Boolean {
        val pending = pendingPick
        if (source != Source.None && launchedAtMs == null &&
            ((source == active && pending == null) ||
                (source == pending && nowMs - pickedAtMs < PICK_SETTLE_MS))) return false
        pendingPick = source
        pickedAtMs = nowMs
        watchedWindow = (source as? Source.Window)?.id
        launchedAtMs = null
        missingSinceMs = null
        return true
    }

    fun launch(nowMs: Long) {
        pendingPick = null
        launchedAtMs = nowMs
        missingSinceMs = null
    }

    fun observe(list: WindowList, nowMs: Long) {
        val active = list.active
        if (active != Source.None) {
            val pending = pendingPick
            if (pending != null && active != pending && nowMs - pickedAtMs < PICK_ACK_MS) return
            val currentWindow = (active as? Source.Window)?.id
            if (launchedAtMs != null && currentWindow != null && currentWindow != watchedWindow) launchedAtMs = null
            pendingPick = null
            watchedWindow = currentWindow
            missingSinceMs = null
            return
        }
        val watched = watchedWindow
        missingSinceMs = if (watched != null && list.windows.none { it.id == watched }) missingSinceMs ?: nowMs else null
    }

    fun desktopDue(list: WindowList, nowMs: Long, worstRttMs: Int): Boolean {
        if (list.active != Source.None || pendingPick == Source.None) return false
        if (lastAutoDesktopMs?.let { nowMs - it < DESKTOP_SPACING_MS } == true) return false
        if (launchedAtMs?.let { nowMs - it < DESKTOP_SPACING_MS } == true) return false
        if (pendingPick != null && nowMs - pickedAtMs < PICK_ACK_MS) return false
        if (watchedWindow != null) {
            val missingSince = missingSinceMs ?: return false
            if (nowMs - missingSince < PICK_SETTLE_MS + worstRttMs.coerceAtLeast(0)) return false
        }
        lastAutoDesktopMs = nowMs
        pendingPick = null
        watchedWindow = null
        missingSinceMs = null
        return true
    }

    private companion object {
        const val PICK_ACK_MS = 5_000L
        const val PICK_SETTLE_MS = 2_000L
        const val DESKTOP_SPACING_MS = 10_000L
    }
}
