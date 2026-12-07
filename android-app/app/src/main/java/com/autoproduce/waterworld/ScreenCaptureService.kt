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
import android.graphics.PixelFormat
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
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class ScreenCaptureService : Service(), FrameSource {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var workerJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Object()
    private var latestBitmap: Bitmap? = null
    private val seqCounter = AtomicLong(0L)

    private lateinit var vision: FactoryVision
    private lateinit var engine: ProductionEngine
    private var overlay: FloatingOverlay? = null

    private var screenW = 1080
    private var screenH = 2340
    private var screenDensity = 440

    override val frameSeq: Long
        get() = seqCounter.get()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        notifyServiceState(true)
        vision = FactoryVision(this)
        engine = ProductionEngine(
            frameSource = this,
            vision = vision,
            settingsProvider = { BotConfig.load(this) },
            onStatus = { status ->
                overlay?.updateStatus(status)
                BotTelemetry.update { it.copy(statusLine = status) }
            },
        )
        resolveRealScreenMetrics()
    }

    private fun resolveRealScreenMetrics() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            screenW = bounds.width()
            screenH = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            screenW = dm.widthPixels
            screenH = dm.heightPixels
            screenDensity = dm.densityDpi
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                startForegroundWithNotification()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    BotLogger.log("[Lỗi] Thiếu quyền MediaProjection.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startProjection(resultCode, resultData)
                showOverlay()
                BotLogger.log("[Dịch vụ] Sẵn sàng (${screenW}x${screenH}) • Bảo vệ Kim Cương: BẬT.")
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Thế Giới Nước Tool — Đọc Màn Hình",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(ch)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Thế Giới Nước Tool đang sẵn sàng")
            .setContentText("Dùng thanh nổi để tự động sản xuất • Không dùng Kim Cương")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        stopProjection()

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: run {
            BotLogger.log("[Lỗi] Không thể khởi tạo MediaProjection.")
            stopSelf()
            return
        }
        mediaProjection = projection

        val ht = HandlerThread("ScreenCaptureThread").apply { start() }
        captureThread = ht
        val handler = Handler(ht.looper)
        captureHandler = handler

        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    BotLogger.log("[Dịch vụ] MediaProjection đã dừng.")
                    stopSelf()
                }
            },
            handler,
        )

        val reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener(
            { r ->
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * screenW
                    val paddedWidth = screenW + rowPadding / pixelStride

                    val paddedBmp = Bitmap.createBitmap(paddedWidth, screenH, Bitmap.Config.ARGB_8888)
                    paddedBmp.copyPixelsFromBuffer(buffer)

                    val tightBmp = if (paddedWidth == screenW) {
                        paddedBmp
                    } else {
                        Bitmap.createBitmap(paddedBmp, 0, 0, screenW, screenH).also {
                            paddedBmp.recycle()
                        }
                    }

                    synchronized(frameLock) {
                        val old = latestBitmap
                        latestBitmap = tightBmp
                        seqCounter.incrementAndGet()
                        frameLock.notifyAll()
                        old?.recycle()
                    }
                } catch (t: Throwable) {
                    BotLogger.log("[Cảnh báo] Lỗi đọc frame: ${t.message}")
                } finally {
                    image.close()
                }
            },
            handler,
        )

        virtualDisplay = projection.createVirtualDisplay(
            "AutoProduceDisplay",
            screenW,
            screenH,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )
    }

    private fun showOverlay() {
        overlay?.hide()
        overlay = FloatingOverlay(
            context = this,
            onStartLoop = { startWorker(loop = true) },
            onRunOnce = { startWorker(loop = false) },
            onStop = { stopWorker("Đã dừng theo yêu cầu") },
            onCloseService = { stopSelf() },
        ).also { it.show() }
    }

    private fun startWorker(loop: Boolean) {
        if (!AutoTouchService.isRunning()) {
            val msg = "Chưa bật quyền Trợ năng!"
            BotLogger.log("[Lỗi] $msg")
            overlay?.updateStatus(msg)
            return
        }
        workerJob?.cancel()
        overlay?.setRunningState(true)
        BotTelemetry.update { it.copy(isRunning = true) }
        workerJob = serviceScope.launch {
            try {
                if (loop) {
                    var cycle = 0
                    while (isActive) {
                        cycle++
                        BotLogger.log("--- Chu kỳ #$cycle ---")
                        engine.runSingleCycle()
                        val waitSec = BotConfig.load(this@ScreenCaptureService).loopIntervalSec
                        for (rem in waitSec downTo 1) {
                            if (!isActive) break
                            val snap = BotTelemetry.snapshot()
                            val extras = buildString {
                                if (snap.totalMerges > 0) append(" • 🧩+${snap.totalMerges}")
                                if (snap.totalCrafted > 0) append(" • 🏭+${snap.totalCrafted}")
                                if (snap.totalSalvages > 0) append(" • 🤿${snap.totalSalvages}")
                                if (snap.totalTrashCollected > 0) append(" • 🧹${snap.totalTrashCollected}")
                            }
                            val status = "Nghỉ ${rem}s$extras"
                            overlay?.updateStatus(status)
                            BotTelemetry.update { it.copy(statusLine = status) }
                            delay(1000L)
                        }
                    }
                } else {
                    engine.runSingleCycle()
                }
            } catch (_: CancellationException) {
                BotLogger.log("[Dừng] Đã hủy phiên chạy.")
            } catch (t: Throwable) {
                val err = t.message ?: t.javaClass.simpleName
                BotLogger.log("[DỪNG AN TOÀN] $err")
                overlay?.updateStatus("Dừng: ${err.take(36)}")
                BotTelemetry.update { it.copy(statusLine = "Dừng: $err") }
            } finally {
                overlay?.setRunningState(false)
                BotTelemetry.update { it.copy(isRunning = false) }
            }
        }
    }

    private fun stopWorker(reason: String) {
        workerJob?.cancel()
        workerJob = null
        overlay?.setRunningState(false)
        overlay?.updateStatus(reason)
        BotTelemetry.update { it.copy(isRunning = false, statusLine = reason) }
    }

    override fun getLatestFrameCopy(): Bitmap? {
        synchronized(frameLock) {
            val bmp = latestBitmap ?: return null
            if (bmp.isRecycled) return null
            return bmp.copy(Bitmap.Config.ARGB_8888, false)
        }
    }

    override suspend fun waitUntil(
        timeoutMs: Long,
        minSeq: Long,
        predicate: (Bitmap) -> Boolean,
    ): Pair<Boolean, Bitmap?> = withContext(Dispatchers.IO) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var nextSeq = maxOf(minSeq + 1, 1L)
        var lastChecked: Bitmap? = null

        if (seqCounter.get() >= nextSeq) {
            getLatestFrameCopy()?.let { snap ->
                if (predicate(snap)) return@withContext true to snap
                lastChecked = snap
                nextSeq = seqCounter.get() + 1
            }
        }

        while (SystemClock.elapsedRealtime() < deadline) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) break

            val candidate: Bitmap? = synchronized(frameLock) {
                if (seqCounter.get() < nextSeq) {
                    try {
                        frameLock.wait(minOf(remaining, 100L))
                    } catch (_: InterruptedException) {
                    }
                }
                if (seqCounter.get() >= nextSeq && latestBitmap != null && !latestBitmap!!.isRecycled) {
                    nextSeq = seqCounter.get() + 1
                    latestBitmap!!.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    null
                }
            }

            if (candidate != null) {
                lastChecked?.recycle()
                if (predicate(candidate)) {
                    return@withContext true to candidate
                }
                lastChecked = candidate
            }
        }

        val finalSnap = lastChecked ?: getLatestFrameCopy()
        val matched = finalSnap != null && predicate(finalSnap)
        matched to finalSnap
    }

    private fun stopProjection() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        synchronized(frameLock) {
            latestBitmap?.recycle()
            latestBitmap = null
        }
    }

    override fun onDestroy() {
        workerJob?.cancel()
        serviceScope.cancel()
        overlay?.hide()
        overlay = null
        stopProjection()
        isRunning = false
        BotTelemetry.update { it.copy(isRunning = false, statusLine = "Đã tắt thanh nổi") }
        notifyServiceState(false)
        BotLogger.log("[Dịch vụ] Đã tắt hoàn toàn.")
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.autoproduce.waterworld.START"
        const val ACTION_STOP = "com.autoproduce.waterworld.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "auto_produce_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        private val stateListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

        fun addStateListener(l: (Boolean) -> Unit) {
            stateListeners.add(l)
            l(isRunning)
        }

        fun removeStateListener(l: (Boolean) -> Unit) {
            stateListeners.remove(l)
        }

        private fun notifyServiceState(running: Boolean) {
            stateListeners.forEach { it(running) }
        }
    }
}
