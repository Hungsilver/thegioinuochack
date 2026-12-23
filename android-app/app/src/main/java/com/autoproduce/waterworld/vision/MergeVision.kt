package com.autoproduce.waterworld.vision

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CellKind { EMPTY, CRATE, COBWEB, GENERATOR, ITEM, HIDDEN }

class Cell(
    val r: Int,
    val c: Int,
    val kind: CellKind,
    val hasCheck: Boolean = false,
    val selected: Boolean = false,
    /** 32x32 RGB thumbnail (only ITEM / COBWEB). */
    val thumb: FloatArray? = null,
    val fg: BooleanArray? = null,
    val fgCount: Int = 0,
    val meanR: Float = 0f,
    val meanG: Float = 0f,
    val meanB: Float = 0f,
    val hash: Long = 0L,
) {
    /** Thumbnail with the board colours flattened, made on first use by [MergeVision.rawDistance]. */
    internal var flat: FloatArray? = null
}

/** Vertical placement of the 9x7 board on this screen (device safe-area insets move it). */
data class BoardFit(val dy: Float, val score: Float, val coverage: Float) {
    val ok: Boolean get() = score >= MergeVision.MIN_FIT_SCORE && coverage >= MergeVision.MIN_FIT_COVERAGE
}

data class OrderButton(val slot: Int, val at: PointF2)

/**
 * Merge-2 ("Hợp nhất") board understanding: board alignment, cell classification, item similarity,
 * order buttons and the out-of-energy popup. Ported from the calibrated PC bot (auto_merge.py) and
 * made resolution/inset independent.
 */
class MergeVision {

    fun cellCenter(fit: BoardFit, r: Int, c: Int): PointF2 =
        PointF2(GRID_X0 + c * CELL + CELL / 2f, GRID_Y0 + fit.dy + r * CELL + CELL / 2f)

    // ------------------------------------------------------------------ board alignment

    /** Full search for the board's vertical offset. Returns the best fit (check [BoardFit.ok]). */
    fun fitBoard(f: Frame, hint: Float? = null): BoardFit {
        val centre = f.yc(0f) // the board is centred on the screen: -210 on a 16:9 phone
        val range = if (hint != null) (hint - 8f)..(hint + 8f) else (centre + DY_MIN)..(centre + DY_MAX)
        var best = BoardFit(0f, -2f, 0f)
        var dy = range.start
        val step = if (hint != null) 1f else 3f
        while (dy <= range.endInclusive) {
            val fit = scoreFit(f, dy)
            if (fit.score * min(1f, fit.coverage * 4f) > best.score * min(1f, best.coverage * 4f)) best = fit
            dy += step
        }
        if (hint == null && best.score > 0f) {
            var d = best.dy - 2f
            while (d <= best.dy + 2f) {
                val fit = scoreFit(f, d)
                if (fit.score > best.score) best = fit
                d += 1f
            }
        }
        return best
    }

