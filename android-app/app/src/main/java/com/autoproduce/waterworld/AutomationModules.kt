package com.autoproduce.waterworld

import android.graphics.Bitmap
import android.graphics.PointF
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Extensible plugin contract for game automation modules.
 * Add new modules (e.g. Daily Requests, Alliance Help, Lv.25+ systems) by implementing
 * this interface and registering in ProductionEngine.
 */
interface AutomationModule {
    val id: String
    val displayName: String
    fun isEnabled(settings: BotSettings): Boolean
    suspend fun run(ctx: ModuleContext): Int
}

class ModuleContext(
    val frameSource: FrameSource,
    val vision: FactoryVision,
    val settings: BotSettings,
    val onStatus: (String) -> Unit,
) {
    suspend fun tapRef(
        bmp: Bitmap,
        refPoint: PointInt,
        holdMs: Long = settings.tapHoldMs,
        allowLeftShortcuts: Boolean = false,
    ) {
        val touch = AutoTouchService.instance
            ?: throw IllegalStateException("Chưa bật quyền Trợ năng!")
        val pt = vision.toScreenPoint(bmp, refPoint)
        val ok = touch.tapSafe(
            screenX = pt.x.toFloat(),
            screenY = pt.y.toFloat(),
            refX = refPoint.x,
            refY = refPoint.y,
            holdMs = holdMs,
            allowLeftShortcuts = allowLeftShortcuts,
        )
        if (!ok) {
            BotLogger.log("[Cảnh báo] Lệnh chạm (${refPoint.x}, ${refPoint.y}) bị chặn/hủy.")
        }
    }

    suspend fun dragRefPoints(
        bmp: Bitmap,
        refPoints: List<PointInt>,
        durationMs: Long = 650L,
    ): Boolean {
        val touch = AutoTouchService.instance
            ?: throw IllegalStateException("Chưa bật quyền Trợ năng!")
        val pts = refPoints.map { rp ->
            val sp = vision.toScreenPoint(bmp, rp)
            PointF(sp.x.toFloat(), sp.y.toFloat())
        }
        return touch.dragSafe(pts, durationMs)
    }

    suspend fun tapAndWaitChange(
        currentBmp: Bitmap,
        refPoint: PointInt,
        timeoutMs: Long,
        settleMs: Long,
        allowLeftShortcuts: Boolean = false,
        predicate: (Bitmap) -> Boolean,
    ): Pair<Boolean, Bitmap> {
        val seqBefore = frameSource.frameSeq
        tapRef(currentBmp, refPoint, settings.tapHoldMs, allowLeftShortcuts)
        val (ok, matched) = frameSource.waitUntil(timeoutMs, seqBefore, predicate)
        matched?.recycle()
        if (ok && settleMs > 0) delay(settleMs)
        val settled = frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Không đọc được khung hình từ MediaProjection.")
        return ok to settled
    }

    suspend fun dismissRewardIfShowing(startBmp: Bitmap): Bitmap {
        var img = startBmp
        repeat(2) {
            if (!vision.isRewardPopupScreen(img)) return img
            val (_, next) = tapAndWaitChange(
                img,
                FactoryVision.REWARD_DISMISS_PT,
                timeoutMs = 1500L,
                settleMs = 350L,
                predicate = { !vision.isRewardPopupScreen(it) },
            )
            img.recycle()
            img = next
        }
        return img
    }

    /**
     * Safely returns to Main Base from Factory, Farm, Trade Port, Salvage, Trash Boat, or Reward Popup.
     */
    suspend fun ensureOnMainBase(startBmp: Bitmap): Bitmap {
        var img = dismissRewardIfShowing(startBmp)
        if (vision.isMainBaseScreen(img)) return img

        for (step in 0 until 3) {
            if (vision.isMainBaseScreen(img)) return img
            img = dismissRewardIfShowing(img)
            if (vision.isMainBaseScreen(img)) return img

            if (vision.isFactoryScreen(img)) {
                val (_, next) = tapAndWaitChange(
                    img,
                    FactoryVision.BACK_BTN,
                    timeoutMs = 1500L,
                    settleMs = 280L,
                    predicate = { !vision.isFactoryScreen(it) },
                )
                img.recycle()
                img = next
            } else if (vision.isFarmScreen(img)) {
                val (_, next) = tapAndWaitChange(
                    img,
                    FactoryVision.FARM_CLOSE_OCEAN_PT,
                    timeoutMs = 1500L,
                    settleMs = 280L,
                    predicate = { !vision.isFarmScreen(it) },
                )
                img.recycle()
                img = next
            } else if (vision.isTradePortScreen(img)) {
                val (_, next) = tapAndWaitChange(
                    img,
                    FactoryVision.TRADE_CLOSE_BTN,
                    timeoutMs = 1500L,
                    settleMs = 280L,
                    predicate = { !vision.isTradePortScreen(it) },
                )
                img.recycle()
                img = next
            } else if (vision.isSalvageScreen(img)) {
                val exitPt = if (vision.isSalvageReturnButtonVisible(img)) {
                    FactoryVision.MINIGAME_END_BTN
                } else {
                    FactoryVision.BACK_BTN
                }
                val (_, next) = tapAndWaitChange(
                    img,
                    exitPt,
                    timeoutMs = 1800L,
                    settleMs = 450L,
                    predicate = { !vision.isSalvageScreen(it) },
                )
                img.recycle()
                img = next
            } else if (vision.isTrashBoatScreen(img)) {
                val exitPt = if (vision.isTrashBoatSharkEndVisible(img)) {
                    FactoryVision.MINIGAME_END_BTN
                } else {
                    FactoryVision.BACK_BTN
                }
                val (_, next) = tapAndWaitChange(
                    img,
                    exitPt,
                    timeoutMs = 1800L,
                    settleMs = 450L,
                    predicate = { !vision.isTrashBoatScreen(it) },
                )
                img.recycle()
                img = next
            } else {
                val (_, next) = tapAndWaitChange(
                    img,
                    FactoryVision.BACK_BTN,
                    timeoutMs = 1300L,
                    settleMs = 300L,
                    predicate = { vision.isMainBaseScreen(it) },
                )
                img.recycle()
                img = next
            }
        }
        return dismissRewardIfShowing(img)
    }

    /**
     * Deterministically centers the base camera on the Equipment Workshop / Farm / Metal Factory hub
     * using Left Shortcut #1 (Equipment Workshop) -> Back.
     */
    suspend fun anchorCameraToHub(baseBmp: Bitmap): Bitmap {
        var img = ensureOnMainBase(baseBmp)
        if (!vision.isMainBaseScreen(img)) return img

        val (_, inWorkshop) = tapAndWaitChange(
            img,
            FactoryVision.SHORTCUT_EQUIP_BTN,
            timeoutMs = 1800L,
            settleMs = 400L,
            allowLeftShortcuts = true,
            predicate = { !vision.isMainBaseScreen(it) },
        )
        img.recycle()
        img = inWorkshop

        for (attempt in 0 until 2) {
            if (vision.isMainBaseScreen(img)) break
            val (_, next) = tapAndWaitChange(
                img,
                FactoryVision.BACK_BTN,
                timeoutMs = 1600L,
                settleMs = 400L,
                predicate = { vision.isMainBaseScreen(it) },
            )
            img.recycle()
            img = next
        }
        return img
    }

    /**
     * Zero-inertia camera pan: holds end point for the final segment so Cocos2d-x release
     * velocity = 0 -> 100% exact, reproducible pixel displacement every single run!
     */
    suspend fun panZeroInertia(
        bmp: Bitmap,
        fromPt: PointInt,
        toPt: PointInt,
        durationMs: Long = 850L,
    ): Bitmap {
        dragRefPoints(bmp, listOf(fromPt, toPt, PointInt(toPt.x, toPt.y + 1)), durationMs = durationMs)
        delay(550L)
        val fresh = frameSource.getLatestFrameCopy()
        return if (fresh != null) {
            bmp.recycle()
            fresh
        } else {
            bmp
        }
    }

    /**
     * Deterministically pans from Hub Anchor straight RIGHT (3× 620px zero-inertia horizontal pans)
     * so 'Xưởng Đóng Tàu Lặn' sits cleanly at (690, 1290) & (840, 1420).
     * Empirically verified on Redmi K20 Pro (slow_pan2 -> slow_pan3).
     */
    suspend fun panToSubmarineWorkshop(startBmp: Bitmap): Bitmap {
        var img = anchorCameraToHub(startBmp)
        if (!vision.isMainBaseScreen(img)) return img

        repeat(3) {
            img = panZeroInertia(img, PointInt(860, 1100), PointInt(240, 1100), durationMs = 850L)
        }
        return img
    }

    /**
     * Deterministically pans from Hub Anchor straight RIGHT (4× 620px zero-inertia horizontal pans)
     * so 'Tàu Nhặt Rác' sits dead-center at (560, 1320) & (730, 1210).
     * Empirically verified on Redmi K20 Pro (slow_pan4 -> slow_pan4_tap_boat).
     */
    suspend fun panToTrashBoatDock(startBmp: Bitmap): Bitmap {
        var img = panToSubmarineWorkshop(startBmp)
        if (!vision.isMainBaseScreen(img)) return img

        img = panZeroInertia(img, PointInt(860, 1100), PointInt(240, 1100), durationMs = 850L)
        return img
    }
}

