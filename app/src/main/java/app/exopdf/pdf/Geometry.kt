package app.exopdf.pdf

import kotlin.math.max
import kotlin.math.min

/** A rectangle in normalized display coordinates: 0..1 across the page as shown, y pointing down. */
data class NRect(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
    val cx get() = (l + r) / 2f
    val cy get() = (t + b) / 2f
    fun contains(x: Float, y: Float, slop: Float = 0f) = x >= l - slop && x <= r + slop && y >= t - slop && y <= b + slop
    fun offset(dx: Float, dy: Float) = NRect(l + dx, t + dy, r + dx, b + dy)
    fun normalized() = NRect(min(l, r), min(t, b), max(l, r), max(t, b))
    fun intersects(o: NRect) = l < o.r && r > o.l && t < o.b && b > o.t

    companion object {
        fun of(x1: Float, y1: Float, x2: Float, y2: Float) = NRect(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
        fun bounding(points: List<Pair<Float, Float>>): NRect {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for ((x, y) in points) { l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y) }
            return NRect(l, t, r, b)
        }
    }
}

/**
 * Maps between PDF user space (origin bottom-left of the crop box, y up, unrotated)
 * and normalized display space (what the reader sees after /Rotate is applied).
 */
data class PageGeometry(
    val x0: Float, val y0: Float, val w: Float, val h: Float,
    /** Clockwise display rotation: 0, 90, 180 or 270. */
    val rotation: Int,
) {
    val displayW: Float get() = if (rotation % 180 == 0) w else h
    val displayH: Float get() = if (rotation % 180 == 0) h else w

    /** User space point to normalized display point. */
    fun toDisplay(ux: Float, uy: Float): Pair<Float, Float> {
        val dx = (ux - x0) / w
        val dy = 1f - (uy - y0) / h
        return when (rotation) {
            90 -> (1f - dy) to dx
            180 -> (1f - dx) to (1f - dy)
            270 -> dy to (1f - dx)
            else -> dx to dy
        }
    }

    /** Normalized display point to user space point. */
    fun toUser(nx: Float, ny: Float): Pair<Float, Float> {
        val (dx, dy) = when (rotation) {
            90 -> ny to (1f - nx)
            180 -> (1f - nx) to (1f - ny)
            270 -> (1f - ny) to nx
            else -> nx to ny
        }
        return (x0 + dx * w) to (y0 + (1f - dy) * h)
    }

    /** User space rectangle (any orientation) to a normalized display rectangle. */
    fun rectToDisplay(ux1: Float, uy1: Float, ux2: Float, uy2: Float): NRect {
        val pts = listOf(toDisplay(ux1, uy1), toDisplay(ux2, uy1), toDisplay(ux1, uy2), toDisplay(ux2, uy2))
        return NRect.bounding(pts)
    }

    /**
     * Matrix (a b c d e f) that maps display points measured in PDF points with y UP
     * (origin at the bottom-left of the page as displayed) into user space.
     */
    fun displayToUserMatrix(): FloatArray = when (rotation) {
        90 -> floatArrayOf(0f, 1f, -1f, 0f, x0 + w, y0)
        180 -> floatArrayOf(-1f, 0f, 0f, -1f, x0 + w, y0 + h)
        270 -> floatArrayOf(0f, -1f, 1f, 0f, x0, y0 + h)
        else -> floatArrayOf(1f, 0f, 0f, 1f, x0, y0)
    }
}
