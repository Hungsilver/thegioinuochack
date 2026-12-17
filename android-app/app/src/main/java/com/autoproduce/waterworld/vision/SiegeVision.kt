package com.autoproduce.waterworld.vision

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import kotlin.math.min

enum class SiegeScreen { WORLD_MAP, SIEGE_MODAL, CITY_POPUP, FLEET_PICKER, SPEEDUP_GUARD, REWARD, UNKNOWN }

enum class OrderKind { ATTACK, DEFEND }

data class SiegeOrder(
    val slot: Int,
    val center: PointF2,
    val kind: OrderKind,
    val hasGreenFlag: Boolean = false,
)

/**
 * Vision for "Tranh Đoạt Thành Trì" (Fortress Conquest):
 *  - Detects the left-side Alliance Siege Orders (Red "Tấn Công" horn vs Blue "Phòng Thủ" castle).
 *  - Detects the Fortress popup ("Thành phố: ...") and targets ONLY the rightmost circular action
 *    button ("Tấn Công" on 2-button enemy forts or "Đi Đến" on 3-button allied forts; NEVER "Chiêu Mộ").
 *  - Reuses IntelVision's Fleet Picker & World Map detectors, plus standby-fleet ("Đang chuẩn bị chiến đấu")
 *    detection so all 3 fleets stay saturated without ever tapping ">>" Speed-Up.
 *  - Detects the "Tranh Đoạt Thành Trì" event modal and claimable golden milestone chests.
 *  - Hard safety guard for "Tăng Tốc Bằng Kim Cương" popup (closes immediately with X).
 *
 * Pure Kotlin (no Android imports) for deterministic JVM unit testing on real screenshots.
 */
class SiegeVision(val intel: IntelVision = IntelVision()) {

    fun classifyScreen(f: Frame): SiegeScreen {
        if (isSpeedupPopup(f)) return SiegeScreen.SPEEDUP_GUARD
        if (intel.isReward(f)) return SiegeScreen.REWARD
        if (intel.isFleetPicker(f)) return SiegeScreen.FLEET_PICKER
        if (isSiegeModal(f)) return SiegeScreen.SIEGE_MODAL
        if (findCityActionButton(f) != null) return SiegeScreen.CITY_POPUP
        if (intel.isWorldMap(f)) return SiegeScreen.WORLD_MAP
        return SiegeScreen.UNKNOWN
    }

    /**
     * Hard safety guard: detects the "Tăng Tốc" ("Tăng Tốc Bằng Kim Cương") popup so the bot
     * immediately closes it via X and NEVER spends diamonds.
     */
    fun isSpeedupPopup(f: Frame): Boolean {
        val yellowBtn = f.frac(430f, 1385f, 675f, 1485f, 6f) { r, g, b ->
            r > 205 && g > 150 && b < 85
        }
        if (yellowBtn < 0.22f) return false
        val headerPurple = f.frac(160f, 815f, 860f, 895f, 10f) { r, g, b ->
            b > 140 && r in 80..155 && g in 80..150 && b > g + 25
        }
        return headerPurple >= 0.45f
    }

    fun speedupClosePoint(): PointF2 = PointF2(945f, 855f)

    /** Detects the "Tranh Đoạt Thành Trì" event popup (blue "Đi Đến" + pink reward ribbon + teal chest bar). */
    fun isSiegeModal(f: Frame): Boolean {
        val goBlue = f.frac(410f, 1785f, 670f, 1885f, 8f) { r, g, b ->
            b > 200 && g in 110..195 && r < 95 && b - r > 110
        }
        if (goBlue < 0.28f) return false
        val pinkRibbon = f.frac(250f, 1470f, 820f, 1525f, 8f) { r, g, b ->
            r > 210 && g > 135 && b > 175 && r > g + 25
        }
        if (pinkRibbon < 0.30f) return false
        val chestBand = f.frac(150f, 1225f, 930f, 1275f, 10f) { r, g, b ->
            g > 100 && b > 105 && r < 85
        }
        return chestBand >= 0.30f
    }

    fun siegeModalOpenPoint(): PointF2 = PointF2(330f, 200f)

    fun siegeModalClosePoint(): PointF2 = PointF2(952f, 458f)

