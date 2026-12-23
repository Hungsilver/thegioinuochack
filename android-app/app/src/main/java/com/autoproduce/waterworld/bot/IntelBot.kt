package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.IntelSettings
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.vision.IntelPin
import com.autoproduce.waterworld.vision.IntelScreen
import com.autoproduce.waterworld.vision.IntelVision
import com.autoproduce.waterworld.vision.PinRarity
import com.autoproduce.waterworld.vision.PinState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/**
 * Automated runner for "Tình Báo Liên Minh" (World Intelligence), keeping all 3 fleets
 * saturated back-to-back without blind sleeps:
 *  - Claims completed (✅) missions directly (never taps grey "Nhận Tất Cả" VIP paywall).
 *  - Dispatches ready missions continuously across Fleets I/II/III (Gold -> Purple -> Blue),
 *    handling standard target popups and enemy HQ "Trinh Sát" (never "Chiêu Mộ" Rally).
 *  - When all 3 fleets are busy, watches the live World Map 3-fleet status bar / Intel badge
 *    and jumps straight back into Intel the exact moment a fleet becomes "Nhàn Rỗi".
 */
class IntelBot(
    private val dev: Device,
    private val vision: IntelVision,
    private val settings: () -> IntelSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Stats(var dispatched: Int = 0, var claimed: Int = 0, var waited: Int = 0)

    val stats = Stats()
    internal val cooldowns = HashMap<Long, Long>() // pin key -> dispatch time
    private val knownPins = ArrayList<PointF2>()
    private val marching = HashMap<Long, Int>() // pin key -> scans in a row it was seen in progress
    private val returned = HashMap<Long, Int>() // pin key -> times the fleet came back without finishing it
    private val failCounts = HashMap<Long, Int>()
    private val totalFailCounts = HashMap<Long, Int>()
    private var pendingPinKey: Long? = null
    private var knownIdleFleets: Int = -1
    private var lastScreen: IntelScreen? = null
    private var rewardStreak = 0
    private var targetStuckStreak = 0
    private var unknownStreak = 0
    private var unknownSince = 0L
    private var unknownLogged = false
    private var startedLogged = false
    private var emptyMapStreak = 0
    private var afterRewardDismiss = false
    private var waitCycles = 0

    suspend fun run(status: (String) -> Unit, onStats: (Stats) -> Unit, waiting: (Boolean) -> Unit) {
        var prefetched: Frame? = null
        while (coroutineContext.isActive && stats.dispatched < settings().maxMissions) {
            val f = prefetched ?: dev.frame()
            prefetched = null
            val screen = vision.classifyScreen(f)
            if (!startedLogged) {
                startedLogged = true
                Logbook.log("[Tình báo] Bắt đầu (màn hình: $screen)")
            }
            if (screen != IntelScreen.UNKNOWN) {
                unknownStreak = 0
                unknownSince = 0L
                unknownLogged = false
                if (screen != IntelScreen.REWARD) afterRewardDismiss = false
            }
            if (screen != IntelScreen.REWARD) rewardStreak = 0
            if (screen != IntelScreen.TARGET_POPUP && screen != IntelScreen.CITY_SCOUT) targetStuckStreak = 0
            if (screen != IntelScreen.INTEL_MAP) emptyMapStreak = 0
            val prevScreen = lastScreen
            lastScreen = screen
            Logbook.debug("[Intel] seq=${f.seq} screen=$screen idle=$knownIdleFleets")

            when (screen) {
                IntelScreen.REWARD -> {
                    waiting(false)
                    rewardStreak++
                    if (rewardStreak >= 5) {
                        Logbook.log("[Tình báo] Không đóng được bảng thưởng sau $rewardStreak lần chạm")
                        throw StopBot("Không đóng được bảng nhận thưởng — vui lòng đóng tay rồi chạy lại")
                    }
                    val dismissPt = when (rewardStreak) {
                        3 -> PointF2(540f, f.yb(1950))
                        4 -> PointF2(540f, f.yb(1600))
                        else -> vision.rewardDismissPoint(f)
                    }
                    status("Đóng bảng nhận thưởng…")
                    dev.tap(dismissPt)
                    afterRewardDismiss = true
                    waitAwayFrom(f.seq, IntelScreen.REWARD, 1500L)
                    delay(80L)
                }

                IntelScreen.FLEET_PICKER -> {
                    val fp = vision.analyzeFleetPicker(f)
                    Logbook.debug("[Intel] fleetPicker checked=${fp.checkedRow} anyIdle=${fp.anyIdleRow} idleCount=${fp.idleCount}")
                    if (fp.ready) {
                        waiting(false)
                        status("Xuất quân…")
                        dev.tap(fp.xuatQuan)
                        val next = waitAwayFrom(f.seq, IntelScreen.FLEET_PICKER, 2200L)
                        if (next != null) {
                            pendingPinKey?.let { cooldowns[it] = clock(); failCounts.remove(it) }
                            pendingPinKey = null
                            knownIdleFleets = (fp.idleCount - 1).coerceAtLeast(0)
                            stats.dispatched++
                            waitCycles = 0
                            Logbook.log("[Tình báo] Xuất quân #${stats.dispatched} (còn $knownIdleFleets hạm đội rảnh)")
                            onStats(stats)
                            delay(180L)
                        } else {
                            delay(150L)
                        }
                    } else if (fp.anyIdleRow >= 0 && prevScreen != IntelScreen.FLEET_PICKER) {
                        // Let the slide-in animation settle before touching a checkbox (game often auto-checks row 0).
                        delay(180L)
                        val f2 = dev.frame(f.seq, 300L)
                        prefetched = f2
                        continue
                    } else if (fp.anyIdleRow >= 0) {
                        waiting(false)
                        status("Chọn hạm đội nhàn rỗi…")
                        dev.tap(vision.rowCheckboxPoint(f, fp.anyIdleRow))
                        delay(160L)
                    } else {
                        delay(220L)
                        val f2 = dev.frame(f.seq, 350L)
                        if (vision.classifyScreen(f2) == IntelScreen.FLEET_PICKER) {
                            val fp2 = vision.analyzeFleetPicker(f2)
                            if (fp2.ready || fp2.anyIdleRow >= 0) {
                                prefetched = f2
                                continue
                            }
                        }
                        // All 3 fleets busy — NEVER tap >> recall/speedup; return to World Map watcher.
                        knownIdleFleets = 0
                        pendingPinKey = null
                        status("3/3 hạm đội bận — đóng bảng…")
                        dev.tap(fp.closeBtn)
                        waitAwayFrom(f2.seq, IntelScreen.FLEET_PICKER, 1800L)
                        if (!settings().waitForFleet) {
                            Logbook.log("[Tình báo] Cả 3 hạm đội đang bận — dừng")
                            return
                        }
                        prefetched = waitWorldWatcher(status, waiting, onStats, fromBusyPicker = true)
                    }
                }

                IntelScreen.TARGET_POPUP -> {
                    waiting(false)
                    if (++targetStuckStreak >= 5) {
                        Logbook.log("[Tình báo] Bảng mục tiêu không phản hồi — đóng để thử lại")
                        dev.tap(PointF2(540f, f.yb(2050)))
                        targetStuckStreak = 0
                        delay(250L)
                        continue
                    }
                    val btn = vision.findTargetActionButton(f)
                    if (btn != null) {
                        status("Mở chọn hạm đội…")
                        dev.tap(btn)
                        prefetched = waitAwayFrom(f.seq, IntelScreen.TARGET_POPUP, 2200L)
                    } else {
                        delay(200L)
                    }
                }

                IntelScreen.CITY_SCOUT -> {
                    waiting(false)
                    if (++targetStuckStreak >= 5) {
                        Logbook.log("[Tình báo] Bảng mục tiêu không phản hồi — đóng để thử lại")
                        dev.tap(PointF2(540f, f.yb(2050)))
                        targetStuckStreak = 0
                        delay(250L)
                        continue
                    }
                    val scoutBtn = vision.findCityScoutButton(f)
                    if (scoutBtn != null) {
                        status("Điều tra trụ sở (Trinh sát)…")
                        dev.tap(scoutBtn)
                        prefetched = waitAwayFrom(f.seq, IntelScreen.CITY_SCOUT, 2200L)
                    } else {
                        delay(200L)
                    }
                }

                IntelScreen.WORLD_MAP -> {
                    val idle = vision.countIdleFleetsOnWorldMap(f)
                    val hasCheck = vision.hasWorldIntelCheckmark(f)
                    knownIdleFleets = idle
                    val s = settings()
                    if (idle > 0 || (hasCheck && s.claimRewards)) {
                        waiting(false)
                        status(if (idle > 0) "$idle hạm đội rảnh — mở Tình báo…" else "Có thưởng (✓) — mở Tình báo…")
                        dev.tap(vision.intelButtonPoint(f))
                        waitUntilScreen(f.seq, 2500L) { it == IntelScreen.INTEL_MAP || it == IntelScreen.REWARD }
                        delay(280L) // let Intel map pins drop-in animation render before scanning
                    } else {
                        if (!s.waitForFleet) {
                            Logbook.log("[Tình báo] Cả 3 hạm đội đang bận — dừng")
                            return
                        }
                        prefetched = waitWorldWatcher(status, waiting, onStats)
                    }
                }

                IntelScreen.INTEL_MAP -> {
                    val s = settings()
                    val pins = vision.scanPins(f)
                    val claimables = pins.filter { it.state == PinState.CLAIMABLE }
                    val inProgCount = pins.count { it.state == PinState.IN_PROGRESS }
                    val now = clock()
                    trackReturned(pins)
                    val readyPins = selectReadyPins(pins, now, s.highRarityFirst)
                    Logbook.debug("[Intel] map pins total=${pins.size} claim=${claimables.size} ready=${readyPins.size} prog=$inProgCount")

                    if (readyPins.isNotEmpty() && knownIdleFleets != 0) {
                        emptyMapStreak = 0
                        waiting(false)
                        waitCycles = 0
                        val pin = readyPins.first()
                        val key = pinKey(pin.center)
                        Logbook.debug("[Intel] tap pin=(${pin.center.x.toInt()},${pin.center.y.toInt()}) rarity=${pin.rarity}")
                        status("Đi tới ${rarityLabel(pin)}…")
                        dev.tap(pin.center)
                        delay(220L)
                        val mid = dev.frame(f.seq, 350L)
                        val midScr = vision.classifyScreen(mid)
                        if (midScr == IntelScreen.REWARD) {
                            dev.tap(vision.rewardDismissPoint(mid))
                            afterRewardDismiss = true
                            waitAwayFrom(mid.seq, IntelScreen.REWARD, 1500L)
                            delay(80L)
                            continue
                        }
                        if (isMissionTargetScreen(midScr)) {
                            pendingPinKey = key
                            prefetched = mid
                            continue
                        }
                        val next = if (midScr == IntelScreen.WORLD_MAP || midScr == IntelScreen.UNKNOWN) {
                            // Pin was already showing "Đi Đến" so tap #1 triggered the World Map camera pan.
                            Logbook.debug("[Intel] tap #1 triggered transition ($midScr), waiting for target popup")
                            pendingPinKey = key
                            waitUntilScreen(mid.seq, 3500L) { isMissionTargetScreen(it) }
                        } else {
                            pendingPinKey = key
                            dev.tap(pin.center)
                            waitUntilScreen(mid.seq, 1300L) { isMissionTargetScreen(it) } ?: run {
                                // A tap while the map is still opening gets lost, so only the card is open by now.
                                val g = dev.frame()
                                if (vision.classifyScreen(g) == IntelScreen.INTEL_MAP) dev.tap(pin.center)
                                waitUntilScreen(g.seq, 2500L) { isMissionTargetScreen(it) }
                            }
                        }
                        Logbook.debug("[Intel] wait target result=${next != null}")
                        if (next != null) {
                            prefetched = next
                        } else {
                            pendingPinKey = null
                            val n = (failCounts[key] ?: 0) + 1
                            failCounts[key] = n
                            if (n >= 2) {
                                cooldowns[key] = clock()
                                totalFailCounts[key] = (totalFailCounts[key] ?: 0) + 1
                                failCounts[key] = 0
                                Logbook.log("[Tình báo] Tạm bỏ qua ghim không mở được (${pin.center.x.toInt()},${pin.center.y.toInt()})")
                            }
                        }
                        continue
                    }

                    if (s.claimRewards && claimables.isNotEmpty()) {
                        emptyMapStreak = 0
                        waiting(false)
                        waitCycles = 0
                        if (vision.isClaimAllEnabled(f)) {
                            status("Nhận tất cả (${claimables.size})…")
                            dev.tap(vision.claimAllPoint(f))
                            prefetched = waitUntilScreen(f.seq, 2000L) { it == IntelScreen.REWARD }
                        } else {
                            val target = claimables.first()
                            status("Nhận thưởng nhiệm vụ…")
                            dev.tap(target.center)
                            val rf = waitUntilScreen(f.seq, 1800L) { it == IntelScreen.REWARD }
                            if (rf != null) {
                                dev.tap(vision.rewardDismissPoint(rf))
                                afterRewardDismiss = true
                                waitAwayFrom(rf.seq, IntelScreen.REWARD, 1500L)
                                delay(80L)
                            }
                            pinKey(target.center).let { cooldowns.remove(it); marching.remove(it); returned.remove(it) }
                            stats.claimed++
                            Logbook.log("[Tình báo] Đã nhận thưởng #${stats.claimed}")
                            onStats(stats)
                        }
                        continue
                    }

                    if (readyPins.isNotEmpty()) {
                        // All 3 fleets are busy and no claimable rewards remain: watch World Map for any fleet becoming idle.
                        emptyMapStreak = 0
                        status("3/3 hạm đội đang chạy — ra bản đồ chờ…")
                        if (!vision.hasIntelBackButton(f)) {
                            dev.tap(PointF2(540f, f.yb(1700)))
                            delay(220L)
                        }
                        dev.tap(vision.intelBackButtonPoint(f))
                        prefetched = waitUntilScreen(f.seq, 2200L) { it == IntelScreen.WORLD_MAP }
                        continue
                    }

                    val hasInProgress = inProgCount > 0 || cooldowns.values.any { now - it < DISPATCH_COOLDOWN_MS }
                    if (hasInProgress && waitCycles < MAX_INTEL_POLLS) {
                        emptyMapStreak = 0
                        waitCycles++
                        waitMarch(status, waiting, onStats)
                    } else if (++emptyMapStreak < EMPTY_MAP_CONFIRM_FRAMES) {
                        // Guard against Intel map zoom-in / transition frames before pins render.
                        Logbook.debug("[Intel] empty map confirm $emptyMapStreak/$EMPTY_MAP_CONFIRM_FRAMES")
                        delay(350L)
                        prefetched = dev.frame(f.seq, 400L)
                    } else {
                        waiting(false)
                        Logbook.log("[Tình báo] Hoàn tất: xuất quân ${stats.dispatched}, nhận thưởng ${stats.claimed}")
                        status("Đã xong hết nhiệm vụ Tình báo")
                        return
                    }
                }

                IntelScreen.UNKNOWN -> {
                    if (++unknownStreak == 5) dev.uncover()
                    val now = clock()
                    if (unknownSince == 0L) unknownSince = now
                    val waited = now - unknownSince
                    if (waited >= UNKNOWN_GIVE_UP_MS) {
                        throw StopBot("Không thấy màn hình Tình báo liên minh hoặc Bản đồ thế giới sau ${UNKNOWN_GIVE_UP_MS / 1000}s")
                    }
                    if (afterRewardDismiss && unknownStreak == 3) {
                        Logbook.debug("[Intel] dismissing post-reward modal")
                        dev.tap(vision.rewardDismissPoint(f))
                        afterRewardDismiss = false
                    }
                    if (unknownStreak > 6) {
                        waiting(true)
                        if (!unknownLogged) {
                            unknownLogged = true
                            Logbook.log("[Tình báo] Màn hình chưa nhận diện được — đang chờ…")
                        }
                        status("Màn hình đang bị che / đang tải — chờ (${waited / 1000}s)…")
                        delay(800L)
                    } else {
                        status("Đang dò màn hình game…")
                        delay(280L)
                    }
                }
            }
        }
    }

    private fun isMissionTargetScreen(s: IntelScreen): Boolean =
        s == IntelScreen.TARGET_POPUP || s == IntelScreen.CITY_SCOUT || s == IntelScreen.FLEET_PICKER || s == IntelScreen.REWARD

    /** A mission that was running and is open again was not won: retry it at once, but only [MAX_RETURNS] times. */
    internal fun trackReturned(pins: List<IntelPin>) {
        for (pin in pins) {
            val key = pinKey(pin.center)
            if (key !in cooldowns) continue
            when (pin.state) {
                PinState.IN_PROGRESS -> marching[key] = (marching[key] ?: 0) + 1
                PinState.CLAIMABLE -> marching.remove(key)
                // One faded scan may just be the map fading in, and some missions stay bright all the way.
                PinState.READY -> if ((marching.remove(key) ?: 0) >= 2) {
                    cooldowns.remove(key)
                    val n = (returned[key] ?: 0) + 1
                    returned[key] = n
                    if (n > MAX_RETURNS) {
                        totalFailCounts[key] = 5
                        Logbook.log("[Tình báo] Bỏ qua ${rarityLabel(pin)}: hạm đội về $n lần mà chưa xong")
                    } else Logbook.log("[Tình báo] Hạm đội về mà ${rarityLabel(pin)} chưa xong — đánh lại")
                }
            }
        }
    }

    internal fun selectReadyPins(pins: List<IntelPin>, nowMs: Long, highRarityFirst: Boolean): List<IntelPin> {
        val list = pins.filter { pin ->
            if (pin.state != PinState.READY) return@filter false
            val key = pinKey(pin.center)
            if ((totalFailCounts[key] ?: 0) >= 5) return@filter false
            val cd = cooldowns[key]
            val cooling = cd != null && nowMs - cd < DISPATCH_COOLDOWN_MS
            if (cooling) return@filter false
            if (cd != null) failCounts.remove(key)
            true
        }
        return if (highRarityFirst) list.sortedBy { it.rarity.rank } else list
    }

    /** Polls the live 3-fleet status bar on World Map every ~450ms until at least 1 fleet becomes idle or Intel shows ✅. */
    private suspend fun waitWorldWatcher(
        status: (String) -> Unit,
        waiting: (Boolean) -> Unit,
        onStats: (Stats) -> Unit,
        fromBusyPicker: Boolean = false,
    ): Frame? {
        waiting(true)
        val timeoutMs = max(settings().fleetWaitSec, MAX_WORLD_WAIT_SEC) * 1000L
        val startMs = clock()
        var accounted = false
        var lastSeq = -1L
        var busyBaselineIdle = -1
        while (coroutineContext.isActive && clock() - startMs < timeoutMs) {
            val cur = dev.frame(lastSeq, 450L)
            lastSeq = cur.seq
            val scr = vision.classifyScreen(cur)
            if (scr != IntelScreen.WORLD_MAP) {
                waiting(false)
                return cur
            }
            val idle = vision.countIdleFleetsOnWorldMap(cur)
            val hasCheck = vision.hasWorldIntelCheckmark(cur)
            if (hasCheck && settings().claimRewards) {
                knownIdleFleets = idle
                waiting(false)
                return cur
            }
            if (fromBusyPicker) {
                if (busyBaselineIdle < 0) busyBaselineIdle = idle
                val elapsed = clock() - startMs
                val freed = (busyBaselineIdle == 0 && idle > 0) || idle > busyBaselineIdle
                if (freed || (idle > 0 && elapsed >= 6_000L)) {
                    knownIdleFleets = idle
                    waiting(false)
                    return cur
                }
                knownIdleFleets = 0
            } else {
                knownIdleFleets = idle
                if (idle > 0) {
                    waiting(false)
                    return cur
                }
            }
            if (!accounted) {
                stats.waited++
                onStats(stats)
                accounted = true
            }
            val elapsedSec = ((clock() - startMs) / 1000L).toInt().coerceAtLeast(1)
            status("3/3 hạm đội đang chạy — chờ hạm đội về (${elapsedSec}s)…")
            delay(450L)
        }
        knownIdleFleets = -1
        waiting(false)
        return null
    }

    private suspend fun waitMarch(status: (String) -> Unit, waiting: (Boolean) -> Unit, onStats: (Stats) -> Unit) {
        waiting(true)
        status("Đang hành quân — chờ hoàn thành…")
        delay(MARCH_POLL_MS)
        stats.waited++
        onStats(stats)
        waiting(false)
    }

    private suspend fun waitAwayFrom(afterSeq: Long, cur: IntelScreen, timeoutMs: Long): Frame? =
        waitUntilScreen(afterSeq, timeoutMs) { it != cur }

    private suspend fun waitUntilScreen(afterSeq: Long, timeoutMs: Long, pred: (IntelScreen) -> Boolean): Frame? {
        var seq = afterSeq
        val end = clock() + timeoutMs
        while (coroutineContext.isActive && clock() < end) {
            val f = dev.frame(seq, 120L)
            seq = f.seq
            if (pred(vision.classifyScreen(f))) return f
        }
        return null
    }

    /** Same pin = within 45 px: its measured centre shifts a little between scans. */
    internal fun pinKey(p: PointF2): Long {
        val i = knownPins.indexOfFirst { it.dist(p) < 45f }
        if (i >= 0) return i.toLong()
        knownPins.add(p)
        return knownPins.lastIndex.toLong()
    }

    private fun rarityLabel(p: IntelPin): String = when (p.rarity) {
        PinRarity.GOLD -> "nhiệm vụ Vàng"
        PinRarity.PURPLE -> "nhiệm vụ Tím"
        PinRarity.BLUE -> "nhiệm vụ Xanh"
    }

    companion object {
        private const val DISPATCH_COOLDOWN_MS = 45_000L
        private const val MAX_RETURNS = 2
        private const val MARCH_POLL_MS = 700L
        private const val MAX_INTEL_POLLS = 180
        private const val MAX_WORLD_WAIT_SEC = 120
        private const val EMPTY_MAP_CONFIRM_FRAMES = 6
        private const val UNKNOWN_GIVE_UP_MS = 35_000L
    }
}
