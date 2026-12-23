package com.autoproduce.waterworld.vision

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.Gray
import com.autoproduce.waterworld.core.Match
import com.autoproduce.waterworld.core.Ncc
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.Rgb
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import kotlin.math.abs

enum class FarmScreen { BASE, WORLD, FARM_SEEDS, FARM_SICKLE, FARM_OTHER, UNKNOWN }

enum class PlotState { EMPTY, CROP, NONE }

data class PlotStats(val soil: Float, val green: Float, val gold: Float, val red: Float, val water: Float, val visible: Float, val gray: Float = 0f)

data class Plot(
    val i: Int,
    val j: Int,
    val center: PointF2,
    val state: PlotState,
    val stats: PlotStats,
    /** Coarse colour layout of the plot, used to notice when a crop changes stage. */
    val signature: IntArray,
) {
    val key: String get() = "$i,$j"
    /** Golden/red/orange produce dominating the plot: very likely ready to harvest. */
    val likelyRipe: Boolean get() = state == PlotState.CROP && (stats.gold >= 0.18f || stats.red >= 0.12f)
}

data class FarmFit(val anchor: PointF2, val score: Float, val scale: Float = 1f) {
    val origin: PointF2 get() = anchor + FarmVision.ORIGIN_FROM_ANCHOR * scale
    fun plotCenter(i: Int, j: Int): PointF2 =
        origin + FarmVision.DL * (i * scale) + FarmVision.DR * (j * scale)
}

/**
 * Farm ("Nông trại") screen understanding.
 *
 * The farm camera moves every time a plot is tapped, so plots are found by locating a static
 * landmark (the white silo next to the fields) with multi-scale template matching, then laying
 * the scaled isometric plot lattice over it. Calibrated on Redmi K20 Pro screenshots.
 */
class FarmVision(anchorW: Int, anchorH: Int, anchorPx: IntArray) {
    private data class ScaledTpl(val scale: Float, val coarse: Gray, val fine: Gray)
    private val templates: List<ScaledTpl>

    init {
        val cleanW = (anchorW * 0.80f).toInt().coerceAtLeast(16)
        val cleanPx = IntArray(cleanW * anchorH)
        for (y in 0 until anchorH) {
            System.arraycopy(anchorPx, y * anchorW, cleanPx, y * cleanW, cleanW)
        }
        templates = SCALES.map { sc ->
            ScaledTpl(
                scale = sc,
                coarse = Gray.from(cleanW, anchorH, cleanPx, 1f / sc, 8f),
                fine = Gray.from(cleanW, anchorH, cleanPx, 1f / sc, 4f),
            )
        }
    }

    // ------------------------------------------------------------------ screens

    fun screen(f: Frame): FarmScreen {
        val nav = f.mean(20f, f.yb(2292), 1060f, f.yb(2330))
        if (nav.near(BASE_NAV, 24)) {
            val worldTopLeft = f.frac(15f, 15f, 140f, 80f, 6f) { r, _, b -> b > 75 && b > r + 25 && r < 85 }
            return if (worldTopLeft >= 0.35f) FarmScreen.WORLD else FarmScreen.BASE
        }
        val farmNav = nav.b > nav.r + 35 && nav.r < 115 && nav.b < 175
        if (!farmNav) return FarmScreen.UNKNOWN
        if (seedSlotsLookLikeSacks(f) >= 4) return FarmScreen.FARM_SEEDS
        if (sickleVisible(f)) return FarmScreen.FARM_SICKLE
        return FarmScreen.FARM_OTHER
    }

    private fun sackColor(f: Frame, p: PointF2): Rgb = f.mean(p.x - 28, p.y - 28, p.x + 28, p.y + 28, 3f)

    private fun seedSlotsLookLikeSacks(f: Frame): Int =
        (0 until 6).count { val c = sackColor(f, seedSlot(f, it)); c.luma > 115 && c.r - c.b > -12 }