    /** True when the World Map "Tranh Đoạt Thành Trì" top icon shows a red "!" notification badge. */
    fun hasSiegeRedBadge(f: Frame): Boolean {
        val red = f.frac(350f, 100f, 412f, 165f, 3f) { r, g, b ->
            r > 180 && g < 68 && b < 68
        }
        return red >= 0.008f
    }

    /**
     * Scans the visible milestone chests in SIEGE_MODAL and returns the center of the first
     * golden chest that does NOT already have a green checkmark.
     * Checks the 4 default slot centers first, then scans across the chest bar so chests #5+
     * at any horizontal scroll offset are also detected cleanly.
     */
    fun findClaimableChest(f: Frame): PointF2? {
        for (cx in CHEST_XS) {
            if (isChestClaimableAt(f, cx)) return PointF2(cx, CHEST_Y)
        }
        var cx = 185f
        while (cx <= 835f) {
            if (isChestClaimableAt(f, cx)) return PointF2(cx, CHEST_Y)
            cx += 30f
        }
        return null
    }

    /** Counts how many of the 4 visible milestone chest slots already have a green checkmark. */
    fun countClaimedChests(f: Frame): Int {
        var claimed = 0
        for (cx in CHEST_XS) {
            val greenCheck = f.frac(cx - 55f, 1305f, cx + 55f, 1425f, 5f) { r, g, b ->
                g > 165 && g - r > 45 && g - b > 45
            }
            if (greenCheck >= 0.04f) claimed++
        }
        return claimed
    }

    /** Horizontal drag points to scroll the milestone chest row left and reveal chests #5+. */
    fun chestRowSwipeLeftPoints(): List<PointF2> = listOf(PointF2(820f, CHEST_Y), PointF2(200f, CHEST_Y))

    private fun isChestClaimableAt(f: Frame, cx: Float): Boolean {
        val gold = f.frac(cx - 65f, 1295f, cx + 65f, 1435f, 5f) { r, g, b ->
            r > 195 && g > 145 && b < 95
        }
        if (gold < 0.10f) return false
        val greenCheck = f.frac(cx - 85f, 1305f, cx + 85f, 1425f, 5f) { r, g, b ->
            g > 165 && g - r > 45 && g - b > 45
        }
        return greenCheck < 0.025f
    }

    /**
     * Scans the left-side Alliance Siege Orders column on World Map (below the minimap).
     * Distinguishes Red "Tấn Công" horn orders from Blue "Phòng Thủ" castle orders.
     */
    fun scanLeftSiegeOrders(f: Frame): List<SiegeOrder> {
        val out = ArrayList<SiegeOrder>(4)
        for (idx in ORDER_SLOT_YS.indices) {
            val cy = ORDER_SLOT_YS[idx]
            val greenFlag = f.frac(15f, cy - 65f, 65f, cy - 10f, 3f) { r, g, b ->
                g > 165 && g - b > 80 && r < 185
            } >= 0.035f
            val redFrac = f.frac(28f, cy - 45f, 138f, cy + 35f, 4f) { r, g, b ->
                r > 175 && g < 75 && b < 75
            }
            if (redFrac >= 0.10f) {
                out.add(SiegeOrder(idx, PointF2(85f, cy), OrderKind.ATTACK, greenFlag))
                continue
            }
            val blueFrac = f.frac(28f, cy - 45f, 138f, cy + 35f, 4f) { r, g, b ->
                b > 175 && r < 85 && g < 125
            }
            if (blueFrac >= 0.08f && redFrac < 0.05f) {
                out.add(SiegeOrder(idx, PointF2(85f, cy), OrderKind.DEFEND, greenFlag))
            }
        }
        return out
    }

