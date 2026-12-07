package com.autoproduce.waterworld

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

val BUILTIN_FACTORIES = listOf(
    "Nhà Máy Khai Thác Nước",
    "Nhà Máy Kim Loại",
    "Nhà Máy Chế Biến Cá",
    "Nhà Bếp Hải Sản",
    "Nhà Bếp Nông Sản",
    "Xây Dựng Nhà Máy Nguyên Liệu",
    "Nhà Máy Vật Liệu Xây Dựng",
    "Xưởng Nội Thất",
    "Xưởng May",
    "Nhà Máy Vật Tư Hàng Ngày",
    "Nhà Máy Đồ Chơi",
    "Nhà Máy Tuyển Chọn Hạt Giống",
)

enum class TrashCollectMode(val label: String, val shortLabel: String) {
    BOTH("Cả 2 (Tàu + Rác đảo)", "Cả 2"),
    BOAT_ONLY("Chỉ Tàu Nhặt Rác", "Tàu rác"),
    OCEAN_ONLY("Chỉ Rác quanh đảo", "Rác đảo"),
    ;

    fun next(): TrashCollectMode = when (this) {
        BOTH -> BOAT_ONLY
        BOAT_ONLY -> OCEAN_ONLY
        OCEAN_ONLY -> BOTH
    }

    companion object {
        fun fromName(raw: String?): TrashCollectMode =
            values().firstOrNull { it.name == raw } ?: BOTH
    }
}

enum class MergeSpeed(
    val label: String,
    val shortLabel: String,
    val swipeMs: Long,
    val interSwipeMs: Long,
    val tapGapMs: Long,
    val maxBurst: Int,
) {
    NORMAL("Thường (An toàn)", "Thường", 160L, 110L, 180L, 3),
    FAST("Nhanh", "Nhanh", 125L, 80L, 120L, 6),
    TURBO("Siêu Tốc (Turbo)", "Turbo", 105L, 65L, 90L, 8),
    ;

    fun next(): MergeSpeed = when (this) {
        NORMAL -> FAST
        FAST -> TURBO
        TURBO -> NORMAL
    }

    companion object {
        fun fromName(raw: String?): MergeSpeed =
            values().firstOrNull { it.name == raw } ?: TURBO
    }
}

data class FactoryCustomRule(
    val enabled: Boolean = true,
    /** -1 = Cân bằng (ưu tiên món ít nhất), 0..4 = Ưu tiên Ô 1..5 */
    val preferredSlot: Int = -1,
    /** -1 = Dùng ngưỡng chung, 1..50 = Ngưỡng kho riêng */
    val customTargetStock: Int = -1,
)

data class BotSettings(
    // Module toggles (extensible & toggleable directly on FloatingOverlay)
    val enableMergeModule: Boolean = true,
    val enableFactoryModule: Boolean = true,
    val enableFarmModule: Boolean = true,
    val enableTradePortModule: Boolean = false,
    val enableSalvageModule: Boolean = false,
    val enableTrashModule: Boolean = false,
    // Merge-2 settings
    val mergeSpeed: MergeSpeed = MergeSpeed.TURBO,
    val mergeMaxActionsPerCycle: Int = 400,
    // Trash collection settings
    val trashCollectMode: TrashCollectMode = TrashCollectMode.BOTH,
    val trashBoatDurationSec: Int = 30,
    // Factory settings
    val targetStock: Int = 50,
    val maxStockCap: Int = 50,
    val loopIntervalSec: Int = 20,
    val maxCraftsPerVisit: Int = 50,
    val autoCollect: Boolean = true,
    val fillFastItems: Boolean = true,
    // Farm settings
    val farmPlotCount: Int = 6,
    /** -1 = Tự động (hạt giống màu đầu tiên có sẵn), 0 = Lúa Mì, 1 = Ngô, 2..5 = Ô 3..6 */
    val farmPreferredSeedSlot: Int = -1,
    // Timing & safety
    val tapHoldMs: Long = 25L,
    val tapWaitTimeoutMs: Long = 1100L,
    val switchWaitTimeoutMs: Long = 1600L,
    val maxFactoriesPerCycle: Int = 25,
    val factoryRules: Map<String, FactoryCustomRule> = emptyMap(),
    // OTA updates
    val updateManifestUrl: String = BuildConfig.DEFAULT_UPDATE_URL,
    val autoCheckUpdates: Boolean = true,
) {
    fun ruleFor(factoryName: String): FactoryCustomRule =
        factoryRules[factoryName] ?: FactoryCustomRule()

    fun isProductionEnabled(): Boolean = enableFactoryModule || enableFarmModule
}

