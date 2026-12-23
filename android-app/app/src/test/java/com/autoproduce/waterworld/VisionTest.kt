package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.FarmBot
import com.autoproduce.waterworld.bot.IntelBot
import com.autoproduce.waterworld.bot.MergeBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.RectI
import com.autoproduce.waterworld.data.FarmSettings
import com.autoproduce.waterworld.data.IntelSettings
import com.autoproduce.waterworld.data.MergeSettings
import com.autoproduce.waterworld.vision.CellKind
import com.autoproduce.waterworld.vision.FarmScreen
import com.autoproduce.waterworld.vision.IntelPin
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
        assertEquals(FarmScreen.BASE, fv.screen(Shots.frame("farm_zoom_out_ripe.jpg")))
        assertEquals(FarmScreen.BASE, fv.screen(Shots.frame("farm_zoom_out_growing.jpg")))
        assertEquals(FarmScreen.WORLD, fv.screen(Shots.frame("intel_world.jpg")))
        assertEquals(FarmScreen.WORLD, fv.screen(Shots.frame("intel_world_check.jpg")))
        assertEquals(FarmScreen.WORLD, fv.screen(Shots.frame("intel_world_garrison.jpg")))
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
        for (n in listOf("intel_popup_sword", "intel_popup_heart", "intel_popup_flag", "intel_popup_box", "intel_popup_siren", "intel_popup_wrench", "intel_popup_wrench_high", "intel_popup_skull")) {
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

        val wrenchHighBtn = iv.findTargetActionButton(Shots.frame("intel_popup_wrench_high.jpg"))
        assertNotNull(wrenchHighBtn)
        assertEquals(538f, wrenchHighBtn!!.x, 20f)
        assertEquals(968f, wrenchHighBtn.y, 25f)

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

    private fun shiftVertical(f: Frame, dyRef: Int): Frame {
        val w = f.width; val h = f.height
        val dyCap = (dyRef * f.s).toInt()
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val sy = (y - dyCap).coerceIn(0, h - 1)
            System.arraycopy(f.px, sy * w, out, y * w, w)
        }
        return Frame(w, h, out, f.seq + 1L)
    }

    @Test fun target_and_city_popups_track_vertical_shifts() {
        val wrench = Shots.frame("intel_popup_wrench.jpg")
        val wrenchBase = iv.findTargetActionButton(wrench)!!
        for (dy in listOf(-140, 220)) {
            val shifted = shiftVertical(wrench, dy)
            assertEquals("TARGET_POPUP dy=$dy", IntelScreen.TARGET_POPUP, iv.classifyScreen(shifted))
            val btn = iv.findTargetActionButton(shifted)
            assertNotNull("btn dy=$dy", btn)
            assertEquals("y dy=$dy", wrenchBase.y + dy, btn!!.y, 12f)
        }

        val horn = Shots.frame("intel_popup_horn.jpg")
        val hornBase = iv.findCityScoutButton(horn)!!
        for (dy in listOf(-80, 260)) {
            val shifted = shiftVertical(horn, dy)
            assertEquals("CITY_SCOUT dy=$dy", IntelScreen.CITY_SCOUT, iv.classifyScreen(shifted))
            val btn = iv.findCityScoutButton(shifted)
            assertNotNull("scout dy=$dy", btn)
            assertEquals("x dy=$dy", hornBase.x, btn!!.x, 25f)
            assertEquals("y dy=$dy", hornBase.y + dy, btn.y, 12f)
        }
    }

    @Test fun intel_bot_dispatches_idle_fleets_before_claiming_rewards() = kotlinx.coroutines.runBlocking {
        val world = Shots.frame("intel_world.jpg")
        val mapCheck = Shots.frame("intel_map_check.jpg")
        val selected = Shots.frame("intel_map_selected.jpg")
        val target = Shots.frame("intel_popup_sword.jpg")
        val picker = Shots.frame("intel_fleet_ready.jpg")
        val claimables = iv.scanPins(mapCheck).filter { it.state == PinState.CLAIMABLE }
        val ready = iv.scanPins(mapCheck).filter { it.state == PinState.READY }
        assertTrue(claimables.isNotEmpty() && ready.isNotEmpty())

        var cur = world
        var seq = 1L
        val tappedOnMap = ArrayList<PointF2>()
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame =
                Frame(cur.width, cur.height, cur.px, ++seq)

            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                when (cur) {
                    world -> cur = mapCheck
                    mapCheck -> { tappedOnMap.add(p); cur = selected }
                    selected -> { tappedOnMap.add(p); cur = target }
                    target -> cur = picker
                    picker -> cur = world
                }
                return true
            }

            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }

        val bot = IntelBot(dev, iv, { IntelSettings(claimRewards = true, highRarityFirst = true, maxMissions = 1) })
        bot.run({}, {}, {})
        assertEquals(1, bot.stats.dispatched)
        assertEquals(0, bot.stats.claimed)
        assertTrue("Expected first map tap near a READY pin, got $tappedOnMap",
            tappedOnMap.any { tp -> ready.any { it.center.dist(tp) < 20f } })
        assertTrue("Should NOT tap a CLAIMABLE pin before idle fleets are dispatched",
            tappedOnMap.none { tp -> claimables.any { it.center.dist(tp) < 20f } })
    }

    private fun cropOrPadVertical(f: Frame, targetRefH: Int): Frame {
        val w = f.width
        val targetH = (targetRefH * f.s).toInt()
        val out = IntArray(w * targetH)
        val srcOffset = (f.height - targetH) / 2
        for (y in 0 until targetH) {
            val sy = (y + srcOffset).coerceIn(0, f.height - 1)
            System.arraycopy(f.px, sy * w, out, y * w, w)
        }
        return Frame(w, targetH, out, f.seq + 1L)
    }

    @Test fun isReward_rejects_dark_ocean_without_pink_banner() {
        val w = 540
        val h = 1170
        val px = IntArray(w * h) { (0xFF shl 24) or (48 shl 16) or (71 shl 8) or 105 }
        val bannerY1 = (300f * (w / 1080f)).toInt()
        for (y in 0 until bannerY1) {
            for (x in 0 until w) {
                px[y * w + x] = (0xFF shl 24) or (50 shl 16) or (50 shl 8) or 100
            }
        }
        val ocean = Frame(w, h, px, 1L)
        assertTrue(!iv.isReward(ocean))
        assertEquals(IntelScreen.UNKNOWN, iv.classifyScreen(ocean))
    }

    @Test fun s25_fe_punch_hole_cutout_and_docked_bubble_compatibility() {
        // Punch-hole safe area shifts top HUD down while bottom nav stays bottom-anchored.
        val world = Shots.frame("intel_world.jpg")
        val cutoutPx = world.px.copyOf()
        val dy = (65f * world.s).toInt()
        val half = world.height / 2
        for (y in half - 1 downTo dy) {
            System.arraycopy(world.px, (y - dy) * world.width, cutoutPx, y * world.width, world.width)
        }
        val cutoutEnd = (72f * world.s).toInt()
        for (y in 0 until cutoutEnd) {
            for (x in 0 until world.width) cutoutPx[y * world.width + x] = 0xFF000000.toInt()
        }
        val worldWithCutout = Frame(world.width, world.height, cutoutPx, 2L)
        assertEquals(IntelScreen.WORLD_MAP, iv.classifyScreen(worldWithCutout))

        val map = Shots.frame("intel_map.jpg")
        val mapWithBubble = Frame(map.width, map.height, map.px, 3L).apply {
            maskRef = RectI(890, 170, 1080, 380)
        }
        assertEquals(IntelScreen.INTEL_MAP, iv.classifyScreen(mapWithBubble))

        val rewardShifted = shiftVertical(Shots.frame("intel_reward.jpg"), 60)
        assertEquals(IntelScreen.REWARD, iv.classifyScreen(rewardShifted))
    }

    /** S25 FE's camera hole may push the top bar down by an amount we cannot measure without the phone. */
    @Test fun s25_fe_intel_screens_survive_any_top_bar_shift() {
        fun pushed(name: String, dyRef: Int): Frame {
            val f = Shots.frame(name)
            val px = f.px.copyOf()
            val dy = (dyRef * f.s).toInt()
            val end = (420f * f.s).toInt() // only the top bar moves; map, cards and bottom bar stay
            for (y in end - 1 downTo dy) System.arraycopy(f.px, (y - dy) * f.width, px, y * f.width, f.width)
            for (i in 0 until dy * f.width) px[i] = f.px[i % f.width]
            return Frame(f.width, f.height, px, 9L)
        }
        val wrong = ArrayList<String>()
        for (dy in 0..120 step 10) {
            for ((name, want) in listOf(
                "intel_map.jpg" to IntelScreen.INTEL_MAP,
                "intel_world.jpg" to IntelScreen.WORLD_MAP,
                "intel_reward.jpg" to IntelScreen.REWARD,
                "intel_fleet_ready.jpg" to IntelScreen.FLEET_PICKER,
                "intel_popup_flag.jpg" to IntelScreen.TARGET_POPUP,
            )) {
                val got = iv.classifyScreen(pushed(name, dy))
                if (got != want) wrong += "$name +$dy: $got"
            }
            if (iv.scanPins(pushed("intel_map.jpg", dy)).size != iv.scanPins(Shots.frame("intel_map.jpg")).size) wrong += "pins +$dy"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun intel_retries_a_mission_its_fleet_came_back_from_but_not_forever() {
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = error("unused")
            override suspend fun tap(p: PointF2, holdMs: Long) = true
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        var now = 0L
        val bot = IntelBot(dev, iv, { IntelSettings() }, clock = { now })
        // The measured centre jitters across what used to be a 40 px grid line.
        fun pin(state: PinState, dx: Float = 0f) = listOf(IntelPin(PointF2(958f + dx, 1068f), PinRarity.GOLD, state, 200))
        fun send() { bot.cooldowns[bot.pinKey(PointF2(958f, 1068f))] = now }
        fun ready(p: List<IntelPin>): Int { bot.trackReturned(p); return bot.selectReadyPins(p, now, true).size }

        send()
        assertEquals("bright on the way there: not a second fleet", 0, ready(pin(PinState.READY, 4f)))
        ready(pin(PinState.IN_PROGRESS))
        assertEquals("one faded scan is the map fading in", 0, ready(pin(PinState.READY)))
        for (round in 1..3) {
            send(); now += 1000
            repeat(3) { ready(pin(PinState.IN_PROGRESS, 4f)) }
            assertEquals("round $round", if (round <= 2) 1 else 0, ready(pin(PinState.READY)))
        }
        now += 60_000
        assertEquals("given up", 0, ready(pin(PinState.READY)))
    }

    @Test fun fleet_picker_tracks_j7_1920_and_tall_2400_heights() {
        val ready = Shots.frame("intel_fleet_ready.jpg")
        val busy = Shots.frame("intel_fleet_busy.jpg")
        for (targetH in listOf(1920, 2400)) {
            val rf = cropOrPadVertical(ready, targetH)
            assertEquals("ready refH=$targetH", IntelScreen.FLEET_PICKER, iv.classifyScreen(rf))
            val rState = iv.analyzeFleetPicker(rf)
            assertTrue("ready state refH=$targetH", rState.ready)
            assertEquals("checkedRow refH=$targetH", 0, rState.checkedRow)
            assertEquals("idleCount refH=$targetH", 3, rState.idleCount)
            assertEquals("xuatQuan.y refH=$targetH", rf.yc(1697), rState.xuatQuan.y, 1f)

            val bf = cropOrPadVertical(busy, targetH)
            assertEquals("busy refH=$targetH", IntelScreen.FLEET_PICKER, iv.classifyScreen(bf))
            val bState = iv.analyzeFleetPicker(bf)
            assertTrue("busy !ready refH=$targetH", !bState.ready)
            assertEquals("busy idleCount refH=$targetH", 0, bState.idleCount)
        }
    }

    @Test fun intel_bot_escapes_stuck_reward_and_tolerates_transient_unknown() = kotlinx.coroutines.runBlocking {
        // 1. Stuck REWARD screen must throw StopBot instead of looping forever.
        val reward = Shots.frame("intel_reward.jpg")
        var taps = 0
        var seq = 1L
        var fakeNow = 1000L
        val stuckRewardDev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                fakeNow += 500L
                return Frame(reward.width, reward.height, reward.px, ++seq)
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean { taps++; return true }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        var stoppedReward = false
        try {
            IntelBot(stuckRewardDev, iv, { IntelSettings() }, clock = { fakeNow }).run({}, {}, {})
        } catch (_: com.autoproduce.waterworld.bot.StopBot) {
            stoppedReward = true
        }
        assertTrue("Expected StopBot on stuck REWARD", stoppedReward)
        assertEquals(4, taps)

        // 2. Transient UNKNOWN (< 35s) recovers cleanly when World Map returns.
        val blank = Frame(540, 1170, IntArray(540 * 1170) { 0xFF000000.toInt() }, 0L)
        val busyWorld = Shots.frame("intel_world_garrison.jpg")
        var calls = 0
        fakeNow = 1000L
        seq = 1L
        val transientDev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                calls++
                fakeNow += 280L
                val src = if (calls <= 15) blank else busyWorld
                return Frame(src.width, src.height, src.px, ++seq)
            }
            override suspend fun tap(p: PointF2, holdMs: Long) = true
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        IntelBot(transientDev, iv, { IntelSettings(claimRewards = false, waitForFleet = false) }, clock = { fakeNow }).run({}, {}, {})
        assertTrue("Expected recovery after >12 transient UNKNOWN frames, calls=$calls", calls >= 16)

        // 3. Persistent UNKNOWN past 35s throws StopBot.
        fakeNow = 1000L
        seq = 1L
        val stuckUnknownDev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                fakeNow += 10_000L
                return Frame(blank.width, blank.height, blank.px, ++seq)
            }
            override suspend fun tap(p: PointF2, holdMs: Long) = true
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = false
        }
        var stoppedUnknown = false
        try {
            IntelBot(stuckUnknownDev, iv, { IntelSettings() }, clock = { fakeNow }).run({}, {}, {})
        } catch (_: com.autoproduce.waterworld.bot.StopBot) {
            stoppedUnknown = true
        }
        assertTrue("Expected StopBot after persistent UNKNOWN", stoppedUnknown)
    }
}

