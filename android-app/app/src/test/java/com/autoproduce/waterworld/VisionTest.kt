package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.MergeBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.RectI
import com.autoproduce.waterworld.data.MergeSettings
import com.autoproduce.waterworld.vision.CellKind
import com.autoproduce.waterworld.vision.FarmScreen
import com.autoproduce.waterworld.vision.IntelScreen
import com.autoproduce.waterworld.vision.IntelVision
import com.autoproduce.waterworld.vision.MergeVision
import com.autoproduce.waterworld.vision.PinRarity
import com.autoproduce.waterworld.vision.PinState
import com.autoproduce.waterworld.vision.PlotState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vision checks on real half-resolution screenshots (Redmi K20 Pro, game v1.2.4). */
class VisionTest {
    private val fv = Shots.farmVision()
    private val mv = MergeVision()

    private fun states(name: String): String {
        val f = Shots.frame(name)
        val fit = fv.locate(f) ?: return "none"
        return fv.plots(f, fit).joinToString(" ") { "${it.key}:${it.state.name.take(2)}" }
    }

    @Test fun screens() {
        assertEquals(FarmScreen.BASE, fv.screen(Shots.frame("base_now.jpg")))
        assertEquals(FarmScreen.BASE, fv.screen(Shots.frame("f9.jpg")))
        assertEquals(FarmScreen.FARM_SICKLE, fv.screen(Shots.frame("f1.jpg")))
        assertEquals(FarmScreen.FARM_SICKLE, fv.screen(Shots.frame("f8.jpg")))
        assertEquals(FarmScreen.FARM_SEEDS, fv.screen(Shots.frame("g1.jpg")))
        assertEquals(FarmScreen.FARM_SEEDS, fv.screen(Shots.frame("g7.jpg")))
    }

    @Test fun silo_landmark_found_wherever_the_camera_is() {
        for (n in listOf("f1", "f3", "f8", "f9", "g1", "g7", "h1")) {
            val fit = fv.locate(Shots.frame("$n.jpg"))
            assertNotNull("silo on $n", fit)
            assertTrue("score $n ${fit!!.score}", fit.score > 0.85f)
        }
        assertNull(fv.locate(Shots.frame("base_now.jpg")))
    }

    @Test fun plots() {
        // all ripe wheat
        assertEquals("0,0:CR 0,1:CR 1,0:CR 1,1:CR 2,0:CR 2,1:CR 3,0:NO 3,1:CR 4,0:NO 4,1:NO", states("f1.jpg"))
        // three wheat fields left after a partial harvest; (1,0) is the darkened, selected empty plot
        assertEquals("0,0:CR 0,1:CR 1,0:EM 1,1:EM 2,0:EM 2,1:EM 3,0:NO 3,1:CR 4,0:NO 4,1:NO", states("f3.jpg"))
        assertEquals("0,0:EM 0,1:EM 1,0:EM 1,1:EM 2,0:EM 2,1:EM 3,0:NO 3,1:EM 4,0:NO 4,1:NO", states("g1.jpg"))
        // sprouts after planting four plots
        assertEquals("0,0:CR 0,1:CR 1,0:CR 1,1:CR 2,0:EM 2,1:EM 3,0:NO 3,1:EM 4,0:NO 4,1:NO", states("h1.jpg"))
        val f = Shots.frame("f1.jpg")
        assertTrue(fv.plots(f, fv.locate(f)!!).filter { it.state == PlotState.CROP }.all { it.likelyRipe })
    }

