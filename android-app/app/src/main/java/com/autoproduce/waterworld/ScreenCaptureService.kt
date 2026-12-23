package com.autoproduce.waterworld

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.FarmBot
import com.autoproduce.waterworld.bot.IntelBot
import com.autoproduce.waterworld.bot.MergeBot
import com.autoproduce.waterworld.bot.SiegeBot
import com.autoproduce.waterworld.bot.StopBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.RectI
import com.autoproduce.waterworld.data.Live
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase
import com.autoproduce.waterworld.data.PlotView
import com.autoproduce.waterworld.data.SettingsStore
import com.autoproduce.waterworld.data.Telemetry
import com.autoproduce.waterworld.ui.BubbleOverlay
import com.autoproduce.waterworld.vision.FarmVision
import com.autoproduce.waterworld.vision.IntelVision
import com.autoproduce.waterworld.vision.MergeVision
import com.autoproduce.waterworld.vision.SiegeVision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Foreground service: owns the screen capture, the floating bubble and the bot runner.
 * Kept under its v5 class name so existing launcher shortcuts / permissions keep working.
 */
class ScreenCaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    private var screenW = 1080
    private var screenH = 2340
    private var capW = 540
    private var capH = 1170

    // Latest captured image as raw RGBA bytes (converted to a Frame on demand).
    private val lock = Object()
    private var raw: ByteArray? = null
    private var rawSeq = 0L
    private var lastCopyAt = 0L
    private var cached: Frame? = null

    @Volatile private var paused = false
    private var overlay: BubbleOverlay? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val (w, h) = realSize()
        screenW = w; screenH = h
        // Portrait game: capture at half of the short side (fast, and plenty for the vision).
        capW = (screenW * CAPTURE_SHORT_SIDE / screenW.toFloat()).roundToInt() and 1.inv()
        capH = (screenH * CAPTURE_SHORT_SIDE / screenW.toFloat()).roundToInt() and 1.inv()
        Live.update { it.copy(serviceOn = true) }
    }

    /** Short and long side of the whole screen, px. */
    private fun realSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val rawW: Int
        val rawH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            rawW = b.width(); rawH = b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            rawW = dm.widthPixels; rawH = dm.heightPixels
        }
        return minOf(rawW, rawH) to maxOf(rawW, rawH)
    }

    /** Samsung lets the user change the screen resolution any time: every coordinate would be wrong from then on. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (realSize() != screenW to screenH) {
            Logbook.log("[Dịch vụ] Độ phân giải màn hình đã đổi — hãy bật lại bong bóng")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_BOT -> stopBot("Đã dừng")
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                startForegroundNow()
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
                if (code != Activity.RESULT_OK || data == null) {
                    Logbook.log("[Lỗi] Chưa cấp quyền ghi màn hình")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!startCapture(code, data)) { stopSelf(); return START_NOT_STICKY }
                if (overlay == null) overlay = BubbleOverlay(this, Controller()).also { it.show() }
                Logbook.log("[Dịch vụ] Bong bóng đã bật (${screenW}x$screenH → 1080x${(screenH * 1080f / screenW).roundToInt()}, chụp ${capW}x$capH)")
            }
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ notification

    private fun startForegroundNow() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "TGN Auto đang chạy", NotificationManager.IMPORTANCE_LOW))
        }
        val n = buildNotification(Live.get())
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIF_ID, n)
        if (!notifListening) { notifListening = true; Live.listen(onLiveNotif) }
    }

    private fun buildNotification(t: Telemetry): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopBot = PendingIntent.getService(this, 1, Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP_BOT), PendingIntent.FLAG_IMMUTABLE)
        val stopAll = PendingIntent.getService(this, 2, Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val running = t.mode != Mode.NONE
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (running) "${t.mode.icon} ${t.mode.title} đang chạy" else "TGN Auto — bong bóng đang bật")
            .setContentText(t.status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .apply { if (running) addAction(0, "Dừng bot", stopBot) }
            .addAction(0, "Tắt bong bóng", stopAll)
            .build()
    }

    // Keep the notification in step with the bot, at most every 2 s (status changes many times a second).
    private var notifListening = false
    private var notifShown: Pair<Mode, String>? = null
    private var notifAt = 0L
    private val onLiveNotif: (Telemetry) -> Unit = { t ->
        val key = t.mode to t.status
        val now = SystemClock.uptimeMillis()
        if (t.serviceOn && key != notifShown && (now - notifAt > 2000L || t.mode != notifShown?.first)) {
            notifShown = key; notifAt = now
            try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification(t)) } catch (_: Throwable) {}
        }
    }

    // ------------------------------------------------------------------ capture

    private fun startCapture(code: Int, data: Intent): Boolean {
        stopCapture()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = try { mpm.getMediaProjection(code, data) } catch (t: Throwable) { null }
        if (mp == null) { Logbook.log("[Lỗi] Không khởi tạo được ghi màn hình"); return false }
        projection = mp
        val ht = HandlerThread("tgn-capture").apply { start() }
        thread = ht
        val h = Handler(ht.looper)
        // Android 14+: the callback must be registered before createVirtualDisplay.
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Logbook.log("[Dịch vụ] Ghi màn hình đã bị dừng")
                Handler(mainLooper).post { stopSelf() }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                Logbook.log("[Dịch vụ] Kích thước ghi hình đổi: ${width}x$height")
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                if (!isVisible) Logbook.log("[Dịch vụ] Nội dung ghi màn hình tạm bị ẩn")
            }
        }, h)
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        reader = r
        var drainScheduled = false
        fun drainLatest(rd: ImageReader) {
            if (reader !== rd) return
            val img = try { rd.acquireLatestImage() } catch (_: Throwable) { null } ?: return
            try {
                lastCopyAt = SystemClock.uptimeMillis()
                val plane = img.planes[0]
                val buf: ByteBuffer = plane.buffer
                val rowStride = plane.rowStride
                val tight = capW * 4
                val bytes = ByteArray(tight * capH)
                if (rowStride == tight) buf.get(bytes, 0, bytes.size)
                else for (y in 0 until capH) { buf.position(y * rowStride); buf.get(bytes, y * tight, tight) }
                synchronized(lock) { raw = bytes; rawSeq++; lock.notifyAll() }
            } catch (t: Throwable) {
                Logbook.log("[Cảnh báo] Lỗi đọc khung hình: ${t.message}")
            } finally { img.close() }
        }
        r.setOnImageAvailableListener({ rd ->
            val wait = 40L - (SystemClock.uptimeMillis() - lastCopyAt)
            if (wait <= 0L || raw == null) {
                drainLatest(rd)
            } else if (!drainScheduled) {
                // Coalesce high-refresh frames (e.g. 120Hz S25 FE) without dropping the final settled frame.
                drainScheduled = true
                h.postDelayed({ drainScheduled = false; drainLatest(rd) }, wait)
            }
        }, h)
        val dpi = (resources.displayMetrics.densityDpi * capW / screenW.toFloat()).roundToInt().coerceAtLeast(80)
        display = try {
            mp.createVirtualDisplay("tgn-auto", capW, capH, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
        } catch (t: Throwable) {
            Logbook.log("[Lỗi] Không tạo được màn hình ảo: ${t.message}"); null
        }
        return display != null
    }

    private fun stopCapture() {
        try { display?.release() } catch (_: Throwable) {}
        display = null
        try { reader?.close() } catch (_: Throwable) {}
        reader = null
        try { projection?.stop() } catch (_: Throwable) {}
        projection = null
        thread?.quitSafely(); thread = null
        synchronized(lock) { raw = null; cached = null }
    }

    /** Latest frame newer than [afterSeq], waiting up to [timeoutMs]; null only if nothing was ever captured. */
    private fun grab(afterSeq: Long, timeoutMs: Long): Frame? {
        val end = SystemClock.uptimeMillis() + timeoutMs
        val bytes: ByteArray; val seq: Long
        synchronized(lock) {
            while (rawSeq <= afterSeq || raw == null) {
                val left = end - SystemClock.uptimeMillis()
                if (left <= 0) break
                try { lock.wait(left) } catch (_: InterruptedException) { break }
            }
            cached?.let { if (it.seq == rawSeq) return it.withMask() }
            bytes = raw ?: return null
            seq = rawSeq
        }
        val px = IntArray(capW * capH)
        var k = 0
        for (i in px.indices) {
            val r = bytes[k].toInt() and 0xFF; val g = bytes[k + 1].toInt() and 0xFF; val b = bytes[k + 2].toInt() and 0xFF
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            k += 4
        }
        val f = Frame(capW, capH, px, seq)
        synchronized(lock) { if (seq >= (cached?.seq ?: -1L)) cached = f }
        return f.withMask()
    }

    private fun Frame.withMask(): Frame {
        maskRef = overlay?.bubbleRect()?.let { r ->
            val k = Frame.REF_W / screenW.toFloat()
            RectI((r.left * k).toInt() - 6, (r.top * k).toInt() - 6, (r.right * k).toInt() + 6, (r.bottom * k).toInt() + 6)
        }
        return this
    }

    private fun refToScreen(p: PointF2): PointF {
        val k = screenW / Frame.REF_W.toFloat()
        return PointF(
            (p.x * k).coerceIn(1f, (screenW - 2).toFloat()),
            (p.y * k).coerceIn(1f, (screenH - 2).toFloat()),
        )
    }

    // ------------------------------------------------------------------ device for the bots

    private inner class PhoneDevice : Device {
        private var consecutiveTouchFails = 0

        private suspend fun gate() {
            while (paused) delay(150L)
            if (AutoTouchService.instance == null) throw StopBot("Trợ năng đã tắt — bật lại trong Cài đặt › Trợ năng")
        }

        private fun checkTouch(ok: Boolean, kind: String): Boolean {
            if (ok) {
                consecutiveTouchFails = 0
                return true
            }
            consecutiveTouchFails++
            Logbook.log("[Cảnh báo] Thao tác $kind thất bại ($consecutiveTouchFails/5)")
            if (consecutiveTouchFails >= 5) {
                throw StopBot("Trợ năng không chạm được màn hình (bị hệ thống chặn) — tắt rồi bật lại Trợ năng")
            }
            return false
        }

        override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame {
            gate()
            return withContext(Dispatchers.Default) { grab(afterSeq, timeoutMs) }
                ?: throw StopBot("Không nhận được hình ảnh màn hình")
        }

        private fun hitsBubble(p: PointF): Boolean = overlay?.bubbleRect()?.contains(p.x.toInt(), p.y.toInt()) == true

        override suspend fun tap(p: PointF2, holdMs: Long): Boolean {
            gate()
            val s = refToScreen(p)
            if (hitsBubble(s)) { overlay?.moveBubbleAway(); delay(350L) }
            return checkTouch(AutoTouchService.instance?.tap(s.x, s.y, holdMs) ?: false, "chạm")
        }

        override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean {
            gate()
            val pts = points.map { refToScreen(it) }
            if (pts.any { hitsBubble(it) }) { overlay?.moveBubbleAway(); delay(350L) }
            return checkTouch(AutoTouchService.instance?.drag(pts, moveMs, holdStartMs, holdEndMs) ?: false, "kéo")
        }

        override suspend fun uncover() { overlay?.moveBubbleAway(); delay(350L) }
    }

    // ------------------------------------------------------------------ runner

    private fun loadAnchor(): FarmVision {
        val bmp = assets.open("farm_anchor.png").use { BitmapFactory.decodeStream(it) }
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return FarmVision(bmp.width, bmp.height, px)
    }

    private fun startBot(mode: Mode) {
        if (!AutoTouchService.isRunning()) {
            Live.update { it.copy(phase = Phase.ERROR, error = "Chưa bật Trợ năng cho TGN Auto", status = "Chưa bật Trợ năng") }
            Logbook.log("[Lỗi] Chưa bật Trợ năng")
            return
        }
        val refH = (screenH * 1080f / screenW).roundToInt()
        mode.unsupportedReason(refH)?.let { why ->
            Live.update { it.copy(phase = Phase.ERROR, error = why, status = why) }
            Logbook.log("[Dừng] $why")
            return
        }
        job?.cancel()
        paused = false
        val now = System.currentTimeMillis()
        Live.update { it.copy(mode = mode, phase = Phase.WORKING, error = null, status = "Đang khởi động…", startedAt = now) }
        val minSeq = synchronized(lock) { cached = null; rawSeq }
        overlay?.collapse(animate = false)
        job = scope.launch {
            delay(200L) // let WindowManager finish removing the overlay card before capturing
            withContext(Dispatchers.Default) { grab(minSeq, 1200L) }
            try {
                when (mode) {
                    Mode.FARM -> runFarm()
                    Mode.MERGE -> runMerge()
                    Mode.INTEL -> runIntel()
                    Mode.SIEGE -> runSiege()
                    Mode.NONE -> {}
                }
                Live.update { it.copy(mode = Mode.NONE, phase = Phase.IDLE) }
            } catch (_: CancellationException) {
            } catch (s: StopBot) {
                Logbook.log("[Dừng] ${s.message}")
                Live.update { it.copy(mode = Mode.NONE, phase = Phase.ERROR, error = s.message, status = s.message ?: "Đã dừng") }
            } catch (t: Throwable) {
                Logbook.log("[Lỗi] ${t.javaClass.simpleName}: ${t.message}")
                Live.update { it.copy(mode = Mode.NONE, phase = Phase.ERROR, error = t.message ?: t.javaClass.simpleName, status = "Lỗi — đã dừng") }
            }
        }
    }

    private suspend fun runFarm() {
        val bot = FarmBot(PhoneDevice(), loadAnchor(), { SettingsStore.get(this).farm })
        val status: (String) -> Unit = { s -> Live.update { it.copy(status = s, phase = Phase.WORKING) } }
        var failures = 0
        while (scope.isActive) {
            try {
                val rep = bot.round(status)
                failures = 0
                Live.update { t ->
                    t.copy(
                        harvested = t.harvested + rep.harvested,
                        planted = t.planted + rep.planted,
                        farmRounds = t.farmRounds + 1,
                        plots = rep.plots.map { PlotView(it.key, it.state.name, it.likelyRipe) },
                        farmSummary = rep.note,
                    )
                }
            } catch (s: StopBot) {
                throw s
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (++failures >= 3) throw t
                Logbook.log("[Nông trại] Lỗi tạm thời: ${t.message} — thử lại")
            }
            val wait = SettingsStore.get(this).farm.intervalSec
            for (left in wait downTo 1) {
                Live.update { it.copy(phase = Phase.WAITING, status = "Vòng tiếp sau ${left}s • ${it.farmSummary}") }
                delay(1000L)
            }
        }
    }

    private suspend fun runMerge() {
        val bot = MergeBot(PhoneDevice(), MergeVision(), { SettingsStore.get(this).merge })
        runBot<MergeBot.Stats>(Mode.MERGE, { s, o, w -> bot.run(s, o, w) }) { base, t, st ->
            t.copy(
                merges = base.merges + st.merges, orders = base.orders + st.orders, spawns = base.spawns + st.spawns,
                mergeSummary = "+${st.merges} gộp (${st.webs} mạng nhện) • +${st.orders} đơn • ${st.actions} thao tác",
            )
        }
    }

    private suspend fun runIntel() {
        val bot = IntelBot(PhoneDevice(), IntelVision(), { SettingsStore.get(this).intel })
        runBot<IntelBot.Stats>(Mode.INTEL, { s, o, w -> bot.run(s, o, w) }) { base, t, st ->
            t.copy(
                intelDispatched = base.intelDispatched + st.dispatched,
                intelClaimed = base.intelClaimed + st.claimed,
                intelSummary = "+${st.dispatched} xuất quân • +${st.claimed} nhận thưởng",
            )
        }
    }

    private suspend fun runSiege() {
        val bot = SiegeBot(PhoneDevice(), SiegeVision(), { SettingsStore.get(this).siege })
        runBot<SiegeBot.Stats>(Mode.SIEGE, { s, o, w -> bot.run(s, o, w) }) { base, t, st ->
            t.copy(
                siegeDispatched = base.siegeDispatched + st.dispatched,
                siegeChests = base.siegeChests + st.chests,
                siegeSummary = "+${st.dispatched} xuất quân • +${st.chests} rương",
            )
        }
    }

    /** Runs one bot to completion, adding its stats on top of the counters it started from. */
    private suspend fun <S> runBot(
        mode: Mode,
        run: suspend (status: (String) -> Unit, onStats: (S) -> Unit, waiting: (Boolean) -> Unit) -> Unit,
        apply: (base: Telemetry, cur: Telemetry, stats: S) -> Telemetry,
    ) {
        val base = Live.get()
        run(
            { s -> Live.update { it.copy(status = s) } },
            { st -> Live.update { apply(base, it, st) } },
            { w -> Live.update { it.copy(phase = if (w) Phase.WAITING else Phase.WORKING) } },
        )
        val sum = Live.get().summary(mode)
        Logbook.log("[${mode.title}] Xong: $sum")
        Live.update { it.copy(status = "${mode.title} xong • $sum") }
    }

    private fun stopBot(reason: String) {
        job?.cancel(); job = null
        paused = false
        Live.update { it.copy(mode = Mode.NONE, phase = Phase.IDLE, status = reason) }
    }

    /** What the bubble can ask for. */
    inner class Controller {
        fun start(mode: Mode) = startBot(mode)
        fun stop() = stopBot("Đã dừng")
        fun pause(p: Boolean) { paused = p }
        fun quit() = stopSelf()
        /** Latest captured screen, for the overlay's glass; null before the first frame. */
        fun snapshot(): Bitmap? = grab(-1L, 0L)?.let { Bitmap.createBitmap(it.px, it.width, it.height, Bitmap.Config.ARGB_8888) }
        fun openApp(mode: Mode = Mode.NONE) {
            startActivity(
                Intent(this@ScreenCaptureService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MainActivity.EXTRA_MODE, mode.name)
            )
        }
        val context: Context get() = this@ScreenCaptureService
    }

    override fun onDestroy() {
        Live.unlisten(onLiveNotif)
        job?.cancel()
        scope.cancel()
        overlay?.hide(); overlay = null
        stopCapture()
        if (instance === this) instance = null
        Live.update { it.copy(serviceOn = false, mode = Mode.NONE, phase = Phase.IDLE, status = "Bong bóng đã tắt") }
        Logbook.log("[Dịch vụ] Đã tắt")
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.autoproduce.waterworld.START"
        const val ACTION_STOP = "com.autoproduce.waterworld.STOP"
        const val ACTION_STOP_BOT = "com.autoproduce.waterworld.STOP_BOT"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "tgn_auto"
        private const val NOTIF_ID = 1001
        private const val CAPTURE_SHORT_SIDE = 540f

        @Volatile var instance: ScreenCaptureService? = null
            private set

        fun controller(): Controller? = instance?.Controller()
    }
}
