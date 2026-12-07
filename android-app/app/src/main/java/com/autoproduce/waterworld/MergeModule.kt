package com.autoproduce.waterworld

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Merge-2 ('Hợp nhất') automation module:
 * - Zero-diamond firewall (strictly uses AutoTouchService.tapMergeSafe & dragMergeSafe).
 * - Checks HUD anchors before every action and between every generator tap.
 * - Batch-merges disjoint pairs, prioritizes cobweb unlocks near crates, preserves
 *   single green-checkmark order items, and delivers completed orders automatically.
 */
class MergeModule : AutomationModule {
    override val id: String = "merge"
    override val displayName: String = "Hợp Nhất (Merge-2)"

    override fun isEnabled(settings: BotSettings): Boolean = settings.enableMergeModule

    enum class CellKind { EMPTY, CRATE, COBWEB, GENERATOR, ITEM }

    data class CellInfo(
        val r: Int,
        val c: Int,
        val kind: CellKind,
        val hasCheckmark: Boolean = false,
        val isSelected: Boolean = false,
        val smallRgb: FloatArray? = null, // 32*32*3 = 3072
        val fgMask: BooleanArray? = null, // 32*32 = 1024
        val fgCount: Int = 0,
        val meanR: Float = 0f,
        val meanG: Float = 0f,
        val meanB: Float = 0f,
        val sigHash: Long = 0L,
    )

    data class MergePair(
        val kind: String, // "COBWEB" or "ITEM"
        val a: CellInfo,
        val b: CellInfo,
        val mad: Float,
    )

    private data class PairKey(val h1: Long, val h2: Long)

    private data class OrderButton(
        val slotIdx: Int,
        val refX: Int,
        val refY: Int,
        val sig: Long,
    )

    private fun refCenterX(c: Int): Int = (GRID_X0 + c * CELL_STEP + CELL_SIZE * 0.5f).roundToInt()
    private fun refCenterY(r: Int): Int = (GRID_Y0 + r * CELL_STEP + CELL_SIZE * 0.5f).roundToInt()

    private fun isCheckerboardBg(r: Int, g: Int, b: Int): Boolean {
        if (b <= 190 || g <= 130 || r >= 148) return false
        val dLight = abs(r - 127) + abs(g - 173) + abs(b - 233)
        val dDark = abs(r - 110) + abs(g - 154) + abs(b - 220)
        return min(dLight, dDark) < 42
    }

    private fun readRefBox(bmp: Bitmap, rx1: Int, ry1: Int, rx2: Int, ry2: Int): IntArray {
        val sx = bmp.width.toFloat() / FactoryVision.REF_W
        val sy = bmp.height.toFloat() / FactoryVision.REF_H
        val x1 = (rx1 * sx).roundToInt().coerceIn(0, bmp.width - 1)
        val y1 = (ry1 * sy).roundToInt().coerceIn(0, bmp.height - 1)
        val x2 = (rx2 * sx).roundToInt().coerceIn(x1 + 1, bmp.width)
        val y2 = (ry2 * sy).roundToInt().coerceIn(y1 + 1, bmp.height)
        val w = x2 - x1
        val h = y2 - y1
        val out = IntArray(w * h)
        bmp.getPixels(out, 0, w, x1, y1, w, h)
        return out
    }

    fun isMergeScreen(bmp: Bitmap): Pair<Boolean, String> {
        if (bmp.width < 720 || bmp.height < 1280) {
            return false to "Kích thước màn hình lạ: ${bmp.width}x${bmp.height}"
        }

        // 1. Top-left (i) button has bright blue/lavender tone
        val topI = readRefBox(bmp, 10, 10, 68, 72)
        var sumBlue = 0L
        for (px in topI) sumBlue += Color.blue(px)
        if (sumBlue.toFloat() / topI.size < 140f) {
            return false to "Mất nút (i) góc trên trái (có thể đang mở popup)"
        }

        // 2. Yellow energy bolt icon (85, 10, 140, 75)
        val bolt = readRefBox(bmp, 85, 10, 140, 75)
        var yellowBolt = 0
        for (px in bolt) {
            if (Color.red(px) > 200 && Color.green(px) > 180 && Color.blue(px) < 95) yellowBolt++
        }
        if (yellowBolt.toFloat() / bolt.size < 0.05f) {
            return false to "Không thấy tia sét Thể Lực (màn hình bị che hoặc đã thoát)"
        }

        // 3. Blue diamond icon (460, 12, 520, 72)
        val diam = readRefBox(bmp, 460, 12, 520, 72)
        var blueDiam = 0
        for (px in diam) {
            val r = Color.red(px)
            val b = Color.blue(px)
            if (b > 170 && (b - r) > 35) blueDiam++
        }
        if (blueDiam.toFloat() / diam.size < 0.05f) {
            return false to "Không thấy biểu tượng Kim Cương trên HUD"
        }

        // 4. Bottom buttons: Kho Chứa (15, 2135, 155, 2285) and Quê Hương (865, 2135, 1065, 2285)
        val kho = readRefBox(bmp, 15, 2135, 155, 2285)
        val que = readRefBox(bmp, 865, 2135, 1065, 2285)
        var khoSum = 0L
        for (px in kho) khoSum += Color.red(px) + Color.green(px) + Color.blue(px)
        var queSum = 0L
        for (px in que) queSum += Color.red(px) + Color.green(px) + Color.blue(px)
        val khoMean = khoSum.toFloat() / (kho.size * 3)
        val queMean = queSum.toFloat() / (que.size * 3)
        if (khoMean < 110f || queMean < 110f) {
            return false to "Thanh nút dưới bị tối/che bởi popup"
        }

        return true to "ok"
    }

