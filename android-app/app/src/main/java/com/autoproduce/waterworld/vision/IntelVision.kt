package com.autoproduce.waterworld.vision

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.Rgb
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class IntelScreen { INTEL_MAP, WORLD_MAP, TARGET_POPUP, CITY_SCOUT, FLEET_PICKER, REWARD, UNKNOWN }

enum class PinRarity(val rank: Int) { GOLD(0), PURPLE(1), BLUE(2) }

enum class PinState { CLAIMABLE, READY, IN_PROGRESS }

data class IntelPin(
    val center: PointF2,
    val rarity: PinRarity,
    val state: PinState,
    val topChroma: Int,
)

data class FleetPickerState(
    val checkedRow: Int,
    val anyIdleRow: Int,
    val idleCount: Int,
    val xuatQuan: PointF2,
    val closeBtn: PointF2,
) {
    val ready: Boolean get() = checkedRow >= 0
}

/**
 * Vision for "Tình Báo Liên Minh" (World Intelligence): classifies the active screen, detects
 * mission pins by rarity and completion/marching state, finds target action / scout buttons,
 * reads fleet availability in "Chọn Hạm Đội", and guards against VIP / paywall taps.
 *
 * Pure Kotlin (no Android classes) so all rules run in JVM unit tests over real screenshots.
 */
class IntelVision {

    // ------------------------------------------------------------------ screen classification

    fun classifyScreen(f: Frame): IntelScreen {
        if (isReward(f)) return IntelScreen.REWARD
        if (isFleetPicker(f)) return IntelScreen.FLEET_PICKER
        if (isIntelMap(f)) return IntelScreen.INTEL_MAP
        if (findCityScoutButton(f) != null) return IntelScreen.CITY_SCOUT
        if (findTargetActionButton(f) != null) return IntelScreen.TARGET_POPUP
        if (isWorldMap(f)) return IntelScreen.WORLD_MAP
        return IntelScreen.UNKNOWN
    }

    fun isReward(f: Frame): Boolean {
        val bannerOk = TOP_SHIFTS.any { hasRewardBannerAt(f, 175f + it) }
            || hasRewardBannerAt(f, f.yc(175f).coerceAtLeast(80f))
        if (!bannerOk) return false
        val darkBg = f.frac(180f, f.yb(1200), 900f, f.yb(1700), 18f) { r, g, b ->
            abs(r - 48) <= 32 && abs(g - 71) <= 32 && abs(b - 105) <= 32
        }
        val lav = lavenderCardFrac(f)
        return darkBg >= 0.75f && lav < 0.15f
    }

    private fun hasRewardBannerAt(f: Frame, y0: Float): Boolean {
        val y1 = y0 + 90f
        val pinkFrac = f.frac(240f, y0, 840f, y1, 8f) { r, g, b ->
            r > 180 && b > 180 && g < 195
        }
        if (pinkFrac < 0.10f) return false
        val banner = f.frac(240f, y0, 840f, y1, 8f) { r, g, b ->
            (r > 180 && b > 180 && g < 195) || (r in 25..75 && g in 25..75 && b in 70..135)
        }
        return banner >= 0.55f
    }

    fun isFleetPicker(f: Frame): Boolean {
        val greenBtn = f.frac(180f, f.yc(1645), 495f, f.yc(1750), 6f) { r, g, _ -> g > 155 && r < 115 && g - r > 55 }
        if (greenBtn < 0.28f) return false
        val blueBtn = f.frac(605f, f.yc(1645), 900f, f.yc(1750), 6f) { r, g, b -> isSolidActionBlue(r, g, b) }
        return blueBtn >= 0.28f
    }

    fun isIntelMap(f: Frame): Boolean {
        val cyanTop = max(
            f.frac(160f, 136f, 840f, 158f, 8f, ::isIntelCyan),
            f.frac(160f, 250f, 840f, 320f, 10f, ::isIntelCyan),
        )
        if (cyanTop < 0.45f) return false
        val cyanEdge = max(
            f.frac(1052f, 480f, 1076f, 860f, 6f, ::isIntelCyan),
            max(
                f.frac(1044f, 260f, 1074f, 420f, 6f, ::isIntelCyan),
                f.frac(4f, 480f, 28f, 860f, 6f, ::isIntelCyan),
            ),
        )
        return cyanEdge >= 0.35f
    }