    /**
     * Neighbouring board squares alternate dark/light blue. Sampling across every cell border and
     * checking the sign of the brightness step gives a score near +1 only when the grid is aligned;
     * a popup/dim overlay removes the blue squares entirely (coverage drops).
     */
    fun scoreFit(f: Frame, dy: Float): BoardFit {
        var total = 0; var valid = 0; var agree = 0; var disagree = 0
        val y0 = GRID_Y0 + dy
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val x = GRID_X0 + c * CELL
            val y = y0 + r * CELL
            val expectDarkFirst = (r + c) % 2 == 0
            // vertical border with the right neighbour
            if (c + 1 < COLS) for (t in T_SAMPLES) {
                total++
                val bx = x + CELL; val by = y + CELL * t
                val res = edge(f, bx - EDGE_OFF, by, bx + EDGE_OFF, by, expectDarkFirst)
                if (res != 0) { valid++; if (res > 0) agree++ else if (res < 0) disagree++ }
            }
            // horizontal border with the neighbour below
            if (r + 1 < ROWS) for (t in T_SAMPLES) {
                total++
                val bx = x + CELL * t; val by = y + CELL
                val res = edge(f, bx, by - EDGE_OFF, bx, by + EDGE_OFF, expectDarkFirst)
                if (res != 0) { valid++; if (res > 0) agree++ else if (res < 0) disagree++ }
            }
        }
        val score = if (valid == 0) -1f else (agree - disagree).toFloat() / valid
        return BoardFit(dy, score, valid.toFloat() / max(1, total))
    }

    /** +1 agree, -1 disagree, 2 = both background but no clear step (counts as valid, neutral), 0 = not background. */
    private fun edge(f: Frame, x1: Float, y1: Float, x2: Float, y2: Float, expectDarkFirst: Boolean): Int {
        if (f.masked(x1, y1) || f.masked(x2, y2)) return 0
        val a = f.rgb(x1, y1); val b = f.rgb(x2, y2)
        if (!isBoardBlue(a) || !isBoardBlue(b)) return 0
        val la = red(a) + green(a); val lb = red(b) + green(b)
        val d = la - lb
        if (abs(d) < 8) return 2
        val darkFirst = d < 0
        return if (darkFirst == expectDarkFirst) 1 else -1
    }

    private fun isBoardBlue(c: Int): Boolean {
        val r = red(c); val g = green(c); val b = blue(c)
        return b > 200 && b - r > 70 && g in 140..195 && r in 95..150
    }

    /** Bottom bar ("Kho Chứa" / "Quê Hương") visible and not dimmed by a popup. */
    fun bottomBarOk(f: Frame): Boolean {
        val kho = f.mean(15f, f.yb(2135), 155f, f.yb(2285), 6f)
        val que = f.mean(865f, f.yb(2135), 1065f, f.yb(2285), 6f)
        return (kho.r + kho.g + kho.b) / 3 > 105 && (que.r + que.g + que.b) / 3 > 105
    }

    fun isMergeScreen(f: Frame, fit: BoardFit): Boolean = fit.ok && bottomBarOk(f)

    // ------------------------------------------------------------------ cells

    fun classifyBoard(f: Frame, fit: BoardFit): Array<Array<Cell>> =
        Array(ROWS) { r -> Array(COLS) { c -> classifyCell(f, fit, r, c, true) } }

    fun cellKind(f: Frame, fit: BoardFit, r: Int, c: Int): CellKind = classifyCell(f, fit, r, c, false).kind

    private fun isCheckerBg(r: Int, g: Int, b: Int): Boolean {
        if (b <= 190 || g <= 130 || r >= 148) return false
        val dLight = abs(r - 127) + abs(g - 173) + abs(b - 233)
        val dDark = abs(r - 110) + abs(g - 154) + abs(b - 220)
        return min(dLight, dDark) < 42
    }

    private fun inBadge18(f: Frame, x: Float, y: Float): Boolean =
        x < BADGE_X_MAX && y in f.yc(BADGE_Y_MIN)..f.yc(BADGE_Y_MAX) // the game's age badge sits mid-screen

    fun classifyCell(f: Frame, fit: BoardFit, r: Int, c: Int, features: Boolean): Cell {
        val x0 = GRID_X0 + c * CELL
        val y0 = GRID_Y0 + fit.dy + r * CELL
        // Our own bubble over the cell: never act on what we cannot see.
        if (f.maskRef != null && (f.masked(x0 + 10, y0 + 10) || f.masked(x0 + 120, y0 + 10) ||
                f.masked(x0 + 10, y0 + 120) || f.masked(x0 + 120, y0 + 120) || f.masked(x0 + 66, y0 + 66))
        ) return Cell(r, c, CellKind.HIDDEN)
        val badge = x0 < BADGE_X_MAX && y0 + CELL >= f.yc(BADGE_Y_MIN) && y0 <= f.yc(BADGE_Y_MAX)

        fun px(dx: Int, dy: Int): Int = f.rgb(x0 + dx, y0 + dy)

        var innerN = 0; var innerBg = 0
        for (dy in 14 until 118 step 3) for (dx in 14 until 118 step 3) {
            if (badge && inBadge18(f, x0 + dx, y0 + dy)) continue
            innerN++
            val p = px(dx, dy)
            if (isCheckerBg(red(p), green(p), blue(p))) innerBg++
        }
        val bgRatio = if (innerN > 0) innerBg.toFloat() / innerN else 0f

        var tlN = 0; var tlNon = 0
        for (dy in 12 until 48 step 3) for (dx in 12 until 48 step 3) {
            if (badge && inBadge18(f, x0 + dx, y0 + dy)) continue
            tlN++
            val p = px(dx, dy)
            if (!isCheckerBg(red(p), green(p), blue(p))) tlNon++
        }
        val tlNonRatio = if (tlN > 0) tlNon.toFloat() / tlN else 0f

        var brN = 0; var brNon = 0; var lrN = 0; var lrYellow = 0
        for (dy in 84 until 124 step 2) for (dx in 84 until 124 step 2) {
            val p = px(dx, dy)
            val pr = red(p); val pg = green(p); val pb = blue(p)
            lrN++
            if (pr > 220 && pg > 195 && pb < 85) lrYellow++
            if (dx >= 92 && dy >= 92) { brN++; if (!isCheckerBg(pr, pg, pb)) brNon++ }
        }
        val brNonRatio = brNon.toFloat() / max(1, brN)
        val lrYellowRatio = lrYellow.toFloat() / max(1, lrN)

        var blN = 0; var blGreen = 0
        for (dy in 70 until 124 step 2) for (dx in 15 until 95 step 2) {
            blN++
            val p = px(dx, dy)
            val pr = red(p); val pg = green(p); val pb = blue(p)
            if (pg > 170 && pg - pr > 60 && pg - pb > 80) blGreen++
        }
        val hasCheck = blGreen.toFloat() / max(1, blN) > 0.035f

        var selA = 0; var selAN = 0; var selB = 0; var selBN = 0
        for (dy in 4 until 22 step 2) for (dx in 4 until 22 step 2) {
            selAN++
            val p = px(dx, dy)
            if (green(p) > 220 && red(p) < 130 && blue(p) > 130) selA++
        }
        for (dy in 110 until 128 step 2) for (dx in 110 until 128 step 2) {
            selBN++
            val p = px(dx, dy)
            if (green(p) > 220 && red(p) < 130 && blue(p) > 130) selB++
        }
        // A generator's bolt covers the bottom-right bracket, so the top-right one counts too (a neighbour's bracket only ever spills over the left edge).
        var selC = 0
        for (dy in 4 until 22 step 2) for (dx in 118 until 136 step 2) {
            val p = px(dx, dy)
            if (green(p) > 220 && red(p) < 130 && blue(p) > 130) selC++
        }
        val selected = selA.toFloat() / selAN > 0.08f && (selB.toFloat() / selBN > 0.08f || selC.toFloat() / selBN > 0.04f)

        // Generator first: the game's cyan selection brackets make a selected cell look "full" like a crate.
        val kind = when {
            bgRatio > 0.91f -> CellKind.EMPTY
            lrYellowRatio > 0.065f -> CellKind.GENERATOR
            tlNonRatio > 0.68f && brNonRatio > 0.85f && !selected -> CellKind.CRATE
            brNonRatio > 0.78f && tlNonRatio <= 0.68f -> CellKind.COBWEB
            else -> CellKind.ITEM
        }
        if (!features || (kind != CellKind.ITEM && kind != CellKind.COBWEB)) {
            return Cell(r, c, kind, hasCheck, selected)
        }

        // 32x32 thumbnail (4x4 ref-px boxes) + foreground mask
        val thumb = FloatArray(32 * 32 * 3)
        val fg = BooleanArray(32 * 32)
        var fgCount = 0
        var sr = 0f; var sg = 0f; var sb = 0f
        val sub = if (f.s >= 0.75f) 1 else 2 // ref-px step inside a box; 2 is enough at half-res capture
        for (ty in 0 until 32) for (tx in 0 until 32) {
            var ar = 0; var ag = 0; var ab = 0; var n = 0
            var oy = 0
            while (oy < 4) {
                var ox = 0
                while (ox < 4) {
                    val p = px(tx * 4 + ox, ty * 4 + oy)
                    ar += red(p); ag += green(p); ab += blue(p); n++
                    ox += sub
                }
                oy += sub
            }
            val mr = ar.toFloat() / n; val mg = ag.toFloat() / n; val mb = ab.toFloat() / n
            val idx = ty * 32 + tx
            thumb[idx * 3] = mr; thumb[idx * 3 + 1] = mg; thumb[idx * 3 + 2] = mb
            val inGeom = tx in 2..29 && ty in 2..29 && tx + ty <= 37
            val okBadge = !badge || !inBadge18(f, x0 + tx * 4 + 2, y0 + ty * 4 + 2)
            val bg = isCheckerBg(mr.roundToInt(), mg.roundToInt(), mb.roundToInt())
            val chk = mg > 165f && mg - mr > 55f && mg - mb > 70f
            if (inGeom && okBadge && !bg && !chk) {
                fg[idx] = true; fgCount++; sr += mr; sg += mg; sb += mb
            }
        }
        var hash = -3750763034362895579L
        val prime = 1099511628211L
        for (y in 0 until 32 step 4) for (x in 0 until 32 step 4) {
            val idx = y * 32 + x
            hash = (hash xor ((thumb[idx * 3].toInt() / 24) and 0xFF).toLong()) * prime
            hash = (hash xor ((thumb[idx * 3 + 1].toInt() / 24) and 0xFF).toLong()) * prime
            hash = (hash xor ((thumb[idx * 3 + 2].toInt() / 24) and 0xFF).toLong()) * prime
            hash = (hash xor (if (fg[idx]) 1L else 0L)) * prime
        }
        val d = max(1, fgCount).toFloat()
        return Cell(r, c, kind, hasCheck, selected, thumb, fg, fgCount, sr / d, sg / d, sb / d, hash)
    }

    // ------------------------------------------------------------------ similarity

    /** Returns (IoU, mean abs diff, colour diff) of the best small shift; IoU 0 means "different". */
    fun compare(a: Cell, b: Cell): Triple<Float, Float, Float> {
        val none = Triple(0f, 999f, 999f)
        if (a.fgCount < 8 || b.fgCount < 8) return none
        val ta = a.thumb ?: return none; val tb = b.thumb ?: return none
        val fa = a.fg ?: return none; val fb = b.fg ?: return none
        val ratio = min(a.fgCount, b.fgCount).toFloat() / max(a.fgCount, b.fgCount)
        if (ratio < 0.55f) return none
        val meanDiff = (abs(a.meanR - b.meanR) + abs(a.meanG - b.meanG) + abs(a.meanB - b.meanB)) / 3f
        if (meanDiff > 24f) return none

        var bestIou = 0f; var bestMad = 999f; var bestCd = 999f; var bestScore = -999f
        fun eval(dy: Int, dx: Int): Boolean {
            var union = 0; var inter = 0; var mad = 0f
            var ar = 0f; var ag = 0f; var ab = 0f; var br = 0f; var bg = 0f; var bb = 0f
            for (y in 0 until 32) {
                val sy = (y - dy) and 31
                for (x in 0 until 32) {
                    val sx = (x - dx) and 31
                    val ia = y * 32 + x; val ib = sy * 32 + sx
                    val ma = fa[ia]; val mb = fb[ib]
                    if (ma || mb) union++
                    if (ma && mb) {
                        inter++
                        val oa = ia * 3; val ob = ib * 3
                        mad += abs(ta[oa] - tb[ob]) + abs(ta[oa + 1] - tb[ob + 1]) + abs(ta[oa + 2] - tb[ob + 2])
                        ar += ta[oa]; ag += ta[oa + 1]; ab += ta[oa + 2]
                        br += tb[ob]; bg += tb[ob + 1]; bb += tb[ob + 2]
                    }
                }
            }
            if (union == 0 || inter < 8) return false
            val iou = inter.toFloat() / union
            if (dy == 0 && dx == 0 && iou < 0.35f) return true
            if (iou < 0.55f) return false
            val m = mad / (inter * 3f)
            val cd = (abs(ar - br) + abs(ag - bg) + abs(ab - bb)) / (inter * 3f)
            val score = iou * 100f - m - cd * 0.5f
            if (score > bestScore) { bestScore = score; bestIou = iou; bestMad = m; bestCd = cd }
            return dy == 0 && dx == 0 && iou >= 0.84f && m <= 12f && cd <= 8f
        }
        if (eval(0, 0)) return Triple(bestIou, bestMad, bestCd)
        for (dy in -2..2) for (dx in -2..2) if (dy != 0 || dx != 0) eval(dy, dx)
        return Triple(bestIou, bestMad, bestCd)
    }

    /**
     * Mask-free similarity for items whose colours are close to the board's blue (crystals, water…):
     * board-coloured pixels are flattened to one neutral colour in both thumbnails, then the mean
     * absolute difference over the cell interior is taken at the best ±2 shift. Lower = more alike.
     */
    fun rawDistance(a: Cell, b: Cell): Float {
        val ta = a.thumb ?: return 999f; val tb = b.thumb ?: return 999f
        val va = a.flat ?: flatten(ta).also { a.flat = it }
        val vb = b.flat ?: flatten(tb).also { b.flat = it }
        var best = 999f
        val n = 26 * 26 * 3
        for (dy in -2..2) for (dx in -2..2) {
            var sum = 0f
            for (y in 3..28) {
                var oa = (y * 32 + 3) * 3
                var ob = ((y - dy) * 32 + 3 - dx) * 3
                repeat(26 * 3) { sum += abs(va[oa++] - vb[ob++]) }
                if (sum >= best * n) break // cannot beat the best shift any more
            }
            best = min(best, sum / n)
        }
        return best
    }

    private fun flatten(t: FloatArray): FloatArray {
        val out = t.copyOf()
        for (k in 0 until 32 * 32) {
            if (isCheckerBg(t[k * 3].roundToInt(), t[k * 3 + 1].roundToInt(), t[k * 3 + 2].roundToInt())) for (ch in 0..2) out[k * 3 + ch] = NEUTRAL[ch]
        }
        return out
    }

    // ------------------------------------------------------------------ orders & popups

    /** The teal "Đáp Ứng" buttons. The ticks on single items are lime (red ≈ 155), the ring of our own bubble is masked. */
    fun readyOrders(f: Frame, fit: BoardFit): List<OrderButton> {
        val out = ArrayList<OrderButton>(3)
        for ((slot, rect) in ORDER_SLOTS.withIndex()) {
            val x0 = rect[0]; val y0 = rect[1] + fit.dy; val x1 = rect[2]; val y1 = rect[3] + fit.dy
            var n = 0; var g = 0; var sx = 0f; var sy = 0f
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    val p = f.rgb(x, y)
                    n++
                    val pr = red(p); val pg = green(p); val pb = blue(p)
                    if (pg > 165 && pr < 100 && pg - pb > 50 && !f.masked(x, y)) { g++; sx += x; sy += y }
                    x += 2f
                }
                y += 2f
            }
            if (n > 0 && g.toFloat() / n >= 0.02f) out.add(OrderButton(slot, PointF2(sx / g, sy / g)))
        }
        return out
    }

    /**
     * The "Mua Thể Lực" (buy energy) popup that appears when energy runs out. Returns its close-X
     * position, or null. Only the X is ever tapped: the popup's other buttons cost diamonds/money.
     */
    fun energyPopupClose(f: Frame): PointF2? {
        var y = f.yc(350f)
        val yMax = min(f.refH - 600f, 1300f)
        while (y < yMax) {
            // A thin strip: the clean purple above the title, however long that is.
            val header = f.frac(60f, y, 900f, y + 16f, 8f) { r, g, b -> abs(r - 105) < 22 && abs(g - 97) < 22 && abs(b - 200) < 26 }
            if (header > 0.7f) {
                // Header found; the X is white on the right of the same band.
                // Aim at its middle, the row with the most white.
                var best = 0.18f; var at: PointF2? = null
                for (dy in 0..100 step 10) {
                    val cy = y + dy
                    val white = f.frac(965f, cy - 28f, 1025f, cy + 28f, 3f) { r, g, b -> r > 205 && g > 200 && b > 235 }
                    val purpleLeft = f.mean(60f, cy - 10f, 300f, cy + 10f, 8f)
                    if (white > best && abs(purpleLeft.b - 200) < 30 && purpleLeft.b > purpleLeft.r + 60) {
                        best = white; at = PointF2(995f, cy)
                    }
                }
                return at
            }
            y += 8f
        }
        return null
    }

    /**
     * Fingerprint of the diamond counter (white digits on the top HUD). The bot compares it on every
     * verified board frame: if the number changes, something spent diamonds and the bot stops.
     */
    fun diamondSig(f: Frame): BooleanArray = digitSig(f, 530f, 30f, 705f, 82f, 3f)

    /** Fingerprint of the energy counter: it changes in the very frame a generator spends energy. */
    fun energySig(f: Frame): BooleanArray = digitSig(f, 130f, 26f, 250f, 68f, 2f)

    /** How many digits the energy counter shows: under 2 means (nearly) empty. */
    fun energyDigits(f: Frame): Int {
        val sig = energySig(f)
        val cols = 60 // 120 ref px sampled every 2
        var n = 0; var run = 0
        for (x in 0..cols) {
            val lit = x < cols && (x until sig.size step cols).count { sig[it] } >= 2
            if (lit) run++ else { if (run >= 2) n++; run = 0 }
        }
        return n
    }

    /** Brightness of the bottom bar; any popup dims it, so an unchanged value means nothing opened. */
    fun barLevel(f: Frame): Int {
        val kho = f.mean(15f, f.yb(2135), 155f, f.yb(2285), 6f)
        val que = f.mean(865f, f.yb(2135), 1065f, f.yb(2285), 6f)
        return kho.r + kho.g + kho.b + que.r + que.g + que.b
    }

    private fun digitSig(f: Frame, x0: Float, y0: Float, x1: Float, y1: Float, step: Float): BooleanArray {
        val out = ArrayList<Boolean>()
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val p = f.rgb(x, y)
                val r = red(p); val g = green(p); val b = blue(p)
                out.add(r > 215 && g > 215 && b > 215)
                x += step
            }
            y += step
        }
        return out.toBooleanArray()
    }

    companion object {
        /** Share of differing digit pixels that means "the diamond number changed". */
        fun diamondChanged(a: BooleanArray, b: BooleanArray): Boolean {
            if (a.size != b.size) return true
            var diff = 0; var on = 0
            for (k in a.indices) { if (a[k] != b[k]) diff++; if (a[k] || b[k]) on++ }
            return on > 0 && diff.toFloat() / on > 0.18f
        }

        /** A changed number: one digit flips far more pixels than capture noise. */
        fun digitsChanged(a: BooleanArray, b: BooleanArray): Boolean = a.indices.count { a[it] != b[it] } >= 14

        private val NEUTRAL = floatArrayOf(120f, 168f, 228f)
        const val ROWS = 9
        const val COLS = 7
        const val GRID_X0 = 75f
        const val GRID_Y0 = 660f
        const val CELL = 132.28f
        const val DY_MIN = -120f
        const val DY_MAX = 250f
        const val MIN_FIT_SCORE = 0.5f
        const val MIN_FIT_COVERAGE = 0.10f
        private const val EDGE_OFF = 9f
        private val T_SAMPLES = floatArrayOf(0.12f, 0.88f)
        private const val BADGE_X_MAX = 108f
        private const val BADGE_Y_MIN = 1080f
        private const val BADGE_Y_MAX = 1250f
        private val ORDER_SLOTS = listOf(
            floatArrayOf(10f, 380f, 315f, 595f),
            floatArrayOf(335f, 380f, 665f, 595f),
            floatArrayOf(675f, 380f, 1005f, 595f),
        )

        /** Board area for drags (reference coords, before applying the fit offset). */
        val BOARD_TOP get() = GRID_Y0
        val BOARD_BOTTOM get() = GRID_Y0 + ROWS * CELL
    }
}