    private fun isInsideBadge18(refX: Int, refY: Int): Boolean =
        refX < BADGE18_X_MAX && refY in BADGE18_Y_MIN..BADGE18_Y_MAX

    private fun classifyCell(
        gridPixels: IntArray,
        gridW: Int,
        gridH: Int,
        gx0: Int,
        gy0: Int,
        scaleX: Float,
        scaleY: Float,
        r: Int,
        c: Int,
        computeFeatures: Boolean = true,
    ): CellInfo {
        val refX0 = (GRID_X0 + c * CELL_STEP).roundToInt()
        val refY0 = (GRID_Y0 + r * CELL_STEP).roundToInt()

        fun samplePx(dx: Int, dy: Int): Int {
            val sx = ((refX0 + dx) * scaleX).roundToInt() - gx0
            val sy = ((refY0 + dy) * scaleY).roundToInt() - gy0
            val cx = sx.coerceIn(0, gridW - 1)
            val cy = sy.coerceIn(0, gridH - 1)
            return gridPixels[cy * gridW + cx]
        }

        val checkBadge = refX0 < BADGE18_X_MAX && (refY0 + CELL_SIZE) >= BADGE18_Y_MIN && refY0 <= BADGE18_Y_MAX

        // Inner region [14..118) with step 2 for fast empty check
        var innerTotal = 0
        var innerBg = 0
        for (dy in 14 until 118 step 2) {
            val ry = refY0 + dy
            for (dx in 14 until 118 step 2) {
                val rx = refX0 + dx
                if (checkBadge && isInsideBadge18(rx, ry)) continue
                innerTotal++
                val px = samplePx(dx, dy)
                if (isCheckerboardBg(Color.red(px), Color.green(px), Color.blue(px))) innerBg++
            }
        }
        val bgRatio = if (innerTotal > 0) innerBg.toFloat() / innerTotal else 0f

        // Top-left quadrant [12..48)
        var tlTotal = 0
        var tlNonBlue = 0
        for (dy in 12 until 48 step 2) {
            val ry = refY0 + dy
            for (dx in 12 until 48 step 2) {
                val rx = refX0 + dx
                if (checkBadge && isInsideBadge18(rx, ry)) continue
                tlTotal++
                val px = samplePx(dx, dy)
                if (!isCheckerboardBg(Color.red(px), Color.green(px), Color.blue(px))) tlNonBlue++
            }
        }
        val tlNonBlueRatio = if (tlTotal > 0) tlNonBlue.toFloat() / tlTotal else 0f

        // Bottom-right cobweb triangle [92..124)
        var brTotal = 0
        var brNonBlue = 0
        for (dy in 92 until 124 step 2) {
            for (dx in 92 until 124 step 2) {
                brTotal++
                val px = samplePx(dx, dy)
                if (!isCheckerboardBg(Color.red(px), Color.green(px), Color.blue(px))) brNonBlue++
            }
        }
        val brNonBlueRatio = brNonBlue.toFloat() / max(1, brTotal)

        // Bottom-right generator lightning bolt [84..124)
        var lrTotal = 0
        var lrYellow = 0
        for (dy in 84 until 124 step 2) {
            for (dx in 84 until 124 step 2) {
                lrTotal++
                val px = samplePx(dx, dy)
                if (Color.red(px) > 220 && Color.green(px) > 195 && Color.blue(px) < 85) lrYellow++
            }
        }
        val lrYellowRatio = lrYellow.toFloat() / max(1, lrTotal)

        // Green checkmark in [70..124, 15..95)
        var blTotal = 0
        var blGreen = 0
        for (dy in 70 until 124 step 2) {
            for (dx in 15 until 95 step 2) {
                blTotal++
                val px = samplePx(dx, dy)
                val pr = Color.red(px)
                val pg = Color.green(px)
                val pb = Color.blue(px)
                if (pg > 170 && (pg - pr) > 60 && (pg - pb) > 80) blGreen++
            }
        }
        val hasChk = (blGreen.toFloat() / max(1, blTotal)) > 0.035f

        // Cyan-green selection brackets at corners
        var tlSelCnt = 0
        var tlSelTot = 0
        for (dy in 4 until 22 step 2) {
            for (dx in 4 until 22 step 2) {
                tlSelTot++
                val px = samplePx(dx, dy)
                if (Color.green(px) > 220 && Color.red(px) < 130 && Color.blue(px) > 130) tlSelCnt++
            }
        }
        var brSelCnt = 0
        var brSelTot = 0
        for (dy in 110 until 128 step 2) {
            for (dx in 110 until 128 step 2) {
                brSelTot++
                val px = samplePx(dx, dy)
                if (Color.green(px) > 220 && Color.red(px) < 130 && Color.blue(px) > 130) brSelCnt++
            }
        }
        val isSel = (tlSelCnt.toFloat() / max(1, tlSelTot) > 0.08f) &&
            (brSelCnt.toFloat() / max(1, brSelTot) > 0.08f)

        val kind = when {
            bgRatio > 0.91f -> CellKind.EMPTY
            tlNonBlueRatio > 0.68f && brNonBlueRatio > 0.85f -> CellKind.CRATE
            lrYellowRatio > 0.065f -> CellKind.GENERATOR
            brNonBlueRatio > 0.78f && tlNonBlueRatio <= 0.68f -> CellKind.COBWEB
            else -> CellKind.ITEM
        }

        if (!computeFeatures || (kind != CellKind.ITEM && kind != CellKind.COBWEB)) {
            return CellInfo(r = r, c = c, kind = kind, hasCheckmark = hasChk, isSelected = isSel)
        }

        // Fast 4x4 box-averaged 32x32 RGB feature extraction
        val smallRgb = FloatArray(32 * 32 * 3)
        val fgMask = BooleanArray(32 * 32)
        var fgCnt = 0
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f

        for (y32 in 0 until 32) {
            val baseDy = y32 * 4
            for (x32 in 0 until 32) {
                val baseDx = x32 * 4
                var sr = 0
                var sg = 0
                var sb = 0
                for (oy in 0 until 4) {
                    for (ox in 0 until 4) {
                        val px = samplePx(baseDx + ox, baseDy + oy)
                        sr += Color.red(px)
                        sg += Color.green(px)
                        sb += Color.blue(px)
                    }
                }
                val mr = sr / 16f
                val mg = sg / 16f
                val mb = sb / 16f
                val idx = y32 * 32 + x32
                val off = idx * 3
                smallRgb[off] = mr
                smallRgb[off + 1] = mg
                smallRgb[off + 2] = mb

                val inGeom = x32 in 2..29 && y32 in 2..29 && (x32 + y32) <= 37
                val validBadge = !checkBadge || !isInsideBadge18(refX0 + baseDx + 2, refY0 + baseDy + 2)
                val bg = isCheckerboardBg(mr.roundToInt(), mg.roundToInt(), mb.roundToInt())
                val chk = mg > 165f && (mg - mr) > 55f && (mg - mb) > 70f
                if (inGeom && validBadge && !bg && !chk) {
                    fgMask[idx] = true
                    fgCnt++
                    sumR += mr
                    sumG += mg
                    sumB += mb
                }
            }
        }

        // Coarse 64-bit FNV-1a visual hash over 8x8 downsampled grid
        var hash = -3750763034362895579L // 0xcbf29ce484222325
        val fnvPrime = 1099511628211L
        for (y in 0 until 32 step 4) {
            for (x in 0 until 32 step 4) {
                val idx = y * 32 + x
                val off = idx * 3
                val qR = (smallRgb[off].toInt() / 24) and 0xFF
                val qG = (smallRgb[off + 1].toInt() / 24) and 0xFF
                val qB = (smallRgb[off + 2].toInt() / 24) and 0xFF
                val fgBit = if (fgMask[idx]) 1 else 0
                hash = (hash xor qR.toLong()) * fnvPrime
                hash = (hash xor qG.toLong()) * fnvPrime
                hash = (hash xor qB.toLong()) * fnvPrime
                hash = (hash xor fgBit.toLong()) * fnvPrime
            }
        }

        val denom = max(1, fgCnt).toFloat()
        return CellInfo(
            r = r,
            c = c,
            kind = kind,
            hasCheckmark = hasChk,
            isSelected = isSel,
            smallRgb = smallRgb,
            fgMask = fgMask,
            fgCount = fgCnt,
            meanR = sumR / denom,
            meanG = sumG / denom,
            meanB = sumB / denom,
            sigHash = hash,
        )
    }

