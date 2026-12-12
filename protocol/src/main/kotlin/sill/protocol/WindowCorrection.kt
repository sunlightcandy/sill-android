package sill.protocol

import kotlin.math.abs
import kotlin.math.roundToInt

/** One real panel request. Only Session's existing source lock and timer drive this.
 * The Mac compares requested sizes within 2pt, so a repeated request alone won't refit. */
internal class WindowCorrection(
    val window: Source.Window,
    private val target: Map<String, Any?>,
    now: Long,
    private val log: (String) -> Unit,
) {
    private enum class Phase { CHECK, OFFSET, RESULT, DONE }
    private var phase = Phase.CHECK
    private var deadline = now + TIMEOUT
    private var stableSince = now
    private var frame: Pair<Int, Int>? = null
    private var pixels: Pair<Int, Int>? = null
    private var offsetFeedback = false
    private val width = target.double("width")!!.roundToInt()
    private val height = target.double("height")!!.roundToInt()

    val hasStream get() = pixels != null
    val inTransition get() = phase == Phase.OFFSET
    val done get() = phase == Phase.DONE

    // A first pick may spend most of the timeout creating the display.
    fun selected(now: Long) {
        if (phase == Phase.CHECK) {
            deadline = now + TIMEOUT
            stableSince = now
        }
    }

    fun stream(report: Map<String, Any?>, now: Long) {
        val w = (report["width"] as? Number)?.toInt() ?: 0
        val h = (report["height"] as? Number)?.toInt() ?: 0
        val next = if (w > 0 && h > 0) w to h else null
        if (next == pixels) return
        pixels = next
        stableSince = now
        if (inTransition) offsetFeedback = next != null
    }

    fun catalog(info: WindowInfo?, now: Long) {
        val next = info?.takeIf { it.id == window.id && it.width > 0 && it.height > 0 }
            ?.let { it.width to it.height }
        if (next != frame) {
            frame = next
            stableSince = now
        }
    }

    fun tick(now: Long): Map<String, Any?>? {
        if (done) return null
        val stable = now - stableSince >= SETTLE
        val actual = frame
        val encoded = pixels
        if (inTransition && encoded != null &&
            ((offsetFeedback && stable) || now >= deadline)) {
            phase = Phase.RESULT
            stableSince = now
            deadline = now + TIMEOUT
            frame = null
            pixels = null
            log("fit_restore id=${window.id} target=${width}x$height feedback=$offsetFeedback")
            return target
        }
        if (now >= deadline) {
            log("fit_timeout id=${window.id} phase=$phase")
            phase = Phase.DONE
            return null
        }
        if (!stable || inTransition || actual == null || encoded == null) return null

        val (w, h) = actual
        val ratio = w.toDouble() / h
        // WindowList is in points and can lag the capture by a catalog poll.
        // Compare shapes, never assume the encoder is running at 1x or 2x.
        if (abs(encoded.first.toDouble() / encoded.second / ratio - 1) > 0.005) return null
        val exact = w == width && h == height
        log("fit_measure id=${window.id} phase=$phase target=${width}x$height actual=${w}x$h exact=$exact")
        if (phase == Phase.RESULT || exact) {
            phase = Phase.DONE
            return null
        }
        return offset(now)
    }

    /** Fit can force a resize even if the host has no changed catalog to send.
     * A constrained app gets the same single attempt as any other window. */
    fun offset(now: Long): Map<String, Any?>? {
        if (phase != Phase.CHECK || pixels == null || width <= 4 || height <= 4) return null
        phase = Phase.OFFSET
        stableSince = now
        deadline = now + TIMEOUT
        log("fit_offset id=${window.id} width=${width - 4} height=${height - 4}")
        return target + mapOf("width" to width - 4.0, "height" to height - 4.0)
    }

    private companion object {
        const val SETTLE = 600L
        const val TIMEOUT = 4_000L
    }
}
