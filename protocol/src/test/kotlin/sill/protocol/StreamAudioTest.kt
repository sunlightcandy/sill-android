package sill.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamAudioTest {
    @Test fun advertisesAudioOnlyForAPlayer() {
        assertNull(Payloads.hello("test", "1", "Fold7")["audio"])
        assertEquals(listOf(StreamAudio.CODEC), Payloads.hello("test", "1", "Fold7", listOf(StreamAudio.CODEC))["audio"])
    }

    @Test fun acceptsAnAacEldFormatAndRejectsMalformedFields() {
        val format = """{"codec":"aac-eld","sampleRate":48000,"channels":2,"framesPerPacket":480,"primingFrames":240,"epoch":65535,"cookie":"A4CAgCQAAAAEgICAFkAUABgAAAH0AAAB9AAFgICABPjmUAAGgICAAQI="}"""
        fun parse(value: String) = StreamAudio.parse(byteArrayOf(1) + value.toByteArray())
        val parsed = assertIs<StreamAudio.Format>(parse(format))
        assertEquals(65535, parsed.epoch)
        assertEquals(480, parsed.framesPerPacket)
        assertEquals(240, parsed.primingFrames)
        assertContentEquals(byteArrayOf(0xf8.toByte(), 0xe6.toByte(), 0x50, 0), parsed.decoderConfig)
        val raw = format.replace("A4CAgCQAAAAEgICAFkAUABgAAAH0AAAB9AAFgICABPjmUAAGgICAAQI=", "+OZQAA==")
        assertContentEquals(parsed.decoderConfig, assertIs<StreamAudio.Format>(parse(raw)).decoderConfig)
        assertNull(parse(format.replace("48000", "48000.25")))
        assertNull(parse(format.replace("A4CAgCQAAAAEgICAFkAUABgAAAH0AAAB9AAFgICABPjmUAAGgICAAQI=", "?!")))
    }

    @Test fun packetBatchesRespectWireBoundariesAndUnsignedSequence() {
        val bytes = byteArrayOf(2, 0, 15, -1, -1, -1, -1, 1, 2, 0, 2, 10, 20, 0, 1, 30)
        val packets = assertIs<StreamAudio.Packets>(StreamAudio.parse(bytes))
        assertEquals(15, packets.epoch)
        assertEquals(0xffffffffL, packets.sequence)
        assertTrue(packets.segmentStart)
        assertContentEquals(byteArrayOf(10, 20), packets.packets[0])
        assertContentEquals(byteArrayOf(30), packets.packets[1])
        assertNull(StreamAudio.parse(bytes.dropLast(1).toByteArray()))
        assertNull(StreamAudio.parse(bytes + byteArrayOf(0)))
    }
}
