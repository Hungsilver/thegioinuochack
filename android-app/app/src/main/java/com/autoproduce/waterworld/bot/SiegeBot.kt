package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.SiegeSettings
import com.autoproduce.waterworld.data.SiegeTargetMode
import com.autoproduce.waterworld.vision.OrderKind
import com.autoproduce.waterworld.vision.SiegeOrder
import com.autoproduce.waterworld.vision.SiegeScreen
import com.autoproduce.waterworld.vision.SiegeVision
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
    private var lastChestCheckAt = 0L
    private var lastChestCheckDispatches = -1
    private var lastOrderIdx = 0
    private var modalSwipeCount = 0

    suspend fun run(status: (String) -> Unit, onStats: (Stats) -> Unit, waiting: (Boolean) -> Unit) {
        var prefetched: Frame? = null
        while (coroutineContext.isActive && stats.dispatched < settings().maxDispatches) {
            val f = prefetched ?: dev.frame()
            prefetched = null
            val screen = vision.classifyScreen(f)
            if (screen != SiegeScreen.UNKNOWN) unknownStreak = 0
            if (screen != SiegeScreen.SIEGE_MODAL && screen != SiegeScreen.REWARD) modalSwipeCount = 0
            Logbook.debug("[Siege] seq=${f.seq} screen=$screen")

            when (screen) {
                SiegeScreen.SPEEDUP_GUARD -> {
                    waiting(false)
                    status("Chặn Tăng Tốc Kim Cương — đóng…")
                    Logbook.log("[Thành trì] Phát hiện bảng Tăng Tốc Kim Cương — đóng ngay bằng ✕")
                    dev.tap(vision.speedupClosePoint())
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
                    val s = settings()
                    val chest = if (s.claimChests) vision.findClaimableChest(f) else null
                    if (chest != null) {
                        status("Nhận rương hoạt động Tranh đoạt…")
                        dev.tap(chest)
                        val rf = waitUntilScreen(f.seq, 1800L) { it == SiegeScreen.REWARD }
                        if (rf != null) {
                            dev.tap(vision.intel.rewardDismissPoint(rf))
                            waitAwayFrom(rf.seq, SiegeScreen.REWARD, 1500L)
                            delay(120L)
                        } else {
                            delay(350L)
                        }
                        stats.chests++
                        Logbook.log("[Thành trì] Đã nhận rương hoạt động #${stats.chests}")
                        onStats(stats)
                    } else if (s.claimChests && modalSwipeCount < MAX_CHEST_SWIPES && vision.countClaimedChests(f) >= 3) {
                        modalSwipeCount++
                        status("Vuốt ngang kiểm tra rương #5+…")
                        dev.drag(vision.chestRowSwipeLeftPoints(), moveMs = 280L)
                        delay(300L)
                    } else {
                        lastChestCheckAt = clock()
                        lastChestCheckDispatches = stats.dispatched
                        modalSwipeCount = 0
                        status("Đóng bảng Tranh đoạt…")
                        dev.tap(vision.siegeModalClosePoint())
                        prefetched = waitAwayFrom(f.seq, SiegeScreen.SIEGE_MODAL, 1800L)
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
                        dev.tap(vision.intel.rowCheckboxPoint(fp.anyIdleRow))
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
                        status("3/3 hạm đội bận/sửa — đóng bảng…")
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
                    val chestDue = s.claimChests && (
                        (vision.hasSiegeRedBadge(f) && now - lastChestCheckAt >= 20_000L) ||
                            (stats.dispatched > lastChestCheckDispatches && now - lastChestCheckAt >= 75_000L)
                        )
                    if (chestDue) {
                        waiting(false)
                        status("Kiểm tra rương Tranh đoạt…")
                        dev.tap(vision.siegeModalOpenPoint())
                        val modal = waitUntilScreen(f.seq, 2200L) { it == SiegeScreen.SIEGE_MODAL }
                        if (modal != null) {
                            prefetched = modal
                        } else {
                            lastChestCheckAt = now
                            lastChestCheckDispatches = stats.dispatched
                        }
                        continue
                    }

                    val avail = vision.countAvailableFleetsOnWorldMap(f)
                    if (avail <= 0) {
                        if (!s.waitForFleet) {
                            Logbook.log("[Thành trì] Cả 3 hạm đội đang bận — dừng")
                            return
                        }
                        prefetched = waitWorldWatcher(status, waiting, onStats)
                        continue
                    }

                    val orders = vision.scanLeftSiegeOrders(f)
                    val target = pickOrder(orders, s.targetMode)
                    if (target != null) {
                        waiting(false)
                        val label = if (target.kind == OrderKind.ATTACK) "Tấn công" else "Phòng thủ"
                        val flagTag = if (target.hasGreenFlag) "🚩 " else ""
                        status("Đi tới ${flagTag}lệnh $label (#${target.slot + 1})…")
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
                        status("Chờ lệnh Tranh đoạt (Tấn công / Phòng thủ)…")
                        delay(1500L)
                    }
                }

                SiegeScreen.UNKNOWN -> {
                    if (++unknownStreak >= 12) {
                        throw StopBot("Hãy mở Bản đồ thế giới khi Tranh đoạt thành trì đang diễn ra")
                    }
                    status("Đang dò màn hình Tranh đoạt…")
                    delay(300L)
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
            val scr = vision.classifyScreen(cur)
            if (scr != SiegeScreen.WORLD_MAP) {
                waiting(false)
                return cur
            }
            val avail = vision.countAvailableFleetsOnWorldMap(cur)
            if (avail > 0) {
                waiting(false)
                return cur
            }
            val s = settings()
            val now = clock()
            if (s.claimChests && vision.hasSiegeRedBadge(cur) && now - lastChestCheckAt >= 20_000L) {
                waiting(false)
                return cur
            }
            if (!accounted) {
                stats.waited++
                onStats(stats)
                accounted = true
            }
            val elapsedSec = ((now - startMs) / 1000L).toInt().coerceAtLeast(1)
            status("3/3 hạm đội bận/sửa — chờ về (${elapsedSec}s)…")
            delay(500L)
        }
        waiting(false)
        return null
    }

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
        private const val MAX_CHEST_SWIPES = 2
    }
}
