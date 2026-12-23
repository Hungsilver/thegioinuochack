package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.MergeBot
import com.autoproduce.waterworld.bot.StopBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.MergeSettings
import com.autoproduce.waterworld.data.MergeSpeed
import com.autoproduce.waterworld.vision.CellKind
import com.autoproduce.waterworld.vision.MergeVision
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turbo must stay as careful as before: no touch may land on the shop popup except its close button. */
class MergeBotSafetyTest {
    private val mv = MergeVision()

    /** Shows [board]; [popupDelayMs] after the first tap on a generator the shop popup covers it. */
    private inner class Phone(val board: Frame, val popup: Frame, val popupDelayMs: Long) : Device {
        private val fit = mv.fitBoard(board)
        private val gens = MergeBot.cells(mv.classifyBoard(board, fit), CellKind.GENERATOR).map { mv.cellCenter(fit, it.r, it.c) }
        private var popupAt = Long.MAX_VALUE
        private var seq = 0L
        val onPopup = ArrayList<PointF2>()
        val open get() = System.currentTimeMillis() >= popupAt

        override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
            delay(15)
            val f = if (open) popup else board
            return Frame(f.width, f.height, f.px, ++seq)
        }
        override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
            if (open) onPopup.add(p) else if (popupAt == Long.MAX_VALUE && gens.any { it.dist(p) < 5f }) popupAt = System.currentTimeMillis() + popupDelayMs
            return true
        }
        override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean {
            if (open) onPopup.add(points.first())
            return true
        }
    }

    @Test fun shop_popup_after_a_generator_tap_only_gets_its_close_button_touched() {
        for (popupDelay in listOf(0L, 150L, 300L)) {
            val phone = Phone(Shots.frame("merge_live2.jpg"), Shots.frame("merge_energy2.jpg"), popupDelay)
            val s = MergeSettings(speed = MergeSpeed.TURBO, deliverOrders = false, waitForEnergy = false)
            // Items never move in this fake, so every pair ends up refused and the bot moves on to its generators.
            runBlocking { try { MergeBot(phone, mv, { s }).run({}, {}, {}) } catch (_: StopBot) {} }
            assertTrue("popup never shown", phone.open)
            assertEquals("delay=$popupDelay touches=${phone.onPopup}", 1, phone.onPopup.size)
            assertEquals(995f, phone.onPopup[0].x, 1f)
        }
    }

    @Test fun energy_counter_is_told_apart() {
        val a = mv.energySig(Shots.frame("merge_live1.jpg"))
        assertTrue(a.count { it } > 40)
        assertTrue(!MergeVision.digitsChanged(a, a))
    }
}

/** Screens recorded on the K20 Pro on 23 Dec 2026. */
class MergeHudTest {
    private val mv = MergeVision()

    @Test fun energy_digits_are_counted() {
        for ((shot, digits) in listOf("merge_orders_ready" to 2, "merge_spawned" to 2, "merge_done" to 2))
            assertEquals(shot, digits, mv.energyDigits(Shots.frame("$shot.jpg")))
    }

    @Test fun both_fulfil_buttons_are_found_but_not_a_mere_tick() {
        val f = Shots.frame("merge_orders_ready.jpg")
        assertEquals(listOf(0, 1), mv.readyOrders(f, mv.fitBoard(f)).map { it.slot })
    }

    @Test fun item_info_is_a_closable_popup() {
        val f = Shots.frame("merge_item_info.jpg")
        assertTrue(!mv.fitBoard(f).ok || !mv.bottomBarOk(f))
        assertEquals(995f, mv.energyPopupClose(f)!!.x, 1f)
    }

    @Test fun selected_generator_is_seen_behind_its_bolt() {
        val f = Shots.frame("merge_live4.jpg")
        assertTrue(mv.classifyCell(f, mv.fitBoard(f), 5, 0, false).selected)
        assertTrue(MergeBot.cells(mv.classifyBoard(f, mv.fitBoard(f)), CellKind.GENERATOR).count { it.selected } == 1)
    }

    @Test fun merged_item_is_highlighted() {
        val f = Shots.frame("merge_done.jpg")
        assertTrue(mv.classifyCell(f, mv.fitBoard(f), 5, 4, false).selected)
    }
}