    /**
     * Detects a Fortress popup ("Thành phố: ...") on World Map and returns the rightmost dark-navy
     * circular action button:
     *  - Enemy fortress (2 circles): "Đồn Trú" | "Tấn Công" -> returns "Tấn Công".
     *  - Allied fortress (3 circles): "Chiêu Mộ" | "Đồn Trú" | "Đi Đến" -> returns "Đi Đến".
     * NEVER taps "Chiêu Mộ" (leftmost) and rejects single-button / non-fortress popups.
     */
    fun findCityActionButton(f: Frame): PointF2? {
        val cardBottom = findFortressCardBottom(f) ?: return null
        val bandTop = cardBottom + 60f
        val bandBot = cardBottom + 205f
        if (bandBot > f.yb(2200)) return null
        val circleCy = cardBottom + 132f

        val circles = ArrayList<Float>()
        var runStart = -1f
        var runEnd = -1f
        var darkHits = 0
        var cols = 0
        var x = 220f
        while (x <= 860f) {
            val darkFrac = f.frac(x, bandTop, x + 3.5f, bandBot, 4f) { r, g, b ->
                b > 70 && r < 58 && g < 62 && b - r > 32
            }
            val iconOrDarkFrac = f.frac(x, bandTop, x + 3.5f, bandBot, 4f) { r, g, b ->
                (b > 70 && r < 58 && g < 62 && b - r > 32) || (r > 195 && g > 155 && b < 110)
            }
            if (iconOrDarkFrac >= 0.24f) {
                if (runStart < 0f) { runStart = x; darkHits = 0; cols = 0 }
                runEnd = x
                cols++
                if (darkFrac >= 0.14f) darkHits++
            } else if (runStart >= 0f && x - runEnd > 18f) {
                if (runEnd - runStart in 52f..150f && darkHits * 4 >= cols) {
                    circles.add((runStart + runEnd) / 2f)
                }
                runStart = -1f
            }
            x += 4f
        }
        if (runStart >= 0f && runEnd - runStart in 52f..150f && darkHits * 4 >= cols) {
            circles.add((runStart + runEnd) / 2f)
        }
        if (circles.size !in 2..3) return null
        for (i in 0 until circles.size - 1) {
            if (circles[i + 1] - circles[i] !in 115f..190f) return null
        }
        return PointF2(circles.last(), circleCy)
    }

    /**
     * Counts how many of the 3 bottom-left World Map fleets are ready to deploy for Siege:
     * includes BOTH "Nhàn Rỗi" (idle) AND "Đang chuẩn bị chiến đấu" (standby cyan helmet badge).
     */
    fun countAvailableFleetsOnWorldMap(f: Frame): Int {
        val y0 = f.yb(2002); val y1 = f.yb(2022)
        var avail = 0
        for (x0 in WORLD_FLEET_XS) {
            // Check "Nhàn Rỗi" white text
            val ltxt = countPred(f, x0 + 38f, y0, x0 + 60f, y1, 2f) { r, g, b -> min(r, min(g, b)) > 140 }
            val rtxt = countPred(f, x0 + 95f, y0, x0 + 126f, y1, 2f) { r, g, b -> min(r, min(g, b)) > 140 }
            if (ltxt >= 20 && rtxt >= 44) {
                avail++
                continue
            }
            // Check "Đang chuẩn bị chiến đấu" cyan badge at bottom-left of portrait
            val cyanStandby = f.frac(x0 + 4f, f.yb(1990), x0 + 44f, f.yb(2026), 3f) { r, g, b ->
                b > 150 && g > 140 && r < 95
            }
            if (cyanStandby >= 0.04f) {
                avail++
            }
        }
        return avail
    }

    private fun findFortressCardBottom(f: Frame): Float? {
        val yMax = min(f.yb(1450), f.refH - 350f)
        var bestLen = 0f
        var bestBot = 0f
        var curTop = -1f
        var lastOk = -1f
        var y = 240f
        while (y <= yMax) {
            val left = f.frac(172f, y, 190f, y + 3.5f, 4f) { r, g, b ->
                r > 180 && g > 185 && b > 215 && b >= r
            }
            val right = f.frac(890f, y, 908f, y + 3.5f, 4f) { r, g, b ->
                r > 180 && g > 185 && b > 215 && b >= r
            }
            if (0.5f * (left + right) >= 0.35f) {
                if (curTop < 0f) curTop = y
                lastOk = y
            } else if (curTop >= 0f && y - lastOk > 16f) {
                val len = lastOk - curTop
                if (len > bestLen) { bestLen = len; bestBot = lastOk }
                curTop = -1f
            }
            y += 4f
        }
        if (curTop >= 0f) {
            val len = lastOk - curTop
            if (len > bestLen) { bestLen = len; bestBot = lastOk }
        }
        return if (bestLen >= 380f) bestBot else null
    }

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
        private val ORDER_SLOT_YS = floatArrayOf(485f, 645f, 805f, 965f)
        private val CHEST_XS = floatArrayOf(205f, 395f, 585f, 775f)
        private const val CHEST_Y = 1365f
        private val WORLD_FLEET_XS = floatArrayOf(10f, 152f, 294f)
    }
}