    fun sickleVisible(f: Frame): Boolean {
        val y0 = f.yb(1985); val y1 = f.yb(2105)
        val blade = f.frac(585f, y0, 650f, y1, 3f) { r, g, b -> r > 170 && g > 180 && b > 195 && abs(r - g) < 30 }
        // wooden handle: muted tan (~160,119,101) against the dimmed blue water
        val handle = f.frac(470f, f.yb(2020), 590f, f.yb(2130), 3f) { r, g, b -> r > 120 && r > b + 40 && r > g + 15 }
        return blade > 0.08f && handle > 0.05f
    }

    /** Seed slots 0..12 whose sack is coloured (seeds owned). Grey sacks are locked or empty: never touch them. */
    fun availableSeeds(f: Frame): List<Int> = (0 until SEED_SLOTS).filter { slot ->
        val c = sackColor(f, seedSlot(f, slot))
        c.luma > 105 && c.r - c.b > 15
    }

    fun seedSlot(f: Frame, slot: Int): PointF2 =
        PointF2(SEED_XS[slot % 6], f.yb(SEED_YS[slot / 6]))

    fun sicklePoint(f: Frame): PointF2 = PointF2(548f, f.yb(2050))

    // ------------------------------------------------------------------ lattice

    fun locate(f: Frame): FarmFit? {
        val maxY = f.yb(1830)
        val imgC = Gray.of(f, 8f, maxY)
        val candidates = templates.map { t -> t to Ncc.search(imgC, t.coarse) }
            .filter { (_, m) -> m.score >= 0.35f }
            .sortedByDescending { (_, m) -> m.score }
            .take(2)
        if (candidates.isEmpty()) return null

        val imgF = Gray.of(f, 4f, maxY)
        var bestMatch: Match? = null
        var bestScale = 1f
        for ((t, mC) in candidates) {
            val r = 5
            val cx = (mC.x / 4f).toInt()
            val cy = (mC.y / 4f).toInt()
            val mF = Ncc.search(imgF, t.fine, cx - r, cy - r, cx + r, cy + r)
            if (bestMatch == null || mF.score > bestMatch.score) {
                bestMatch = mF
                bestScale = t.scale
            }
        }
        val best = bestMatch ?: return null
        if (best.score < MIN_SCORE) return null
        return FarmFit(PointF2(best.x, best.y), best.score, bestScale)
    }

    fun plots(f: Frame, fit: FarmFit): List<Plot> {
        val out = ArrayList<Plot>()
        for (i in 0..4) for (j in 0..1) {
            val c = fit.plotCenter(i, j)
            val st = stats(f, c, fit.scale)
            val state = when {
                st.visible < 0.45f -> PlotState.NONE
                st.water > 0.42f -> PlotState.NONE
                st.gray > 0.45f -> PlotState.NONE
                st.soil >= 0.55f && st.green < 0.12f && st.gold < 0.10f -> PlotState.EMPTY
                else -> PlotState.CROP
            }
            out.add(Plot(i, j, c, state, st, signature(f, c, fit.scale)))
        }
        return out
    }

    private inline fun forDiamond(c: PointF2, scale: Float, step: Float, body: (Float, Float) -> Unit) {
        val hw = HALF_W * scale
        val hh = HALF_H * scale
        var dy = -hh
        while (dy <= hh) {
            var dx = -hw
            while (dx <= hw) {
                if (abs(dx) / hw + abs(dy) / hh <= 1f) body(c.x + dx, c.y + dy)
                dx += step
            }
            dy += step
        }
    }

