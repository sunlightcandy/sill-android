package sill.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Fold7ViewportTest {
    private val music = Source.Window(419)
    private val finder = Source.Window(14574)
    private val chat = Source.Window(34250)
    private val portrait = Payloads.viewport(750.0, 832.0, 120)
    private val landscape = Payloads.viewport(832.0, 750.0, 120)
    private val folded = Payloads.viewport(360.0, 832.0, 120)
    private val failure = mapOf(
        "settings" to mapOf("virtualDisplay" to true),
        "stream" to mapOf("onVirtualDisplay" to false, "width" to 2064, "height" to 1440),
        "virtualDisplayNote" to "The last window streamed where it is: the window didn’t move",
    )
    private val staged = failure + mapOf(
        "stream" to mapOf("onVirtualDisplay" to true, "width" to 2182, "height" to 1664),
        "virtualDisplayNote" to null,
    )

    private fun session() = Fold7Viewport().apply {
        start(portrait)
        picking(music, 0)
    }

    @Test fun failedMoveBlocksTenRotationsAndFoldButNotNextWindow() {
        val panel = session()
        panel.settings(failure)
        panel.observed(music)
        repeat(10) { assertNull(panel.layout(if (it % 2 == 0) landscape else portrait)) }
        assertNull(panel.layout(folded))
        panel.picking(finder, 10)
        assertNull(panel.observed(music))
        assertNull(panel.observed(Source.None))
        assertEquals(folded, panel.observed(finder))
        assertNull(panel.observed(finder))
        assertEquals(landscape, panel.layout(landscape))
    }

    @Test fun actualStreamSizeDoesNotControlRotation() {
        val panel = session()
        panel.picking(chat, 10)
        panel.settings(staged)
        panel.observed(chat)
        assertEquals(landscape, panel.layout(landscape))
        assertEquals(portrait, panel.layout(portrait))
        assertNull(panel.layout(portrait))
        assertEquals(portrait + ("fitWindowID" to chat.id), panel.layout(portrait, force = true))
    }

    @Test fun fitUsesExactlyOneRetryAndOnlySuccessResumesAutomaticUpdates() {
        val panel = session()
        panel.observed(music)
        panel.settings(failure)
        assertTrue(panel.needsRepick(portrait))
        assertTrue(panel.needsRepick(Payloads.viewport(752.0, 832.0, 120)))
        assertFalse(panel.needsRepick(landscape))
        assertEquals(landscape + ("fitWindowID" to music.id), panel.layout(landscape, force = true))
        panel.settings(failure)
        assertNull(panel.layout(portrait))
        // Another rotation while the retry was in flight is flushed exactly once.
        assertEquals(portrait, panel.settings(staged))
        assertNull(panel.layout(portrait))
    }

    @Test fun staleAndRepeatedReportsCannotBlockNewSelection() {
        val panel = session()
        panel.picking(finder, 1, landscape)
        panel.settings(failure)
        assertNull(panel.observed(music))
        panel.settings(failure + ("away" to emptyMap<String, Any?>()))
        assertEquals(landscape, panel.observed(finder))
        panel.settings(failure + ("answering" to 3))
        assertEquals(portrait, panel.layout(portrait))
    }

    @Test fun missingPickAckTimesOutAndRestoresOldProtection() {
        val panel = session()
        panel.observed(music)
        panel.settings(failure)
        panel.picking(finder, 100, landscape)
        assertNull(panel.expire(5099, music))
        assertFalse(panel.needsRepick(portrait))
        assertNull(panel.expire(5100, music))
        assertTrue(panel.needsRepick(portrait))
        assertEquals(landscape, panel.observed(Source.Desktop))
    }

    @Test fun missingOrUnrecognizedFailureDoesNotDisableFit() {
        val panel = session()
        panel.observed(music)
        panel.settings(emptyMap())
        assertEquals(landscape, panel.layout(landscape))
        panel.settings(failure + ("virtualDisplayNote" to "other"))
        assertEquals(folded, panel.layout(folded))
        panel.settings(failure + ("virtualDisplayNote" to "the app refused the move"))
        assertNull(panel.layout(landscape))
        panel.settings(failure + ("settings" to mapOf("virtualDisplay" to false)))
        assertEquals(landscape, panel.layout(landscape))
    }

    @Test fun noIntermediateSizesForAnyWindowOrRotation() {
        val panel = session()
        panel.observed(music)
        for ((w, h) in listOf(1000 to 832, 1128 to 706, 801 to 782, 751 to 832)) {
            val report = staged + ("stream" to mapOf("onVirtualDisplay" to true, "width" to 2*w, "height" to 2*h))
            assertNull(panel.settings(report))
            assertNull(panel.observed(music))
            assertNull(panel.layout(portrait))
            assertEquals(landscape, panel.layout(landscape))
            assertEquals(portrait, panel.layout(portrait))
        }
    }

    @Test fun manualFitIsOneShotAndCannotFollowAWindowSwitch() {
        val panel = session()
        panel.observed(music)
        val manual = portrait + ("fitWindowID" to music.id)
        assertEquals(manual, panel.layout(portrait, force = true))
        assertNull(panel.layout(portrait))
        panel.picking(finder, 100)
        assertNull(panel.layout(landscape, force = true))
        assertEquals(landscape, panel.observed(finder))
        assertEquals(landscape + ("fitWindowID" to finder.id), panel.layout(landscape, force = true))
        assertEquals(portrait, panel.layout(portrait))
    }

    @Test fun clearedFailureNoteWaitsForConfirmedVirtualStream() {
        val panel = session()
        panel.observed(music)
        panel.settings(failure)
        panel.settings(failure + ("virtualDisplayNote" to null))
        assertNull(panel.layout(landscape))
        assertEquals(landscape, panel.settings(staged))
        assertNull(panel.settings(staged))
    }
}
