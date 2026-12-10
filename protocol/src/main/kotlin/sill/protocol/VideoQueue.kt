package sill.protocol

/**
 * A short, ordered burst of compressed HEVC frames. Delta frames depend on earlier
 * frames, so callers clear the chain and wait for a keyframe when a budget is exceeded.
 * Access is guarded by the caller's lock.
 */
class VideoQueue<T> {
    private data class Entry<T>(val value: T, val bytes: Int, val atMs: Long)

    private val queue = ArrayDeque<Entry<T>>()
    private var bytes = 0
    val size: Int get() = queue.size

    fun isEmpty(): Boolean = queue.isEmpty()

    fun any(test: (T) -> Boolean): Boolean = queue.any { test(it.value) }

    fun wouldOverflow(incomingBytes: Int, nowMs: Long): Boolean {
        val head = queue.firstOrNull() ?: return false
        return queue.size >= MAX_FRAMES || bytes.toLong() + incomingBytes > MAX_BYTES ||
            nowMs - head.atMs >= MAX_AGE_MS
    }

    fun add(value: T, payloadBytes: Int, nowMs: Long) {
        bytes += payloadBytes
        queue.addLast(Entry(value, payloadBytes, nowMs))
    }

    fun removeFirst(): T {
        val entry = queue.removeFirst()
        bytes -= entry.bytes
        return entry.value
    }

    fun clear() {
        queue.clear()
        bytes = 0
    }

    private companion object {
        // A typical codec start takes 30–50 ms and Wi-Fi can deliver bunches of frames.
        // Bound genuine backlog without discarding a usable chain for every short burst.
        const val MAX_FRAMES = 16
        const val MAX_AGE_MS = 150L
        const val MAX_BYTES = 16 * 1024 * 1024
    }
}