/**
 * Module 2: 🌾 Nông Trại Tự Động (Multi-Plot Farm Automation)
 * - Pans left slightly from Hub Anchor so ALL unlocked farm plots (#1..#6) are unobstructed.
 * - Opens Farm View even when Plot 1 is already growing (tries Plot 1, Plot 2, Plot 3...).
 * - Pass 1 (Looping Harvest): Loops until EVERY ripe plot (Wheat, Corn, etc.) is harvested
 *   with a slow, high-reliability Sickle drag + end-wiggle.
 * - Pass 2 (Looping Plant): Loops until EVERY empty brown soil plot is planted, re-checking
 *   available seed sacks on every pass (auto-falls back to next seed if 1st seed runs out).
 * - Automatically skips locked grey plots (UNKNOWN) and NEVER touches '>> Tăng Tốc'.
 */
class FarmModule : AutomationModule {
    override val id: String = "farm"
    override val displayName: String = "🌾 Nông Trại"
    override fun isEnabled(settings: BotSettings): Boolean = settings.enableFarmModule

    override suspend fun run(ctx: ModuleContext): Int {
        val vision = ctx.vision
        val settings = ctx.settings
        ctx.onStatus("🌾 Đang mở Nông Trại...")

        var img = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình.")
        var plantedNow = 0
        var harvestedNow = 0

        try {
            val startedInFarm = vision.isFarmScreen(img)
            if (!startedInFarm) {
                img = ctx.anchorCameraToHub(img)
                if (!vision.isMainBaseScreen(img)) {
                    BotLogger.log("[Nông Trại] Không thể định vị màn hình chính — bỏ qua lượt này.")
                    return 0
                }
                // Zero-inertia pan LEFT (320px) so Plot 1 (510,1130), Plot 2 (340,1290), Plot 3 (180,1440)
                // sit cleanly in the center of the screen away from the left shortcut bar!
                img = ctx.panZeroInertia(img, PointInt(260, 1200), PointInt(580, 1200), durationMs = 750L)

                // Try tapping each plot on the shifted base view until Farm Drawer opens
                // (works even when Plot 1 is growing while Plot 2 or Plot 3 is ripe/empty!)
                val basePlotTaps = listOf(
                    PointInt(510, 1130), // Ô 1
                    PointInt(340, 1290), // Ô 2
                    PointInt(180, 1440), // Ô 3
                    PointInt(620, 1020), // Ô mở rộng trên
                )
                for (plotTap in basePlotTaps) {
                    if (vision.isFarmScreen(img)) break
                    val (opened, farmBmp) = ctx.tapAndWaitChange(
                        img,
                        plotTap,
                        timeoutMs = 1400L,
                        settleMs = 380L,
                        allowLeftShortcuts = true,
                        predicate = { vision.isFarmScreen(it) },
                    )
                    img.recycle()
                    img = farmBmp
                    if (opened && vision.isFarmScreen(img)) break
                }

                // If NO plot opened the Farm Drawer, all unlocked plots are currently GROWING!
                if (!vision.isFarmScreen(img)) {
                    val activeGrowing = basePlotTaps.count { vision.classifyFarmPlot(img, it) == FarmPlotState.GROWING }
                        .coerceAtLeast(1)
                    val summary = "$activeGrowing ô đang mọc (chưa chín)"
                    BotLogger.log("[Nông Trại] $summary.")
                    BotTelemetry.update { st ->
                        st.copy(
                            farm = st.farm.copy(
                                plotsTotal = maxOf(st.farm.plotsTotal, activeGrowing),
                                plotsGrowing = activeGrowing,
                                plotsEmpty = 0,
                                lastSummary = summary,
                            ),
                        )
                    }
                    return 0
                }
            }

            // Always inspect up to settings.farmPlotCount (default 6) — locked plots classify as UNKNOWN and are safely skipped!
            val plots = FactoryVision.FARM_PLOT_CENTERS.take(settings.farmPlotCount.coerceIn(1, FactoryVision.FARM_PLOT_CENTERS.size))

            // === PASS 1: LOOPING HARVEST UNTIL ZERO RIPE PLOTS REMAIN ===
            var harvestAttempts = 0
            while (harvestAttempts < 8) {
                val ripePlots = plots.filter { vision.classifyFarmPlot(img, it) == FarmPlotState.RIPE }
                if (ripePlots.isEmpty()) break
                harvestAttempts++

                // Ensure Harvest Mode (Sickle) is open — if not, tap the first remaining RIPE plot!
                if (!vision.isFarmHarvestMode(img)) {
                    val (openedH, hBmp) = ctx.tapAndWaitChange(
                        img,
                        ripePlots.first(),
                        timeoutMs = 1500L,
                        settleMs = 350L,
                        predicate = { vision.isFarmHarvestMode(it) },
                    )
                    img.recycle()
                    img = hBmp
                    if (!openedH && !vision.isFarmHarvestMode(img)) break
                }

                val targetPlot = ripePlots.first()
                ctx.onStatus("🌾 Thu hoạch ô chín (${ripePlots.size} ô còn lại)...")
                // Slow, deliberate Sickle drag directly onto the target ripe plot + sweep through other ripe plots + end-wiggle!
                val path = ArrayList<PointInt>(ripePlots.size + 3)
                path.add(FactoryVision.FARM_SICKLE_PT)
                path.add(targetPlot)
                for (extra in ripePlots.drop(1)) {
                    path.add(extra)
                }
                val lastPt = path.last()
                path.add(PointInt(lastPt.x - 22, lastPt.y + 16))
                path.add(PointInt(lastPt.x + 18, lastPt.y - 12))

                ctx.dragRefPoints(img, path, durationMs = (1050L + ripePlots.size * 180L).coerceAtMost(1900L))
                delay(600L)
                ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                    img.recycle()
                    img = fresh
                }

                val ripeAfter = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.RIPE }
                val delta = (ripePlots.size - ripeAfter).coerceAtLeast(0)
                if (delta > 0) {
                    harvestedNow += delta
                    BotLogger.log("[Nông Trại] Thu hoạch +$delta ô chín (còn $ripeAfter ô chín).")
                } else {
                    // Fallback: drag directly onto just targetPlot alone
                    val singlePath = listOf(
                        FactoryVision.FARM_SICKLE_PT,
                        targetPlot,
                        PointInt(targetPlot.x + 25, targetPlot.y - 18),
                    )
                    ctx.dragRefPoints(img, singlePath, durationMs = 1100L)
                    delay(550L)
                    ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                        img.recycle()
                        img = fresh
                    }
                    val ripeRetry = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.RIPE }
                    val retryDelta = (ripePlots.size - ripeRetry).coerceAtLeast(0)
                    harvestedNow += retryDelta
                    if (retryDelta == 0) break
                }
            }

            // === PASS 2: LOOPING PLANT UNTIL ZERO EMPTY BROWN SOIL PLOTS REMAIN ===
            var plantAttempts = 0
            while (plantAttempts < 8) {
                val emptyPlots = plots.filter { vision.classifyFarmPlot(img, it) == FarmPlotState.EMPTY_SOIL }
                if (emptyPlots.isEmpty()) break
                plantAttempts++

                // Open Seed Drawer by tapping the first empty brown soil plot (NEVER a growing plot!)
                if (!vision.isFarmPlantMode(img)) {
                    val (openedP, pBmp) = ctx.tapAndWaitChange(
                        img,
                        emptyPlots.first(),
                        timeoutMs = 1600L,
                        settleMs = 350L,
                        predicate = { vision.isFarmPlantMode(it) },
                    )
                    img.recycle()
                    img = pBmp
                    if (!openedP && !vision.isFarmPlantMode(img)) {
                        BotLogger.log("[Nông Trại] Không mở được khay hạt cho ${emptyPlots.size} ô trống.")
                        break
                    }
                }

                val availableSeeds = vision.getAvailableSeedSlots(img)
                val chosenSeed = if (settings.farmPreferredSeedSlot in availableSeeds) {
                    settings.farmPreferredSeedSlot
                } else {
                    availableSeeds.firstOrNull()
                }
                if (chosenSeed == null) {
                    BotLogger.log("[Nông Trại] Còn ${emptyPlots.size} ô đất trống nhưng hết hạt giống!")
                    break
                }

                val seedPt = vision.farmSeedCenterRef(chosenSeed)
                val targetPlot = emptyPlots.first()
                ctx.onStatus("🌾 Kéo hạt Ô ${chosenSeed + 1} gieo ${emptyPlots.size} ô trống...")

                // Deliberate drag from chosen seed sack across empty plots + small end wiggle!
                val path = ArrayList<PointInt>(emptyPlots.size + 3)
                path.add(seedPt)
                path.add(targetPlot)
                for (extra in emptyPlots.drop(1)) {
                    path.add(extra)
                }
                val lastPt = path.last()
                path.add(PointInt(lastPt.x - 20, lastPt.y + 15))
                path.add(PointInt(lastPt.x + 16, lastPt.y - 12))

                ctx.dragRefPoints(img, path, durationMs = (1050L + emptyPlots.size * 180L).coerceAtMost(1900L))
                delay(600L)
                ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                    img.recycle()
                    img = fresh
                }

                val emptyAfter = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.EMPTY_SOIL }
                val delta = (emptyPlots.size - emptyAfter).coerceAtLeast(0)
                if (delta > 0) {
                    plantedNow += delta
                    BotLogger.log("[Nông Trại] Đã kéo hạt Ô ${chosenSeed + 1} gieo +$delta ô (còn $emptyAfter ô trống)!")
                } else {
                    // Fallback: single-plot drag directly onto targetPlot
                    ctx.dragRefPoints(
                        img,
                        listOf(seedPt, targetPlot, PointInt(targetPlot.x + 20, targetPlot.y - 15)),
                        durationMs = 1050L,
                    )
                    delay(550L)
                    ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                        img.recycle()
                        img = fresh
                    }
                    val emptyRetry = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.EMPTY_SOIL }
                    val retryDelta = (emptyPlots.size - emptyRetry).coerceAtLeast(0)
                    plantedNow += retryDelta
                    if (retryDelta == 0) break
                }
            }

            // Final accurate count of active unlocked plots
            val finalGrowing = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.GROWING }
            val finalEmpty = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.EMPTY_SOIL }
            val finalRipe = plots.count { vision.classifyFarmPlot(img, it) == FarmPlotState.RIPE }
            val activeTotal = (finalGrowing + finalEmpty + finalRipe).coerceAtLeast(maxOf(finalGrowing, plantedNow, harvestedNow))

            val summary = buildString {
                append("$finalGrowing/$activeTotal đang trồng")
                if (harvestedNow > 0) append(" • 🌾+$harvestedNow thu")
                if (plantedNow > 0) append(" • 🌱+$plantedNow gieo")
            }
            BotLogger.log("[Nông Trại] Tổng kết: $summary.")
            BotTelemetry.update { st ->
                st.copy(
                    totalPlanted = st.totalPlanted + plantedNow,
                    farm = FarmSnapshot(
                        plotsTotal = activeTotal,
                        plotsGrowing = finalGrowing,
                        plotsEmpty = finalEmpty,
                        plantedTotal = st.farm.plantedTotal + plantedNow,
                        harvestedTotal = st.farm.harvestedTotal + harvestedNow,
                        lastSummary = summary,
                    ),
                )
            }

            if (!startedInFarm && vision.isFarmScreen(img)) {
                img = ctx.ensureOnMainBase(img)
            }
            return plantedNow + harvestedNow
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }
}