data class FactorySnapshot(
    val name: String,
    val shortName: String,
    val occupied: Int,
    val recipesSummary: String,
    val stateTag: String,
    val statusLevel: StatusLevel,
    val queuedDelta: Int,
    val collected: Boolean,
)

data class FarmSnapshot(
    val plotsTotal: Int = 2,
    val plotsGrowing: Int = 0,
    val plotsEmpty: Int = 0,
    val plantedTotal: Int = 0,
    val harvestedTotal: Int = 0,
    val lastSummary: String = "Chưa quét Nông Trại",
)

enum class StatusLevel {
    FULL,       // Green: 6/6 full or target reached
    ACTIVE,     // Cyan: crafted items
    BLOCKED,    // Red: missing materials [ĐỎ]
    DISABLED,   // Grey: disabled by user
    IDLE,       // Amber: empty slots remaining
}

data class TelemetryState(
    val isRunning: Boolean = false,
    /** "", "produce", "salvage", "trash" */
    val activeTaskTag: String = "",
    val cyclesCompleted: Int = 0,
    val totalCrafted: Int = 0,
    val totalCollected: Int = 0,
    val totalPlanted: Int = 0,
    val totalDelivered: Int = 0,
    val totalSalvages: Int = 0,
    val totalTrashCollected: Int = 0,
    val totalMerges: Int = 0,
    val totalMergeOrders: Int = 0,
    val lastCycleSec: Double = 0.0,
    val statusLine: String = "Sẵn sàng • Chọn chức năng trên thanh nổi rồi bấm ▶ Chạy",
    val mergeSummary: String = "Chưa chạy Hợp Nhất",
    val salvageSummary: String = "Chưa chạy Trục Vớt",
    val trashSummary: String = "Chưa chạy Nhặt Rác",
    val factories: Map<String, FactorySnapshot> = emptyMap(),
    val farm: FarmSnapshot = FarmSnapshot(),
)

object BotTelemetry {
    private var state = TelemetryState()
    private val listeners = CopyOnWriteArrayList<(TelemetryState) -> Unit>()

    @Synchronized
    fun snapshot(): TelemetryState = state

    @Synchronized
    fun update(transform: (TelemetryState) -> TelemetryState) {
        state = transform(state)
        val snap = state
        listeners.forEach { it(snap) }
    }

    @Synchronized
    fun updateFactory(snap: FactorySnapshot) {
        val next = LinkedHashMap(state.factories)
        next[snap.name] = snap
        state = state.copy(factories = next)
        val s = state
        listeners.forEach { it(s) }
    }

    fun addListener(listener: (TelemetryState) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun removeListener(listener: (TelemetryState) -> Unit) {
        listeners.remove(listener)
    }
}

/**
 * Persists dynamically discovered factories (#12, #13, ...) as the user levels up,
 * allowing automatic recognition + user renaming without rebuilding the APK.
 */
object DynamicFactoryStore {
    private const val PREFS = "thegioinuoc_dynamic_factories"
    private const val KEY_SIGNATURES = "signatures_json"
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Synchronized
    fun loadSignatures(context: Context): LinkedHashMap<String, IntArray> {
        val out = LinkedHashMap<String, IntArray>()
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SIGNATURES, null)
            ?: return out
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val arr = obj.getJSONArray(name)
                out[name] = IntArray(arr.length()) { i -> arr.getInt(i) }
            }
        } catch (_: Exception) {
        }
        return out
    }

    @Synchronized
    fun saveSignatures(context: Context, sigs: Map<String, IntArray>) {
        val obj = JSONObject()
        for ((name, vec) in sigs) {
            val arr = JSONArray()
            for (v in vec) arr.put(v)
            obj.put(name, arr)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SIGNATURES, obj.toString())
            .apply()
        listeners.forEach { it() }
    }

    @Synchronized
    fun registerNewFactory(context: Context, vec: IntArray): String {
        val current = loadSignatures(context)
        val newIndex = BUILTIN_FACTORIES.size + current.size + 1
        var name = "Nhà Máy Mới #$newIndex"
        while (current.containsKey(name) || BUILTIN_FACTORIES.contains(name)) {
            name += "_"
        }
        current[name] = vec
        saveSignatures(context, current)
        BotLogger.log("[Mở rộng] Tự động phát hiện & lưu nhà máy mới: $name")
        return name
    }

    @Synchronized
    fun renameFactory(context: Context, oldName: String, newName: String): Boolean {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == oldName) return false
        val current = loadSignatures(context)
        val vec = current.remove(oldName) ?: return false
        current[trimmed] = vec
        saveSignatures(context, current)

        val cfg = BotConfig.load(context)
        val oldRule = cfg.factoryRules[oldName]
        if (oldRule != null) {
            val nextRules = LinkedHashMap(cfg.factoryRules)
            nextRules.remove(oldName)
            nextRules[trimmed] = oldRule
            BotConfig.save(context, cfg.copy(factoryRules = nextRules))
        }
        return true
    }

    fun getAllKnownFactoryNames(context: Context): List<String> {
        val dynamic = loadSignatures(context).keys.toList()
        return BUILTIN_FACTORIES + dynamic
    }

    fun isDynamicFactory(context: Context, name: String): Boolean =
        !BUILTIN_FACTORIES.contains(name) && loadSignatures(context).containsKey(name)

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
}

