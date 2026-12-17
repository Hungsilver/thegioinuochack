package com.autoproduce.waterworld.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.autoproduce.waterworld.R
import com.autoproduce.waterworld.ScreenCaptureService
import com.autoproduce.waterworld.data.Live
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase
import com.autoproduce.waterworld.data.Seeds
import com.autoproduce.waterworld.data.SettingsStore
import com.autoproduce.waterworld.data.Telemetry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Messenger-style chat head:
 *  - a round bubble with the tool logo and a status ring, draggable, snaps to the nearest edge;
 *  - drag it onto the ✕ target at the bottom to turn everything off;
 *  - tap it to open the control panel over a dimmed screen; tapping anywhere outside the panel
 *    (or Back) closes it, exactly like a chat head. The bot pauses while the panel is open.
 */
@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class BubbleOverlay(private val ctx: Context, private val ctl: ScreenCaptureService.Controller) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val logo: Bitmap = BitmapFactory.decodeResource(ctx.resources, R.drawable.logo_round)

    private val size = ctx.dpi(58)
    private val margin = ctx.dpi(4)
    private val bubble = BubbleView(ctx)
    private val bubbleLp = overlayParams(size, size, focusable = false).apply { gravity = Gravity.TOP or Gravity.START }
    @Volatile private var bubbleBounds = Rect()

    private var target: View? = null
    private var panel: FrameLayout? = null
    private var shown = false
    private var lastMode = Mode.NONE

    private val onLive: (Telemetry) -> Unit = { t -> main.post { render(t) } }

    // ------------------------------------------------------------------ lifecycle

    fun show() {
        if (shown) return
        val (w, h) = screen()
        bubbleLp.x = w - size - margin
        bubbleLp.y = (h * 0.30f).toInt()
        bubble.setOnTouchListener(DragHandler())
        wm.addView(bubble, bubbleLp)
        shown = true
        syncBounds()
        bubble.scaleX = 0f; bubble.scaleY = 0f
        bubble.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator()).start()
        Live.listen(onLive)
    }

    fun hide() {
        Live.unlisten(onLive)
        main.post {
            collapseNow(animate = false)
            hideTarget()
            if (shown) try { wm.removeView(bubble) } catch (_: Throwable) {}
            shown = false
            bubble.stop()
        }
    }

    /** Bubble rectangle in screen pixels (read from any thread). */
    fun bubbleRect(): Rect? = if (shown && panel == null) Rect(bubbleBounds) else if (shown) Rect(0, 0, 0, 0) else null

    fun collapse(animate: Boolean = true) = main.post { collapseNow(animate) }

    /** A gesture is about to pass through the bubble: hop to the other side. */
    fun moveBubbleAway() = main.post {
        val (w, _) = screen()
        val toLeft = bubbleLp.x > w / 2
        slideTo(if (toLeft) margin else w - size - margin, bubbleLp.y)
    }

    // ------------------------------------------------------------------ bubble

    private fun render(t: Telemetry) {
        bubble.setState(t.phase, t.mode)
        if (t.mode != lastMode) {
            lastMode = t.mode
            pendingDock = t.mode != Mode.NONE
            if (panel == null) dockIfPending()
        }
        bubble.alpha = if (t.mode != Mode.NONE) 0.92f else 1f
        panelViews?.update(t)
    }

    private var pendingDock = false

    /** Starting a bot docks the bubble out of the way, high on the right edge (above game boards). */
    private fun dockIfPending() {
        if (!pendingDock) return
        pendingDock = false
        val (w, h) = screen()
        slideTo(w - size - margin, (h * 0.075f).toInt())
    }

    private fun slideTo(x: Int, y: Int) {
        if (!shown) return
        val sx = bubbleLp.x; val sy = bubbleLp.y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                bubbleLp.x = (sx + (x - sx) * f).toInt(); bubbleLp.y = (sy + (y - sy) * f).toInt()
                if (shown) try { wm.updateViewLayout(bubble, bubbleLp) } catch (_: Throwable) {}
                syncBounds()
            }
            start()
        }
    }

    private fun syncBounds() { bubbleBounds = Rect(bubbleLp.x, bubbleLp.y, bubbleLp.x + size, bubbleLp.y + size) }

    private inner class DragHandler : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var dragging = false; private var overTarget = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = bubbleLp.x; startY = bubbleLp.y
                    dragging = false; overTarget = false
                    bubble.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) { dragging = true; showTarget() }
                    if (dragging) {
                        val (w, h) = screen()
                        var nx = (startX + dx).toInt().coerceIn(-size / 3, w - size * 2 / 3)
                        var ny = (startY + dy).toInt().coerceIn(0, h - size)
                        val tc = targetCenter()
                        val near = hypot(nx + size / 2f - tc.first, ny + size / 2f - tc.second) < ctx.dp(95f)
                        if (near) { nx = (tc.first - size / 2).toInt(); ny = (tc.second - size / 2).toInt() }
                        if (near != overTarget) {
                            overTarget = near
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            target?.animate()?.scaleX(if (near) 1.25f else 1f)?.scaleY(if (near) 1.25f else 1f)?.setDuration(120)?.start()
                        }
                        bubbleLp.x = nx; bubbleLp.y = ny
                        wm.updateViewLayout(bubble, bubbleLp)
                        syncBounds()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bubble.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (!dragging) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); expand() }
                        return true
                    }
                    hideTarget()
                    if (overTarget) {
                        bubble.animate().scaleX(0f).scaleY(0f).setDuration(160).withEndAction { ctl.quit() }.start()
                        return true
                    }
                    val (w, h) = screen()
                    val toRight = bubbleLp.x + size / 2 > w / 2
                    slideTo(if (toRight) w - size - margin else margin, bubbleLp.y.coerceIn(ctx.dpi(24), h - size - ctx.dpi(24)))
                }
            }
            return true
        }
    }

    private fun showTarget() {
        if (target != null) return
        val d = ctx.dpi(64)
        val v = TextView(ctx).apply {
            text = "✕"; gravity = Gravity.CENTER; textSize = 26f; setTextColor(Color.WHITE)
            background = ctx.round(0xCC1B2340.toInt(), 999f, 0x88FFFFFF.toInt(), 1.5f)
            alpha = 0f; translationY = ctx.dp(40f)
        }
        val lp = overlayParams(d, d, focusable = false).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = ctx.dpi(56)
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        try { wm.addView(v, lp) } catch (_: Throwable) { return }
        target = v
        v.animate().alpha(1f).translationY(0f).setDuration(180).start()
    }

    private fun hideTarget() {
        val v = target ?: return
        target = null
        try { wm.removeView(v) } catch (_: Throwable) {}
    }

    private fun targetCenter(): Pair<Float, Float> {
        val (w, h) = screen()
        return w / 2f to h - ctx.dp(56f) - ctx.dp(32f)
    }

    // ------------------------------------------------------------------ panel

    private var panelViews: PanelViews? = null

    private fun expand() {
        if (panel != null) return
        ctl.pause(true)
        val root = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { collapseNow(true); return true }
                return super.dispatchKeyEvent(event)
            }
        }
        root.setBackgroundColor(0x99050A18.toInt())
        root.isClickable = true
        root.setOnClickListener { collapseNow(true) } // tap outside the card closes, like a chat head
        val pv = PanelViews()
        panelViews = pv
        val (w, h) = screen()
        val cardW = min(w - ctx.dpi(28), ctx.dpi(400))
        val bubbleCenterY = bubbleLp.y + size / 2
        val lp = FrameLayout.LayoutParams(cardW, WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL or (if (bubbleCenterY > h * 0.55f) Gravity.BOTTOM else Gravity.TOP)
            val gapToBubble = ctx.dpi(10)
            if (bubbleCenterY > h * 0.55f) bottomMargin = max(ctx.dpi(24), h - bubbleLp.y + gapToBubble)
            else topMargin = max(ctx.dpi(36), bubbleLp.y + size + gapToBubble)
        }
        root.addView(pv.card, lp)
        // the bubble stays visible on top, pinned where it was (it is drawn into the panel window)
        val head = BubbleView(ctx).apply { setState(Live.get().phase, Live.get().mode); setOnClickListener { collapseNow(true) } }
        root.addView(head, FrameLayout.LayoutParams(size, size).apply { leftMargin = bubbleLp.x; topMargin = bubbleLp.y })
        val wlp = overlayParams(MATCH, MATCH, focusable = true)
        try { wm.addView(root, wlp) } catch (t: Throwable) { ctl.pause(false); return }
        bubble.visibility = View.INVISIBLE
        panel = root
        pv.update(Live.get())
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(160).start()
        pv.card.pivotX = (bubbleLp.x + size / 2f - (w - cardW) / 2f)
        pv.card.pivotY = if (lp.gravity and Gravity.BOTTOM == Gravity.BOTTOM) cardHeightGuess() else 0f
        pv.card.scaleX = 0.85f; pv.card.scaleY = 0.85f
        pv.card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(0.8f)).start()
    }

    private fun cardHeightGuess() = ctx.dp(490f)

    private fun collapseNow(animate: Boolean) {
        val root = panel ?: return
        panel = null
        panelViews = null
        val done = {
            try { wm.removeView(root) } catch (_: Throwable) {}
            if (shown) bubble.visibility = View.VISIBLE
            dockIfPending()
            ctl.pause(false)
        }
        if (animate) root.animate().alpha(0f).setDuration(140).withEndAction(done).start() else done()
    }

    /** The control card. */
    private inner class PanelViews {
        val status: TextView
        val dot: View
        val farmCard: LinearLayout; val farmStats: TextView; val farmBtn: TextView
        val mergeCard: LinearLayout; val mergeStats: TextView; val mergeBtn: TextView
        val intelCard: LinearLayout; val intelStats: TextView; val intelBtn: TextView
        val siegeCard: LinearLayout; val siegeStats: TextView; val siegeBtn: TextView
        val chipPlant: TextView; val chipSeed: TextView; val chipSpeed: TextView; val chipEnergy: TextView
        val chipIntelRarity: TextView; val chipIntelClaim: TextView
        val chipSiegeMode: TextView; val chipSiegeChest: TextView
        val card: LinearLayout

        init {
            val c = ctx
            status = c.text("", 13f, Pal.SUB).apply { maxLines = 2 }
            dot = View(c).apply { background = c.round(Pal.DIM, 999f) }
            val header = c.hbox(12) {
                addView(ImageView(c).apply { setImageResource(R.drawable.logo_round) }, lp(c.dpi(44), c.dpi(44)))
                addView(c.vbox(gapDp = 4) {
                    addView(c.text("TGN Auto", 18f, Pal.TEXT, bold = true))
                    addView(c.hbox(6) {
                        addView(dot, lp(c.dpi(8), c.dpi(8)))
                        addView(status, lp(0, WRAP, 1f))
                    })
                }, lp(0, WRAP, 1f))
            }
            farmStats = c.text("", 12.5f, Pal.SUB).apply { minLines = 2 }
            farmBtn = c.pill("Bắt đầu", Pal.FARM, sizeSp = 14f) { toggle(Mode.FARM) }
            farmCard = modeCard("🌾", "Nông trại", "Thu hoạch, gieo hạt", farmStats, farmBtn)
            mergeStats = c.text("", 12.5f, Pal.SUB).apply { minLines = 2 }
            mergeBtn = c.pill("Bắt đầu", Pal.MERGE, sizeSp = 14f) { toggle(Mode.MERGE) }
            mergeCard = modeCard("🧩", "Hợp nhất", "Gộp đồ, giao đơn", mergeStats, mergeBtn)
            intelStats = c.text("", 12f, Pal.SUB).apply { maxLines = 1 }
            intelBtn = c.pill("Bắt đầu", Pal.INTEL, sizeSp = 13.5f) { toggle(Mode.INTEL) }.apply {
                setPadding(c.dpi(14), c.dpi(10), c.dpi(14), c.dpi(10))
            }
            intelCard = c.hbox(10) {
                setPadding(c.dpi(12), c.dpi(10), c.dpi(12), c.dpi(10))
                addView(c.text("🛰️", 22f))
                addView(c.vbox(gapDp = 2) {
                    addView(c.text("Tình báo liên minh", 14.5f, Pal.TEXT, bold = true))
                    addView(intelStats)
                }, lp(0, WRAP, 1f))
                addView(intelBtn, lp(WRAP, WRAP))
            }
            siegeStats = c.text("", 12f, Pal.SUB).apply { maxLines = 1 }
            siegeBtn = c.pill("Bắt đầu", Pal.SIEGE, sizeSp = 13.5f) { toggle(Mode.SIEGE) }.apply {
                setPadding(c.dpi(14), c.dpi(10), c.dpi(14), c.dpi(10))
            }
            siegeCard = c.hbox(10) {
                setPadding(c.dpi(12), c.dpi(10), c.dpi(12), c.dpi(10))
                addView(c.text("⚔️", 22f))
                addView(c.vbox(gapDp = 2) {
                    addView(c.text("Tranh đoạt thành trì", 14.5f, Pal.TEXT, bold = true))
                    addView(siegeStats)
                }, lp(0, WRAP, 1f))
                addView(siegeBtn, lp(WRAP, WRAP))
            }

            chipPlant = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(farm = s.farm.copy(autoPlant = !s.farm.autoPlant)) }; refreshChips()
            }
            chipSeed = c.chip("") { cycleSeed(); refreshChips() }
            chipSpeed = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(merge = s.merge.copy(speed = s.merge.speed.next())) }; refreshChips()
            }
            chipEnergy = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(merge = s.merge.copy(waitForEnergy = !s.merge.waitForEnergy)) }; refreshChips()
            }
            chipIntelRarity = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(intel = s.intel.copy(highRarityFirst = !s.intel.highRarityFirst)) }; refreshChips()
            }
            chipIntelClaim = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(intel = s.intel.copy(claimRewards = !s.intel.claimRewards)) }; refreshChips()
            }
            chipSiegeMode = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(siege = s.siege.copy(targetMode = s.siege.targetMode.next())) }; refreshChips()
            }
            chipSiegeChest = c.chip("") {
                SettingsStore.update(c) { s -> s.copy(siege = s.siege.copy(claimChests = !s.siege.claimChests)) }; refreshChips()
            }
            val footer = c.hbox(10) {
                addView(c.chip("⚙  Mở ứng dụng") { collapseNow(false); ctl.openApp() }, lp(0, WRAP, 1f))
                addView(c.chip("✕  Tắt bong bóng") { collapseNow(false); ctl.quit() }, lp(0, WRAP, 1f))
            }
            card = c.vbox(padDp = 16, gapDp = 10) {
                background = c.round(Pal.BG, 26f, Pal.LINE, 1f)
                elevation = c.dp(16f)
                isClickable = true // swallow taps so they don't reach the scrim
                addView(header)
                addView(c.hbox(10) {
                    addView(farmCard, lp(0, WRAP, 1f))
                    addView(mergeCard, lp(0, WRAP, 1f))
                })
                addView(intelCard, lp(MATCH, WRAP))
                addView(siegeCard, lp(MATCH, WRAP))
                addView(c.text("Cài nhanh", 12f, Pal.DIM, bold = true))
                addView(c.hbox(8) { addView(chipPlant, lp(0, WRAP, 1f)); addView(chipSeed, lp(0, WRAP, 1f)) })
                addView(c.hbox(8) { addView(chipSpeed, lp(0, WRAP, 1f)); addView(chipEnergy, lp(0, WRAP, 1f)) })
                addView(c.hbox(8) { addView(chipIntelRarity, lp(0, WRAP, 1f)); addView(chipIntelClaim, lp(0, WRAP, 1f)) })
                addView(c.hbox(8) { addView(chipSiegeMode, lp(0, WRAP, 1f)); addView(chipSiegeChest, lp(0, WRAP, 1f)) })
                addView(footer)
            }
            refreshChips()
        }

        private fun modeCard(icon: String, title: String, sub: String, stats: TextView, btn: TextView): LinearLayout = ctx.vbox(padDp = 12, gapDp = 8) {
            addView(ctx.hbox(8) {
                addView(ctx.text(icon, 22f))
                addView(ctx.vbox(gapDp = 2) {
                    addView(ctx.text(title, 15f, Pal.TEXT, bold = true))
                    addView(ctx.text(sub, 11f, Pal.DIM).apply { maxLines = 1 })
                })
            })
            addView(stats)
            addView(btn, lp(MATCH, WRAP))
        }

        private fun toggle(m: Mode) {
            val t = Live.get()
            if (t.mode == m) ctl.stop() else ctl.start(m) // start() collapses the panel itself
        }

        private fun cycleSeed() {
            SettingsStore.update(ctx) { s ->
                val en = Seeds.ALL.map { it.slot }
                val cur = s.farm.firstChoice()
                val next = en[(en.indexOf(cur) + 1) % en.size]
                s.copy(farm = s.farm.copy(priority = listOf(next) + s.farm.priority.filter { it != next }, enabled = s.farm.enabled + next))
            }
        }

        fun refreshChips() {
            val s = SettingsStore.get(ctx)
            chipPlant.text = if (s.farm.autoPlant) "🌱 Tự gieo: Bật" else "🌱 Tự gieo: Tắt"
            val seed = Seeds.of(s.farm.firstChoice())
            chipSeed.text = "${seed.emoji} Ưu tiên: ${seed.name}"
            chipSpeed.text = "⚡ Tốc độ: ${s.merge.speed.label}"
            chipEnergy.text = if (s.merge.waitForEnergy) "⏳ Chờ thể lực: Bật" else "⏳ Chờ thể lực: Tắt"
            chipIntelRarity.text = if (s.intel.highRarityFirst) "⭐ Ưu tiên hiếm: Bật" else "⭐ Ưu tiên hiếm: Tắt"
            chipIntelClaim.text = if (s.intel.claimRewards) "🎁 Tự nhận: Bật" else "🎁 Tự nhận: Tắt"
            chipSiegeMode.text = "⚔️ ${s.siege.targetMode.label}"
            chipSiegeChest.text = if (s.siege.claimChests) "🧰 Rương thành trì: Bật" else "🧰 Rương thành trì: Tắt"
        }

        fun update(t: Telemetry) {
            status.text = t.error?.takeIf { t.phase == Phase.ERROR } ?: t.status
            dot.background = ctx.round(Pal.phase(t.phase), 999f)
            farmStats.text = "Thu ${t.harvested} • Gieo ${t.planted}\n${t.farmSummary}"
            mergeStats.text = "Gộp ${t.merges} • Đơn ${t.orders}\n${t.mergeSummary}"
            intelStats.text = "Xuất ${t.intelDispatched} • Nhận ${t.intelClaimed}"
            siegeStats.text = "Xuất ${t.siegeDispatched} • Rương ${t.siegeChests}"
            style(farmCard, farmBtn, t.mode == Mode.FARM, Pal.FARM)
            style(mergeCard, mergeBtn, t.mode == Mode.MERGE, Pal.MERGE)
            style(intelCard, intelBtn, t.mode == Mode.INTEL, Pal.INTEL)
            style(siegeCard, siegeBtn, t.mode == Mode.SIEGE, Pal.SIEGE)
        }

        private fun style(card: LinearLayout, btn: TextView, running: Boolean, accent: Int) {
            card.background = ctx.round(if (running) Pal.CARD_HI else Pal.CARD, 18f, if (running) accent else Pal.LINE, if (running) 2f else 1f)
            btn.text = if (running) "■  Dừng" else "▶  Bắt đầu"
            btn.background = ctx.ripple(ctx.round(if (running) Pal.RED else accent, 999f))
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun screen(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else ctx.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
    }

    private fun overlayParams(w: Int, h: Int, focusable: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** Round logo + status ring (+ spinning arc while working) + mode badge. */
    private inner class BubbleView(c: Context) : View(c) {
        private var phase = Phase.IDLE
        private var mode = Mode.NONE
        private var spin = 0f
        private var anim: ValueAnimator? = null
        private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = c.dp(3f) }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = c.dp(3f); strokeCap = Paint.Cap.ROUND }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
        private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = c.dp(10.5f) }
        private val oval = RectF()

        fun setState(p: Phase, m: Mode) {
            if (p == phase && m == mode) return
            phase = p; mode = m
            if (p == Phase.WORKING) startSpin() else stop()
            contentDescription = "TGN Auto"
            invalidate()
        }

        private fun startSpin() {
            if (anim != null) return
            anim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 1100; repeatCount = ValueAnimator.INFINITE
                interpolator = null
                addUpdateListener { spin = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun stop() { anim?.cancel(); anim = null }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val cx = w / 2; val cy = height / 2f
            val r = w / 2 - ctx.dp(3f)
            canvas.drawCircle(cx, cy + ctx.dp(1.5f), r, shadow)
            val shader = BitmapShader(logo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val k = (2 * r) / min(logo.width, logo.height)
            shader.setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate(cx - logo.width * k / 2, cy - logo.height * k / 2) })
            logoPaint.shader = shader
            canvas.drawCircle(cx, cy, r - ctx.dp(1f), logoPaint)
            val col = Pal.phase(phase)
            oval.set(cx - r + ctx.dp(1f), cy - r + ctx.dp(1f), cx + r - ctx.dp(1f), cy + r - ctx.dp(1f))
            ring.color = if (phase == Phase.IDLE) 0xCCFFFFFF.toInt() else col
            ring.alpha = if (phase == Phase.WORKING) 90 else 255
            canvas.drawOval(oval, ring)
            if (phase == Phase.WORKING) { arc.color = col; canvas.drawArc(oval, spin - 90f, 110f, false, arc) }
            if (mode != Mode.NONE || phase == Phase.ERROR) {
                val br = ctx.dp(10f)
                val bx = w - br - ctx.dp(1f); val by = height - br - ctx.dp(1f)
                badgeBg.color = if (phase == Phase.ERROR) Pal.RED else Pal.BG
                canvas.drawCircle(bx, by, br, badgeBg)
                val label = when {
                    phase == Phase.ERROR -> "!"
                    mode == Mode.FARM -> "🌾"
                    mode == Mode.INTEL -> "🛰️"
                    mode == Mode.SIEGE -> "⚔️"
                    else -> "🧩"
                }
                badgeText.color = Color.WHITE
                canvas.drawText(label, bx, by - (badgeText.descent() + badgeText.ascent()) / 2, badgeText)
            }
        }
    }
}