    @Test fun seed_drawer() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5), fv.availableSeeds(Shots.frame("g1.jpg")))
    }

    @Test fun merge_board() {
        val f = Shots.frame("merge_board.jpg")
        val fit = mv.fitBoard(f)
        assertTrue(fit.toString(), fit.ok)
        assertTrue(mv.bottomBarOk(f))
        val board = mv.classifyBoard(f, fit)
        assertEquals(CellKind.GENERATOR, board[4][5].kind)
        assertEquals(CellKind.CRATE, board[8][0].kind)
        assertEquals(8, MergeBot.count(board, CellKind.EMPTY))
        assertNull(mv.energyPopupClose(f))
    }

    @Test fun our_bubble_hides_cells() {
        val f = Shots.frame("merge_board.jpg")
        val fit = mv.fitBoard(f)
        f.maskRef = RectI(900, 640, 1080, 800)
        assertEquals(CellKind.HIDDEN, mv.classifyCell(f, fit, 0, 6, false).kind)
    }

    @Test fun energy_popup() {
        val f = Shots.frame("merge_energy.jpg")
        assertTrue(!mv.fitBoard(f).ok || !mv.bottomBarOk(f))
        val x = mv.energyPopupClose(f)
        assertNotNull(x)
        assertEquals(995f, x!!.x, 1f)
    }

    @Test fun merge_plan_pairs_are_disjoint_and_identical_looking() {
        val f = Shots.frame("merge_board.jpg")
        val bot = MergeBot(NoDevice, mv, { MergeSettings() })
        val plan = bot.plan(mv.classifyBoard(f, mv.fitBoard(f)), protectChecked = true)
        assertTrue("expected merges", plan.isNotEmpty())
        val used = plan.flatMap { listOf(it.a.r * 7 + it.a.c, it.b.r * 7 + it.b.c) }
        assertEquals(used.size, used.toSet().size)
    }

    private object NoDevice : Device {
        override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = error("unused")
        override suspend fun tap(p: PointF2, holdMs: Long) = false
        override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
    }
}

class MergeLiveTest {
    private val mv = MergeVision()

    @Test fun live_board_is_read() {
        val f = Shots.frame("merge_live1.jpg")
        val fit = mv.fitBoard(f)
        assertTrue(fit.ok && mv.bottomBarOk(f))
        val b = mv.classifyBoard(f, fit)
        assertEquals(CellKind.GENERATOR, b[5][0].kind)
        assertEquals(CellKind.GENERATOR, b[5][5].kind)
        assertEquals(CellKind.COBWEB, b[0][0].kind)
        assertEquals(CellKind.CRATE, b[8][3].kind)
        assertTrue(b[4][1].hasCheck)
    }

    @Test fun real_energy_shop_popup_blocks_the_board() {
        val f = Shots.frame("merge_energy2.jpg")
        assertTrue(!mv.fitBoard(f).ok || !mv.bottomBarOk(f))
        assertEquals(995f, mv.energyPopupClose(f)!!.x, 1f)
    }

    @Test fun diamond_firewall() {
        val a = mv.diamondSig(Shots.frame("merge_live1.jpg"))   // 15.74K
        val b = mv.diamondSig(Shots.frame("merge_live2.jpg"))   // 15.74K, board changed
        val c = mv.diamondSig(Shots.frame("merge_energy2.jpg")) // 15.64K (dimmed)
        assertTrue(a.count { it } > 30)
        assertTrue(!MergeVision.diamondChanged(a, b))
        assertTrue(MergeVision.diamondChanged(a, c))
    }
}

class MergePlanLiveTest {
    @Test fun blue_crystals_and_maps_are_paired() {
        val mv = MergeVision()
        val f = Shots.frame("merge_live3.jpg")
        val plan = MergeBot(Shots.NoDev, mv, { MergeSettings() }).plan(mv.classifyBoard(f, mv.fitBoard(f)), true)
        val pairs = plan.map { setOf(it.a.r to it.a.c, it.b.r to it.b.c) }
        assertTrue(pairs.toString(), setOf(2 to 3, 2 to 4) in pairs)
        // the four crystals become two disjoint pairs
        val crystals = setOf(2 to 0, 2 to 1, 2 to 5, 3 to 1)
        assertEquals(pairs.toString(), 2, pairs.count { it.all { c -> c in crystals } })
    }
}

class MergeSelectedTest {
    @Test fun selected_generator_is_still_a_generator() {
        val mv = MergeVision()
        val f = Shots.frame("merge_live4.jpg")
        val fit = mv.fitBoard(f)
        val cell = mv.classifyCell(f, fit, 5, 0, false)
        assertEquals(CellKind.GENERATOR, cell.kind)
        val plan = MergeBot(Shots.NoDev, mv, { MergeSettings() }).plan(mv.classifyBoard(f, fit), true)
        assertTrue(plan.any { setOf(it.a.r to it.a.c, it.b.r to it.b.c) == setOf(2 to 5, 3 to 1) })
    }
}

