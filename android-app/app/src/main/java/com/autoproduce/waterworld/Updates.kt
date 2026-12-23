package com.autoproduce.waterworld

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.PackageInfoCompat
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

enum class UpdateStep { NONE, AVAILABLE, DOWNLOADING, READY, INSTALLING, WRONG_KEY }

data class UpdateState(val step: UpdateStep = UpdateStep.NONE, val info: UpdateInfo? = null, val percent: Int = -1)

/**
 * Gets a new version ready before bothering anyone: checks, downloads on Wi-Fi, verifies, and only then shows
 * a card (and one notification per version). Installing takes one tap; the app reopens itself afterwards.
 */
object Updates {
    private const val PREFS = "updates"
    private const val CHANNEL = "tgn_updates"
    private const val NOTIF_ID = 4202
    private const val JOB_ID = 4203
    private const val RECHECK_MS = 30 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val listeners = CopyOnWriteArrayList<(UpdateState) -> Unit>()
    @Volatile private var lastCheck = 0L
    @Volatile private var askedAt = 0L
    /** While the app is on screen its card says it all; no notification. */
    @Volatile var visible = false
    @Volatile var state = UpdateState()
        private set(v) { field = v; listeners.forEach { it(v) } }

    fun listen(l: (UpdateState) -> Unit) { listeners.add(l) }
    fun unlisten(l: (UpdateState) -> Unit) { listeners.remove(l) }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun file(c: Context) = File(c.cacheDir, "updates/update.apk")

    // ------------------------------------------------------------------ check & download

