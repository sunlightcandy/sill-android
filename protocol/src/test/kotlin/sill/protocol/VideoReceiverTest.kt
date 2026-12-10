package sill.protocol

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoReceiverTest {
    @Test fun sustainedLagIsDetectedDespiteClockOffset() {
        val lag = ReceiveLag()
        val epoch = 1_790_000_000.0
        assertNull(lag.observe(epoch, 1000))
        assertNull(lag.observe(epoch + 0.1, 2700))
        assertNull(lag.observe(epoch + 0.2, 3700))
        assertTrue(checkNotNull(lag.observe(epoch + 0.3, 4000)) >= 1500)
    }

    @Test fun briefLagRecoversWithoutReconnect() {
        val lag = ReceiveLag()
        val epoch = 1_790_000_000.0
        assertNull(lag.observe(epoch, 1000))
        assertNull(lag.observe(epoch + 0.1, 2800))
        assertNull(lag.observe(epoch + 1.9, 3000))
        assertNull(lag.observe(epoch + 2, 4600))
    }

    @Test fun quietTailRefreshSurvivesThrottlingAndDoesNotLoopOnAStillPicture() {
        val refresh = VideoTailRefresh()
        var requests = 0
        refresh.received(keyframe = false, nowMs = 100)
        refresh.received(keyframe = false, nowMs = 200)
        refresh.refreshIfDue(1199) { requests++; true }
        assertEquals(0, requests)
        refresh.refreshIfDue(1200) { requests++; false }
        refresh.refreshIfDue(2200) { requests++; true }
        refresh.refreshIfDue(3200) { requests++; true }
        refresh.received(keyframe = true, nowMs = 3300)
        refresh.refreshIfDue(5000) { requests++; true }
        assertEquals(2, requests)
    }

    @Test fun keyframeAlreadyReceivedCancelsTheTailRefresh() {
        val refresh = VideoTailRefresh()
        refresh.received(keyframe = false, nowMs = 100)
        refresh.received(keyframe = true, nowMs = 200)
        refresh.refreshIfDue(2000) { error("The tail already has a keyframe") }
    }

    @Test fun slowDecoderDoesNotBlockReceiverAndRecoversAtFreshKeyframe() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val events = LinkedBlockingQueue<String>()
        fun frame(number: Int, key: Boolean) = Message(Kind.FRAME, 1.0, key, byteArrayOf(number.toByte()))
        val inbox = VideoInbox(
            onParameters = {
                entered.countDown()
                resume.await(3, SECONDS)
                events.add("format")
            },
            onFrame = { events.add("frame:${it.payload[0]}") },
            onOverflow = { events.add("drop:$it") },
            onFailure = { events.add("failure") },
        )
        inbox.start()
        try {
            inbox.parameters(ParameterSets(4, listOf(byteArrayOf(0x42))))
            assertTrue(entered.await(3, SECONDS))
            inbox.offer(frame(1, true))
            for (id in 2..5) inbox.offer(frame(id, false))
            inbox.offer(frame(6, true))
            inbox.offer(frame(7, false))
            assertTrue(events.isEmpty())
            resume.countDown()
            assertEquals("format", events.poll(3, SECONDS))
            assertEquals("drop:4", events.poll(3, SECONDS))
            assertEquals("frame:6", events.poll(3, SECONDS))
            assertEquals("frame:7", events.poll(3, SECONDS))
        } finally {
            resume.countDown()
            inbox.close()
        }
    }
}
