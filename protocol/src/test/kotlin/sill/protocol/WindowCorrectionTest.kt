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
        for ((w, h) in listOf(763 to 821, 760 to 823, 759 to 824, 1128 to 706, 801 to 782, 751 to 832, 1500 to 1664)) {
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
        assertEquals(7, events.count { it.contains("phase=RESULT") })
    }

    @Test fun exactWindowNeedsNoAutomaticCorrection() {
        select(750, 832)
        assertNull(tick(600))
        assertNull(tick(5000))
    }

    @Test fun minimumWidthCannotStartAnAutomaticLoop() {
        select(1000, 832, music)
        assertEquals(offset, tick(600))
        panel.settings(stream(2000, 1656))
        assertEquals(portrait, tick(600))
        panel.settings(stream(2000, 1664))
        panel.catalog(list(1000, 832, music))
        repeat(10) {
            assertNull(tick(700))
            assertNull(panel.layout(portrait))
            panel.catalog(list(1000, 832, music))
        }
        assertEquals(1, events.count { it.startsWith("fit_offset") })
    }

    @Test fun slowInitialPickGetsFullObservationTimeAfterConfirmation() {
        panel.start(portrait)
        panel.picking(finder, now)
        now += 3800
        panel.settings(stream(2256, 1412))
        panel.observed(finder)
        panel.catalog(list(1128, 706))
        assertEquals(offset, tick(600))
    }

    @Test fun rotationHasNoPercentageCutoff() {
        select(750, 832)
        assertEquals(landscape, panel.layout(landscape))
        panel.settings(stream(1884, 1468))
        panel.catalog(list(942, 734))
        assertEquals(Payloads.viewport(828.0, 746.0, 120), tick(600))
        assertEquals(landscape, tick(4000))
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

    @Test fun manualFitRequiresNoNewCatalogOrRotation() {
        select(1128, 706)
        assertNull(tick(5000))
        assertEquals(offset, panel.layout(portrait, force = true))
        assertNull(tick(599))
        panel.settings(stream(1492, 1656))
        assertEquals(portrait, tick(600))
        assertNull(tick(5000))
    }

    @Test fun manualFitRestoresEvenWhenMacPublishesNoChange() {
        select(750, 832)
        assertNull(tick(600))
        assertEquals(offset, panel.layout(portrait, force = true))
        assertEquals(portrait, tick(4000))
        assertNull(tick(5000))
    }

    @Test fun manualFitDoesNotReusePreviousWindowsVirtualStatus() {
        select()
        panel.picking(music, now)
        panel.observed(music)
        assertEquals(portrait, panel.layout(portrait, force = true))
        assertNull(tick(4000))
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
