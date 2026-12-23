package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.MergeBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.RectI
import com.autoproduce.waterworld.data.MergeSettings
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.vision.CellKind
import com.autoproduce.waterworld.vision.MergeVision
import com.autoproduce.waterworld.vision.IntelScreen
import com.autoproduce.waterworld.vision.IntelVision
import com.autoproduce.waterworld.vision.OrderKind
import com.autoproduce.waterworld.vision.SiegeScreen
import com.autoproduce.waterworld.vision.SiegeVision
import com.autoproduce.waterworld.vision.WorldFleet
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Galaxy J7 Star (720x1280, 16:9 → 1080x1920 reference), captured at the bot's live 540x960 size. */
class J7ScreenTest {
    private val iv = IntelVision()
    private val sv = SiegeVision(iv)

    @Test fun world_map_reads_fleets_orders_and_badge() {
        val f = Shots.frame("j7_world_map.jpg")
        assertEquals(1920, f.refH)
        assertEquals(IntelScreen.WORLD_MAP, iv.classifyScreen(f))
        assertEquals(SiegeScreen.WORLD_MAP, sv.classifyScreen(f))
        assertEquals(List(3) { WorldFleet.IDLE }, sv.fleetStates(f))
        assertEquals(3, iv.countIdleFleetsOnWorldMap(f))
        val orders = sv.scanLeftSiegeOrders(f)
        assertEquals("orders=$orders", listOf(OrderKind.ATTACK, OrderKind.ATTACK), orders.map { it.kind })
        assertTrue(sv.hasSiegeRedBadge(f))
    }

    @Test fun siege_modal_is_found_with_popup_shifted_up() {
        val f = Shots.frame("j7_siege_modal_countdown.jpg")
        assertEquals(SiegeScreen.SIEGE_MODAL, sv.classifyScreen(f))
        assertNull("grey chests only", sv.findClaimableChest(f))
        // ✕ measured on the J7 screenshot at about (952, 248).
        val close = sv.siegeModalClosePoint(f)
        assertTrue("close=$close", abs(close.x - 952f) < 25f && abs(close.y - 248f) < 25f)
    }

    @Test fun pirate_city_popup_targets_attack() {
        val f = Shots.frame("j7_city_pirate.jpg")
        assertEquals(SiegeScreen.CITY_POPUP, sv.classifyScreen(f))
        // "Tấn Công" (rightmost circle) measured at about (620, 1140); "Đồn Trú" is at x ≈ 460.
        val p = sv.findCityActionButton(f)
        assertNotNull(p)
        assertTrue("p=$p", abs(p!!.x - 620f) < 30f && abs(p.y - 1140f) < 40f)
    }

    @Test fun grey_target_button_is_never_returned() {
        assertNull(iv.findTargetActionButton(Shots.frame("j7_target_grey.jpg")))
    }

    @Test fun base_is_not_a_siege_screen() {
        assertEquals(SiegeScreen.UNKNOWN, sv.classifyScreen(Shots.frame("j7_home.jpg")))
    }

    @Test fun intel_map_empty_classified_on_j7_1920() {
        assertEquals(IntelScreen.INTEL_MAP, iv.classifyScreen(Shots.frame("j7_intel_map_empty.jpg")))
        assertNull(Mode.INTEL.unsupportedReason(1920))
    }

