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
import com.autoproduce.waterworld.vision.WorldFleet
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

    @Test fun garrisoned_fleets_are_not_available() {
        assertTrue(sv.availableFleetSlots(Shots.frame("siege_world_garrisoned.jpg")).isEmpty())
        val fp = sv.intel.analyzeFleetPicker(Shots.frame("siege_fleet_garrisoned.jpg"))
        assertFalse(fp.ready)
        assertEquals(-1, fp.anyIdleRow)
        // standby ("Đang chuẩn bị chiến đấu") still counts
        assertEquals(listOf(0, 1), sv.availableFleetSlots(Shots.frame("siege_world_orders.jpg")))
    }

    @Test fun chest_countdown_detected_only_when_shown() {
        assertTrue(sv.hasChestCountdown(Shots.frame("siege_modal_claimed.jpg")))
        assertFalse(sv.hasChestCountdown(Shots.frame("siege_modal_chest1.jpg")))
        assertFalse(sv.hasChestCountdown(Shots.frame("siege_modal_chest2.jpg")))
    }

    @Test fun pirate_fortress_popup_targets_attack_not_garrison() {
        val f = Shots.frame("siege_city_enemy_pirate.jpg")
        assertEquals(SiegeScreen.CITY_POPUP, sv.classifyScreen(f))
        val btn = sv.findCityActionButton(f)!!
        assertTrue("expected right button (Tấn Công), got $btn", btn.x > 560f)
    }

    /** World map claims a fleet is free, picker refuses: the bot must not reopen the same order again and again. */
    @Test fun refused_fleets_do_not_cause_tap_loops() = runBlocking {
        val world = Shots.frame("siege_world_orders.jpg")
        val city = Shots.frame("siege_city_enemy.jpg")
        val picker = Shots.frame("siege_fleet_garrisoned.jpg")
        var cur = world
        var seq = 1L
        val taps = mutableListOf<PointF2>()
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = Frame(cur.width, cur.height, cur.px, seq++)
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                taps += p
                cur = when (cur) {
                    world -> city
                    city -> picker
                    else -> world // picker close
                }
                return true
            }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        val bot = SiegeBot(dev, sv, { SiegeSettings(claimChests = false, waitForFleet = false) })
        bot.run(status = {}, onStats = {}, waiting = {})
        val orderTaps = taps.count { it.x < 150f && it.y in 400f..1000f }
        assertEquals("order opened more than once: $taps", 1, orderTaps)
        assertEquals(3, taps.size) // order, Tấn Công, close picker
        assertEquals(0, bot.stats.dispatched)
        // standby badges stay muted afterwards, even for a fleet that just arrived
        assertTrue(bot.usableSlots(Shots.frame("siege_world_orders.jpg")).isEmpty())
    }

    @Test fun world_fleet_states() {
        assertEquals(
            listOf(WorldFleet.STANDBY, WorldFleet.STANDBY, WorldFleet.BUSY),
            sv.fleetStates(Shots.frame("siege_world_orders.jpg")),
        )
        assertEquals(List(3) { WorldFleet.BUSY }, sv.fleetStates(Shots.frame("siege_world_garrisoned.jpg")))
        assertEquals(List(3) { WorldFleet.STANDBY }, sv.fleetStates(Shots.frame("siege_world_all_standby.jpg")))
        val refused = sv.intel.analyzeFleetPicker(Shots.frame("siege_fleet_standby_refused.jpg"))
        assertEquals(-1, refused.anyIdleRow)
    }

    /** A covered screen (system popup) must not stop the bot within a few frames, only after ~60 s. */
    @Test fun covered_screen_waits_before_stopping() = runBlocking {
        val other = Shots.frame("merge_board.jpg")
        assertEquals(SiegeScreen.UNKNOWN, sv.classifyScreen(other))
        var seq = 1L
        var now = 0L
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = Frame(other.width, other.height, other.px, seq++)
            override suspend fun tap(p: PointF2, holdMs: Long) = error("must not tap an unknown screen")
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        val bot = SiegeBot(dev, sv, { SiegeSettings() }, clock = { now.also { now += 4_000L } })
        val err = runCatching { bot.run(status = {}, onStats = {}, waiting = {}) }.exceptionOrNull()
        assertTrue("expected StopBot, got $err", err is com.autoproduce.waterworld.bot.StopBot)
        assertTrue("stopped too early at ${now}ms", now >= 60_000L)
    }

    @Test fun higher_tier_non_gold_chest_with_yellow_ring_is_claimable_and_countdown_is_rejected() {
        val base = Shots.frame("siege_modal_claimed.jpg")
        val px = base.px.copyOf()
        val s = base.s
        val cx = 585f
        val cy = 1365f
        // Paint a purple chest body (not gold) with a bright yellow unlock ring at slot 2.
        for (y in ((cy - 50f) * s).toInt()..((cy + 50f) * s).toInt()) {
            for (x in ((cx - 50f) * s).toInt()..((cx + 50f) * s).toInt()) {
                px[y * base.width + x] = 0xFF8833BB.toInt()
            }
        }
        val rOuter = (68f * s).toInt()
        val rInner = (52f * s).toInt()
        for (y in ((cy - 70f) * s).toInt()..((cy + 70f) * s).toInt()) {
            for (x in ((cx - 70f) * s).toInt()..((cx + 70f) * s).toInt()) {
                val dx = x - (cx * s).toInt()
                val dy = y - (cy * s).toInt()
                val d2 = dx * dx + dy * dy
                if (d2 in (rInner * rInner)..(rOuter * rOuter)) {
                    px[y * base.width + x] = (0xFF shl 24) or (250 shl 16) or (220 shl 8) or 30
                }
            }
        }
        val modified = Frame(base.width, base.height, px, 2L)
        val found = sv.findClaimableChest(modified)
        assertNotNull("expected non-gold chest with yellow ring to be claimable", found)
        assertEquals(585f, found!!.x, 25f)
    }

    @Test fun bot_prioritizes_timed_chest_check_before_dispatching_fleet() = runBlocking {
        val world = Shots.frame("siege_world_orders.jpg")
        val modal = Shots.frame("siege_modal_claimed.jpg")
        val garrisoned = Shots.frame("siege_world_garrisoned.jpg")
        var cur = world
        var seq = 1L
        val taps = mutableListOf<PointF2>()
        var fakeNow = 10_000L
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                fakeNow += 500L
                return Frame(cur.width, cur.height, cur.px, seq++)
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                taps += p
                cur = when {
                    cur === world && p.dist(sv.siegeModalOpenPoint()) < 20f -> modal
                    cur === modal -> garrisoned
                    else -> cur
                }
                return true
            }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        val bot = SiegeBot(dev, sv, { SiegeSettings(claimChests = true, waitForFleet = false) }, clock = { fakeNow })
        bot.run(status = {}, onStats = {}, waiting = {})
        assertTrue("expected taps", taps.isNotEmpty())
        assertEquals("first tap must open siege modal for rewards", sv.siegeModalOpenPoint().x, taps[0].x, 2f)
        assertEquals("first tap must open siege modal for rewards", sv.siegeModalOpenPoint().y, taps[0].y, 2f)
    }

    @Test fun bot_swipes_for_chest_5_when_badge_opened_modal_with_fewer_than_3_claimed() = runBlocking {
        val worldBadge = Shots.frame("j7_world_map.jpg")
        val claimed = Shots.frame("siege_modal_claimed.jpg")
        val chest2 = Shots.frame("siege_modal_chest2.jpg")
        val reward = Shots.frame("intel_reward.jpg")
        val doneWorld = Shots.frame("siege_world_garrisoned.jpg")
        assertTrue(sv.hasSiegeRedBadge(worldBadge))
        var cur = worldBadge
        var seq = 1L
        var drags = 0
        var fakeNow = 10_000L
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                fakeNow += 300L
                return Frame(cur.width, cur.height, cur.px, seq++)
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                cur = when {
                    cur === worldBadge -> claimed
                    cur === chest2 -> reward
                    cur === reward -> claimed
                    cur === claimed -> doneWorld
                    else -> cur
                }
                return true
            }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean {
                drags++
                if (cur === claimed && drags == 1) cur = chest2
                return true
            }
        }
        val bot = SiegeBot(dev, sv, { SiegeSettings(claimChests = true, waitForFleet = false) }, clock = { fakeNow })
        bot.run(status = {}, onStats = {}, waiting = {})
        assertTrue("expected at least 1 horizontal swipe, got $drags", drags >= 1)
        assertEquals(1, bot.stats.chests)
    }

    @Test fun scrolled_chest_5_finds_true_center_872_and_counts_3_claimed() {
        val f = Shots.frame("siege_modal_scrolled_chest5.jpg")
        assertEquals(SiegeScreen.SIEGE_MODAL, sv.classifyScreen(f))
        assertEquals(3, sv.countClaimedChests(f))
        val chest = sv.findClaimableChest(f)
        assertNotNull("chest #5 should be found", chest)
        assertEquals("must tap true center of chest #5 (~872), never arrow gap (775)", 872f, chest!!.x, 15f)
    }

    @Test fun s25_fe_siege_punch_hole_badge_and_refh_compatibility() {
        val world = Shots.frame("siege_world_orders.jpg")
        val px = world.px.copyOf()
        val s = world.s
        val dy = (65f * s).toInt()
        val half = world.height / 2
        for (y in half - 1 downTo dy) {
            System.arraycopy(world.px, (y - dy) * world.width, px, y * world.width, world.width)
        }
        // Black punch-hole cutout bar at top
        for (y in 0 until (72f * s).toInt()) {
            for (x in 0 until world.width) px[y * world.width + x] = 0xFF000000.toInt()
        }
        // Red badge shifted +65px into y=160..225
        for (y in (175f * s).toInt()..(205f * s).toInt()) {
            for (x in (368f * s).toInt()..(398f * s).toInt()) {
                px[y * world.width + x] = (0xFF shl 24) or (235 shl 16) or (30 shl 8) or 30
            }
        }
        val shifted = Frame(world.width, world.height, px, 2L)
        assertEquals(SiegeScreen.WORLD_MAP, sv.classifyScreen(shifted))
        assertTrue(sv.hasSiegeRedBadge(shifted))

        for (h in listOf(1920, 2244, 2340, 2400)) {
            assertNull("SIEGE should support refH=$h", com.autoproduce.waterworld.data.Mode.SIEGE.unsupportedReason(h))
        }
    }
}
