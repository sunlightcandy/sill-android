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
