package com.autoproduce.waterworld.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One captured screen image, independent of Android classes so the vision code runs in JVM unit tests.
 *
 * All vision code works in **reference coordinates**: the screen uniformly scaled to a width of
 * [REF_W] = 1080 px. Redmi K20 Pro and Samsung S25 FE (1080x2340) map 1:1; an HD+ (720 px) screen
 * or a half-resolution capture simply scales. [refH] is the screen height in that space, so a
 * taller/shorter phone keeps a correct aspect and bottom-anchored UI can be placed with [yb].
 */
class Frame(
    val width: Int,
    val height: Int,
    /** ARGB_8888 pixels, row-major. */
    val px: IntArray,
    val seq: Long = 0L,
) {
    /** Capture pixels per reference pixel. */
    val s: Float = width.toFloat() / REF_W
    val refH: Int = (height / s).roundToInt()

    /** Screen-space rectangle (reference coordinates) that vision must ignore, e.g. our own bubble. */
    var maskRef: RectI? = null

    fun cx(xRef: Float): Int = (xRef * s).toInt().coerceIn(0, width - 1)
    fun cy(yRef: Float): Int = (yRef * s).toInt().coerceIn(0, height - 1)

    fun rgb(xRef: Float, yRef: Float): Int = px[cy(yRef) * width + cx(xRef)]
    fun rgb(xRef: Int, yRef: Int): Int = rgb(xRef.toFloat(), yRef.toFloat())

    fun masked(xRef: Float, yRef: Float): Boolean = maskRef?.contains(xRef, yRef) == true

    /** Bottom-anchored y: a UI element at [yOn2340] on a 2340-tall reference screen. */
    fun yb(yOn2340: Float): Float = refH - (REF_H - yOn2340)
    fun yb(yOn2340: Int): Float = yb(yOn2340.toFloat())

    /** Centre-anchored y: a popup element at [yOn2340] on a 2340-tall reference screen (popups stay centred). */
    fun yc(yOn2340: Float): Float = yOn2340 + (refH - REF_H) / 2f
    fun yc(yOn2340: Int): Float = yc(yOn2340.toFloat())

    /** Mean colour of a reference-space box (sampled on a grid of [step] ref px). */
    fun mean(x0: Float, y0: Float, x1: Float, y1: Float, step: Float = 4f): Rgb {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                if (!masked(x, y)) {
                    val c = rgb(x, y)
                    r += red(c); g += green(c); b += blue(c); n++
                }
                x += step
            }
            y += step
        }
        n = max(1, n)
        return Rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** Fraction of sampled pixels in a box that satisfy [pred]. Masked pixels are skipped. */
    inline fun frac(x0: Float, y0: Float, x1: Float, y1: Float, step: Float = 4f, pred: (Int, Int, Int) -> Boolean): Float {
        var hit = 0; var n = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                if (!masked(x, y)) {
                    val c = rgb(x, y)
                    n++
                    if (pred(red(c), green(c), blue(c))) hit++
                }
                x += step
            }
            y += step
        }
        return if (n == 0) 0f else hit.toFloat() / n
    }

    companion object {
        const val REF_W = 1080
        const val REF_H = 2340
    }
}

data class Rgb(val r: Int, val g: Int, val b: Int) {
    fun near(o: Rgb, tol: Int): Boolean =
        kotlin.math.abs(r - o.r) <= tol && kotlin.math.abs(g - o.g) <= tol && kotlin.math.abs(b - o.b) <= tol
    val luma: Int get() = (299 * r + 587 * g + 114 * b) / 1000
}

data class PointF2(val x: Float, val y: Float) {
    operator fun plus(o: PointF2) = PointF2(x + o.x, y + o.y)
    operator fun minus(o: PointF2) = PointF2(x - o.x, y - o.y)
    operator fun times(k: Float) = PointF2(x * k, y * k)
    fun dist(o: PointF2): Float = kotlin.math.hypot((x - o.x).toDouble(), (y - o.y).toDouble()).toFloat()
}

data class RectI(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

@Suppress("NOTHING_TO_INLINE")
inline fun red(c: Int) = (c shr 16) and 0xFF
@Suppress("NOTHING_TO_INLINE")
inline fun green(c: Int) = (c shr 8) and 0xFF
@Suppress("NOTHING_TO_INLINE")
inline fun blue(c: Int) = c and 0xFF