    fun isWorldMap(f: Frame): Boolean {
        val topBar = TOP_SHIFTS.any {
            f.frac(80f, 15f + it, 220f, 65f + it, 8f) { r, g, b -> b > 70 && r < 45 && g < 45 } >= 0.25f
        }
        if (!topBar) return false
        val bottomNav = f.frac(430f, f.yb(2220), 650f, f.yb(2290), 10f) { r, g, b ->
            Rgb(r, g, b).near(WORLD_NAV_BG, 28)
        }
        if (bottomNav < 0.35f) return false
        val intelYellow = f.frac(45f, f.yb(1735), 130f, f.yb(1845), 4f) { r, g, b ->
            r > 190 && g > 165 && b < 100
        }
        return intelYellow >= 0.015f
    }

    // ------------------------------------------------------------------ world & target actions

    fun intelButtonPoint(f: Frame): PointF2 = PointF2(88f, f.yb(1790))

    fun intelBackButtonPoint(f: Frame): PointF2 = PointF2(99f, f.yb(2185))

    fun rewardDismissPoint(f: Frame): PointF2 = PointF2(540f, f.yb(1800))

    /** Counts how many of the 3 bottom-left World Map fleet portraits show "Nhàn Rỗi" (excludes marching and "Đang trú phòng"). */
    fun countIdleFleetsOnWorldMap(f: Frame): Int {
        val y0 = f.yb(2002); val y1 = f.yb(2022)
        var idle = 0
        for (x0 in WORLD_FLEET_XS) {
            val ltxt = countPred(f, x0 + 38f, y0, x0 + 60f, y1, 2f) { r, g, b ->
                min(r, min(g, b)) > 140
            }
            val rtxt = countPred(f, x0 + 95f, y0, x0 + 126f, y1, 2f) { r, g, b ->
                min(r, min(g, b)) > 140
            }
            if (ltxt >= 20 && rtxt >= 44) idle++
        }
        return idle
    }

    /** True when the World Map "Tình Báo" shortcut button has the green checkmark ✅ badge. */
    fun hasWorldIntelCheckmark(f: Frame): Boolean =
        countPred(f, 94f, f.yb(1755), 138f, f.yb(1802), 2f) { r, g, b ->
            g > 155 && g - b > 45 && g - r > 15
        } >= 110

    fun claimAllPoint(f: Frame): PointF2 = PointF2(540f, f.yb(2205))

    /** True when the red Back button at bottom-left is visible (not covered by a mission preview card). */
    fun hasIntelBackButton(f: Frame): Boolean =
        f.frac(20f, f.yb(2130), 170f, f.yb(2240), 8f) { r, g, _ -> r > 200 && g < 90 } >= 0.25f

    /**
     * Grey "Nhận Tất Cả" (~rgb 143,143,143) opens the Thẻ Tháng VIP paywall when clicked.
     * Only return true when the button itself is vividly colored (not grey and not covered by a card).
     */
    fun isClaimAllEnabled(f: Frame): Boolean {
        if (!hasIntelBackButton(f)) return false
        val y0 = f.yb(2172); val y1 = f.yb(2240)
        val colored = f.frac(395f, y0, 685f, y1, 8f) { r, g, b ->
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            (mx - mn) > 55 && (b > 170 || g > 160)
        }
        return colored >= 0.30f
    }

    /**
     * Locates the centered lavender popup card's vertical bounds [top, bottom] in ref coords across the
     * viewport so button scans work regardless of where on screen the mission target spawns.
     */
    private fun findLavenderCard(f: Frame): Pair<Float, Float>? {
        val yMax = min(f.yb(2100), f.refH - 150f)
        var bestLen = 0f
        var bestTop = 0f
        var bestBot = 0f
        var curTop = -1f
        var lastOk = -1f
        var y = 150f
        while (y <= yMax) {
            val left = f.frac(170f, y, 188f, y + 3.5f, 4f) { r, g, b ->
                r > 180 && g > 185 && b > 215 && b >= r
            }
            val right = f.frac(892f, y, 910f, y + 3.5f, 4f) { r, g, b ->
                r > 180 && g > 185 && b > 215 && b >= r
            }
            if (0.5f * (left + right) >= 0.35f) {
                if (curTop < 0f) curTop = y
                lastOk = y
            } else if (curTop >= 0f && y - lastOk > 16f) {
                val len = lastOk - curTop
                if (len > bestLen) { bestLen = len; bestTop = curTop; bestBot = lastOk }
                curTop = -1f
            }
            y += 4f
        }
        if (curTop >= 0f) {
            val len = lastOk - curTop
            if (len > bestLen) { bestLen = len; bestTop = curTop; bestBot = lastOk }
        }
        return if (bestLen >= 260f) bestTop to bestBot else null
    }

