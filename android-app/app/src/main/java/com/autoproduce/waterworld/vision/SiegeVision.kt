package com.autoproduce.waterworld.vision

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class SiegeScreen { WORLD_MAP, SIEGE_MODAL, CITY_POPUP, FLEET_PICKER, SPEEDUP_GUARD, REWARD, UNKNOWN }

enum class OrderKind { ATTACK, DEFEND }

/** World Map fleet badge: "Nhàn Rỗi", "Đang chuẩn bị chiến đấu", or anything else (marching, garrisoned, repairing). */
enum class WorldFleet { IDLE, STANDBY, BUSY }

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
        val yellowBtn = f.frac(430f, f.yc(1385), 675f, f.yc(1485), 6f) { r, g, b ->
            r > 205 && g > 150 && b < 85
        }
        if (yellowBtn < 0.22f) return false
        val headerPurple = f.frac(160f, f.yc(815), 860f, f.yc(895), 10f) { r, g, b ->
            b > 140 && r in 80..155 && g in 80..150 && b > g + 25
        }
        return headerPurple >= 0.45f
    }

    fun speedupClosePoint(f: Frame): PointF2 = PointF2(945f, f.yc(855))

    /** Detects the "Tranh Đoạt Thành Trì" event popup (blue "Đi Đến" + pink reward ribbon + teal chest bar). */
    fun isSiegeModal(f: Frame): Boolean {
        val goBlue = f.frac(410f, f.yc(1785), 670f, f.yc(1885), 8f) { r, g, b ->
            b > 200 && g in 110..195 && r < 95 && b - r > 110
        }
        if (goBlue < 0.28f) return false
        val pinkRibbon = f.frac(250f, f.yc(1470), 820f, f.yc(1525), 8f) { r, g, b ->
            r > 210 && g > 135 && b > 175 && r > g + 25
        }
        if (pinkRibbon < 0.30f) return false
        val chestBand = f.frac(150f, f.yc(1225), 930f, f.yc(1275), 10f) { r, g, b ->
            g > 100 && b > 105 && r < 85
        }
        return chestBand >= 0.30f
    }

    fun siegeModalOpenPoint(): PointF2 = PointF2(330f, 215f)

    fun siegeModalClosePoint(f: Frame): PointF2 = PointF2(952f, f.yc(458))

    /** True when the World Map "Tranh Đoạt Thành Trì" top icon shows a red "!" notification badge. */
    fun hasSiegeRedBadge(f: Frame): Boolean {
        // J7 (LCD) renders the badge crimson (b ≈ 80–100); K20 (AMOLED) renders it pure red.
        // Check both normal y=100..165 and punch-hole-shifted y=160..225 (e.g. S25 FE).
        val r1 = f.frac(350f, 100f, 412f, 165f, 3f) { r, g, b ->
            r > 180 && g < 80 && b < 110 && r - b > 100
        }
        val r2 = f.frac(350f, 160f, 412f, 225f, 3f) { r, g, b ->
            r > 180 && g < 80 && b < 110 && r - b > 100
        }
        return max(r1, r2) >= 0.008f
    }

    /**
     * Shift-invariant chest-bar scan: finds horizontal centers of all visible unlocked/active
     * milestone chests (golden body or bright yellow ring) regardless of auto-scroll offset.
     */
    private fun findChestRuns(f: Frame): List<Float> {
        val out = ArrayList<Float>(5)
        val y0 = f.yc(1290)
        val y1 = f.yc(1440)
        var runStart = -1f
        var runEnd = -1f
        var x = 120f
        while (x <= 944f) {
            val colFrac = f.frac(x, y0, x + 3.5f, y1, 4f) { r, g, b ->
                (r > 195 && g > 145 && b < 95) || (r > 225 && g > 195 && b < 65)
            }
            if (colFrac >= 0.08f) {
                if (runStart < 0f) runStart = x
                runEnd = x
            } else if (runStart >= 0f && x - runEnd > 16f) {
                if (runEnd - runStart in 75f..175f) out.add((runStart + runEnd) / 2f)
                runStart = -1f
            }
            x += 4f
        }
        if (runStart >= 0f && runEnd - runStart in 75f..175f) {
            out.add((runStart + runEnd) / 2f)
        }
        return out
    }

    /**
     * Scans the visible milestone chests in SIEGE_MODAL using shift-invariant run detection and
     * returns the true center of the first unlocked chest that does NOT have a green checkmark or countdown.
     */
    fun findClaimableChest(f: Frame): PointF2? {
        for (center in findChestRuns(f)) {
            if (isChestClaimableAt(f, center)) return PointF2(center, f.yc(CHEST_Y))
        }
        return null
    }

    /** Counts how many visible milestone chests already have a green checkmark. */
    fun countClaimedChests(f: Frame): Int = findChestRuns(f).count { center ->
        f.frac(center - 55f, f.yc(1305), center + 55f, f.yc(1425), 4f) { r, g, b ->
            g > 165 && g - r > 45 && g - b > 45
        } >= 0.04f
    }

    /** Horizontal drag points to scroll the milestone chest row left and reveal chests #5+. */
    fun chestRowSwipeLeftPoints(f: Frame): List<PointF2> = listOf(PointF2(820f, f.yc(CHEST_Y)), PointF2(200f, f.yc(CHEST_Y)))

    private fun isChestClaimableAt(f: Frame, center: Float): Boolean {
        val greenCheck = f.frac(center - 55f, f.yc(1305), center + 55f, f.yc(1425), 4f) { r, g, b ->
            g > 165 && g - r > 45 && g - b > 45
        }
        if (greenCheck >= 0.035f) return false
        val countdown = f.frac(center - 55f, f.yc(1405), center + 55f, f.yc(1445), 3f) { r, g, b ->
            min(r, min(g, b)) > 215
        }
        if (countdown >= 0.05f) return false
        val gold = f.frac(center - 60f, f.yc(1295), center + 60f, f.yc(1435), 4f) { r, g, b ->
            r > 195 && g > 145 && b < 95
        }
        val yellowRing = f.frac(center - 72f, f.yc(1285), center + 72f, f.yc(1445), 4f) { r, g, b ->
            r > 225 && g > 195 && b < 65
        }
        return gold >= 0.10f || yellowRing >= 0.018f
    }

    /** Coarse 12x3 grey signature of the milestone chest row to detect whether a swipe scrolled. */
    fun chestRowSignature(f: Frame): IntArray {
        val sig = IntArray(36)
        val y0 = f.yc(1310)
        val cellW = 60f
        val cellH = 110f / 3f
        for (gy in 0 until 3) for (gx in 0 until 12) {
            var sum = 0; var n = 0
            var y = y0 + gy * cellH
            while (y < y0 + (gy + 1) * cellH) {
                var x = 150f + gx * cellW
                while (x < 150f + (gx + 1) * cellW) {
                    val c = f.rgb(x, y)
                    sum += (red(c) + green(c) + blue(c)) / 3; n++
                    x += 6f
                }
                y += 6f
            }
            sig[gy * 12 + gx] = if (n > 0) sum / n else 0
        }
        return sig
    }

    /**
     * Scans the left-side Alliance Siege Orders column on World Map (below the minimap).
     * Distinguishes Red "Tấn Công" horn orders from Blue "Phòng Thủ" castle orders.
     */
    fun scanLeftSiegeOrders(f: Frame): List<SiegeOrder> {
        val out = ArrayList<SiegeOrder>(4)
        for (idx in ORDER_SLOT_YS.indices) {
            val cy = ORDER_SLOT_YS[idx]
            // The game's centred "18+" badge sits on the 4th order slot on short (16:9) screens.
            if (abs(cy - f.yc(BADGE18_Y)) < 110f) continue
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
     * Indices (0..2) of the bottom-left World Map fleets that can be sent now:
     * "Nhàn Rỗi" (idle) or "Đang chuẩn bị chiến đấu" (standby helmet badge).
     * "Đang trú phòng" (garrisoned, cyan tent badge) is NOT available — the fleet picker shows no
     * checkbox for it.
     */
    fun availableFleetSlots(f: Frame): List<Int> =
        fleetStates(f).withIndex().filter { it.value != WorldFleet.BUSY }.map { it.index }

    /** State of each of the 3 bottom-left World Map fleets. */
    fun fleetStates(f: Frame): List<WorldFleet> {
        val y0 = f.yb(2002); val y1 = f.yb(2022)
        return WORLD_FLEET_XS.map { x0 ->
            val ltxt = countPred(f, x0 + 38f, y0, x0 + 60f, y1, 2f) { r, g, b -> min(r, min(g, b)) > 140 }
            val rtxt = countPred(f, x0 + 95f, y0, x0 + 126f, y1, 2f) { r, g, b -> min(r, min(g, b)) > 140 }
            // Standby and garrison badges hold about the same cyan; the standby label
            // ("Đang chuẩn / bị chiến đấu") starts right next to the badge, the garrison one
            // ("Đang trú / phòng") leaves that spot mostly empty.
            val cyanBadge = f.frac(x0 + 4f, f.yb(1990), x0 + 44f, f.yb(2026), 3f) { r, g, b ->
                b > 150 && g > 140 && r < 95
            }
            val textNearBadge = f.frac(x0 + 40f, f.yb(1994), x0 + 64f, f.yb(2008), 2f) { r, g, b -> min(r, min(g, b)) > 170 }
            // The two-soldier standby badge is wide at its top; the garrison tent narrows to a peak.
            val badgeTop = f.frac(x0, f.yb(2002), x0 + 48f, f.yb(2011), 2f) { r, g, b -> b > 150 && g > 140 && r < 110 }
            when {
                cyanBadge >= 0.04f -> if (textNearBadge >= 0.13f || badgeTop >= 0.2f) WorldFleet.STANDBY else WorldFleet.BUSY
                ltxt >= 20 && rtxt >= 44 -> WorldFleet.IDLE
                else -> WorldFleet.BUSY
            }
        }
    }

    fun countAvailableFleetsOnWorldMap(f: Frame): Int = availableFleetSlots(f).size

    /**
     * Coarse 6x3 grey signature of one fleet's status label on the World Map. Used to remember
     * "this card looked available but the picker refused it" until the card visibly changes.
     */
    fun fleetCardSignature(f: Frame, slot: Int): IntArray {
        val x0 = WORLD_FLEET_XS[slot]
        val sig = IntArray(18)
        for (gy in 0 until 3) for (gx in 0 until 6) {
            var sum = 0; var n = 0
            var y = f.yb(1988) + gy * 13f
            while (y < f.yb(1988) + (gy + 1) * 13f) {
                var x = x0 + gx * 22f
                while (x < x0 + (gx + 1) * 22f) {
                    val c = f.rgb(x, y)
                    sum += (red(c) + green(c) + blue(c)) / 3; n++
                    x += 3f
                }
                y += 3f
            }
            sig[gy * 6 + gx] = if (n > 0) sum / n else 0
        }
        return sig
    }

    /** True when any visible milestone chest shows a white countdown ("00:00:58") — it unlocks soon. */
    fun hasChestCountdown(f: Frame): Boolean = COUNTDOWN_XS.any { cx ->
        f.frac(cx - 60f, f.yc(1405), cx + 60f, f.yc(1445), 3f) { r, g, b -> min(r, min(g, b)) > 215 } >= 0.05f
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
        private const val BADGE18_Y = 1170f
        private val ORDER_SLOT_YS = floatArrayOf(485f, 645f, 805f, 965f)
        private val CHEST_XS = floatArrayOf(205f, 395f, 585f, 775f)
        private val COUNTDOWN_XS = floatArrayOf(205f, 300f, 395f, 490f, 585f, 680f, 775f, 870f)
        private const val CHEST_Y = 1365f
        private val WORLD_FLEET_XS = floatArrayOf(10f, 152f, 294f)
    }
}