/**
 * Module 3: ⚓ Cảng Thương Mại (Trade Port Auto-Deliver)
 */
class TradePortModule : AutomationModule {
    override val id: String = "trade_port"
    override val displayName: String = "⚓ Cảng Thương Mại"
    override fun isEnabled(settings: BotSettings): Boolean = settings.enableTradePortModule

    override suspend fun run(ctx: ModuleContext): Int {
        val vision = ctx.vision
        var img = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình.")
        var delivered = 0

        try {
            img = ctx.ensureOnMainBase(img)
            if (!vision.isMainBaseScreen(img)) return 0
            if (!vision.hasTradePortReadyBadge(img)) {
                return 0
            }

            ctx.onStatus("⚓ Kiểm tra Cảng Thương Mại...")
            val (opened, modal) = ctx.tapAndWaitChange(
                img,
                FactoryVision.SHORTCUT_TRADE_BTN,
                timeoutMs = 1600L,
                settleMs = 280L,
                allowLeftShortcuts = true,
                predicate = { vision.isTradePortScreen(it) },
            )
            img.recycle()
            img = modal
            if (!opened || !vision.isTradePortScreen(img)) return 0

            for (btn in FactoryVision.TRADE_DELIVER_BTNS) {
                if (!vision.isTradePortScreen(img)) break
                if (vision.isBlueDeliverButton(img, btn)) {
                    ctx.tapRef(img, btn, allowLeftShortcuts = true)
                    delivered++
                    delay(450L)
                    ctx.frameSource.getLatestFrameCopy()?.let { f ->
                        img.recycle()
                        img = f
                    }
                }
            }

            if (delivered > 0) {
                BotTelemetry.update { it.copy(totalDelivered = it.totalDelivered + delivered) }
                BotLogger.log("[Cảng Thương Mại] Đã bấm Giao Tất Cả ($delivered chuyến).")
            }

            if (vision.isTradePortScreen(img)) {
                val (_, closed) = ctx.tapAndWaitChange(
                    img,
                    FactoryVision.TRADE_CLOSE_BTN,
                    timeoutMs = 1500L,
                    settleMs = 250L,
                    predicate = { !vision.isTradePortScreen(it) },
                )
                img.recycle()
                img = closed
            }
            return delivered
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }
}

/**
 * Module 4: 🤿 Auto Trục Vớt (Xưởng Đóng Tàu Lặn)
 * - Deterministic navigation: Hub Anchor -> 2× straight-right horizontal pans -> taps
 *   Xưởng Đóng Tàu Lặn #1 (560, 1280) / #2 (760, 1420) -> taps circular 'Trục Vớt' button.
 * - Also works immediately if user is already inside 'Trục Vớt' screen!
 * - Overlay-proof screen detection works even when FloatingOverlay sits at top of screen.
 * - Uses in-game 'Tự Động' if unlocked (blue gear), else actively steers diver down & LEFT
 *   into submerged building rooms + toward detected underwater loot/chests!
 * - Taps green 'Trở Về' button at 00:00:00 and dismisses 'Chúc Mừng Nhận'.
 */
class SalvageModule : AutomationModule {
    override val id: String = "salvage"
    override val displayName: String = "🤿 Trục Vớt"
    override fun isEnabled(settings: BotSettings): Boolean = settings.enableSalvageModule