class IntelVisionTest {
    private val iv = IntelVision()

    @Test fun classifies_all_intel_screens() {
        for (n in listOf("intel_map", "intel_map_all_blue", "intel_map_check", "intel_map_vip", "intel_map_selected", "intel_map_gold", "intel_map_inprog", "intel_map_gold_inprog", "intel_map_lv10")) {
            assertEquals(n, IntelScreen.INTEL_MAP, iv.classifyScreen(Shots.frame("$n.jpg")))
        }
        assertEquals(IntelScreen.WORLD_MAP, iv.classifyScreen(Shots.frame("intel_world.jpg")))
        assertEquals(IntelScreen.WORLD_MAP, iv.classifyScreen(Shots.frame("intel_world_check.jpg")))
        assertEquals(IntelScreen.WORLD_MAP, iv.classifyScreen(Shots.frame("intel_world_garrison.jpg")))
        for (n in listOf("intel_popup_sword", "intel_popup_heart", "intel_popup_flag", "intel_popup_box", "intel_popup_siren", "intel_popup_wrench", "intel_popup_skull")) {
            assertEquals(n, IntelScreen.TARGET_POPUP, iv.classifyScreen(Shots.frame("$n.jpg")))
        }
        assertEquals(IntelScreen.CITY_SCOUT, iv.classifyScreen(Shots.frame("intel_popup_horn.jpg")))
        assertEquals(IntelScreen.CITY_SCOUT, iv.classifyScreen(Shots.frame("intel_popup_city3.jpg")))
        assertEquals(IntelScreen.FLEET_PICKER, iv.classifyScreen(Shots.frame("intel_fleet_ready.jpg")))
        assertEquals(IntelScreen.FLEET_PICKER, iv.classifyScreen(Shots.frame("intel_fleet_row2_ready.jpg")))
        assertEquals(IntelScreen.FLEET_PICKER, iv.classifyScreen(Shots.frame("intel_fleet_busy.jpg")))
        assertEquals(IntelScreen.REWARD, iv.classifyScreen(Shots.frame("intel_reward.jpg")))
    }

    @Test fun non_intel_screens_return_unknown() {
        for (n in listOf("base_now", "f1", "g1", "merge_board", "merge_energy", "merge_energy2", "merge_live1")) {
            assertEquals(n, IntelScreen.UNKNOWN, iv.classifyScreen(Shots.frame("$n.jpg")))
        }
    }

    @Test fun scans_rarities_claimables_and_in_progress_pins() {
        val today = iv.scanPins(Shots.frame("intel_map.jpg"))
        assertEquals(10, today.size)
        assertEquals(1, today.count { it.rarity == PinRarity.PURPLE && it.state == PinState.READY })
        assertEquals(9, today.count { it.rarity == PinRarity.BLUE && it.state == PinState.READY })

        val checked = iv.scanPins(Shots.frame("intel_map_check.jpg"))
        assertEquals(3, checked.count { it.state == PinState.CLAIMABLE })
        assertEquals(1, checked.count { it.state == PinState.IN_PROGRESS })
        assertTrue(checked.any { it.rarity == PinRarity.PURPLE && it.state == PinState.READY })
        assertTrue(!iv.isClaimAllEnabled(Shots.frame("intel_map_check.jpg")))
        assertTrue(iv.hasIntelBackButton(Shots.frame("intel_map.jpg")))
        assertTrue(!iv.hasIntelBackButton(Shots.frame("intel_map_preview_check.jpg")))
        assertTrue(!iv.isClaimAllEnabled(Shots.frame("intel_map_preview_check.jpg")))
        assertTrue(!iv.hasIntelBackButton(Shots.frame("intel_map_selected.jpg")))
        assertTrue(!iv.isClaimAllEnabled(Shots.frame("intel_map_selected.jpg")))

        val liveDbg = Shots.frame("intel_debug_run1.jpg")
        assertEquals(IntelScreen.INTEL_MAP, iv.classifyScreen(liveDbg))
        val livePins = iv.scanPins(liveDbg)
        assertTrue("Expected >= 7 ready pins on intel_debug_run1.jpg, got ${livePins}", livePins.count { it.state == PinState.READY } >= 7)

        val lv10Pins = iv.scanPins(Shots.frame("intel_map_lv10.jpg"))
        assertTrue("Expected >= 10 pins on intel_map_lv10.jpg, got $lv10Pins", lv10Pins.size >= 10)
        assertTrue("Expected Red-Gold Skull classified as GOLD", lv10Pins.any { it.rarity == PinRarity.GOLD && it.state == PinState.READY && it.center.y > 1450f })
    }

