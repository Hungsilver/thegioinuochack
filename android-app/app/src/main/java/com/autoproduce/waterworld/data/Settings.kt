package com.autoproduce.waterworld.data

import android.content.Context
import com.autoproduce.waterworld.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** The 13 seed sacks of the farm drawer, in drawer order (row by row, 6 per row). */
object Seeds {
    data class Seed(val slot: Int, val name: String, val emoji: String)

    val ALL = listOf(
        Seed(0, "Lúa mì", "🌾"),
        Seed(1, "Ngô", "🌽"),
        Seed(2, "Khoai tây", "🥔"),
        Seed(3, "Cà chua", "🍅"),
        Seed(4, "Cà rốt", "🥕"),
        Seed(5, "Bắp cải", "🥬"),
        Seed(6, "Đậu phộng", "🥜"),
        Seed(7, "Bí ngô", "🎃"),
        Seed(8, "Ớt", "🌶️"),
        Seed(9, "Cà tím", "🍆"),
        Seed(10, "Súp lơ", "🥦"),
        Seed(11, "Ca cao", "🍫"),
        Seed(12, "Cao su", "🌳"),
    )

    fun of(slot: Int): Seed = ALL.getOrElse(slot) { Seed(slot, "Hạt ô ${slot + 1}", "🌱") }

    /** Farm plot keys in display order ("i,j" on the isometric lattice). */
    val PLOTS = listOf("0,0", "0,1", "1,0", "1,1", "2,0", "2,1", "3,0", "3,1", "4,0", "4,1")
}

/**
 * Pauses after a swipe / a tap. The live game (Dec 2026) ignores a swipe that starts within ~150 ms of the last
 * drop, so [interSwipeMs] must stay above that.
 */
enum class MergeSpeed(val label: String, val swipeMs: Long, val interSwipeMs: Long, val tapGapMs: Long, val maxBurst: Int) {
    NORMAL("Thường", 140L, 320L, 250L, 6),
    FAST("Nhanh", 110L, 260L, 150L, 9),
    TURBO("Turbo", 90L, 175L, 90L, 12),
    ;

    fun next(): MergeSpeed = values()[(ordinal + 1) % values().size]
}

data class FarmSettings(
    /** Plant empty plots automatically (otherwise only harvest). */
    val autoPlant: Boolean = true,
    /** Seed slots in priority order; the first owned + enabled one is planted. */
    val priority: List<Int> = Seeds.ALL.map { it.slot },
    val enabled: Set<Int> = setOf(0, 1, 2, 3, 4, 5),
    /** Per-plot override: plot key -> seed slot. Missing = follow priority. */
    val plotSeed: Map<String, Int> = emptyMap(),
    val intervalSec: Int = 60,
    /** Harvest checks (probe taps) allowed per round. */
    val maxProbes: Int = 3,
) {
    fun firstChoice(): Int = priority.firstOrNull { it in enabled } ?: 0
}

data class MergeSettings(
    val speed: MergeSpeed = MergeSpeed.TURBO,
    val maxActions: Int = 400,
    val deliverOrders: Boolean = true,
    val protectChecked: Boolean = true,
    /** When energy runs out: close the popup and wait [energyWaitMin] minutes, then continue. */
    val waitForEnergy: Boolean = true,
    val energyWaitMin: Int = 20,
)

data class IntelSettings(
    val claimRewards: Boolean = true,
    val highRarityFirst: Boolean = true,
    val waitForFleet: Boolean = true,
    val fleetWaitSec: Int = 15,
    val maxMissions: Int = 60,
)

enum class SiegeTargetMode(val label: String) {
    GREEN_FLAG_FIRST("Ưu tiên cờ xanh"),
    ATTACK_FIRST("Ưu tiên Tấn công"),
    DEFEND_FIRST("Ưu tiên Phòng thủ"),
    ATTACK_ONLY("Chỉ Tấn công"),
    DEFEND_ONLY("Chỉ Phòng thủ"),
    ;

    fun next(): SiegeTargetMode = values()[(ordinal + 1) % values().size]
}

data class SiegeSettings(
    val targetMode: SiegeTargetMode = SiegeTargetMode.GREEN_FLAG_FIRST,
    val claimChests: Boolean = true,
    val waitForFleet: Boolean = true,
    val maxDispatches: Int = 100,
)

data class AppSettings(
    val farm: FarmSettings = FarmSettings(),
    val merge: MergeSettings = MergeSettings(),
    val intel: IntelSettings = IntelSettings(),
    val siege: SiegeSettings = SiegeSettings(),
    val updateUrl: String = BuildConfig.DEFAULT_UPDATE_URL,
    val autoCheckUpdates: Boolean = true,
)

object SettingsStore {
    private const val PREFS = "tgn_auto_v6"
    private const val KEY = "settings_json"
    private val listeners = CopyOnWriteArrayList<(AppSettings) -> Unit>()
    @Volatile private var cache: AppSettings? = null

    fun get(ctx: Context): AppSettings {
        cache?.let { return it }
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val s = try { if (raw == null) AppSettings() else decode(JSONObject(raw)) } catch (_: Exception) { AppSettings() }
        cache = s
        return s
    }

