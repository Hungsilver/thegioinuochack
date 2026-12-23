package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.SiegeSettings
import com.autoproduce.waterworld.data.SiegeTargetMode
import com.autoproduce.waterworld.vision.OrderKind
import com.autoproduce.waterworld.vision.SiegeOrder
import com.autoproduce.waterworld.vision.SiegeScreen
import com.autoproduce.waterworld.vision.SiegeVision
import com.autoproduce.waterworld.vision.WorldFleet
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Automated runner for "Tranh Đoạt Thành Trì" (Fortress Conquest):
 *  - Watches the left-side Alliance Siege Orders (Red "Tấn Công" / Blue "Phòng Thủ") on World Map.
 *  - Taps the chosen order, clicks ONLY the rightmost fortress action button ("Tấn Công" / "Đi Đến",
 *    NEVER "Chiêu Mộ"), selects any available fleet in "Chọn Hạm Đội", and taps "Xuất Quân".
 *  - NEVER taps ">>" Speed-Up or "Tăng Tốc Bằng Kim Cương" (hard guard closes any speedup popup via X).
 *  - When all 3 fleets are busy/repairing, waits cleanly on World Map until a fleet becomes ready.
 *  - Automatically claims golden milestone chests in the "Tranh Đoạt Thành Trì" event modal.
 */