    override suspend fun run(ctx: ModuleContext): Int {
        val vision = ctx.vision
        BotTelemetry.update { it.copy(activeTaskTag = "salvage") }
        ctx.onStatus("🤿 Đang tới Xưởng Đóng Tàu Lặn...")

        var img = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình.")

        try {
            if (!vision.isSalvageScreen(img)) {
                // First check if user already has a 'Trục Vớt' popup open on screen!
                val prePopup = vision.findCircularActionButton(img)
                if (prePopup != null && vision.isMainBaseScreen(img)) {
                    val (entered, nextBmp) = ctx.tapAndWaitChange(
                        img,
                        prePopup,
                        timeoutMs = 2200L,
                        settleMs = 700L,
                        allowLeftShortcuts = true,
                        predicate = { vision.isSalvageScreen(it) },
                    )
                    img.recycle()
                    img = nextBmp
                    if (!entered && !vision.isMainBaseScreen(img)) {
                        img = ctx.ensureOnMainBase(img)
                    }
                }
            }

            if (!vision.isSalvageScreen(img)) {
                img = ctx.panToSubmarineWorkshop(img)
                if (!vision.isMainBaseScreen(img)) {
                    BotLogger.log("[Trục Vớt] Không về được Căn Cứ chính — bỏ qua lượt này.")
                    return 0
                }

                // Verified positions after 3× zero-inertia horizontal pans from Hub Anchor (slow_pan3.png):
                // Platform #1 = (690, 1290), Platform #2 = (840, 1420), fallback = (600, 1240)
                val subCandidates = listOf(
                    PointInt(690, 1290),
                    PointInt(840, 1420),
                    PointInt(600, 1240),
                )
                for (cand in subCandidates) {
                    if (vision.isSalvageScreen(img)) break
                    ctx.tapRef(img, cand, allowLeftShortcuts = true)
                    delay(800L)
                    ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                        img.recycle()
                        img = fresh
                    }
                    val actionBtn = vision.findCircularActionButton(img)
                    if (actionBtn != null) {
                        val (entered, nextBmp) = ctx.tapAndWaitChange(
                            img,
                            actionBtn,
                            timeoutMs = 2400L,
                            settleMs = 700L,
                            allowLeftShortcuts = true,
                            predicate = { vision.isSalvageScreen(it) || vision.isTrashBoatScreen(it) },
                        )
                        img.recycle()
                        img = nextBmp
                        if (entered && vision.isSalvageScreen(img)) break
                        if (vision.isTrashBoatScreen(img)) {
                            img = ctx.ensureOnMainBase(img)
                        }
                    }
                }
            }

            if (!vision.isSalvageScreen(img)) {
                BotLogger.log("[Trục Vớt] Không mở được màn hình lặn — hãy kiểm tra xem Xưởng Đóng Tàu Lặn có đang xây không!")
                BotTelemetry.update { it.copy(salvageSummary = "Chưa mở được xưởng") }
                return 0
            }

            BotLogger.log("[Trục Vớt] Đã vào Xưởng Đóng Tàu Lặn — bắt đầu lặn tự động!")
            val startMs = SystemClock.elapsedRealtime()
            val maxDiveMs = 75_000L

            val builtInAuto = vision.isAutoGearUnlocked(img)
            if (builtInAuto) {
                ctx.onStatus("🤿 Trục Vớt: Bật Tự Động trong game...")
                ctx.tapRef(img, FactoryVision.MINIGAME_AUTO_BTN, allowLeftShortcuts = true)
                delay(500L)
            }

            // Verified underwater room-sweeping pattern (building rooms sit on the LEFT wall;
            // diver spawns top-right -> dive DOWN -> enter LEFT into room -> exit RIGHT-DOWN -> repeat!)
            val diveScript = listOf(
                Triple(PointInt(540, 1150), PointInt(540, 1680), 1700L), // 0: Dive straight down to Floor 1 opening
                Triple(PointInt(640, 1250), PointInt(180, 1250), 1750L), // 1: Swim LEFT into Floor 1 room
                Triple(PointInt(640, 1250), PointInt(200, 1480), 1400L), // 2: Sweep lower Floor 1
                Triple(PointInt(420, 1180), PointInt(820, 1520), 1500L), // 3: Exit right-down toward Floor 2
                Triple(PointInt(540, 1150), PointInt(540, 1680), 1500L), // 4: Descend deeper to Floor 2 opening
                Triple(PointInt(640, 1250), PointInt(180, 1280), 1750L), // 5: Swim LEFT into Floor 2 room
                Triple(PointInt(420, 1180), PointInt(820, 1540), 1500L), // 6: Exit right-down toward Floor 3
                Triple(PointInt(640, 1250), PointInt(200, 1380), 1700L), // 7: Swim LEFT into Floor 3 room
            )
            var stepIdx = 0
            var lostScreenStreak = 0

            while (SystemClock.elapsedRealtime() - startMs < maxDiveMs) {
                ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                    img.recycle()
                    img = fresh
                }
                if (!vision.isSalvageScreen(img)) {
                    lostScreenStreak++
                    if (lostScreenStreak >= 2) break
                    delay(600L)
                    continue
                }
                lostScreenStreak = 0

                if (vision.isSalvageReturnButtonVisible(img)) {
                    ctx.onStatus("🤿 Hết Oxy — bấm Trở Về nhận đồ...")
                    val (_, afterReturn) = ctx.tapAndWaitChange(
                        img,
                        FactoryVision.MINIGAME_END_BTN,
                        timeoutMs = 2400L,
                        settleMs = 700L,
                        allowLeftShortcuts = true,
                        predicate = { !vision.isSalvageScreen(it) },
                    )
                    img.recycle()
                    img = afterReturn
                    break
                }

                val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000L).toInt()
                if (builtInAuto) {
                    ctx.onStatus("🤿 Trục Vớt (Tự Động) • ${elapsedSec}s")
                    delay(1200L)
                } else {
                    // After initial descent (stepIdx >= 2), interleave vision-guided loot steering!
                    val lootPt = if (stepIdx >= 2 && stepIdx % 3 == 2) vision.findSalvageTargetPoint(img) else null
                    if (lootPt != null) {
                        val joyC = PointInt(540, 1250)
                        val dx = (lootPt.x - 540).toDouble()
                        val dy = (lootPt.y - 1100).toDouble()
                        val len = hypot(dx, dy).coerceAtLeast(1.0)
                        val scale = 340.0 / len
                        val target = PointInt(
                            (joyC.x + dx * scale).roundToInt().coerceIn(180, 900),
                            (joyC.y + dy * scale).roundToInt().coerceIn(850, 1680),
                        )
                        ctx.onStatus("🤿 Lặn tìm đồ (${elapsedSec}s)...")
                        ctx.dragRefPoints(img, listOf(joyC, target), durationMs = 1250L)
                    } else {
                        val (fromPt, toPt, durMs) = diveScript[stepIdx % diveScript.size]
                        ctx.onStatus("🤿 Đang lặn trục vớt (${elapsedSec}s)...")
                        ctx.dragRefPoints(img, listOf(fromPt, toPt), durationMs = durMs)
                    }
                    stepIdx++
                    delay(120L)
                }
            }