    private fun readGridRegion(bmp: Bitmap): Triple<IntArray, Int, IntArray> {
        val scaleX = bmp.width.toFloat() / FactoryVision.REF_W
        val scaleY = bmp.height.toFloat() / FactoryVision.REF_H
        val gx0 = (GRID_X0 * scaleX).roundToInt().coerceIn(0, bmp.width - 1)
        val gy0 = (GRID_Y0 * scaleY).roundToInt().coerceIn(0, bmp.height - 1)
        val gx1 = ((GRID_X0 + COLS * CELL_STEP + 2) * scaleX).roundToInt().coerceIn(gx0 + 1, bmp.width)
        val gy1 = ((GRID_Y0 + ROWS * CELL_STEP + 2) * scaleY).roundToInt().coerceIn(gy0 + 1, bmp.height)
        val gw = gx1 - gx0
        val gh = gy1 - gy0
        val pixels = IntArray(gw * gh)
        bmp.getPixels(pixels, 0, gw, gx0, gy0, gw, gh)
        return Triple(pixels, gw, intArrayOf(gh, gx0, gy0))
    }

    fun classifyBoard(bmp: Bitmap): Array<Array<CellInfo>> {
        val scaleX = bmp.width.toFloat() / FactoryVision.REF_W
        val scaleY = bmp.height.toFloat() / FactoryVision.REF_H
        val (pixels, gw, meta) = readGridRegion(bmp)
        val gh = meta[0]
        val gx0 = meta[1]
        val gy0 = meta[2]
        return Array(ROWS) { r ->
            Array(COLS) { c ->
                classifyCell(pixels, gw, gh, gx0, gy0, scaleX, scaleY, r, c, computeFeatures = true)
            }
        }
    }

