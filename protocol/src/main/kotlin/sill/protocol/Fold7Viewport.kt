package sill.protocol

/** Main-thread state. Keep the negotiated panel request across Remote recovery,
 * even if Android reports a lower refresh rate while the reconnect UI is idle. */
class Fold7Rate {
    private var lastRequest: Int? = null
    private var away = false

    fun hostSettings(state: Map<String, Any?>) {
        away = state.obj("away")?.get("thisConnectionAway") as? Boolean ?: return
    }

    fun request(hz: Float, recoveries: Int): Int {
        val native = when {
            hz >= 110 -> 120
            hz >= 85 -> 90
            else -> 60
        }
        val fps = when {
            away -> lastRequest ?: native
            recoveries == 0 -> native
            recoveries == 1 -> 60
            else -> 30
        }
        lastRequest = fps
        return fps
    }
}

/** Only a real capture with an explicit placement failure counts. A window
 * taking a different size (including terminal grid rounding) is not an error.
 * Serialized by Session.sourceLock. */
internal class Fold7Viewport {
    private var sent: Map<String, Any?>? = null
    private var latest: Map<String, Any?>? = null
    private var active: Source = Source.None
    private var switching = false
    private val failed = mutableSetOf<Pair<Double, Double>>()
    private var fallback = false

    private fun size(v: Map<String, Any?>) = v.double("width") to v.double("height")

    fun layout(value: Map<String, Any?>, force: Boolean = false): Map<String, Any?>? {
        latest = value
        if (!force && (sent == value || switching || (fallback && size(value) in failed))) return null
        if (force) failed.clear()
        sent = value
        return value
    }

    fun picking() {
        switching = true
        failed.clear()
        fallback = false
    }

    fun observed(list: WindowList): Map<String, Any?>? {
        if (list.active == Source.None) return null
        if (!switching && active != list.active) {
            failed.clear()
            fallback = false
        }
        active = list.active
        switching = false
        return latest?.let { layout(it) }
    }

    fun settings(state: Map<String, Any?>) {
        if (!switching && active !is Source.Window) return
        val stream = state.obj("stream") ?: return
        if (stream["onVirtualDisplay"] == true) {
            fallback = false
            failed.clear()
            return
        }
        if (stream["onVirtualDisplay"] != false || state.obj("settings")?.get("virtualDisplay") != true) return
        // Sill 0.7.0 exposes the failure reason only in its status text. Unknown
        // hosts/messages fail open so rotation and manual Fit remain available.
        val note = state.str("virtualDisplayNote")?.replace('’', '\'') ?: return
        if (!note.endsWith("the window didn't move") && !note.endsWith("the app refused the move")) return
        val target = sent ?: return
        val width = target.double("width") ?: return
        val height = target.double("height") ?: return
        fallback = true
        failed.add(width to height)
    }
}