            if (vision.isSalvageScreen(img)) {
                img = ctx.ensureOnMainBase(img)
            }
            img = ctx.dismissRewardIfShowing(img)

            val durSec = ((SystemClock.elapsedRealtime() - startMs) / 1000L).toInt()
            BotTelemetry.update { st ->
                st.copy(
                    totalSalvages = st.totalSalvages + 1,
                    salvageSummary = "Hoàn thành ${st.totalSalvages + 1} chuyến (${durSec}s)",
                )
            }
            BotLogger.log("[Trục Vớt] Hoàn thành 1 chuyến lặn Xưởng Đóng Tàu Lặn (${durSec}s)!")
            return 1
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }
}

/**
 * Module 5: 🧹 Auto Nhặt Rác (Tàu Nhặt Rác + Rác Nổi Xung Quanh Công Trình)
 * - Deterministic navigation to 'Tàu Nhặt Rác': Hub Anchor -> 2× right pans + 1× half-right pan
 *   -> taps raft #1 (300, 1340) / #2 (480, 1250) -> taps circular 'Nhặt Rác' button.
 * - Activates FREE built-in 'Tự Động' (958, 2135), handles 'Kết Thúc (Phát Hiện Cá Mập)' and
 *   'Chúc Mừng Nhận' automatically.
 * - Ocean Sweep: scans floating debris & buoys around buildings (upper-right Dock & left ocean)
 *   using concentric 2-ring ocean isolation, taps clusters & dispatches salvage buoys.
 */
