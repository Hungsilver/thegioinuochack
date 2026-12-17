package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.SiegeBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.AppSettings
import com.autoproduce.waterworld.data.SiegeSettings
import com.autoproduce.waterworld.data.SiegeTargetMode
import com.autoproduce.waterworld.vision.OrderKind
import com.autoproduce.waterworld.vision.SiegeOrder
import com.autoproduce.waterworld.vision.SiegeScreen
import com.autoproduce.waterworld.vision.SiegeVision
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for "Tranh Đoạt Thành Trì" vision, safety guards, settings, and bot state machine. */
class SiegeTest {
    private val sv = SiegeVision()

    @Test fun classify_all_siege_screens() {
        assertEquals(SiegeScreen.WORLD_MAP, sv.classifyScreen(Shots.frame("siege_world_orders.jpg")))
        assertEquals(SiegeScreen.CITY_POPUP, sv.classifyScreen(Shots.frame("siege_city_enemy.jpg")))
        assertEquals(SiegeScreen.CITY_POPUP, sv.classifyScreen(Shots.frame("siege_city_allied.jpg")))
        assertEquals(SiegeScreen.FLEET_PICKER, sv.classifyScreen(Shots.frame("siege_fleet_busy.jpg")))
        assertEquals(SiegeScreen.FLEET_PICKER, sv.classifyScreen(Shots.frame("siege_fleet_ready.jpg")))
        assertEquals(SiegeScreen.FLEET_PICKER, sv.classifyScreen(Shots.frame("siege_fleet_standby.jpg")))
        assertEquals(SiegeScreen.SPEEDUP_GUARD, sv.classifyScreen(Shots.frame("siege_speedup_guard.jpg")))
        assertEquals(SiegeScreen.SIEGE_MODAL, sv.classifyScreen(Shots.frame("siege_modal_chest1.jpg")))
        assertEquals(SiegeScreen.SIEGE_MODAL, sv.classifyScreen(Shots.frame("siege_modal_claimed.jpg")))
        assertEquals(SiegeScreen.SIEGE_MODAL, sv.classifyScreen(Shots.frame("siege_modal_chest2.jpg")))
        assertEquals(SiegeScreen.REWARD, sv.classifyScreen(Shots.frame("intel_reward.jpg")))
    }

    @Test fun speedup_guard_only_triggers_on_diamond_speedup_popup() {
        assertTrue(sv.isSpeedupPopup(Shots.frame("siege_speedup_guard.jpg")))
        assertFalse(sv.isSpeedupPopup(Shots.frame("siege_world_orders.jpg")))
        assertFalse(sv.isSpeedupPopup(Shots.frame("siege_fleet_busy.jpg")))
        assertFalse(sv.isSpeedupPopup(Shots.frame("siege_fleet_ready.jpg")))
        assertFalse(sv.isSpeedupPopup(Shots.frame("siege_modal_chest1.jpg")))
        assertFalse(sv.isSpeedupPopup(Shots.frame("intel_reward.jpg")))
    }

    @Test fun scan_left_siege_orders_detects_attack_and_defend() {
        val orders = sv.scanLeftSiegeOrders(Shots.frame("siege_world_orders.jpg"))
        assertTrue("expected multiple siege orders, got $orders", orders.size >= 3)
        assertTrue("expected at least 1 ATTACK order in $orders", orders.any { it.kind == OrderKind.ATTACK })
        assertTrue("expected at least 1 DEFEND order in $orders", orders.any { it.kind == OrderKind.DEFEND })
        // Slot 0 has the lime-green alliance priority flag; others do not
        val slot0 = orders.first { it.slot == 0 }
        assertTrue("slot 0 should have green flag: $slot0", slot0.hasGreenFlag)
        assertTrue("non-slot-0 orders should not have green flag: $orders", orders.filter { it.slot != 0 }.none { it.hasGreenFlag })
    }

    @Test fun city_popup_picks_rightmost_action_never_rally() {
        // Enemy fortress (2 buttons: Đồn Trú | Tấn Công) -> rightmost is Tấn Công (x ~ 600..660)
        val enemyBtn = sv.findCityActionButton(Shots.frame("siege_city_enemy.jpg"))
        assertNotNull("enemy fortress action button", enemyBtn)
        assertTrue("enemy Tấn Công should be right of center: $enemyBtn", enemyBtn!!.x in 560f..700f)

        // Allied fortress (3 buttons: Chiêu Mộ | Đồn Trú | Đi Đến) -> rightmost is Đi Đến (x ~ 660..760, NEVER Chiêu Mộ x ~ 380)
        val alliedBtn = sv.findCityActionButton(Shots.frame("siege_city_allied.jpg"))
        assertNotNull("allied fortress action button", alliedBtn)
        assertTrue("allied Đi Đến must be rightmost (> 620), never Chiêu Mộ: $alliedBtn", alliedBtn!!.x in 620f..780f)

        // Regular World Map must NOT false-trigger as a city popup
        assertNull(sv.findCityActionButton(Shots.frame("siege_world_orders.jpg")))
        assertNull(sv.findCityActionButton(Shots.frame("intel_world.jpg")))
    }

