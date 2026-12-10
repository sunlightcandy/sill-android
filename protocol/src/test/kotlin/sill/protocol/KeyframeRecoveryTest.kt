package sill.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyframeRecoveryTest {
    @Test fun retriesWithoutNewFramesUntilPictureIsBack() {
        val recovery = KeyframeRecovery()
        val requests = mutableListOf<Long>()
        fun tick(now: Long) = recovery.refreshIfDue(now, 0) { requests.add(now) }

        assertFalse(tick(0))
        recovery.interrupted(100)
        assertTrue(tick(100))
        tick(4099)
        tick(4100)
        tick(12099)
        tick(12100)
        assertEquals(listOf(100L, 4100L, 12100L), requests)
        recovery.pictureBack(12200)
        assertFalse(tick(50000))
        assertEquals(3, requests.size)
    }

    @Test fun rejectedRequestStaysOwedAndSlowLinksGetTimeToAnswer() {
        val recovery = KeyframeRecovery()
        recovery.interrupted(0)
        assertTrue(recovery.refreshIfDue(0, 2000) { false })
        var requests = 0
        recovery.refreshIfDue(250, 2000) { requests++; true }
        recovery.refreshIfDue(8249, 2000) { requests++; true }
        assertEquals(1, requests)
        recovery.refreshIfDue(8250, 2000) { requests++; true }
        assertEquals(2, requests)
    }

    @Test fun quickRepeatKeepsSpacingAfterAnApparentlySuccessfulRecovery() {
        val recovery = KeyframeRecovery()
        recovery.interrupted(0)
        recovery.refreshIfDue(0, 0) { true }
        recovery.pictureBack(100)
        recovery.interrupted(500)
        recovery.refreshIfDue(3999, 0) { error("Not due yet") }
        var requested = false
        recovery.refreshIfDue(4000, 0) { requested = true; true }
        assertTrue(requested)
    }
}