class SiegeBot(
    private val dev: Device,
    private val vision: SiegeVision,
    private val settings: () -> SiegeSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Stats(var dispatched: Int = 0, var chests: Int = 0, var waited: Int = 0)

    val stats = Stats()
    private var unknownStreak = 0
    private var unknownSince = 0L
    private var lastOrderIdx = 0
    private var modalSwipeCount = 0

    // Chest scheduling: check at start, then by red badge (muted after a fruitless visit) or timer.
    private var nextChestCheckAt = 0L
    private var badgeMuteUntil = 0L
    private var modalOpenedByBadge = false
    private var claimedThisVisit = false
    private var modalSettled = false
    private var prevChestRowSig: IntArray? = null
    private var chestTapsThisVisit = 0
    private var sawCountdownThisVisit = false

    // Fleets the World Map shows as available but the picker refused (e.g. garrisoned): skipped
    // until their status label changes, so the bot never loops order -> picker -> close.
    private val blocked = HashMap<Int, Pair<IntArray, Long>>()
    private var lastWorldUsable: List<Int> = emptyList()
    private var lastWorldFrame: Frame? = null
    // Standby fleets already wait at their fortress and the picker usually refuses them; after one
    // refusal, ignore every standby badge for a while instead of opening the picker per arrival.
    private var standbyMuteUntil = 0L

    suspend fun run(status: (String) -> Unit, onStats: (Stats) -> Unit, waiting: (Boolean) -> Unit) {
        var prefetched: Frame? = null
        while (coroutineContext.isActive && stats.dispatched < settings().maxDispatches) {
            val f = prefetched ?: dev.frame()
            prefetched = null
            val screen = vision.classifyScreen(f)
            if (screen != SiegeScreen.UNKNOWN) { unknownStreak = 0; unknownSince = 0L }
            if (screen != SiegeScreen.SIEGE_MODAL && screen != SiegeScreen.REWARD) {
                modalSwipeCount = 0
                modalSettled = false
                prevChestRowSig = null
                chestTapsThisVisit = 0
                sawCountdownThisVisit = false
            }
            Logbook.debug("[Siege] seq=${f.seq} screen=$screen")

            when (screen) {
                SiegeScreen.SPEEDUP_GUARD -> {
                    waiting(false)
                    status("Chặn Tăng Tốc Kim Cương — đóng…")
                    Logbook.log("[Thành trì] Phát hiện bảng Tăng Tốc Kim Cương — đóng ngay bằng ✕")
                    dev.tap(vision.speedupClosePoint(f))
                    waitAwayFrom(f.seq, SiegeScreen.SPEEDUP_GUARD, 1500L)
                    delay(120L)
                }

                SiegeScreen.REWARD -> {
                    waiting(false)
                    status("Đóng bảng nhận thưởng…")
                    dev.tap(vision.intel.rewardDismissPoint(f))
                    waitAwayFrom(f.seq, SiegeScreen.REWARD, 1500L)
                    delay(100L)
                }

                SiegeScreen.SIEGE_MODAL -> {
                    waiting(false)
                    if (!modalSettled) {
                        modalSettled = true
                        delay(280L)
                        prefetched = dev.frame(f.seq, 350L)
                        continue
                    }
                    val s = settings()
                    val chest = if (s.claimChests) vision.findClaimableChest(f) else null
                    val claimedCount = vision.countClaimedChests(f)
                    if (vision.hasChestCountdown(f)) sawCountdownThisVisit = true
                    Logbook.debug("[Siege] modal chest=$chest claimed=$claimedCount swipe=$modalSwipeCount badge=$modalOpenedByBadge")
                    if (chest != null && chestTapsThisVisit < MAX_CHEST_TAPS_PER_VISIT) {
                        chestTapsThisVisit++
                        status("Nhận rương hoạt động Tranh đoạt…")
                        dev.tap(chest)
                        val rf = waitUntilScreen(f.seq, 2200L) { it == SiegeScreen.REWARD || it == SiegeScreen.UNKNOWN }
                        val rfScr = rf?.let { vision.classifyScreen(it) }
                        if (rf != null && rfScr == SiegeScreen.REWARD) {
                            dev.tap(vision.intel.rewardDismissPoint(rf))
                            waitAwayFrom(rf.seq, SiegeScreen.REWARD, 1500L)
                            delay(320L)
                            stats.chests++
                            claimedThisVisit = true
                            Logbook.log("[Thành trì] Đã nhận rương hoạt động #${stats.chests}")
                            onStats(stats)
                        } else if (rf != null && rfScr == SiegeScreen.UNKNOWN) {
                            delay(250L)
                            val rf2 = dev.frame(rf.seq, 350L)
                            if (vision.classifyScreen(rf2) == SiegeScreen.REWARD) {
                                dev.tap(vision.intel.rewardDismissPoint(rf2))
                                waitAwayFrom(rf2.seq, SiegeScreen.REWARD, 1500L)
                                delay(320L)
                                stats.chests++
                                claimedThisVisit = true
                                Logbook.log("[Thành trì] Đã nhận rương hoạt động #${stats.chests}")
                                onStats(stats)
                            } else {
                                dev.tap(PointF2(540f, f.yb(1950)))
                                delay(250L)
                                val f2 = dev.frame(rf2.seq, 350L)
                                if (vision.classifyScreen(f2) == SiegeScreen.SIEGE_MODAL) {
                                    val nextChest = vision.findClaimableChest(f2)
                                    if (vision.countClaimedChests(f2) > claimedCount || nextChest == null || nextChest.dist(chest) > 40f) {
                                        stats.chests++
                                        claimedThisVisit = true
                                        Logbook.log("[Thành trì] Đã nhận rương hoạt động #${stats.chests}")
                                        onStats(stats)
                                    }
                                }
                            }
                        } else {
                            delay(320L)
                            val f2 = dev.frame(f.seq, 350L)
                            val nextChest = if (vision.classifyScreen(f2) == SiegeScreen.SIEGE_MODAL) vision.findClaimableChest(f2) else null
                            if (nextChest == null || nextChest.dist(chest) > 40f) {
                                stats.chests++
                                claimedThisVisit = true
                                Logbook.log("[Thành trì] Đã nhận rương hoạt động #${stats.chests}")
                                onStats(stats)
                            }
                        }
                    } else {
                        val curSig = vision.chestRowSignature(f)
                        val moved = prevChestRowSig == null || sigDistance(prevChestRowSig!!, curSig) >= 6
                        val shouldSwipe = s.claimChests && modalSwipeCount < MAX_CHEST_SWIPES && moved &&
                            (modalOpenedByBadge || claimedCount >= 2 || stats.chests >= 2)
                        if (shouldSwipe) {
                            prevChestRowSig = curSig
                            modalSwipeCount++
                            status("Vuốt ngang kiểm tra rương #5+…")
                            dev.drag(vision.chestRowSwipeLeftPoints(f), moveMs = 300L, holdEndMs = 80L)
                            delay(320L)
                        } else {
                            val now = clock()
                            nextChestCheckAt = now + if (sawCountdownThisVisit) CHEST_SOON_MS else CHEST_PERIOD_MS
                            if (modalOpenedByBadge && !claimedThisVisit) badgeMuteUntil = now + BADGE_MUTE_MS
                            modalOpenedByBadge = false
                            modalSwipeCount = 0
                            modalSettled = false
                            prevChestRowSig = null
                            chestTapsThisVisit = 0
                            sawCountdownThisVisit = false
                            status("Đóng bảng Tranh đoạt…")
                            dev.tap(vision.siegeModalClosePoint(f))
                            prefetched = waitAwayFrom(f.seq, SiegeScreen.SIEGE_MODAL, 1800L)
                        }
                    }
                }

                SiegeScreen.FLEET_PICKER -> {
                    val fp = vision.intel.analyzeFleetPicker(f)
                    Logbook.debug("[Siege] fleetPicker checked=${fp.checkedRow} anyIdle=${fp.anyIdleRow} idleCount=${fp.idleCount}")
                    if (fp.ready) {
                        waiting(false)
                        status("Xuất quân Tranh đoạt…")
                        dev.tap(fp.xuatQuan)
                        val next = waitAwayFrom(f.seq, SiegeScreen.FLEET_PICKER, 2200L)
                        if (next != null) {
                            stats.dispatched++
                            Logbook.log("[Thành trì] Xuất quân #${stats.dispatched} (còn ${(fp.idleCount - 1).coerceAtLeast(0)} hạm đội sẵn sàng)")
                            onStats(stats)
                            delay(200L)
                        } else {
                            delay(180L)
                        }
                    } else if (fp.anyIdleRow >= 0) {
                        waiting(false)
                        status("Chọn hạm đội sẵn sàng…")
                        dev.tap(vision.intel.rowCheckboxPoint(f, fp.anyIdleRow))
                        delay(180L)
                    } else {
                        // Brief re-check before declaring all 3 fleets busy (NEVER tap >> speedup!)
                        delay(220L)
                        val f2 = dev.frame(f.seq, 350L)
                        if (vision.classifyScreen(f2) == SiegeScreen.FLEET_PICKER) {
                            val fp2 = vision.intel.analyzeFleetPicker(f2)
                            if (fp2.ready || fp2.anyIdleRow >= 0) {
                                prefetched = f2
                                continue
                            }
                        }
                        blockRefusedFleets()
                        status("Không còn hạm đội chọn được — đóng bảng…")
                        dev.tap(fp.closeBtn)
                        waitAwayFrom(f2.seq, SiegeScreen.FLEET_PICKER, 1800L)
                        if (!settings().waitForFleet) {
                            Logbook.log("[Thành trì] Cả 3 hạm đội đang bận — dừng")
                            return
                        }
                        prefetched = waitWorldWatcher(status, waiting, onStats)
                    }
                }

                SiegeScreen.CITY_POPUP -> {
                    waiting(false)
                    val btn = vision.findCityActionButton(f)
                    if (btn != null) {
                        status("Mở chọn hạm đội (Tấn công / Đi đến)…")
                        dev.tap(btn)
                        prefetched = waitAwayFrom(f.seq, SiegeScreen.CITY_POPUP, 2400L)
                    } else {
                        delay(200L)
                    }
                }

                SiegeScreen.WORLD_MAP -> {
                    val s = settings()
                    val now = clock()
                    val usable = usableSlots(f)
                    lastWorldUsable = usable
                    lastWorldFrame = f
                    val orders = if (usable.isNotEmpty()) vision.scanLeftSiegeOrders(f) else emptyList()
                    val target = pickOrder(orders, s.targetMode)

                    // Always prioritize rewards (red badge or timed check) before dispatching fleets.
                    val badge = s.claimChests && now >= badgeMuteUntil && vision.hasSiegeRedBadge(f)
                    val timed = s.claimChests && now >= nextChestCheckAt
                    if (badge || timed) {
                        waiting(false)
                        status(if (badge) "Có rương Tranh đoạt — mở nhận…" else "Kiểm tra rương Tranh đoạt…")
                        modalOpenedByBadge = badge
                        claimedThisVisit = false
                        dev.tap(vision.siegeModalOpenPoint())
                        val modal = waitUntilScreen(f.seq, 2200L) { it == SiegeScreen.SIEGE_MODAL }
                        if (modal != null) {
                            prefetched = modal
                        } else {
                            nextChestCheckAt = now + CHEST_PERIOD_MS
                            if (badge) badgeMuteUntil = now + BADGE_MUTE_MS
                        }
                        continue
                    }

                    if (usable.isEmpty()) {
                        if (!s.waitForFleet) {
                            Logbook.log("[Thành trì] Không còn hạm đội sẵn sàng — dừng")
                            return
                        }
                        prefetched = waitWorldWatcher(status, waiting, onStats)
                        continue
                    }

                    if (target != null) {
                        waiting(false)
                        val label = if (target.kind == OrderKind.ATTACK) "Tấn công" else "Phòng thủ"
                        val flagTag = if (target.hasGreenFlag) "🚩 " else ""
                        status("Đi tới ${flagTag}lệnh $label (#${target.slot + 1}) • ${usable.size} hạm đội rảnh…")
                        dev.tap(target.center)
                        val next = waitUntilScreen(f.seq, 2800L) {
                            it == SiegeScreen.CITY_POPUP || it == SiegeScreen.FLEET_PICKER
                        }
                        if (next != null) {
                            prefetched = next
                        } else {
                            delay(250L)
                        }
                    } else {
                        waiting(true)
                        status("${usable.size} hạm đội rảnh — chờ lệnh Tấn công / Phòng thủ…")
                        delay(1500L)
                    }
                }

                SiegeScreen.UNKNOWN -> {
                    // A system popup (e.g. low battery) or a game banner can cover the map for a while:
                    // wait instead of giving up after a few frames.
                    if (++unknownStreak == 5) dev.uncover()
                    val now = clock()
                    if (unknownSince == 0L) unknownSince = now
                    val waited = now - unknownSince
                    if (waited >= UNKNOWN_GIVE_UP_MS) {
                        throw StopBot("Không thấy Bản đồ thế giới sau ${UNKNOWN_GIVE_UP_MS / 1000}s — đóng thông báo che màn hình hoặc mở Bản đồ thế giới rồi chạy lại")
                    }
                    waiting(unknownStreak > 6)
                    status(if (unknownStreak > 6) "Màn hình đang bị che — chờ (${waited / 1000}s)…" else "Đang dò màn hình Tranh đoạt…")
                    delay(if (unknownStreak > 6) 1000L else 300L)
                }
            }
        }
    }

    internal fun pickOrder(orders: List<SiegeOrder>, mode: SiegeTargetMode): SiegeOrder? {
        if (orders.isEmpty()) return null
        val flagged = orders.filter { it.hasGreenFlag }
        val attacks = orders.filter { it.kind == OrderKind.ATTACK }
        val defends = orders.filter { it.kind == OrderKind.DEFEND }
        fun List<SiegeOrder>.preferFlag(): List<SiegeOrder> = filter { it.hasGreenFlag }.ifEmpty { this }
        val pool = when (mode) {
            SiegeTargetMode.GREEN_FLAG_FIRST -> flagged.ifEmpty { attacks.ifEmpty { defends } }
            SiegeTargetMode.ATTACK_FIRST -> attacks.preferFlag().ifEmpty { defends.preferFlag() }
            SiegeTargetMode.DEFEND_FIRST -> defends.preferFlag().ifEmpty { attacks.preferFlag() }
            SiegeTargetMode.ATTACK_ONLY -> attacks.preferFlag()
            SiegeTargetMode.DEFEND_ONLY -> defends.preferFlag()
        }
        if (pool.isEmpty()) return null
        val chosen = pool[lastOrderIdx % pool.size]
        lastOrderIdx++
        return chosen
    }

    /** Waits on the World Map until a fleet is usable or a chest is due; null after the timeout. */
    private suspend fun waitWorldWatcher(
        status: (String) -> Unit,
        waiting: (Boolean) -> Unit,
        onStats: (Stats) -> Unit,
    ): Frame? {
        waiting(true)
        val startMs = clock()
        var accounted = false
        var lastSeq = -1L
        while (coroutineContext.isActive && clock() - startMs < MAX_WORLD_WAIT_MS) {
            val cur = dev.frame(lastSeq, 500L)
            lastSeq = cur.seq
            if (vision.classifyScreen(cur) != SiegeScreen.WORLD_MAP) {
                waiting(false)
                return cur
            }
            val s = settings()
            val now = clock()
            val chestDue = s.claimChests && (now >= nextChestCheckAt || (now >= badgeMuteUntil && vision.hasSiegeRedBadge(cur)))
            if (usableSlots(cur).isNotEmpty() || chestDue) {
                waiting(false)
                return cur
            }
            if (!accounted) {
                stats.waited++
                onStats(stats)
                accounted = true
            }
            val elapsedSec = ((now - startMs) / 1000L).toInt().coerceAtLeast(1)
            status("Cả 3 hạm đội đang bận — chờ hạm đội về (${elapsedSec}s)…")
            delay(500L)
        }
        waiting(false)
        return null
    }

    /** Available fleet slots minus the ones the picker refused and that still look the same. */
    internal fun usableSlots(f: Frame): List<Int> {
        val now = clock()
        val states = vision.fleetStates(f)
        return states.indices.filter { slot ->
            val st = states[slot]
            if (st == WorldFleet.BUSY || (st == WorldFleet.STANDBY && now < standbyMuteUntil)) return@filter false
            val (sig, since) = blocked[slot] ?: return@filter true
            if (now - since > BLOCK_MAX_MS || sigDistance(sig, vision.fleetCardSignature(f, slot)) > SIG_CHANGED) {
                blocked.remove(slot)
                true
            } else false
        }
    }

    private fun blockRefusedFleets() {
        val wf = lastWorldFrame ?: return
        val now = clock()
        for (slot in lastWorldUsable) blocked[slot] = vision.fleetCardSignature(wf, slot) to now
        if (lastWorldUsable.any { vision.fleetStates(wf)[it] == WorldFleet.STANDBY }) standbyMuteUntil = now + BLOCK_MAX_MS
        if (lastWorldUsable.isNotEmpty()) {
            Logbook.log("[Thành trì] Hạm đội ${lastWorldUsable.joinToString { "#${it + 1}" }} không chọn được (đang trú phòng/sửa) — tạm bỏ qua")
        }
        lastWorldUsable = emptyList()
    }

    private fun sigDistance(a: IntArray, b: IntArray): Int =
        a.indices.sumOf { kotlin.math.abs(a[it] - b[it]) } / a.size

    private suspend fun waitAwayFrom(afterSeq: Long, cur: SiegeScreen, timeoutMs: Long): Frame? =
        waitUntilScreen(afterSeq, timeoutMs) { it != cur }

    private suspend fun waitUntilScreen(afterSeq: Long, timeoutMs: Long, pred: (SiegeScreen) -> Boolean): Frame? {
        var seq = afterSeq
        val end = clock() + timeoutMs
        while (coroutineContext.isActive && clock() < end) {
            val f = dev.frame(seq, 120L)
            seq = f.seq
            if (pred(vision.classifyScreen(f))) return f
        }
        return null
    }

    companion object {
        private const val MAX_WORLD_WAIT_MS = 180_000L
        private const val MAX_CHEST_SWIPES = 4
        private const val MAX_CHEST_TAPS_PER_VISIT = 8
        private const val CHEST_PERIOD_MS = 60_000L
        private const val CHEST_SOON_MS = 20_000L
        private const val BADGE_MUTE_MS = 45_000L
        private const val BLOCK_MAX_MS = 180_000L
        private const val SIG_CHANGED = 18
        private const val UNKNOWN_GIVE_UP_MS = 60_000L
    }
}