    /** Detects a centered target popup's single blue action button (Giải Cứu / Chiếm Đóng / Trục Vớt / Công Kích / Thu Thập). */
    fun findTargetActionButton(f: Frame): PointF2? {
        val (cardTop, cardBottom) = findLavenderCard(f) ?: return null
        val yStart = max(cardTop + 120f, cardBottom - 320f)
        val yEnd = cardBottom - 10f
        val runs = ArrayList<Pair<Float, Float>>()
        var curStart = -1f
        var curEnd = -1f
        var y = yStart
        while (y <= yEnd) {
            val rowFrac = f.frac(395f, y, 680f, y + 3.5f, 6f) { r, g, b -> isSolidActionBlue(r, g, b) }
            if (rowFrac >= 0.42f) {
                if (curStart < 0f) curStart = y
                curEnd = y
            } else if (curStart >= 0f) {
                if (curEnd - curStart >= 12f) runs.add(curStart to curEnd)
                curStart = -1f
            }
            y += 4f
        }
        if (curStart >= 0f && curEnd - curStart >= 12f) runs.add(curStart to curEnd)

        var by0 = -1f
        var by1 = -1f
        for ((a, b) in runs) {
            if (b - a in 64f..135f) { by0 = a; by1 = b; break }
        }
        if (by0 < 0f) {
            for (i in 0 until runs.size - 1) {
                val y0 = runs[i].first
                val y1 = runs[i + 1].second
                val gap = runs[i + 1].first - runs[i].second
                if (y1 - y0 in 75f..135f && gap in 16f..75f) { by0 = y0; by1 = y1; break }
            }
        }
        if (by0 < 0f) return null

        var minBx = Float.MAX_VALUE
        var maxBx = -1f
        var bx = 260f
        while (bx <= 820f) {
            val colFrac = f.frac(bx, by0, bx + 3.5f, by1, 4f) { r, g, b -> isSolidActionBlue(r, g, b) }
            if (colFrac >= 0.25f) {
                if (bx < minBx) minBx = bx
                if (bx > maxBx) maxBx = bx
            }
            bx += 4f
        }
        val btnCx = if (minBx < maxBx) (minBx + maxBx) / 2f else 538f
        return PointF2(btnCx, (by0 + by1) / 2f)
    }

    /**
     * Detects a city/HQ popup ("Điều Tra Trụ Sở Địch" with 4 buttons or an owned "Thành phố"
     * popup with 3 buttons) and returns the rightmost dark-navy circle ("Trinh Sát" / Scout),
     * NEVER "Chiêu Mộ" / "Tuyên Chiến" / "Đồn Trú".
     */
    fun findCityScoutButton(f: Frame): PointF2? {
        val (_, cardBottom) = findLavenderCard(f) ?: return null
        // If a single wide blue action button is present, it is a regular TARGET_POPUP, not a city menu.
        if (findTargetActionButton(f) != null) return null
        val bandTop = cardBottom + 75f
        val bandBot = cardBottom + 195f
        if (bandBot > f.yb(2220)) return null
        val circleCy = cardBottom + 132f

        val circles = ArrayList<Float>()
        var runStart = -1f
        var runEnd = -1f
        var darkHits = 0
        var cols = 0
        var x = 200f
        while (x <= 860f) {
            val darkFrac = f.frac(x, bandTop, x + 3.5f, bandBot, 4f) { r, g, b ->
                b > 70 && r < 55 && g < 60 && b - r > 35
            }
            val handOrDarkFrac = f.frac(x, bandTop, x + 3.5f, bandBot, 4f) { r, g, b ->
                (b > 70 && r < 55 && g < 60 && b - r > 35) || (r > 180 && g > 140 && b > 100)
            }
            if (handOrDarkFrac >= 0.25f) {
                if (runStart < 0f) { runStart = x; darkHits = 0; cols = 0 }
                runEnd = x
                cols++
                if (darkFrac >= 0.14f) darkHits++
            } else if (runStart >= 0f && x - runEnd > 20f) {
                if (runEnd - runStart in 50f..145f && darkHits * 4 >= cols) {
                    circles.add((runStart + runEnd) / 2f)
                }
                runStart = -1f
            }
            x += 4f
        }
        if (runStart >= 0f && runEnd - runStart in 50f..145f && darkHits * 4 >= cols) {
            circles.add((runStart + runEnd) / 2f)
        }
        if (circles.size !in 3..4) return null
        for (i in 0 until circles.size - 1) {
            if (circles[i + 1] - circles[i] !in 125f..185f) return null
        }
        return PointF2(circles.last(), circleCy)
    }

