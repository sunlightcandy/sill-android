package sill.protocol

import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

    @Test fun shortBurstDuringCodecStartPreservesKeyframeAndItsDeltas() {
        withBlockedVideoInbox { inbox, now, resume, events ->
            for (id in 1..11) {
                now((id - 1) * 8L)
                inbox.offer(frame(id, key = id == 1))
            }
            resume()
            assertEquals("format", events.poll(3, SECONDS))
            for (id in 1..11) assertEquals("frame:$id", events.poll(3, SECONDS))
        }
    }

    @Test fun staleChainIsDroppedAndRecoveryPreservesOrdering() {
        withBlockedVideoInbox { inbox, now, resume, events ->
            inbox.offer(frame(1, true))
            now(149)
            inbox.offer(frame(2, false))
            now(150)
            inbox.offer(frame(3, false))
            inbox.offer(frame(4, false))
            inbox.offer(frame(5, true))
            inbox.offer(frame(6, false))
            resume()
            assertEquals("format", events.poll(3, SECONDS))
            assertEquals("drop:3", events.poll(3, SECONDS))
            assertEquals("frame:5", events.poll(3, SECONDS))
            assertEquals("frame:6", events.poll(3, SECONDS))
        }
    }

    @Test fun decoderBufferReceivesAnnexBWithoutAnIntermediateArray() {
        val data = byteArrayOf(0, 2, 3, 4, 0, 1, 5)
        val expected = byteArrayOf(0, 0, 0, 1, 3, 4, 0, 0, 0, 1, 5)
        val buffer = ByteBuffer.allocateDirect(expected.size)
        assertEquals(expected.size, Hevc.writeAnnexB(data, 2, buffer))
        buffer.flip()
        assertContentEquals(expected, ByteArray(buffer.remaining()).also { buffer.get(it) })
        buffer.clear()
        assertEquals(-1, Hevc.writeAnnexB(data.dropLast(1).toByteArray(), 2, buffer))
        assertEquals(0, buffer.position())
        assertEquals(-1, Hevc.writeAnnexB(data, 2, ByteBuffer.allocateDirect(10)))
    }

    private fun frame(number: Int, key: Boolean) = Message(Kind.FRAME, 1.0, key, byteArrayOf(number.toByte()))

    private fun withBlockedVideoInbox(
        test: (VideoInbox, (Long) -> Unit, () -> Unit, LinkedBlockingQueue<String>) -> Unit,
    ) {
        var now = 0L
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val events = LinkedBlockingQueue<String>()
        val inbox = VideoInbox(
            onParameters = {
                entered.countDown()
                resume.await(3, SECONDS)
                events.add("format")
            },
            onFrame = { events.add("frame:${it.payload[0]}") },
            onOverflow = { events.add("drop:$it") },
            onFailure = { events.add("failure") },
            nowMs = { now },
        )
        inbox.start()
        try {
            inbox.parameters(ParameterSets(4, listOf(byteArrayOf(0x42))))
            assertTrue(entered.await(3, SECONDS))
            test(inbox, { now = it }, { resume.countDown() }, events)
        } finally {
            resume.countDown()
            inbox.close()
        }
    }
}
