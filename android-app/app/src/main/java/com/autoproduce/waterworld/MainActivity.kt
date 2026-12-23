package com.autoproduce.waterworld

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.autoproduce.waterworld.data.AppSettings
import com.autoproduce.waterworld.data.Live
import com.autoproduce.waterworld.data.Logbook
import com.autoproduce.waterworld.data.MergeSpeed
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase
import com.autoproduce.waterworld.data.Seeds
import com.autoproduce.waterworld.data.SettingsStore
import com.autoproduce.waterworld.data.SiegeTargetMode
import com.autoproduce.waterworld.data.Telemetry
import com.autoproduce.waterworld.ui.*
import com.autoproduce.waterworld.vision.FarmVision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var root: FrameLayout
    private lateinit var wall: Wallpaper
    private lateinit var content: FrameLayout
    private lateinit var tabBar: LiquidBar
    private lateinit var backBtn: View
    private var insetTop = -1
    private var insetBottom = 0
    private var tab = 0
    private var activeMode: Mode? = null
    private var renderLive: ((Telemetry) -> Unit)? = null
    private var renderLog: ((List<String>) -> Unit)? = null
    private var renderUpdate: ((UpdateState) -> Unit)? = null
    private var forcedShown = false

    private val onLive: (Telemetry) -> Unit = { t -> runOnUiThread { renderLive?.invoke(t) } }
    private val onLog: (List<String>) -> Unit = { l -> runOnUiThread { renderLog?.invoke(l) } }
    private val onUpdate: (UpdateState) -> Unit = { u ->
        runOnUiThread {
            renderUpdate?.invoke(u)
            if (u.step == UpdateStep.READY && u.info?.forceUpdate == true && Updates.visible && !forcedShown) { forcedShown = true; showChangelog(u.info) }
        }
    }
    private val onTouchSvc: (Boolean) -> Unit = { runOnUiThread { refreshPermissionsScreen() } }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { if (activeMode != null) openMode(null) }
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK && res.data != null) {
            val i = Intent(this, ScreenCaptureService::class.java)
                .setAction(ScreenCaptureService.ACTION_START)
                .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, res.resultCode)
                .putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, res.data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            Toast.makeText(this, "Đã bật bong bóng — mở game và chạm vào bong bóng", Toast.LENGTH_LONG).show()
            openGame()
        } else {
            Toast.makeText(this, "Cần cho phép ghi màn hình để bot nhìn thấy game", Toast.LENGTH_LONG).show()
        }
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshPermissionsScreen() }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = 0
        window.navigationBarColor = 0
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        buildRoot()
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, backCallback)
        handleIntent(intent)
        // The first page is built when the system reports its bars, right before the first frame.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            if (b.top != insetTop || b.bottom != insetBottom) {
                insetTop = b.top; insetBottom = b.bottom
                (tabBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = insetBottom + dpi(14)
                (backBtn.layoutParams as FrameLayout.LayoutParams).topMargin = insetTop + dpi(8)
                rebuild(animate = false)
            }
            ins
        }
        Live.listen(onLive)
        Logbook.listen(onLog)
        AutoTouchService.listen(onTouchSvc)
        Updates.listen(onUpdate)
        Updates.schedule(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleIntent(intent)) rebuild()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsScreen() // permissions may have changed in Settings
        Updates.resumed(this)
    }

    override fun onStart() {
        super.onStart()
        Updates.visible = true
        Updates.clearNotification(this)
        if (settings().autoCheckUpdates) Updates.check(this, manual = false) ?: Updates.restoreAsync(this)
        else Updates.restoreAsync(this)
    }

    override fun onStop() {
        Updates.visible = false
        super.onStop()
    }

    override fun onDestroy() {
        Updates.unlisten(onUpdate)
        Live.unlisten(onLive)
        Logbook.unlisten(onLog)
        AutoTouchService.unlisten(onTouchSvc)
        ui.cancel()
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?): Boolean {
        val raw = intent?.getStringExtra(EXTRA_MODE) ?: return false
        intent.removeExtra(EXTRA_MODE)
        tab = 0
        activeMode = Mode.BOTS.firstOrNull { it.name == raw }
        return true
    }

    private var shownPerms: List<Boolean>? = null

    private fun refreshPermissionsScreen() {
        if (activeMode == null && tab != 1 && shownPerms != null && permissions().map { it.ok } != shownPerms) rebuild(animate = false)
    }

    // ------------------------------------------------------------------ shell

    /** Picture and pages at the back; the glass bars float above them and bend whatever passes below. */
    private fun buildRoot() {
        wall = Wallpaper(this)
        content = FrameLayout(this)
        val stage = FrameLayout(this).apply { addView(wall); addView(content) }
        tabBar = LiquidBar(this, listOf(Ico.HOME to "Trang chủ", Ico.LOG to "Nhật ký", Ico.TUNE to "Ứng dụng"), 0, dp(4f)) { tab = it; rebuild() }
        tabBar.glass(LiveBackdrop(stage, tabBar).backdrop, 99f, 0x59103064, 12f)
        val backGlass = Backdrop()
        backBtn = glassIcon(backGlass, Ico.LEFT, "Quay lại") { openMode(null) }
        backBtn.glass(LiveBackdrop(stage, backBtn).backdrop, 99f, 0x59103064, 10f)
        root = FrameLayout(this).apply {
            addView(stage)
            addView(backBtn, FrameLayout.LayoutParams(dpi(46), dpi(46)).apply { leftMargin = dpi(16) })
            addView(tabBar, FrameLayout.LayoutParams(dpi(312), dpi(64), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
    }

    private fun openMode(m: Mode?) { activeMode = m; rebuild() }

    /** Shows the page for [tab] / [activeMode]. Without [animate] it is a refresh and keeps the scroll position. */
    private fun rebuild(animate: Boolean = true) {
        if (insetTop < 0) return
        val scrollY = (content.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        val mode = activeMode
        backCallback.isEnabled = mode != null
        renderLive = null; renderLog = null; renderUpdate = null
        shownPerms = permissions().map { it.ok }
        tabBar.select(tab)
        tabBar.visibility = if (mode == null) View.VISIBLE else View.GONE
        backBtn.visibility = if (mode == null) View.GONE else View.VISIBLE
        val page = when {
            mode != null -> modePage(mode)
            tab == 0 -> homeTab()
            tab == 1 -> logTab()
            else -> appTab()
        }
        val home = mode == null && tab == 0
        fun calm(y: Int) = if (home) y / dp(150f) else 1f
        page.setOnScrollChangeListener { _, _, y, _, _ -> wall.calm = calm(y); invalidateGlass(page) }
        content.removeAllViews()
        content.addView(page)
        if (animate) {
            android.animation.ValueAnimator.ofFloat(wall.calm, calm(0)).apply { duration = 320; addUpdateListener { wall.calm = it.animatedValue as Float }; start() }
            page.alpha = 0f; page.translationY = dp(14f)
            page.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).withEndAction { invalidateGlass(page) }.start()
        } else {
            wall.calm = calm(scrollY)
            page.post { page.scrollTo(0, scrollY) }
        }
        renderLive?.invoke(Live.get())
        renderLog?.invoke(Logbook.snapshot())
        renderUpdate?.invoke(Updates.state)
    }

    private fun page(topDp: Int, build: LinearLayout.() -> Unit): ScrollView = MeltScroll(this, insetTop).apply {
        addView(vbox(gapDp = 14) {
            clipChildren = false; clipToPadding = false
            setPadding(dpi(16), insetTop + dpi(topDp), dpi(16), insetBottom + dpi(if (activeMode == null) 104 else 32))
            build()
        })
    }

    private fun bigTitle(s: String) = text(s, 34f, Pal.TEXT, bold = true).apply {
        letterSpacing = -0.02f
        setShadowLayer(dp(10f), 0f, dp(1f), 0x80061434.toInt())
    }

    private fun card(title: String? = null, build: LinearLayout.() -> Unit): LinearLayout = vbox(gapDp = 8) {
        setPadding(dpi(18), dpi(14), dpi(18), dpi(14))
        glass(wall.backdrop)
        if (title != null) addView(text(title, 13.5f, Pal.SUB, bold = true).apply { setPadding(0, dpi(2), 0, dpi(2)) })
        build()
    }

    private fun collapsible(title: String, onExpand: (() -> Unit)? = null, build: LinearLayout.() -> Unit): LinearLayout {
        val arrow = icon(Ico.DOWN, 20, Pal.SUB)
        val body = vbox(gapDp = 8) { visibility = View.GONE; build() }
        return card {
            addView(hbox(8) {
                minimumHeight = dpi(36)
                addView(text(title, 16f, bold = true), lp(0, WRAP, 1f))
                addView(arrow)
                setOnClickListener {
                    val open = body.visibility != View.VISIBLE
                    body.visibility = if (open) View.VISIBLE else View.GONE
                    arrow.animate().rotation(if (open) 180f else 0f).setDuration(260).start()
                    if (open) {
                        body.alpha = 0f; body.animate().alpha(1f).setDuration(260).start()
                        onExpand?.invoke()
                    }
                }
            })
            addView(body)
        }
    }

    // ------------------------------------------------------------------ home

    private fun homeTab(): ScrollView = page(138) {
        val dot = View(this@MainActivity)
        val status = text("", 15f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setShadowLayer(dp(6f), 0f, dp(1f), 0xA0061434.toInt()) }
        addView(vbox(gapDp = 8) {
            setPadding(dpi(6), 0, dpi(6), dpi(4))
            addView(bigTitle("TGN Auto"))
            addView(hbox(8) {
                addView(dot, lp(dpi(9), dpi(9)))
                addView(status, lp(0, WRAP, 1f))
            })
        })

        val on = glassButton(wall.backdrop, "Bật bong bóng", Ico.PLAY, 0xE05AD7FF.toInt(), Pal.INK, 56) { toggleBubble() }
        val off = glassButton(wall.backdrop, "Tắt bong bóng", Ico.POWER, heightDp = 56) { toggleBubble() }
        addView(on); addView(off)
        addView(updateCard())

        val missing = permissions().filter { !it.ok }
        if (missing.isNotEmpty()) addView(card("Quyền cần cấp") {
            missing.forEachIndexed { i, p -> if (i > 0) addView(divider()); addView(permRow(p)) }
        })

        val updaters = ArrayList<(Telemetry) -> Unit>()
        Mode.BOTS.chunked(2).forEach { pair ->
            addView(hbox(14) {
                clipChildren = false
                pair.forEach { m ->
                    val sub = text("", 13f, Pal.SUB).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; minLines = 1 }
                    val tile = vbox {
                        setPadding(dpi(16), dpi(16), dpi(14), dpi(14))
                        glass(wall.backdrop, 28f)
                        addView(hbox {
                            gravity = Gravity.TOP
                            addView(modeBadge(m, 46))
                            addView(View(context), lp(0, 1, 1f))
                            addView(icon(Ico.RIGHT, 18, Pal.DIM))
                        })
                        addView(View(context), lp(1, 0, 1f))
                        addView(text(m.title, 18f, bold = true))
                        addView(sub, lp(MATCH, WRAP).apply { topMargin = dpi(4) })
                        springy { openMode(m) }
                    }
                    addView(tile, lp(0, dpi(156), 1f))
                    updaters += { t ->
                        val running = t.mode == m
                        sub.text = if (running) "Đang chạy" else t.statLine(m) ?: ""
                        sub.visibility = if (sub.text.isEmpty()) View.GONE else View.VISIBLE
                        (tile.background as GlassDrawable).wash = if (running) Pal.alpha(Pal.mode(m), 0x8C) else Pal.GLASS
                    }
                }
            })
        }

        renderLive = { t ->
            on.visibility = if (t.serviceOn) View.GONE else View.VISIBLE
            off.visibility = if (t.serviceOn) View.VISIBLE else View.GONE
            status.text = when {
                !t.serviceOn -> "Bong bóng đang tắt"
                t.mode != Mode.NONE -> t.status
                else -> t.error?.takeIf { t.phase == Phase.ERROR } ?: "Sẵn sàng, chạm bong bóng trong game"
            }
            dot.background = round(if (!t.serviceOn) Pal.DIM else if (t.phase == Phase.IDLE) Pal.GREEN else Pal.phase(t.phase), 99f)
            updaters.forEach { it(t) }
        }
    }

    // ------------------------------------------------------------------ mode page

    private fun modePage(mode: Mode): ScrollView {
        var onLiveExtra: ((Telemetry) -> Unit)? = null
        val dot = View(this)
        val status = text("", 15f, Pal.SUB)
        val counters = Counters(this, mode, 26f)
        val body = page(68) {
            addView(hbox(14) {
                setPadding(dpi(4), 0, dpi(4), dpi(4))
                addView(modeBadge(mode, 60))
                addView(bigTitle(mode.title), lp(0, WRAP, 1f))
            })
            addView(card {
                addView(counters.view)
                addView(divider())
                addView(hbox(10) {
                    minimumHeight = dpi(36)
                    addView(dot, lp(dpi(9), dpi(9)))
                    addView(status, lp(0, WRAP, 1f))
                })
            })
            when (mode) {
                Mode.FARM -> onLiveExtra = buildFarmSettings(this)
                Mode.MERGE -> buildMergeSettings(this)
                Mode.INTEL -> buildIntelSettings(this)
                Mode.SIEGE -> buildSiegeSettings(this)
                Mode.NONE -> {}
            }
            addView(collapsible("Quy tắc an toàn") {
                safetyRules(mode).forEach { rule ->
                    addView(hbox(12) {
                        gravity = Gravity.TOP
                        setPadding(0, dpi(4), 0, dpi(4))
                        addView(icon(Ico.SHIELD, 20, Pal.GREEN))
                        addView(text(rule, 15f), lp(0, WRAP, 1f))
                    })
                }
            })
        }
        renderLive = { t ->
            val running = t.mode == mode
            dot.visibility = if (running) View.VISIBLE else View.GONE
            dot.background = round(Pal.phase(t.phase), 99f)
            status.text = if (running) t.status else mode.prep
            counters.update(t)
            onLiveExtra?.invoke(t)
        }
        return body
    }

    private fun safetyRules(mode: Mode): List<String> {
        val list = mutableListOf("Không bao giờ chạm Kim cương, Tăng tốc hay Mua thể lực.")
        when (mode) {
            Mode.FARM -> list += "Chỉ thu hoạch và gieo hạt từ túi hạt sẵn có, không mua hạt."
            Mode.MERGE -> list += "Hết thể lực: chỉ đóng bảng Mua Thể Lực bằng ✕, không mua."
            Mode.INTEL -> {
                list += "Không bấm nút xám “Nhận Tất Cả” (tránh mở gói Thẻ Tháng)."
                list += "Nhiệm vụ Điều tra trụ sở chỉ chọn Trinh Sát, không bấm Chiêu Mộ."
                list += "Không bấm >> tăng tốc hay Sửa Chữa trong bảng Chọn Hạm Đội."
            }
            Mode.SIEGE -> {
                list += "Không bấm >> tăng tốc hay Tăng Tốc Bằng Kim Cương (tự đóng bằng ✕ nếu hiện)."
                list += "Chỉ bấm Tấn Công / Đi Đến, không bấm Chiêu Mộ."
                list += "Bỏ qua hạm đội đang hành quân hoặc không đủ độ bền."
            }
            Mode.NONE -> {}
        }
        return list
    }

    private fun buildFarmSettings(container: LinearLayout): (Telemetry) -> Unit {
        val f = settings().farm
        val seedList = vbox()
        fun drawList() {
            seedList.removeAllViews()
            val s = settings().farm
            s.priority.forEachIndexed { idx, slot ->
                val seed = Seeds.of(slot)
                val on = slot in s.enabled
                fun arrow(ico: Ico, d: Int, desc: String): View {
                    val can = idx + d in s.priority.indices
                    return icon(ico, 20, if (can) Pal.TEXT else Pal.LINE).apply {
                        setPadding(dpi(10), dpi(10), dpi(10), dpi(10))
                        contentDescription = "$desc ${seed.name}"
                        background = pressable(null, 99f)
                        if (can) setOnClickListener { move(idx, d); drawList() }
                    }
                }
                if (idx > 0) seedList.addView(divider())
                seedList.addView(hbox(10) {
                    minimumHeight = dpi(48)
                    addView(hbox(12) {
                        minimumHeight = dpi(48)
                        addView(icon(Ico.CHECK, 22, if (on) Pal.CYAN else 0).apply { contentDescription = if (on) "Đã chọn" else "Chưa chọn" })
                        addView(text(seed.emoji, 21f).apply { gravity = Gravity.CENTER }, lp(dpi(30), WRAP))
                        addView(text(seed.name, 16f, if (on) Pal.TEXT else Pal.DIM), lp(0, WRAP, 1f))
                        setOnClickListener {
                            save { a -> a.copy(farm = a.farm.copy(enabled = if (on) a.farm.enabled - slot else a.farm.enabled + slot)) }
                            drawList()
                        }
                    }, lp(0, WRAP, 1f))
                    addView(arrow(Ico.ARROW_UP, -1, "Đưa lên"), lp(dpi(40), dpi(40)))
                    addView(arrow(Ico.ARROW_DOWN, 1, "Đưa xuống"), lp(dpi(40), dpi(40)))
                })
            }
        }
        drawList()

        container.addView(card {
            addView(switchRow("Tự gieo hạt", f.autoPlant) { v -> save { it.copy(farm = it.farm.copy(autoPlant = v)) } })
        })
        container.addView(card("Thứ tự gieo hạt") { addView(seedList) })

        val soil = Color.parseColor("#B08350")
        val map = FrameLayout(this)
        fun drawMap(t: Telemetry) {
            map.removeAllViews()
            val states = t.plots.associateBy { it.key }
            val ps = settings().farm.plotSeed
            // Same isometric lattice as in the game: plot (i,j) = i*DL + j*DR, scaled to the card.
            val w = (map.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dpi(68))).toFloat()
            val minX = FarmVision.DL.x * 4 - 175f
            val spanX = -minX + FarmVision.DR.x + 175f
            val sx = w / spanX
            val tileW = (2 * 172f * sx * 0.94f).toInt()
            val tileH = (2 * 108f * sx * 0.94f).toInt()
            map.layoutParams = map.layoutParams?.apply { height = ((FarmVision.DL.y * 4 + FarmVision.DR.y + 216f) * sx).toInt() + dpi(4) }
            for (key in Seeds.PLOTS) {
                val (i, j) = key.split(',').map { it.toInt() }
                val c = FarmVision.DL * i.toFloat() + FarmVision.DR * j.toFloat()
                val st = states[key]
                val col = when (st?.state) { "CROP" -> if (st.ripe) Pal.AMBER else Pal.GREEN; "EMPTY" -> soil; else -> 0x4DFFFFFF }
                val seed = ps[key]?.let { Seeds.of(it) }
                val n = Seeds.PLOTS.indexOf(key) + 1
                val tv = text(if (seed != null) "$n\n${seed.emoji}" else "$n", 13f, bold = true).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "Ô $n ${seed?.name ?: ""}"
                    background = DiamondDrawable(col)
                    springy { pickPlotSeed(key) { drawMap(Live.get()) } }
                }
                map.addView(tv, FrameLayout.LayoutParams(tileW, tileH).apply {
                    leftMargin = ((c.x - minX) * sx - tileW / 2f).toInt(); topMargin = (c.y * sx + dpi(2)).toInt()
                })
            }
        }

        container.addView(collapsible("Nâng cao", onExpand = { map.post { drawMap(Live.get()) } }) {
            addView(stepper("Nghỉ giữa các vòng", f.intervalSec, 20, 1800, 10, { "${it}s" }) { v -> save { it.copy(farm = it.farm.copy(intervalSec = v)) } })
            addView(divider())
            addView(stepper("Số ô kiểm tra mỗi vòng", f.maxProbes, 1, 8, 1, { "$it" }) { v -> save { it.copy(farm = it.farm.copy(maxProbes = v)) } })
            addView(divider())
            addView(text("Hạt riêng từng ô", 16f).apply { setPadding(0, dpi(10), 0, dpi(4)) })
            addView(map, lp(MATCH, dpi(250)))
            addView(hbox(16) {
                gravity = Gravity.CENTER
                setPadding(0, dpi(6), 0, dpi(6))
                listOf(Pal.GREEN to "Đang trồng", Pal.AMBER to "Chín", soil to "Trống", 0x4DFFFFFF to "Chưa thấy").forEach { (c, s) ->
                    addView(hbox(6) {
                        addView(View(context).apply { background = round(c, 99f) }, lp(dpi(9), dpi(9)))
                        addView(text(s, 12.5f, Pal.SUB))
                    })
                }
            })
        })
        var last: Any? = null
        return { t -> if (map.isShown && t.plots != last) { last = t.plots; drawMap(t) } }
    }

    private fun buildMergeSettings(container: LinearLayout) {
        val m = settings().merge
        lateinit var energyWaitRow: LinearLayout
        container.addView(card("Tốc độ") {
            addView(segmented(MergeSpeed.values().map { it.label }, m.speed.ordinal) { idx -> save { it.copy(merge = it.merge.copy(speed = MergeSpeed.values()[idx])) } })
        })
        container.addView(card {
            addView(switchRow("Tự giao đơn đủ đồ", m.deliverOrders) { v -> save { it.copy(merge = it.merge.copy(deliverOrders = v)) } })
            addView(divider())
            addView(switchRow("Hết thể lực thì chờ hồi", m.waitForEnergy) { v ->
                save { it.copy(merge = it.merge.copy(waitForEnergy = v)) }
                setRowEnabled(energyWaitRow, v)
            })
        })
        container.addView(collapsible("Nâng cao") {
            energyWaitRow = stepper("Thời gian chờ", m.energyWaitMin, 5, 240, 5, { "$it phút" }) { v -> save { it.copy(merge = it.merge.copy(energyWaitMin = v)) } }
            setRowEnabled(energyWaitRow, m.waitForEnergy)
            addView(energyWaitRow)
            addView(divider())
            addView(switchRow("Giữ món cuối cho đơn hàng", m.protectChecked) { v -> save { it.copy(merge = it.merge.copy(protectChecked = v)) } })
            addView(divider())
            addView(stepper("Số thao tác tối đa", m.maxActions, 50, 3000, 50, { "$it" }) { v -> save { it.copy(merge = it.merge.copy(maxActions = v)) } })
        })
    }

    private fun buildIntelSettings(container: LinearLayout) {
        val n = settings().intel
        container.addView(card {
            addView(switchRow("Tự nhận thưởng", n.claimRewards) { v -> save { it.copy(intel = it.intel.copy(claimRewards = v)) } })
            addView(divider())
            addView(switchRow("Ưu tiên nhiệm vụ hiếm", n.highRarityFirst) { v -> save { it.copy(intel = it.intel.copy(highRarityFirst = v)) } })
        })
        container.addView(collapsible("Nâng cao") {
            lateinit var fleetWaitRow: LinearLayout
            addView(switchRow("Chờ khi hạm đội bận", n.waitForFleet) { v ->
                save { it.copy(intel = it.intel.copy(waitForFleet = v)) }
                setRowEnabled(fleetWaitRow, v)
            })
            addView(divider())
            fleetWaitRow = stepper("Chờ tối thiểu", n.fleetWaitSec, 5, 60, 5, { "${it}s" }) { v -> save { it.copy(intel = it.intel.copy(fleetWaitSec = v)) } }
            setRowEnabled(fleetWaitRow, n.waitForFleet)
            addView(fleetWaitRow)
            addView(divider())
            addView(stepper("Số lượt tối đa", n.maxMissions, 10, 200, 10, { "$it" }) { v -> save { it.copy(intel = it.intel.copy(maxMissions = v)) } })
        })
    }

    private fun buildSiegeSettings(container: LinearLayout) {
        val sg = settings().siege
        container.addView(card("Mục tiêu") {
            addView(choiceList(SiegeTargetMode.values().map { it.label }, sg.targetMode.ordinal) { idx -> save { it.copy(siege = it.siege.copy(targetMode = SiegeTargetMode.values()[idx])) } })
        })
        container.addView(card {
            addView(switchRow("Tự nhận rương", sg.claimChests) { v -> save { it.copy(siege = it.siege.copy(claimChests = v)) } })
        })
        container.addView(collapsible("Nâng cao") {
            addView(switchRow("Chờ khi hạm đội bận hoặc sửa", sg.waitForFleet) { v -> save { it.copy(siege = it.siege.copy(waitForFleet = v)) } })
            addView(divider())
            addView(stepper("Số lượt tối đa", sg.maxDispatches, 10, 500, 10, { "$it" }) { v -> save { it.copy(siege = it.siege.copy(maxDispatches = v)) } })
        })
    }

    private fun setRowEnabled(view: View, enabled: Boolean) {
        view.alpha = if (enabled) 1f else 0.4f
        fun apply(v: View) {
            v.isEnabled = enabled
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) apply(v.getChildAt(i))
            }
        }
        apply(view)
    }

    // ------------------------------------------------------------------ farm helpers

    private fun settings(): AppSettings = SettingsStore.get(this)
    private fun save(t: (AppSettings) -> AppSettings) = SettingsStore.update(this, t)

    private fun move(idx: Int, d: Int) = save { a ->
        val p = a.farm.priority.toMutableList()
        val t = p[idx]
        p[idx] = p[idx + d]
        p[idx + d] = t
        a.copy(farm = a.farm.copy(priority = p))
    }

    private fun pickPlotSeed(key: String, done: () -> Unit) {
        val cur = settings().farm.plotSeed[key]
        lateinit var dlg: android.app.Dialog
        fun choice(label: String, emoji: String?, seed: Int?): View = vbox(gapDp = 6) {
            gravity = Gravity.CENTER
            background = pressable(round(if (seed == cur) Pal.alpha(Pal.CYAN, 0x66) else 0x1FFFFFFF, 18f), 18f)
            addView(if (emoji != null) text(emoji, 24f) else icon(Ico.LOG, 26), lp(WRAP, dpi(30)))
            addView(text(label, 13f).apply { gravity = Gravity.CENTER; maxLines = 1 }, lp(MATCH, WRAP))
            springy {
                save { a -> a.copy(farm = a.farm.copy(plotSeed = if (seed == null) a.farm.plotSeed - key else a.farm.plotSeed + (key to seed))) }
                dlg.dismiss()
                done()
            }
        }
        val grid = vbox(gapDp = 8) {
            val all = listOf(choice("Theo thứ tự", null, null)) + Seeds.ALL.map { choice(it.name, it.emoji, it.slot) }
            all.chunked(3).forEach { row ->
                addView(hbox(8) {
                    row.forEach { addView(it, lp(0, dpi(76), 1f)) }
                    repeat(3 - row.size) { addView(View(context), lp(0, 1, 1f)) }
                })
            }
        }
        dlg = glassSheet(root, "Hạt cho ô ${Seeds.PLOTS.indexOf(key) + 1}", ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(grid) }, emptyList())
    }

    /** Isometric plot tile. */
    private inner class DiamondDrawable(private val fill: Int) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { pathEffect = android.graphics.CornerPathEffect(dp(7f)) }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; val m = dp(1.5f)
            val path = android.graphics.Path().apply {
                moveTo(b.exactCenterX(), b.top + m); lineTo(b.right - m, b.exactCenterY())
                lineTo(b.exactCenterX(), b.bottom - m); lineTo(b.left + m, b.exactCenterY()); close()
            }
            p.style = android.graphics.Paint.Style.FILL; p.color = fill; c.drawPath(path, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = dp(1f); p.color = 0x73FFFFFF; c.drawPath(path, p)
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ------------------------------------------------------------------ log

    private fun logTab(): ScrollView = page(20) {
        val body = text("", 13.5f).apply { setTextIsSelectable(true); setLineSpacing(dp(5f), 1f) }
        addView(hbox(10) {
            setPadding(dpi(6), 0, 0, dpi(4))
            addView(bigTitle("Nhật ký"), lp(0, WRAP, 1f))
            addView(glassIcon(wall.backdrop, Ico.COPY, "Sao chép") {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", Logbook.snapshot().joinToString("\n")))
                Toast.makeText(this@MainActivity, "Đã sao chép", Toast.LENGTH_SHORT).show()
            })
            addView(glassIcon(wall.backdrop, Ico.TRASH, "Xóa") { Logbook.clear() })
        })
        addView(card { addView(body) })
        renderLog = { l ->
            // Newest first: what just happened is what one opens the log for.
            body.text = if (l.isEmpty()) "Chưa có gì" else SpannableStringBuilder().apply {
                l.asReversed().forEachIndexed { i, line ->
                    if (i > 0) append('\n')
                    val at = length
                    append(line)
                    setSpan(ForegroundColorSpan(Pal.DIM), at, minOf(length, at + 8), 0)
                    if ("[Lỗi]" in line || "[Dừng]" in line) setSpan(ForegroundColorSpan(0xFFFF9AA3.toInt()), minOf(length, at + 8), length, 0)
                }
            }
        }
    }

    // ------------------------------------------------------------------ app tab

    private fun appTab(): ScrollView = page(20) {
        val s = settings()
        addView(bigTitle("Ứng dụng").apply { setPadding(dpi(6), dpi(4), 0, dpi(8)) })
        addView(updateCard())
        addView(card {
            addView(hbox(12) {
                minimumHeight = dpi(48)
                addView(text("Phiên bản ${BuildConfig.VERSION_NAME}", 16f), lp(0, WRAP, 1f))
                addView(softButton("Kiểm tra") { checkUpdate() }, lp(WRAP, WRAP))
            })
            addView(divider())
            addView(switchRow("Tự kiểm tra bản mới", s.autoCheckUpdates) { v -> save { it.copy(autoCheckUpdates = v) }; Updates.schedule(this@MainActivity) })
            addView(divider())
            addView(hbox(12) {
                minimumHeight = dpi(48)
                addView(text("Link cập nhật", 16f), lp(0, WRAP, 1f))
                addView(icon(Ico.RIGHT, 18, Pal.DIM))
                setOnClickListener { editUpdateUrl() }
            })
        })
        addView(card("Quyền") {
            permissions().forEachIndexed { i, p -> if (i > 0) addView(divider()); addView(permRow(p)) }
        })
    }

    // ------------------------------------------------------------------ permissions

    private class Perm(
        val title: String,
        val hint: String?,
        val ok: Boolean,
        val required: Boolean,
        val action: () -> Unit,
        val extra: Pair<String, () -> Unit>? = null,
    )

    private fun permissions(): List<Perm> {
        val list = ArrayList<Perm>()
        val appName = getString(R.string.app_name)
        list += Perm(
            "Hiển thị trên ứng dụng khác",
            null,
            Settings.canDrawOverlays(this),
            required = true,
            { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) },
        )
        val acc = AutoTouchService.isRunning()
        val accEnabled = AutoTouchService.isEnabledInSettings(this)
        list += Perm(
            "Trợ năng “$appName”",
            when {
                acc -> null
                accEnabled -> "Đã bật nhưng hệ thống đang ngắt — tắt rồi bật lại"
                else -> "Ứng dụng đã cài › $appName. Nếu mục bị mờ: Mở khóa › ⋮ › Cho phép cài đặt hạn chế"
            },
            acc,
            required = true,
            { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            if (!acc) "Mở khóa" to { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } else null,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            val ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            list += Perm(
                "Thông báo",
                null,
                ok,
                required = false,
                { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        list += Perm(
            "Không giới hạn pin",
            null,
            pm.isIgnoringBatteryOptimizations(packageName),
            required = false,
            {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                try { startActivity(i) } catch (_: Throwable) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            },
        )
        return list
    }

    private fun permRow(p: Perm): View = hbox(12) {
        minimumHeight = dpi(48)
        addView(icon(if (p.ok) Ico.CHECK else Ico.ALERT, 22, if (p.ok) Pal.GREEN else Pal.AMBER).apply { contentDescription = if (p.ok) "Đã cấp" else "Chưa cấp" })
        addView(vbox(gapDp = 4) {
            addView(text(p.title, 16f))
            if (p.hint != null) addView(text(p.hint, 13f, Pal.SUB))
        }, lp(0, WRAP, 1f))
        if (!p.ok) addView(vbox(gapDp = 6) {
            addView(softButton("Cấp") { p.action() })
            p.extra?.let { (label, act) -> addView(softButton(label) { act() }) }
        }, lp(WRAP, WRAP))
    }

    // ------------------------------------------------------------------ actions

    private fun toggleBubble() {
        if (Live.get().serviceOn) {
            startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
            return
        }
        val firstMissing = permissions().firstOrNull { it.required && !it.ok }
        if (firstMissing != null) {
            Toast.makeText(this, "Cần cấp quyền: ${firstMissing.title}", Toast.LENGTH_LONG).show()
            firstMissing.action()
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // Android 14+: force "entire screen" so the user can't pick a single app by mistake.
        val intent = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        projectionLauncher.launch(intent)
    }

    private fun openGame() {
        packageManager.getLaunchIntentForPackage(GAME_PACKAGE)?.let { startActivity(it) }
    }

    private fun editUpdateUrl() {
        val edt = EditText(this).apply {
            hint = "https://…/version.json"
            setText(settings().updateUrl)
            setTextColor(Pal.TEXT); setHintTextColor(Pal.DIM); textSize = 15f
            background = round(Pal.WELL, 16f)
            setPadding(dpi(14), dpi(14), dpi(14), dpi(14))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        glassSheet(root, "Link cập nhật", edt, listOf(SheetAction("Hủy"), SheetAction("Lưu", primary = true) {
            val raw = edt.text.toString().trim()
            if (raw.isNotEmpty() && !raw.startsWith("https://", true)) Toast.makeText(this, "Link phải bắt đầu bằng https://", Toast.LENGTH_SHORT).show()
            else save { it.copy(updateUrl = raw) }
        }))
    }

    private fun checkUpdate() {
        if (settings().updateUrl.isBlank()) { editUpdateUrl(); return }
        Toast.makeText(this, "Đang kiểm tra…", Toast.LENGTH_SHORT).show()
        Updates.check(this, manual = true) { err ->
            runOnUiThread {
                if (err != null) Toast.makeText(this, "Lỗi kiểm tra: $err", Toast.LENGTH_LONG).show()
                else window.decorView.postDelayed({ if (Updates.state.step == UpdateStep.NONE) Toast.makeText(this, "Bạn đang dùng bản mới nhất", Toast.LENGTH_SHORT).show() }, 100)
            }
        }
    }

    /** One line about the new version, with the one thing to do next. Absent when there is none. */
    private fun updateCard(): View {
        val title = text("", 16f, bold = true)
        val act = softButton("") {}
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Pal.CYAN)
            indeterminateTintList = progressTintList
        }
        val card = card {
            addView(hbox(12) {
                minimumHeight = dpi(44)
                addView(title.apply {
                    minHeight = dpi(44); gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener { Updates.state.info?.let { showChangelog(it) } }
                }, lp(0, WRAP, 1f))
                addView(act, lp(WRAP, WRAP))
            })
            addView(bar)
        }
        renderUpdate = { u ->
            val v = u.info?.versionName
            card.visibility = if (u.step == UpdateStep.NONE) View.GONE else View.VISIBLE
            title.text = when (u.step) {
                UpdateStep.NONE -> ""
                UpdateStep.AVAILABLE -> "Có bản $v"
                UpdateStep.DOWNLOADING -> "Đang tải $v"
                UpdateStep.READY -> "Bản $v đã sẵn sàng"
                UpdateStep.INSTALLING -> "Đang cài $v"
                UpdateStep.WRONG_KEY -> "Không cài đè bản $v được vì khác khóa ký. Gỡ app rồi cài lại từ trang tải."
            }
            bar.visibility = if (u.step == UpdateStep.DOWNLOADING) View.VISIBLE else View.GONE
            bar.isIndeterminate = u.percent < 0
            if (u.percent >= 0) bar.progress = u.percent
            val (label, run) = when (u.step) {
                UpdateStep.AVAILABLE -> "Tải" to { Updates.download(this) }
                UpdateStep.READY -> "Cài" to { installUpdate() }
                UpdateStep.WRONG_KEY -> "Trang tải" to { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://h-edutech.io.vn"))) }
                else -> "" to {}
            }
            act.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
            act.text = label
            act.setOnClickListener { run() }
        }
        return card
    }

    private fun showChangelog(info: UpdateInfo) {
        val ready = Updates.state.step == UpdateStep.READY
        glassSheet(root, "Bản ${info.versionName}", ScrollView(this).apply { addView(text(info.changelog, 15f, Pal.SUB)) },
            listOfNotNull(if (info.forceUpdate && ready) null else SheetAction("Đóng"), if (ready) SheetAction("Cài", primary = true) { installUpdate() } else null),
            cancelable = !(info.forceUpdate && ready))
    }

    private fun installUpdate() {
        if (Live.get().mode != Mode.NONE) {
            Toast.makeText(this, "Bot đang chạy, dừng bot rồi cài", Toast.LENGTH_LONG).show()
            return
        }
        // The "allow this source" question comes from the installer itself, right where it is needed.
        Updates.install(this)
    }

    companion object {
        const val GAME_PACKAGE = "com.thegioinuoc.vn"
        const val EXTRA_MODE = "open_mode"
    }
}