    /** [onResult] gets null when a check went through, with [state] telling the outcome, or the error text. */
    fun check(ctx: Context, manual: Boolean, onResult: (String?) -> Unit = {}): Job? {
        val c = ctx.applicationContext
        if (!manual && System.currentTimeMillis() - lastCheck < RECHECK_MS) return null
        return scope.launch {
            lock.withLock {
                try {
                    if (state.step == UpdateStep.INSTALLING) return@withLock
                    restore(c)
                    val s = SettingsStore.get(c)
                    val info = AppUpdater.checkForUpdate(s.updateUrl.trim(), BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
                    lastCheck = System.currentTimeMillis()
                    onResult(null)
                    when {
                        info == null -> forget(c)
                        info.versionCode == state.info?.versionCode && info.sha256 == state.info?.sha256 &&
                            state.step in setOf(UpdateStep.READY, UpdateStep.WRONG_KEY) -> {}
                        c.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered -> state = UpdateState(UpdateStep.AVAILABLE, info)
                        else -> fetch(c, info)
                    }
                    if (state.step == UpdateStep.READY) notifyReady(c)
                } catch (t: Throwable) {
                    Logbook.log("[Cập nhật] ${t.message}")
                    onResult(t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    /** Asked for by the user, so mobile data is fine. */
    fun download(ctx: Context) {
        val c = ctx.applicationContext
        val info = state.info ?: return
        scope.launch { lock.withLock { if (state.step == UpdateStep.AVAILABLE) try { fetch(c, info) } catch (t: Throwable) { Logbook.log("[Cập nhật] ${t.message}") } } }
    }

    private suspend fun fetch(c: Context, info: UpdateInfo) {
        state = UpdateState(UpdateStep.DOWNLOADING, info)
        try {
            val apk = AppUpdater.downloadApk(c, info) { pct, _, _ -> state = UpdateState(UpdateStep.DOWNLOADING, info, pct) }
            settle(c, apk, info)
            prefs(c).edit().putString("info", encode(info)).apply()
        } catch (t: Throwable) {
            state = UpdateState(UpdateStep.AVAILABLE, info)
            throw t
        }
    }

    /** A version downloaded earlier, possibly by the background job in another process life. */
    private fun restore(c: Context) {
        if (state.step != UpdateStep.NONE) return
        val info = prefs(c).getString("info", null)?.let { decode(it) } ?: return
        val apk = file(c)
        if (info.versionCode <= BuildConfig.VERSION_CODE || !apk.isFile || !hashOk(apk, info)) { forget(c); return }
        try { settle(c, apk, info) } catch (_: Throwable) { forget(c) }
    }

    fun restoreAsync(ctx: Context) { val c = ctx.applicationContext; scope.launch { lock.withLock { restore(c) } } }

    private fun forget(c: Context) {
        file(c).delete()
        prefs(c).edit().remove("info").apply()
        state = UpdateState()
    }

    private fun settle(c: Context, apk: File, info: UpdateInfo) {
        @Suppress("DEPRECATION")
        val a = c.packageManager.getPackageArchiveInfo(apk.path, sigFlags()) ?: error("File APK bị hỏng")
        check(a.packageName == c.packageName) { "File tải về là app khác" }
        check(PackageInfoCompat.getLongVersionCode(a) > BuildConfig.VERSION_CODE) { "File tải về không phải bản mới hơn" }
        @Suppress("DEPRECATION")
        val mine = signers(c.packageManager.getPackageInfo(c.packageName, sigFlags()))
        val ok = canReplace(mine, signers(a))
        if (!ok) Logbook.log("[Cập nhật] Khóa ký khác bản đang cài")
        state = UpdateState(if (ok) UpdateStep.READY else UpdateStep.WRONG_KEY, info)
    }

    /** Unreadable signers are no verdict: Android itself checks again when installing. */
    internal fun canReplace(installed: Set<String>, incoming: Set<String>) =
        installed.isEmpty() || incoming.isEmpty() || installed.any { it in incoming }

    @Suppress("DEPRECATION")
    private fun sigFlags() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    @SuppressLint("NewApi")
    private fun signers(p: PackageInfo): Set<String> {
        val s = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else null) ?: p.signatures ?: return emptySet()
        return s.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun hashOk(f: File, info: UpdateInfo) =
        info.sha256.isBlank() || hex(MessageDigest.getInstance("SHA-256").digest(f.readBytes())).equals(info.sha256, true)

    private fun encode(i: UpdateInfo) = JSONObject().put("versionCode", i.versionCode).put("versionName", i.versionName)
        .put("apkUrl", i.apkUrl).put("sha256", i.sha256).put("changelog", i.changelog).put("forceUpdate", i.forceUpdate).toString()

    private fun decode(s: String): UpdateInfo? = try {
        JSONObject(s).run { UpdateInfo(getInt("versionCode"), getString("versionName"), optString("apkUrl"), optString("sha256"), optString("changelog"), optBoolean("forceUpdate")) }
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ install

    /**
     * Android 12+ may replace the app without asking, through a session. Older versions always ask, and MIUI there
     * blocks sessions outright, so they get the system installer.
     */
    fun install(ctx: Context) {
        val c = ctx.applicationContext
        val info = state.info ?: return
        if (state.step != UpdateStep.READY) return
        state = UpdateState(UpdateStep.INSTALLING, info)
        scope.launch {
            try {
                val apk = file(c)
                if (!apk.isFile || !hashOk(apk, info)) { forget(c); state = UpdateState(UpdateStep.AVAILABLE, info); return@launch }
                // commit(): the process may be gone the next moment
                prefs(c).edit().putInt("installing", info.versionCode).commit()
                if (Build.VERSION.SDK_INT < 31) { settleAgain(c); AppUpdater.installApk(c, apk); return@launch }
                val pi = c.packageManager.packageInstaller
                pi.mySessions.forEach { try { pi.abandonSession(it.sessionId) } catch (_: Exception) {} }
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(c.packageName)
                    setSize(apk.length())
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("base.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val back = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    s.commit(back.intentSender)
                }
            } catch (t: Throwable) {
                failed(c, t.message)
            }
        }
    }

    internal fun onStatus(c: Context, i: Intent) {
        val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return failed(c, "Hệ thống không mở được trang cài")
                askedAt = SystemClock.elapsedRealtime()
                try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { failed(c, t.message) }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            // Nobody cancels within a second: that is the vendor's installer refusing sessions.
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                if (SystemClock.elapsedRealtime() - askedAt < 1000) failed(c, msg) else { Logbook.log("[Cập nhật] Đã hủy cài"); settleAgain(c) }
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> { Logbook.log("[Cập nhật] $msg"); state = state.copy(step = UpdateStep.WRONG_KEY) }
            else -> failed(c, "$status $msg")
        }
    }

    /** Some vendor systems refuse sessions: fall back to the plain system installer, which the user can always complete. */
    private fun failed(c: Context, why: String?) {
        Logbook.log("[Cập nhật] Lỗi cài: $why")
        settleAgain(c)
        if (visible) try { AppUpdater.installApk(c, file(c)) } catch (t: Throwable) { Logbook.log("[Cập nhật] ${t.message}") }
    }

    private fun settleAgain(c: Context) { state = state.info?.let { UpdateState(UpdateStep.READY, it) } ?: UpdateState() }

    /** True once, when this is the version we asked to install. */
    private fun endInstall(c: Context): Boolean {
        if (prefs(c).getInt("installing", 0) != BuildConfig.VERSION_CODE) return false
        prefs(c).edit().remove("installing").apply()
        return true
    }

    /** The system's question can be dismissed without any answer reaching us. */
    fun resumed(c: Context) {
        endInstall(c)
        if (state.step == UpdateStep.INSTALLING && c.packageManager.packageInstaller.mySessions.none { it.isActive }) settleAgain(c)
    }

    /**
     * First run of the new version: come back to where the user was. MIUI withholds MY_PACKAGE_REPLACED from apps
     * without autostart, so the accessibility service, which the system rebinds by itself, calls this too.
     */
    internal fun onReplaced(c: Context) {
        if (!endInstall(c)) return
        notify(c, "Đã cập nhật ${BuildConfig.VERSION_NAME}")
        // Allowed for apps that may draw over others; where it is not, the notification leads back.
        try { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ notification & background check

    private fun notifyReady(c: Context) {
        val info = state.info ?: return
        if (visible || prefs(c).getInt("notified", 0) == info.versionCode) return
        prefs(c).edit().putInt("notified", info.versionCode).apply()
        notify(c, "Bản ${info.versionName} đã sẵn sàng cài")
    }

    private fun notify(c: Context, title: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cập nhật", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentIntent(open).setAutoCancel(true).build()
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) {}
    }

    fun clearNotification(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)

    fun schedule(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java)
        if (!SettingsStore.get(c).autoCheckUpdates) { js.cancel(JOB_ID); return }
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, UpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(12 * 3600_000L).build())
    }
}

class UpdateJob : JobService() {
    private var job: Job? = null
    override fun onStartJob(p: JobParameters): Boolean {
        job = Updates.check(this, manual = false) ?: return false
        job?.invokeOnCompletion { jobFinished(p, false) }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { job?.cancel(); return true }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updates.onReplaced(c) else Updates.onStatus(c, i)
    }
}
