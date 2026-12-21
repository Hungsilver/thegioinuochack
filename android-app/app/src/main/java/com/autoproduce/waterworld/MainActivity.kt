package com.autoproduce.waterworld

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
import com.autoproduce.waterworld.ui.MATCH
import com.autoproduce.waterworld.ui.Pal
import com.autoproduce.waterworld.ui.WRAP
import com.autoproduce.waterworld.ui.chip
import com.autoproduce.waterworld.ui.choiceList
import com.autoproduce.waterworld.ui.divider
import com.autoproduce.waterworld.ui.dp
import com.autoproduce.waterworld.ui.dpi
import com.autoproduce.waterworld.ui.hbox
import com.autoproduce.waterworld.ui.iconBadge
import com.autoproduce.waterworld.ui.lp
import com.autoproduce.waterworld.ui.pill
import com.autoproduce.waterworld.ui.ripple
import com.autoproduce.waterworld.ui.round
import com.autoproduce.waterworld.ui.segmented
import com.autoproduce.waterworld.ui.stepper
import com.autoproduce.waterworld.ui.switchRow
import com.autoproduce.waterworld.ui.text
import com.autoproduce.waterworld.ui.vbox
import com.autoproduce.waterworld.vision.FarmVision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var content: FrameLayout
    private lateinit var tabBar: LinearLayout
    private var tab = 0
    private var activeMode: Mode? = null
    private var renderLive: ((Telemetry) -> Unit)? = null
    private var renderLog: ((List<String>) -> Unit)? = null

    private val onLive: (Telemetry) -> Unit = { t -> runOnUiThread { renderLive?.invoke(t) } }
    private val onLog: (List<String>) -> Unit = { l -> runOnUiThread { renderLog?.invoke(l) } }
    private val onTouchSvc: (Boolean) -> Unit = { runOnUiThread { refreshPermissionsScreen() } }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (activeMode != null) showTab(0)
        }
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
        window.statusBarColor = Pal.BG
        window.navigationBarColor = Pal.BG2
        setContentView(buildRoot())
        onBackPressedDispatcher.addCallback(this, backCallback)
        if (!handleIntent(intent)) showTab(0)
        Live.listen(onLive)
        Logbook.listen(onLog)
        AutoTouchService.listen(onTouchSvc)
        if (SettingsStore.get(this).autoCheckUpdates) checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsScreen() // permissions may have changed in Settings
    }

    override fun onDestroy() {
        Live.unlisten(onLive)
        Logbook.unlisten(onLog)
        AutoTouchService.unlisten(onTouchSvc)
        ui.cancel()
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?): Boolean {
        val raw = intent?.getStringExtra(EXTRA_MODE) ?: return false
        intent.removeExtra(EXTRA_MODE)
        val m = Mode.values().firstOrNull { it.name == raw } ?: Mode.NONE
        if (m in Mode.BOTS) {
            showTab(0)
            openMode(m)
        } else {
            showTab(0)
        }
        return true
    }

    private fun refreshPermissionsScreen() {
        if (activeMode == null && (tab == 0 || tab == 2)) showTab(tab)
    }

    // ------------------------------------------------------------------ shell

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.BG) }
        content = FrameLayout(this)
        root.addView(content, lp(MATCH, 0, 1f))
        tabBar = hbox(gapDp = 4) {
            setBackgroundColor(Pal.BG2)
            setPadding(dpi(8), dpi(6), dpi(8), dpi(8))
        }
        listOf("🏠" to "Trang chủ", "📜" to "Nhật ký", "⚙" to "Ứng dụng").forEachIndexed { i, (ic, name) ->
            tabBar.addView(vbox {
                gravity = Gravity.CENTER
                setPadding(0, dpi(6), 0, dpi(6))
                addView(text(ic, 18f).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
                addView(text(name, 12f, Pal.SUB).apply { gravity = Gravity.CENTER; setPadding(0, dpi(3), 0, 0) }, lp(MATCH, WRAP))
                isClickable = true
                setOnClickListener { showTab(i) }
            }, lp(0, WRAP, 1f))
        }
        root.addView(tabBar, lp(MATCH, WRAP))
        return root
    }

    private fun showTab(i: Int) {
        tab = i
        activeMode = null
        backCallback.isEnabled = false
        tabBar.visibility = View.VISIBLE
        renderLive = null
        renderLog = null
        for (k in 0 until tabBar.childCount) {
            val v = tabBar.getChildAt(k) as LinearLayout
            v.background = if (k == i) round(Pal.CARD, 999f) else null
            (v.getChildAt(1) as TextView).apply {
                setTextColor(if (k == i) Pal.CYAN else Pal.SUB)
                setTypeface(null, if (k == i) Typeface.BOLD else Typeface.NORMAL)
            }
        }
        content.removeAllViews()
        content.addView(when (i) { 0 -> homeTab(); 1 -> logTab(); else -> appTab() })
        renderLive?.invoke(Live.get())
        renderLog?.invoke(Logbook.snapshot())
    }

    private fun openMode(mode: Mode) {
        activeMode = mode
        backCallback.isEnabled = true
        tabBar.visibility = View.GONE
        renderLive = null
        renderLog = null
        content.removeAllViews()
        content.addView(modePage(mode))
        renderLive?.invoke(Live.get())
    }

    private fun page(build: LinearLayout.() -> Unit): ScrollView = ScrollView(this).apply {
        isFillViewport = true
        addView(vbox(gapDp = 14) {
            setPadding(dpi(16), dpi(14), dpi(16), dpi(24))
            build()
        })
    }

    private fun card(title: String? = null, sub: String? = null, build: LinearLayout.() -> Unit): LinearLayout = vbox(padDp = 16, gapDp = 12) {
        background = round(Pal.CARD, 20f, Pal.LINE, 1f)
        if (title != null) addView(vbox(gapDp = 4) {
            addView(text(title, 16f, Pal.TEXT, bold = true))
            if (sub != null) addView(text(sub, 12.5f, Pal.SUB))
        })
        build()
    }

    private fun collapsible(title: String, onExpand: (() -> Unit)? = null, build: LinearLayout.() -> Unit): LinearLayout {
        var open = false
        val arrow = text("⌄", 18f, Pal.SUB)
        val body = vbox(gapDp = 12) {
            setPadding(0, dpi(12), 0, 0)
            visibility = View.GONE
            build()
        }
        val header = hbox(8) {
            setPadding(0, dpi(2), 0, dpi(2))
            isClickable = true
            background = ripple(round(Color.TRANSPARENT, 12f))
            addView(text(title, 15.5f, Pal.TEXT, bold = true), lp(0, WRAP, 1f))
            addView(arrow)
            setOnClickListener {
                open = !open
                body.visibility = if (open) View.VISIBLE else View.GONE
                arrow.text = if (open) "⌃" else "⌄"
                if (open) onExpand?.invoke()
            }
        }
        return vbox(padDp = 16) {
            background = round(Pal.CARD, 20f, Pal.LINE, 1f)
            addView(header)
            addView(body)
        }
    }

    // ------------------------------------------------------------------ home

    private fun homeTab(): View = page {
        val heroStatus = text("", 12.5f, Pal.SUB).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val heroDot = View(this@MainActivity)
        val heroBtn = pill("", Pal.CYAN, sizeSp = 14f) { toggleBubble() }
        val hero = FrameLayout(this@MainActivity).apply {
            background = round(Pal.BG2, 22f)
            clipToOutline = true
        }
        hero.addView(ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.hero_banner)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(MATCH, dpi(176)))
        hero.addView(View(this@MainActivity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x55081227, 0x99081227.toInt(), 0xF0081227.toInt()))
        }, FrameLayout.LayoutParams(MATCH, dpi(176)))
        val col = vbox(gapDp = 10) {
            setPadding(dpi(16), dpi(18), dpi(16), dpi(14))
            addView(hbox(12) {
                addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.logo_round); elevation = dp(6f) }, lp(dpi(58), dpi(58)))
                addView(vbox(gapDp = 3) {
                    addView(text("TGN Auto", 24f, Color.WHITE, bold = true).apply { setShadowLayer(8f, 0f, 2f, 0xAA000000.toInt()) })
                    addView(text("Thế Giới Nước Sinh Tồn • v${BuildConfig.VERSION_NAME}", 12f, 0xFFDDE7FF.toInt()).apply { setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt()) })
                }, lp(0, WRAP, 1f))
            })
            addView(hbox(10) {
                addView(hbox(7) {
                    addView(heroDot, lp(dpi(9), dpi(9)))
                    addView(heroStatus, lp(0, WRAP, 1f))
                }, lp(0, WRAP, 1f))
                addView(heroBtn, lp(WRAP, WRAP))
            })
        }
        hero.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(hero, lp(MATCH, WRAP))

        val missing = permissions().filter { !it.ok }
        if (missing.isNotEmpty()) {
            addView(card("Cần cấp ${missing.size} quyền", "Cấp lần lượt các quyền dưới đây (chỉ làm một lần).") {
                missing.forEach { p -> addView(permRow(p)) }
            })
        }

        val modeUpdaters = ArrayList<(Telemetry) -> Unit>()
        addView(card("Chế độ tự động") {
            Mode.BOTS.forEachIndexed { idx, m ->
                if (idx > 0) addView(divider())
                val sub = text("", 12.5f, Pal.SUB).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                val trailing = text("›", 20f, Pal.DIM)
                addView(hbox(12) {
                    setPadding(dpi(4), dpi(8), dpi(4), dpi(8))
                    isClickable = true
                    background = ripple(round(Color.TRANSPARENT, 14f))
                    setOnClickListener { openMode(m) }
                    addView(iconBadge(m, 44))
                    addView(vbox(gapDp = 3) {
                        addView(text(m.title, 15f, Pal.TEXT, bold = true))
                        addView(sub)
                    }, lp(0, WRAP, 1f))
                    addView(trailing)
                })
                modeUpdaters += { t ->
                    val running = t.mode == m
                    sub.text = t.statLine(m) ?: m.tagline
                    if (running) {
                        trailing.text = "● Đang chạy"
                        trailing.textSize = 12.5f
                        trailing.setTextColor(Pal.mode(m))
                        trailing.setTypeface(null, Typeface.BOLD)
                    } else {
                        trailing.text = "›"
                        trailing.textSize = 20f
                        trailing.setTextColor(Pal.DIM)
                        trailing.setTypeface(null, Typeface.NORMAL)
                    }
                }
            }
        })

        renderLive = { t ->
            heroBtn.text = if (t.serviceOn) "Tắt bong bóng" else "▶  Bật bong bóng"
            heroBtn.background = ripple(round(if (t.serviceOn) Pal.CARD_HI else Pal.CYAN, 999f, if (t.serviceOn) Pal.LINE else 0, if (t.serviceOn) 1f else 0f))
            heroBtn.setTextColor(if (t.serviceOn) Pal.TEXT else Pal.BG)
            heroStatus.text = when {
                !t.serviceOn -> "Bong bóng đang tắt"
                t.mode != Mode.NONE -> "${t.mode.title} • ${t.status}"
                else -> t.error?.takeIf { t.phase == Phase.ERROR } ?: "Sẵn sàng — chạm bong bóng trong game"
            }
            heroDot.background = round(if (t.serviceOn) Pal.phase(if (t.phase == Phase.IDLE) Phase.WORKING else t.phase) else Pal.DIM, 999f)
            modeUpdaters.forEach { it(t) }
        }

        addView(card("Cách dùng") {
            listOf(
                "1" to "Bấm “Bật bong bóng”, cho phép ghi toàn màn hình.",
                "2" to "Trong game, mở đúng màn của chế độ muốn chạy (Nông trại, Hợp nhất, Tình báo liên minh hoặc Bản đồ thế giới khi có Tranh Đoạt Thành Trì).",
                "3" to "Chạm bong bóng → ▶. Chạm ra ngoài bảng để đóng; kéo bong bóng xuống ✕ để tắt.",
            ).forEach { (n, s) ->
                addView(hbox(12) {
                    addView(text(n, 14f, Pal.BG, bold = true).apply { gravity = Gravity.CENTER; background = round(Pal.GOLD, 999f) }, lp(dpi(26), dpi(26)))
                    addView(text(s, 13.5f, Pal.TEXT), lp(0, WRAP, 1f))
                })
            }
            addView(text("🛡  Bot không bao giờ chạm Kim cương, Tăng tốc hay Mua thể lực.", 12.5f, Pal.GOLD))
        })
    }

    // ------------------------------------------------------------------ mode subpage

    private fun modePage(mode: Mode): View {
        val accent = Pal.mode(mode)
        val topBar = hbox(12) {
            setBackgroundColor(Pal.BG2)
            setPadding(dpi(12), dpi(10), dpi(16), dpi(10))
            addView(text("‹", 26f, Pal.TEXT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Quay lại"
                background = ripple(round(Color.TRANSPARENT, 999f))
                setOnClickListener { showTab(0) }
            }, lp(dpi(40), dpi(40)))
            addView(iconBadge(mode, 40))
            addView(vbox(gapDp = 2) {
                addView(text(mode.title, 17f, Pal.TEXT, bold = true))
                addView(text(mode.tagline, 12f, Pal.SUB))
            }, lp(0, WRAP, 1f))
        }

        val dot = View(this)
        val statusText = text("", 13.5f, Pal.TEXT)
        val countersRow = hbox(8)
        val summaryText = text("", 12f, Pal.SUB)
        var onLiveExtra: ((Telemetry) -> Unit)? = null

        val body = page {
            addView(card("Trạng thái") {
                addView(hbox(8) {
                    addView(dot, lp(dpi(9), dpi(9)))
                    addView(statusText, lp(0, WRAP, 1f))
                })
                addView(countersRow)
                addView(summaryText)
                addView(text("Từ lúc bật bong bóng", 11.5f, Pal.DIM))
            })

            when (mode) {
                Mode.FARM -> onLiveExtra = buildFarmSettings(this)
                Mode.MERGE -> buildMergeSettings(this)
                Mode.INTEL -> buildIntelSettings(this)
                Mode.SIEGE -> buildSiegeSettings(this)
                Mode.NONE -> {}
            }

            addView(collapsible("🛡  Quy tắc an toàn") {
                safetyRules(mode).forEach { rule -> addView(text("• $rule", 13f, Pal.GOLD)) }
            })
        }

        renderLive = { t ->
            val running = t.mode == mode
            dot.background = round(if (running) Pal.phase(t.phase) else Pal.DIM, 999f)
            statusText.text = if (running) "Đang chạy: ${t.status}" else "Chuẩn bị: ${mode.prep}"
            countersRow.removeAllViews()
            t.counters(mode).forEach { (k, v) ->
                countersRow.addView(vbox(gapDp = 2) {
                    setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
                    background = round(Pal.BG2, 12f)
                    addView(text("$v", 18f, accent, bold = true))
                    addView(text(k, 11.5f, Pal.SUB))
                }, lp(0, WRAP, 1f))
            }
            val sum = t.summary(mode).takeIf { it.isNotBlank() && it != "Chưa chạy" }
            summaryText.visibility = if (sum != null) View.VISIBLE else View.GONE
            summaryText.text = if (sum != null) "Lần gần nhất: $sum" else ""
            onLiveExtra?.invoke(t)
        }

        return vbox {
            addView(topBar, lp(MATCH, WRAP))
            addView(divider())
            addView(body, lp(MATCH, 0, 1f))
        }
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
        val seedList = vbox(gapDp = 8)
        fun drawList() {
            seedList.removeAllViews()
            val s = settings().farm
            s.priority.forEachIndexed { idx, slot ->
                val seed = Seeds.of(slot)
                val on = slot in s.enabled
                seedList.addView(hbox(10) {
                    setPadding(dpi(10), dpi(8), dpi(8), dpi(8))
                    background = round(if (on) Pal.CARD_HI else Pal.BG2, 14f)
                    addView(text("${idx + 1}", 12f, Pal.DIM).apply { gravity = Gravity.CENTER }, lp(dpi(18), WRAP))
                    addView(text(seed.emoji, 20f))
                    addView(text(seed.name, 14.5f, if (on) Pal.TEXT else Pal.DIM, bold = on), lp(0, WRAP, 1f))
                    addView(text(if (on) "☑" else "☐", 22f, if (on) Pal.GREEN else Pal.DIM).apply {
                        setPadding(dpi(6), 0, dpi(6), 0)
                        setOnClickListener {
                            save { a -> a.copy(farm = a.farm.copy(enabled = if (on) a.farm.enabled - slot else a.farm.enabled + slot)) }
                            drawList()
                        }
                    })
                    addView(text("↑", 20f, if (idx > 0) Pal.CYAN else Pal.LINE).apply {
                        setPadding(dpi(8), 0, dpi(8), 0)
                        setOnClickListener { if (idx > 0) { move(idx, -1); drawList() } }
                    })
                    addView(text("↓", 20f, if (idx < s.priority.size - 1) Pal.CYAN else Pal.LINE).apply {
                        setPadding(dpi(8), 0, dpi(8), 0)
                        setOnClickListener { if (idx < s.priority.size - 1) { move(idx, 1); drawList() } }
                    })
                })
            }
        }
        drawList()

        container.addView(card("Cơ bản") {
            addView(switchRow("Tự động gieo hạt", "Tắt = chỉ thu hoạch", f.autoPlant) { v ->
                save { it.copy(farm = it.farm.copy(autoPlant = v)) }
            })
            addView(divider())
            addView(vbox(gapDp = 4) {
                addView(text("Hạt giống ưu tiên", 14.5f, Pal.TEXT, bold = true))
                addView(text("Bot gieo hạt đầu tiên trong danh sách mà bạn đang có. Tick để chọn, ↑↓ để sắp xếp.", 12f, Pal.SUB))
            })
            addView(seedList)
        })

        val map = FrameLayout(this)
        fun drawMap(t: Telemetry) {
            map.removeAllViews()
            val states = t.plots.associateBy { it.key }
            val ps = settings().farm.plotSeed
            // Same isometric lattice as in the game: plot (i,j) = i*DL + j*DR, scaled to the card.
            val w = (map.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dpi(64))).toFloat()
            val minX = FarmVision.DL.x * 4 - 175f
            val spanX = -minX + FarmVision.DR.x + 175f
            val sx = w / spanX
            val tileW = (2 * 172f * sx * 0.94f).toInt()
            val tileH = (2 * 108f * sx * 0.94f).toInt()
            map.layoutParams = map.layoutParams?.apply { height = ((FarmVision.DL.y * 4 + FarmVision.DR.y + 216f) * sx).toInt() + dpi(4) }
            for (key in Seeds.PLOTS) {
                val (i, j) = key.split(',').map { it.toInt() }
                val c = FarmVision.DL * i.toFloat() + FarmVision.DR * j.toFloat()
                val x = (c.x - minX) * sx - tileW / 2f
                val y = c.y * sx + dpi(2)
                val st = states[key]
                val col = when (st?.state) { "CROP" -> if (st.ripe) Pal.GOLD else Pal.GREEN; "EMPTY" -> Color.parseColor("#B08350"); else -> Pal.DIM }
                val seed = ps[key]?.let { Seeds.of(it) }
                val tv = text("${Seeds.PLOTS.indexOf(key) + 1}\n${seed?.emoji ?: "⇅"}", 12f, Color.WHITE, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = ripple(DiamondDrawable(col, Pal.BG))
                    setOnClickListener { pickPlotSeed(key) { drawMap(Live.get()) } }
                }
                map.addView(tv, FrameLayout.LayoutParams(tileW, tileH).apply { leftMargin = x.toInt(); topMargin = y.toInt() })
            }
        }

        container.addView(collapsible("Nâng cao", onExpand = { map.post { drawMap(Live.get()) } }) {
            addView(stepper("Nghỉ giữa các vòng", null, f.intervalSec, 20, 1800, 10, { "${it}s" }) { v ->
                save { it.copy(farm = it.farm.copy(intervalSec = v)) }
            })
            addView(divider())
            addView(stepper("Số ô kiểm tra chín / vòng", null, f.maxProbes, 1, 8, 1, { "$it" }) { v ->
                save { it.copy(farm = it.farm.copy(maxProbes = v)) }
            })
            addView(divider())
            addView(vbox(gapDp = 4) {
                addView(text("Hạt riêng từng ô", 14.5f, Pal.TEXT, bold = true))
                addView(text("Chạm một ô để chọn hạt riêng cho ô đó. Màu = trạng thái lần quét gần nhất.", 12f, Pal.SUB))
            })
            addView(map, lp(MATCH, dpi(250)))
            addView(hbox(14) {
                listOf(Pal.GREEN to "Đang trồng", Color.parseColor("#B08350") to "Trống", Pal.DIM to "Khóa/không thấy").forEach { (c, s) ->
                    addView(hbox(5) {
                        addView(View(context).apply { background = round(c, 3f) }, lp(dpi(10), dpi(10)))
                        addView(text(s, 11.5f, Pal.SUB))
                    })
                }
            })
        })
        return { t -> if (map.isShown) drawMap(t) }
    }

    private fun buildMergeSettings(container: LinearLayout) {
        val m = settings().merge
        lateinit var energyWaitRow: LinearLayout
        container.addView(card("Cơ bản") {
            addView(text("Tốc độ", 14.5f, Pal.TEXT, bold = true))
            addView(segmented(MergeSpeed.values().map { it.label }, m.speed.ordinal, Pal.MERGE) { idx ->
                save { it.copy(merge = it.merge.copy(speed = MergeSpeed.values()[idx])) }
            })
            addView(divider())
            addView(switchRow("Tự giao đơn", "Chạm nút giao khi đơn hàng đã đủ đồ", m.deliverOrders) { v ->
                save { it.copy(merge = it.merge.copy(deliverOrders = v)) }
            })
            addView(divider())
            addView(switchRow("Chờ hồi thể lực", "Hết thể lực: đóng bảng mua (không mua), chờ rồi chạy tiếp", m.waitForEnergy) { v ->
                save { it.copy(merge = it.merge.copy(waitForEnergy = v)) }
                setRowEnabled(energyWaitRow, v)
            })
        })

        container.addView(collapsible("Nâng cao") {
            energyWaitRow = stepper("Thời gian chờ thể lực", null, m.energyWaitMin, 5, 240, 5, { "$it phút" }) { v ->
                save { it.copy(merge = it.merge.copy(energyWaitMin = v)) }
            }
            setRowEnabled(energyWaitRow, m.waitForEnergy)
            addView(energyWaitRow)
            addView(divider())
            addView(switchRow("Giữ đồ của đơn hàng", "Không gộp mất món cuối cùng có dấu ✓", m.protectChecked) { v ->
                save { it.copy(merge = it.merge.copy(protectChecked = v)) }
            })
            addView(divider())
            addView(stepper("Dừng sau … thao tác", null, m.maxActions, 50, 3000, 50, { "$it" }) { v ->
                save { it.copy(merge = it.merge.copy(maxActions = v)) }
            })
        })
    }

    private fun buildIntelSettings(container: LinearLayout) {
        val n = settings().intel
        container.addView(card("Cơ bản") {
            addView(switchRow("Tự nhận thưởng (✓)", "Chạm trực tiếp các ghim đã xong (không bấm Nhận Tất Cả khi bị khóa VIP)", n.claimRewards) { v ->
                save { it.copy(intel = it.intel.copy(claimRewards = v)) }
            })
            addView(divider())
            addView(switchRow("Ưu tiên nhiệm vụ hiếm", "Chạy Vàng → Tím → Xanh trước", n.highRarityFirst) { v ->
                save { it.copy(intel = it.intel.copy(highRarityFirst = v)) }
            })
        })

        container.addView(collapsible("Nâng cao") {
            lateinit var fleetWaitRow: LinearLayout
            addView(switchRow("Chờ hạm đội bận", "Khi cả 3 hạm đội đang bận, canh trên bản đồ đến khi có hạm đội về là chạy tiếp ngay", n.waitForFleet) { v ->
                save { it.copy(intel = it.intel.copy(waitForFleet = v)) }
                setRowEnabled(fleetWaitRow, v)
            })
            addView(divider())
            fleetWaitRow = stepper("Thời gian chờ tối thiểu", null, n.fleetWaitSec, 5, 60, 5, { "${it}s" }) { v ->
                save { it.copy(intel = it.intel.copy(fleetWaitSec = v)) }
            }
            setRowEnabled(fleetWaitRow, n.waitForFleet)
            addView(fleetWaitRow)
            addView(divider())
            addView(stepper("Dừng sau … lượt", null, n.maxMissions, 10, 200, 10, { "$it" }) { v ->
                save { it.copy(intel = it.intel.copy(maxMissions = v)) }
            })
        })
    }

    private fun buildSiegeSettings(container: LinearLayout) {
        val sg = settings().siege
        val targetOptions = SiegeTargetMode.values().map { mode ->
            val desc = when (mode) {
                SiegeTargetMode.GREEN_FLAG_FIRST -> "Đánh mục tiêu có cờ xanh trước, rồi Tấn công, rồi Phòng thủ"
                SiegeTargetMode.ATTACK_FIRST -> "Hết mục tiêu Tấn công thì chuyển sang Phòng thủ"
                SiegeTargetMode.DEFEND_FIRST -> "Hết mục tiêu Phòng thủ thì chuyển sang Tấn công"
                SiegeTargetMode.ATTACK_ONLY -> "Bỏ qua mục tiêu Phòng thủ"
                SiegeTargetMode.DEFEND_ONLY -> "Bỏ qua mục tiêu Tấn công"
            }
            mode.label to desc
        }
        container.addView(card("Cơ bản") {
            addView(text("Chế độ mục tiêu", 14.5f, Pal.TEXT, bold = true))
            addView(choiceList(targetOptions, sg.targetMode.ordinal, Pal.SIEGE) { idx ->
                save { it.copy(siege = it.siege.copy(targetMode = SiegeTargetMode.values()[idx])) }
            })
            addView(divider())
            addView(switchRow("Tự nhận rương hoạt động", "Tự mở bảng Tranh Đoạt Thành Trì để nhận rương vàng đã sáng", sg.claimChests) { v ->
                save { it.copy(siege = it.siege.copy(claimChests = v)) }
            })
        })

        container.addView(collapsible("Nâng cao") {
            addView(switchRow("Chờ hạm đội bận / sửa", "Khi cả 3 hạm đội đang hành quân hoặc sửa tàu, chờ trên bản đồ rồi xuất tiếp", sg.waitForFleet) { v ->
                save { it.copy(siege = it.siege.copy(waitForFleet = v)) }
            })
            addView(divider())
            addView(stepper("Dừng sau … lượt", null, sg.maxDispatches, 10, 500, 10, { "$it" }) { v ->
                save { it.copy(siege = it.siege.copy(maxDispatches = v)) }
            })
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
        val items = listOf("⇅  Theo danh sách ưu tiên") + Seeds.ALL.map { "${it.emoji}  ${it.name}" }
        AlertDialog.Builder(this)
            .setTitle("Ô số ${Seeds.PLOTS.indexOf(key) + 1} — gieo hạt gì?")
            .setItems(items.toTypedArray()) { _, which ->
                save { a ->
                    val m = a.farm.plotSeed.toMutableMap()
                    if (which == 0) m.remove(key) else m[key] = which - 1
                    a.copy(farm = a.farm.copy(plotSeed = m))
                }
                done()
            }
            .show()
    }

    /** Isometric plot tile. */
    private inner class DiamondDrawable(private val fill: Int, private val edge: Int) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds
            val path = android.graphics.Path().apply {
                moveTo(b.exactCenterX(), b.top.toFloat()); lineTo(b.right.toFloat(), b.exactCenterY())
                lineTo(b.exactCenterX(), b.bottom.toFloat()); lineTo(b.left.toFloat(), b.exactCenterY()); close()
            }
            p.style = android.graphics.Paint.Style.FILL; p.color = fill; c.drawPath(path, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = dp(2f); p.color = edge; c.drawPath(path, p)
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ------------------------------------------------------------------ log

    private fun logTab(): View {
        val box = vbox {
            setPadding(dpi(16), dpi(14), dpi(16), dpi(8))
        }
        val body = text("", 11.5f, Pal.SUB).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        val scroll = ScrollView(this).apply {
            addView(body)
            background = round(Pal.BG2, 16f, Pal.LINE, 1f)
            setPadding(dpi(12), dpi(10), dpi(12), dpi(10))
        }
        box.addView(hbox(8) {
            addView(text("Nhật ký", 16f, Pal.TEXT, bold = true), lp(0, WRAP, 1f))
            addView(chip("Sao chép") {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", Logbook.snapshot().joinToString("\n")))
                Toast.makeText(this@MainActivity, "Đã sao chép", Toast.LENGTH_SHORT).show()
            })
            addView(chip("Xóa") { Logbook.clear() })
        })
        box.addView(View(this), lp(MATCH, dpi(10)))
        box.addView(scroll, lp(MATCH, 0, 1f))
        renderLog = { l ->
            body.text = if (l.isEmpty()) "Chưa có gì." else l.joinToString("\n")
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        return box
    }

    // ------------------------------------------------------------------ app tab

    private fun appTab(): View = page {
        val s = settings()
        addView(card("Phiên bản & cập nhật", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") {
            addView(pill("Kiểm tra bản mới", Pal.CYAN, sizeSp = 14f) { checkUpdate(manual = true) }, lp(MATCH, WRAP))
            addView(divider())
            addView(switchRow("Tự kiểm tra khi mở app", "Kiểm tra bản cập nhật mới mỗi lần khởi động", s.autoCheckUpdates) { v ->
                save { it.copy(autoCheckUpdates = v) }
            })
        })

        val perms = permissions()
        val missing = perms.count { !it.ok }
        addView(card("Quyền", if (missing == 0) "Đã cấp đầy đủ các quyền cần thiết." else "Còn thiếu $missing quyền.") {
            perms.forEach { p -> addView(permRow(p)) }
        })

        addView(collapsible("Nâng cao") {
            val urlPreview = text(s.updateUrl.ifBlank { "Chưa đặt link cập nhật" }, 12f, Pal.DIM)
            addView(urlPreview)
            addView(chip("Link cập nhật") {
                editUpdateUrl { urlPreview.text = settings().updateUrl.ifBlank { "Chưa đặt link cập nhật" } }
            }, lp(MATCH, WRAP))
        })
    }

    // ------------------------------------------------------------------ permissions

    private class Perm(
        val title: String,
        val hint: String,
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
            "Để vẽ bong bóng nổi trên game",
            Settings.canDrawOverlays(this),
            required = true,
            { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) },
        )
        val acc = AutoTouchService.isRunning()
        val accEnabled = AutoTouchService.isEnabledInSettings(this)
        list += Perm(
            "Trợ năng “$appName”",
            when {
                acc -> "Để bot chạm và kéo thay bạn"
                accEnabled -> "Đã bật nhưng hệ thống đang ngắt — tắt rồi bật lại"
                else -> "Cài đặt › Trợ năng › Ứng dụng đã cài › $appName. Nếu mục bị mờ (Samsung/Android 13+): bấm “Mở khóa” › ⋮ › Cho phép cài đặt hạn chế"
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
                "Hiện nút Dừng nhanh trên thanh thông báo",
                ok,
                required = false,
                { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        list += Perm(
            "Không giới hạn pin",
            "Để Samsung/MIUI không tắt bot khi tắt màn hình",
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
        addView(text(if (p.ok) "✓" else "!", 15f, if (p.ok) Pal.BG else Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = round(if (p.ok) Pal.GREEN else Pal.AMBER, 999f)
        }, lp(dpi(28), dpi(28)))
        addView(vbox(gapDp = 3) {
            addView(text(p.title, 14f, Pal.TEXT, bold = true))
            addView(text(p.hint, 12f, Pal.SUB))
        }, lp(0, WRAP, 1f))
        if (!p.ok) addView(vbox(gapDp = 6) {
            addView(pill("Cấp", Pal.CYAN, sizeSp = 13f) { p.action() }.apply { setPadding(dpi(16), dpi(8), dpi(16), dpi(8)) })
            p.extra?.let { (label, act) -> addView(chip(label) { act() }.apply { setPadding(dpi(10), dpi(6), dpi(10), dpi(6)) }) }
        })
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

    private fun editUpdateUrl(onSaved: (() -> Unit)? = null) {
        val edt = EditText(this).apply {
            hint = "https://…/version.json hoặc https://github.com/user/repo"
            setText(settings().updateUrl)
        }
        AlertDialog.Builder(this)
            .setTitle("Link cập nhật")
            .setView(FrameLayout(this).apply { setPadding(dpi(20), dpi(8), dpi(20), 0); addView(edt) })
            .setPositiveButton("Lưu") { _, _ ->
                val raw = edt.text.toString().trim()
                if (raw.isNotEmpty() && !raw.startsWith("https://", true)) {
                    Toast.makeText(this, "Link phải bắt đầu bằng https://", Toast.LENGTH_SHORT).show()
                } else {
                    save { it.copy(updateUrl = raw) }
                    onSaved?.invoke()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun checkUpdate(manual: Boolean) {
        val url = settings().updateUrl.trim()
        if (url.isBlank()) { if (manual) editUpdateUrl(); return }
        if (manual) Toast.makeText(this, "Đang kiểm tra…", Toast.LENGTH_SHORT).show()
        ui.launch {
            try {
                val info = AppUpdater.checkForUpdate(url, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
                if (isFinishing) return@launch
                if (info == null) {
                    if (manual) Toast.makeText(this@MainActivity, "Bạn đang dùng bản mới nhất", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Có bản mới v${info.versionName}")
                    .setMessage(info.changelog)
                    .setCancelable(!info.forceUpdate)
                    .setPositiveButton("Cập nhật") { _, _ -> download(info) }
                    .apply { if (!info.forceUpdate) setNegativeButton("Để sau", null) }
                    .show()
            } catch (t: Throwable) {
                Logbook.log("[Cập nhật] ${t.message}")
                if (manual) Toast.makeText(this@MainActivity, "Lỗi kiểm tra: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun download(info: UpdateInfo) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            Toast.makeText(this, "Bật “Cho phép từ nguồn này” rồi bấm Cập nhật lại", Toast.LENGTH_LONG).show()
            return
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val dlg = AlertDialog.Builder(this).setTitle("Đang tải v${info.versionName}")
            .setView(FrameLayout(this).apply { setPadding(dpi(20), dpi(12), dpi(20), dpi(12)); addView(bar) })
            .setCancelable(false).show()
        ui.launch {
            try {
                val apk = AppUpdater.downloadApk(this@MainActivity, info) { pct, _, _ ->
                    runOnUiThread { if (pct >= 0) { bar.isIndeterminate = false; bar.progress = pct } else bar.isIndeterminate = true }
                }
                dlg.dismiss()
                if (!AppUpdater.installApk(this@MainActivity, apk)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
            } catch (t: Throwable) {
                dlg.dismiss()
                Logbook.log("[Cập nhật] Lỗi tải: ${t.message}")
                Toast.makeText(this@MainActivity, "Lỗi tải: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val GAME_PACKAGE = "com.thegioinuoc.vn"
        const val EXTRA_MODE = "open_mode"
    }
}
