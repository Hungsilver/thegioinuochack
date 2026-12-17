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
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
import com.autoproduce.waterworld.ui.dp
import com.autoproduce.waterworld.ui.dpi
import com.autoproduce.waterworld.ui.hbox
import com.autoproduce.waterworld.ui.lp
import com.autoproduce.waterworld.ui.pill
import com.autoproduce.waterworld.ui.ripple
import com.autoproduce.waterworld.ui.round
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
    private var renderLive: ((Telemetry) -> Unit)? = null
    private var renderLog: ((List<String>) -> Unit)? = null
    private lateinit var heroBtn: TextView
    private lateinit var heroStatus: TextView
    private lateinit var heroDot: View

    private val onLive: (Telemetry) -> Unit = { t -> runOnUiThread { renderHero(t); renderLive?.invoke(t) } }
    private val onLog: (List<String>) -> Unit = { l -> runOnUiThread { renderLog?.invoke(l) } }
    private val onTouchSvc: (Boolean) -> Unit = { runOnUiThread { if (tab == 0) showTab(0) } }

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

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if (tab == 0) showTab(0) }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Pal.BG
        window.navigationBarColor = Pal.BG2
        setContentView(buildRoot())
        showTab(0)
        Live.listen(onLive)
        Logbook.listen(onLog)
        AutoTouchService.listen(onTouchSvc)
        if (SettingsStore.get(this).autoCheckUpdates) checkUpdate(manual = false)
    }

    override fun onResume() {
        super.onResume()
        if (tab == 0) showTab(0) // permissions may have changed in Settings
    }

    override fun onDestroy() {
        Live.unlisten(onLive)
        Logbook.unlisten(onLog)
        AutoTouchService.unlisten(onTouchSvc)
        ui.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ shell

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.BG) }
        content = FrameLayout(this)
        root.addView(content, lp(MATCH, 0, 1f))
        tabBar = hbox {
            setBackgroundColor(Pal.BG2)
            setPadding(dpi(6), dpi(6), dpi(6), dpi(8))
        }
        listOf("🏠" to "Trang chủ", "🌾" to "Nông trại", "🧩" to "Hợp nhất", "🛰️" to "Tình báo", "⚔️" to "Thành trì", "📜" to "Nhật ký").forEachIndexed { i, (ic, name) ->
            tabBar.addView(vbox {
                gravity = Gravity.CENTER
                setPadding(0, dpi(6), 0, dpi(6))
                addView(text(ic, 18f).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
                addView(text(name, 10.5f, Pal.SUB).apply { gravity = Gravity.CENTER; setPadding(0, dpi(3), 0, 0) }, lp(MATCH, WRAP))
                isClickable = true
                setOnClickListener { showTab(i) }
            }, lp(0, WRAP, 1f))
        }
        root.addView(tabBar, lp(MATCH, WRAP))
        return root
    }

    private fun buildHero(): View {
        val hero = FrameLayout(this).apply {
            background = round(Pal.BG2, 22f)
            clipToOutline = true
        }
        hero.addView(ImageView(this).apply {
            setImageResource(R.drawable.hero_banner)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(MATCH, dpi(176)))
        hero.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x55081227, 0x99081227.toInt(), 0xF0081227.toInt()))
        }, FrameLayout.LayoutParams(MATCH, dpi(176)))
        heroStatus = text("", 12.5f, Pal.SUB).apply { maxLines = 2 }
        heroDot = View(this)
        heroBtn = pill("", Pal.CYAN, sizeSp = 14f) { toggleBubble() }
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
        renderHero(Live.get())
        return hero
    }

    private fun renderHero(t: Telemetry) {
        heroBtn.text = if (t.serviceOn) "Tắt bong bóng" else "▶  Bật bong bóng"
        heroBtn.background = ripple(round(if (t.serviceOn) Pal.CARD_HI else Pal.CYAN, 999f, if (t.serviceOn) Pal.LINE else 0, if (t.serviceOn) 1f else 0f))
        heroBtn.setTextColor(if (t.serviceOn) Pal.TEXT else Pal.BG)
        heroStatus.text = when {
            !t.serviceOn -> "Bong bóng đang tắt"
            t.mode == Mode.FARM -> "Nông trại • ${t.status}"
            t.mode == Mode.MERGE -> "Hợp nhất • ${t.status}"
            t.mode == Mode.INTEL -> "Tình báo • ${t.status}"
            t.mode == Mode.SIEGE -> "Thành trì • ${t.status}"
            else -> t.error?.takeIf { t.phase == Phase.ERROR } ?: "Sẵn sàng — chạm bong bóng trong game"
        }
        heroDot.background = round(if (t.serviceOn) Pal.phase(if (t.phase == Phase.IDLE) Phase.WORKING else t.phase) else Pal.DIM, 999f)
    }

    private fun showTab(i: Int) {
        tab = i
        renderLive = null; renderLog = null
        for (k in 0 until tabBar.childCount) {
            val v = tabBar.getChildAt(k) as LinearLayout
            v.background = if (k == i) round(Pal.CARD, 14f) else null
            (v.getChildAt(1) as TextView).setTextColor(if (k == i) Pal.CYAN else Pal.SUB)
        }
        content.removeAllViews()
        content.addView(when (i) { 0 -> homeTab(); 1 -> farmTab(); 2 -> mergeTab(); 3 -> intelTab(); 4 -> siegeTab(); else -> logTab() })
        renderLive?.invoke(Live.get())
        renderLog?.invoke(Logbook.snapshot())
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

    // ------------------------------------------------------------------ home

    private fun homeTab(): View = page {
        addView(buildHero(), lp(MATCH, WRAP))
        val perms = permissions()
        val missing = perms.count { !it.ok }
        addView(card(if (missing == 0) "✅ Đã đủ quyền" else "Cần cấp $missing quyền", if (missing == 0) "Bật bong bóng, mở game rồi chạm vào bong bóng để chọn chức năng." else "Cấp lần lượt các quyền dưới đây (chỉ làm một lần).") {
            perms.forEach { p -> addView(permRow(p)) }
        })

        val farmStats = text("", 13f, Pal.SUB)
        val mergeStats = text("", 13f, Pal.SUB)
        val intelStats = text("", 13f, Pal.SUB)
        val siegeStats = text("", 13f, Pal.SUB)
        addView(hbox(12) {
            addView(statCard("🌾", "Nông trại", Pal.FARM, farmStats) { showTab(1) }, lp(0, MATCH, 1f))
            addView(statCard("🧩", "Hợp nhất", Pal.MERGE, mergeStats) { showTab(2) }, lp(0, MATCH, 1f))
        })
        addView(hbox(12) {
            addView(statCard("🛰️", "Tình báo", Pal.INTEL, intelStats) { showTab(3) }, lp(0, MATCH, 1f))
            addView(statCard("⚔️", "Thành trì", Pal.SIEGE, siegeStats) { showTab(4) }, lp(0, MATCH, 1f))
        })
        renderLive = { t ->
            farmStats.text = "Thu hoạch ${t.harvested}\nĐã gieo ${t.planted}\n${t.farmRounds} vòng"
            mergeStats.text = "Gộp ${t.merges}\nGiao đơn ${t.orders}\nSinh đồ ${t.spawns}"
            intelStats.text = "Xuất quân ${t.intelDispatched}\nNhận thưởng ${t.intelClaimed}"
            siegeStats.text = "Xuất quân ${t.siegeDispatched}\nNhận rương ${t.siegeChests}"
        }

        addView(card("Cách dùng") {
            listOf(
                "1" to "Bấm “Bật bong bóng” và cho phép ghi màn hình (chọn Toàn màn hình).",
                "2" to "Vào game. Mở Nông trại (chạm 1 ô đất), Hợp nhất, hoặc Tình báo liên minh.",
                "3" to "Chạm bong bóng → Bắt đầu. Chạm ra ngoài bảng để đóng, kéo bong bóng xuống ✕ để tắt.",
            ).forEach { (n, s) ->
                addView(hbox(12) {
                    addView(text(n, 14f, Pal.BG, bold = true).apply { gravity = Gravity.CENTER; background = round(Pal.GOLD, 999f) }, lp(dpi(26), dpi(26)))
                    addView(text(s, 13.5f, Pal.TEXT), lp(0, WRAP, 1f))
                })
            }
            addView(text("🛡  Bot không bao giờ chạm Kim cương, Tăng tốc hay Mua thể lực.", 12.5f, Pal.GOLD))
        })

        addView(card("Cập nhật", "Phiên bản ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") {
            addView(hbox(10) {
                addView(chip("Kiểm tra bản mới") { checkUpdate(manual = true) }, lp(0, WRAP, 1f))
                addView(chip("Link cập nhật") { editUpdateUrl() }, lp(0, WRAP, 1f))
            })
        })
    }

    private fun statCard(icon: String, title: String, accent: Int, body: TextView, onClick: () -> Unit): View = vbox(padDp = 14, gapDp = 8) {
        background = ripple(round(Pal.CARD, 20f, Pal.LINE, 1f))
        isClickable = true
        setOnClickListener { onClick() }
        addView(hbox(8) {
            addView(text(icon, 20f))
            addView(text(title, 15f, accent, bold = true))
        })
        addView(body)
        addView(text("Cài đặt ›", 12f, Pal.CYAN))
    }

    private class Perm(val title: String, val hint: String, val ok: Boolean, val action: () -> Unit, val extra: Pair<String, () -> Unit>? = null)

    private fun permissions(): List<Perm> {
        val list = ArrayList<Perm>()
        list += Perm("Hiển thị trên ứng dụng khác", "Để vẽ bong bóng nổi trên game", Settings.canDrawOverlays(this), {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        val acc = AutoTouchService.isRunning()
        val accEnabled = AutoTouchService.isEnabledInSettings(this)
        list += Perm(
            "Trợ năng “TGN Auto”",
            when {
                acc -> "Để bot chạm và kéo thay bạn"
                accEnabled -> "Đã bật nhưng hệ thống đang ngắt — tắt rồi bật lại"
                else -> "Cài đặt › Trợ năng › Ứng dụng đã cài › TGN Auto. Nếu mục bị mờ (Samsung/Android 13+): bấm “Mở khóa” › ⋮ › Cho phép cài đặt hạn chế"
            },
            acc,
            { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            if (!acc) "Mở khóa" to { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } else null,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            val ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            list += Perm("Thông báo", "Hiện nút Dừng nhanh trên thanh thông báo", ok, { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) })
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        list += Perm("Không giới hạn pin", "Để Samsung/MIUI không tắt bot khi tắt màn hình", pm.isIgnoringBatteryOptimizations(packageName), {
            @SuppressLint("BatteryLife")
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (_: Throwable) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        })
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

    // ------------------------------------------------------------------ farm

    private fun settings(): AppSettings = SettingsStore.get(this)
    private fun save(t: (AppSettings) -> AppSettings) = SettingsStore.update(this, t)

    private fun farmTab(): View = page {
        val f = settings().farm
        addView(card("Nông trại tự động", "Thu hoạch bằng liềm, gieo hạt vào ô trống. Mở Nông trại trong game trước khi bắt đầu.") {
            addView(switchRow("Tự động gieo hạt", "Tắt = chỉ thu hoạch", f.autoPlant) { v -> save { it.copy(farm = it.farm.copy(autoPlant = v)) } })
            addView(stepper("Nghỉ giữa các vòng", f.intervalSec, 20, 1800, 10, { "${it}s" }) { v -> save { it.copy(farm = it.farm.copy(intervalSec = v)) } })
            addView(stepper("Số ô kiểm tra chín / vòng", f.maxProbes, 1, 8, 1, { "$it" }) { v -> save { it.copy(farm = it.farm.copy(maxProbes = v)) } })
        })

        // ---- plot map
        val map = FrameLayout(this@MainActivity)
        val mapCard = card("Bản đồ ô đất", "Chạm một ô để chọn hạt riêng cho ô đó. Màu = trạng thái lần quét gần nhất.") {
            addView(map, lp(MATCH, dpi(250)))
            addView(hbox(14) {
                listOf(Pal.GREEN to "Đang trồng", Color.parseColor("#B08350") to "Trống", Pal.DIM to "Khóa/không thấy").forEach { (c, s) ->
                    addView(hbox(5) { addView(View(context).apply { background = round(c, 3f) }, lp(dpi(10), dpi(10))); addView(text(s, 11.5f, Pal.SUB)) })
                }
            })
        }
        addView(mapCard)
        fun drawMap(t: Telemetry) {
            map.removeAllViews()
            val states = t.plots.associateBy { it.key }
            val ps = settings().farm.plotSeed
            // Same isometric lattice as in the game: plot (i,j) = i*DL + j*DR, scaled to the card.
            val w = (map.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dpi(64))).toFloat()
            val minX = FarmVision.DL.x * 4 - 175f; val spanX = -minX + FarmVision.DR.x + 175f
            val sx = w / spanX
            val tileW = (2 * 172f * sx * 0.94f).toInt(); val tileH = (2 * 108f * sx * 0.94f).toInt()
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
        renderLive = { t -> drawMap(t) }
        map.post { drawMap(Live.get()) }

        // ---- seed priority
        val list = vbox(gapDp = 8)
        addView(card("Hạt giống ưu tiên", "Bot gieo hạt đầu tiên trong danh sách mà bạn đang có. Tick để cho phép, ↑↓ để sắp xếp.") {
            addView(list)
        })
        fun drawList() {
            list.removeAllViews()
            val s = settings().farm
            s.priority.forEachIndexed { idx, slot ->
                val seed = Seeds.of(slot)
                val on = slot in s.enabled
                list.addView(hbox(10) {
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
    }

    private fun move(idx: Int, d: Int) = save { a ->
        val p = a.farm.priority.toMutableList()
        val t = p[idx]; p[idx] = p[idx + d]; p[idx + d] = t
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

    // ------------------------------------------------------------------ merge

    private fun mergeTab(): View = page {
        val m = settings().merge
        addView(card("Hợp nhất tự động", "Gộp cặp đồ giống nhau (ưu tiên phá mạng nhện cạnh hộp), giao đơn hoàn thành, chạm máy tạo đồ khi hết cặp.") {
            val seg = hbox(8)
            fun drawSeg() {
                seg.removeAllViews()
                val cur = settings().merge.speed
                MergeSpeed.values().forEach { sp ->
                    seg.addView(text(sp.label, 14f, if (sp == cur) Pal.BG else Pal.TEXT, bold = sp == cur).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dpi(10), 0, dpi(10))
                        background = ripple(round(if (sp == cur) Pal.MERGE else Pal.BG2, 999f, Pal.LINE, if (sp == cur) 0f else 1f))
                        setOnClickListener { save { a -> a.copy(merge = a.merge.copy(speed = sp)) }; drawSeg() }
                    }, lp(0, WRAP, 1f))
                }
            }
            drawSeg()
            addView(text("Tốc độ", 13f, Pal.SUB))
            addView(seg)
            addView(stepper("Số thao tác mỗi lần chạy", m.maxActions, 50, 3000, 50, { "$it" }) { v -> save { it.copy(merge = it.merge.copy(maxActions = v)) } })
        })
        addView(card("Thông minh") {
            addView(switchRow("Tự giao đơn", "Chạm nút giao khi đơn hàng đã đủ đồ", m.deliverOrders) { v -> save { it.copy(merge = it.merge.copy(deliverOrders = v)) } })
            addView(switchRow("Giữ đồ của đơn hàng", "Không gộp mất món cuối cùng có dấu ✓", m.protectChecked) { v -> save { it.copy(merge = it.merge.copy(protectChecked = v)) } })
            addView(switchRow("Chờ hồi thể lực", "Hết thể lực: đóng bảng mua (không mua), chờ rồi chạy tiếp", m.waitForEnergy) { v -> save { it.copy(merge = it.merge.copy(waitForEnergy = v)) } })
            addView(stepper("Thời gian chờ", m.energyWaitMin, 5, 240, 5, { "$it phút" }) { v -> save { it.copy(merge = it.merge.copy(energyWaitMin = v)) } })
        })
        val stats = text("", 13.5f, Pal.TEXT)
        addView(card("Thống kê phiên này") { addView(stats) })
        renderLive = { t -> stats.text = "Gộp ${t.merges} • Giao đơn ${t.orders} • Sinh đồ ${t.spawns}\n${t.mergeSummary}" }
    }

    // ------------------------------------------------------------------ intel

    private fun intelTab(): View = page {
        val n = settings().intel
        addView(card("Tình báo liên minh", "Chạy liên tục cả 3 hạm đội: tự nhận thưởng (✓), xuất quân nối tiếp không để hạm đội nhàn rỗi, canh trực tiếp trên bản đồ khi cả 3 hạm đội đang bận.") {
            addView(switchRow("Tự nhận thưởng (✓)", "Chạm trực tiếp các ghim đã xong (không bấm Nhận Tất Cả khi bị khóa VIP)", n.claimRewards) { v ->
                save { it.copy(intel = it.intel.copy(claimRewards = v)) }
            })
            addView(switchRow("Ưu tiên nhiệm vụ hiếm", "Chạy Vàng → Tím → Xanh trước", n.highRarityFirst) { v ->
                save { it.copy(intel = it.intel.copy(highRarityFirst = v)) }
            })
            addView(switchRow("Chờ hạm đội bận", "Khi cả 3 hạm đội đang bận, canh trên bản đồ đến khi có hạm đội về là chạy tiếp ngay", n.waitForFleet) { v ->
                save { it.copy(intel = it.intel.copy(waitForFleet = v)) }
            })
            addView(stepper("Thời gian chờ tối thiểu", n.fleetWaitSec, 5, 60, 5, { "${it}s" }) { v ->
                save { it.copy(intel = it.intel.copy(fleetWaitSec = v)) }
            })
            addView(stepper("Giới hạn lượt xuất quân", n.maxMissions, 10, 200, 10, { "$it" }) { v ->
                save { it.copy(intel = it.intel.copy(maxMissions = v)) }
            })
        })
        addView(card("Bảo vệ an toàn") {
            addView(text("• Không bao giờ bấm nút xám “Nhận Tất Cả” (tránh mở gói Thẻ Tháng).", 13f, Pal.GOLD))
            addView(text("• Nhiệm vụ Điều tra trụ sở chỉ chọn Trinh Sát (không bấm Chiêu Mộ tập kết).", 13f, Pal.GOLD))
            addView(text("• Không bấm >> tăng tốc hay nút Sửa Chữa trong bảng Chọn Hạm Đội.", 13f, Pal.GOLD))
        })
        val stats = text("", 13.5f, Pal.TEXT)
        addView(card("Thống kê phiên này") { addView(stats) })
        renderLive = { t -> stats.text = "Xuất quân ${t.intelDispatched} • Nhận thưởng ${t.intelClaimed}\n${t.intelSummary}" }
    }

    // ------------------------------------------------------------------ siege

    private fun siegeTab(): View = page {
        val sg = settings().siege
        addView(card("Tranh đoạt thành trì", "Tự động theo lệnh Tấn công / Phòng thủ bên trái Bản đồ thế giới, xuất quân liên tục bằng các hạm đội sẵn sàng và tự mở rương hoạt động khi có thưởng.") {
            val modeChip = chip("Chế độ mục tiêu: ${sg.targetMode.label}") { v ->
                val next = settings().siege.targetMode.next()
                save { it.copy(siege = it.siege.copy(targetMode = next)) }
                (v as TextView).text = "Chế độ mục tiêu: ${next.label}"
            }
            addView(modeChip, lp(MATCH, WRAP))
            addView(switchRow("Tự nhận rương hoạt động", "Tự mở bảng Tranh Đoạt Thành Trì để nhận rương vàng đã sáng", sg.claimChests) { v ->
                save { it.copy(siege = it.siege.copy(claimChests = v)) }
            })
            addView(switchRow("Chờ hạm đội bận / sửa", "Khi cả 3 hạm đội đang hành quân hoặc sửa tàu, chờ trên bản đồ rồi xuất tiếp", sg.waitForFleet) { v ->
                save { it.copy(siege = it.siege.copy(waitForFleet = v)) }
            })
            addView(stepper("Giới hạn lượt xuất quân", sg.maxDispatches, 10, 500, 10, { "$it" }) { v ->
                save { it.copy(siege = it.siege.copy(maxDispatches = v)) }
            })
        })
        addView(card("Bảo vệ an toàn") {
            addView(text("• Tuyệt đối KHÔNG bấm >> tăng tốc hay Tăng Tốc Bằng Kim Cương (tự đóng bằng ✕ nếu hiện).", 13f, Pal.GOLD))
            addView(text("• Chỉ bấm Tấn Công / Đi Đến (nút tròn ngoài cùng bên phải), KHÔNG bấm Chiêu Mộ.", 13f, Pal.GOLD))
            addView(text("• Bỏ qua các hạm đội đang hành quân / Không Đủ Độ Bền cho đến khi sẵn sàng.", 13f, Pal.GOLD))
        })
        val stats = text("", 13.5f, Pal.TEXT)
        addView(card("Thống kê phiên này") { addView(stats) })
        renderLive = { t -> stats.text = "Xuất quân ${t.siegeDispatched} • Rương ${t.siegeChests}\n${t.siegeSummary}" }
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

    // ------------------------------------------------------------------ widgets

    private fun switchRow(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit): View {
        var on = value
        val knob = TextView(this)
        fun paint() {
            knob.text = if (on) "BẬT" else "TẮT"
            knob.setTextColor(if (on) Pal.BG else Pal.SUB)
            knob.background = round(if (on) Pal.GREEN else Pal.BG2, 999f, Pal.LINE, if (on) 0f else 1f)
        }
        knob.apply { textSize = 12f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        paint()
        return hbox(12) {
            isClickable = true
            setOnClickListener { on = !on; paint(); onChange(on) }
            addView(vbox(gapDp = 3) {
                addView(text(title, 14.5f, Pal.TEXT, bold = true))
                addView(text(sub, 12f, Pal.SUB))
            }, lp(0, WRAP, 1f))
            addView(knob, lp(dpi(58), dpi(30)))
        }
    }

    private fun stepper(title: String, value: Int, min: Int, max: Int, step: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): View {
        var v = value
        val label = text(fmt(v), 15f, Pal.TEXT, bold = true).apply { gravity = Gravity.CENTER }
        fun btn(s: String, d: Int) = text(s, 18f, Pal.CYAN, bold = true).apply {
            gravity = Gravity.CENTER
            background = ripple(round(Pal.BG2, 999f, Pal.LINE, 1f))
            setOnClickListener {
                val nv = (v + d).coerceIn(min, max)
                if (nv != v) { v = nv; label.text = fmt(v); onChange(v) }
            }
        }
        return hbox(8) {
            addView(text(title, 14f, Pal.TEXT), lp(0, WRAP, 1f))
            addView(btn("−", -step), lp(dpi(36), dpi(36)))
            addView(label, lp(dpi(78), WRAP))
            addView(btn("+", step), lp(dpi(36), dpi(36)))
        }
    }

    // ------------------------------------------------------------------ actions

    private fun toggleBubble() {
        if (Live.get().serviceOn) {
            startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
            return
        }
        val firstMissing = permissions().firstOrNull { !it.ok && (it.title.startsWith("Hiển thị") || it.title.startsWith("Trợ năng")) }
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
                } else save { it.copy(updateUrl = raw) }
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
    }
}