class FarmZoomOutTest {
    @Test fun locates_farm_and_all_8_plots_at_furthest_zoom_out() {
        val fv = Shots.farmVision()
        val sickleShot = Shots.frame("farm_zoom_out_sickle.jpg")
        assertEquals(FarmScreen.FARM_SICKLE, fv.screen(sickleShot))
        for (name in listOf("farm_zoom_out_ripe.jpg", "farm_zoom_out_growing.jpg", "farm_zoom_out_sickle.jpg")) {
            val f = Shots.frame(name)
            val fit = fv.locate(f)
            assertNotNull("locate $name", fit)
            assertTrue("scale $name ${fit!!.scale}", fit.scale <= 0.68f)
            assertTrue("score $name ${fit.score}", fit.score > 0.80f)
            val plots = fv.plots(f, fit)
            assertEquals(10, plots.size)
            assertEquals("crops on $name", 8, plots.count { it.state == PlotState.CROP })
            assertEquals("none on $name", 2, plots.count { it.state == PlotState.NONE })
        }
        assertNull(fv.locate(Shots.frame("base_now.jpg")))
        assertNull(fv.locate(Shots.frame("s5.jpg")))
    }

    @Test fun detects_any_crop_color_without_color_assumptions() {
        val fv = Shots.farmVision()
        val f = Shots.frame("farm_zoom_out_growing.jpg")
        val fit = fv.locate(f)!!
        val c0 = fit.plotCenter(0, 0)
        val px = f.px.copyOf()
        val cx = (c0.x / f.s).toInt()
        val cy = (c0.y / f.s).toInt()
        for (y in (cy - 40)..(cy + 40)) {
            if (y !in 0 until f.height) continue
            for (x in (cx - 65)..(cx + 65)) {
                if (x !in 0 until f.width) continue
                px[y * f.width + x] = 0xFF8833BB.toInt()
            }
        }
        val fPurple = Frame(f.width, f.height, px, f.seq + 1L)
        val p0 = fv.plots(fPurple, fit).first { it.key == "0,0" }
        assertEquals(PlotState.CROP, p0.state)
    }

