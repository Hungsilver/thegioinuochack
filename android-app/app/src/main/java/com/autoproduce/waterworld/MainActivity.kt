package com.autoproduce.waterworld

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var activeTab = 0
    private lateinit var tabBtns: List<TextView>
    private lateinit var tabViews: List<View>

    // Tab 1: Monitor
    private lateinit var pillAcc: TextView
    private lateinit var pillOverlay: TextView
    private lateinit var pillCapture: TextView
    private lateinit var btnToggleService: Button
    private lateinit var txtKpiCycles: TextView
    private lateinit var txtKpiCrafted: TextView
    private lateinit var txtKpiFarm: TextView
    private lateinit var txtKpiSpeed: TextView
    private lateinit var txtLiveBanner: TextView
    private lateinit var txtMergeMonitor: TextView
    private lateinit var txtFarmMonitor: TextView
    private lateinit var txtSalvageMonitor: TextView
    private lateinit var txtTrashMonitor: TextView
    private lateinit var txtFactoryHeader: TextView
    private lateinit var factoryCardsContainer: LinearLayout

    // Tab 2: Customize
    private lateinit var swEnableMerge: Switch
    private lateinit var btnMergeSpeed: TextView
    private lateinit var txtMergeMaxActVal: TextView
    private lateinit var swEnableFactory: Switch
    private lateinit var swEnableFarm: Switch
    private lateinit var swEnableTrade: Switch
    private lateinit var swEnableSalvage: Switch
    private lateinit var swEnableTrash: Switch
    private lateinit var btnTrashMode: TextView
    private lateinit var txtTrashBoatDurVal: TextView
    private lateinit var txtFarmPlotsVal: TextView
    private lateinit var btnFarmSeedPref: TextView
    private lateinit var txtTargetStockVal: TextView
    private lateinit var txtIntervalVal: TextView
    private lateinit var txtMaxCraftsVal: TextView
    private lateinit var swAutoCollect: Switch
    private lateinit var swFillFast: Switch
    private lateinit var rulesContainer: LinearLayout
    private lateinit var swAutoCheckUpdate: Switch
    private lateinit var txtUpdateUrlVal: TextView

    // Tab 3: Logs
    private lateinit var txtLogs: TextView
    private lateinit var logScroll: ScrollView

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val touchStatusListener: (Boolean) -> Unit = { runOnUiThread { refreshPermissionPills() } }
    private val serviceStateListener: (Boolean) -> Unit = { runOnUiThread { refreshPermissionPills() } }
    private val telemetryListener: (TelemetryState) -> Unit = { state -> runOnUiThread { renderDashboard(state) } }
    private val settingsListener: (BotSettings) -> Unit = { cfg -> runOnUiThread { renderSettingsTab(cfg) } }
    private val dynamicFactoryListener: () -> Unit = {
        runOnUiThread {
            renderDashboard(BotTelemetry.snapshot())
            renderSettingsTab(BotConfig.load(this))
        }
    }
    private val logListener: (List<String>) -> Unit = { lines ->
        runOnUiThread {
            txtLogs.text = if (lines.isEmpty()) "Chưa có nhật ký hoạt động." else lines.joinToString("\n")
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val svcIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, res.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, res.data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
        } else {
            Toast.makeText(this, "Cần cho phép đọc màn hình để tool tự động chạy.", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRootUi())
        selectTab(0)
        renderSettingsTab(BotConfig.load(this))

        AutoTouchService.addStatusListener(touchStatusListener)
        ScreenCaptureService.addStateListener(serviceStateListener)
        BotTelemetry.addListener(telemetryListener)
        BotConfig.addListener(settingsListener)
        DynamicFactoryStore.addListener(dynamicFactoryListener)
        BotLogger.addListener(logListener)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val initialCfg = BotConfig.load(this)
        if (initialCfg.autoCheckUpdates && initialCfg.updateManifestUrl.isNotBlank()) {
            checkUpdate(manual = false)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionPills()
    }

    override fun onDestroy() {
        uiScope.cancel()
        AutoTouchService.removeStatusListener(touchStatusListener)
        ScreenCaptureService.removeStateListener(serviceStateListener)
        BotTelemetry.removeListener(telemetryListener)
        BotConfig.removeListener(settingsListener)
        DynamicFactoryStore.removeListener(dynamicFactoryListener)
        BotLogger.removeListener(logListener)
        super.onDestroy()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun cardBg(color: Int = Color.rgb(30, 41, 59), stroke: Int? = null, radiusDp: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun makeCard(color: Int = Color.rgb(30, 41, 59)): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = cardBg(color)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }

    private fun makeBtn(label: String, bgColor: Int, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.DEFAULT_BOLD
        background = cardBg(bgColor, radiusDp = 10)
        setPadding(dp(10), dp(7), dp(10), dp(7))
        minHeight = dp(38)
        setOnClickListener { onClick() }
    }

    private fun makeChip(label: String, bgColor: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(5), dp(10), dp(5))
        background = cardBg(bgColor, radiusDp = 8)
        setOnClickListener { onClick() }
    }

    private fun buildRootUi(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 23, 42))
            setPadding(dp(14), dp(14), dp(14), dp(10))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Thế Giới Nước Tool"
            setTextColor(Color.rgb(56, 189, 248))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = "Hợp Nhất • Sản Xuất • Nông Trại • Trục Vớt • Nhặt Rác"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        val verChip = makeChip("v${BuildConfig.VERSION_NAME}", Color.rgb(30, 58, 138)) {
            checkUpdate(manual = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
        }
        val shield = TextView(this).apply {
            text = "🔒 0 Kim Cương"
            setTextColor(Color.rgb(134, 239, 172))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = cardBg(Color.rgb(20, 83, 45), stroke = Color.rgb(34, 197, 94), radiusDp = 8)
        }
        header.addView(titleCol)
        header.addView(verChip)
        header.addView(shield)
        root.addView(header)

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = cardBg(Color.rgb(30, 41, 59), radiusDp = 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val labels = listOf("📊 Giám Sát", "⚙ Tùy Chỉnh", "📜 Nhật Ký")
        tabBtns = labels.mapIndexed { idx, label ->
            TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { selectTab(idx) }
            }.also { tabBar.addView(it) }
        }
        root.addView(tabBar)

        val bodyHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        tabViews = listOf(buildMonitorTab(), buildCustomizeTab(), buildLogsTab())
        tabViews.forEach {
            it.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
            bodyHolder.addView(it)
        }
        root.addView(bodyHolder)
        return root
    }

    private fun selectTab(idx: Int) {
        activeTab = idx
        tabBtns.forEachIndexed { i, tv ->
            val selected = i == idx
            tv.setTextColor(if (selected) Color.WHITE else Color.rgb(148, 163, 184))
            tv.background = if (selected) cardBg(Color.rgb(37, 99, 235), radiusDp = 9) else null
        }
        tabViews.forEachIndexed { i, v ->
            v.visibility = if (i == idx) View.VISIBLE else View.GONE
        }
    }

    private fun buildMonitorTab(): ScrollView {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val ctrlCard = makeCard()
        val permRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        pillAcc = makeStatusPill("Trợ năng") {
            if (AutoTouchService.isEnabledInSettings(this) && !AutoTouchService.isRunning()) {
                AlertDialog.Builder(this)
                    .setTitle("MIUI tạm ngắt Trợ năng")
                    .setMessage(
                        "Quyền Trợ năng đang BẬT nhưng MIUI đã tạm dừng dịch vụ ở nền.\n\n" +
                            "Hãy vào Ứng dụng đã tải xuống → Thế Giới Nước Tool → TẮT rồi BẬT LẠI 1 lần để kết nối lại!",
                    )
                    .setPositiveButton("Mở Cài đặt Trợ năng") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("Đóng", null)
                    .show()
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        pillOverlay = makeStatusPill("Thanh nổi") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        pillCapture = makeStatusPill("Đọc MH") {
            if (!ScreenCaptureService.isRunning) requestStartCaptureService()
        }
        permRow.addView(pillAcc)
        permRow.addView(pillOverlay)
        permRow.addView(pillCapture)
        ctrlCard.addView(permRow)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnToggleService = makeBtn("Bật Thanh Nổi", Color.rgb(22, 163, 74)) {
            if (ScreenCaptureService.isRunning) {
                startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_STOP
                })
            } else {
                requestStartCaptureService()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val btnGame = makeBtn("Mở Game", Color.rgb(37, 99, 235)) {
            val launch = packageManager.getLaunchIntentForPackage("com.thegioinuoc.vn")
            if (launch != null) startActivity(launch)
            else Toast.makeText(this, "Không tìm thấy game com.thegioinuoc.vn", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnToggleService)
        btnRow.addView(btnGame)
        ctrlCard.addView(btnRow)
        col.addView(ctrlCard)

        // 4 KPI Cards
        val kpiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        txtKpiCycles = addKpiBox(kpiRow, "Chu kỳ", "#0", Color.rgb(56, 189, 248), 5)
        txtKpiCrafted = addKpiBox(kpiRow, "Sản phẩm", "+0", Color.rgb(74, 222, 128), 5)
        txtKpiFarm = addKpiBox(kpiRow, "Gieo hạt", "🌾0", Color.rgb(163, 230, 53), 5)
        txtKpiSpeed = addKpiBox(kpiRow, "Tốc độ", "0.0s", Color.rgb(250, 204, 21), 0)
        col.addView(kpiRow)

        txtLiveBanner = TextView(this).apply {
            text = "● Sẵn sàng — mở Hợp Nhất, Căn Cứ, Nhà Máy hoặc Nông Trại rồi bấm ▶ Chạy"
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = cardBg(Color.rgb(23, 37, 84), stroke = Color.rgb(59, 130, 246), radiusDp = 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        col.addView(txtLiveBanner)

        // Merge + Farm + Salvage + Trash Live Cards
        val farmCard = makeCard(Color.rgb(20, 46, 38))
        farmCard.background = cardBg(Color.rgb(20, 46, 38), stroke = Color.rgb(34, 197, 94), radiusDp = 10)
        txtMergeMonitor = TextView(this).apply {
            text = "🧩 Hợp Nhất: Chưa chạy • Gộp tự động + Giao đơn"
            setTextColor(Color.rgb(221, 214, 254))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        }
        farmCard.addView(txtMergeMonitor)
        txtFarmMonitor = TextView(this).apply {
            text = "🌾 Nông Trại: Chưa quét • Tự thu hoạch & gieo hạt"
            setTextColor(Color.rgb(187, 247, 208))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }
        farmCard.addView(txtFarmMonitor)
        txtSalvageMonitor = TextView(this).apply {
            text = "🤿 Trục Vớt (Tàu Lặn): Chưa chạy"
            setTextColor(Color.rgb(103, 232, 249))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(4), 0, 0)
        }
        farmCard.addView(txtSalvageMonitor)
        txtTrashMonitor = TextView(this).apply {
            text = "🧹 Nhặt Rác (Tàu / Quanh đảo): Chưa chạy"
            setTextColor(Color.rgb(252, 211, 77))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(3), 0, 0)
        }
        farmCard.addView(txtTrashMonitor)
        col.addView(farmCard)

        txtFactoryHeader = TextView(this).apply {
            text = "Trạng thái trực tiếp các nhà máy"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(2), 0, 0, dp(6))
        }
        col.addView(txtFactoryHeader)

        factoryCardsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(factoryCardsContainer)

        scroll.addView(col)
        return scroll
    }

    private fun makeStatusPill(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = "$label ?"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun addKpiBox(
        parent: LinearLayout,
        label: String,
        initVal: String,
        valColor: Int,
        marginEndDp: Int,
    ): TextView {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = cardBg(Color.rgb(30, 41, 59), radiusDp = 10)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(marginEndDp)
            }
        }
        val tvVal = TextView(this).apply {
            text = initVal
            setTextColor(valColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(tvVal)
        box.addView(TextView(this).apply {
            text = label
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        })
        parent.addView(box)
        return tvVal
    }

    private fun buildCustomizeTab(): ScrollView {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Card 1: Module Switches (Extensible!)
        val modCard = makeCard()
        modCard.addView(TextView(this).apply {
            text = "1. Các module tự động hóa (bật/tắt linh hoạt)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(6))
        })
        swEnableMerge = addSwitchRow(modCard, "🧩 Auto Hợp Nhất (Merge-2 • Không tiêu KC)") { c ->
            adjustGlobal { it.copy(enableMergeModule = c) }
        }
        val mergeSpeedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        mergeSpeedRow.addView(TextView(this).apply {
            text = "   ↳ Tốc độ Hợp Nhất"
            setTextColor(Color.rgb(203, 213, 225))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        btnMergeSpeed = makeChip("Siêu Tốc (Turbo)", Color.rgb(109, 40, 217)) {
            adjustGlobal { it.copy(mergeSpeed = it.mergeSpeed.next()) }
        }
        mergeSpeedRow.addView(btnMergeSpeed)
        modCard.addView(mergeSpeedRow)
        txtMergeMaxActVal = addStepperRow(
            modCard,
            "   ↳ Thao tác Hợp Nhất tối đa / vòng",
            onMinus = { adjustGlobal { it.copy(mergeMaxActionsPerCycle = (it.mergeMaxActionsPerCycle - 50).coerceAtLeast(50)) } },
            onPlus = { adjustGlobal { it.copy(mergeMaxActionsPerCycle = (it.mergeMaxActionsPerCycle + 50).coerceAtMost(1000)) } },
        )
        swEnableFactory = addSwitchRow(modCard, "🏭 Sản Xuất Nhà Máy (tự học xưởng mới)") { c ->
            adjustGlobal { it.copy(enableFactoryModule = c) }
        }
        swEnableFarm = addSwitchRow(modCard, "🌾 Nông Trại (thu hoạch chín & gieo hạt)") { c ->
            adjustGlobal { it.copy(enableFarmModule = c) }
        }
        txtFarmPlotsVal = addStepperRow(
            modCard,
            "   ↳ Số ô đất Nông Trại (mở rộng khi lên cấp)",
            onMinus = { adjustGlobal { it.copy(farmPlotCount = (it.farmPlotCount - 1).coerceAtLeast(1)) } },
            onPlus = { adjustGlobal { it.copy(farmPlotCount = (it.farmPlotCount + 1).coerceAtMost(6)) } },
        )
        val seedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        seedRow.addView(TextView(this).apply {
            text = "   ↳ Hạt giống ưu tiên"
            setTextColor(Color.rgb(203, 213, 225))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        btnFarmSeedPref = makeChip("Tự động", Color.rgb(21, 128, 61)) {
            adjustGlobal {
                val next = when (it.farmPreferredSeedSlot) {
                    -1 -> 0
                    0 -> 1
                    1 -> 2
                    2 -> 3
                    else -> -1
                }
                it.copy(farmPreferredSeedSlot = next)
            }
        }
        seedRow.addView(btnFarmSeedPref)
        modCard.addView(seedRow)

        swEnableTrade = addSwitchRow(modCard, "⚓ Cảng Thương Mại (tự bấm Giao Tất Cả)") { c ->
            adjustGlobal { it.copy(enableTradePortModule = c) }
        }
        swEnableSalvage = addSwitchRow(modCard, "🤿 Auto Trục Vớt (Xưởng Đóng Tàu Lặn)") { c ->
            adjustGlobal { it.copy(enableSalvageModule = c) }
        }
        swEnableTrash = addSwitchRow(modCard, "🧹 Auto Nhặt Rác (Tàu / Rác quanh đảo)") { c ->
            adjustGlobal { it.copy(enableTrashModule = c) }
        }
        val trashModeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        trashModeRow.addView(TextView(this).apply {
            text = "   ↳ Chế độ Nhặt Rác"
            setTextColor(Color.rgb(203, 213, 225))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        btnTrashMode = makeChip("Cả 2 (Tàu + Rác đảo)", Color.rgb(180, 83, 9)) {
            adjustGlobal { it.copy(trashCollectMode = it.trashCollectMode.next()) }
        }
        trashModeRow.addView(btnTrashMode)
        modCard.addView(trashModeRow)

        txtTrashBoatDurVal = addStepperRow(
            modCard,
            "   ↳ Thời gian chạy Tàu Nhặt Rác (giây)",
            onMinus = { adjustGlobal { it.copy(trashBoatDurationSec = (it.trashBoatDurationSec - 15).coerceAtLeast(15)) } },
            onPlus = { adjustGlobal { it.copy(trashBoatDurationSec = (it.trashBoatDurationSec + 15).coerceAtMost(180)) } },
        )
        col.addView(modCard)

        // Card 2: Global production settings
        val gCard = makeCard()
        gCard.addView(TextView(this).apply {
            text = "2. Cài đặt sản xuất chung"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        })

        txtTargetStockVal = addStepperRow(
            gCard,
            "Ngưỡng đầy kho mặc định",
            onMinus = { adjustGlobal { it.copy(targetStock = (it.targetStock - 5).coerceAtLeast(5)) } },
            onPlus = { adjustGlobal { it.copy(targetStock = (it.targetStock + 5).coerceAtMost(50)) } },
        )

        txtIntervalVal = addStepperRow(
            gCard,
            "Nghỉ giữa mỗi vòng (giây)",
            onMinus = { adjustGlobal { it.copy(loopIntervalSec = (it.loopIntervalSec - 5).coerceAtLeast(5)) } },
            onPlus = { adjustGlobal { it.copy(loopIntervalSec = (it.loopIntervalSec + 5).coerceAtMost(600)) } },
        )

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        listOf(10, 20, 45, 60, 120).forEach { sec ->
            val chip = makeChip("${sec}s", Color.rgb(51, 65, 85)) {
                adjustGlobal { it.copy(loopIntervalSec = sec) }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(5)
                }
            }
            presetRow.addView(chip)
        }
        gCard.addView(presetRow)

        txtMaxCraftsVal = addStepperRow(
            gCard,
            "Tối đa chế tạo mỗi lượt (món nhanh)",
            onMinus = { adjustGlobal { it.copy(maxCraftsPerVisit = (it.maxCraftsPerVisit - 5).coerceAtLeast(6)) } },
            onPlus = { adjustGlobal { it.copy(maxCraftsPerVisit = (it.maxCraftsPerVisit + 5).coerceAtMost(80)) } },
        )

        swFillFast = addSwitchRow(gCard, "Giữ đầy 6/6 ô cho món siêu nhanh (0–10s)") { checked ->
            adjustGlobal { it.copy(fillFastItems = checked) }
        }
        swAutoCollect = addSwitchRow(gCard, "Tự thu hoạch khay 'Có thể nhận'") { checked ->
            adjustGlobal { it.copy(autoCollect = checked) }
        }
        col.addView(gCard)

        // Card 3: Per-factory customizer (includes auto-discovered factories!)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        headerRow.addView(TextView(this).apply {
            text = "3. Tùy chỉnh từng nhà máy (tự mở rộng)"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(makeChip("Đặt lại", Color.rgb(71, 85, 105)) {
            val cur = BotConfig.load(this)
            BotConfig.save(this, cur.copy(factoryRules = emptyMap()))
            Toast.makeText(this, "Đã đặt lại cấu hình các nhà máy!", Toast.LENGTH_SHORT).show()
        })
        col.addView(headerRow)

        rulesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(rulesContainer)

        // Card 4: OTA Updater
        val otaCard = makeCard()
        otaCard.addView(TextView(this).apply {
            text = "4. Cập nhật ứng dụng (OTA)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        })
        otaCard.addView(TextView(this).apply {
            text = "Phiên bản hiện tại: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(4))
        })
        swAutoCheckUpdate = addSwitchRow(otaCard, "Tự kiểm tra cập nhật khi mở app") { c ->
            adjustGlobal { it.copy(autoCheckUpdates = c) }
        }
        txtUpdateUrlVal = TextView(this).apply {
            text = "Link cập nhật: Chưa cấu hình"
            setTextColor(Color.rgb(125, 211, 252))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(2), 0, dp(8))
        }
        otaCard.addView(txtUpdateUrlVal)
        val otaBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        otaBtnRow.addView(makeChip("🔗 Đặt link cập nhật", Color.rgb(51, 65, 85)) {
            showEditUpdateUrlDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        })
        otaBtnRow.addView(makeChip("🔄 Kiểm tra cập nhật", Color.rgb(37, 99, 235)) {
            checkUpdate(manual = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        otaCard.addView(otaBtnRow)
        col.addView(otaCard)

        scroll.addView(col)
        return scroll
    }

    private fun addStepperRow(
        parent: LinearLayout,
        label: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit,
    ): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val btnM = makeChip("−", Color.rgb(51, 65, 85), onMinus)
        val tvVal = TextView(this).apply {
            setTextColor(Color.rgb(56, 189, 248))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(58), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val btnP = makeChip("+", Color.rgb(51, 65, 85), onPlus)
        row.addView(btnM)
        row.addView(tvVal)
        row.addView(btnP)
        parent.addView(row)
        return tvVal
    }

    private fun addSwitchRow(parent: LinearLayout, label: String, onChange: (Boolean) -> Unit): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = Switch(this).apply {
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun buildLogsTab(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        topRow.addView(TextView(this).apply {
            text = "Nhật ký trực tiếp"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(makeChip("Xóa log", Color.rgb(71, 85, 105)) { BotLogger.clear() })
        col.addView(topRow)

        txtLogs = TextView(this).apply {
            setTextColor(Color.rgb(203, 213, 225))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            text = "Chưa có nhật ký hoạt động."
        }
        logScroll = ScrollView(this).apply {
            background = cardBg(Color.rgb(2, 6, 23), stroke = Color.rgb(51, 65, 85), radiusDp = 10)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(txtLogs)
        }
        col.addView(logScroll)
        return col
    }

    private fun adjustGlobal(transform: (BotSettings) -> BotSettings) {
        BotConfig.save(this, transform(BotConfig.load(this)))
    }

    private fun refreshPermissionPills() {
        val accRunning = AutoTouchService.isRunning()
        val accInSettings = AutoTouchService.isEnabledInSettings(this)
        when {
            accRunning -> {
                pillAcc.text = "✓ Trợ năng"
                pillAcc.setTextColor(Color.rgb(134, 239, 172))
                pillAcc.background = cardBg(Color.rgb(20, 83, 45), radiusDp = 8)
            }
            accInSettings -> {
                pillAcc.text = "⚠ Trợ năng (MIUI)"
                pillAcc.setTextColor(Color.rgb(253, 224, 71))
                pillAcc.background = cardBg(Color.rgb(113, 63, 18), radiusDp = 8)
            }
            else -> {
                pillAcc.text = "✕ Trợ năng"
                pillAcc.setTextColor(Color.rgb(252, 165, 165))
                pillAcc.background = cardBg(Color.rgb(127, 29, 29), radiusDp = 8)
            }
        }

        val ovOk = Settings.canDrawOverlays(this)
        pillOverlay.text = if (ovOk) "✓ Thanh nổi" else "✕ Thanh nổi"
        pillOverlay.setTextColor(if (ovOk) Color.rgb(134, 239, 172) else Color.rgb(252, 165, 165))
        pillOverlay.background = cardBg(if (ovOk) Color.rgb(20, 83, 45) else Color.rgb(127, 29, 29), radiusDp = 8)

        val capOk = ScreenCaptureService.isRunning
        pillCapture.text = if (capOk) "● Đọc MH" else "○ Đọc MH"
        pillCapture.setTextColor(if (capOk) Color.rgb(125, 211, 252) else Color.rgb(203, 213, 225))
        pillCapture.background = cardBg(if (capOk) Color.rgb(12, 74, 110) else Color.rgb(51, 65, 85), radiusDp = 8)

        btnToggleService.text = if (capOk) "Tắt Thanh Nổi" else "Bật Thanh Nổi"
        btnToggleService.background = cardBg(if (capOk) Color.rgb(220, 38, 38) else Color.rgb(22, 163, 74), radiusDp = 10)
    }

    private fun renderDashboard(st: TelemetryState) {
        txtKpiCycles.text = "#${st.cyclesCompleted}"
        txtKpiCrafted.text = "+${st.totalCrafted}"
        txtKpiFarm.text = "🌾${st.totalPlanted}"
        txtKpiSpeed.text = "${String.format("%.1f", st.lastCycleSec)}s"
        txtLiveBanner.text = (if (st.isRunning) "⚡ " else "● ") + st.statusLine
        txtMergeMonitor.text = "🧩 Hợp Nhất: ${st.mergeSummary}"
        txtFarmMonitor.text = "🌾 Nông Trại: ${st.farm.lastSummary}"
        txtSalvageMonitor.text = "🤿 Trục Vớt (Tàu Lặn): ${st.salvageSummary}"
        txtTrashMonitor.text = "🧹 Nhặt Rác: ${st.trashSummary}"

        val allFactories = DynamicFactoryStore.getAllKnownFactoryNames(this)
        txtFactoryHeader.text = "Trạng thái trực tiếp (${allFactories.size} nhà máy)"
        factoryCardsContainer.removeAllViews()
        val cfg = BotConfig.load(this)
        for (fname in allFactories) {
            factoryCardsContainer.addView(buildFactoryMonitorCard(fname, st.factories[fname], cfg.ruleFor(fname)))
        }
    }

    private fun buildFactoryMonitorCard(
        name: String,
        snap: FactorySnapshot?,
        rule: FactoryCustomRule,
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = cardBg(Color.rgb(30, 41, 59), radiusDp = 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = name
            setTextColor(if (rule.enabled) Color.WHITE else Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        val badgeColor = when {
            !rule.enabled -> Color.rgb(71, 85, 105)
            snap == null -> Color.rgb(51, 65, 85)
            snap.statusLevel == StatusLevel.FULL -> Color.rgb(21, 128, 61)
            snap.statusLevel == StatusLevel.ACTIVE -> Color.rgb(2, 132, 199)
            snap.statusLevel == StatusLevel.BLOCKED -> Color.rgb(185, 28, 28)
            else -> Color.rgb(180, 83, 9)
        }
        val badgeText = when {
            !rule.enabled -> "Đã tắt"
            snap == null -> "Chưa quét"
            else -> snap.stateTag
        }
        topRow.addView(TextView(this).apply {
            text = badgeText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = cardBg(badgeColor, radiusDp = 6)
        })
        card.addView(topRow)

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, 0)
        }
        val occ = snap?.occupied ?: 0
        for (slot in 0 until 6) {
            val seg = View(this).apply {
                background = cardBg(
                    if (slot < occ) Color.rgb(56, 189, 248) else Color.rgb(51, 65, 85),
                    radiusDp = 3,
                )
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(7)).apply { marginEnd = dp(3) }
            }
            bottomRow.addView(seg)
        }
        bottomRow.addView(TextView(this).apply {
            text = "  $occ/6  •  ${snap?.recipesSummary ?: "chờ dữ liệu"}"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
        })
        card.addView(bottomRow)
        return card
    }

    private fun setSwitchSilent(sw: Switch, value: Boolean, onChange: (Boolean) -> Unit) {
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = value
        sw.setOnCheckedChangeListener { _, checked -> onChange(checked) }
    }

    private fun renderSettingsTab(cfg: BotSettings) {
        setSwitchSilent(swEnableMerge, cfg.enableMergeModule) { c -> adjustGlobal { it.copy(enableMergeModule = c) } }
        btnMergeSpeed.text = cfg.mergeSpeed.label
        txtMergeMaxActVal.text = "${cfg.mergeMaxActionsPerCycle}"

        setSwitchSilent(swEnableFactory, cfg.enableFactoryModule) { c -> adjustGlobal { it.copy(enableFactoryModule = c) } }
        setSwitchSilent(swEnableFarm, cfg.enableFarmModule) { c -> adjustGlobal { it.copy(enableFarmModule = c) } }
        setSwitchSilent(swEnableTrade, cfg.enableTradePortModule) { c -> adjustGlobal { it.copy(enableTradePortModule = c) } }
        setSwitchSilent(swEnableSalvage, cfg.enableSalvageModule) { c -> adjustGlobal { it.copy(enableSalvageModule = c) } }
        setSwitchSilent(swEnableTrash, cfg.enableTrashModule) { c -> adjustGlobal { it.copy(enableTrashModule = c) } }

        btnTrashMode.text = cfg.trashCollectMode.label
        txtTrashBoatDurVal.text = "${cfg.trashBoatDurationSec}s"

        txtFarmPlotsVal.text = "${cfg.farmPlotCount} ô"
        btnFarmSeedPref.text = when (cfg.farmPreferredSeedSlot) {
            0 -> "Ô 1 (Lúa Mì)"
            1 -> "Ô 2 (Ngô)"
            2 -> "Ô 3"
            3 -> "Ô 4"
            else -> "Tự động"
        }

        txtTargetStockVal.text = "${cfg.targetStock}/50"
        txtIntervalVal.text = "${cfg.loopIntervalSec}s"
        txtMaxCraftsVal.text = "${cfg.maxCraftsPerVisit}"

        setSwitchSilent(swFillFast, cfg.fillFastItems) { c -> adjustGlobal { it.copy(fillFastItems = c) } }
        setSwitchSilent(swAutoCollect, cfg.autoCollect) { c -> adjustGlobal { it.copy(autoCollect = c) } }
        setSwitchSilent(swAutoCheckUpdate, cfg.autoCheckUpdates) { c -> adjustGlobal { it.copy(autoCheckUpdates = c) } }
        txtUpdateUrlVal.text = if (cfg.updateManifestUrl.isBlank()) {
            "Link cập nhật: Chưa cấu hình (nhập link version.json hoặc GitHub repo)"
        } else {
            "Link cập nhật: ${cfg.updateManifestUrl}"
        }

        rulesContainer.removeAllViews()
        for (fname in DynamicFactoryStore.getAllKnownFactoryNames(this)) {
            rulesContainer.addView(buildFactoryRuleRow(fname, cfg.ruleFor(fname)))
        }
    }

    private fun buildFactoryRuleRow(name: String, rule: FactoryCustomRule): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = cardBg(Color.rgb(30, 41, 59), radiusDp = 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = name
            setTextColor(if (rule.enabled) Color.WHITE else Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (DynamicFactoryStore.isDynamicFactory(this, name)) {
            top.addView(makeChip("✎", Color.rgb(51, 65, 85)) { showRenameDialog(name) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
            })
        }
        val sw = Switch(this).apply {
            isChecked = rule.enabled
            setOnCheckedChangeListener { _, checked ->
                BotConfig.updateRule(this@MainActivity, name, rule.copy(enabled = checked))
            }
        }
        top.addView(sw)
        card.addView(top)

        if (rule.enabled) {
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, 0)
            }
            val prefLabel = when (rule.preferredSlot) {
                0 -> "Ưu tiên: Ô 1"
                1 -> "Ưu tiên: Ô 2"
                2 -> "Ưu tiên: Ô 3"
                else -> "Chọn: Cân bằng"
            }
            val btnPref = makeChip(
                prefLabel,
                if (rule.preferredSlot >= 0) Color.rgb(37, 99, 235) else Color.rgb(51, 65, 85),
            ) {
                val nextSlot = when (rule.preferredSlot) {
                    -1 -> 0
                    0 -> 1
                    1 -> 2
                    else -> -1
                }
                BotConfig.updateRule(this, name, rule.copy(preferredSlot = nextSlot))
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
            }

            val capLabel = if (rule.customTargetStock > 0) "Kho: ${rule.customTargetStock}/50" else "Kho: Mặc định"
            val btnCap = makeChip(
                capLabel,
                if (rule.customTargetStock > 0) Color.rgb(15, 118, 110) else Color.rgb(51, 65, 85),
            ) {
                val nextCap = when (rule.customTargetStock) {
                    -1 -> 50
                    50 -> 45
                    45 -> 40
                    40 -> 30
                    else -> -1
                }
                BotConfig.updateRule(this, name, rule.copy(customTargetStock = nextCap))
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            controls.addView(btnPref)
            controls.addView(btnCap)
            card.addView(controls)
        }
        return card
    }

    private fun showRenameDialog(oldName: String) {
        val edt = EditText(this).apply {
            setText(oldName)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Đổi tên nhà máy mới")
            .setView(edt)
            .setPositiveButton("Lưu") { _, _ ->
                if (DynamicFactoryStore.renameFactory(this, oldName, edt.text.toString())) {
                    Toast.makeText(this, "Đã đổi tên nhà máy!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun requestStartCaptureService() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hãy cấp quyền 'Hiển thị trên ứng dụng khác' trước!", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (!AutoTouchService.isRunning() && !AutoTouchService.isEnabledInSettings(this)) {
            Toast.makeText(this, "Hãy bật quyền 'Trợ năng' trước!", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (!AutoTouchService.isRunning() && AutoTouchService.isEnabledInSettings(this)) {
            Toast.makeText(
                this,
                "MIUI đang tạm ngắt Trợ năng — vẫn mở Thanh Nổi (nếu không tự bấm được hãy tắt/bật lại Trợ năng).",
                Toast.LENGTH_LONG,
            ).show()
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun showEditUpdateUrlDialog() {
        val cfg = BotConfig.load(this)
        val edt = EditText(this).apply {
            hint = "https://github.com/user/repo hoặc .../version.json"
            setText(cfg.updateManifestUrl)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Link cập nhật (GitHub / version.json)")
            .setMessage("Nhập link HTTPS tới file version.json hoặc trang repo GitHub phát hành APK:")
            .setView(edt)
            .setPositiveButton("Lưu") { _, _ ->
                val raw = edt.text.toString().trim()
                if (raw.isNotEmpty() && !raw.startsWith("https://", ignoreCase = true)) {
                    Toast.makeText(this, "Link phải bắt đầu bằng https://", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                adjustGlobal { it.copy(updateManifestUrl = raw) }
                Toast.makeText(this, "Đã lưu link cập nhật!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun checkUpdate(manual: Boolean) {
        val cfg = BotConfig.load(this)
        val url = cfg.updateManifestUrl.trim()
        if (url.isBlank()) {
            if (manual) showEditUpdateUrlDialog()
            return
        }
        if (manual) {
            Toast.makeText(this, "Đang kiểm tra bản mới...", Toast.LENGTH_SHORT).show()
        }
        uiScope.launch {
            try {
                val info = AppUpdater.checkForUpdate(url, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
                if (isFinishing || isDestroyed) return@launch
                if (info == null) {
                    if (manual) {
                        Toast.makeText(
                            this@MainActivity,
                            "Bạn đang dùng bản mới nhất (v${BuildConfig.VERSION_NAME}).",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    return@launch
                }
                val builder = AlertDialog.Builder(this@MainActivity)
                    .setTitle("Có bản mới: v${info.versionName}")
                    .setMessage(info.changelog)
                    .setCancelable(!info.forceUpdate)
                    .setPositiveButton("Cập nhật ngay") { _, _ ->
                        startUpdateDownload(info)
                    }
                if (!info.forceUpdate) {
                    builder.setNegativeButton("Để sau", null)
                }
                builder.show()
            } catch (t: Throwable) {
                BotLogger.log("[Cập nhật] Kiểm tra thất bại: ${t.message}")
                if (manual && !isFinishing && !isDestroyed) {
                    Toast.makeText(this@MainActivity, "Lỗi kiểm tra cập nhật: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun startUpdateDownload(info: UpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Cấp quyền cài đặt cập nhật")
                .setMessage("Hãy bật 'Cho phép từ nguồn này' cho Thế Giới Nước Tool rồi bấm Cập nhật lại.")
                .setPositiveButton("Mở Cài đặt") { _, _ ->
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                    )
                }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val txtProg = TextView(this).apply {
            text = "Đang tải bản v${info.versionName}..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, 0, 0, dp(10))
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        box.addView(txtProg)
        box.addView(bar)

        val dlg = AlertDialog.Builder(this)
            .setTitle("Đang tải bản cập nhật")
            .setView(box)
            .setCancelable(false)
            .show()

        uiScope.launch {
            try {
                val apkFile = AppUpdater.downloadApk(this@MainActivity, info) { pct, dl, total ->
                    runOnUiThread {
                        if (dlg.isShowing) {
                            val mbDl = String.format("%.2f", dl / (1024.0 * 1024.0))
                            val mbTot = if (total > 0) String.format("%.2f", total / (1024.0 * 1024.0)) else "?"
                            if (pct >= 0) {
                                bar.isIndeterminate = false
                                bar.progress = pct
                                txtProg.text = "Đang tải v${info.versionName}: $pct% ($mbDl / $mbTot MB)"
                            } else {
                                bar.isIndeterminate = true
                                txtProg.text = "Đang tải v${info.versionName}: $mbDl MB..."
                            }
                        }
                    }
                }
                if (dlg.isShowing) dlg.dismiss()
                if (!AppUpdater.installApk(this@MainActivity, apkFile)) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                    )
                }
            } catch (t: Throwable) {
                if (dlg.isShowing) dlg.dismiss()
                BotLogger.log("[Cập nhật] Lỗi tải APK: ${t.message}")
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@MainActivity, "Lỗi tải cập nhật: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
