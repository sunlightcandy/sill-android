package sill.protocol

import kotlin.math.abs

/** Per connection, serialized with selection and wire sends by Session.sourceLock. */
internal class Fold7Viewport(private val log: (String) -> Unit = {}) {
    private var sent: Map<String, Any?>? = null
    private var latest: Map<String, Any?>? = null
    private var active: Source = Source.None
    private var held = false
    private var pending: Source? = null
    private var deadline = 0L
    private var pendingFailure = false
    private var lastReport: Report? = null

    // Host settings have no window ID. Ignore unrelated settings updates repeating
    // the old stream, and stage fresh reports until the requested source is active.
    private data class Report(val stream: Map<String, Any?>?, val enabled: Boolean?, val note: String?)

    fun start(value: Map<String, Any?>) {
        latest = value
        sent = value
    }

    fun picking(source: Source, now: Long, panel: Map<String, Any?>? = null) {
        if (panel != null) latest = panel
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
        if (pending != null) {
            pendingFailure = failure
        } else if (active is Source.Window && (virtual != null || report.enabled == false)) {
            val resumed = held && virtual == true
            // A cleared note can precede the actual switch to virtual capture.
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
        active = source
        protect(source is Source.Window && pendingFailure)
        pending = null
        pendingFailure = false
        return latest?.let { layout(it) }
    }

    fun expire(now: Long, current: Source): Map<String, Any?>? {
        if (pending == null || now < deadline) return null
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

    fun layout(value: Map<String, Any?>, force: Boolean = false): Map<String, Any?>? {
        latest = value
        if (sent == null) return null
        if (pending != null || (held && !force)) {
            if (sent != value) log("viewport_deferred source=$active pending=$pending held=$held")
            return null
        }
        if (!force && sent == value) return null
        sent = value
        // Send the exact panel only. Fit is one-shot and scoped to the current
        // window. Do not cache its ID with the panel or carry it into a pick.
        val window = active as? Source.Window
        return if (force && window != null) value + ("fitWindowID" to window.id) else value
    }
}