    @Test fun farm_bot_harvests_immediately_when_user_opened_sickle_then_plants() = kotlinx.coroutines.runBlocking {
        val fv = Shots.farmVision()
        val sickle = Shots.frame("farm_zoom_out_sickle.jpg")
        val empty = Shots.frame("g1.jpg")
        val planted = Shots.frame("h1.jpg")
        var cur = sickle
        var seq = 1L
        var tapsBeforeFirstDrag = 0
        var panDrags = 0
        var seenFirstDrag = false
        val dev = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame =
                Frame(cur.width, cur.height, cur.px, ++seq)

            override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
                if (!seenFirstDrag) tapsBeforeFirstDrag++
                return true
            }

            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean {
                if (points.size == 2) {
                    panDrags++
                    return true
                }
                seenFirstDrag = true
                cur = if (cur === sickle) empty else planted
                return true
            }
        }
        val bot = FarmBot(dev, fv, { FarmSettings(autoPlant = true, maxProbes = 3) })
        val rep = bot.round {}
        assertEquals(0, tapsBeforeFirstDrag)
        assertEquals(0, panDrags)
        assertTrue("Expected harvested > 0, got ${rep.harvested}", rep.harvested > 0)
        assertTrue("Expected planted > 0, got ${rep.planted}", rep.planted > 0)
    }
}
