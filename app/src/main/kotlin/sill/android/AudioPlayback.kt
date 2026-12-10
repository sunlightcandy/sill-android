package sill.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import sill.protocol.StreamAudio
import java.nio.ByteBuffer

/** One session's AAC-ELD audio. Codec and speaker work never run on the video or TLS reader thread. */
internal class AudioPlayback(initialMuted: Boolean) {
    private data class Packet(val sequence: Long, val segmentStart: Boolean, val bytes: ByteArray)
    private data class Work(val format: StreamAudio.Format?, val packet: Packet?, val muted: Boolean)

    private val lock = Object()
    private val inbox = ArrayDeque<Packet>()
    private var epoch: Int? = null
    private var pendingFormat: StreamAudio.Format? = null
    private var muted = initialMuted
    private var muteChanged = false
    private var worker: Thread? = null
    @Volatile private var closed = false
    private var minimumOffsetMs = Double.POSITIVE_INFINITY

    fun offer(message: StreamAudio, timestamp: Double): Unit = synchronized(lock) {
        if (closed) return
        when (message) {
            is StreamAudio.Format -> {
                epoch = message.epoch
                pendingFormat = message
                inbox.clear()
                minimumOffsetMs = Double.POSITIVE_INFINITY
                if (worker == null) {
                    worker = Thread(::play, "sill-audio").apply { isDaemon = true; start() }
                }
            }
            is StreamAudio.Packets -> {
                if (message.epoch != epoch) return
                if (timestamp.isFinite() && timestamp > 0) {
                    val offset = SystemClock.elapsedRealtime() - timestamp * 1000
                    minimumOffsetMs = minOf(minimumOffsetMs, offset)
                    if (offset - minimumOffsetMs > MAX_TRANSPORT_LAG_MS) return
                }
                for (index in maxOf(0, message.packets.size - MAX_QUEUED_PACKETS) until message.packets.size) {
                    if (inbox.size == MAX_QUEUED_PACKETS) inbox.removeFirst()
                    inbox.addLast(Packet(
                        (message.sequence + index) and SEQUENCE_MASK,
                        index == 0 && message.segmentStart,
                        message.packets[index],
                    ))
                }
            }
        }
        lock.notifyAll()
    }

    fun setMuted(value: Boolean) = synchronized(lock) {
        muted = value
        muteChanged = true
        lock.notifyAll()
    }

    fun close() = synchronized(lock) {
        closed = true
        inbox.clear()
        pendingFormat = null
        lock.notifyAll()
    }

    private fun nextWork(drain: Boolean): Work? = synchronized(lock) {
        if (!closed && !muteChanged && pendingFormat == null && inbox.isEmpty()) {
            if (drain) lock.wait(8) else lock.wait()
        }
        if (closed) return@synchronized null
        val format = pendingFormat
        pendingFormat = null
        muteChanged = false
        Work(format, inbox.removeFirstOrNull(), muted)
    }

    private fun play() {
        var sink: Sink? = null
        var format: StreamAudio.Format? = null
        var expected: Long? = null
        var drainUntil = 0L
        try {
            while (!closed) {
                val work = nextWork(SystemClock.elapsedRealtime() < drainUntil) ?: break
                try {
                    work.format?.let {
                        sink?.close()
                        sink = Sink(it)
                        expected = null
                        format = it
                        drainUntil = 0
                    }
                    work.packet?.let { packet ->
                        val activeFormat = format ?: return@let
                        val next = expected
                        if (next != null && (packet.sequence != next || packet.segmentStart)) {
                            sink?.close()
                            sink = Sink(activeFormat)
                        }
                        val output = sink ?: return@let
                        if (next == null || packet.sequence != next || packet.segmentStart) {
                            // The host's priming frames at a segment boundary, or one noisy packet
                            // when joining partway through, as in the iPhone receiver.
                            output.skipFrames = if (packet.segmentStart) activeFormat.primingFrames else activeFormat.framesPerPacket
                        }
                        expected = if (output.feed(packet.bytes)) {
                            drainUntil = SystemClock.elapsedRealtime() + 120
                            (packet.sequence + 1) and SEQUENCE_MASK
                        } else {
                            output.close()
                            sink = null
                            null
                        }
                    }
                    sink?.drain(work.muted)
                } catch (failure: Exception) {
                    Log.w(TAG, "audio playback: ${failure.message}")
                    sink?.close()
                    sink = null
                    format = null
                    expected = null
                    drainUntil = 0
                }
                // A codec input timeout is recoverable on the next packet; a rejected format
                // waits for a new epoch to avoid reopening a codec at the packet rate.
                if (sink == null && format != null) {
                    try { sink = Sink(checkNotNull(format)) }
                    catch (failure: Exception) {
                        Log.w(TAG, "audio restart: ${failure.message}")
                        format = null
                    }
                }
            }
        } finally {
            sink?.close()
        }
    }

