package com.autoproduce.waterworld.data

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Each bot mode with everything the UI shows about it, so screens never repeat these strings. */
enum class Mode(val icon: String, val title: String, val tagline: String, val prep: String) {
    NONE("", "", "", ""),
    FARM("🌾", "Nông trại", "Thu hoạch và gieo hạt", "Mở Nông trại trong game (chạm 1 ô đất) rồi bấm ▶."),
    MERGE("🧩", "Hợp nhất", "Gộp đồ và giao đơn", "Mở màn Hợp nhất trong game rồi bấm ▶."),
    INTEL("🛰️", "Tình báo", "Xuất quân và nhận thưởng", "Mở Tình báo liên minh (hoặc Bản đồ thế giới) rồi bấm ▶."),
    SIEGE("⚔️", "Thành trì", "Tranh đoạt thành trì", "Mở Bản đồ thế giới trong mùa Tranh Đoạt Thành Trì rồi bấm ▶."),
    ;

    /**
     * Reference screen heights (1080-wide space) this mode has real-screenshot tests for. Popups move
     * with the aspect ratio, so an untested height could make the bot tap the wrong button.
     */
    val testedRefH: Set<Int> get() = when (this) {
        NONE -> emptySet()
        else -> setOf(2340)
    }

    /** Null when [refH] is tested for this mode, else the reason to refuse to start. */
    fun unsupportedReason(refH: Int): String? = when (this) {
        INTEL, SIEGE -> if (refH in 1900..2480) null
            else "$title chưa hỗ trợ màn hình tỉ lệ này (1080×$refH) — cần kiểm thử trước khi chạy"
        else -> if (testedRefH.any { kotlin.math.abs(it - refH) <= REF_H_TOLERANCE }) null
            else "$title chưa hỗ trợ màn hình tỉ lệ này (1080×$refH) — cần kiểm thử trước khi chạy"
    }

    companion object {
        val BOTS = listOf(FARM, MERGE, INTEL, SIEGE)
        private const val REF_H_TOLERANCE = 12
    }
}

enum class Phase { IDLE, WORKING, WAITING, ERROR }

data class PlotView(val key: String, val state: String, val ripe: Boolean)

data class Telemetry(
    val serviceOn: Boolean = false,
    val mode: Mode = Mode.NONE,
    val phase: Phase = Phase.IDLE,
    val status: String = "Sẵn sàng",
    val error: String? = null,
    // farm
    val harvested: Int = 0,
    val planted: Int = 0,
    val farmRounds: Int = 0,
    val plots: List<PlotView> = emptyList(),
    val farmSummary: String = "Chưa chạy",
    // merge
    val merges: Int = 0,
    val orders: Int = 0,
    val spawns: Int = 0,
    val mergeSummary: String = "Chưa chạy",
    // intel
    val intelDispatched: Int = 0,
    val intelClaimed: Int = 0,
    val intelSummary: String = "Chưa chạy",
    // siege (Tranh Đoạt Thành Trì)
    val siegeDispatched: Int = 0,
    val siegeChests: Int = 0,
    val siegeSummary: String = "Chưa chạy",
    val startedAt: Long = 0L,
) {
    /** Counters of [m] since the bubble was turned on, as (label, value). */
    fun counters(m: Mode): List<Pair<String, Int>> = when (m) {
        Mode.FARM -> listOf("Thu hoạch" to harvested, "Đã gieo" to planted, "Vòng" to farmRounds)
        Mode.MERGE -> listOf("Gộp" to merges, "Giao đơn" to orders, "Sinh đồ" to spawns)
        Mode.INTEL -> listOf("Xuất quân" to intelDispatched, "Nhận thưởng" to intelClaimed)
        Mode.SIEGE -> listOf("Xuất quân" to siegeDispatched, "Rương" to siegeChests)
        Mode.NONE -> emptyList()
    }

    /** One-line counters, or null when [m] has not done anything yet. */
    fun statLine(m: Mode): String? = counters(m).takeIf { c -> c.any { it.second > 0 } }
        ?.joinToString(" • ") { (k, v) -> "$k $v" }

    /** Result of the last run of [m]. */
    fun summary(m: Mode): String = when (m) {
        Mode.FARM -> farmSummary
        Mode.MERGE -> mergeSummary
        Mode.INTEL -> intelSummary
        Mode.SIEGE -> siegeSummary
        Mode.NONE -> ""
    }
}

object Live {
    @Volatile private var state = Telemetry()
    private val listeners = CopyOnWriteArrayList<(Telemetry) -> Unit>()

    fun get(): Telemetry = state

    fun update(t: (Telemetry) -> Telemetry) {
        val s = synchronized(this) { state = t(state); state }
        listeners.forEach { it(s) }
    }

    fun listen(l: (Telemetry) -> Unit) { listeners.add(l); l(state) }
    fun unlisten(l: (Telemetry) -> Unit) { listeners.remove(l) }
}

object Logbook {
    private const val MAX = 400
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<(List<String>) -> Unit>()

    fun log(msg: String) {
        val snap = synchronized(this) {
            if (lines.size >= MAX) lines.removeFirst()
            lines.addLast("${fmt.format(Date())}  $msg")
            lines.toList()
        }
        try { Log.i("TGNAuto", msg) } catch (_: Throwable) { /* JVM unit tests */ }
        listeners.forEach { it(snap) }
    }

    /** Writes diagnostic trace only to Android Logcat (never shown in the user-facing log list). */
    fun debug(msg: String) {
        try { Log.d("TGNAuto", msg) } catch (_: Throwable) { /* JVM unit tests */ }
    }

    fun clear() {
        synchronized(this) { lines.clear() }
        listeners.forEach { it(emptyList()) }
    }

    fun snapshot(): List<String> = synchronized(this) { lines.toList() }
    fun listen(l: (List<String>) -> Unit) { listeners.add(l); l(snapshot()) }
    fun unlisten(l: (List<String>) -> Unit) { listeners.remove(l) }
}