class TrashCollectModule : AutomationModule {
    override val id: String = "trash"
    override val displayName: String = "🧹 Nhặt Rác"
    override fun isEnabled(settings: BotSettings): Boolean = settings.enableTrashModule

    override suspend fun run(ctx: ModuleContext): Int {
        val settings = ctx.settings
        val mode = settings.trashCollectMode
        BotTelemetry.update { it.copy(activeTaskTag = "trash") }

        var actions = 0
        var boatRuns = 0
        var oceanHits = 0

        if (mode == TrashCollectMode.BOTH || mode == TrashCollectMode.BOAT_ONLY) {
            boatRuns = runTrashBoat(ctx)
            actions += boatRuns
        }
        if (mode == TrashCollectMode.BOTH || mode == TrashCollectMode.OCEAN_ONLY) {
            oceanHits = runOceanDebrisSweep(ctx)
            actions += oceanHits
        }

        val summary = buildString {
            if (boatRuns > 0) append("🚤 Tàu rác +$boatRuns")
            if (oceanHits > 0) {
                if (isNotEmpty()) append(" • ")
                append("🌊 Quanh đảo +$oceanHits")
            }
            if (isEmpty()) append("Đã quét (${mode.shortLabel})")
        }
        BotTelemetry.update { st ->
            st.copy(
                totalTrashCollected = st.totalTrashCollected + actions,
                trashSummary = summary,
            )
        }
        return actions
    }