    // ------------------------------------------------------------------ intel map pins

    fun scanPins(f: Frame): List<IntelPin> {
        val yMin = max(200f, f.yc(580))
        val yMax = min(if (hasIntelBackButton(f)) f.yb(2040) else f.yb(1890), f.refH - 1f)
        val step = 4
        val xStart = 88
        val xEnd = 1020
        val cols = (xEnd - xStart) / step + 1
        val rows = ((yMax - yMin).toInt() / step) + 1
        if (cols <= 0 || rows <= 0) return emptyList()

        val cls = ByteArray(cols * rows)
        for (gy in 0 until rows) {
            val y = yMin + gy * step
            for (gx in 0 until cols) {
                val x = (xStart + gx * step).toFloat()
                if (f.masked(x, y)) continue
                val c = f.rgb(x, y)
                val r = red(c); val g = green(c); val b = blue(c)
                cls[gy * cols + gx] = classifyPinPixel(r, g, b)
            }
        }

        val seen = BooleanArray(cls.size)
        val out = ArrayList<IntelPin>()
        val q = IntArray(cls.size)
        for (idx in cls.indices) {
            if (cls[idx].toInt() == 0 || seen[idx]) continue
            var qh = 0; var qt = 0
            q[qt++] = idx; seen[idx] = true
            var minX = Int.MAX_VALUE; var maxX = -1
            var minY = Int.MAX_VALUE; var maxY = -1
            var cntBlue = 0; var cntPurple = 0; var cntGold = 0
            val chromas = IntArray(512)
            var chromaN = 0

            while (qh < qt) {
                val cur = q[qh++]
                val gx = cur % cols
                val gy = cur / cols
                val px = xStart + gx * step
                val py = (yMin + gy * step).toInt()
                if (px < minX) minX = px; if (px > maxX) maxX = px
                if (py < minY) minY = py; if (py > maxY) maxY = py
                when (cls[cur].toInt()) {
                    1 -> cntBlue++
                    2 -> cntPurple++
                    3 -> cntGold++
                }
                val c = f.rgb(px.toFloat(), py.toFloat())
                val r = red(c); val g = green(c); val b = blue(c)
                val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
                if (mn < 175 && chromaN < chromas.size) chromas[chromaN++] = mx - mn

                for (dy in -1..1) {
                    val ny = gy + dy
                    if (ny < 0 || ny >= rows) continue
                    for (dx in -1..1) {
                        val nx = gx + dx
                        if (nx < 0 || nx >= cols) continue
                        val ni = ny * cols + nx
                        if (!seen[ni] && cls[ni].toInt() != 0) {
                            seen[ni] = true
                            q[qt++] = ni
                        }
                    }
                }
            }

            val total = cntBlue + cntPurple + cntGold
            val bw = maxX - minX; val bh = maxY - minY
            if (total < 24 || bw !in 52..165 || bh !in 52..165) continue

            val cx = (minX + maxX) / 2f
            val cy = (minY + maxY) / 2f
            val rarity = when {
                cntGold >= cntPurple && cntGold >= cntBlue && cntGold >= 12 -> PinRarity.GOLD
                cntPurple >= cntBlue && cntPurple >= 12 -> PinRarity.PURPLE
                else -> PinRarity.BLUE
            }

            val hasCheck = f.frac(cx + 20f, cy - 82f, cx + 72f, cy - 32f, 3f) { r, g, b ->
                g > 165 && r < 115 && b < 125 && g - r > 60
            } >= 0.06f

            val topChroma = if (chromaN == 0) 0 else {
                val slice = chromas.copyOf(chromaN).apply { sort() }
                slice[((chromaN - 1) * 0.90f).toInt().coerceIn(0, chromaN - 1)]
            }

            val state = when {
                hasCheck -> PinState.CLAIMABLE
                rarity == PinRarity.BLUE && topChroma < 140 -> PinState.IN_PROGRESS
                rarity != PinRarity.BLUE && topChroma < 120 -> PinState.IN_PROGRESS
                else -> PinState.READY
            }
            out.add(IntelPin(PointF2(cx, cy), rarity, state, topChroma))
        }

        return out.sortedWith(compareBy({ (it.center.y / 80f).toInt() }, { it.center.x }))
    }

