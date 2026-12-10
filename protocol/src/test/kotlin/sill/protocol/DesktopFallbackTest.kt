package sill.protocol

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopFallbackTest {
    @Test fun aListedWindowStaysSelectedAcrossMultipleEmptyStreamSnapshots() {
        val policy = DesktopFallback()
        policy.observe(list(Source.Window(1), 1, 2), 0)
        val switching = list(Source.None, 1, 2)
        policy.observe(switching, 100)
        assertFalse(policy.desktopDue(switching, 2100, 0))
        policy.observe(switching, 3000)
        assertFalse(policy.desktopDue(switching, 13000, 0))
    }

    @Test fun aNewWindowPickCancelsAnOldFallbackAndIgnoresRepeatedTaps() {
        val policy = DesktopFallback()
        policy.observe(list(Source.Window(1), 1, 2), 0)
        val closed = list(Source.None, 2)
        policy.observe(closed, 100)
        assertTrue(policy.pick(Source.Window(2), Source.None, 1800))
        assertFalse(policy.pick(Source.Window(2), Source.None, 2000))
        // A list queued before the Mac could take the pick still shows the old window.
        policy.observe(list(Source.Window(1), 1, 2), 4000)
        policy.observe(closed, 4100)
        assertFalse(policy.desktopDue(closed, 9000, 0))
        policy.observe(list(Source.Window(2), 2), 9100)
        assertFalse(policy.pick(Source.Window(2), Source.Window(2), 9200))
        assertTrue(policy.pick(Source.Desktop, Source.Window(2), 9200))
    }

    @Test fun aTrulyClosedWindowFallsBackAfterTheWaitPlusRoundTrip() {
        val policy = DesktopFallback()
        policy.observe(list(Source.Window(1), 1), 0)
        val closed = list(Source.None)
        policy.observe(closed, 100)
        assertFalse(policy.desktopDue(closed, 2399, 300))
        assertTrue(policy.desktopDue(closed, 2400, 300))
        assertFalse(policy.desktopDue(closed, 9000, 0))
    }

    @Test fun aWindowThatReappearsInTheListCancelsThePendingDesktop() {
        val policy = DesktopFallback()
        policy.observe(list(Source.Window(1), 1), 0)
        policy.observe(list(Source.None), 100)
        val visibleAgain = list(Source.None, 1)
        policy.observe(visibleAgain, 1800)
        assertFalse(policy.desktopDue(visibleAgain, 6000, 0))
    }

    @Test fun firstConnectionStartsOnDesktopUnlessAPickOrLaunchIsPending() {
        val first = list(Source.None)
        val fresh = DesktopFallback()
        fresh.observe(first, 0)
        assertTrue(fresh.desktopDue(first, 0, 0))

        val launching = DesktopFallback()
        launching.launch(0)
        launching.observe(first, 100)
        assertFalse(launching.desktopDue(first, 5000, 0))
    }

    private fun list(active: Source, vararg ids: Long) = WindowList(
        macName = "Mac",
        windows = ids.map { WindowInfo(it, "Window", "App", "app", 700, 800) },
        active = active,
        launchID = "test",
        hostVersion = null,
        protocol = null,
        gestures = null,
        clipboard = null,
    )
}
