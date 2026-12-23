package com.autoproduce.waterworld

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.provider.Settings
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.autoproduce.waterworld.data.Logbook
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Touch injection. Coordinates here are real screen pixels; [com.autoproduce.waterworld.ScreenCaptureService]
 * converts from reference coordinates. Class name is kept from v5 so an already enabled service stays enabled.
 */
class AutoTouchService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Logbook.log("[Trợ năng] Đã kết nối")
        listeners.forEach { it(true) }
        Updates.onReplaced(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        listeners.forEach { it(false) }
        super.onDestroy()
    }

    @Volatile private var lastFailLogAt = 0L

    suspend fun tap(x: Float, y: Float, holdMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y); lineTo(x + 0.5f, y) }
        val dur = holdMs.coerceIn(45L, 2000L)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()
        return dispatch(g, dur + 1500L)
    }

    /**
     * One finger: optionally hold still at the start, move along [pts], optionally hold still at
     * the end, release. Built from continued strokes so each phase keeps its own timing.
     */
    suspend fun drag(pts: List<PointF>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean {
        if (pts.size < 2) return false
        val first = pts.first(); val last = pts.last()
        val move = Path().apply { moveTo(first.x, first.y); for (k in 1 until pts.size) lineTo(pts[k].x, pts[k].y) }
        val moveDur = moveMs.coerceIn(40L, 20_000L)
        if (holdStartMs <= 0 && holdEndMs <= 0) {
            return dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(move, 0L, moveDur)).build(), moveDur + 1500L)
        }
        var stroke: GestureDescription.StrokeDescription? = null
        fun next(path: Path, dur: Long, more: Boolean): GestureDescription.StrokeDescription {
            val s = stroke?.continueStroke(path, 0L, dur, more) ?: GestureDescription.StrokeDescription(path, 0L, dur, more)
            stroke = s
            return s
        }
        if (holdStartMs > 0) {
            val hold = Path().apply { moveTo(first.x, first.y); lineTo(first.x + 0.5f, first.y) }
            if (!dispatch(GestureDescription.Builder().addStroke(next(hold, holdStartMs, true)).build(), holdStartMs + 1500L)) return false
            move.reset(); move.moveTo(first.x + 0.5f, first.y); for (k in 1 until pts.size) move.lineTo(pts[k].x, pts[k].y)
        }
        if (!dispatch(GestureDescription.Builder().addStroke(next(move, moveDur, holdEndMs > 0)).build(), moveDur + 1500L)) return false
        if (holdEndMs > 0) {
            val hold = Path().apply { moveTo(last.x, last.y); lineTo(last.x + 0.5f, last.y) }
            if (!dispatch(GestureDescription.Builder().addStroke(next(hold, holdEndMs, false)).build(), holdEndMs + 1500L)) return false
        }
        return true
    }

    private fun logTouchFail(reason: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastFailLogAt >= 2000L) {
            lastFailLogAt = now
            Logbook.log("[Trợ năng] Không gửi được thao tác chạm ($reason)")
        }
    }

    private suspend fun dispatch(g: GestureDescription, timeoutMs: Long): Boolean {
        val done = CompletableDeferred<Boolean>()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        if (!ok) {
            logTouchFail("bị từ chối")
            return false
        }
        val res = withTimeoutOrNull(timeoutMs) { done.await() }
        if (res == null) {
            logTouchFail("hết thời gian chờ")
            return false
        }
        if (!res) logTouchFail("bị hủy")
        return res
    }

    companion object {
        @Volatile var instance: AutoTouchService? = null
            private set
        private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

        fun isRunning() = instance != null

        fun isEnabledInSettings(ctx: Context): Boolean {
            val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val expected = ComponentName(ctx, AutoTouchService::class.java).flattenToString()
            return enabled.split(':').any { it.equals(expected, true) || it.endsWith("AutoTouchService", true) && it.startsWith(ctx.packageName) }
        }

        fun listen(l: (Boolean) -> Unit) { listeners.add(l); l(isRunning()) }
        fun unlisten(l: (Boolean) -> Unit) { listeners.remove(l) }
    }
}
