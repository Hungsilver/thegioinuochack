package com.autoproduce.waterworld.data

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class Mode { NONE, FARM, MERGE, INTEL, SIEGE }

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
)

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
