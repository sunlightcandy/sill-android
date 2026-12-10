package sill.protocol

import java.nio.ByteBuffer
import java.util.Base64

/** Kind 43, as defined by the Mac and iPhone in StreamProtocol/Audio.swift. */
sealed interface StreamAudio {
    data class Format(
        val epoch: Int,
        val framesPerPacket: Int,
        val primingFrames: Int,
        val decoderConfig: ByteArray,
    ) : StreamAudio

    data class Packets(
        val epoch: Int,
        val sequence: Long,
        val segmentStart: Boolean,
        val packets: List<ByteArray>,
    ) : StreamAudio

    companion object {
        const val CODEC = "aac-eld"
        const val RATE = 48_000
        const val CHANNELS = 2

        fun parse(payload: ByteArray): StreamAudio? = when (payload.firstOrNull()?.toInt()) {
            1 -> parseFormat(payload)
            2 -> parsePackets(payload)
            else -> null
        }

        private fun parseFormat(payload: ByteArray): Format? {
            if (payload.size > 4096) return null
            val json = Json.parseObject(payload.copyOfRange(1, payload.size)) ?: return null
            fun number(key: String, range: IntRange): Int? {
                val value = (json[key] as? Number)?.toDouble() ?: return null
                val integer = value.toInt()
                return integer.takeIf { value == integer.toDouble() && it in range }
            }
            if (json.str("codec") != CODEC || number("sampleRate", RATE..RATE) == null ||
                number("channels", CHANNELS..CHANNELS) == null) return null
            val epoch = number("epoch", 0..65535) ?: return null
            val frames = number("framesPerPacket", 480..512) ?: return null
            if (frames != 480 && frames != 512) return null
            val priming = if ("primingFrames" in json) number("primingFrames", 0..frames) ?: return null else 0
            val encoded = json.str("cookie") ?: return null
            val cookie = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return null }
            val config = decoderConfig(cookie) ?: return null
            return Format(epoch, frames, priming, config)
        }

        // AudioToolbox wraps AudioSpecificConfig in MPEG-4 ES descriptors. MediaCodec
        // expects just the DecoderSpecificInfo (tag 5), as supplied by Android's MP4 extractor.
        private fun decoderConfig(cookie: ByteArray): ByteArray? {
            if (isEldConfig(cookie)) return cookie
            val es = descriptor(ByteBuffer.wrap(cookie), 3) ?: return null
            if (es.remaining() < 3) return null
            es.short // ES_ID
            val flags = es.get().toInt()
            if (flags and 0x80 != 0 && !skip(es, 2)) return null
            if (flags and 0x40 != 0) {
                if (!es.hasRemaining() || !skip(es, es.get().toInt() and 0xff)) return null
            }
            if (flags and 0x20 != 0 && !skip(es, 2)) return null
            val decoder = descriptor(es, 4) ?: return null
            if (!skip(decoder, 13)) return null // Object type, stream type, buffer size and bitrates.
            val specific = descriptor(decoder, 5) ?: return null
            val config = ByteArray(specific.remaining()).also { specific.get(it) }
            return config.takeIf(::isEldConfig)
        }

        private fun descriptor(input: ByteBuffer, tag: Int): ByteBuffer? {
            if (!input.hasRemaining() || input.get().toInt() != tag) return null
            var length = 0
            repeat(4) {
                if (!input.hasRemaining()) return null
                val part = input.get().toInt() and 0xff
                length = (length shl 7) or (part and 0x7f)
                if (part and 0x80 == 0) {
                    if (length > input.remaining()) return null
                    return input.slice().apply { limit(length) }
                }
            }
            return null
        }

        private fun skip(input: ByteBuffer, length: Int): Boolean {
            if (length > input.remaining()) return false
            input.position(input.position() + length)
            return true
        }

        private fun isEldConfig(bytes: ByteArray): Boolean =
            bytes.size >= 3 && bytes[0].toInt() and 0xff == 0xf8 && bytes[1].toInt() and 0xe0 == 0xe0

        private fun parsePackets(payload: ByteArray): Packets? {
            if (payload.size !in 9..16384) return null
            val input = ByteBuffer.wrap(payload)
            input.get()
            val epoch = input.short.toInt() and 0xffff
            val sequence = input.int.toLong() and 0xffffffffL
            val segmentStart = input.get().toInt() and 1 != 0
            val count = input.get().toInt() and 0xff
            if (count == 0) return null
            val packets = ArrayList<ByteArray>(count)
            repeat(count) {
                if (input.remaining() < 2) return null
                val size = input.short.toInt() and 0xffff
                if (size == 0 || input.remaining() < size) return null
                packets.add(ByteArray(size).also { input.get(it) })
            }
            if (input.hasRemaining()) return null
            return Packets(epoch, sequence, segmentStart, packets)
        }
    }
}