    fun update(ctx: Context, transform: (AppSettings) -> AppSettings) {
        val next = synchronized(this) {
            val n = transform(get(ctx))
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, encode(n).toString()).apply()
            cache = n
            n
        }
        listeners.forEach { it(next) }
    }

    fun addListener(l: (AppSettings) -> Unit) { listeners.add(l) }
    fun removeListener(l: (AppSettings) -> Unit) { listeners.remove(l) }

    private fun encode(s: AppSettings): JSONObject = JSONObject().apply {
        put("farm", JSONObject().apply {
            put("autoPlant", s.farm.autoPlant)
            put("priority", JSONArray(s.farm.priority))
            put("enabled", JSONArray(s.farm.enabled.toList()))
            put("plotSeed", JSONObject(s.farm.plotSeed as Map<*, *>))
            put("intervalSec", s.farm.intervalSec)
            put("maxProbes", s.farm.maxProbes)
        })
        put("merge", JSONObject().apply {
            put("speed", s.merge.speed.name)
            put("maxActions", s.merge.maxActions)
            put("deliverOrders", s.merge.deliverOrders)
            put("protectChecked", s.merge.protectChecked)
            put("waitForEnergy", s.merge.waitForEnergy)
            put("energyWaitMin", s.merge.energyWaitMin)
        })
        put("intel", JSONObject().apply {
            put("claimRewards", s.intel.claimRewards)
            put("highRarityFirst", s.intel.highRarityFirst)
            put("waitForFleet", s.intel.waitForFleet)
            put("fleetWaitSec", s.intel.fleetWaitSec)
            put("maxMissions", s.intel.maxMissions)
        })
        put("siege", JSONObject().apply {
            put("targetMode", s.siege.targetMode.name)
            put("claimChests", s.siege.claimChests)
            put("waitForFleet", s.siege.waitForFleet)
            put("maxDispatches", s.siege.maxDispatches)
        })
        put("updateUrl", s.updateUrl)
        put("autoCheckUpdates", s.autoCheckUpdates)
    }

    private fun ints(a: JSONArray?): List<Int> = if (a == null) emptyList() else List(a.length()) { a.getInt(it) }

    private fun decode(o: JSONObject): AppSettings {
        val d = AppSettings()
        val f = o.optJSONObject("farm")
        val m = o.optJSONObject("merge")
        val n = o.optJSONObject("intel")
        val sg = o.optJSONObject("siege")
        val farm = if (f == null) d.farm else {
            val pr = ints(f.optJSONArray("priority")).filter { it in 0 until Seeds.ALL.size }.distinct()
            val fullPr = pr + Seeds.ALL.map { it.slot }.filter { it !in pr }
            val ps = HashMap<String, Int>()
            f.optJSONObject("plotSeed")?.let { js -> js.keys().forEach { k -> ps[k] = js.getInt(k) } }
            FarmSettings(
                autoPlant = f.optBoolean("autoPlant", d.farm.autoPlant),
                priority = fullPr,
                enabled = ints(f.optJSONArray("enabled")).toSet(),
                plotSeed = ps,
                intervalSec = f.optInt("intervalSec", d.farm.intervalSec).coerceIn(20, 1800),
                maxProbes = f.optInt("maxProbes", d.farm.maxProbes).coerceIn(1, 8),
            )
        }
        val merge = if (m == null) d.merge else MergeSettings(
            speed = MergeSpeed.values().firstOrNull { it.name == m.optString("speed") } ?: d.merge.speed,
            maxActions = m.optInt("maxActions", d.merge.maxActions).coerceIn(50, 3000),
            deliverOrders = m.optBoolean("deliverOrders", d.merge.deliverOrders),
            protectChecked = m.optBoolean("protectChecked", d.merge.protectChecked),
            waitForEnergy = m.optBoolean("waitForEnergy", d.merge.waitForEnergy),
            energyWaitMin = m.optInt("energyWaitMin", d.merge.energyWaitMin).coerceIn(5, 240),
        )
        val intel = if (n == null) d.intel else IntelSettings(
            claimRewards = n.optBoolean("claimRewards", d.intel.claimRewards),
            highRarityFirst = n.optBoolean("highRarityFirst", d.intel.highRarityFirst),
            waitForFleet = n.optBoolean("waitForFleet", d.intel.waitForFleet),
            fleetWaitSec = n.optInt("fleetWaitSec", d.intel.fleetWaitSec).coerceIn(5, 60),
            maxMissions = n.optInt("maxMissions", d.intel.maxMissions).coerceIn(10, 200),
        )
        val siege = if (sg == null) d.siege else SiegeSettings(
            targetMode = SiegeTargetMode.values().firstOrNull { it.name == sg.optString("targetMode") } ?: d.siege.targetMode,
            claimChests = sg.optBoolean("claimChests", d.siege.claimChests),
            waitForFleet = sg.optBoolean("waitForFleet", d.siege.waitForFleet),
            maxDispatches = sg.optInt("maxDispatches", d.siege.maxDispatches).coerceIn(10, 500),
        )
        return AppSettings(
            farm = farm,
            merge = merge,
            intel = intel,
            siege = siege,
            updateUrl = o.optString("updateUrl", d.updateUrl).ifBlank { d.updateUrl },
            autoCheckUpdates = o.optBoolean("autoCheckUpdates", d.autoCheckUpdates),
        )
    }
}
