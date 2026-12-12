package sill.protocol

import kotlin.math.abs

/** Per connection, serialized with selection and wire sends by Session.sourceLock. */
internal class Fold7Viewport(
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var sent: Map<String, Any?>? = null
    private var latest: Map<String, Any?>? = null
    private var active: Source = Source.None
    private var held = false
    private var pending: Source? = null
    private var deadline = 0L
    private var pendingFailure = false
    private var lastReport: Report? = null
    private var correction: WindowCorrection? = null
    // HOST_SETTINGS carries no ID. A pick invalidates the previous stream's Fit permission.
    private var virtualWindow: Source.Window? = null

    fun cancelCorrection() {
        correction = null
        virtualWindow = null
    }

    private fun begin(source: Source, value: Map<String, Any?>?) {
        correction = if (source is Source.Window && value?.double("width") != null &&
            value.double("height") != null && value["scale"] == null)
            WindowCorrection(source, value, clock(), log) else null
    }

    fun catalog(list: WindowList) {
        val check = correction ?: return
        if (list.active != check.window) {
            virtualWindow = null
            if (pending == null) cancelCorrection() else begin(check.window, latest)
            return
        }
        check.catalog(list.windows.firstOrNull { it.id == check.window.id }, clock())
    }

    fun tick(): Map<String, Any?>? {
        val check = correction ?: return null
        if (pending != null || active != check.window || held) return null
        val next = check.tick(clock())
        if (check.done) correction = null
        // Only the wire size changes. Keep latest at the real panel for Fit and switches.
        if (next != null) sent = next
        return next
    }

    // Host settings have no window ID. Ignore unrelated settings updates repeating
    // the old stream, and stage fresh reports until the requested source is active.
    private data class Report(val stream: Map<String, Any?>?, val enabled: Boolean?, val note: String?)

    fun start(value: Map<String, Any?>) {
        latest = value
        sent = value
    }

    fun picking(source: Source, now: Long, panel: Map<String, Any?>? = null) {
        if (panel != null) latest = panel
        virtualWindow = null
        begin(source, latest)
        pending = source
        pendingFailure = false
        deadline = now + 5_000
    }

    fun settings(state: Map<String, Any?>): Map<String, Any?>? {
        val report = Report(state.obj("stream"), state.obj("settings")?.get("virtualDisplay") as? Boolean,
            state.str("virtualDisplayNote")?.replace('’', '\''))
        if (report == lastReport) return null
        lastReport = report
        val virtual = report.stream?.get("onVirtualDisplay")
        val failure = report.enabled == true && virtual == false &&
            (report.note?.endsWith("the window didn't move") == true ||
                report.note?.endsWith("the app refused the move") == true)
        // The host clears its last failure before publishing the new stream.
        // That intermediate snapshot can still describe the old real window.
        if (virtual == true && report.enabled == true && report.note == null) {
            virtualWindow = (pending ?: active) as? Source.Window
            correction?.stream(report.stream, clock())
        } else {
            virtualWindow = null
            if (failure || report.enabled != true || correction?.hasStream == true) cancelCorrection()
        }
        if (pending != null) {
            pendingFailure = failure
        } else if (active is Source.Window && (virtual != null || report.enabled == false)) {
            val resumed = held && virtual == true
            protect(failure || (held && virtual == false && report.enabled == true && report.note == null))
            if (resumed) return latest?.let { layout(it) }
        }
        return null
    }

    private fun protect(value: Boolean) {
        if (held != value) log("placement_hold=$value source=$active")
        held = value
    }

    fun observed(source: Source): Map<String, Any?>? {
        if (source == Source.None) return null
        if (pending != null && pending != source) {
            // An older selection completed. Its report cannot describe the next pick.
            pendingFailure = false
            return null
        }
        if (pending == null && source == active) return null
        if (pending == null) cancelCorrection() else correction?.selected(clock())
        active = source
        protect(source is Source.Window && pendingFailure)
        pending = null
        pendingFailure = false
        return latest?.let { layout(it) }
    }

    fun expire(now: Long, current: Source): Map<String, Any?>? {
        if (pending == null || now < deadline) return null
        cancelCorrection()
        pending = null
        pendingFailure = false
        return if (current == active || current == Source.None) latest?.let { layout(it) }
            else observed(current)
    }

    /** Match the host's panelChanged comparison. An identical viewport cannot
     * retry a failed placement, so Fit needs a single explicit pick instead. */
    fun needsRepick(value: Map<String, Any?>): Boolean {
        val old = sent ?: return false
        return held && pending == null && listOf("width", "height").all {
            abs((old.double(it) ?: return false) - (value.double(it) ?: return false)) <= 2
        }
    }

    fun retryPick(value: Map<String, Any?>) {
        latest = value
        begin(active, value)
    }

    fun layout(value: Map<String, Any?>, force: Boolean = false): Map<String, Any?>? {
        if (!force && latest == value && correction?.inTransition == true) return null
        latest = value
        if (sent == null) return null
        if (pending != null || (held && !force)) {
            if (sent != value) log("viewport_deferred source=$active pending=$pending held=$held")
            return null
        }
        if (!force && sent == value) return null
        val sameSize = sent?.double("width") == value.double("width") &&
            sent?.double("height") == value.double("height")
        if (force || !sameSize) {
            begin(active, value)
            // An unchanged viewport is a no-op on a staged Mac window. Start
            // the one-shot detour directly, without waiting for another list.
            val report = lastReport
            if (force && sameSize && virtualWindow == active && report?.stream != null) {
                val now = clock()
                correction?.stream(report.stream, now)
                correction?.offset(now)?.let {
                    sent = it
                    return it
                }
            }
        }
        sent = value
        return value
    }
}