    fun stats(f: Frame, c: PointF2, scale: Float = 1f): PlotStats {
        var n = 0; var vis = 0; var soil = 0; var grn = 0; var gold = 0; var red = 0; var water = 0; var gray = 0
        val maxY = f.yb(1840)
        val step = (5f * scale).coerceAtLeast(3f)
        forDiamond(c, scale, step) { x, y ->
            n++
            if (x < 0 || x >= Frame.REF_W || y < 0 || y >= maxY || f.masked(x, y)) return@forDiamond
            vis++
            val p = f.rgb(x, y)
            val r = red(p); val g = green(p); val b = blue(p)
            val isWater = b > r + 25 && b > g + 10
            if (r > g + 6 && g > b + 6 && r - b > 18 && r in 82..199) soil++ // incl. the darkened selected plot (~93,81,70)
            if (g > r + 15 && g > b + 5) grn++
            if (r > 200 && g > 150 && b < 90) gold++
            if (r > 170 && g < 120 && b < 100) red++
            if (isWater) water++
            else if (maxOf(r, g, b) - minOf(r, g, b) <= 24) gray++
        }
        val v = vis.coerceAtLeast(1).toFloat()
        return PlotStats(soil / v, grn / v, gold / v, red / v, water / v, vis.toFloat() / n.coerceAtLeast(1), gray / v)
    }

    fun signature(f: Frame, c: PointF2, scale: Float = 1f): IntArray {
        val out = IntArray(SIG_W * SIG_H * 3)
        val hw = HALF_W * scale
        val hh = HALF_H * scale
        for (gy in 0 until SIG_H) for (gx in 0 until SIG_W) {
            val x0 = c.x - hw * 0.6f + gx * (hw * 1.2f / SIG_W)
            val y0 = c.y - hh * 0.9f + gy * (hh * 1.4f / SIG_H)
            val m = f.mean(x0, y0, x0 + hw * 1.2f / SIG_W, y0 + hh * 1.4f / SIG_H, 4f)
            val k = (gy * SIG_W + gx) * 3
            out[k] = m.r; out[k + 1] = m.g; out[k + 2] = m.b
        }
        return out
    }

    /** A reference-space point inside the plot that is safe to tap (away from game HUD). */
    fun tapPoint(f: Frame, p: Plot, scale: Float = 1f): PointF2? {
        val candidates = listOf(
            PointF2(0f, 10f), PointF2(40f, 10f), PointF2(-40f, 10f), PointF2(70f, 0f), PointF2(-70f, 0f),
            PointF2(0f, 40f), PointF2(0f, -30f),
        )
        return candidates.map { p.center + it * scale }.firstOrNull { inSafeZone(f, it) }
    }

    fun inSafeZone(f: Frame, pt: PointF2): Boolean =
        pt.x in SAFE_X0..SAFE_X1 && pt.y in SAFE_Y0..f.yb(1800) && !f.masked(pt.x, pt.y)

    companion object {
        const val MIN_SCORE = 0.72f
        const val SEED_SLOTS = 13
        const val HALF_W = 140f
        const val HALF_H = 80f
        private const val SIG_W = 6
        private const val SIG_H = 4
        const val SAFE_X0 = 150f
        const val SAFE_X1 = 925f
        const val SAFE_Y0 = 300f

        /** Plot (0,0) centre relative to the silo template's top-left corner. */
        val ORIGIN_FROM_ANCHOR = PointF2(-184f, -150f)
        /** Isometric lattice steps: one plot down-left and one plot down-right. */
        val DL = PointF2(-177.7f, 109.4f)
        val DR = PointF2(170.6f, 106.9f)

        private val SCALES = floatArrayOf(0.60f, 0.65f, 0.72f, 0.80f, 0.90f, 1.00f)

        /** Bottom-anchored: the lowest plot must stay above the drawer on a short screen. */
        fun homeAnchor(f: Frame, scale: Float): PointF2 =
            if (scale <= 0.75f) PointF2(760f, f.yb(1100)) else PointF2(736f, f.yb(1300))

        private val BASE_NAV = Rgb(143, 143, 194)
        private val SEED_XS = floatArrayOf(108f, 280f, 450f, 620f, 792f, 963f)
        private val SEED_YS = intArrayOf(1913, 2072, 2230)

        fun signatureDistance(a: IntArray, b: IntArray): Float {
            if (a.size != b.size || a.isEmpty()) return 999f
            var s = 0L
            for (k in a.indices) s += abs(a[k] - b[k])
            return s.toFloat() / a.size
        }
    }
}
