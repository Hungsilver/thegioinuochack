package com.autoproduce.waterworld

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Messenger Chat-Head style floating overlay:
 * - Collapsed (default & while running): 54dp circular floating bubble with live icon,
 *   glowing status ring, and Messenger-style counter badge; drags freely and magnetically
 *   snaps to the left/right screen edge on release.
 * - Expanded (on tap): full 3-function control panel (Sản xuất / Trục vớt / Nhặt rác)
 *   with expandable KPI/log drawer and 1-tap collapse back to bubble.
 */
class FloatingOverlay(
    private val context: Context,
    private val onStartLoop: () -> Unit,
    private val onRunOnce: () -> Unit,
    private val onStop: () -> Unit,
    private val onCloseService: () -> Unit,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootFrame: FrameLayout? = null
    private var windowLp: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null

    // Bubble (Messenger Chat-Head) views
    private lateinit var bubbleWrapper: FrameLayout
    private lateinit var bubbleCircle: LinearLayout
    private lateinit var txtBubbleIcon: TextView
    private lateinit var txtBubbleSub: TextView
    private lateinit var txtBubbleBadge: TextView

    // Expanded control card views
    private lateinit var panelContainer: LinearLayout
    private lateinit var btnLoop: TextView
    private lateinit var btnOnce: TextView
    private lateinit var btnStop: TextView
    private lateinit var btnDetails: TextView

    private lateinit var pillMerge: TextView
    private lateinit var pillProduce: TextView
    private lateinit var pillSalvage: TextView
    private lateinit var pillTrash: TextView
    private lateinit var txtStatus: TextView

    private lateinit var detailsPanel: LinearLayout
    private lateinit var txtKpi: TextView
    private lateinit var txtMergeLine: TextView
    private lateinit var txtFarmLine: TextView
    private lateinit var txtSalvageLine: TextView
    private lateinit var txtTrashLine: TextView
    private lateinit var factoryDotsRow: LinearLayout
    private lateinit var txtMiniLog: TextView
    private lateinit var btnQuickMergeSpeed: TextView
    private lateinit var btnQuickFarm: TextView
    private lateinit var btnQuickTrashMode: TextView
    private lateinit var btnQuickInterval: TextView
    private lateinit var btnQuickTarget: TextView

    private var isPanelOpen = false
    private var isDetailsOpen = false
    private var isRunningNow = false
    private var lastStatusText = "Sẵn sàng"
    private var savedBubbleX = 0
    private var savedBubbleY = 0

    private var lastSettings: BotSettings = BotConfig.load(context)
    private var lastTelemetry: TelemetryState = BotTelemetry.snapshot()

    private val telemetryListener: (TelemetryState) -> Unit = { st ->
        mainHandler.post {
            lastTelemetry = st
            renderTelemetry(st)
            renderModePills(lastSettings, st.activeTaskTag)
            renderBubbleState()
        }
    }
    private val logListener: (List<String>) -> Unit = { lines ->
        mainHandler.post {
            if (rootFrame != null) {
                val tail = lines.takeLast(4).joinToString("\n")
                txtMiniLog.text = tail.ifEmpty { "Chưa có nhật ký." }
            }
        }
    }
    private val settingsListener: (BotSettings) -> Unit = { cfg ->
        mainHandler.post {
            lastSettings = cfg
            renderModePills(cfg, lastTelemetry.activeTaskTag)
            renderQuickButtons(cfg)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun screenWidthPx(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeightPx(): Int = context.resources.displayMetrics.heightPixels

    private fun pillBg(
        bgColor: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1,
        radiusDp: Int = 9,
    ): GradientDrawable = GradientDrawable().apply {
        setColor(bgColor)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(strokeWidthDp), strokeColor)
    }

    private fun circleBg(
        bgColor: Int,
        strokeColor: Int,
        strokeWidthDp: Int = 2,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(bgColor)
        setStroke(dp(strokeWidthDp), strokeColor)
    }

    private fun makePill(
        label: String,
        bgColor: Int,
        textColor: Int = Color.WHITE,
        marginEndDp: Int = 5,
        textSizeSp: Float = 11.5f,
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(5), dp(9), dp(5))
            gravity = Gravity.CENTER
            background = pillBg(bgColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(marginEndDp) }
        }
    }

    private fun makeModePill(label: String, marginEndDp: Int = 5): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(5), dp(7), dp(5))
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = dp(marginEndDp) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (rootFrame != null) return@post

            val root = FrameLayout(context)

            // ===================== 1. MESSENGER-STYLE FLOATING BUBBLE =====================
            val bubbleSize = dp(56)
            val wrapperSize = dp(64)
            bubbleWrapper = FrameLayout(context).apply {
                layoutParams = FrameLayout.LayoutParams(wrapperSize, wrapperSize)
            }

            bubbleCircle = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                elevation = dp(6).toFloat()
                background = circleBg(Color.argb(242, 15, 23, 42), Color.rgb(56, 189, 248), strokeWidthDp = 2)
                layoutParams = FrameLayout.LayoutParams(bubbleSize, bubbleSize).apply {
                    gravity = Gravity.CENTER
                }
            }

            txtBubbleIcon = TextView(context).apply {
                text = "🌊"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            txtBubbleSub = TextView(context).apply {
                text = "AUTO"
                setTextColor(Color.rgb(125, 211, 252))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            bubbleCircle.addView(txtBubbleIcon)
            bubbleCircle.addView(txtBubbleSub)

            // Messenger-style notification/counter badge on top-right of the circle
            txtBubbleBadge = TextView(context).apply {
                text = ""
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minWidth = dp(18)
                setPadding(dp(4), dp(1), dp(4), dp(1))
                background = pillBg(Color.rgb(22, 163, 74), strokeColor = Color.rgb(15, 23, 42), strokeWidthDp = 1, radiusDp = 10)
                visibility = View.GONE
                elevation = dp(8).toFloat()
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                }
            }

            bubbleWrapper.addView(bubbleCircle)
            bubbleWrapper.addView(txtBubbleBadge)

            // ===================== 2. EXPANDED CONTROL PANEL =====================
            panelContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                visibility = View.GONE
                background = GradientDrawable().apply {
                    setColor(Color.argb(244, 13, 21, 38))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.rgb(56, 189, 248))
                }
            }

            // Row 1: Drag Handle + Start/Stop + Shield + Details + Collapse to Bubble + Close
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val dragHandle = TextView(context).apply {
                text = "⋮⋮"
                setTextColor(Color.rgb(148, 163, 184))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(2), dp(2), dp(7), dp(2))
            }

            btnLoop = makePill("▶ Chạy", Color.rgb(22, 163, 74), textSizeSp = 12f).apply {
                setOnClickListener {
                    onStartLoop()
                    // Auto-collapse back to sleek Messenger bubble so game view stays clear!
                    mainHandler.postDelayed({ if (isPanelOpen) collapseToBubble() }, 350L)
                }
            }
            btnOnce = makePill("1×", Color.rgb(37, 99, 235), textSizeSp = 12f).apply {
                setOnClickListener {
                    onRunOnce()
                    mainHandler.postDelayed({ if (isPanelOpen) collapseToBubble() }, 350L)
                }
            }
            btnStop = makePill("⏹ Dừng", Color.rgb(220, 38, 38), textSizeSp = 12f).apply {
                visibility = View.GONE
                setOnClickListener { onStop() }
            }

            val spacer = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
            }

            val shieldBadge = TextView(context).apply {
                text = "🔒0KC"
                setTextColor(Color.rgb(134, 239, 172))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(5), dp(3), dp(5), dp(3))
                background = pillBg(Color.rgb(20, 83, 45), strokeColor = Color.rgb(34, 197, 94), radiusDp = 6)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(4) }
            }

            btnDetails = makePill("▾", Color.rgb(51, 65, 85), marginEndDp = 4).apply {
                setOnClickListener { toggleDetails() }
            }
            val btnMinimize = makePill("−", Color.rgb(30, 64, 175), marginEndDp = 4).apply {
                setOnClickListener { collapseToBubble() }
            }
            val btnClose = makePill("✕", Color.rgb(71, 85, 105), marginEndDp = 0).apply {
                setOnClickListener { onCloseService() }
            }

            topRow.addView(dragHandle)
            topRow.addView(btnLoop)
            topRow.addView(btnOnce)
            topRow.addView(btnStop)
            topRow.addView(spacer)
            topRow.addView(shieldBadge)
            topRow.addView(btnDetails)
            topRow.addView(btnMinimize)
            topRow.addView(btnClose)

            // Row 2: 2x2 Clear Toggleable Auto Functions (Merge + Produce / Salvage + Trash)
            val modeRow1 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(286), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                }
            }
            pillMerge = makeModePill("🧩 Hợp nhất", marginEndDp = 5).apply {
                setOnClickListener { toggleMergeMode() }
            }
            pillProduce = makeModePill("🏭 Sản xuất", marginEndDp = 0).apply {
                setOnClickListener { toggleProduceMode() }
            }
            modeRow1.addView(pillMerge)
            modeRow1.addView(pillProduce)

            val modeRow2 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(286), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(5)
                }
            }
            pillSalvage = makeModePill("🤿 Trục vớt", marginEndDp = 5).apply {
                setOnClickListener { toggleSalvageMode() }
            }
            pillTrash = makeModePill("🧹 Nhặt rác", marginEndDp = 0).apply {
                setOnClickListener { toggleTrashMode() }
            }
            modeRow2.addView(pillSalvage)
            modeRow2.addView(pillTrash)

            // Row 3: Crisp High-Contrast Status Strip
            txtStatus = TextView(context).apply {
                text = "Sẵn sàng • Chạm chọn chức năng rồi bấm ▶ Chạy"
                setTextColor(Color.rgb(241, 245, 249))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(7), dp(4), dp(7), dp(4))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                background = pillBg(Color.rgb(7, 13, 28), strokeColor = Color.rgb(30, 58, 138), radiusDp = 8)
                layoutParams = LinearLayout.LayoutParams(dp(286), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                }
            }

            // Expandable details drawer (KPI + logs + quick settings)
            detailsPanel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(6), 0, dp(1))
                layoutParams = LinearLayout.LayoutParams(dp(286), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            txtKpi = TextView(context).apply {
                text = "Vòng #0 • 🧩+0 • 🏭+0 • 🌾+0 • 🤿0 • 🧹0"
                setTextColor(Color.rgb(56, 189, 248))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(2), 0, dp(2), dp(3))
            }
            detailsPanel.addView(txtKpi)

            txtMergeLine = TextView(context).apply {
                text = "🧩 Hợp Nhất: Chưa chạy"
                setTextColor(Color.rgb(196, 181, 253))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setPadding(dp(2), 0, dp(2), dp(2))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            detailsPanel.addView(txtMergeLine)

            txtFarmLine = TextView(context).apply {
                text = "🌾 Nông Trại: Chưa quét"
                setTextColor(Color.rgb(134, 239, 172))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setPadding(dp(2), 0, dp(2), dp(2))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            detailsPanel.addView(txtFarmLine)

            txtSalvageLine = TextView(context).apply {
                text = "🤿 Trục Vớt: Chưa chạy"
                setTextColor(Color.rgb(103, 232, 249))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setPadding(dp(2), 0, dp(2), dp(2))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            detailsPanel.addView(txtSalvageLine)

            txtTrashLine = TextView(context).apply {
                text = "🧹 Nhặt Rác: Chưa chạy"
                setTextColor(Color.rgb(252, 211, 77))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setPadding(dp(2), 0, dp(2), dp(4))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            detailsPanel.addView(txtTrashLine)

            factoryDotsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(2), 0, dp(2), dp(5))
            }
            detailsPanel.addView(factoryDotsRow)

            txtMiniLog = TextView(context).apply {
                text = "Chưa có nhật ký."
                setTextColor(Color.rgb(203, 213, 225))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
                setPadding(dp(6), dp(4), dp(6), dp(4))
                background = pillBg(Color.rgb(2, 6, 23), radiusDp = 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            }
            detailsPanel.addView(txtMiniLog)

            val quickRow1 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(5) }
            }
            btnQuickMergeSpeed = makeModePill("⚡ Turbo", marginEndDp = 4).apply {
                setOnClickListener { cycleMergeSpeed() }
            }
            btnQuickFarm = makeModePill("🌾 Trại: ON", marginEndDp = 4).apply {
                setOnClickListener { toggleQuickFarm() }
            }
            btnQuickTrashMode = makeModePill("🧹 Cả 2", marginEndDp = 0).apply {
                setOnClickListener { cycleTrashMode() }
            }
            quickRow1.addView(btnQuickMergeSpeed)
            quickRow1.addView(btnQuickFarm)
            quickRow1.addView(btnQuickTrashMode)
            detailsPanel.addView(quickRow1)

            val quickRow2 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            btnQuickInterval = makePill("⏱ 20s", Color.rgb(30, 58, 138)).apply {
                setOnClickListener { cycleQuickInterval() }
            }
            btnQuickTarget = makePill("Kho 50", Color.rgb(15, 118, 110)).apply {
                setOnClickListener { toggleQuickTarget() }
            }
            val qSpacer = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
            }
            val btnOpenApp = makePill("⚙ Mở App", Color.rgb(71, 85, 105), marginEndDp = 0).apply {
                setOnClickListener {
                    collapseToBubble()
                    val i = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    context.startActivity(i)
                }
            }
            quickRow2.addView(btnQuickInterval)
            quickRow2.addView(btnQuickTarget)
            quickRow2.addView(qSpacer)
            quickRow2.addView(btnOpenApp)
            detailsPanel.addView(quickRow2)

            panelContainer.addView(topRow)
            panelContainer.addView(modeRow1)
            panelContainer.addView(modeRow2)
            panelContainer.addView(txtStatus)
            panelContainer.addView(detailsPanel)

            root.addView(bubbleWrapper)
            root.addView(panelContainer)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            // Dock cleanly at left edge above customer trays so board & HUD stay 100% clear!
            savedBubbleX = dp(4)
            savedBubbleY = dp(56)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = savedBubbleX
                y = savedBubbleY
            }
            windowLp = lp

            // --- Bubble Touch Listener: Drag freely + Magnetic Edge Snap + Tap to Expand ---
            var bInitX = 0
            var bInitY = 0
            var bTouchX = 0f
            var bTouchY = 0f
            var bDragging = false
            val touchSlop = dp(8)

            bubbleWrapper.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        snapAnimator?.cancel()
                        bInitX = lp.x
                        bInitY = lp.y
                        bTouchX = event.rawX
                        bTouchY = event.rawY
                        bDragging = false
                        bubbleCircle.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).start()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - bTouchX).toInt()
                        val dy = (event.rawY - bTouchY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) bDragging = true
                        if (bDragging) {
                            val maxX = (screenWidthPx() - wrapperSize).coerceAtLeast(0)
                            val maxY = (screenHeightPx() - wrapperSize - dp(36)).coerceAtLeast(dp(24))
                            lp.x = (bInitX + dx).coerceIn(0, maxX)
                            lp.y = (bInitY + dy).coerceIn(dp(24), maxY)
                            safeUpdateLayout(root, lp)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bubbleCircle.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                        if (!bDragging) {
                            expandToPanel()
                        } else {
                            snapBubbleToEdge(root, lp, wrapperSize)
                        }
                        true
                    }
                    else -> false
                }
            }

            // --- Panel Drag Listener (drag header or status strip) ---
            var pInitX = 0
            var pInitY = 0
            var pTouchX = 0f
            var pTouchY = 0f
            var pDragging = false

            val panelDragListener = View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pInitX = lp.x
                        pInitY = lp.y
                        pTouchX = event.rawX
                        pTouchY = event.rawY
                        pDragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - pTouchX).toInt()
                        val dy = (event.rawY - pTouchY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) pDragging = true
                        val maxX = (screenWidthPx() - dp(304)).coerceAtLeast(0)
                        val maxY = (screenHeightPx() - dp(140)).coerceAtLeast(dp(24))
                        lp.x = (pInitX + dx).coerceIn(0, maxX)
                        lp.y = (pInitY + dy).coerceIn(dp(24), maxY)
                        safeUpdateLayout(root, lp)
                        true
                    }
                    else -> pDragging
                }
            }
            dragHandle.setOnTouchListener(panelDragListener)
            txtStatus.setOnTouchListener(panelDragListener)

            try {
                wm.addView(root, lp)
                rootFrame = root
            } catch (t: Throwable) {
                BotLogger.log("[Lỗi Thanh Nổi] Không thể hiển thị ô nổi: ${t.message}")
                android.widget.Toast.makeText(
                    context,
                    "Lỗi mở Ô Nổi: hãy kiểm tra quyền 'Hiển thị trên ứng dụng khác' & 'Cửa sổ pop-up' trong MIUI!",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                return@post
            }

            lastSettings = BotConfig.load(context)
            lastTelemetry = BotTelemetry.snapshot()
            renderModePills(lastSettings, lastTelemetry.activeTaskTag)
            renderQuickButtons(lastSettings)
            renderBubbleState()
            BotTelemetry.addListener(telemetryListener)
            BotLogger.addListener(logListener)
            BotConfig.addListener(settingsListener)
        }
    }

    private fun safeUpdateLayout(view: View, lp: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) {
            try {
                wm.updateViewLayout(view, lp)
            } catch (_: Exception) {
            }
        }
    }

    private fun snapBubbleToEdge(root: FrameLayout, lp: WindowManager.LayoutParams, bubbleWidthPx: Int) {
        val sw = screenWidthPx()
        val margin = dp(4)
        val targetX = if (lp.x + bubbleWidthPx / 2 < sw / 2) {
            margin
        } else {
            (sw - bubbleWidthPx - margin).coerceAtLeast(0)
        }
        savedBubbleX = targetX
        savedBubbleY = lp.y

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                safeUpdateLayout(root, lp)
            }
            start()
        }
    }

    private fun expandToPanel() {
        val root = rootFrame ?: return
        val lp = windowLp ?: return
        if (isPanelOpen) return
        snapAnimator?.cancel()

        // Remember current bubble anchor before expanding
        savedBubbleX = lp.x
        savedBubbleY = lp.y

        isPanelOpen = true
        bubbleWrapper.visibility = View.GONE
        panelContainer.visibility = View.VISIBLE

        val panelWidth = dp(304)
        val sw = screenWidthPx()
        val sh = screenHeightPx()
        lp.x = ((sw - panelWidth) / 2).coerceAtLeast(dp(8))
        lp.y = savedBubbleY.coerceIn(dp(36), (sh - dp(260)).coerceAtLeast(dp(36)))
        safeUpdateLayout(root, lp)
    }

    private fun collapseToBubble() {
        val root = rootFrame ?: return
        val lp = windowLp ?: return
        if (!isPanelOpen) return

        isPanelOpen = false
        panelContainer.visibility = View.GONE
        bubbleWrapper.visibility = View.VISIBLE

        val wrapperSize = dp(64)
        val maxX = (screenWidthPx() - wrapperSize).coerceAtLeast(0)
        val maxY = (screenHeightPx() - wrapperSize - dp(36)).coerceAtLeast(dp(24))
        lp.x = savedBubbleX.coerceIn(0, maxX)
        lp.y = savedBubbleY.coerceIn(dp(24), maxY)
        safeUpdateLayout(root, lp)
        renderBubbleState()
    }

    private fun renderBubbleState() {
        if (rootFrame == null) return
        val st = lastTelemetry
        val isError = !isRunningNow && lastStatusText.startsWith("Dừng:", ignoreCase = true)

        val ringColor = when {
            isRunningNow && st.activeTaskTag == "merge" -> Color.rgb(167, 139, 250)
            isRunningNow && st.activeTaskTag == "salvage" -> Color.rgb(34, 211, 238)
            isRunningNow && st.activeTaskTag == "trash" -> Color.rgb(251, 191, 36)
            isRunningNow -> Color.rgb(34, 197, 94)
            isError -> Color.rgb(239, 68, 68)
            else -> Color.rgb(56, 189, 248)
        }
        val bgColor = when {
            isRunningNow -> Color.argb(245, 11, 35, 30)
            isError -> Color.argb(245, 55, 18, 24)
            else -> Color.argb(242, 15, 23, 42)
        }
        bubbleCircle.background = circleBg(bgColor, ringColor, strokeWidthDp = if (isRunningNow) 3 else 2)

        txtBubbleIcon.text = when {
            isRunningNow && st.activeTaskTag == "merge" -> "🧩"
            isRunningNow && st.activeTaskTag == "produce" -> "🏭"
            isRunningNow && st.activeTaskTag == "salvage" -> "🤿"
            isRunningNow && st.activeTaskTag == "trash" -> "🧹"
            isRunningNow -> "⚡"
            isError -> "⚠"
            else -> "🌊"
        }
        txtBubbleSub.text = when {
            isRunningNow -> "CHẠY"
            isError -> "LỖI"
            else -> "AUTO"
        }
        txtBubbleSub.setTextColor(ringColor)

        val totalWork = st.totalMerges + st.totalMergeOrders + st.totalCrafted + st.totalPlanted + st.totalSalvages + st.totalTrashCollected
        if (totalWork > 0) {
            txtBubbleBadge.visibility = View.VISIBLE
            txtBubbleBadge.text = if (totalWork > 99) "99+" else "+$totalWork"
            txtBubbleBadge.background = pillBg(
                if (isRunningNow) Color.rgb(22, 163, 74) else Color.rgb(37, 99, 235),
                strokeColor = Color.rgb(15, 23, 42),
                strokeWidthDp = 1,
                radiusDp = 10,
            )
        } else {
            txtBubbleBadge.visibility = View.GONE
        }
    }

    private fun toggleDetails() {
        isDetailsOpen = !isDetailsOpen
        detailsPanel.visibility = if (isDetailsOpen) View.VISIBLE else View.GONE
        btnDetails.text = if (isDetailsOpen) "▴" else "▾"
    }

    private fun toggleMergeMode() {
        val cfg = BotConfig.load(context)
        val next = !cfg.enableMergeModule
        BotConfig.save(context, cfg.copy(enableMergeModule = next))
        BotLogger.log("[Ô Nổi] Auto Hợp Nhất (Merge-2) -> ${if (next) "BẬT" else "TẮT"}")
    }

    private fun cycleMergeSpeed() {
        val cfg = BotConfig.load(context)
        val nextSpeed = cfg.mergeSpeed.next()
        BotConfig.save(context, cfg.copy(mergeSpeed = nextSpeed))
        BotLogger.log("[Nhanh] Tốc độ Hợp Nhất -> ${nextSpeed.label}")
    }

    private fun toggleProduceMode() {
        val cfg = BotConfig.load(context)
        val next = !cfg.isProductionEnabled()
        BotConfig.save(context, cfg.copy(enableFactoryModule = next, enableFarmModule = next))
        BotLogger.log("[Ô Nổi] Auto Sản Xuất (Nhà Máy + Nông Trại) -> ${if (next) "BẬT" else "TẮT"}")
    }

    private fun toggleSalvageMode() {
        val cfg = BotConfig.load(context)
        val next = !cfg.enableSalvageModule
        BotConfig.save(context, cfg.copy(enableSalvageModule = next))
        BotLogger.log("[Ô Nổi] Auto Trục Vớt (Xưởng Đóng Tàu Lặn) -> ${if (next) "BẬT" else "TẮT"}")
    }

    private fun toggleTrashMode() {
        val cfg = BotConfig.load(context)
        val next = !cfg.enableTrashModule
        BotConfig.save(context, cfg.copy(enableTrashModule = next))
        BotLogger.log("[Ô Nổi] Auto Nhặt Rác (${cfg.trashCollectMode.shortLabel}) -> ${if (next) "BẬT" else "TẮT"}")
    }

    private fun cycleTrashMode() {
        val cfg = BotConfig.load(context)
        val nextMode = cfg.trashCollectMode.next()
        BotConfig.save(context, cfg.copy(trashCollectMode = nextMode))
        BotLogger.log("[Nhanh] Kiểu Nhặt Rác -> ${nextMode.label}")
    }

    private fun cycleQuickInterval() {
        val presets = listOf(10, 20, 45, 60, 120)
        val cfg = BotConfig.load(context)
        val idx = presets.indexOfFirst { it > cfg.loopIntervalSec }
        val next = if (idx >= 0) presets[idx] else presets.first()
        BotConfig.save(context, cfg.copy(loopIntervalSec = next))
        BotLogger.log("[Nhanh] Đổi thời gian nghỉ -> ${next}s")
    }

    private fun toggleQuickTarget() {
        val cfg = BotConfig.load(context)
        val next = if (cfg.targetStock >= 50) 45 else 50
        BotConfig.save(context, cfg.copy(targetStock = next))
        BotLogger.log("[Nhanh] Đổi ngưỡng kho -> $next/50")
    }

    private fun toggleQuickFarm() {
        val cfg = BotConfig.load(context)
        val next = !cfg.enableFarmModule
        BotConfig.save(context, cfg.copy(enableFarmModule = next))
        BotLogger.log("[Nhanh] Nông Trại Tự Động -> ${if (next) "BẬT" else "TẮT"}")
    }

    private fun styleModePill(
        tv: TextView,
        iconLabel: String,
        enabled: Boolean,
        isActiveNow: Boolean,
        onColor: Int,
    ) {
        tv.text = if (enabled) "$iconLabel ✓" else iconLabel
        tv.setTextColor(if (enabled) Color.WHITE else Color.rgb(148, 163, 184))
        val bg = if (enabled) onColor else Color.rgb(30, 41, 59)
        val stroke = when {
            isActiveNow -> Color.rgb(125, 211, 252)
            enabled -> Color.argb(140, 255, 255, 255)
            else -> Color.rgb(71, 85, 105)
        }
        tv.background = pillBg(bg, strokeColor = stroke, strokeWidthDp = if (isActiveNow) 2 else 1, radiusDp = 8)
    }

    private fun renderModePills(cfg: BotSettings, activeTaskTag: String) {
        if (rootFrame == null) return
        styleModePill(
            pillMerge,
            "🧩 Hợp nhất",
            cfg.enableMergeModule,
            activeTaskTag == "merge",
            Color.rgb(109, 40, 217),
        )
        styleModePill(
            pillProduce,
            "🏭 Sản xuất",
            cfg.isProductionEnabled(),
            activeTaskTag == "produce",
            Color.rgb(21, 128, 61),
        )
        styleModePill(
            pillSalvage,
            "🤿 Trục vớt",
            cfg.enableSalvageModule,
            activeTaskTag == "salvage",
            Color.rgb(14, 116, 144),
        )
        styleModePill(
            pillTrash,
            "🧹 Nhặt rác",
            cfg.enableTrashModule,
            activeTaskTag == "trash",
            Color.rgb(180, 83, 9),
        )
    }

    private fun renderQuickButtons(cfg: BotSettings) {
        if (rootFrame == null) return
        btnQuickInterval.text = "⏱ ${cfg.loopIntervalSec}s"
        btnQuickTarget.text = "Kho ${cfg.targetStock}"
        btnQuickMergeSpeed.text = "⚡ ${cfg.mergeSpeed.shortLabel}"
        btnQuickMergeSpeed.background = pillBg(Color.rgb(109, 40, 217), radiusDp = 8)
        btnQuickFarm.text = if (cfg.enableFarmModule) "🌾 Trại: ON" else "🌾 Trại: OFF"
        btnQuickFarm.background = pillBg(
            if (cfg.enableFarmModule) Color.rgb(21, 128, 61) else Color.rgb(51, 65, 85),
            radiusDp = 8,
        )
        btnQuickTrashMode.text = "🧹 ${cfg.trashCollectMode.shortLabel}"
        btnQuickTrashMode.background = pillBg(Color.rgb(146, 64, 14), radiusDp = 8)
    }

    private fun renderTelemetry(st: TelemetryState) {
        if (rootFrame == null) return
        txtKpi.text = "Vòng #${st.cyclesCompleted} • 🧩+${st.totalMerges} • 🏭+${st.totalCrafted} • 🌾+${st.totalPlanted} • 🤿${st.totalSalvages}"
        txtMergeLine.text = "🧩 Hợp Nhất: ${st.mergeSummary}"
        txtFarmLine.text = "🌾 Nông Trại: ${st.farm.lastSummary}"
        txtSalvageLine.text = "🤿 Trục Vớt: ${st.salvageSummary}"
        txtTrashLine.text = "🧹 Nhặt Rác: ${st.trashSummary}"

        factoryDotsRow.removeAllViews()
        val allNames = DynamicFactoryStore.getAllKnownFactoryNames(context)
        for ((i, fname) in allNames.take(12).withIndex()) {
            val snap = st.factories[fname]
            val dotColor = when (snap?.statusLevel) {
                StatusLevel.FULL -> Color.rgb(34, 197, 94)
                StatusLevel.ACTIVE -> Color.rgb(56, 189, 248)
                StatusLevel.BLOCKED -> Color.rgb(239, 68, 68)
                StatusLevel.DISABLED -> Color.rgb(100, 116, 139)
                StatusLevel.IDLE -> Color.rgb(245, 158, 11)
                null -> Color.rgb(51, 65, 85)
            }
            val cell = TextView(context).apply {
                text = snap?.occupied?.toString() ?: "${i + 1}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = pillBg(dotColor, radiusDp = 5)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(17)).apply {
                    marginEnd = dp(2)
                }
            }
            factoryDotsRow.addView(cell)
        }
    }

    fun setRunningState(running: Boolean) {
        mainHandler.post {
            isRunningNow = running
            if (rootFrame == null) return@post
            btnLoop.visibility = if (running) View.GONE else View.VISIBLE
            btnOnce.visibility = if (running) View.GONE else View.VISIBLE
            btnStop.visibility = if (running) View.VISIBLE else View.GONE
            renderBubbleState()
        }
    }

    fun updateStatus(text: String) {
        mainHandler.post {
            lastStatusText = text
            if (rootFrame != null) {
                txtStatus.text = text
                renderBubbleState()
            }
        }
    }

    fun hide() {
        mainHandler.post {
            snapAnimator?.cancel()
            snapAnimator = null
            BotTelemetry.removeListener(telemetryListener)
            BotLogger.removeListener(logListener)
            BotConfig.removeListener(settingsListener)
            rootFrame?.let { view ->
                try { wm.removeView(view) } catch (_: Exception) {}
            }
            rootFrame = null
            windowLp = null
        }
    }
}
