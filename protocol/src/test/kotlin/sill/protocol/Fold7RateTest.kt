package sill.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class Fold7RateTest {
    @Test fun awayRecoveryPreservesRateAcrossIdleDisplayChanges() {
        for (hz in listOf(60, 90, 120)) {
            val rate = Fold7Rate()
            assertEquals(hz, rate.request(hz.toFloat(), 0))
            rate.hostSettings(mapOf("away" to mapOf("thisConnectionAway" to true)))
            assertEquals(hz, rate.request(60f, 1))
            assertEquals(hz, rate.request(60f, 2))
        }
    }

    @Test fun localRecoveryIgnoresOtherClientsAwayStatus() {
        val rate = Fold7Rate()
        rate.hostSettings(mapOf("away" to mapOf("thisConnectionAway" to false, "awayRunning" to true)))
        assertEquals(120, rate.request(120f, 0))
        assertEquals(60, rate.request(120f, 1))
        assertEquals(30, rate.request(120f, 2))
    }
}