    private suspend fun runTrashBoat(ctx: ModuleContext): Int {
        val vision = ctx.vision
        val settings = ctx.settings
        ctx.onStatus("🧹 Đang tới bến Tàu Nhặt Rác...")

        var img = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình.")

        try {
            if (!vision.isTrashBoatScreen(img)) {
                // If user already tapped Tàu Nhặt Rác popup, enter right away
                val prePopup = vision.findCircularActionButton(img)
                if (prePopup != null && vision.isMainBaseScreen(img)) {
                    val (entered, nextBmp) = ctx.tapAndWaitChange(
                        img,
                        prePopup,
                        timeoutMs = 2200L,
                        settleMs = 700L,
                        allowLeftShortcuts = true,
                        predicate = { vision.isTrashBoatScreen(it) },
                    )
                    img.recycle()
                    img = nextBmp
                    if (!entered && !vision.isMainBaseScreen(img)) {
                        img = ctx.ensureOnMainBase(img)
                    }
                }
            }

            if (!vision.isTrashBoatScreen(img)) {
                // Check if yellow dock is already visible on current screen; else navigate deterministically from Hub!
                if (!vision.isMainBaseScreen(img) || vision.findYellowTrashDockAnchor(img) == null) {
                    img = ctx.panToTrashBoatDock(img)
                }
                if (!vision.isMainBaseScreen(img)) {
                    BotLogger.log("[Tàu Nhặt Rác] Không về được Căn Cứ chính — bỏ qua lượt này.")
                    return 0
                }

                val dockAnchor = vision.findYellowTrashDockAnchor(img)
                // Combine verified deterministic coordinates (slow_pan4.png -> slow_pan4_tap_boat.png)
                // + landmark-relative coordinate if dockAnchor is visible
                val boatCandidates = ArrayList<PointInt>(4)
                boatCandidates.add(PointInt(560, 1320))
                boatCandidates.add(PointInt(730, 1210))
                if (dockAnchor != null) {
                    boatCandidates.add(
                        PointInt((dockAnchor.x - 10).coerceIn(180, 900), (dockAnchor.y + 120).coerceIn(450, 1650)),
                    )
                }
                boatCandidates.add(PointInt(450, 1280))

                for (cand in boatCandidates) {
                    if (vision.isTrashBoatScreen(img)) break
                    ctx.tapRef(img, cand, allowLeftShortcuts = true)
                    delay(800L)
                    ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                        img.recycle()
                        img = fresh
                    }
                    val actionBtn = vision.findCircularActionButton(img)
                    if (actionBtn != null) {
                        val (entered, nextBmp) = ctx.tapAndWaitChange(
                            img,
                            actionBtn,
                            timeoutMs = 2400L,
                            settleMs = 700L,
                            allowLeftShortcuts = true,
                            predicate = { vision.isTrashBoatScreen(it) || vision.isSalvageScreen(it) },
                        )
                        img.recycle()
                        img = nextBmp
                        if (entered && vision.isTrashBoatScreen(img)) break
                        if (vision.isSalvageScreen(img)) {
                            img = ctx.ensureOnMainBase(img)
                        }
                    }
                }
            }

            if (!vision.isTrashBoatScreen(img)) {
                BotLogger.log("[Tàu Nhặt Rác] Không mở được màn hình Tàu Nhặt Rác.")
                return 0
            }

            if (vision.isTrashBoatSharkEndVisible(img)) {
                ctx.onStatus("🧹 Phát hiện cá mập — bấm Kết Thúc...")
                val (_, next) = ctx.tapAndWaitChange(
                    img,
                    FactoryVision.MINIGAME_END_BTN,
                    timeoutMs = 2200L,
                    settleMs = 600L,
                    allowLeftShortcuts = true,
                    predicate = { !vision.isTrashBoatScreen(it) },
                )
                img.recycle()
                img = ctx.dismissRewardIfShowing(next)
                BotLogger.log("[Tàu Nhặt Rác] Đã bấm Kết Thúc (Cá Mập) và nhận đồ.")
                return 1
            }

            // Activate FREE in-game 'Tự Động' steering!
            if (vision.isAutoGearUnlocked(img)) {
                ctx.onStatus("🧹 Tàu Nhặt Rác: Bật Tự Động...")
                ctx.tapRef(img, FactoryVision.MINIGAME_AUTO_BTN, allowLeftShortcuts = true)
                delay(450L)
            } else {
                ctx.dragRefPoints(img, listOf(PointInt(540, 1400), PointInt(760, 1260)), durationMs = 1200L)
            }

            val durationMs = settings.trashBoatDurationSec.coerceIn(15, 180) * 1000L
            val startMs = SystemClock.elapsedRealtime()
            var sharkEnded = false
            var lostStreak = 0

            while (SystemClock.elapsedRealtime() - startMs < durationMs) {
                delay(1200L)
                ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                    img.recycle()
                    img = fresh
                }
                if (!vision.isTrashBoatScreen(img)) {
                    lostStreak++
                    if (lostStreak >= 2) break
                    continue
                }
                lostStreak = 0

                if (vision.isTrashBoatSharkEndVisible(img)) {
                    ctx.onStatus("🧹 Phát hiện Cá Mập — bấm Kết Thúc...")
                    val (_, afterEnd) = ctx.tapAndWaitChange(
                        img,
                        FactoryVision.MINIGAME_END_BTN,
                        timeoutMs = 2200L,
                        settleMs = 600L,
                        allowLeftShortcuts = true,
                        predicate = { !vision.isTrashBoatScreen(it) },
                    )
                    img.recycle()
                    img = afterEnd
                    sharkEnded = true
                    break
                }

                val remSec = ((durationMs - (SystemClock.elapsedRealtime() - startMs)) / 1000L).coerceAtLeast(0L)
                ctx.onStatus("🧹 Tàu Nhặt Rác (Tự Động) • còn ${remSec}s")
            }

