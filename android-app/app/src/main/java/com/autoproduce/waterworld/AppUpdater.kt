package com.autoproduce.waterworld

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: String,
    val forceUpdate: Boolean,
)

/**
 * Zero-dependency OTA updater supporting both custom `version.json` manifests
 * and GitHub Releases (`https://github.com/<owner>/<repo>`).
 */
object AppUpdater {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 5

    fun normalizeUpdateUrl(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("Link cập nhật phải bắt đầu bằng https://")
        }
        val ghRepoRegex = Regex(
            "^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?(?:/(?:releases(?:/latest)?)?)?/?$",
            RegexOption.IGNORE_CASE,
        )
        val match = ghRepoRegex.matchEntire(trimmed)
        if (match != null) {
            val owner = match.groupValues[1]
            val repo = match.groupValues[2]
            return "https://api.github.com/repos/$owner/$repo/releases/latest"
        }
        return trimmed
    }

    private fun openHttpsConnection(urlStr: String): HttpURLConnection {
        if (!urlStr.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("Chỉ cho phép tải từ liên kết HTTPS an toàn.")
        }
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "TheGioiNuocTool/${BuildConfig.VERSION_NAME}")
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/json")
        return conn
    }

    private fun fetchStringFollowingRedirects(startUrl: String): String {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val conn = openHttpsConnection(currentUrl)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Lỗi chuyển hướng (HTTP $code)")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Máy chủ trả về HTTP $code")
                }
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Quá nhiều lần chuyển hướng HTTP.")
    }

    private fun compareSemVer(remote: String, current: String): Int {
        val rParts = remote.trim().trimStart('v', 'V').split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val cParts = current.trim().trimStart('v', 'V').split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv != cv) return rv.compareTo(cv)
        }
        return 0
    }

    suspend fun checkForUpdate(
        rawUrl: String,
        currentVersionCode: Int,
        currentVersionName: String,
    ): UpdateInfo? = withContext(Dispatchers.IO) {
        val normalized = normalizeUpdateUrl(rawUrl)
        val body = fetchStringFollowingRedirects(normalized)
        val obj = JSONObject(body)

        // Schema A: GitHub Releases API (`tag_name` + `assets`)
        if (obj.has("tag_name") && obj.has("assets")) {
            val tagName = obj.optString("tag_name", "").trim()
            val remoteName = tagName.trimStart('v', 'V').ifEmpty { "0.0.0" }
            val releaseNotes = obj.optString("body", "").trim()

            // Optional `versionCode: 11` embedded in release notes
            val vcMatch = Regex("versionCode\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE).find(releaseNotes)
            val remoteCode = vcMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0

            val isNewer = if (remoteCode > 0) {
                remoteCode > currentVersionCode
            } else {
                compareSemVer(remoteName, currentVersionName) > 0
            }
            if (!isNewer) return@withContext null

            val assets = obj.getJSONArray("assets")
            var apkUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "").trim()
                    break
                }
            }
            if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                throw IllegalStateException("Release trên GitHub chưa đính kèm file .apk HTTPS hợp lệ.")
            }
            val shaMatch = Regex("sha256\\s*[:=]\\s*([0-9a-fA-F]{64})", RegexOption.IGNORE_CASE).find(releaseNotes)
            val sha = shaMatch?.groupValues?.get(1)?.lowercase() ?: ""
            return@withContext UpdateInfo(
                versionCode = if (remoteCode > 0) remoteCode else currentVersionCode + 1,
                versionName = remoteName,
                apkUrl = apkUrl,
                sha256 = sha,
                changelog = releaseNotes.ifBlank { "Bản cập nhật mới v$remoteName trên GitHub Releases." },
                forceUpdate = false,
            )
        }

        // Schema B: Custom `version.json`
        val remoteCode = obj.optInt("versionCode", 0)
        val remoteName = obj.optString("versionName", "").trim()
        val apkUrl = obj.optString("apkUrl", "").trim()
        val sha256 = obj.optString("sha256", "").trim().lowercase()
        val changelog = obj.optString("changelog", "").trim()
        val forceUpdate = obj.optBoolean("forceUpdate", false)

        if (remoteCode <= 0 || remoteName.isEmpty() || apkUrl.isEmpty()) {
            throw IllegalStateException("File version.json thiếu trường versionCode / versionName / apkUrl.")
        }
        if (!apkUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalStateException("apkUrl trong version.json phải là https://.")
        }
        if (remoteCode <= currentVersionCode) return@withContext null

        UpdateInfo(
            versionCode = remoteCode,
            versionName = remoteName,
            apkUrl = apkUrl,
            sha256 = sha256,
            changelog = changelog.ifBlank { "Có bản cập nhật mới v$remoteName." },
            forceUpdate = forceUpdate,
        )
    }

    suspend fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val partFile = File(updatesDir, "update.apk.part")
        val finalFile = File(updatesDir, "update.apk")
        if (partFile.exists()) partFile.delete()

        var currentUrl = info.apkUrl
        var conn: HttpURLConnection? = null
        try {
            var opened = false
            for (hop in 0..MAX_REDIRECTS) {
                val c = openHttpsConnection(currentUrl)
                c.setRequestProperty("Accept", "application/vnd.android.package-archive, application/octet-stream, */*")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) throw IllegalStateException("Lỗi chuyển hướng tải APK (HTTP $code)")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                if (code !in 200..299) {
                    c.disconnect()
                    throw IllegalStateException("Không tải được APK (HTTP $code)")
                }
                conn = c
                opened = true
                break
            }
            if (!opened || conn == null) {
                throw IllegalStateException("Quá nhiều chuyển hướng khi tải APK.")
            }

            val totalBytes = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                        if (pct != lastPct || (pct < 0 && downloaded % (128 * 1024) < buf.size)) {
                            lastPct = pct
                            onProgress(pct, downloaded, totalBytes)
                        }
                    }
                }
            }

            if (info.sha256.isNotBlank()) {
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(info.sha256, ignoreCase = true)) {
                    partFile.delete()
                    throw IllegalStateException("Mã SHA-256 không khớp — file tải về có thể bị hỏng!")
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            onProgress(100, downloaded, totalBytes.coerceAtLeast(downloaded))
            finalFile
        } finally {
            conn?.disconnect()
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }
}
