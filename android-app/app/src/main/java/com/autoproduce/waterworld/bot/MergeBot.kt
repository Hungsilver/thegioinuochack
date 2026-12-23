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
    private val ignoredOrders = HashSet<Int>()
    private var fitHint: Float? = null
    private var genRobin = 0
    private var diamonds: BooleanArray? = null
    private var lastTouchAt = 0L
    /** The game already showed the result of the last touch, so nothing (a popup) can still be on its way. */
    private var settled = true
    private val fails = HashMap<Key, Int>()
    private var strayPopups = 0
    /** The energy counter was seen dropping right after a tap, so it can be read on this screen. */
    private var counterWorks = false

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
                val ready = vision.readyOrders(f, fit)
                val ord = ready.firstOrNull { it.slot !in ignoredOrders }
                if (ord != null) {
                    status("Giao đơn #${ord.slot + 1}…")
                    if (!guardedTap(ord.at) { _, _ -> true }) { f = dev.frame(); continue }
                    pause(ORDER_MS) // the other customers move up: what is under the old spot changes
                    val g = dev.frame()
                    val gFit = screenFit(g)
                    if (gFit != null && vision.readyOrders(g, gFit).size >= ready.size) {
                        ignoredOrders.add(ord.slot)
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
            val bar = vision.barLevel(f)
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
                    // Without the hold the game first sees the finger further along and grabs what lies on the way.
                    dev.drag(listOf(a, b), s.speed.swipeMs, holdStartMs = s.speed.swipeMs / 2)
                    touched()
                    dragged.add(m)
                    settled = true // a swipe spends no energy, so it cannot open the shop
                }
                if (dragged.isEmpty()) { f = dev.frame(); continue } // aborted by the safety check: nothing to judge
                // A refused item slides back to its cell, so judge only after the drop has played out.
                pause(MERGE_SHOW_MS)
                val g = dev.frame()
                val gFit = screenFit(g)
                if (gFit == null) { f = g; continue }
                for (m in dragged) {
                    stats.actions++
                    val key = if (m.web) Key(m.a.hash, m.b.hash) else Key(min(m.a.hash, m.b.hash), max(m.a.hash, m.b.hash))
                    if (vision.cellKind(g, gFit, m.a.r, m.a.c) == CellKind.EMPTY) {
                        stats.merges++
                        if (m.web) stats.webs++
                        failedSingles = 0
                        ignoredOrders.clear()
                    } else {
                        // In a batch another swipe may be to blame: give the pair another chance.
                        val n = (fails[key] ?: 0) + 1
                        fails[key] = n
                        if (dragged.size == 1 || n >= 3) (if (m.web) badDirected else badUndirected).add(key)
                        if (dragged.size == 1) failedSingles++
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
            if (!gen.selected) {
                if (!guardedTap(gp, isGen)) { f = dev.frame(); continue }
                afterTouch(SETTLE_MS) { g -> vision.barLevel(g) >= bar - BAR_TOL && vision.classifyCell(g, fit, gen.r, gen.c, false).selected }
            }
            // When energy runs out the game opens a shop popup whose paid buttons lie over the board, so no blind
            // taps: the next one waits until the energy counter shows this one was paid for, or for SETTLE_MS.
            // Only a counter this run has seen working, showing 10 or more, allows a quick series.
            var paid = 0
            var unseen = 0 // quick taps: some of their items are still flying when the board is read below
            var quick = -1 // taps left in the quick series, -1 = not in one
            for (t in 0 until burst) {
                if (!coroutineContext.isActive || quick == 0) break
                val now = dev.frame()
                if (quick < 0 && counterWorks && settled) {
                    val digits = vision.energyDigits(now)
                    if (digits >= 2) quick = if (digits == 2) QUICK_TAPS else burst
                }
                val before = vision.energySig(now)
                if (!guardedTap(gp, isGen)) break
                stats.actions++
                if (quick > 0) { quick--; unseen++; settled = true; continue }
                afterTouch(SETTLE_MS) { g -> vision.barLevel(g) >= bar - BAR_TOL && MergeVision.digitsChanged(before, vision.energySig(g)) }
                if (settled) { paid++; counterWorks = true }
            }
            pause(SPAWN_SHOW_MS)
            val g = dev.frame()
            val gFit = screenFit(g)
            if (gFit != null) {
                val spawned = max(paid, empty - emptyCells(g, gFit))
                if (spawned <= 0) {
                    if (++noSpawnStreak >= max(2, gens.size)) {
                        // Out of energy without the popup (or every generator recharging).
                        if (!energyWait(status, waiting, "Máy tạo đồ đang hồi / hết thể lực")) break
                        noSpawnStreak = 0
                    }
                } else {
                    stats.spawns += max(spawned, paid + unseen)
                    noSpawnStreak = 0
                }
                onStats(stats)
            }
            f = g
        }
    }

    // ------------------------------------------------------------------ planning

    /** One batch of disjoint pairs: cobweb feeds first (they free crates), then identical items. */
    fun plan(board: Array<Array<Cell>>, protectChecked: Boolean): List<Pair2> {
        val allItems = cells(board, CellKind.ITEM)
        val webs = cells(board, CellKind.COBWEB)
        val empty = count(board, CellKind.EMPTY)

        class Feed(val score: Float, val pair: Pair2)
        val feeds = ArrayList<Feed>()
        for (it in allItems) for (w in webs) {
            if (Key(it.hash, w.hash) in badDirected) continue
            val (iou, mad, cd) = vision.compare(it, w)
            if (iou >= 0.66f && mad <= 26f && cd <= 15f) {
                feeds.add(Feed(crates(board, w.r, w.c) * 30f + iou * 50f - mad - cd * 0.5f - (if (it.hasCheck) 35f else 0f), Pair2(true, it, w)))
            }
        }
        val out = ArrayList<Pair2>()
        for (x in feeds.sortedByDescending { it.score }) {
            if (out.none { it.a === x.pair.a || it.b === x.pair.b }) out.add(x.pair)
        }
        val items = allItems.filter { i -> out.none { it.a === i } }

        val n = items.size
        if (n < 2) return out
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
        if (recs.isEmpty()) return out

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
            if (it == 2) dev.uncover()
            val g = dev.frame(seq, 800L)
            seq = g.seq
            if (screenFit(g) != null || vision.energyPopupClose(g) != null) return g // a popup may only now be fully open
        }
        return null
    }

    private suspend fun handleEnergy(f: Frame, status: (String) -> Unit, waiting: (Boolean) -> Unit): Boolean {
        val x0 = vision.energyPopupClose(f) ?: return false
        delay(500L) // let the popup finish its opening animation, then confirm the X is where we saw it
        val x = vision.energyPopupClose(dev.frame()) ?: return false
        if (x.dist(x0) > 30f) return false
        dev.tap(x)
        touched()
        delay(900L)
        val after = dev.frame()
        if (vision.energyPopupClose(after) != null || screenFit(after) == null) {
            throw StopBot("Không đóng được bảng Mua Thể Lực — bot dừng, hãy tự đóng")
        }
        if (vision.energyDigits(after) >= 2) {
            // Same looks, other popup (item info…): there is energy left, so just play on.
            if (++strayPopups > 5) throw StopBot("Bảng lạ hiện liên tục — bot dừng để an toàn")
            Logbook.log("[Hợp nhất] Đóng bảng che bàn bằng nút ✕")
            return true
        }
        Logbook.log("[Hợp nhất] Hết thể lực — đóng bảng mua bằng nút ✕ (không mua)")
        if (!energyWait(status, waiting, "Hết thể lực")) throw StopBot("Hết thể lực — đã dừng (bật \"Chờ hồi thể lực\" để tự chạy tiếp)")
        return true
    }

    private suspend fun energyWait(status: (String) -> Unit, waiting: (Boolean) -> Unit, why: String): Boolean {
        val s = settings()
        if (!s.waitForEnergy) return false
        val until = clock() + s.energyWaitMin * 60_000L
        val outOfEnergy = vision.energyDigits(dev.frame()) < 2
        waiting(true)
        try {
            while (coroutineContext.isActive && clock() < until) {
                val left = (until - clock()) / 1000
                status("$why • chạy lại sau ${left / 60}:${"%02d".format(left % 60)}")
                delay(1000L)
                // Bought or collected in the meantime: no reason to sit out the rest.
                if (outOfEnergy) {
                    val g = dev.frame()
                    if (screenFit(g) != null && vision.energyDigits(g) >= 2) { Logbook.log("[Hợp nhất] Đã có thể lực — chạy tiếp"); return true }
                }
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

    private fun touched() { lastTouchAt = clock(); settled = false }

    /** Lets [ms] pass since the last touch. */
    private suspend fun pause(ms: Long) {
        val left = lastTouchAt + ms - clock()
        if (left > 0) delay(left)
    }

    /**
     * Watches the screen after a touch until [shown] sees its result, at most [maxMs]. [shown] must only accept
     * the untouched, undimmed board: it is what allows the next touch before [SETTLE_MS].
     */
    private suspend fun afterTouch(maxMs: Long, shown: (Frame) -> Boolean): Frame {
        var g = dev.frame()
        while (true) {
            if (shown(g)) { settled = true; return g }
            val left = lastTouchAt + maxMs - clock()
            if (left <= 0) return g
            g = dev.frame(g.seq, left)
        }
    }

    /**
     * Waits [gapMs] since the last touch, and [SETTLE_MS] if its result never showed, then returns true only if the
     * newest frame shows the untouched board (no popup, same diamonds) and [check] holds.
     */
    private suspend fun verified(gapMs: Long, check: (Frame, BoardFit) -> Boolean): Boolean {
        pause(if (settled) gapMs else max(gapMs, SETTLE_MS))
        var g = dev.frame()
        repeat(4) {
            val gFit = screenFit(g) ?: return false
            if (vision.energyPopupClose(g) != null) return false
            checkDiamonds(g)
            if (check(g, gFit)) return true
            g = dev.frame(g.seq, 60L) // an item flying past may cover the cell for a moment
        }
        return false
    }

    private suspend fun guardedTap(p: PointF2, check: (Frame, BoardFit) -> Boolean): Boolean {
        val fit = fitHint?.let { BoardFit(it, 1f, 1f) } ?: return false
        if (!allowed(fit, p)) throw StopBot("Chặn chạm ngoài bàn Hợp nhất (${p.x.toInt()},${p.y.toInt()})")
        if (!verified(settings().speed.tapGapMs, check)) return false
        dev.tap(p, 20L)
        touched()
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

    private fun emptyCells(f: Frame, fit: BoardFit): Int =
        (0 until MergeVision.ROWS).sumOf { r -> (0 until MergeVision.COLS).count { c -> vision.cellKind(f, fit, r, c) == CellKind.EMPTY } }

    companion object {
        fun cells(board: Array<Array<Cell>>, kind: CellKind): List<Cell> = board.flatMap { row -> row.filter { it.kind == kind } }
        fun count(board: Array<Array<Cell>>, kind: CellKind): Int = board.sumOf { row -> row.count { it.kind == kind } }
        /** A touch that showed no result by now showed a popup instead, or did nothing. */
        private const val SETTLE_MS = 380L
        // Measured on the live game: a drop plays out in ~200 ms, a spawned item lands in ~330 ms.
        private const val MERGE_SHOW_MS = 220L
        private const val SPAWN_SHOW_MS = 330L
        /** Taps in a row while the counter shows 10–99 (a tap costs 1; read again after each series). */
        private const val QUICK_TAPS = 5
        private const val ORDER_MS = 700L
        /** Capture noise of [MergeVision.barLevel] (sum of six channels) is under 6; a starting popup is far above. */
        private const val BAR_TOL = 15
        /** rawDistance of identical items measured 7.6–16.6, different items ≥ 23.8 (live board, Dec 2026). */
        private const val RAW_SAME = 18f

        private fun crates(b: Array<Array<Cell>>, r: Int, c: Int): Int =
            listOf(r - 1 to c, r + 1 to c, r to c - 1, r to c + 1).count { (rr, cc) ->
                rr in 0 until MergeVision.ROWS && cc in 0 until MergeVision.COLS && b[rr][cc].kind == CellKind.CRATE
            }
    }
}
