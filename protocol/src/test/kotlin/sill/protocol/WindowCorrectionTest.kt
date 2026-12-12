package sill.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowCorrectionTest {
    private val finder = Source.Window(14574)
    private val music = Source.Window(419)
    private val portrait = Payloads.viewport(750.0, 832.0, 120)
    private val offset = Payloads.viewport(746.0, 828.0, 120)
    private val landscape = Payloads.viewport(832.0, 750.0, 120)
    private var now = 0L
    private val events = mutableListOf<String>()
    private val panel = Fold7Viewport(events::add) { now }

    private fun stream(w: Int, h: Int, virtual: Boolean = true) = mapOf(
        "settings" to mapOf("virtualDisplay" to true),
        "stream" to mapOf("onVirtualDisplay" to virtual, "width" to w, "height" to h),
        "virtualDisplayNote" to if (virtual) null else "the window didn’t move",
    )

    private fun list(w: Int, h: Int, source: Source.Window = finder) = WindowList(
        "Mac", listOf(WindowInfo(source.id, "", "", "", w, h)), source, null, null, null, null, null,
    )

    private fun select(w: Int = 760, h: Int = 823, source: Source.Window = finder) {
        panel.start(portrait)
        panel.picking(source, now)
        panel.settings(stream(w * 2, h * 2))
        panel.observed(source)
        panel.catalog(list(w, h, source))
    }

    private fun tick(ms: Long): Map<String, Any?>? {
        now += ms
        return panel.tick()
    }

    @Test fun loggedFinderSizesCorrectOnceEvenIfTheMacStillMisses() {
        for ((w, h) in listOf(763 to 821, 760 to 823, 759 to 824)) {
            select(w, h)
            assertNull(tick(599))
            assertEquals(offset, tick(1))
            assertNull(panel.layout(portrait))
            panel.settings(stream(1492, 1656))
            assertNull(tick(599))
            assertEquals(portrait, tick(1))
            panel.settings(stream(w * 2, h * 2))
            panel.catalog(list(w, h))
            assertNull(tick(600))
            assertNull(tick(5000))
        }
        assertEquals(3, events.count { it.contains("phase=RESULT") })
    }

    @Test fun matchingOrConstrainedWindowsAreLeftAlone() {
        for ((w, h) in listOf(750 to 832, 751 to 832, 752 to 831, 1000 to 832, 780 to 865, 1091 to 832)) {
            select(w, h, music)
            assertNull(tick(700))
        }
        assertEquals(landscape, panel.layout(landscape))
        panel.settings(stream(2000, 1500))
        panel.catalog(list(1000, 750, music))
        assertNull(tick(700))
    }

    @Test fun lateCatalogAndStandardResolutionAreSupported() {
        select(750, 832)
        panel.layout(landscape)
        panel.settings(stream(824, 760))
        panel.catalog(list(750, 832))
        assertNull(tick(1200))
        panel.catalog(list(824, 760))
        assertNull(tick(599))
        assertEquals(Payloads.viewport(828.0, 746.0, 120), tick(1))
        assertNull(tick(3999))
        assertEquals(landscape, tick(1))
        assertNull(tick(5000))
    }

    @Test fun failureDuringOffsetStopsRestoreAndFitUsesRealPanel() {
        select()
        assertEquals(offset, tick(600))
        panel.settings(stream(1526, 1642, false))
        assertNull(tick(5000))
        assertNull(panel.layout(landscape))
        assertEquals(portrait, panel.layout(portrait, force = true))
    }

    @Test fun selectionMidCorrectionDiscardsOldFeedback() {
        select()
        assertEquals(offset, tick(600))
        panel.picking(music, now, landscape)
        panel.settings(stream(1492, 1656))
        panel.observed(finder)
        panel.catalog(list(746, 828))
        assertNull(tick(900))
        assertEquals(landscape, panel.observed(music))
        panel.catalog(list(1000, 750, music))
        assertNull(tick(5000))
    }

    @Test fun rotationAndFoldCancelPendingRestore() {
        select()
        assertEquals(offset, tick(600))
        assertEquals(landscape, panel.layout(landscape))
        panel.settings(stream(1492, 1656))
        panel.catalog(list(746, 828))
        val folded = Payloads.viewport(360.0, 832.0, 120)
        assertEquals(folded, panel.layout(folded))
        assertNull(tick(900))
        assertNull(tick(5000))
    }

    @Test fun expiredOrAmbiguousEvidenceCannotTriggerCorrection() {
        select()
        panel.catalog(list(832, 750))
        assertNull(tick(1000))
        assertNull(tick(3000))
        panel.catalog(list(760, 823))
        assertNull(tick(800))
        assertTrue(events.any { it.contains("fit_timeout") })
    }

    @Test fun failedFirstMoveWaitsForFitAndTheNewVirtualStream() {
        panel.start(portrait)
        panel.picking(finder, now)
        val failed = stream(1526, 1642, false)
        panel.settings(failed)
        panel.observed(finder)
        panel.catalog(list(763, 821))
        assertNull(tick(5000))
        assertTrue(panel.needsRepick(portrait))
        panel.retryPick(portrait)
        panel.settings(failed + ("virtualDisplayNote" to null))
        assertNull(panel.layout(landscape))
        assertNull(panel.layout(portrait))
        assertNull(tick(700))
        panel.settings(stream(1526, 1642))
        panel.catalog(list(763, 821))
        assertEquals(offset, tick(600))
    }

    @Test fun samePanelFitCanUseTheLastConfirmedStreamWithAFreshCatalog() {
        select()
        assertNull(tick(5000))
        assertEquals(portrait, panel.layout(portrait, force = true))
        assertNull(tick(700))
        panel.catalog(list(760, 823))
        assertEquals(offset, tick(600))
    }

    @Test fun manualFitStartsFreshCheckWithoutChangingTheRequestedRate() {
        select()
        assertEquals(offset, tick(600))
        assertEquals(portrait, panel.layout(portrait, force = true))
        panel.settings(stream(759, 824))
        panel.catalog(list(759, 824))
        assertEquals(offset, tick(600))
        panel.catalog(list(759, 824).copy(active = Source.None))
        assertNull(tick(5000))
    }
}