    private class Sink(format: StreamAudio.Format) {
        private val codec = decoder(format)
        private val info = MediaCodec.BufferInfo()
        private val packetDurationUs = format.framesPerPacket * 1_000_000L / StreamAudio.RATE
        private var ptsUs = 0L
        private var track: AudioTrack? = null
        private var muted = false
        private var released = false
        private var bytesPerFrame = 4
        var skipFrames = 0

        fun feed(bytes: ByteArray): Boolean {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) return false
            val input = checkNotNull(codec.getInputBuffer(index))
            if (bytes.size > input.remaining()) return false
            input.put(bytes)
            codec.queueInputBuffer(index, 0, bytes.size, ptsUs, 0)
            ptsUs += packetDurationUs
            return true
        }

        fun drain(mute: Boolean) {
            if (muted != mute) {
                muted = mute
                track?.setVolume(if (muted) 0f else 1f)
            }
            while (true) {
                when (val index = codec.dequeueOutputBuffer(info, 0)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> openTrack(codec.outputFormat)
                    else -> if (index >= 0) {
                        try {
                            val output = codec.getOutputBuffer(index)
                            if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val trimmed = minOf(skipFrames, info.size / bytesPerFrame)
                                skipFrames -= trimmed
                                output.limit(info.offset + info.size)
                                output.position(info.offset + trimmed * bytesPerFrame)
                                if (output.hasRemaining()) {
                                    val player = checkNotNull(track)
                                    val written = player.write(output, output.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                                    check(written >= 0) { "AudioTrack write failed: $written" }
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                }
            }
        }

        private fun openTrack(format: MediaFormat) {
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            check(rate in 8000..96000 && channels in 1..2) { "Unsupported PCM format" }
            val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            check(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                "Unsupported PCM encoding"
            }
            val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            bytesPerFrame = channels * if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val minimum = AudioTrack.getMinBufferSize(rate, mask, encoding)
            check(minimum > 0) { "No supported audio output" }
            track?.release()
            track = null
            val output = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(encoding).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(maxOf(minimum, rate * bytesPerFrame * 70 / 1000))
                .build()
            try {
                check(output.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack failed to initialize" }
                if (Build.VERSION.SDK_INT >= 31) output.setStartThresholdInFrames(minOf(output.bufferSizeInFrames, rate / 25))
                output.setVolume(if (muted) 0f else 1f)
                output.play()
                track = output
            } catch (failure: Exception) {
                output.release()
                throw failure
            }
        }

        fun close() {
            if (released) return
            released = true
            try {
                track?.release()
                track = null
            } finally {
                codec.release()
            }
        }
    }

    private companion object {
        const val TAG = "SillAudio"
        const val SEQUENCE_MASK = 0xffffffffL
        const val MAX_QUEUED_PACKETS = 12
        const val MAX_TRANSPORT_LAG_MS = 300

        fun decoder(format: StreamAudio.Format): MediaCodec {
            // Raw AAC access units with the host's AudioSpecificConfig, without ADTS.
            val mime = MediaFormat.MIMETYPE_AUDIO_AAC
            val config = MediaFormat.createAudioFormat(mime, StreamAudio.RATE, StreamAudio.CHANNELS).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(format.decoderConfig))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) } }
                .sortedWith(compareByDescending<MediaCodecInfo> { info ->
                    info.getCapabilitiesForType(mime).profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AACObjectELD }
                }.thenByDescending { it.isSoftwareOnly })
            for (candidate in candidates) {
                val codec = try { MediaCodec.createByCodecName(candidate.name) } catch (_: Exception) { continue }
                try {
                    codec.configure(config, null, null, 0)
                    codec.start()
                    return codec
                } catch (_: Exception) {
                    codec.release()
                }
            }
            error("No AAC-ELD decoder accepted the host format")
        }
    }
}