    private fun isCellKind(bmp: Bitmap, r: Int, c: Int, expected: CellKind): Boolean {
        val scaleX = bmp.width.toFloat() / FactoryVision.REF_W
        val scaleY = bmp.height.toFloat() / FactoryVision.REF_H
        val refX0 = (GRID_X0 + c * CELL_STEP).roundToInt()
        val refY0 = (GRID_Y0 + r * CELL_STEP).roundToInt()
        val gx0 = (refX0 * scaleX).roundToInt().coerceIn(0, bmp.width - 1)
        val gy0 = (refY0 * scaleY).roundToInt().coerceIn(0, bmp.height - 1)
        val gx1 = ((refX0 + CELL_SIZE) * scaleX).roundToInt().coerceIn(gx0 + 1, bmp.width)
        val gy1 = ((refY0 + CELL_SIZE) * scaleY).roundToInt().coerceIn(gy0 + 1, bmp.height)
        val gw = gx1 - gx0
        val gh = gy1 - gy0
        val pixels = IntArray(gw * gh)
        bmp.getPixels(pixels, 0, gw, gx0, gy0, gw, gh)
        return classifyCell(pixels, gw, gh, gx0, gy0, scaleX, scaleY, r, c, computeFeatures = false).kind == expected
    }

    /** Returns Triple(bestIoU, bestMad, colorMeanDiff). */
    private fun compareItems(a: CellInfo, b: CellInfo): Triple<Float, Float, Float> {
        if (a.fgCount < 8 || b.fgCount < 8) return Triple(0f, 999f, 999f)
        val sa = a.smallRgb ?: return Triple(0f, 999f, 999f)
        val sb = b.smallRgb ?: return Triple(0f, 999f, 999f)
        val fga = a.fgMask ?: return Triple(0f, 999f, 999f)
        val fgb = b.fgMask ?: return Triple(0f, 999f, 999f)

        val ratio = min(a.fgCount, b.fgCount).toFloat() / max(a.fgCount, b.fgCount)
        if (ratio < 0.55f) return Triple(0f, 999f, 999f)
        val meanDiff = (abs(a.meanR - b.meanR) + abs(a.meanG - b.meanG) + abs(a.meanB - b.meanB)) / 3f
        if (meanDiff > 24f) return Triple(0f, 999f, 999f)

        var bestIou = 0f
        var bestMad = 999f
        var bestCdiff = 999f
        var bestScore = -999f

        fun evalShift(dy: Int, dx: Int): Boolean {
            var union = 0
            var inter = 0
            var madSum = 0f
            var ar = 0f; var ag = 0f; var ab = 0f
            var br = 0f; var bg = 0f; var bb = 0f

            for (y in 0 until 32) {
                val sy = (y - dy) and 31
                val rowA = y * 32
                val rowB = sy * 32
                for (x in 0 until 32) {
                    val sx = (x - dx) and 31
                    val ia = rowA + x
                    val ib = rowB + sx
                    val ma = fga[ia]
                    val mb = fgb[ib]
                    if (ma || mb) union++
                    if (ma && mb) {
                        inter++
                        val oa = ia * 3
                        val ob = ib * 3
                        val a0 = sa[oa]; val a1 = sa[oa + 1]; val a2 = sa[oa + 2]
                        val b0 = sb[ob]; val b1 = sb[ob + 1]; val b2 = sb[ob + 2]
                        madSum += abs(a0 - b0) + abs(a1 - b1) + abs(a2 - b2)
                        ar += a0; ag += a1; ab += a2
                        br += b0; bg += b1; bb += b2
                    }
                }
            }
            if (union == 0 || inter < 8) return false
            val iou = inter.toFloat() / union
            if (dy == 0 && dx == 0 && iou < 0.35f) return true // abort remaining shifts too
            if (iou < 0.55f) return false

            val mad = madSum / (inter * 3f)
            val cdiff = (abs(ar - br) + abs(ag - bg) + abs(ab - bb)) / (inter * 3f)
            val score = iou * 100f - mad - cdiff * 0.5f
            if (score > bestScore) {
                bestScore = score
                bestIou = iou
                bestMad = mad
                bestCdiff = cdiff
            }
            return (dy == 0 && dx == 0 && iou >= 0.84f && mad <= 12f && cdiff <= 8f)
        }

        // (0, 0) fast path
        if (evalShift(0, 0)) {
            return Triple(bestIou, bestMad, bestCdiff)
        }

        for (dy in -2..2) {
            for (dx in -2..2) {
                if (dy == 0 && dx == 0) continue
                evalShift(dy, dx)
            }
        }
        return Triple(bestIou, bestMad, bestCdiff)
    }

