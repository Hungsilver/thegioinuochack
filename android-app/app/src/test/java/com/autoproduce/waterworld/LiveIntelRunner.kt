package com.autoproduce.waterworld

import com.autoproduce.waterworld.bot.Device
import com.autoproduce.waterworld.bot.IntelBot
import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.core.blue
import com.autoproduce.waterworld.core.green
import com.autoproduce.waterworld.core.red
import com.autoproduce.waterworld.data.IntelSettings
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.vision.IntelScreen
import com.autoproduce.waterworld.vision.IntelVision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Gated live runner: executes the exact production [IntelBot] + [IntelVision] on the PC JVM
 * against a real phone over ADB (`LIVE_ADB=192.168.0.105:38747`). Skipped in normal unit test runs.
 */
class LiveIntelRunner {

    @Test fun runLiveIntel() {
        val serial = System.getenv("LIVE_ADB")?.trim().orEmpty()
        Assume.assumeTrue("skip live test (set LIVE_ADB to enable)", serial.isNotEmpty())

        val maxMissions = System.getenv("LIVE_MAX_MISSIONS")?.toIntOrNull() ?: 8
        val timeoutSec = System.getenv("LIVE_TIMEOUT_SEC")?.toIntOrNull() ?: 150
        val outDir = File(System.getenv("LIVE_OUT_DIR")?.ifBlank { null } ?: "build/live_run").apply { mkdirs() }

        val logWriter = PrintWriter(FileWriter(File(outDir, "run.log"), false), true)
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        fun log(line: String) {
            val s = "${fmt.format(Date())}  $line"
            println(s)
            logWriter.println(s)
        }

        val logListener: (List<String>) -> Unit = { lines ->
            lines.lastOrNull()?.let { log("[LOGBOOK] $it") }
        }
        Logbook.listen(logListener)

        val dev = AdbDevice(serial, outDir, ::log)
        val vision = IntelVision()
        val bot = IntelBot(dev, vision, { IntelSettings(maxMissions = maxMissions) })

        var lastStatus = ""
        var lastWaiting: Boolean? = null
        log("=== START LIVE INTEL RUN dev=$serial maxMissions=$maxMissions timeout=${timeoutSec}s ===")

        try {
            val completed = runBlocking {
                withTimeoutOrNull(timeoutSec * 1000L) {
                    bot.run(
                        status = { st ->
                            if (st != lastStatus) {
                                lastStatus = st
                                log("[STATUS] $st")
                            }
                        },
                        onStats = { st ->
                            log("[STATS] dispatched=${st.dispatched} claimed=${st.claimed} waited=${st.waited}")
                        },
                        waiting = { w ->
                            if (w != lastWaiting) {
                                lastWaiting = w
                                log("[WAITING] $w")
                            }
                        },
                    )
                    true
                } ?: false
            }
            dev.captureRaw("final.png")
            log("=== END completed=$completed dispatched=${bot.stats.dispatched} claimed=${bot.stats.claimed} waited=${bot.stats.waited} ===")
        } finally {
            Logbook.unlisten(logListener)
            logWriter.close()
        }
    }

    private class AdbDevice(
        private val serial: String,
        private val outDir: File,
        private val log: (String) -> Unit,
    ) : Device {
        private val visionProbe = IntelVision()
        private var seq = 0L
        private var screenW = Frame.REF_W
        private var screenH = Frame.REF_H
        private var unknownSaved = 0
        private var lastScreen: IntelScreen? = null

        override suspend fun frame(afterSeq: Long, timeoutMs: Long): Frame = withContext(Dispatchers.IO) {
            val png = capturePngBytes()
            val (w, h, px) = decodePng(png)
            screenW = w
            screenH = h
            val f = if (w >= 720) boxDownscale2x(w, h, px, ++seq) else Frame(w, h, px, ++seq)
            val scr = visionProbe.classifyScreen(f)
            if (scr != lastScreen) {
                lastScreen = scr
                log("[SCREEN] $scr (seq=${f.seq})")
            }
            if (scr == IntelScreen.UNKNOWN && unknownSaved < 6) {
                unknownSaved++
                File(outDir, "unknown_${unknownSaved}_seq${f.seq}.png").writeBytes(png)
                log("[SAVED] unknown_${unknownSaved}_seq${f.seq}.png")
            }
            f
        }

        override suspend fun tap(p: PointF2, holdMs: Long): Boolean = withContext(Dispatchers.IO) {
            val sx = (p.x * screenW / Frame.REF_W.toFloat()).roundToInt().coerceIn(0, screenW - 1)
            val sy = (p.y * screenW / Frame.REF_W.toFloat()).roundToInt().coerceIn(0, screenH - 1)
            log("[TAP] ref=(${p.x.toInt()},${p.y.toInt()}) -> px=($sx,$sy)")
            val proc = ProcessBuilder("adb", "-s", serial, "shell", "input", "tap", sx.toString(), sy.toString())
                .redirectErrorStream(true)
                .start()
            proc.waitFor() == 0
        }

        override suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long, holdEndMs: Long): Boolean = false

        fun captureRaw(name: String) {
            try {
                File(outDir, name).writeBytes(capturePngBytes())
            } catch (t: Throwable) {
                log("[WARN] failed to save $name: ${t.message}")
            }
        }

        private fun capturePngBytes(): ByteArray {
            val proc = ProcessBuilder("adb", "-s", serial, "exec-out", "screencap", "-p").start()
            Thread { try { proc.errorStream.readBytes() } catch (_: Throwable) {} }.apply { isDaemon = true; start() }
            val bytes = proc.inputStream.readBytes()
            val code = proc.waitFor()
            if (code != 0 || bytes.size < 100) {
                error("adb screencap failed (exit=$code bytes=${bytes.size})")
            }
            return bytes
        }

        private fun boxDownscale2x(w: Int, h: Int, src: IntArray, frameSeq: Long): Frame {
            val dw = w / 2
            val dh = h / 2
            val dst = IntArray(dw * dh)
            for (y in 0 until dh) {
                val r0 = (y * 2) * w
                val r1 = r0 + w
                val outRow = y * dw
                for (x in 0 until dw) {
                    val sx = x * 2
                    val c00 = src[r0 + sx]
                    val c01 = src[r0 + sx + 1]
                    val c10 = src[r1 + sx]
                    val c11 = src[r1 + sx + 1]
                    val r = (red(c00) + red(c01) + red(c10) + red(c11)) shr 2
                    val g = (green(c00) + green(c01) + green(c10) + green(c11)) shr 2
                    val b = (blue(c00) + blue(c01) + blue(c10) + blue(c11)) shr 2
                    dst[outRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            return Frame(dw, dh, dst, frameSeq)
        }

        private fun decodePng(bytes: ByteArray): Triple<Int, Int, IntArray> =
            ByteArrayInputStream(bytes).use { stream ->
                val img = Class.forName("javax.imageio.ImageIO")
                    .getMethod("read", java.io.InputStream::class.java)
                    .invoke(null, stream) ?: error("ImageIO.read returned null")
                val cls = img.javaClass
                val w = cls.getMethod("getWidth").invoke(img) as Int
                val h = cls.getMethod("getHeight").invoke(img) as Int
                val px = IntArray(w * h)
                cls.getMethod(
                    "getRGB",
                    Int::class.java, Int::class.java, Int::class.java, Int::class.java,
                    IntArray::class.java, Int::class.java, Int::class.java,
                ).invoke(img, 0, 0, w, h, px, 0, w)
                Triple(w, h, px)
            }
    }
}
