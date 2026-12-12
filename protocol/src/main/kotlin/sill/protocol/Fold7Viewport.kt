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

/** Never send the observed frame back as a new viewport: a geometry change can
 * cause the host to retry a failed placement. Keep displaying the Mac's actual
 * stream and remember the latest phone layout for the next source instead.
 * All calls are serialized by Session.sourceLock. */
internal class Fold7Viewport {
    private var panel: Map<String, Any?>? = null
    private var sent: Map<String, Any?>? = null
    private var active: Source = Source.None
    private var window: WindowInfo? = null
    private var stream: Map<String, Any?>? = null
    private var switching = false
    var held = false
        private set

    fun layout(value: Map<String, Any?>, force: Boolean = false): Map<String, Any?>? {
        panel = value
        if (held || switching || (!force && sent == value)) return null
        if (value != sent) stream = null // old capture cannot validate a new request
        sent = value
        return value
    }

    fun picking() {
        switching = true
        stream = null
    }

    fun observed(list: WindowList): Map<String, Any?>? {
        if (list.active == Source.None) return null
        if (active != list.active) {
            if (!switching) stream = null
            held = false
        }
        active = list.active
        switching = false
        window = list.windows.firstOrNull { it.id == (active as? Source.Window)?.id }
        checkCapture()
        return panel?.let { layout(it) }
    }

    fun settings(state: Map<String, Any?>) {
        stream = state.obj("stream")?.takeIf { state.obj("settings")?.get("virtualDisplay") == true }
        if (!switching) checkCapture()
    }

    private fun checkCapture() {
        if (active !is Source.Window || held) return
        val capture = stream ?: return
        when (capture["onVirtualDisplay"]) {
            false -> held = true // already back on the physical display
            true -> {
                val w = window ?: return
                val target = sent ?: return
                val width = target.double("width") ?: return
                val height = target.double("height") ?: return
                val px = capture.double("width") ?: return
                val py = capture.double("height") ?: return
                if (w.width <= 0 || w.height <= 0) return
                // A pre-switch catalog can still show the original frame. Require
                // corroboration from the running Standard or Retina capture, and
                // tolerate small snaps to a terminal's character grid.
                val confirmed = (1..2).any { scale ->
                    kotlin.math.abs(px - w.width * scale) <= 2 &&
                        kotlin.math.abs(py - w.height * scale) <= 2
                }
                held = confirmed && (kotlin.math.abs(width - w.width) > maxOf(16.0, width * 0.03) ||
                    kotlin.math.abs(height - w.height) > maxOf(16.0, height * 0.03))
            }
        }
    }
}