    private fun crateNeighborsCount(board: Array<Array<CellInfo>>, r: Int, c: Int): Int {
        var cnt = 0
        if (r > 0 && board[r - 1][c].kind == CellKind.CRATE) cnt++
        if (r + 1 < ROWS && board[r + 1][c].kind == CellKind.CRATE) cnt++
        if (c > 0 && board[r][c - 1].kind == CellKind.CRATE) cnt++
        if (c + 1 < COLS && board[r][c + 1].kind == CellKind.CRATE) cnt++
        return cnt
    }

    private fun findDisjointMerges(
        board: Array<Array<CellInfo>>,
        nonMergeableDirected: Set<PairKey>,
        nonMergeableUndirected: Set<PairKey>,
    ): List<MergePair> {
        val items = ArrayList<CellInfo>(32)
        val cobwebs = ArrayList<CellInfo>(24)
        var emptyCnt = 0
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                val cell = board[r][c]
                when (cell.kind) {
                    CellKind.ITEM -> items.add(cell)
                    CellKind.COBWEB -> cobwebs.add(cell)
                    CellKind.EMPTY -> emptyCnt++
                    else -> {}
                }
            }
        }

        // 1. Single ITEM -> COBWEB (unlocks board and breaks adjacent crates)
        var bestWebScore = -Float.MAX_VALUE
        var bestWebPair: MergePair? = null
        for (it in items) {
            for (cw in cobwebs) {
                if (nonMergeableDirected.contains(PairKey(it.sigHash, cw.sigHash))) continue
                val (iou, mad, cdiff) = compareItems(it, cw)
                if (iou >= 0.66f && mad <= 26f && cdiff <= 15f) {
                    val crates = crateNeighborsCount(board, cw.r, cw.c)
                    val chkPenalty = if (it.hasCheckmark) -35f else 0f
                    val score = crates * 30f + iou * 50f - mad - cdiff * 0.5f + chkPenalty
                    if (score > bestWebScore) {
                        bestWebScore = score
                        bestWebPair = MergePair("COBWEB", it, cw, mad)
                    }
                }
            }
        }
        if (bestWebPair != null) return listOf(bestWebPair)

        // 2. Disjoint ITEM -> ITEM batch
        val n = items.size
        if (n < 2) return emptyList()

        val adj = Array(n) { ArrayList<Int>() }
        data class RawRec(val baseScore: Float, val i: Int, val j: Int, val mad: Float)
        val records = ArrayList<RawRec>()

        for (i in 0 until n) {
            val a = items[i]
            for (j in i + 1 until n) {
                val b = items[j]
                val k = PairKey(min(a.sigHash, b.sigHash), max(a.sigHash, b.sigHash))
                if (nonMergeableUndirected.contains(k)) continue
                val (iou, mad, cdiff) = compareItems(a, b)
                if (iou >= 0.76f && mad <= 24f && cdiff <= 12f) {
                    adj[i].add(j)
                    adj[j].add(i)
                    records.add(RawRec(iou * 50f - mad - cdiff * 0.5f, i, j, mad))
                }
            }
        }
        if (records.isEmpty()) return emptyList()

        // Connected components to preserve >= 1 copy of green-checkmark groups
        val groupId = IntArray(n) { -1 }
        val groupSizes = ArrayList<Int>()
        val groupHasChk = ArrayList<Boolean>()
        val stack = ArrayList<Int>()
        for (idx in 0 until n) {
            if (groupId[idx] != -1) continue
            val gid = groupSizes.size
            groupId[idx] = gid
            stack.add(idx)
            var sz = 0
            var hasChk = false
            while (stack.isNotEmpty()) {
                val cur = stack.removeAt(stack.size - 1)
                sz++
                if (items[cur].hasCheckmark) hasChk = true
                for (nb in adj[cur]) {
                    if (groupId[nb] == -1) {
                        groupId[nb] = gid
                        stack.add(nb)
                    }
                }
            }
            groupSizes.add(sz)
            groupHasChk.add(hasChk)
        }

        data class ScoredRec(val score: Float, val i: Int, val j: Int, val mad: Float, val gid: Int)
        val scored = ArrayList<ScoredRec>(records.size)
        for (rec in records) {
            val gid = groupId[rec.i]
            val hasChk = groupHasChk[gid]
            if (hasChk && emptyCnt >= 3 && groupSizes[gid] < 3) continue
            val penalty = if (hasChk) -10f else 0f
            scored.add(ScoredRec(rec.baseScore + penalty, rec.i, rec.j, rec.mad, gid))
        }
        if (scored.isEmpty()) return emptyList()

        scored.sortByDescending { it.score }
        val remaining = groupSizes.toIntArray()
        val used = BooleanArray(n)
        val batch = ArrayList<MergePair>()
        for (s in scored) {
            if (used[s.i] || used[s.j]) continue
            if (groupHasChk[s.gid] && emptyCnt >= 3 && remaining[s.gid] < 3) continue
            used[s.i] = true
            used[s.j] = true
            remaining[s.gid]--
            batch.add(MergePair("ITEM", items[s.i], items[s.j], s.mad))
        }
        return batch
    }

    private fun detectReadyOrderButtons(bmp: Bitmap): List<OrderButton> {
        val sx = bmp.width.toFloat() / FactoryVision.REF_W
        val sy = bmp.height.toFloat() / FactoryVision.REF_H
        val found = ArrayList<OrderButton>(3)
        for ((slotIdx, rx1, ry1, rx2, ry2) in ORDER_SLOTS) {
            val x1 = (rx1 * sx).roundToInt().coerceIn(0, bmp.width - 1)
            val y1 = (ry1 * sy).roundToInt().coerceIn(0, bmp.height - 1)
            val x2 = (rx2 * sx).roundToInt().coerceIn(x1 + 1, bmp.width)
            val y2 = (ry2 * sy).roundToInt().coerceIn(y1 + 1, bmp.height)
            val w = x2 - x1
            val h = y2 - y1
            val pxs = IntArray(w * h)
            bmp.getPixels(pxs, 0, w, x1, y1, w, h)

            var gCnt = 0L
            var sumX = 0L
            var sumY = 0L
            var hash = -3750763034362895579L
            val prime = 1099511628211L

            for (y in 0 until h) {
                val rowOff = y * w
                for (x in 0 until w) {
                    val px = pxs[rowOff + x]
                    if ((x and 3) == 0 && (y and 3) == 0) {
                        hash = (hash xor px.toLong()) * prime
                    }
                    val pr = Color.red(px)
                    val pg = Color.green(px)
                    val pb = Color.blue(px)
                    if (pg > 165 && (pg - pr) > 55 && (pg - pb) > 70) {
                        gCnt++
                        sumX += x
                        sumY += y
                    }
                }
            }
            // Scale threshold if resolution differs from 1080x2340
            val minGreenPx = (1800f * sx * sy).roundToInt().coerceAtLeast(800)
            if (gCnt >= minGreenPx) {
                val txRef = rx1 + ((sumX.toFloat() / gCnt) / sx).roundToInt()
                val tyRef = ry1 + ((sumY.toFloat() / gCnt) / sy).roundToInt()
                found.add(OrderButton(slotIdx, txRef, tyRef, hash))
            }
        }
        return found
    }

    private fun countKind(board: Array<Array<CellInfo>>, kind: CellKind): Int {
        var cnt = 0
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                if (board[r][c].kind == kind) cnt++
            }
        }
        return cnt
    }

    override suspend fun run(ctx: ModuleContext): Int {
        val touch = AutoTouchService.instance
            ?: throw IllegalStateException("Chưa bật quyền Trợ năng!")
        val speed = ctx.settings.mergeSpeed
        val maxActions = ctx.settings.mergeMaxActionsPerCycle
        val startMs = SystemClock.elapsedRealtime()

        val nonMergeableDirected = HashSet<PairKey>()
        val nonMergeableUndirected = HashSet<PairKey>()
        val ignoredOrderSigs = HashSet<Long>()
        var genRobin = 0

        var actionsDone = 0
        var mergesThisRun = 0
        var websThisRun = 0
        var ordersThisRun = 0
        var noSpawnStreak = 0
        var consecutiveFailedSingle = 0

        BotTelemetry.update { it.copy(activeTaskTag = "merge") }

        var cachedImg: Bitmap? = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình màn hình.")
        var cachedBoard: Array<Array<CellInfo>>? = null

        try {
            while (coroutineContext.isActive && actionsDone < maxActions) {
                val img = cachedImg ?: (ctx.frameSource.getLatestFrameCopy()
                    ?: throw IllegalStateException("Mất khung hình MediaProjection."))
                cachedImg = null

                val (screenOk, reason) = isMergeScreen(img)
                if (!screenOk) {
                    img.recycle()
                    throw IllegalStateException("Dừng Hợp Nhất an toàn: $reason")
                }

                // 1. Deliver ready orders
                val orders = detectReadyOrderButtons(img).filter { !ignoredOrderSigs.contains(it.sig) }
                if (orders.isNotEmpty()) {
                    val ord = orders[0]
                    val pt = ctx.vision.toScreenPoint(img, PointInt(ord.refX, ord.refY))
                    img.recycle()
                    cachedBoard = null

                    ctx.onStatus("🧩 Giao đơn #${ord.slotIdx + 1}...")
                    BotLogger.log("[Hợp Nhất] Giao đơn #${ord.slotIdx + 1} tại (${ord.refX}, ${ord.refY})")
                    touch.tapMergeSafe(pt.x.toFloat(), pt.y.toFloat(), ord.refX, ord.refY, holdMs = 20L)
                    delay(650L)

                    val after = ctx.frameSource.getLatestFrameCopy()
                        ?: throw IllegalStateException("Mất khung hình sau giao đơn.")
                    val (okAfter, reasonAfter) = isMergeScreen(after)
                    if (!okAfter) {
                        after.recycle()
                        throw IllegalStateException("Dừng Hợp Nhất an toàn (sau giao đơn): $reasonAfter")
                    }
                    val stillThere = detectReadyOrderButtons(after).any { it.sig == ord.sig }
                    if (stillThere) {
                        ignoredOrderSigs.add(ord.sig)
                    } else {
                        ordersThisRun++
                        ignoredOrderSigs.clear()
                        BotTelemetry.update {
                            it.copy(
                                totalMergeOrders = it.totalMergeOrders + 1,
                                mergeSummary = "🧩 +$mergesThisRun gộp • 🎁 +$ordersThisRun đơn",
                            )
                        }
                    }
                    actionsDone++
                    cachedImg = after
                    continue
                }

                var board = cachedBoard ?: classifyBoard(img)
                cachedBoard = null
                var emptyCnt = countKind(board, CellKind.EMPTY)

                // 2. Try disjoint merge batch
                var merges = findDisjointMerges(board, nonMergeableDirected, nonMergeableUndirected)
                if (merges.isNotEmpty()) {
                    val budget = max(1, maxActions - actionsDone)
                    if (merges.size > budget) merges = merges.subList(0, budget)

                    val seqBefore = ctx.frameSource.frameSeq
                    ctx.onStatus("🧩 Đang gộp ${merges.size} cặp (trống $emptyCnt)...")
                    for (idxM in merges.indices) {
                        val m = merges[idxM]
                        val rx1 = refCenterX(m.a.c)
                        val ry1 = refCenterY(m.a.r)
                        val rx2 = refCenterX(m.b.c)
                        val ry2 = refCenterY(m.b.r)
                        val p1 = ctx.vision.toScreenPoint(img, PointInt(rx1, ry1))
                        val p2 = ctx.vision.toScreenPoint(img, PointInt(rx2, ry2))
                        touch.dragMergeSafe(
                            p1.x.toFloat(), p1.y.toFloat(),
                            p2.x.toFloat(), p2.y.toFloat(),
                            rx1, ry1, rx2, ry2,
                            durationMs = speed.swipeMs,
                        )
                        if (idxM + 1 < merges.size) delay(speed.interSwipeMs)
                    }
                    img.recycle()

                    val srcCoords = merges.map { it.a.r to it.a.c }
                    val (_, matched) = ctx.frameSource.waitUntil(450L, seqBefore) { frame ->
                        srcCoords.all { (rr, cc) -> isCellKind(frame, rr, cc, CellKind.EMPTY) }
                    }
                    matched?.recycle()
                    delay(65L)

                    val after = ctx.frameSource.getLatestFrameCopy()
                        ?: throw IllegalStateException("Mất khung hình sau hợp nhất.")
                    val (okAfter, reasonAfter) = isMergeScreen(after)
                    if (!okAfter) {
                        after.recycle()
                        throw IllegalStateException("Dừng Hợp Nhất an toàn (sau gộp): $reasonAfter")
                    }
                    val afterBoard = classifyBoard(after)
                    for (m in merges) {
                        if (afterBoard[m.a.r][m.a.c].kind == CellKind.EMPTY) {
                            mergesThisRun++
                            if (m.kind == "COBWEB") websThisRun++
                            consecutiveFailedSingle = 0
                            ignoredOrderSigs.clear()
                            BotTelemetry.update {
                                it.copy(
                                    totalMerges = it.totalMerges + 1,
                                    mergeSummary = "🧩 +$mergesThisRun gộp ($websThisRun nhện) • 🎁 +$ordersThisRun đơn",
                                )
                            }
                        } else if (merges.size == 1) {
                            if (m.kind == "COBWEB") {
                                nonMergeableDirected.add(PairKey(m.a.sigHash, m.b.sigHash))
                            } else {
                                nonMergeableUndirected.add(
                                    PairKey(min(m.a.sigHash, m.b.sigHash), max(m.a.sigHash, m.b.sigHash))
                                )
                            }
                            consecutiveFailedSingle++
                        }
                        actionsDone++
                    }

                    if (consecutiveFailedSingle >= 8) {
                        after.recycle()
                        BotLogger.log("[Hợp Nhất] Quá nhiều cặp không gộp được liên tiếp — tạm dừng.")
                        break
                    }
                    cachedImg = after
                    cachedBoard = afterBoard
                    continue
                }

                // 3. Tap active generator (with 2-retry sparkle guard)
                var generators = ArrayList<CellInfo>()
                for (r in 0 until ROWS) {
                    for (c in 0 until COLS) {
                        if (board[r][c].kind == CellKind.GENERATOR) generators.add(board[r][c])
                    }
                }
                if (generators.isEmpty()) {
                    var workingImg = img
                    var foundRetry = false
                    for (attempt in 0 until 2) {
                        delay(350L)
                        val retryImg = ctx.frameSource.getLatestFrameCopy() ?: break
                        val (okRetry, _) = isMergeScreen(retryImg)
                        if (!okRetry) {
                            retryImg.recycle()
                            break
                        }
                        val retryBoard = classifyBoard(retryImg)
                        val retryGens = ArrayList<CellInfo>()
                        for (r in 0 until ROWS) {
                            for (c in 0 until COLS) {
                                if (retryBoard[r][c].kind == CellKind.GENERATOR) retryGens.add(retryBoard[r][c])
                            }
                        }
                        if (retryGens.isNotEmpty()) {
                            workingImg.recycle()
                            workingImg = retryImg
                            board = retryBoard
                            emptyCnt = countKind(board, CellKind.EMPTY)
                            generators = retryGens
                            foundRetry = true
                            break
                        } else {
                            retryImg.recycle()
                        }
                    }
                    if (!foundRetry) {
                        workingImg.recycle()
                        BotLogger.log("[Hợp Nhất] Không còn máy tạo hoạt động (đang hồi hoặc hết) — hoàn tất.")
                        break
                    }
                    cachedImg = workingImg
                    cachedBoard = board
                    continue
                }

                if (emptyCnt < 2) {
                    img.recycle()
                    BotLogger.log("[Hợp Nhất] Bảng chỉ còn $emptyCnt ô trống và không còn cặp gộp — dừng sạch.")
                    break
                }

                val gen = generators[genRobin % generators.size]
                genRobin++
                val gxRef = refCenterX(gen.c)
                val gyRef = refCenterY(gen.r)
                val gPt = ctx.vision.toScreenPoint(img, PointInt(gxRef, gyRef))
                val burst = min(
                    if (emptyCnt >= 4) min(speed.maxBurst, max(1, emptyCnt - 2)) else min(3, emptyCnt - 1),
                    max(1, maxActions - actionsDone),
                )
                ctx.onStatus("🧩 Sinh đồ (${gen.r},${gen.c}) ×$burst • Trống $emptyCnt")
                img.recycle()

                if (!gen.isSelected) {
                    touch.tapMergeSafe(gPt.x.toFloat(), gPt.y.toFloat(), gxRef, gyRef, holdMs = 20L)
                    delay(110L)
                    val selFrame = ctx.frameSource.getLatestFrameCopy()
                        ?: throw IllegalStateException("Mất khung hình khi chọn máy tạo.")
                    val (okSel, reasonSel) = isMergeScreen(selFrame)
                    selFrame.recycle()
                    if (!okSel) throw IllegalStateException("Dừng Hợp Nhất an toàn: $reasonSel")
                }

                var missingStreak = 0
                for (t in 0 until burst) {
                    if (!coroutineContext.isActive) break
                    touch.tapMergeSafe(gPt.x.toFloat(), gPt.y.toFloat(), gxRef, gyRef, holdMs = 20L)
                    actionsDone++
                    delay(speed.tapGapMs)
                    val frame = ctx.frameSource.getLatestFrameCopy()
                        ?: throw IllegalStateException("Mất khung hình khi sinh đồ.")
                    val (okTap, reasonTap) = isMergeScreen(frame)
                    if (!okTap) {
                        frame.recycle()
                        throw IllegalStateException("Dừng Hợp Nhất an toàn (trong lượt sinh đồ): $reasonTap")
                    }
                    val stillGen = isCellKind(frame, gen.r, gen.c, CellKind.GENERATOR)
                    frame.recycle()
                    if (!stillGen) {
                        missingStreak++
                        if (missingStreak >= 2) break
                    } else {
                        missingStreak = 0
                    }
                }

                delay(160L)
                val after = ctx.frameSource.getLatestFrameCopy()
                    ?: throw IllegalStateException("Mất khung hình sau sinh đồ.")
                val (okAfter, reasonAfter) = isMergeScreen(after)
                if (!okAfter) {
                    after.recycle()
                    throw IllegalStateException("Dừng Hợp Nhất an toàn (sau sinh đồ): $reasonAfter")
                }
                val afterBoard = classifyBoard(after)
                val afterEmpty = countKind(afterBoard, CellKind.EMPTY)
                if (afterEmpty >= emptyCnt) {
                    noSpawnStreak++
                    if (noSpawnStreak >= max(2, generators.size)) {
                        after.recycle()
                        BotLogger.log("[Hợp Nhất] Hết thể lực hoặc máy tạo đang hồi — dừng sạch.")
                        break
                    }
                } else {
                    noSpawnStreak = 0
                }
                cachedImg = after
                cachedBoard = afterBoard
            }

            val sec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            val summary = "🧩 +$mergesThisRun gộp ($websThisRun nhện) • 🎁 +$ordersThisRun đơn (${String.format("%.1f", sec)}s)"
            BotTelemetry.update {
                it.copy(
                    activeTaskTag = "",
                    mergeSummary = summary,
                )
            }
            BotLogger.log("[Hợp Nhất] $summary")
            return mergesThisRun + ordersThisRun
        } catch (ce: CancellationException) {
            BotTelemetry.update { it.copy(activeTaskTag = "") }
            throw ce
        } finally {
            cachedImg?.recycle()
            BotTelemetry.update { it.copy(activeTaskTag = "") }
        }
    }

    companion object {
        private const val GRID_X0 = 75f
        private const val GRID_Y0 = 660f
        private const val CELL_STEP = 132.28f
        private const val CELL_SIZE = 132
        private const val ROWS = 9
        private const val COLS = 7

        private const val BADGE18_X_MAX = 108
        private const val BADGE18_Y_MIN = 1080
        private const val BADGE18_Y_MAX = 1250

        private data class SlotRect(val idx: Int, val x1: Int, val y1: Int, val x2: Int, val y2: Int)

        private val ORDER_SLOTS = listOf(
            SlotRect(0, 10, 380, 315, 595),
            SlotRect(1, 335, 380, 665, 595),
            SlotRect(2, 675, 380, 1005, 595),
        )
    }
}
