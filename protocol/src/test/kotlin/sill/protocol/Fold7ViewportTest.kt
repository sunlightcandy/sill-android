package sill.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Fold7ViewportTest {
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

    private val first = Source.Window(419)
    private val other = Source.Window(420)
    private fun list(active: Source, w: Int = 1000, h: Int = 603) = WindowList("Mac",
        listOf(WindowInfo(419, "", "", "any.app", w, h), WindowInfo(420, "", "", "any.app", w, h)),
        active, null, null, null, null, null)
    private val portrait = Payloads.viewport(750.0, 832.0, 120)
    private val landscape = Payloads.viewport(832.0, 750.0, 120)
    private fun state(virtual: Boolean, w: Int, h: Int) = requireNotNull(Json.parseObject(Json.bytes(mapOf(
        "settings" to mapOf("virtualDisplay" to true),
        "stream" to mapOf("onVirtualDisplay" to virtual, "width" to w, "height" to h)))))

    @Test fun realFallbackDoesNotRetryEvenOnFit() {
        val panel = Fold7Viewport()
        assertEquals(portrait, panel.layout(portrait))
        panel.picking()
        panel.settings(state(false, 2000, 1206))
        assertNull(panel.observed(list(first)))
        assertNull(panel.layout(landscape))
        assertNull(panel.layout(landscape, force = true))
        assertNull(panel.observed(list(Source.None)))
        panel.picking()
        assertEquals(landscape, panel.observed(list(other)))
        assertEquals(portrait, panel.layout(portrait))
    }

    @Test fun constrainedFrameConfirmedInEitherScale() {
        for (scale in 1..2) {
            val panel = Fold7Viewport()
            panel.layout(portrait)
            panel.picking()
            panel.observed(list(first, 1050, 832))
            panel.settings(state(true, 1050 * scale, 832 * scale))
            assertNull(panel.layout(landscape))
            assertEquals(landscape, panel.observed(list(Source.Desktop)))
        }
    }

    @Test fun staleCatalogOrTerminalRoundingDoesNotLockRotation() {
        val panel = Fold7Viewport()
        panel.layout(portrait)
        panel.picking()
        panel.observed(list(first))
        panel.settings(state(true, 1504, 1640))
        panel.observed(list(first, 752, 820))
        assertEquals(landscape, panel.layout(landscape))
        assertNull(panel.observed(list(first, 752, 820)))
        assertEquals(portrait, panel.layout(portrait))
    }
}
