package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.FarmSettings
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.Seeds
import com.autoproduce.waterworld.vision.FarmFit
import com.autoproduce.waterworld.vision.FarmScreen
import com.autoproduce.waterworld.vision.FarmVision
import com.autoproduce.waterworld.vision.Plot
import com.autoproduce.waterworld.vision.PlotState
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Farm automation: harvest ripe crops with the sickle and plant empty plots with the configured seeds.
 *
 * Game facts this relies on (verified on device, game v1.2.4):
 *  - Tapping a plot opens the farm drawer and pans the camera. Ripe plot -> sickle drawer,
 *    empty plot -> seed drawer, growing plot -> seed drawer + a timer bubble with a "Tăng Tốc"
 *    (speed-up, costs diamonds) button on the plot. We never tap near that button.
 *  - Seeds only plant when the drawer was opened from an EMPTY plot.
 *  - One smooth drag of the sickle/seed over several plots harvests/plants all of them; the drawer
 *    then closes and the camera stays.
 *  - Grey seed sacks open a "get seeds" shop popup: never touched.
 */
class FarmBot(
    private val dev: Device,
    private val vision: FarmVision,
    private val settings: () -> FarmSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private class Mem(var lastProbe: Long = 0L, var probeSig: IntArray? = null, var plantedAt: Long = 0L, var seed: Int = -1)

    private val mem = HashMap<String, Mem>()
    /** Plot whose growth timer bubble (with the speed-up button) is currently shown. */
    private var tooltipKey: String? = null

    data class Report(val harvested: Int, val planted: Int, val plots: List<Plot>, val note: String)

    suspend fun round(status: (String) -> Unit): Report {
        this.status = status
        status("Đang tìm Nông trại…")
        var (f, fit) = ensureFarm()
        var plots = vision.plots(f, fit)
        var harvested = 0
        var planted = 0

        // ---------------------------------------------------------------- 1. harvest
        val initScr = vision.screen(f)
        if (initScr == FarmScreen.FARM_SICKLE) {
            tooltipKey = null
            status("Đang thu hoạch…")
            harvested += harvest(f)
        } else if (initScr == FarmScreen.FARM_SEEDS) {
            tooltipKey = null
        } else {
            val crops = plots.filter { it.state == PlotState.CROP }
            if (crops.isNotEmpty()) {
                val now = clock()
                val candidates = crops.filter { shouldProbe(it, now) }
                    .sortedBy { mem[it.key]?.lastProbe ?: 0L }
                var probes = 0
                for (cand in candidates) {
                    if (probes >= settings().maxProbes) break
                    val cur = dev.frame()
                    val curFit = vision.locate(cur) ?: break
                    val p = vision.plots(cur, curFit).firstOrNull { it.key == cand.key && it.state == PlotState.CROP } ?: continue
                    val tp = vision.tapPoint(cur, p, curFit.scale) ?: continue
                    if (!tapGuarded(cur, curFit, tp)) continue
                    probes++
                    status("Kiểm tra ô ${label(p.key)}…")
                    waitScreen(cur.seq, 1800L) { it == FarmScreen.FARM_SICKLE || it == FarmScreen.FARM_SEEDS || it == FarmScreen.FARM_OTHER }
                    delay(450L) // camera glide
                    val g = dev.frame()
                    if (vision.screen(g) == FarmScreen.FARM_SICKLE) {
                        tooltipKey = null
                        status("Đang thu hoạch…")
                        harvested += harvest(g)
                        break
                    }
                    mem.getOrPut(p.key) { Mem() }.apply { lastProbe = clock(); probeSig = p.signature }
                    tooltipKey = p.key
                }
            }
        }

        // ---------------------------------------------------------------- 2. plant
        if (settings().autoPlant) planted = plant(status)

        // ---------------------------------------------------------------- 3. tidy up
        closeTooltip()
        f = dev.frame()
        val endFit = vision.locate(f)
        if (endFit != null) { fit = endFit; plots = vision.plots(f, fit) }
        val crop = plots.count { it.state == PlotState.CROP }
        val empty = plots.count { it.state == PlotState.EMPTY }
        val note = buildString {
            append("$crop ô đang trồng, $empty ô trống")
            if (harvested > 0) append(" • thu +$harvested")
            if (planted > 0) append(" • gieo +$planted")
        }
        return Report(harvested, planted, plots, note)
    }

    // -------------------------------------------------------------------- probing

    private fun shouldProbe(p: Plot, now: Long): Boolean {
        val m = mem[p.key] ?: return true
        if (m.lastProbe == 0L) return true
        val since = now - m.lastProbe
        if (since < 45_000L) return false
        val sig = m.probeSig
        if (sig != null && FarmVision.signatureDistance(p.signature, sig) > 14f) return true
        return since > 3 * 60_000L
    }

    // -------------------------------------------------------------------- harvest

    private suspend fun harvest(g: Frame): Int {
        val fit = vision.locate(g) ?: return 0
        val before = vision.plots(g, fit)
        val targets = before.filter { it.state != PlotState.NONE }
            .sortedWith(compareBy({ (it.center.y / 80f).toInt() }, { it.center.x }))
        if (targets.isEmpty()) return 0
        val sickle = vision.sicklePoint(g)
        val path = ArrayList<PointF2>()
        path.add(sickle)
        path.add(sickle + PointF2(0f, -140f))
        targets.forEach { path.add(it.center + PointF2(0f, 8f)) }
        dev.drag(path, moveDuration(path), holdStartMs = 180L, holdEndMs = 120L)
        delay(1200L)
        val a = dev.frame()
        val afterFit = vision.locate(a) ?: fit
        val after = vision.plots(a, afterFit).associateBy { it.key }
        val crops = before.filter { it.state == PlotState.CROP }
        val done = crops.filter { after[it.key]?.state == PlotState.EMPTY }
        done.forEach { mem.remove(it.key) }
        Logbook.log("[Nông trại] Thu hoạch ${done.size}/${crops.size} ô")
        return done.size
    }

    // -------------------------------------------------------------------- plant

    private suspend fun plant(status: (String) -> Unit): Int {
        var total = 0
        repeat(4) {
            var f = dev.frame()
            var fit = vision.locate(f) ?: return total
            val empties = vision.plots(f, fit).filter { it.state == PlotState.EMPTY }
            if (empties.isEmpty()) return total
            if (vision.screen(f) != FarmScreen.FARM_SEEDS) {
                // Open the seed drawer from an EMPTY plot (also dismisses any growth-timer bubble).
                val opener = empties.firstNotNullOfOrNull { p -> vision.tapPoint(f, p, fit.scale)?.takeIf { !inDanger(fit, it) }?.let { p to it } }
                    ?: return total
                status("Mở khay hạt giống…")
                dev.tap(opener.second)
                waitScreen(f.seq, 1800L) { it == FarmScreen.FARM_SEEDS }
                delay(450L)
                f = dev.frame()
                if (vision.screen(f) != FarmScreen.FARM_SEEDS) {
                    Logbook.log("[Nông trại] Không mở được khay hạt giống")
                    return total
                }
                fit = vision.locate(f) ?: return total
            }
            tooltipKey = null
            val targets = vision.plots(f, fit).filter { it.state == PlotState.EMPTY }
            val owned = vision.availableSeeds(f).toSet()
            val s = settings()
            val groups = LinkedHashMap<Int, MutableList<Plot>>()
            for (p in targets) {
                val want = s.plotSeed[p.key]
                val seed = if (want != null && want in owned) want else s.priority.firstOrNull { it in s.enabled && it in owned }
                if (seed != null) groups.getOrPut(seed) { ArrayList() }.add(p)
            }
            if (groups.isEmpty()) {
                Logbook.log("[Nông trại] Hết hạt giống đã chọn (có: ${owned.joinToString { Seeds.of(it).name }.ifEmpty { "không" }})")
                status("Hết hạt giống đã chọn")
                closeView()
                return total
            }
            val (seed, group) = groups.entries.maxByOrNull { it.value.size }!!.toPair()
            val ordered = group.sortedWith(compareBy({ (it.center.y / 80f).toInt() }, { it.center.x }))
            val slot = vision.seedSlot(f, seed)
            val path = ArrayList<PointF2>()
            path.add(slot)
            path.add(slot + PointF2(0f, -150f))
            ordered.forEach { path.add(it.center + PointF2(0f, 8f)) }
            status("Gieo ${Seeds.of(seed).name} vào ${ordered.size} ô…")
            dev.drag(path, moveDuration(path), holdStartMs = 220L, holdEndMs = 150L)
            delay(1300L)
            val a = dev.frame()
            val aFit = vision.locate(a) ?: fit
            val after = vision.plots(a, aFit).associateBy { it.key }
            val now = clock()
            var n = 0
            for (p in ordered) {
                val ap = after[p.key] ?: continue
                if (ap.state == PlotState.CROP) {
                    n++
                    mem[p.key] = Mem(lastProbe = now, probeSig = ap.signature, plantedAt = now, seed = seed)
                }
            }
            Logbook.log("[Nông trại] Gieo ${Seeds.of(seed).name}: $n/${ordered.size} ô")
            total += n
            if (n == 0) return total
        }
        return total
    }

    // -------------------------------------------------------------------- navigation & safety

    private suspend fun settle(): Frame {
        var f = dev.frame()
        repeat(12) {
            when (vision.screen(f)) {
                FarmScreen.BASE, FarmScreen.FARM_SEEDS, FarmScreen.FARM_SICKLE, FarmScreen.FARM_OTHER -> return f
                FarmScreen.WORLD -> throw StopBot("Đang ở Bản đồ Thế giới — hãy mở Nông trại rồi chạy lại")
                FarmScreen.UNKNOWN -> if (it == 3) dev.uncover()
            }
            delay(500L)
            f = dev.frame(f.seq, 800L)
        }
        throw StopBot("Không thấy căn cứ/Nông trại — hãy đóng popup và mở Nông trại")
    }

    private var status: (String) -> Unit = {}

    private suspend fun ensureFarm(): Pair<Frame, FarmFit> {
        var f = settle()
        vision.locate(f)?.let {
            val scr = vision.screen(f)
            return if (scr == FarmScreen.FARM_SICKLE || scr == FarmScreen.FARM_SEEDS) f to it else center(f, it)
        }
        if (vision.screen(f) != FarmScreen.BASE) {
            // A drawer is open but the landmark is hidden: close the view and look again.
            dev.tap(PointF2(540f, 520f))
            delay(700L)
            f = settle()
            vision.locate(f)?.let { return center(f, it) }
        }
        // Square spiral of camera pans (legs 1,1,2,2,3,3… screens) until the silo shows up.
        val dirs = listOf(PointF2(1f, 0f), PointF2(0f, 1f), PointF2(-1f, 0f), PointF2(0f, -1f))
        var total = PointF2(0f, 0f)
        var leg = 1; var d = 0; var pans = 0
        status("Đang tìm Nông trại trên bản đồ…")
        while (pans < MAX_SEARCH_PANS) {
            repeat(leg) {
                if (pans >= MAX_SEARCH_PANS) return@repeat
                val step = dirs[d % 4] * PAN
                pan(step); total += step; pans++
                f = settle()
                vision.locate(f)?.let {
                    Logbook.log("[Nông trại] Đã tìm thấy Nông trại sau $pans lần kéo bản đồ")
                    return center(f, it)
                }
            }
            d++
            if (d % 2 == 0) leg++
        }
        // Put the camera back where the user left it.
        var back = total * -1f
        while (abs(back.x) + abs(back.y) > 1f) {
            val st = PointF2(back.x.coerceIn(-PAN, PAN), back.y.coerceIn(-PAN, PAN))
            pan(st); back -= st
        }
        throw StopBot("Không tìm thấy Nông trại — hãy kéo bản đồ tới Nông trại (thấy cái silo trắng) rồi chạy lại")
    }

    /** Bring the farm to the calibrated spot so every plot is on screen and clear of the HUD. */
    private suspend fun center(f: Frame, fit: FarmFit): Pair<Frame, FarmFit> {
        val off = FarmVision.homeAnchor(f, fit.scale) - fit.anchor
        if (abs(off.x) < 160f && abs(off.y) < 220f) return f to fit
        status("Căn giữa Nông trại…")
        pan(off)
        val g = settle()
        val gFit = vision.locate(g) ?: return f to fit
        return g to gFit
    }

    /** Zero-inertia camera pan: content moves by [d] (reference px). Starts mid-screen, clear of the HUD. */
    private suspend fun pan(d: PointF2) {
        val from = PointF2(540f - d.x / 2, dev.frame().yc(1100f) - d.y / 2)
        dev.drag(listOf(from, from + d), moveMs = (d.dist(PointF2(0f, 0f)) * 1.1f).toLong().coerceIn(350L, 1200L), holdStartMs = 60L, holdEndMs = 300L)
        delay(450L)
    }

    /** Timer bubble of a growing plot: the speed-up button sits on the plot, its label above it. */
    private fun inDanger(fit: FarmFit, pt: PointF2): Boolean {
        val key = tooltipKey ?: return false
        val (i, j) = key.split(',').map { it.toInt() }
        val c = fit.plotCenter(i, j)
        return abs(pt.x - c.x) < 185f && pt.y > c.y - 280f && pt.y < c.y + 100f
    }

    private suspend fun tapGuarded(f: Frame, fit: FarmFit, pt: PointF2): Boolean {
        if (!vision.inSafeZone(f, pt)) return false
        if (inDanger(fit, pt)) {
            closeTooltip()
            val g = dev.frame()
            val gFit = vision.locate(g) ?: return false
            if (inDanger(gFit, pt)) return false
            if (gFit.anchor.dist(fit.anchor) > 6f) return false // camera moved: caller re-reads
        }
        return dev.tap(pt)
    }

    /** Close the farm drawer by tapping open water above the fields (never near a timer bubble). */
    private suspend fun closeView() {
        val f = dev.frame()
        if (vision.screen(f) == FarmScreen.BASE) { tooltipKey = null; return }
        val fit = vision.locate(f)
        val spots = if (fit != null) listOf(fit.plotCenter(-1, -1), fit.plotCenter(-1, 0), fit.plotCenter(0, -1)) else emptyList()
        val spot = spots.firstOrNull { vision.inSafeZone(f, it) && (fit == null || !inDanger(fit, it)) } ?: return
        dev.tap(spot)
        waitScreen(f.seq, 1500L) { it == FarmScreen.BASE }
        tooltipKey = null
    }

    private suspend fun closeTooltip() {
        if (tooltipKey != null) closeView()
    }

    private suspend fun waitScreen(afterSeq: Long, timeoutMs: Long, ok: (FarmScreen) -> Boolean): Boolean {
        val end = clock() + timeoutMs
        var seq = afterSeq
        while (clock() < end) {
            val f = dev.frame(seq, 400L)
            seq = f.seq
            if (ok(vision.screen(f))) return true
            delay(60L)
        }
        return false
    }

    private fun moveDuration(path: List<PointF2>): Long {
        var len = 0f
        for (k in 1 until path.size) len += path[k].dist(path[k - 1])
        return (len / 1.1f).toLong().coerceIn(700L, 6000L)
    }

    companion object {
        private const val PAN = 620f
        private const val MAX_SEARCH_PANS = 12

        fun label(key: String): String {
            val idx = Seeds.PLOTS.indexOf(key)
            return if (idx >= 0) "${idx + 1}" else key
        }
    }
}