    private fun classifyPinPixel(r: Int, g: Int, b: Int): Byte {
        // Vivid Gold/orange or faded tan-brown Gold (in-progress) pin; parchment map has b > r
        if ((r > 195 && g in 115..205 && b < 95 && r - b > 105) ||
            (r > 130 && g in 95..165 && b in 65..125 && r - b > 28 && r > g + 8)
        ) return 3
        // Purple rarity pin (active or faded in-progress)
        if (r > 112 && b > 150 && g < 118 && b - g > 48) return 2
        // Blue pin (excludes blue-grey parchment map where b - r <= 68)
        if (b > 148 && g in 80..185 && r < 95 && b - r > 78) return 1
        return 0
    }

    // ------------------------------------------------------------------ fleet picker

    fun analyzeFleetPicker(f: Frame): FleetPickerState {
        var checkedRow = -1
        var anyIdleRow = -1
        var idleCount = 0
        for (row in FLEET_ROW_YS.indices) {
            val ry = f.yc(FLEET_ROW_YS[row])
            val greenCount = countPred(f, 42f, ry - 36f, 118f, ry + 36f, 3f) { r, g, b ->
                g > 155 && g - b > 45 && g - r > 10
            }
            if (greenCount >= 20) {
                idleCount++
                if (checkedRow < 0) checkedRow = row
                if (anyIdleRow < 0) anyIdleRow = row
                continue
            }
            val darkOutline = countPred(f, 45f, ry - 30f, 108f, ry + 30f, 3f) { r, g, b ->
                max(r, max(g, b)) < 95
            }
            if (darkOutline >= 20) {
                idleCount++
                if (anyIdleRow < 0) anyIdleRow = row
            }
        }
        return FleetPickerState(
            checkedRow = checkedRow,
            anyIdleRow = anyIdleRow,
            idleCount = idleCount,
            xuatQuan = PointF2(752f, f.yc(1697)),
            closeBtn = PointF2(1027f, f.yc(536)),
        )
    }

    fun rowCheckboxPoint(f: Frame, row: Int): PointF2 =
        PointF2(72f, f.yc(FLEET_ROW_YS[row.coerceIn(0, FLEET_ROW_YS.lastIndex)]))

    fun rowCheckboxPoint(row: Int): PointF2 = PointF2(72f, FLEET_ROW_YS[row.coerceIn(0, FLEET_ROW_YS.lastIndex)])

    // ------------------------------------------------------------------ helpers

    private fun lavenderCardFrac(f: Frame): Float =
        f.frac(200f, f.yc(650), 880f, f.yc(950), 16f) { r, g, b -> r > 190 && g > 195 && b > 220 && b >= r }

    private fun isIntelCyan(r: Int, g: Int, b: Int): Boolean =
        b > 165 && g > 135 && r < 75 && b - r > 100

    private fun isSolidActionBlue(r: Int, g: Int, b: Int): Boolean =
        b > 205 && g in 110..195 && r < 85 && b - r > 120

    private inline fun countPred(
        f: Frame,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        step: Float,
        pred: (Int, Int, Int) -> Boolean,
    ): Int {
        var hit = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                if (!f.masked(x, y)) {
                    val c = f.rgb(x, y)
                    if (pred(red(c), green(c), blue(c))) hit++
                }
                x += step
            }
            y += step
        }
        return hit
    }

    companion object {
        // A camera hole pushes the game's top bar down by its height, which differs per phone.
        private val TOP_SHIFTS = floatArrayOf(0f, 20f, 40f, 60f, 80f, 100f, 120f)
        private val WORLD_NAV_BG = Rgb(210, 209, 243)
        private val FLEET_ROW_YS = floatArrayOf(650f, 970f, 1290f)
        private val WORLD_FLEET_XS = floatArrayOf(10f, 152f, 294f)
    }
}