            if (vision.isTrashBoatScreen(img)) {
                val (_, afterBack) = ctx.tapAndWaitChange(
                    img,
                    FactoryVision.BACK_BTN,
                    timeoutMs = 2200L,
                    settleMs = 700L,
                    predicate = { !vision.isTrashBoatScreen(it) },
                )
                img.recycle()
                img = afterBack
            }
            img = ctx.dismissRewardIfShowing(img)

            val ranSec = ((SystemClock.elapsedRealtime() - startMs) / 1000L).toInt()
            BotLogger.log(
                if (sharkEnded) "[Tàu Nhặt Rác] Cá mập xuất hiện sau ${ranSec}s — đã Kết Thúc & nhận đồ!"
                else "[Tàu Nhặt Rác] Đã chạy Tự Động ${ranSec}s và thu gom tài nguyên!",
            )
            return 1
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }

    private suspend fun runOceanDebrisSweep(ctx: ModuleContext): Int {
        val vision = ctx.vision
        ctx.onStatus("🌊 Quét rác nổi xung quanh công trình...")

        var img = ctx.frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình.")
        var collected = 0

        try {
            img = ctx.ensureOnMainBase(img)
            if (!vision.isMainBaseScreen(img)) return 0

            // Zone 1: Current view (right above Dock if coming from Trash Boat!)
            val (hits1, next1) = tapFloatingTrashInView(ctx, img, "Bến tàu")
            collected += hits1
            img = next1

            // Zone 2: Anchor Hub -> zero-inertia pan left to open ocean edge (high trash + buoy spawn zone!)
            img = ctx.anchorCameraToHub(img)
            if (vision.isMainBaseScreen(img)) {
                img = ctx.panZeroInertia(img, PointInt(240, 1100), PointInt(860, 1100), durationMs = 850L)
                val (hits2, next2) = tapFloatingTrashInView(ctx, img, "Biển phía trái")
                collected += hits2
                img = next2
            }

            if (collected > 0) {
                BotLogger.log("[Rác Quanh Đảo] Đã chạm thu gom $collected cụm rác / phao nổi!")
            } else {
                BotLogger.log("[Rác Quanh Đảo] Không thấy rác nổi mới xung quanh công trình.")
            }
            return collected
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }

    private suspend fun tapFloatingTrashInView(
        ctx: ModuleContext,
        startBmp: Bitmap,
        zoneName: String,
    ): Pair<Int, Bitmap> {
        val vision = ctx.vision
        var img = startBmp
        if (!vision.isMainBaseScreen(img)) return 0 to img

        val targets = vision.findFloatingOceanTrashPoints(img, maxPoints = 4)
        var hits = 0
        for (pt in targets) {
            if (!vision.isMainBaseScreen(img)) {
                img = ctx.ensureOnMainBase(img)
                if (!vision.isMainBaseScreen(img)) break
            }
            ctx.onStatus("🌊 Nhặt rác ($zoneName): (${pt.x}, ${pt.y})")
            ctx.tapRef(img, pt, allowLeftShortcuts = true)
            delay(500L)
            ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                img.recycle()
                img = fresh
            }
            val buoyBtn = vision.findCircularActionButton(img)
            if (buoyBtn != null) {
                ctx.tapRef(img, buoyBtn, allowLeftShortcuts = true)
                delay(450L)
                ctx.frameSource.getLatestFrameCopy()?.let { fresh ->
                    img.recycle()
                    img = fresh
                }
            }
            if (!vision.isMainBaseScreen(img)) {
                img = ctx.ensureOnMainBase(img)
            } else {
                hits++
            }
        }
        return hits to img
    }
}
