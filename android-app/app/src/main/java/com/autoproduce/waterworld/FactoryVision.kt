package com.autoproduce.waterworld

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class QueueStatus(
    val occupied: Int,
    val empty: Int,
    val slotOccupied: BooleanArray,
)

data class RecipeInfo(
    val slotIdx: Int,
    var stock: Int?,
    val cap: Int?,
    var missingMaterials: Boolean,
)

enum class FarmPlotState {
    EMPTY_SOIL,
    GROWING,
    RIPE,
    UNKNOWN,
}

data class PointInt(val x: Int, val y: Int)

/**
 * Pure Kotlin ROI pixel analyzer for Factories, Farm, Trade Port, and Main Base.
 * Supports automatic discovery & persistence of new factories as the user levels up.
 */
class FactoryVision(private val appContext: Context) {

    private val digitTemplates: Map<Char, FloatArray> = loadDigitTemplates(appContext)
    private val builtinSignatures: Map<String, IntArray> = loadBuiltinSignatures(appContext)

    private fun loadDigitTemplates(context: Context): Map<Char, FloatArray> {
        val text = context.assets.open("digit_templates.json").bufferedReader().use { it.readText() }
        val obj = JSONObject(text)
        val out = LinkedHashMap<Char, FloatArray>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k.isEmpty()) continue
            val arr = obj.getJSONArray(k)
            out[k[0]] = FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        }
        return out
    }

    private fun loadBuiltinSignatures(context: Context): Map<String, IntArray> {
        val text = context.assets.open("factory_titles.json").bufferedReader().use { it.readText() }
        val obj = JSONObject(text)
        val out = LinkedHashMap<String, IntArray>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = obj.getJSONArray(k)
            out[k] = IntArray(arr.length()) { i -> arr.getInt(i) }
        }
        return out
    }

    private fun sx(bmp: Bitmap, x: Int): Int =
        ((x.toFloat() / REF_W) * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)

    private fun sy(bmp: Bitmap, y: Int): Int =
        ((y.toFloat() / REF_H) * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)

    fun toScreenPoint(bmp: Bitmap, refPoint: PointInt): PointInt =
        PointInt(sx(bmp, refPoint.x), sy(bmp, refPoint.y))

    fun recipeSlotCenterRef(slotIdx: Int): PointInt {
        val row = slotIdx / 5
        val col = slotIdx % 5
        return PointInt(RECIPE_XS[col], RECIPE_YS[row])
    }

    fun farmSeedCenterRef(slotIdx: Int): PointInt {
        val row = slotIdx / 6
        val col = slotIdx % 6
        return PointInt(FARM_SEED_XS[col], FARM_SEED_YS[row.coerceIn(0, FARM_SEED_YS.lastIndex)])
    }

    private fun readRegionPixels(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): IntArray {
        val lx0 = sx(bmp, x0)
        val ly0 = sy(bmp, y0)
        val lx1 = sx(bmp, x1).coerceAtLeast(lx0 + 1)
        val ly1 = sy(bmp, y1).coerceAtLeast(ly0 + 1)
        val w = (lx1 - lx0).coerceAtMost(bmp.width - lx0)
        val h = (ly1 - ly0).coerceAtMost(bmp.height - ly0)
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, lx0, ly0, w, h)
        return pixels
    }

    private fun meanRgb(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): DoubleArray {
        val pxs = readRegionPixels(bmp, x0, y0, x1, y1)
        var sr = 0L
        var sg = 0L
        var sb = 0L
        for (c in pxs) {
            sr += Color.red(c)
            sg += Color.green(c)
            sb += Color.blue(c)
        }
        val n = max(1, pxs.size).toDouble()
        return doubleArrayOf(sr / n, sg / n, sb / n)
    }

    private fun avgChannelStd(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        val pxs = readRegionPixels(bmp, x0, y0, x1, y1)
        val n = max(1, pxs.size).toDouble()
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        for (c in pxs) {
            sr += Color.red(c)
            sg += Color.green(c)
            sb += Color.blue(c)
        }
        val mr = sr / n
        val mg = sg / n
        val mb = sb / n
        var vr = 0.0
        var vg = 0.0
        var vb = 0.0
        for (c in pxs) {
            val dr = Color.red(c) - mr
            val dg = Color.green(c) - mg
            val db = Color.blue(c) - mb
            vr += dr * dr
            vg += dg * dg
            vb += db * db
        }
        return (sqrt(vr / n) + sqrt(vg / n) + sqrt(vb / n)) / 3.0
    }

    // ===================== SCREEN DETECTORS =====================

    fun isFactoryScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        val hdr = meanRgb(bmp, 180, 2290, 500, 2320)
        val bg = meanRgb(bmp, 35, 1480, 75, 1750)
        val btn = meanRgb(bmp, 650, 2170, 880, 2240)
        val hdrOk = abs(hdr[0] - 56.0) <= 30 && abs(hdr[1] - 56.0) <= 30 && abs(hdr[2] - 118.0) <= 30
        val bgOk = abs(bg[0] - 229.0) <= 28 && abs(bg[1] - 233.0) <= 28 && abs(bg[2] - 244.0) <= 28
        val btnOk = abs(btn[0] - 84.0) <= 55 && abs(btn[1] - 113.0) <= 55 && abs(btn[2] - 176.0) <= 55
        return hdrOk && bgOk && btnOk
    }

    fun isFarmScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        val bar = meanRgb(bmp, 20, 1860, 45, 2280)
        return bar[0] in 15.0..68.0 && bar[1] in 35.0..92.0 && bar[2] in 65.0..125.0
    }

    /** True when the bottom Farm drawer shows the center Sickle ('Thu Hoạch: Kéo liềm...'). */
    fun isFarmHarvestMode(bmp: Bitmap): Boolean {
        if (!isFarmScreen(bmp)) return false
        val leftStd = avgChannelStd(bmp, 50, 1870, 320, 2150)
        val midStd = avgChannelStd(bmp, 440, 1960, 640, 2160)
        return leftStd < 18.0 && midStd > 15.0
    }

    /** True when the bottom Farm drawer shows the 13-slot Seed Sacks ('Trồng: Kéo hạt giống...'). */
    fun isFarmPlantMode(bmp: Bitmap): Boolean {
        if (!isFarmScreen(bmp)) return false
        val leftStd = avgChannelStd(bmp, 50, 1870, 320, 2150)
        return leftStd >= 25.0
    }

    fun isMainBaseScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        if (isFactoryScreen(bmp) || isFarmScreen(bmp) || isRewardPopupScreen(bmp)) return false
        // Bottom nav strip (Khám Phá .. Thế Giới) has light bluish-white base + VIP badge top-left
        val nav = meanRgb(bmp, 10, 2305, 1070, 2330)
        val navOk = nav[0] in 110.0..205.0 && nav[1] in 110.0..205.0 && nav[2] in 155.0..240.0
        // Top-left resource bar (Fish/Water/Wood dark pill strip at x=30..120, y=200..260)
        val res = meanRgb(bmp, 35, 195, 125, 225)
        val resOk = res[0] < 130 && res[1] < 135 && res[2] < 155
        return navOk && resOk
    }

    private fun countRedBackArrowPixels(bmp: Bitmap): Int {
        val pxs = readRegionPixels(bmp, 10, 2080, 150, 2220)
        var cnt = 0
        for (c in pxs) {
            if (Color.red(c) > 195 && Color.green(c) < 85 && Color.blue(c) < 105) cnt++
        }
        return cnt
    }

    /**
     * Checks the bottom-right 'Nâng Cấp' rounded button (705..810, 2085..2170 white center +
     * 680..835, 2165..2225 navy label bar) + ocean right half — 100% IMMUNE to our FloatingOverlay
     * or top notification banners!
     */
    private fun isMiniGameBottomAndOcean(bmp: Bitmap): Boolean {
        if (countRedBackArrowPixels(bmp) < 7500) return false
        val ncWhitePxs = readRegionPixels(bmp, 705, 2085, 810, 2170)
        var ncW = 0
        for (c in ncWhitePxs) {
            if (Color.red(c) > 200 && Color.green(c) > 200 && Color.blue(c) > 200) ncW++
        }
        if (ncW < 4200) return false
        val ncNavyPxs = readRegionPixels(bmp, 680, 2165, 835, 2225)
        var ncN = 0
        for (c in ncNavyPxs) {
            if (Color.blue(c) > 95 && Color.red(c) < 75 && Color.green(c) < 85) ncN++
        }
        if (ncN < 2400) return false

        // Sample right-half ocean playfield every 8px (fast & immune to top overlay)
        var ocean = 0
        var total = 0
        var y = 650
        while (y <= 1550) {
            var x = 560
            while (x <= 960) {
                val c = bmp.getPixel(sx(bmp, x), sy(bmp, y))
                val r = Color.red(c)
                val b = Color.blue(c)
                total++
                if (b > r + 25 && b > 115 && r < 125) ocean++
                x += 8
            }
            y += 8
        }
        return ocean >= (total * 0.68).toInt()
    }

    /**
     * True inside 'Xưởng Đóng Tàu Lặn -> Trục Vớt' underwater diving mini-game.
     * Uses bottom Back + Nâng Cấp + ocean + top-left Key Pill (y=50..92) — 100% IMMUNE to FloatingOverlay!
     */
    fun isSalvageScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        if (isFactoryScreen(bmp) || isFarmScreen(bmp)) return false
        if (!isMiniGameBottomAndOcean(bmp)) return false
        val keyBox = meanRgb(bmp, 25, 50, 175, 92)
        return keyBox[2] < 138.0 && (keyBox[2] - keyBox[0]) < 62.0
    }

    /** True when green round 'Trở Về' button appears at (540, 1825) after Oxy reaches 00:00:00. */
    fun isSalvageReturnButtonVisible(bmp: Bitmap): Boolean {
        val pxs = readRegionPixels(bmp, 420, 1720, 660, 1940)
        var green = 0
        for (c in pxs) {
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (g > 145 && g > r + 35 && g > b + 20) green++
        }
        return green >= 8000
    }

    /**
     * True inside 'Tàu Nhặt Rác -> Thành Quả Trục Vớt' raft mini-game.
     * Uses bottom Back + Nâng Cấp + ocean + top-left open ocean (y=50..92) — 100% IMMUNE to FloatingOverlay!
     */
    fun isTrashBoatScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        if (isFactoryScreen(bmp) || isFarmScreen(bmp)) return false
        if (!isMiniGameBottomAndOcean(bmp)) return false
        val topLeft = meanRgb(bmp, 25, 50, 175, 92)
        return topLeft[2] > 142.0 && (topLeft[2] - topLeft[0]) > 62.0
    }

    /** True when purple round 'Kết Thúc (Phát Hiện Cá Mập)' button appears at (540, 1825). */
    fun isTrashBoatSharkEndVisible(bmp: Bitmap): Boolean {
        val pxs = readRegionPixels(bmp, 420, 1720, 660, 1940)
        var purple = 0
        for (c in pxs) {
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (r > 145 && b > 175 && g < 110) purple++
        }
        return purple >= 6000
    }

    /**
     * True when 'Chúc Mừng Nhận' full-screen reward overlay is showing.
     * Checks bottom deep-blue backdrop + white 'Chạm Vào Bất Kỳ Đâu Để Đóng' text — 100% IMMUNE to FloatingOverlay!
     */
    fun isRewardPopupScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        if (countRedBackArrowPixels(bmp) > 1500) return false
        val bg = meanRgb(bmp, 80, 1450, 980, 1900)
        val deepBlueBg = bg[0] in 25.0..75.0 && bg[1] in 45.0..95.0 && bg[2] in 75.0..130.0 && bg[2] > bg[0] + 25.0
        if (!deepBlueBg) return false
        val wPxs = readRegionPixels(bmp, 280, 2135, 800, 2200)
        var white = 0
        for (c in wPxs) {
            if (Color.red(c) > 215 && Color.green(c) > 215 && Color.blue(c) > 215) white++
        }
        return white >= 1500
    }

    /**
     * True when the bottom-right 'Tự Động' gear button at (958, 2135) is present AND unlocked (blue gear),
     * vs grey locked gear (< 500 blue px) or hidden (> 9000 ocean blue px).
     */
    fun isAutoGearUnlocked(bmp: Bitmap): Boolean {
        val pxs = readRegionPixels(bmp, 895, 2075, 1020, 2195)
        var blue = 0
        for (c in pxs) {
            val r = Color.red(c)
            val b = Color.blue(c)
            if (b > r + 55 && b > 145) blue++
        }
        return blue in 1500..7500
    }

    /**
     * Detects the circular dark-navy + golden-yellow action popup button on the Main Base:
     * matches 'Trục Vớt' (Xưởng Đóng Tàu Lặn), 'Nhặt Rác' (Tàu Nhặt Rác), AND floating buoy 'Trục Vớt'!
     */
    fun findCircularActionButton(bmp: Bitmap): PointInt? {
        var bestScore = 0
        var bestPt: PointInt? = null
        var cy = 550
        while (cy <= 1650) {
            var cx = 180
            while (cx <= 880) {
                var navy = 0
                var gold = 0
                var tot = 0
                var y = cy - 45
                while (y <= cy + 45) {
                    var x = cx - 45
                    while (x <= cx + 45) {
                        val c = bmp.getPixel(sx(bmp, x), sy(bmp, y))
                        val r = Color.red(c)
                        val g = Color.green(c)
                        val b = Color.blue(c)
                        tot++
                        if (r < 65 && g < 75 && b in 70..155 && b > r + 20) {
                            navy++
                        } else if (r > 205 && g > 165 && b < 90) {
                            gold++
                        }
                        x += 5
                    }
                    y += 5
                }
                if (navy >= (tot * 0.38).toInt() && gold >= (tot * 0.08).toInt()) {
                    val score = navy * 2 + gold * 5
                    if (score > bestScore) {
                        bestScore = score
                        bestPt = PointInt(cx, cy)
                    }
                }
                cx += 25
            }
            cy += 25
        }
        return bestPt
    }

    /**
     * Locates the bright yellow wooden fence of 'Tàu Nhặt Rác' (which sits immediately right of
     * 'Xưởng Đóng Tàu Lặn'). Returns the fence center PointInt if visible, or null.
     */
    fun findYellowTrashDockAnchor(bmp: Bitmap): PointInt? {
        var bestYel = 0
        var bestPt: PointInt? = null
        var cy = 480
        while (cy <= 1520) {
            var cx = 140
            while (cx <= 940) {
                var yel = 0
                var y = cy - 45
                while (y <= cy + 45) {
                    var x = cx - 60
                    while (x <= cx + 60) {
                        val c = bmp.getPixel(sx(bmp, x), sy(bmp, y))
                        if (Color.red(c) > 220 && Color.green(c) > 170 && Color.blue(c) < 75) yel++
                        x += 5
                    }
                    y += 5
                }
                if (yel >= 115 && yel > bestYel) {
                    bestYel = yel
                    bestPt = PointInt(cx, cy)
                }
                cx += 30
            }
            cy += 30
        }
        return bestPt
    }

    private fun isOceanWater(r: Int, g: Int, b: Int): Boolean =
        b > r + 26 && b > g + 16 && r in 32..122 && g in 68..165 && b in 110..215

    private fun isOceanOrWave(r: Int, g: Int, b: Int): Boolean =
        isOceanWater(r, g, b) || (b > r + 14 && r > 125 && g > 150 && b > 185)

    /**
     * Finds isolated floating ocean trash clusters & salvage buoys around buildings on the Main Base.
     * Uses two concentric 16-angle ocean rings (r=85, r=135) so buildings, bridges, and UI HUD are rejected.
     */
    fun findFloatingOceanTrashPoints(bmp: Bitmap, maxPoints: Int = 4): List<PointInt> {
        data class Cand(val x: Int, val y: Int, val score: Int)
        val cands = ArrayList<Cand>()

        var cy = 390
        while (cy <= 1800) {
            var cx = 190
            while (cx <= 850) {
                var trashPx = 0
                var total = 0
                var y = cy - 20
                while (y <= cy + 20) {
                    var x = cx - 20
                    while (x <= cx + 20) {
                        val c = bmp.getPixel(sx(bmp, x), sy(bmp, y))
                        val r = Color.red(c)
                        val g = Color.green(c)
                        val b = Color.blue(c)
                        total++
                        if (!isOceanOrWave(r, g, b)) {
                            val isBrightWhite = r > 175 && g > 175 && b > 175 && abs(r - b) < 35
                            val isWarm = r > b + 15 && r > 110
                            val isTealNet = g > r + 25 && g > 110 && b > 105 && r < 105
                            if (isBrightWhite || isWarm || isTealNet) trashPx++
                        }
                        x += 4
                    }
                    y += 4
                }
                if (trashPx >= (total * 0.14).toInt()) {
                    var r1 = 0
                    var r2 = 0
                    for (k in 0 until 16) {
                        val ang = k * Math.PI / 8.0
                        val ca = cos(ang)
                        val sa = sin(ang)
                        val x1 = (cx + 85.0 * ca).roundToInt()
                        val y1 = (cy + 85.0 * sa).roundToInt()
                        if (x1 in 0 until REF_W && y1 in 0 until REF_H) {
                            val c1 = bmp.getPixel(sx(bmp, x1), sy(bmp, y1))
                            if (isOceanOrWave(Color.red(c1), Color.green(c1), Color.blue(c1))) r1++
                        }
                        val x2 = (cx + 135.0 * ca).roundToInt()
                        val y2 = (cy + 135.0 * sa).roundToInt()
                        if (x2 in 0 until REF_W && y2 in 0 until REF_H) {
                            val c2 = bmp.getPixel(sx(bmp, x2), sy(bmp, y2))
                            if (isOceanOrWave(Color.red(c2), Color.green(c2), Color.blue(c2))) r2++
                        }
                    }
                    if (r1 >= 14 && r2 >= 14) {
                        cands.add(Cand(cx, cy, (r1 + r2) * 10 + trashPx))
                    }
                }
                cx += 35
            }
            cy += 35
        }

        cands.sortByDescending { it.score }
        val result = ArrayList<PointInt>(maxPoints)
        for (c in cands) {
            if (result.all { hypot((c.x - it.x).toDouble(), (c.y - it.y).toDouble()) > 155.0 }) {
                result.add(PointInt(c.x, c.y))
                if (result.size >= maxPoints) break
            }
        }
        return result
    }

    /**
     * Scans the underwater Salvage playfield for bright loot (gold chests, green seaweed, cyan glass,
     * warm metal/crates) away from the diver's center so the diver can steer directly toward nearby loot.
     */
    fun findSalvageTargetPoint(bmp: Bitmap): PointInt? {
        var bestScore = 0
        var bestPt: PointInt? = null
        var cy = 540
        while (cy <= 1720) {
            var cx = 140
            while (cx <= 960) {
                // Ignore the diver's immediate bounding box around center
                if (cx in 440..640 && cy in 980..1240) {
                    cx += 55
                    continue
                }
                var lootPx = 0
                var y = cy - 24
                while (y <= cy + 24) {
                    var x = cx - 24
                    while (x <= cx + 24) {
                        val c = bmp.getPixel(sx(bmp, x), sy(bmp, y))
                        val r = Color.red(c)
                        val g = Color.green(c)
                        val b = Color.blue(c)
                        val isGoldChest = r > 195 && g > 150 && b < 95
                        val isSeaweed = g > r + 24 && g > b + 12 && g > 105
                        val isBrightGlass = b > 205 && g > 185 && r > 130
                        val isWarmCrate = r > b + 35 && r > 135
                        if (isGoldChest || isSeaweed || isBrightGlass || isWarmCrate) lootPx++
                        x += 6
                    }
                    y += 6
                }
                if (lootPx >= 12 && lootPx > bestScore) {
                    bestScore = lootPx
                    bestPt = PointInt(cx, cy)
                }
                cx += 55
            }
            cy += 55
        }
        return bestPt
    }

    fun isTradePortScreen(bmp: Bitmap): Boolean {
        if (bmp.width < 720 || bmp.height < 1280) return false
        // Purple header bar of Cảng Thương Mại (~105, 105, 185) + light lavender body
        val hdr = meanRgb(bmp, 160, 385, 280, 435)
        val body = meanRgb(bmp, 80, 500, 140, 700)
        val hdrPurple = hdr[2] > hdr[0] + 35 && hdr[2] > 140 && hdr[0] in 75.0..150.0
        val bodyLight = body[0] > 180 && body[1] > 185 && body[2] > 215
        return hdrPurple && bodyLight
    }

    fun hasTradePortReadyBadge(bmp: Bitmap): Boolean {
        val pxs = readRegionPixels(bmp, 85, 1465, 125, 1505)
        var green = 0
        for (c in pxs) {
            if (Color.green(c) > Color.red(c) + 35 && Color.green(c) > Color.blue(c) + 35) green++
        }
        return green >= 200
    }

    fun isBlueDeliverButton(bmp: Bitmap, center: PointInt): Boolean {
        val rgb = meanRgb(bmp, center.x - 85, center.y - 25, center.x + 85, center.y + 25)
        return rgb[2] > rgb[0] + 40 && rgb[2] > 140 && rgb[0] < 130
    }

    // ===================== FARM DETECTORS =====================

    fun classifyFarmPlot(bmp: Bitmap, center: PointInt): FarmPlotState {
        val pxs = readRegionPixels(bmp, center.x - 45, center.y - 35, center.x + 45, center.y + 35)
        var brown = 0
        var green = 0
        var gold = 0
        for (c in pxs) {
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (g > r + 12 && g > b + 12) green++
            if (r > g && g > b && (r - b) > 15 && r < 190) brown++
            if (r > 205 && g > 170 && b < 95) gold++
        }
        return when {
            gold >= 280 -> FarmPlotState.RIPE
            green >= 200 -> FarmPlotState.GROWING
            brown >= 1200 -> FarmPlotState.EMPTY_SOIL
            else -> FarmPlotState.UNKNOWN
        }
    }

    /**
     * Scans the 13-slot bottom seed drawer and returns indices of seed sacks
     * that are colored (available > 0 seeds) vs monochrome grey (0 / locked).
     */
    fun getAvailableSeedSlots(bmp: Bitmap): List<Int> {
        val available = ArrayList<Int>(4)
        for (slot in 0 until 13) {
            val pt = farmSeedCenterRef(slot)
            val pxs = readRegionPixels(bmp, pt.x - 35, pt.y - 35, pt.x + 35, pt.y + 35)
            var warm = 0
            for (c in pxs) {
                val r = Color.red(c)
                val b = Color.blue(c)
                if (r > b + 28) warm++
            }
            if (warm >= 900) {
                available.add(slot)
            }
        }
        return available
    }

    // ===================== FACTORY DETECTORS =====================

    fun isProduceButtonSafeBlue(bmp: Bitmap): Boolean {
        val btn = meanRgb(bmp, 630, 2170, 880, 2245)
        return btn[2] > btn[0] + 45.0 && btn[2] > 130.0 && btn[0] < 135.0
    }

    fun getTitlePixels(bmp: Bitmap): IntArray = readRegionPixels(bmp, 180, 1185, 860, 1255)

    fun getDetailPixels(bmp: Bitmap): IntArray = readRegionPixels(bmp, 80, 1845, 520, 2060)

    fun meanPixelDiff(a: IntArray, b: IntArray): Double {
        val n = min(a.size, b.size)
        if (n == 0) return 0.0
        var sum = 0L
        for (i in 0 until n) {
            val ca = a[i]
            val cb = b[i]
            sum += abs(Color.red(ca) - Color.red(cb))
            sum += abs(Color.green(ca) - Color.green(cb))
            sum += abs(Color.blue(ca) - Color.blue(cb))
        }
        return sum.toDouble() / (n * 3.0)
    }

    fun titlesAreSame(t1: IntArray, t2: IntArray): Boolean =
        meanPixelDiff(t1, t2) < SAME_TITLE_DIFF_THRESHOLD

    private fun extractTitleSignature(bmp: Bitmap): IntArray {
        val lx0 = sx(bmp, 180)
        val ly0 = sy(bmp, 1185)
        val lx1 = sx(bmp, 840).coerceAtLeast(lx0 + 1)
        val ly1 = sy(bmp, 1255).coerceAtLeast(ly0 + 1)
        val w = (lx1 - lx0).coerceAtMost(bmp.width - lx0)
        val h = (ly1 - ly0).coerceAtMost(bmp.height - ly0)
        val pxs = IntArray(w * h)
        bmp.getPixels(pxs, 0, w, lx0, ly0, w, h)

        val dstW = 80
        val dstH = 14
        val luma = IntArray(dstW * dstH)
        for (dy in 0 until dstH) {
            val sy0 = (dy * h) / dstH
            val sy1 = max(sy0 + 1, ((dy + 1) * h) / dstH)
            for (dx in 0 until dstW) {
                val sx0 = (dx * w) / dstW
                val sx1 = max(sx0 + 1, ((dx + 1) * w) / dstW)
                var sum = 0L
                var cnt = 0
                for (yy in sy0 until min(sy1, h)) {
                    val rowOff = yy * w
                    for (xx in sx0 until min(sx1, w)) {
                        val c = pxs[rowOff + xx]
                        sum += (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
                        cnt++
                    }
                }
                luma[dy * dstW + dx] = (sum / max(1, cnt)).toInt()
            }
        }
        return luma
    }

    /**
     * Identifies the factory from built-in + dynamically learned signatures.
     * If a brand-new factory (unlocked at higher levels) appears, automatically learns
     * and persists its signature so it shows up in Monitor & Customizer immediately!
     */
    fun identifyOrDiscoverFactory(bmp: Bitmap, allowDiscover: Boolean = true): String {
        val luma = extractTitleSignature(bmp)
        val allSigs = LinkedHashMap<String, IntArray>()
        allSigs.putAll(builtinSignatures)
        allSigs.putAll(DynamicFactoryStore.loadSignatures(appContext))

        var bestName: String? = null
        var bestErr = Double.MAX_VALUE
        for ((name, ref) in allSigs) {
            if (ref.size != luma.size) continue
            var err = 0L
            for (i in luma.indices) err += abs(luma[i] - ref[i])
            val avg = err.toDouble() / luma.size
            if (avg < bestErr) {
                bestErr = avg
                bestName = name
            }
        }
        if (bestName != null && bestErr < 12.0) {
            return bestName
        }
        return if (allowDiscover) {
            DynamicFactoryStore.registerNewFactory(appContext, luma)
        } else {
            bestName ?: "Nhà Máy Mới"
        }
    }

    fun getQueueStatus(bmp: Bitmap): QueueStatus {
        val occ = BooleanArray(QUEUE_XS.size)
        var count = 0
        for (i in QUEUE_XS.indices) {
            val x = QUEUE_XS[i]
            val std = avgChannelStd(bmp, x - 40, QUEUE_Y - 40, x + 40, QUEUE_Y + 40)
            if (std >= EMPTY_QUEUE_STD_THRESHOLD) {
                occ[i] = true
                count++
            }
        }
        return QueueStatus(occupied = count, empty = QUEUE_XS.size - count, slotOccupied = occ)
    }

    fun getUnlockedRecipes(bmp: Bitmap): List<Int> {
        val list = ArrayList<Int>(4)
        for (idx in 0 until 10) {
            val pt = recipeSlotCenterRef(idx)
            val rgb = meanRgb(bmp, pt.x - 52, pt.y - 52, pt.x - 26, pt.y - 26)
            if (rgb[1] - max(rgb[0], rgb[2]) > UNLOCKED_GREEN_MARGIN) {
                list.add(idx)
            }
        }
        return list
    }

    fun getSelectedRecipeSlot(bmp: Bitmap, unlocked: List<Int>): Int {
        if (unlocked.isEmpty()) return 0
        if (unlocked.size == 1) return unlocked[0]
        var bestIdx = unlocked[0]
        var bestScore = -1.0
        for (idx in unlocked) {
            val pt = recipeSlotCenterRef(idx)
            val rgb = meanRgb(bmp, pt.x - 76, pt.y - 76, pt.x - 56, pt.y - 56)
            val score = rgb[1] + rgb[2]
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return bestIdx
    }

    fun countRedMissingPixels(bmp: Bitmap): Int {
        val pxs = readRegionPixels(bmp, 490, 1965, 1055, 2060)
        var cnt = 0
        for (c in pxs) {
            if (Color.red(c) > 165 && Color.green(c) < 90 && Color.blue(c) < 90) cnt++
        }
        return cnt
    }

    fun hasRedMissingMaterial(bmp: Bitmap): Boolean =
        countRedMissingPixels(bmp) >= RED_MISSING_PIXEL_THRESHOLD

    fun countCollectYellowPixels(bmp: Bitmap): Int {
        val pxs = readRegionPixels(bmp, 720, 1045, 980, 1125)
        var cnt = 0
        for (c in pxs) {
            if (Color.red(c) > 210 && Color.green(c) > 180 && Color.blue(c) < 90) cnt++
        }
        return cnt
    }

    fun hasCollectibleItems(bmp: Bitmap): Boolean =
        countCollectYellowPixels(bmp) >= COLLECT_YELLOW_PIXEL_THRESHOLD

    fun readSelectedStock(bmp: Bitmap): Pair<Int?, Int?> {
        if (digitTemplates.isEmpty()) return null to null
        val lx0 = sx(bmp, 343)
        val ly0 = sy(bmp, 1982)
        val lx1 = sx(bmp, 475)
        val ly1 = sy(bmp, 2028)
        val w = (lx1 - lx0).coerceAtLeast(1)
        val h = (ly1 - ly0).coerceAtLeast(1)
        val pxs = IntArray(w * h)
        bmp.getPixels(pxs, 0, w, lx0, ly0, w, h)

        val luma = IntArray(w * h) { i ->
            val c = pxs[i]
            (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
        }

        val spans = ArrayList<Pair<Int, Int>>()
        var inSeg = false
        var start = 0
        for (x in 0 until w) {
            var active = false
            for (y in 0 until h) {
                if (luma[y * w + x] < 175) {
                    active = true
                    break
                }
            }
            if (active && !inSeg) {
                start = x
                inSeg = true
            } else if (!active && inSeg) {
                if (x - start >= 2) spans.add(start to x)
                inSeg = false
            }
        }
        if (inSeg && w - start >= 2) spans.add(start to w)
        if (spans.isEmpty()) return null to null

        val sb = StringBuilder()
        for ((x0, x1) in spans) {
            var y0 = h
            var y1 = -1
            for (y in 0 until h) {
                for (x in x0 until x1) {
                    if (luma[y * w + x] < 175) {
                        if (y < y0) y0 = y
                        if (y > y1) y1 = y
                    }
                }
            }
            if (y1 < y0) continue
            val gw = x1 - x0
            val gh = y1 - y0 + 1

            val vec = FloatArray(12 * 18)
            var maxVal = 0f
            for (ty in 0 until 18) {
                val fy = ((ty + 0.5f) * gh / 18f - 0.5f).coerceIn(0f, (gh - 1).toFloat())
                val iy0 = fy.toInt()
                val iy1 = min(iy0 + 1, gh - 1)
                val wy = fy - iy0
                for (tx in 0 until 12) {
                    val fx = ((tx + 0.5f) * gw / 12f - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                    val ix0 = fx.toInt()
                    val ix1 = min(ix0 + 1, gw - 1)
                    val wx = fx - ix0

                    val v00 = luma[(y0 + iy0) * w + (x0 + ix0)]
                    val v10 = luma[(y0 + iy0) * w + (x0 + ix1)]
                    val v01 = luma[(y0 + iy1) * w + (x0 + ix0)]
                    val v11 = luma[(y0 + iy1) * w + (x0 + ix1)]
                    val interp = (v00 * (1 - wx) + v10 * wx) * (1 - wy) +
                        (v01 * (1 - wx) + v11 * wx) * wy
                    val inv = (232f - interp).coerceIn(0f, 255f)
                    vec[ty * 12 + tx] = inv
                    if (inv > maxVal) maxVal = inv
                }
            }
            val denom = if (maxVal > 0f) maxVal else 1f
            for (i in vec.indices) vec[i] /= denom

            var bestCh = '?'
            var bestDist = Float.MAX_VALUE
            for ((ch, tpl) in digitTemplates) {
                if (tpl.size != vec.size) continue
                var dist = 0f
                for (i in vec.indices) {
                    val d = vec[i] - tpl[i]
                    dist += d * d
                }
                if (dist < bestDist) {
                    bestDist = dist
                    bestCh = ch
                }
            }
            sb.append(bestCh)
        }

        val text = sb.toString()
        val slash = text.indexOf('/')
        if (slash <= 0 || slash >= text.length - 1) return null to null
        val left = text.substring(0, slash).toIntOrNull()
        val right = text.substring(slash + 1).toIntOrNull()
        return left to right
    }

    companion object {
        const val REF_W = 1080
        const val REF_H = 2340

        // Navigation & factory buttons
        val BACK_BTN = PointInt(75, 2205)
        val NEXT_FACTORY_BTN = PointInt(1035, 785)
        val PRODUCE_BTN = PointInt(755, 2215)
        val COLLECT_TRAY_BTN = PointInt(850, 1070)

        // Base deterministic anchor points (after Left Shortcut #1 -> Back)
        val SHORTCUT_EQUIP_BTN = PointInt(70, 1390)
        val SHORTCUT_TRADE_BTN = PointInt(70, 1530)
        val BASE_METAL_FACTORY_PT = PointInt(780, 1550)
        val BASE_FARM_PLOT_ANCHOR_PT = PointInt(250, 1550)
        val FARM_CLOSE_OCEAN_PT = PointInt(150, 650)
        val FARM_SICKLE_PT = PointInt(540, 2060)

        // Trade Port buttons (supports up to 3 ships for Lv.21+)
        val TRADE_CLOSE_BTN = PointInt(1005, 415)
        val TRADE_DELIVER_BTNS = listOf(
            PointInt(825, 865),
            PointInt(825, 1345),
            PointInt(825, 1825),
        )

        // Salvage (Xưởng Đóng Tàu Lặn) & Trash Boat (Tàu Nhặt Rác) buttons
        val MINIGAME_END_BTN = PointInt(540, 1825)   // 'Trở Về' (green) / 'Kết Thúc (Phát Hiện Cá Mập)' (purple)
        val MINIGAME_AUTO_BTN = PointInt(958, 2135)  // 'Tự Động' gear button
        val REWARD_DISMISS_PT = PointInt(540, 1600)  // 'Chạm Vào Bất Kỳ Đâu Để Đóng'

        // Zoomed-out Farm view plot grid (verified empirically on farm_open_verify.png)
        val FARM_PLOT_CENTERS = listOf(
            PointInt(615, 1080), // Ô đất 1 (góc trên phải)
            PointInt(500, 1170), // Ô đất 2 (giữa)
            PointInt(390, 1250), // Ô đất 3 (dưới trái - khi mở khóa)
            PointInt(275, 1340), // Ô đất 4 (mở rộng)
            PointInt(730, 990),  // Ô đất 5 (mở rộng)
            PointInt(500, 990),  // Ô đất 6 (mở rộng)
        )

        private val FARM_SEED_XS = intArrayOf(95, 260, 425, 590, 755, 920)
        private val FARM_SEED_YS = intArrayOf(1915, 2070, 2225)

        private val QUEUE_XS = intArrayOf(115, 285, 455, 625, 795, 965)
        private const val QUEUE_Y = 1340
        private val RECIPE_XS = intArrayOf(170, 355, 540, 725, 910)
        private val RECIPE_YS = intArrayOf(1545, 1720)

        private const val EMPTY_QUEUE_STD_THRESHOLD = 12.0
        private const val UNLOCKED_GREEN_MARGIN = 30.0
        private const val RED_MISSING_PIXEL_THRESHOLD = 10
        private const val COLLECT_YELLOW_PIXEL_THRESHOLD = 250
        private const val SAME_TITLE_DIFF_THRESHOLD = 15.0
        const val TITLE_CHANGED_DIFF_THRESHOLD = 24.0
    }
}