object BotConfig {
    private const val PREFS = "thegioinuoc_tool_prefs"
    private const val KEY_ENABLE_MERGE = "enable_merge"
    private const val KEY_MERGE_SPEED = "merge_speed"
    private const val KEY_MERGE_MAX_ACT = "merge_max_actions"
    private const val KEY_ENABLE_FACTORY = "enable_factory"
    private const val KEY_ENABLE_FARM = "enable_farm"
    private const val KEY_ENABLE_TRADE = "enable_trade"
    private const val KEY_ENABLE_SALVAGE = "enable_salvage"
    private const val KEY_ENABLE_TRASH = "enable_trash"
    private const val KEY_TRASH_MODE = "trash_collect_mode"
    private const val KEY_TRASH_BOAT_DUR = "trash_boat_duration_sec"
    private const val KEY_TARGET_STOCK = "target_stock"
    private const val KEY_LOOP_INTERVAL = "loop_interval_sec"
    private const val KEY_MAX_CRAFTS = "max_crafts_per_visit"
    private const val KEY_AUTO_COLLECT = "auto_collect"
    private const val KEY_FILL_FAST = "fill_fast_items"
    private const val KEY_FARM_PLOTS = "farm_plot_count_v4"
    private const val KEY_FARM_SEED = "farm_pref_seed"
    private const val KEY_RULES_JSON = "factory_rules_json"
    private const val KEY_UPDATE_URL = "update_manifest_url"
    private const val KEY_AUTO_CHECK_UPDATE = "auto_check_updates"

    private val listeners = CopyOnWriteArrayList<(BotSettings) -> Unit>()

