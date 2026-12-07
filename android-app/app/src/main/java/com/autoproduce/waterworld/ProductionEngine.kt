package com.autoproduce.waterworld

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

interface FrameSource {
    val frameSeq: Long
    fun getLatestFrameCopy(): Bitmap?
    suspend fun waitUntil(
        timeoutMs: Long,
        minSeq: Long,
        predicate: (Bitmap) -> Boolean,
    ): Pair<Boolean, Bitmap?>
}

/**
 * Modular Automation Engine coordinating:
 *  1. Auto Sản Xuất: FactoryProductionModule (11+ dynamic auto-discovered factories) + FarmModule + optional TradePortModule
 *  2. Auto Trục Vớt: SalvageModule (Xưởng Đóng Tàu Lặn)
 *  3. Auto Nhặt Rác: TrashCollectModule (Tàu Nhặt Rác + Rác nổi xung quanh công trình)
 */
class ProductionEngine(
    private val frameSource: FrameSource,
    private val vision: FactoryVision,
    private val settingsProvider: () -> BotSettings,
    private val onStatus: (String) -> Unit,
) {
    private val mergeModule = MergeModule()
    private val farmModule = FarmModule()
    private val tradePortModule = TradePortModule()
    private val salvageModule = SalvageModule()
    private val trashCollectModule = TrashCollectModule()

    private suspend fun collectTrayIfReady(
        ctx: ModuleContext,
        bmp: Bitmap,
        factoryName: String,
    ): Pair<Boolean, Bitmap> {
        if (!ctx.settings.autoCollect || !vision.hasCollectibleItems(bmp)) return false to bmp
        val (_, fresh) = ctx.tapAndWaitChange(
            currentBmp = bmp,
            refPoint = FactoryVision.COLLECT_TRAY_BTN,
            timeoutMs = ctx.settings.tapWaitTimeoutMs,
            settleMs = 220L,
            predicate = { !vision.hasCollectibleItems(it) },
        )
        bmp.recycle()
        BotTelemetry.update { it.copy(totalCollected = it.totalCollected + 1) }
        BotLogger.log("  [Thu hoạch] Đã nhận khay tại $factoryName")
        return true to fresh
    }

    private suspend fun selectRecipeSlot(
        ctx: ModuleContext,
        currentBmp: Bitmap,
        slotIdx: Int,
        currentSelected: Int,
    ): Bitmap {
        if (slotIdx == currentSelected) return currentBmp
        val prevDetail = vision.getDetailPixels(currentBmp)
        val (_, fresh) = ctx.tapAndWaitChange(
            currentBmp = currentBmp,
            refPoint = vision.recipeSlotCenterRef(slotIdx),
            timeoutMs = ctx.settings.tapWaitTimeoutMs,
            settleMs = 60L,
            predicate = { vision.meanPixelDiff(prevDetail, vision.getDetailPixels(it)) > 5.0 },
        )
        currentBmp.recycle()
        return fresh
    }

    private suspend fun switchNextFactory(
        ctx: ModuleContext,
        currentBmp: Bitmap,
        currentTitle: IntArray,
    ): Bitmap {
        val (_, fresh) = ctx.tapAndWaitChange(
            currentBmp = currentBmp,
            refPoint = FactoryVision.NEXT_FACTORY_BTN,
            timeoutMs = ctx.settings.switchWaitTimeoutMs,
            settleMs = 95L,
            predicate = {
                vision.meanPixelDiff(currentTitle, vision.getTitlePixels(it)) >
                    FactoryVision.TITLE_CHANGED_DIFF_THRESHOLD
            },
        )
        currentBmp.recycle()
        return fresh
    }

    private fun pickNextRecipe(
        recipes: List<RecipeInfo>,
        virtualStock: Map<Int, Int>,
        targetStock: Int,
        preferredSlot: Int,
    ): RecipeInfo? {
        val eligible = recipes.filter { r ->
            !r.missingMaterials &&
                r.stock != null &&
                r.cap != null &&
                (virtualStock[r.slotIdx] ?: targetStock) < minOf(targetStock, r.cap)
        }
        if (eligible.isEmpty()) return null
        if (preferredSlot >= 0) {
            eligible.firstOrNull { it.slotIdx == preferredSlot }?.let { return it }
        }
        return eligible.minWithOrNull(compareBy({ virtualStock[it.slotIdx] ?: Int.MAX_VALUE }, { it.slotIdx }))
    }

    private fun shortenName(name: String): String = name
        .replace("Xây Dựng Nhà Máy ", "")
        .replace("Nhà Máy ", "")
        .replace("Xưởng ", "")

    private suspend fun openFactoryFromBase(ctx: ModuleContext, startBmp: Bitmap): Bitmap {
        var img = startBmp
        if (vision.isFactoryScreen(img)) return img

        img = ctx.anchorCameraToHub(img)
        if (!vision.isMainBaseScreen(img)) {
            throw IllegalStateException("Hãy ở màn hình chính Căn Cứ hoặc mở sẵn 1 nhà máy/Nông Trại!")
        }
        // Tap Metal Factory at deterministic anchored position (780, 1550);
        // retry once (in case 1st tap collected bubble) and fallback to Nhà Bếp Nông Sản (680, 1920).
        for (factoryPt in listOf(
            FactoryVision.BASE_METAL_FACTORY_PT,
            FactoryVision.BASE_METAL_FACTORY_PT,
            PointInt(680, 1920),
        )) {
            if (vision.isFactoryScreen(img)) break
            val (opened, fac) = ctx.tapAndWaitChange(
                img,
                factoryPt,
                timeoutMs = 1600L,
                settleMs = 280L,
                predicate = { vision.isFactoryScreen(it) },
            )
            img.recycle()
            img = fac
            if (opened && vision.isFactoryScreen(img)) break
        }
        if (!vision.isFactoryScreen(img)) {
            throw IllegalStateException("Không mở được xưởng tự động — hãy bấm vào 1 nhà máy bất kỳ!")
        }
        return img
    }

    private suspend fun runFactoryModule(ctx: ModuleContext): Pair<Int, Int> {
        val settings = ctx.settings
        var img = frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình màn hình.")

        try {
            if (!vision.isFactoryScreen(img)) {
                onStatus("🏭 Đang mở Nhà Máy...")
                img = openFactoryFromBase(ctx, img)
            }

            val firstTitle = vision.getTitlePixels(img)
            var visited = 0
            var totalQueued = 0

            for (idx in 0 until settings.maxFactoriesPerCycle) {
                if (idx > 0) {
                    val curTitle = vision.getTitlePixels(img)
                    if (vision.titlesAreSame(firstTitle, curTitle)) break
                }

                val name = vision.identifyOrDiscoverFactory(img, allowDiscover = true)
                val shortName = shortenName(name)
                val rule = settings.ruleFor(name)
                val effectiveTarget = minOf(
                    if (rule.customTargetStock in 1..50) rule.customTargetStock else settings.targetStock,
                    settings.maxStockCap,
                )

                onStatus("🏭 [${idx + 1}] $shortName...")

                val (collectedInit, afterCollect) = collectTrayIfReady(ctx, img, name)
                img = afterCollect
                var collectedAny = collectedInit

                val queueBefore = vision.getQueueStatus(img)
                val unlocked = vision.getUnlockedRecipes(img)
                var queuedHere = 0
                var skipReason = ""
                var recipes: List<RecipeInfo> = emptyList()
                var statusLevel = StatusLevel.FULL

                if (!rule.enabled) {
                    skipReason = "đã tắt"
                    statusLevel = StatusLevel.DISABLED
                } else if (unlocked.isEmpty()) {
                    skipReason = "chưa mở"
                    statusLevel = StatusLevel.IDLE
                } else if (queueBefore.empty == 0) {
                    val (st, cap) = vision.readSelectedStock(img)
                    val miss = vision.hasRedMissingMaterial(img)
                    val selSlot = vision.getSelectedRecipeSlot(img, unlocked)
                    recipes = listOf(RecipeInfo(selSlot, st, cap, miss))
                    skipReason = "đầy 6/6"
                    statusLevel = StatusLevel.FULL
                } else {
                    var selectedSlot = vision.getSelectedRecipeSlot(img, unlocked)
                    val ordered = listOf(selectedSlot) + unlocked.filter { it != selectedSlot }
                    val bySlot = LinkedHashMap<Int, RecipeInfo>()

                    for (slot in ordered) {
                        if (slot != selectedSlot) {
                            img = selectRecipeSlot(ctx, img, slot, selectedSlot)
                            selectedSlot = slot
                        }
                        if (!vision.isFactoryScreen(img)) {
                            throw IllegalStateException("Thoát giao diện xưởng khi quét công thức!")
                        }
                        val (st, cap) = vision.readSelectedStock(img)
                        val missing = vision.hasRedMissingMaterial(img)
                        bySlot[slot] = RecipeInfo(slot, st, cap, missing)
                    }
                    recipes = unlocked.mapNotNull { bySlot[it] }
                    val virtualStock = recipes.associate {
                        it.slotIdx to (it.stock ?: settings.maxStockCap)
                    }.toMutableMap()

                    var emptyRemaining = queueBefore.empty
                    var instantSinceCollect = 0
                    var fastSettleRechecks = 0

                    while (queuedHere < settings.maxCraftsPerVisit) {
                        if (emptyRemaining <= 0) {
                            if (settings.fillFastItems && queuedHere > 0 && fastSettleRechecks < 6) {
                                fastSettleRechecks++
                                delay(360L)
                                frameSource.getLatestFrameCopy()?.let { fresh ->
                                    img.recycle()
                                    img = fresh
                                }
                                if (!vision.isFactoryScreen(img)) {
                                    var settledOk = false
                                    repeat(4) {
                                        delay(150L)
                                        val retry = frameSource.getLatestFrameCopy()
                                        if (retry != null) {
                                            img.recycle()
                                            img = retry
                                            if (vision.isFactoryScreen(img)) {
                                                settledOk = true
                                                return@repeat
                                            }
                                        }
                                    }
                                    if (!settledOk) {
                                        throw IllegalStateException("Màn hình lạ khi kiểm tra ô nhanh!")
                                    }
                                }
                                if (vision.hasCollectibleItems(img)) {
                                    val (cFast, afterFast) = collectTrayIfReady(ctx, img, name)
                                    img = afterFast
                                    collectedAny = collectedAny || cFast
                                }
                                val recheckQ = vision.getQueueStatus(img)
                                if (recheckQ.empty > 0) {
                                    emptyRemaining = recheckQ.empty
                                    val (stNow, _) = vision.readSelectedStock(img)
                                    if (stNow != null) {
                                        recipes.firstOrNull { it.slotIdx == selectedSlot }?.let { r ->
                                            r.stock = stNow
                                            virtualStock[r.slotIdx] = stNow
                                        }
                                    }
                                    continue
                                }
                            }
                            break
                        }

                        val chosen = pickNextRecipe(recipes, virtualStock, effectiveTarget, rule.preferredSlot)
                        if (chosen == null) {
                            if (queuedHere == 0) {
                                if (recipes.all { it.missingMaterials }) {
                                    skipReason = "thiếu NL [ĐỎ]"
                                    statusLevel = StatusLevel.BLOCKED
                                } else {
                                    skipReason = "đạt kho $effectiveTarget"
                                    statusLevel = StatusLevel.FULL
                                }
                            }
                            break
                        }

                        if (chosen.slotIdx != selectedSlot) {
                            img = selectRecipeSlot(ctx, img, chosen.slotIdx, selectedSlot)
                            selectedSlot = chosen.slotIdx
                        }

                        // === STRICT MULTI-LAYER ZERO-DIAMOND / ZERO-SPEEDUP GUARDS ===
                        if (!vision.isFactoryScreen(img)) {
                            throw IllegalStateException("Phát hiện màn hình lạ trước khi bấm Sản Xuất!")
                        }
                        if (!vision.isProduceButtonSafeBlue(img)) {
                            throw IllegalStateException("Nút Sản Xuất đổi màu bất thường — dừng bảo vệ Kim Cương!")
                        }
                        if (vision.hasRedMissingMaterial(img)) {
                            chosen.missingMaterials = true
                            continue
                        }

                        val (stockBefore, capBefore) = vision.readSelectedStock(img)
                        if (stockBefore == null || capBefore == null) {
                            chosen.missingMaterials = true
                            continue
                        }
                        if (stockBefore >= minOf(effectiveTarget, capBefore)) {
                            chosen.stock = stockBefore
                            virtualStock[chosen.slotIdx] = stockBefore
                            continue
                        }

                        val qBefore = vision.getQueueStatus(img)
                        if (qBefore.empty == 0) {
                            emptyRemaining = 0
                            continue
                        }
                        val hadTrayBefore = vision.hasCollectibleItems(img)

                        val (_, afterTap) = ctx.tapAndWaitChange(
                            currentBmp = img,
                            refPoint = FactoryVision.PRODUCE_BTN,
                            timeoutMs = settings.tapWaitTimeoutMs,
                            settleMs = 105L,
                            predicate = { im ->
                                if (vision.getQueueStatus(im).occupied > qBefore.occupied) return@tapAndWaitChange true
                                val (stNow, _) = vision.readSelectedStock(im)
                                if (stNow != null && stNow > stockBefore) return@tapAndWaitChange true
                                !hadTrayBefore && vision.hasCollectibleItems(im)
                            },
                        )
                        img.recycle()
                        img = afterTap

                        if (!vision.isFactoryScreen(img)) {
                            var settledOk = false
                            repeat(4) {
                                delay(140L)
                                val retry = frameSource.getLatestFrameCopy()
                                if (retry != null) {
                                    img.recycle()
                                    img = retry
                                    if (vision.isFactoryScreen(img)) {
                                        settledOk = true
                                        return@repeat
                                    }
                                }
                            }
                            if (!settledOk) {
                                throw IllegalStateException("Phát hiện popup lạ sau khi bấm Sản Xuất — dừng bảo vệ Kim Cương!")
                            }
                        }

                        val qAfter = vision.getQueueStatus(img)
                        val (stockAfter, _) = vision.readSelectedStock(img)
                        val queueIncreased = qAfter.occupied > qBefore.occupied
                        val instantCrafted =
                            (stockAfter != null && stockAfter > stockBefore) ||
                                (!hadTrayBefore && vision.hasCollectibleItems(img))

                        if (!queueIncreased && !instantCrafted) {
                            if (settings.autoCollect && vision.hasCollectibleItems(img)) {
                                val (cMid, afterMid) = collectTrayIfReady(ctx, img, name)
                                img = afterMid
                                collectedAny = collectedAny || cMid
                                emptyRemaining = vision.getQueueStatus(img).empty
                                continue
                            }
                            chosen.missingMaterials = true
                            continue
                        }

                        queuedHere++
                        totalQueued++
                        BotTelemetry.update { it.copy(totalCrafted = it.totalCrafted + 1) }

                        if (instantCrafted && !queueIncreased) {
                            if (stockAfter != null) {
                                virtualStock[chosen.slotIdx] = stockAfter
                                chosen.stock = stockAfter
                            } else {
                                virtualStock[chosen.slotIdx] = (virtualStock[chosen.slotIdx] ?: stockBefore) + 1
                            }
                            instantSinceCollect++
                            if (settings.autoCollect && instantSinceCollect >= 5 && vision.hasCollectibleItems(img)) {
                                val (cMid, afterMid) = collectTrayIfReady(ctx, img, name)
                                img = afterMid
                                collectedAny = collectedAny || cMid
                                instantSinceCollect = 0
                            }
                        } else {
                            virtualStock[chosen.slotIdx] = (virtualStock[chosen.slotIdx] ?: stockBefore) + 1
                        }

                        emptyRemaining = vision.getQueueStatus(img).empty
                        onStatus("🏭 [${idx + 1}] $shortName • +$queuedHere SP (${6 - emptyRemaining}/6)")

                        if (vision.hasRedMissingMaterial(img)) {
                            chosen.missingMaterials = true
                        }
                    }

                    if (settings.autoCollect && vision.hasCollectibleItems(img)) {
                        val (cEnd, afterEnd) = collectTrayIfReady(ctx, img, name)
                        img = afterEnd
                        collectedAny = collectedAny || cEnd
                    }
                }

                val finalQueue = vision.getQueueStatus(img)
                if (queuedHere > 0) {
                    statusLevel = if (finalQueue.occupied == 6) StatusLevel.FULL else StatusLevel.ACTIVE
                } else if (statusLevel == StatusLevel.FULL && finalQueue.occupied < 6 && skipReason.isEmpty()) {
                    statusLevel = StatusLevel.IDLE
                }

                val recipesSummary = if (recipes.isNotEmpty()) {
                    recipes.joinToString(" • ") { r ->
                        val stStr = if (r.stock != null && r.cap != null) "${r.stock}/${r.cap}" else "?"
                        "Ô${r.slotIdx + 1}:$stStr" + if (r.missingMaterials) "[ĐỎ]" else ""
                    }
                } else {
                    if (!rule.enabled) "Đã tắt" else "—"
                }

                val stateTag = buildString {
                    if (collectedAny) append("🧺 ")
                    if (queuedHere > 0) append("+$queuedHere SP")
                    else append(skipReason.ifEmpty { if (finalQueue.occupied == 6) "Đầy 6/6" else "${finalQueue.occupied}/6" })
                }

                BotTelemetry.updateFactory(
                    FactorySnapshot(
                        name = name,
                        shortName = shortName,
                        occupied = finalQueue.occupied,
                        recipesSummary = recipesSummary,
                        stateTag = stateTag,
                        statusLevel = statusLevel,
                        queuedDelta = queuedHere,
                        collected = collectedAny,
                    ),
                )

                visited++
                BotLogger.log("[${idx + 1}] $name (${finalQueue.occupied}/6) $recipesSummary -> $stateTag")

                val curTitle = vision.getTitlePixels(img)
                img = switchNextFactory(ctx, img, curTitle)
                if (!vision.isFactoryScreen(img)) {
                    throw IllegalStateException("Màn hình rời khỏi giao diện xưởng khi chuyển nhà máy!")
                }
            }
            return visited to totalQueued
        } finally {
            if (!img.isRecycled) img.recycle()
        }
    }

    suspend fun runSingleCycle(): Int {
        val settings = settingsProvider()
        val anyEnabled = settings.enableMergeModule ||
            settings.enableFactoryModule ||
            settings.enableFarmModule ||
            settings.enableTradePortModule ||
            settings.enableSalvageModule ||
            settings.enableTrashModule
        if (!anyEnabled) {
            throw IllegalStateException("Hãy bật ít nhất 1 chức năng trên thanh nổi (Hợp nhất / Sản xuất / Trục vớt / Nhặt rác)!")
        }

        val startMs = SystemClock.elapsedRealtime()
        val ctx = ModuleContext(frameSource, vision, settings, onStatus)

        val initialBmp = frameSource.getLatestFrameCopy()
            ?: throw IllegalStateException("Chưa nhận được khung hình màn hình.")
        val startedInMerge = mergeModule.isMergeScreen(initialBmp).first
        val startedInFarm = vision.isFarmScreen(initialBmp)
        val startedInFactory = vision.isFactoryScreen(initialBmp)
        val startedOnBase = vision.isMainBaseScreen(initialBmp)
        val startedInSalvage = vision.isSalvageScreen(initialBmp)
        val startedInTrashBoat = vision.isTrashBoatScreen(initialBmp)
        val startedInReward = vision.isRewardPopupScreen(initialBmp)
        initialBmp.recycle()

        if (startedInMerge) {
            if (!mergeModule.isEnabled(settings)) {
                throw IllegalStateException("Đang ở màn hình Hợp Nhất — hãy bật nút 🧩 Hợp nhất trên thanh nổi!")
            }
            val mergeDone = mergeModule.run(ctx)
            val elapsedSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            BotTelemetry.update {
                it.copy(
                    activeTaskTag = "",
                    cyclesCompleted = it.cyclesCompleted + 1,
                    lastCycleSec = elapsedSec,
                )
            }
            val summary = "Xong 🧩 Hợp Nhất (+$mergeDone) (${String.format("%.1f", elapsedSec)}s)"
            BotLogger.log("=== $summary ===")
            onStatus(summary)
            return mergeDone
        }

        if (!startedInFactory && !startedInFarm && !startedOnBase &&
            !startedInSalvage && !startedInTrashBoat && !startedInReward
        ) {
            throw IllegalStateException("Hãy vào game (Hợp Nhất, Căn Cứ, Nhà Máy, Nông Trại, Trục Vớt hoặc Tàu Nhặt Rác)!")
        }

        var factoriesVisited = 0
        var totalCrafted = 0
        var farmActions = 0
        var tradeDelivered = 0
        var salvageDone = 0
        var trashDone = 0

        try {
            // Smart priority: if user already opened Salvage or Trash Boat directly, run that module first!
            var ranSalvageEarly = false
            var ranTrashEarly = false

            if (startedInSalvage && salvageModule.isEnabled(settings)) {
                salvageDone = salvageModule.run(ctx)
                ranSalvageEarly = true
            } else if (startedInTrashBoat && trashCollectModule.isEnabled(settings)) {
                trashDone = trashCollectModule.run(ctx)
                ranTrashEarly = true
            }

            // 1. Auto Sản Xuất (Nhà Máy + Nông Trại + Cảng)
            if (settings.enableFactoryModule || farmModule.isEnabled(settings) || tradePortModule.isEnabled(settings)) {
                BotTelemetry.update { it.copy(activeTaskTag = "produce") }
                if (startedInFarm && farmModule.isEnabled(settings)) {
                    farmActions = farmModule.run(ctx)
                    if (settings.enableFactoryModule) {
                        val (v, q) = runFactoryModule(ctx)
                        factoriesVisited = v
                        totalCrafted = q
                    }
                } else {
                    if (settings.enableFactoryModule) {
                        val (v, q) = runFactoryModule(ctx)
                        factoriesVisited = v
                        totalCrafted = q
                    }
                    if (farmModule.isEnabled(settings)) {
                        farmActions = farmModule.run(ctx)
                    }
                }

                if (tradePortModule.isEnabled(settings)) {
                    tradeDelivered = tradePortModule.run(ctx)
                }
            }

            // 2. Auto Trục Vớt (Xưởng Đóng Tàu Lặn)
            if (!ranSalvageEarly && salvageModule.isEnabled(settings)) {
                salvageDone = salvageModule.run(ctx)
            }

            // 3. Auto Nhặt Rác (Tàu Nhặt Rác + Rác quanh công trình)
            if (!ranTrashEarly && trashCollectModule.isEnabled(settings)) {
                trashDone = trashCollectModule.run(ctx)
            }

            val elapsedSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            BotTelemetry.update {
                it.copy(
                    activeTaskTag = "",
                    cyclesCompleted = it.cyclesCompleted + 1,
                    lastCycleSec = elapsedSec,
                )
            }
            val parts = ArrayList<String>(5)
            if (factoriesVisited > 0) parts.add("🏭 ${factoriesVisited} xưởng (+$totalCrafted SP)")
            if (farmActions > 0) parts.add("🌾 +$farmActions")
            if (tradeDelivered > 0) parts.add("⚓ $tradeDelivered")
            if (salvageDone > 0) parts.add("🤿 +$salvageDone")
            if (trashDone > 0) parts.add("🧹 +$trashDone")
            val summary = if (parts.isNotEmpty()) {
                "Xong ${parts.joinToString(" • ")} (${String.format("%.1f", elapsedSec)}s)"
            } else {
                "Hoàn tất chu kỳ (${String.format("%.1f", elapsedSec)}s)"
            }
            BotLogger.log("=== $summary ===")
            onStatus(summary)
            return totalCrafted + farmActions + tradeDelivered + salvageDone + trashDone
        } catch (ce: CancellationException) {
            BotTelemetry.update { it.copy(activeTaskTag = "") }
            throw ce
        } finally {
            BotTelemetry.update { it.copy(activeTaskTag = "") }
        }
    }
}