    @Test fun detects_target_buttons_scout_and_fleet_picker_states() {
        val flagBtn = iv.findTargetActionButton(Shots.frame("intel_popup_flag.jpg"))
        assertNotNull(flagBtn)
        assertEquals(539f, flagBtn!!.x, 20f)
        assertEquals(1271f, flagBtn.y, 20f)

        val scout = iv.findCityScoutButton(Shots.frame("intel_popup_horn.jpg"))
        assertNotNull(scout)
        assertEquals(778f, scout!!.x, 25f)

        val scoutCity3 = iv.findCityScoutButton(Shots.frame("intel_popup_city3.jpg"))
        assertNotNull(scoutCity3)
        assertEquals(698f, scoutCity3!!.x, 25f)

        val ready = iv.analyzeFleetPicker(Shots.frame("intel_fleet_ready.jpg"))
        assertTrue(ready.ready)
        assertEquals(0, ready.checkedRow)
        assertEquals(3, ready.idleCount)

        val row2Ready = iv.analyzeFleetPicker(Shots.frame("intel_fleet_row2_ready.jpg"))
        assertTrue(row2Ready.ready)
        assertEquals(1, row2Ready.checkedRow)
        assertEquals(1, row2Ready.idleCount)

        val busy = iv.analyzeFleetPicker(Shots.frame("intel_fleet_busy.jpg"))
        assertTrue(!busy.ready)
        assertEquals(-1, busy.anyIdleRow)
        assertEquals(0, busy.idleCount)
    }

    @Test fun tracks_gold_purple_in_progress_and_world_3fleet_status() {
        val goldMap = iv.scanPins(Shots.frame("intel_map_gold.jpg"))
        assertEquals(1, goldMap.count { it.rarity == PinRarity.GOLD && it.state == PinState.READY })
        assertEquals(2, goldMap.count { it.rarity == PinRarity.PURPLE && it.state == PinState.READY })
        assertEquals(3, goldMap.count { it.state == PinState.CLAIMABLE })

        val inprogMap = iv.scanPins(Shots.frame("intel_map_inprog.jpg"))
        assertTrue(inprogMap.any { it.rarity == PinRarity.PURPLE && it.state == PinState.IN_PROGRESS })
        assertTrue(inprogMap.any { it.rarity == PinRarity.BLUE && it.state == PinState.IN_PROGRESS })
        assertTrue(inprogMap.any { it.rarity == PinRarity.GOLD && it.state == PinState.READY })

        val goldInprog = iv.scanPins(Shots.frame("intel_map_gold_inprog.jpg"))
        assertTrue(goldInprog.any { it.rarity == PinRarity.GOLD && it.state == PinState.IN_PROGRESS })
        assertEquals(1, goldInprog.count { it.rarity == PinRarity.PURPLE && it.state == PinState.CLAIMABLE })

        assertEquals(3, iv.countIdleFleetsOnWorldMap(Shots.frame("intel_world.jpg")))
        assertEquals(3, iv.countIdleFleetsOnWorldMap(Shots.frame("intel_world_box_idle.jpg")))
        assertTrue(!iv.hasWorldIntelCheckmark(Shots.frame("intel_world.jpg")))

        assertEquals(2, iv.countIdleFleetsOnWorldMap(Shots.frame("intel_world_check.jpg")))
        assertTrue(iv.hasWorldIntelCheckmark(Shots.frame("intel_world_check.jpg")))

        // Fleet 1 "Đang trú phòng", Fleets 2 & 3 marching -> 0 idle
        assertEquals(0, iv.countIdleFleetsOnWorldMap(Shots.frame("intel_world_garrison.jpg")))
    }
}