    @Test fun merge_board_is_read_in_place() {
        val f = Shots.frame("j7_merge_board.jpg")
        val mv = MergeVision()
        val fit = mv.fitBoard(f)
        assertTrue("fit=$fit", fit.ok && abs(fit.dy + 210f) < 10f)
        assertTrue(mv.bottomBarOk(f))
        val board = mv.classifyBoard(f, fit)
        assertEquals(4, MergeBot.count(board, CellKind.GENERATOR))
        assertEquals(7, MergeBot.count(board, CellKind.COBWEB))
        assertEquals(CellKind.ITEM, board[4][0].kind) // next to the 18+ badge
        assertEquals(CellKind.EMPTY, board[3][0].kind) // under it
        assertEquals(3, mv.energyDigits(f))
        assertTrue(mv.readyOrders(f, fit).isEmpty()) // ticks only, no "Đáp Ứng"
        assertNull(mv.energyPopupClose(f))
        val feed = MergeBot(object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long) = f
            override suspend fun tap(p: PointF2, holdMs: Long) = true
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = true
        }, mv, { MergeSettings() }).plan(board, true)
        val pairs = feed.map { setOf(it.a.r to it.a.c, it.b.r to it.b.c) }
        assertTrue("$pairs", pairs.any { p -> p.all { it in setOf(4 to 0, 4 to 1, 4 to 2, 5 to 1) } }) // four water glasses
    }

    @Test fun merge_popup_close_is_found_near_the_top() {
        val f = Shots.frame("j7_merge_popup.jpg")
        val x = MergeVision().energyPopupClose(f)
        assertTrue("x=$x", x != null && abs(x.x - 996f) < 12f && abs(x.y - 260f) < 25f)
    }

    /** The green ring of our own bubble used to pass for a "Đáp Ứng" button. */
    @Test fun own_bubble_is_not_an_order_button() {
        val mv = MergeVision()
        val f = Shots.frame("j7_merge_bubble_on_order.jpg").apply { maskRef = RectI(905, 155, 1066, 325) }
        val fit = mv.fitBoard(f)
        assertTrue(fit.ok)
        assertEquals(emptyList<Any>(), mv.readyOrders(f, fit))
    }

    /** Docked top right, the bubble sits exactly on the close button of a popup on this screen. */
    @Test fun bubble_steps_aside_when_it_hides_the_close_button() {
        val board = Shots.frame("j7_merge_board.jpg")
        val popup = Shots.frame("j7_merge_item_info.jpg")
        var aside = false
        val taps = ArrayList<PointF2>()
        var seq = 1L
        val phone = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                delay(10)
                val f = if (taps.isNotEmpty()) board else popup
                return Frame(f.width, f.height, f.px, ++seq).apply { maskRef = if (aside) RectI(14, 146, 190, 330) else RectI(890, 146, 1070, 330) }
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean { taps.add(p); return true }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = true
            override suspend fun uncover() { aside = true }
        }
        runBlocking { withTimeoutOrNull(4000) { MergeBot(phone, MergeVision(), { MergeSettings(deliverOrders = false) }).run({}, {}, {}) } }
        assertTrue("aside=$aside taps=$taps", aside && taps.isNotEmpty() && abs(taps[0].x - 996f) < 12f)
    }

    /** Taken for the out-of-energy popup or not: a popup that is still opening must be closed once it is there. */
    @Test fun popup_that_opens_slowly_is_closed_under_our_bubble() {
        val board = Shots.frame("j7_merge_board.jpg")
        val opening = Frame(540, 960, IntArray(540 * 960) { 0xFF202040.toInt() }, 1)
        val popup = Shots.frame("j7_merge_item_info.jpg")
        val t0 = System.currentTimeMillis()
        val taps = ArrayList<PointF2>()
        var seq = 1L
        val phone = object : Device {
            override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
                delay(10)
                val f = if (taps.isNotEmpty()) board else if (System.currentTimeMillis() - t0 < 700) opening else popup
                return Frame(f.width, f.height, f.px, ++seq).apply { maskRef = RectI(14, 146, 190, 330) }
            }
            override suspend fun tap(p: PointF2, holdMs: Long): Boolean { taps.add(p); return true }
            override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long) = true
        }
        runBlocking { withTimeoutOrNull(4000) { MergeBot(phone, MergeVision(), { MergeSettings(deliverOrders = false) }).run({}, {}, {}) } }
        assertTrue("taps=$taps", taps.isNotEmpty() && abs(taps[0].x - 996f) < 12f && abs(taps[0].y - 260f) < 25f)
    }

    @Test fun untested_screen_heights_are_refused() {
        for (m in Mode.BOTS) {
            assertNull(m.unsupportedReason(2340))
            assertNull(m.unsupportedReason(2346))
            assertNotNull(m.unsupportedReason(1700))
        }
    }
}
