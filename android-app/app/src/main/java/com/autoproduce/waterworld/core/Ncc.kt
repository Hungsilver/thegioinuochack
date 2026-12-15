package com.autoproduce.waterworld.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Grayscale image where one pixel covers [refPerPx] reference pixels. */
class Gray(val w: Int, val h: Int, val v: FloatArray, val refPerPx: Float) {
    operator fun get(x: Int, y: Int): Float = v[y * w + x]

    companion object {
        /**
         * Box-averaged luma of an ARGB buffer. [capPerRef] = capture pixels per reference pixel
         * (Frame.s for screen captures, 1f for reference-size templates).
         */
        fun from(width: Int, height: Int, px: IntArray, capPerRef: Float, refPerPx: Float, maxRefY: Float = Float.MAX_VALUE): Gray {
            val step = refPerPx * capPerRef
            val outW = max(1, (width / step).toInt())
            val outH = max(1, (min(height.toFloat(), maxRefY * capPerRef) / step).toInt())
            val out = FloatArray(outW * outH)
            for (gy in 0 until outH) {
                val y0 = (gy * step).toInt()
                val y1 = min(height, max(y0 + 1, ((gy + 1) * step).toInt()))
                for (gx in 0 until outW) {
                    val x0 = (gx * step).toInt()
                    val x1 = min(width, max(x0 + 1, ((gx + 1) * step).toInt()))
                    var sum = 0f
                    var n = 0
                    for (y in y0 until y1) {
                        val row = y * width
                        for (x in x0 until x1) {
                            val c = px[row + x]
                            sum += 0.299f * red(c) + 0.587f * green(c) + 0.114f * blue(c)
                            n++
                        }
                    }
                    out[gy * outW + gx] = sum / max(1, n)
                }
            }
            return Gray(outW, outH, out, refPerPx)
        }

        fun of(frame: Frame, refPerPx: Float, maxRefY: Float = Float.MAX_VALUE): Gray =
            from(frame.width, frame.height, frame.px, frame.s, refPerPx, maxRefY)
    }
}

/** Match position: template top-left in reference coordinates, normalised cross-correlation score. */
data class Match(val x: Float, val y: Float, val score: Float)

object Ncc {
    /**
     * Exhaustive normalised cross-correlation of [tpl] over [img] (both at the same refPerPx),
     * limited to top-left positions in [gx0, gx1] x [gy0, gy1] (gray pixels, inclusive).
     */
    fun search(img: Gray, tpl: Gray, gx0: Int = 0, gy0: Int = 0, gx1: Int = img.w - tpl.w, gy1: Int = img.h - tpl.h): Match {
        val tw = tpl.w; val th = tpl.h; val tn = tw * th
        var tMean = 0.0
        for (v in tpl.v) tMean += v
        tMean /= tn
        val t = DoubleArray(tn) { tpl.v[it] - tMean }
        var tNorm = 0.0
        for (v in t) tNorm += v * v
        tNorm = sqrt(tNorm)
        if (tNorm < 1e-3) return Match(0f, 0f, -1f)

        val xa = gx0.coerceIn(0, max(0, img.w - tw)); val xb = gx1.coerceIn(0, max(0, img.w - tw))
        val ya = gy0.coerceIn(0, max(0, img.h - th)); val yb = gy1.coerceIn(0, max(0, img.h - th))
        var best = -2f; var bx = xa; var by = ya
        for (y in ya..yb) {
            for (x in xa..xb) {
                var s = 0.0; var ss = 0.0; var cross = 0.0
                var k = 0
                for (ty in 0 until th) {
                    val row = (y + ty) * img.w + x
                    for (tx in 0 until tw) {
                        val v = img.v[row + tx].toDouble()
                        s += v; ss += v * v; cross += v * t[k]
                        k++
                    }
                }
                val varSum = ss - s * s / tn
                if (varSum <= 4.0 * tn) continue
                val score = (cross / (sqrt(varSum) * tNorm)).toFloat()
                if (score > best) { best = score; bx = x; by = y }
            }
        }
        return Match(bx * img.refPerPx, by * img.refPerPx, best)
    }

    /**
     * Coarse-to-fine template search over a whole frame. [coarse] and [fine] are the template at
     * two pyramid levels (e.g. 8 and 4 ref px per gray px). Rows below [maxRefY] are ignored.
     */
    fun locate(frame: Frame, coarse: Gray, fine: Gray, maxRefY: Float): Match {
        val imgC = Gray.of(frame, coarse.refPerPx, maxRefY)
        val m1 = search(imgC, coarse)
        if (m1.score < 0.3f) return m1
        val imgF = Gray.of(frame, fine.refPerPx, maxRefY)
        val r = (coarse.refPerPx / fine.refPerPx * 2).toInt() + 1
        val cx = (m1.x / fine.refPerPx).toInt(); val cy = (m1.y / fine.refPerPx).toInt()
        return search(imgF, fine, cx - r, cy - r, cx + r, cy + r)
    }
}
