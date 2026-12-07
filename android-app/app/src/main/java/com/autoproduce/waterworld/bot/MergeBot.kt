package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.MergeSettings
import com.autoproduce.waterworld.vision.BoardFit
import com.autoproduce.waterworld.vision.Cell
import com.autoproduce.waterworld.vision.CellKind
import com.autoproduce.waterworld.vision.MergeVision
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Merge-2 ("Hợp nhất") automation: deliver finished orders, merge every disjoint pair of identical
 * items (feeding cobwebs first, they free crates), then tap generators to spawn new items.
 *
 * Safety firewall: every touch is checked against [allowed] — only board cells, the three order
 * buttons and the close-X of the out-of-energy popup can ever be touched.
 */
class MergeBot(
    private val dev: Device,
    private val vision: MergeVision,
    private val settings: () -> MergeSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Stats(var merges: Int = 0, var webs: Int = 0, var orders: Int = 0, var spawns: Int = 0, var actions: Int = 0)

    class Pair2(val web: Boolean, val a: Cell, val b: Cell)

    private data class Key(val a: Long, val b: Long)

    val stats = Stats()
    private val badDirected = HashSet<Key>()
    private val badUndirected = HashSet<Key>()
    private val ignoredOrders = HashSet<Long>()
    private var fitHint: Float? = null
    private var genRobin = 0
    private var diamonds: BooleanArray? = null
    private var lastTouchAt = 0L

    /**
     * Runs until the action budget is used up, the board is stuck, or (with energy-wait off) energy
     * runs out. [onStats] is called after every change.
     */
    suspend fun run(status: (String) -> Unit, onStats: (Stats) -> Unit, waiting: (Boolean) -> Unit) {
        var failedSingles = 0
        var noSpawnStreak = 0
        var f = dev.frame()
        while (coroutineContext.isActive && stats.actions < settings().maxActions) {
            val fit = screenFit(f)
            if (fit == null) {
                if (handleEnergy(f, status, waiting)) { f = dev.frame(); continue }
                f = recheck(f) ?: throw StopBot("Không thấy bàn Hợp nhất — hãy mở màn hình Hợp nhất rồi chạy lại")
                continue
            }
            checkDiamonds(f)
            val s = settings()

            // 1 ---------------------------------------------------------- deliver orders
            if (s.deliverOrders) {
                val ord = vision.readyOrders(f, fit).firstOrNull { it.sig !in ignoredOrders }
                if (ord != null) {
                    status("Giao đơn #${ord.slot + 1}…")
                    if (!guardedTap(ord.at) { _, _ -> true }) { f = dev.frame(); continue }
                    delay(650L)
                    val g = dev.frame()
                    val gFit = screenFit(g)
                    if (gFit != null && vision.readyOrders(g, gFit).any { it.sig == ord.sig }) {
                        ignoredOrders.add(ord.sig)
                    } else {
                        stats.orders++
                        ignoredOrders.clear()
                        Logbook.log("[Hợp nhất] Giao đơn #${ord.slot + 1}")
                        onStats(stats)
                    }
                    stats.actions++
                    f = g
                    continue
                }
            }

            val board = vision.classifyBoard(f, fit)
            val empty = count(board, CellKind.EMPTY)

            // 2 ---------------------------------------------------------- merges
            var merges = plan(board, s.protectChecked)
            if (merges.isNotEmpty()) {
                merges = merges.take(max(1, s.maxActions - stats.actions))
                status("Gộp ${merges.size} cặp • trống $empty")
                val dragged = ArrayList<Pair2>()
                for (m in merges) {
                    val a = vision.cellCenter(fit, m.a.r, m.a.c)
                    val b = vision.cellCenter(fit, m.b.r, m.b.c)
                    if (!allowed(fit, a) || !allowed(fit, b)) continue
                    // Fresh look before every swipe: a popup (level up, order done…) can open any time.
                    val ok = verified(s.speed.interSwipeMs) { g, gFit ->
                        abs(gFit.dy - fit.dy) <= 6f && vision.cellKind(g, gFit, m.a.r, m.a.c) == m.a.kind && vision.cellKind(g, gFit, m.b.r, m.b.c) == m.b.kind
                    }
                    if (!ok) break
                    dev.drag(listOf(a, b), s.speed.swipeMs)
                    lastTouchAt = clock()
                    dragged.add(m)
                }
                if (dragged.isEmpty()) { f = dev.frame(); continue } // aborted by the safety check: nothing to judge
                val seq = f.seq
                waitUntil(seq, 500L) { g -> dragged.all { vision.cellKind(g, fit, it.a.r, it.a.c) == CellKind.EMPTY } }
                delay(70L)
                val g = dev.frame()
                val gFit = screenFit(g)
                if (gFit == null) { f = g; continue }
                val after = vision.classifyBoard(g, gFit)
                for (m in dragged) {
                    stats.actions++
                    if (after[m.a.r][m.a.c].kind == CellKind.EMPTY) {
                        stats.merges++
                        if (m.web) stats.webs++
                        failedSingles = 0
                        ignoredOrders.clear()
                    } else if (dragged.size == 1) {
                        if (m.web) badDirected.add(Key(m.a.hash, m.b.hash))
                        else badUndirected.add(Key(min(m.a.hash, m.b.hash), max(m.a.hash, m.b.hash)))
                        failedSingles++
                    }
                }
                onStats(stats)
                if (failedSingles >= 8) {
                    Logbook.log("[Hợp nhất] 8 lần gộp hỏng liên tiếp — dừng để an toàn")
                    break
                }
                f = g
                continue
            }

            // 3 ---------------------------------------------------------- spawn
            val gens = cells(board, CellKind.GENERATOR)
            if (gens.isEmpty()) {
                val g = retryFind(CellKind.GENERATOR)
                if (g == null) {
                    Logbook.log("[Hợp nhất] Không còn máy tạo đồ hoạt động — hoàn tất")
                    break
                }
                f = g
                continue
            }
            if (empty < 2) {
                Logbook.log("[Hợp nhất] Bàn chỉ còn $empty ô trống và không có cặp gộp — dừng")
                status("Bàn đầy, không còn cặp gộp")
                break
            }
            val gen = gens[genRobin++ % gens.size]
            val gp = vision.cellCenter(fit, gen.r, gen.c)
            val burst = min(
                if (empty >= 4) min(s.speed.maxBurst, empty - 2) else min(3, empty - 1),
                max(1, s.maxActions - stats.actions),
            )
            status("Sinh đồ ×$burst • trống $empty")
            val isGen: (Frame, BoardFit) -> Boolean = { g, gFit -> abs(gFit.dy - fit.dy) <= 6f && vision.cellKind(g, gFit, gen.r, gen.c) == CellKind.GENERATOR }
            if (!gen.selected && !guardedTap(gp, isGen)) { f = dev.frame(); continue }
            // Every tap waits for a screenshot taken after the previous one settled: when energy runs
            // out the game opens a shop popup whose paid buttons lie over the board, so no blind taps.
            for (t in 0 until burst) {
                if (!coroutineContext.isActive) break
                if (!guardedTap(gp, isGen)) break
                stats.actions++
            }
            delay(160L)
            val g = dev.frame()
            val gFit = screenFit(g)
            if (gFit != null) {
                val newEmpty = count(vision.classifyBoard(g, gFit), CellKind.EMPTY)
                if (newEmpty >= empty) {
                    if (++noSpawnStreak >= max(2, gens.size)) {
                        // Out of energy without the popup (or every generator recharging).
                        if (!energyWait(status, waiting, "Máy tạo đồ đang hồi / hết thể lực")) break
                        noSpawnStreak = 0
                    }
                } else {
                    stats.spawns += empty - newEmpty
                    noSpawnStreak = 0
                }
                onStats(stats)
            }
            f = g
        }
    }

    // ------------------------------------------------------------------ planning

    /** Best cobweb feed if any, otherwise a batch of disjoint identical-item pairs. */
    fun plan(board: Array<Array<Cell>>, protectChecked: Boolean): List<Pair2> {
        val items = cells(board, CellKind.ITEM)
        val webs = cells(board, CellKind.COBWEB)
        val empty = count(board, CellKind.EMPTY)

        var bestWeb: Pair2? = null
        var bestWebScore = -Float.MAX_VALUE
        for (it in items) for (w in webs) {
            if (Key(it.hash, w.hash) in badDirected) continue
            val (iou, mad, cd) = vision.compare(it, w)
            if (iou >= 0.66f && mad <= 26f && cd <= 15f) {
                val score = crates(board, w.r, w.c) * 30f + iou * 50f - mad - cd * 0.5f - (if (it.hasCheck) 35f else 0f)
                if (score > bestWebScore) { bestWebScore = score; bestWeb = Pair2(true, it, w) }
            }
        }
        if (bestWeb != null) return listOf(bestWeb)

        val n = items.size
        if (n < 2) return emptyList()
        val adj = Array(n) { ArrayList<Int>() }
        class Rec(val score: Float, val i: Int, val j: Int)
        val recs = ArrayList<Rec>()
        for (i in 0 until n) for (j in i + 1 until n) {
            val a = items[i]; val b = items[j]
            if (Key(min(a.hash, b.hash), max(a.hash, b.hash)) in badUndirected) continue
            val score = similarity(a, b) ?: continue
            adj[i].add(j); adj[j].add(i)
            recs.add(Rec(score, i, j))
        }
        if (recs.isEmpty()) return emptyList()

        // Groups of identical items; a group containing an order item (green check) keeps one copy.
        val gid = IntArray(n) { -1 }
        val size = ArrayList<Int>(); val chk = ArrayList<Boolean>()
        for (s in 0 until n) {
            if (gid[s] != -1) continue
            val id = size.size
            val stack = arrayListOf(s); gid[s] = id
            var sz = 0; var hc = false
            while (stack.isNotEmpty()) {
                val cur = stack.removeAt(stack.size - 1)
                sz++; if (items[cur].hasCheck) hc = true
                for (nb in adj[cur]) if (gid[nb] == -1) { gid[nb] = id; stack.add(nb) }
            }
            size.add(sz); chk.add(hc && protectChecked)
        }
        val left = size.toIntArray()
        val used = BooleanArray(n)
        val out = ArrayList<Pair2>()
        for (r in recs.sortedByDescending { it.score - if (chk[gid[it.i]]) 10f else 0f }) {
            if (used[r.i] || used[r.j]) continue
            val g = gid[r.i]
            if (chk[g] && empty >= 3 && left[g] < 3) continue
            used[r.i] = true; used[r.j] = true; left[g]--
            out.add(Pair2(false, items[r.i], items[r.j]))
        }
        return out
    }

    /** Pair score if [a] and [b] look like the same item, else null. */
    private fun similarity(a: Cell, b: Cell): Float? {
        val (iou, mad, cd) = vision.compare(a, b)
        if (iou >= 0.76f && mad <= 24f && cd <= 12f) return iou * 50f - mad - cd * 0.5f
        // Blue-ish items blend into the board, so their shape masks are unreliable: use the mask-free distance.
        if (a.fgCount < 8 || b.fgCount < 8) return null
        if (min(a.fgCount, b.fgCount).toFloat() / max(a.fgCount, b.fgCount) < 0.55f) return null
        val meanDiff = (abs(a.meanR - b.meanR) + abs(a.meanG - b.meanG) + abs(a.meanB - b.meanB)) / 3f
        if (meanDiff > 12f) return null
        val raw = vision.rawDistance(a, b)
        return if (raw <= RAW_SAME) 30f - raw else null
    }

    // ------------------------------------------------------------------ screen & safety

    private fun screenFit(f: Frame): BoardFit? {
        val fit = vision.fitBoard(f, fitHint).takeIf { it.ok } ?: vision.fitBoard(f, null).takeIf { it.ok }
        if (fit == null || !vision.bottomBarOk(f)) return null
        fitHint = fit.dy
        return fit
    }

    /** Wait briefly: animations (merge sparkle, level-up toast) hide the board for a moment. */
    private suspend fun recheck(f: Frame): Frame? {
        var seq = f.seq
        repeat(8) {
            delay(400L)
            val g = dev.frame(seq, 800L)
            seq = g.seq
            if (screenFit(g) != null) return g
        }
        return null
    }

    private suspend fun handleEnergy(f: Frame, status: (String) -> Unit, waiting: (Boolean) -> Unit): Boolean {
        val x0 = vision.energyPopupClose(f) ?: return false
        delay(500L) // let the popup finish its opening animation, then confirm the X is where we saw it
        val x = vision.energyPopupClose(dev.frame()) ?: return false
        if (x.dist(x0) > 30f) return false
        Logbook.log("[Hợp nhất] Hết thể lực — đóng bảng mua bằng nút ✕ (không mua)")
        dev.tap(x)
        lastTouchAt = clock()
        delay(900L)
        val after = dev.frame()
        if (vision.energyPopupClose(after) != null || screenFit(after) == null) {
            throw StopBot("Không đóng được bảng Mua Thể Lực — bot dừng, hãy tự đóng")
        }
        if (!energyWait(status, waiting, "Hết thể lực")) throw StopBot("Hết thể lực — đã dừng (bật \"Chờ hồi thể lực\" để tự chạy tiếp)")
        return true
    }

    private suspend fun energyWait(status: (String) -> Unit, waiting: (Boolean) -> Unit, why: String): Boolean {
        val s = settings()
        if (!s.waitForEnergy) return false
        val until = clock() + s.energyWaitMin * 60_000L
        waiting(true)
        try {
            while (coroutineContext.isActive && clock() < until) {
                val left = (until - clock()) / 1000
                status("$why • chạy lại sau ${left / 60}:${"%02d".format(left % 60)}")
                delay(1000L)
            }
        } finally { waiting(false) }
        Logbook.log("[Hợp nhất] Hết thời gian chờ — chạy tiếp")
        fitHint = null
        return true
    }

    private suspend fun retryFind(kind: CellKind): Frame? {
        repeat(2) {
            delay(350L)
            val g = dev.frame()
            val fit = screenFit(g) ?: return null
            if (cells(vision.classifyBoard(g, fit), kind).isNotEmpty()) return g
        }
        return null
    }

    /** Firewall: board cells and order buttons only. */
    private fun allowed(fit: BoardFit, p: PointF2): Boolean {
        val boardTop = MergeVision.BOARD_TOP + fit.dy
        val boardBottom = MergeVision.BOARD_BOTTOM + fit.dy
        val inBoard = p.x in MergeVision.GRID_X0..(MergeVision.GRID_X0 + MergeVision.COLS * MergeVision.CELL) && p.y in boardTop..boardBottom
        val inOrders = p.x in 10f..1005f && p.y in (380f + fit.dy)..(595f + fit.dy)
        return inBoard || inOrders
    }

    /**
     * Waits until at least [gapMs] (and [SETTLE_MS]) passed since the last touch, takes a frame
     * captured after that, and returns true only if it shows the untouched board (no popup, same
     * diamonds) and [check] holds.
     */
    private suspend fun verified(gapMs: Long, check: (Frame, BoardFit) -> Boolean): Boolean {
        val wait = lastTouchAt + max(gapMs, SETTLE_MS) - clock()
        if (wait > 0) delay(wait)
        val stale = dev.frame()
        val g = dev.frame(stale.seq, 120L) // newest frame (a static screen produces none: then stale is current)
        val gFit = screenFit(g) ?: return false
        if (vision.energyPopupClose(g) != null) return false
        checkDiamonds(g)
        return check(g, gFit)
    }

    private suspend fun guardedTap(p: PointF2, check: (Frame, BoardFit) -> Boolean): Boolean {
        val fit = fitHint?.let { BoardFit(it, 1f, 1f) } ?: return false
        if (!allowed(fit, p)) throw StopBot("Chặn chạm ngoài bàn Hợp nhất (${p.x.toInt()},${p.y.toInt()})")
        if (!verified(settings().speed.tapGapMs, check)) return false
        dev.tap(p, 20L)
        lastTouchAt = clock()
        return true
    }

    /** Diamond firewall: the counter must never change while the bot plays. */
    private fun checkDiamonds(g: Frame) {
        val sig = vision.diamondSig(g)
        val base = diamonds
        if (base == null) { diamonds = sig; return }
        if (MergeVision.diamondChanged(base, sig)) {
            throw StopBot("Số Kim cương vừa thay đổi — bot dừng ngay để bảo vệ tài khoản")
        }
    }

    private suspend fun waitUntil(afterSeq: Long, timeoutMs: Long, ok: (Frame) -> Boolean) {
        val end = clock() + timeoutMs
        var seq = afterSeq
        while (clock() < end) {
            val g = dev.frame(seq, 250L)
            if (g.seq != seq && ok(g)) return
            seq = g.seq
        }
    }

    companion object {
        fun cells(board: Array<Array<Cell>>, kind: CellKind): List<Cell> = board.flatMap { row -> row.filter { it.kind == kind } }
        fun count(board: Array<Array<Cell>>, kind: CellKind): Int = board.sumOf { row -> row.count { it.kind == kind } }
        /** Minimum time between a touch and the next look: popups need this long to appear. */
        private const val SETTLE_MS = 380L
        /** rawDistance of identical items measured 7.6–16.6, different items ≥ 23.8 (live board, Dec 2026). */
        private const val RAW_SAME = 18f

        private fun crates(b: Array<Array<Cell>>, r: Int, c: Int): Int =
            listOf(r - 1 to c, r + 1 to c, r to c - 1, r to c + 1).count { (rr, cc) ->
                rr in 0 until MergeVision.ROWS && cc in 0 until MergeVision.COLS && b[rr][cc].kind == CellKind.CRATE
            }
    }
}
