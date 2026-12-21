package com.autoproduce.waterworld

import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.vision.IntelScreen
import com.autoproduce.waterworld.vision.IntelVision
import com.autoproduce.waterworld.vision.OrderKind
import com.autoproduce.waterworld.vision.SiegeScreen
import com.autoproduce.waterworld.vision.SiegeVision
import com.autoproduce.waterworld.vision.WorldFleet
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

    @Test fun untested_screen_heights_are_refused() {
        for (m in Mode.BOTS) {
            assertNull(m.unsupportedReason(2340))
            assertNull(m.unsupportedReason(2346))
            assertNotNull(m.unsupportedReason(1700))
        }
    }
}