    fun load(context: Context): BotSettings {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rulesMap = LinkedHashMap<String, FactoryCustomRule>()
        val rawJson = sp.getString(KEY_RULES_JSON, null)
        if (!rawJson.isNullOrBlank()) {
            try {
                val root = JSONObject(rawJson)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val obj = root.getJSONObject(name)
                    rulesMap[name] = FactoryCustomRule(
                        enabled = obj.optBoolean("enabled", true),
                        preferredSlot = obj.optInt("preferredSlot", -1),
                        customTargetStock = obj.optInt("customTargetStock", -1),
                    )
                }
            } catch (_: Exception) {
            }
        }
        return BotSettings(
            enableMergeModule = sp.getBoolean(KEY_ENABLE_MERGE, true),
            enableFactoryModule = sp.getBoolean(KEY_ENABLE_FACTORY, true),
            enableFarmModule = sp.getBoolean(KEY_ENABLE_FARM, true),
            enableTradePortModule = sp.getBoolean(KEY_ENABLE_TRADE, false),
            enableSalvageModule = sp.getBoolean(KEY_ENABLE_SALVAGE, false),
            enableTrashModule = sp.getBoolean(KEY_ENABLE_TRASH, false),
            mergeSpeed = MergeSpeed.fromName(sp.getString(KEY_MERGE_SPEED, null)),
            mergeMaxActionsPerCycle = sp.getInt(KEY_MERGE_MAX_ACT, 400).coerceIn(50, 1000),
            trashCollectMode = TrashCollectMode.fromName(sp.getString(KEY_TRASH_MODE, null)),
            trashBoatDurationSec = sp.getInt(KEY_TRASH_BOAT_DUR, 30).coerceIn(15, 180),
            targetStock = sp.getInt(KEY_TARGET_STOCK, 50).coerceIn(1, 50),
            loopIntervalSec = sp.getInt(KEY_LOOP_INTERVAL, 20).coerceIn(5, 600),
            maxCraftsPerVisit = sp.getInt(KEY_MAX_CRAFTS, 50).coerceIn(6, 80),
            autoCollect = sp.getBoolean(KEY_AUTO_COLLECT, true),
            fillFastItems = sp.getBoolean(KEY_FILL_FAST, true),
            farmPlotCount = sp.getInt(KEY_FARM_PLOTS, 6).coerceIn(1, 6),
            farmPreferredSeedSlot = sp.getInt(KEY_FARM_SEED, -1).coerceIn(-1, 5),
            factoryRules = rulesMap,
            updateManifestUrl = sp.getString(KEY_UPDATE_URL, null) ?: BuildConfig.DEFAULT_UPDATE_URL,
            autoCheckUpdates = sp.getBoolean(KEY_AUTO_CHECK_UPDATE, true),
        )
    }

    fun save(context: Context, settings: BotSettings) {
        val rulesObj = JSONObject()
        for ((name, rule) in settings.factoryRules) {
            rulesObj.put(
                name,
                JSONObject().apply {
                    put("enabled", rule.enabled)
                    put("preferredSlot", rule.preferredSlot)
                    put("customTargetStock", rule.customTargetStock)
                },
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLE_MERGE, settings.enableMergeModule)
            .putString(KEY_MERGE_SPEED, settings.mergeSpeed.name)
            .putInt(KEY_MERGE_MAX_ACT, settings.mergeMaxActionsPerCycle.coerceIn(50, 1000))
            .putBoolean(KEY_ENABLE_FACTORY, settings.enableFactoryModule)
            .putBoolean(KEY_ENABLE_FARM, settings.enableFarmModule)
            .putBoolean(KEY_ENABLE_TRADE, settings.enableTradePortModule)
            .putBoolean(KEY_ENABLE_SALVAGE, settings.enableSalvageModule)
            .putBoolean(KEY_ENABLE_TRASH, settings.enableTrashModule)
            .putString(KEY_TRASH_MODE, settings.trashCollectMode.name)
            .putInt(KEY_TRASH_BOAT_DUR, settings.trashBoatDurationSec.coerceIn(15, 180))
            .putInt(KEY_TARGET_STOCK, settings.targetStock.coerceIn(1, 50))
            .putInt(KEY_LOOP_INTERVAL, settings.loopIntervalSec.coerceIn(5, 600))
            .putInt(KEY_MAX_CRAFTS, settings.maxCraftsPerVisit.coerceIn(6, 80))
            .putBoolean(KEY_AUTO_COLLECT, settings.autoCollect)
            .putBoolean(KEY_FILL_FAST, settings.fillFastItems)
            .putInt(KEY_FARM_PLOTS, settings.farmPlotCount.coerceIn(1, 6))
            .putInt(KEY_FARM_SEED, settings.farmPreferredSeedSlot.coerceIn(-1, 5))
            .putString(KEY_RULES_JSON, rulesObj.toString())
            .putString(KEY_UPDATE_URL, settings.updateManifestUrl.trim())
            .putBoolean(KEY_AUTO_CHECK_UPDATE, settings.autoCheckUpdates)
            .apply()
        val fresh = load(context)
        listeners.forEach { it(fresh) }
    }

    fun updateRule(context: Context, factoryName: String, rule: FactoryCustomRule) {
        val current = load(context)
        val nextRules = LinkedHashMap(current.factoryRules)
        nextRules[factoryName] = rule
        save(context, current.copy(factoryRules = nextRules))
    }

    fun addListener(listener: (BotSettings) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (BotSettings) -> Unit) { listeners.remove(listener) }
}

object BotLogger {
    private const val TAG = "AutoProduce"
    private const val MAX_LINES = 250
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<(List<String>) -> Unit>()

    @Synchronized
    fun log(msg: String) {
        val entry = "${timeFmt.format(Date())} $msg"
        Log.i(TAG, msg)
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast(entry)
        val snap = lines.toList()
        listeners.forEach { it(snap) }
    }

    @Synchronized
    fun clear() {
        lines.clear()
        listeners.forEach { it(emptyList()) }
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    fun addListener(listener: (List<String>) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun removeListener(listener: (List<String>) -> Unit) {
        listeners.remove(listener)
    }
}