    @Test fun milestone_chest_detection_distinguishes_ready_vs_claimed() {
        val f1 = Shots.frame("siege_modal_chest1.jpg")
        val c1 = sv.findClaimableChest(f1)
        assertNotNull("chest 1 should be claimable", c1)
        assertEquals(205f, c1!!.x, 5f)
        assertEquals(0, sv.countClaimedChests(f1))

        val fClaimed = Shots.frame("siege_modal_claimed.jpg")
        val none = sv.findClaimableChest(fClaimed)
        assertNull("chest 1 already claimed, no other ready", none)
        assertEquals(1, sv.countClaimedChests(fClaimed))

        val f2 = Shots.frame("siege_modal_chest2.jpg")
        val c2 = sv.findClaimableChest(f2)
        assertNotNull("chest 2 should be claimable", c2)
        assertEquals(395f, c2!!.x, 5f)
        assertEquals(1, sv.countClaimedChests(f2))
    }

    @Test fun fleet_availability_includes_standby_and_picker_detects_busy() {
        val avail = sv.countAvailableFleetsOnWorldMap(Shots.frame("siege_world_orders.jpg"))
        assertTrue("expected >= 2 available/standby fleets, got $avail", avail >= 2)

        val busy = sv.intel.analyzeFleetPicker(Shots.frame("siege_fleet_busy.jpg"))
        assertFalse("all 3 fleets busy/repairing must NOT be ready", busy.ready)
        assertEquals(-1, busy.anyIdleRow)

        val ready = sv.intel.analyzeFleetPicker(Shots.frame("siege_fleet_ready.jpg"))
        assertTrue("ready fleet picker should have ready or idle row: $ready", ready.ready || ready.anyIdleRow >= 0)

        val standby = sv.intel.analyzeFleetPicker(Shots.frame("siege_fleet_standby.jpg"))
        assertTrue("standby fleet picker should have ready or idle row: $standby", standby.ready || standby.anyIdleRow >= 0)
    }

    @Test fun pick_order_respects_all_target_modes() {
        val bot = SiegeBot(Shots.NoDev, sv, { SiegeSettings() })
        val orders = listOf(
            SiegeOrder(0, PointF2(85f, 485f), OrderKind.DEFEND, hasGreenFlag = true),
            SiegeOrder(1, PointF2(85f, 645f), OrderKind.ATTACK, hasGreenFlag = false),
            SiegeOrder(2, PointF2(85f, 805f), OrderKind.DEFEND, hasGreenFlag = false),
        )
        // Default GREEN_FLAG_FIRST picks the green-flagged DEFEND order (slot 0) even when an ATTACK exists
        val greenPick = bot.pickOrder(orders, SiegeTargetMode.GREEN_FLAG_FIRST)
        assertEquals(0, greenPick?.slot)
        assertTrue(greenPick?.hasGreenFlag == true)

        // When no green flag exists, GREEN_FLAG_FIRST falls back to ATTACK then DEFEND
        val noFlagOrders = orders.map { it.copy(hasGreenFlag = false) }
        assertEquals(OrderKind.ATTACK, bot.pickOrder(noFlagOrders, SiegeTargetMode.GREEN_FLAG_FIRST)?.kind)

        assertEquals(OrderKind.ATTACK, bot.pickOrder(orders, SiegeTargetMode.ATTACK_FIRST)?.kind)
        assertEquals(0, bot.pickOrder(orders, SiegeTargetMode.DEFEND_FIRST)?.slot)
        assertEquals(OrderKind.ATTACK, bot.pickOrder(orders, SiegeTargetMode.ATTACK_ONLY)?.kind)
        assertEquals(0, bot.pickOrder(orders, SiegeTargetMode.DEFEND_ONLY)?.slot)

        val onlyDefend = listOf(SiegeOrder(0, PointF2(85f, 485f), OrderKind.DEFEND))
        assertEquals(OrderKind.DEFEND, bot.pickOrder(onlyDefend, SiegeTargetMode.ATTACK_FIRST)?.kind)
        assertNull(bot.pickOrder(onlyDefend, SiegeTargetMode.ATTACK_ONLY))
    }

    @Test fun bot_closes_speedup_guard_with_x_and_never_taps_diamond_button() = runBlocking {
        val taps = mutableListOf<PointF2>()
        val frames = listOf(
            Shots.frame("siege_speedup_guard.jpg"),
            Shots.frame("siege_fleet_ready.jpg"),
            Shots.frame("siege_world_orders.jpg"),
        )
        var idx = 0
        var seq = 1L
        val fakeDev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                val base = frames[idx.coerceAtMost(frames.lastIndex)]
                return Frame(base.width, base.height, base.px, seq++)
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                taps.add(p)
                idx++
                return true
            }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        val bot = SiegeBot(fakeDev, sv, { SiegeSettings(maxDispatches = 1) })
        bot.run(status = {}, onStats = {}, waiting = {})

        assertTrue("expected at least 2 taps, got $taps", taps.size >= 2)
        // First tap MUST be the X close button (945, 855), NEVER the yellow diamond button (430..675, 1385..1485)
        val firstTap = taps[0]
        assertEquals(945f, firstTap.x, 2f)
        assertEquals(855f, firstTap.y, 2f)
        assertTrue("never tap diamond speedup button", taps.none { it.x in 420f..690f && it.y in 1370f..1500f })
        assertEquals(1, bot.stats.dispatched)
    }

    @Test fun siege_settings_defaults_and_modes() {
        val def = AppSettings().siege
        assertEquals(SiegeTargetMode.GREEN_FLAG_FIRST, def.targetMode)
        assertTrue(def.claimChests)
        assertTrue(def.waitForFleet)
        assertEquals(100, def.maxDispatches)
        assertEquals(5, SiegeTargetMode.entries.size)
        assertTrue(SiegeTargetMode.entries.all { it.label.isNotBlank() })
    }
}
