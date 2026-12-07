package com.autoproduce.waterworld

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

class AutoTouchService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        BotLogger.log("[Trợ năng] Đã kết nối dịch vụ chạm & kéo tự động.")
        notifyStatus(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen inspection uses MediaProjection frames directly.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        BotLogger.log("[Trợ năng] Dịch vụ chạm tự động đã dừng.")
        notifyStatus(false)
        super.onDestroy()
    }

    /**
     * Hardware-level safety firewall for taps: refuses any tap near Speed-Up (>>),
     * Auto-Produce VIP button, or top-right Diamond/Shop bar.
     */
    private fun isForbiddenTapRef(refX: Int, refY: Int, allowLeftShortcuts: Boolean): String? {
        // 1. Top-right Diamond / Shop bar (NEVER touch)
        if (refY < 140 && refX > 650) {
            return "vùng thanh Kim Cương / Cửa Hàng"
        }
        // 2. Yellow 'Sản Xuất Tự Động' button (x ~ 240..570, y ~ 2140..2290)
        if (refX in 240..570 && refY in 2140..2290) {
            return "vùng nút Sản Xuất Tự Động"
        }
        // 3. Green '>>' Speed-Up button below slot 1 (y ~ 1380..1460) when not clicking left shortcuts
        if (!allowLeftShortcuts && refY in 1380..1460) {
            return "vùng nút Tăng Tốc (>>)"
        }
        return null
    }

    suspend fun tapSafe(
        screenX: Float,
        screenY: Float,
        refX: Int,
        refY: Int,
        holdMs: Long = 25L,
        allowLeftShortcuts: Boolean = false,
    ): Boolean {
        val blocked = isForbiddenTapRef(refX, refY, allowLeftShortcuts)
        if (blocked != null) {
            BotLogger.log("[CHẶN TUYỆT ĐỐI] Từ chối chạm vào $blocked ($refX, $refY)!")
            return false
        }
        val path = Path().apply { moveTo(screenX, screenY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, holdMs.coerceAtLeast(15L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (dispatchAndAwait(gesture, 1200L)) return true
        // Retry once after brief delay in case user's finger or UI transition cancelled gesture
        delay(180L)
        return dispatchAndAwait(gesture, 1200L)
    }

    /**
     * Strict Merge-2 diamond firewall: refuses taps on top bar (energy/diamonds),
     * shopping cart, or bottom Sell bar. Allows all 9x7 grid rows & customer order trays.
     */
    suspend fun tapMergeSafe(
        screenX: Float,
        screenY: Float,
        refX: Int,
        refY: Int,
        holdMs: Long = 20L,
    ): Boolean {
        if (refY < 130 || (refX > 880 && refY < 240) || refY > 1920) {
            BotLogger.log("[CHẶN TUYỆT ĐỐI] Từ chối chạm ngoài vùng Hợp Nhất ($refX, $refY)!")
            return false
        }
        val path = Path().apply { moveTo(screenX, screenY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, holdMs.coerceAtLeast(15L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (dispatchAndAwait(gesture, 1200L)) return true
        delay(150L)
        return dispatchAndAwait(gesture, 1200L)
    }

    /**
     * Smooth drag inside the 9x7 Merge-2 grid only.
     */
    suspend fun dragMergeSafe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        refX1: Int,
        refY1: Int,
        refX2: Int,
        refY2: Int,
        durationMs: Long = 110L,
    ): Boolean {
        if (refX1 !in 55..1025 || refY1 !in 640..1870 || refX2 !in 55..1025 || refY2 !in 640..1870) {
            BotLogger.log("[CHẶN TUYỆT ĐỐI] Từ chối kéo ngoài lưới Hợp Nhất ($refX1,$refY1)->($refX2,$refY2)!")
            return false
        }
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val dur = durationMs.coerceIn(90L, 2000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (dispatchAndAwait(gesture, dur + 1200L)) return true
        delay(120L)
        return dispatchAndAwait(gesture, dur + 1200L)
    }

    /**
     * Smooth multi-point drag gesture (used for dragging Farm seeds onto soil plots
     * or swiping across ripe crops to harvest — never taps Speed-Up buttons).
     */
    suspend fun dragSafe(
        screenPoints: List<PointF>,
        durationMs: Long = 650L,
    ): Boolean {
        if (screenPoints.size < 2) return false
        val path = Path().apply {
            moveTo(screenPoints[0].x, screenPoints[0].y)
            for (i in 1 until screenPoints.size) {
                lineTo(screenPoints[i].x, screenPoints[i].y)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(150L, 3500L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (dispatchAndAwait(gesture, durationMs + 1200L)) return true
        delay(180L)
        return dispatchAndAwait(gesture, durationMs + 1200L)
    }

    private suspend fun dispatchAndAwait(gesture: GestureDescription, timeoutMs: Long): Boolean {
        val done = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    done.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done.complete(false)
                }
            },
            null,
        )
        if (!dispatched) return false
        return withTimeoutOrNull(timeoutMs) { done.await() } ?: false
    }

    companion object {
        @Volatile
        var instance: AutoTouchService? = null
            private set

        private val statusListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

        fun isRunning(): Boolean = instance != null

        fun isEnabledInSettings(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val expected = ComponentName(context, AutoTouchService::class.java).flattenToString()
            return enabled.split(':').any {
                it.equals(expected, ignoreCase = true) ||
                    it.endsWith("/.AutoTouchService", ignoreCase = true) ||
                    it.endsWith("AutoTouchService", ignoreCase = true)
            }
        }

        fun addStatusListener(listener: (Boolean) -> Unit) {
            statusListeners.add(listener)
            listener(isRunning())
        }

        fun removeStatusListener(listener: (Boolean) -> Unit) {
            statusListeners.remove(listener)
        }

        private fun notifyStatus(connected: Boolean) {
            statusListeners.forEach { it(connected) }
        }
    }
}
