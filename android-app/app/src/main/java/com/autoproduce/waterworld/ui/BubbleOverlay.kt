package com.autoproduce.waterworld.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.text.TextUtils
import com.autoproduce.waterworld.R
import com.autoproduce.waterworld.ScreenCaptureService
import com.autoproduce.waterworld.data.Live
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase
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
        val v = ctx.icon(Ico.CLOSE, 64).apply {
            val pad = ctx.dpi(19)
            setPadding(pad, pad, pad, pad)
            glass(gameBackdrop(), 99f, Pal.alpha(Pal.RED, 0x73), liftDp = 0f)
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

    /** The game as it looks right now, blurred: what the glass of this overlay is laid on. */
    private fun gameBackdrop(): Backdrop = ctl.snapshot()?.let { screenBackdrop(it, screen().first) } ?: Backdrop()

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
        root.setBackgroundColor(0x59020A20)
        root.isClickable = true
        root.setOnClickListener { collapseNow(true) } // tap outside the card closes, like a chat head
        val pv = PanelViews(gameBackdrop())
        panelViews = pv
        val (w, h) = screen()
        val cardW = min(w - ctx.dpi(28), ctx.dpi(380))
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
        root.animate().alpha(1f).setDuration(140).start()
        pv.card.pivotX = (bubbleLp.x + size / 2f - (w - cardW) / 2f)
        pv.card.pivotY = if (lp.gravity and Gravity.BOTTOM == Gravity.BOTTOM) ctx.dp(320f) else 0f
        // Pours out of the bubble.
        pv.card.scaleX = 0.35f; pv.card.scaleY = 0.35f
        pv.card.animate().scaleX(1f).scaleY(1f).setDuration(360).setInterpolator(OvershootInterpolator(1.1f)).setUpdateListener { pv.card.invalidate() }.start()
    }

    private fun collapseNow(animate: Boolean) {
        val root = panel ?: run { ctl.pause(false); return }
        panel = null
        panelViews?.dispose()
        panelViews = null
        val done = {
            try { wm.removeView(root) } catch (_: Throwable) {}
            if (shown) bubble.visibility = View.VISIBLE
            dockIfPending()
            ctl.pause(false)
        }
        if (animate) root.animate().alpha(0f).setDuration(140).withEndAction(done).start() else done()
    }

    /**
     * One pane of glass. Idle: four tiles, a tap starts that bot. Running: that bot takes the full width
     * with its live numbers and a Stop button, the others stay below as small tiles.
     */
    private inner class PanelViews(b: Backdrop) {
        val card: LinearLayout
        private val dot = View(ctx)
        private val status = ctx.text("", 13.5f, Pal.SUB).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val error = ctx.text("", 14f)
        private val errorBox: LinearLayout
        private val now = Mode.BOTS.map { RunningCard(it) }
        private val tiles = Mode.BOTS.map { StartTile(it) }
        private val grid = ctx.vbox(gapDp = 10)
        private var laidFor: Mode? = null
        private val ticker = object : Runnable {
            override fun run() { now.forEach { it.tick() }; main.postDelayed(this, 1000L) }
        }

        init {
            val c = ctx
            fun round(ico: Ico, desc: String, act: () -> Unit) = c.icon(ico, 40).apply {
                val pad = c.dpi(10)
                setPadding(pad, pad, pad, pad)
                contentDescription = desc
                background = c.pressable(c.round(0x2EFFFFFF, 99f), 99f)
                springy { act() }
            }
            errorBox = c.hbox(10) {
                setPadding(c.dpi(14), c.dpi(12), c.dpi(14), c.dpi(12))
                background = c.round(Pal.alpha(Pal.RED, 0x66), 20f)
                addView(c.icon(Ico.ALERT, 20))
                addView(error, lp(0, WRAP, 1f))
            }
            card = c.vbox(padDp = 14, gapDp = 12) {
                glass(b, 34f, 0x8C103064.toInt(), 18f)
                isClickable = true // swallow taps so they don't reach the scrim
                addView(c.hbox(10) {
                    setPadding(c.dpi(6), c.dpi(2), 0, 0)
                    addView(c.vbox(gapDp = 5) {
                        addView(c.text("TGN Auto", 18f, bold = true))
                        addView(c.hbox(7) {
                            addView(dot, lp(c.dpi(8), c.dpi(8)))
                            addView(status, lp(0, WRAP, 1f))
                        })
                    }, lp(0, WRAP, 1f))
                    addView(round(Ico.TUNE, "Mở ứng dụng") { collapseNow(false); ctl.openApp() })
                    addView(round(Ico.POWER, "Tắt bong bóng") { collapseNow(false); ctl.quit() })
                })
                addView(errorBox)
                now.forEach { addView(it.view) }
                addView(grid)
            }
            main.post(ticker)
        }

        fun dispose() = main.removeCallbacks(ticker)

        fun update(t: Telemetry) {
            val running = t.mode != Mode.NONE
            status.text = if (running) "Tạm dừng khi mở bảng" else "Mở đúng màn rồi chọn"
            dot.background = ctx.round(if (running) Pal.AMBER else if (t.phase == Phase.ERROR) Pal.RED else Pal.GREEN, 99f)
            val err = t.error?.takeIf { t.phase == Phase.ERROR && !running }
            errorBox.visibility = if (err != null) View.VISIBLE else View.GONE
            error.text = err ?: ""
            now.forEach { it.update(t) }
            if (laidFor == t.mode) return
            laidFor = t.mode
            grid.removeAllViews()
            val idle = tiles.filter { it.mode != t.mode }
            idle.forEach { (it.view.parent as? ViewGroup)?.removeView(it.view); it.compact(running) }
            idle.chunked(if (running) 3 else 2).forEach { row ->
                grid.addView(ctx.hbox(10) { row.forEach { addView(it.view, lp(0, ctx.dpi(if (running) 84 else 104), 1f)) } })
            }
        }
    }

    private inner class StartTile(val mode: Mode) {
        private val name = ctx.text(mode.title, 16f, bold = true).apply { maxLines = 1 }
        private val play = ctx.icon(Ico.PLAY, 22)
        private val badge = ctx.modeBadge(mode, 40)
        val view = FrameLayout(ctx).apply {
            background = ctx.pressable(ctx.round(0x24FFFFFF, 24f), 24f)
            contentDescription = "Bắt đầu ${mode.title}"
            addView(badge, FrameLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)))
            addView(play, FrameLayout.LayoutParams(ctx.dpi(22), ctx.dpi(22), Gravity.END).apply { topMargin = ctx.dpi(9); rightMargin = ctx.dpi(2) })
            addView(name, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM))
            springy { ctl.start(mode) } // start() collapses the panel itself
        }

        fun compact(small: Boolean) {
            val p = ctx.dpi(if (small) 10 else 14)
            view.setPadding(p, p, p, p)
            play.visibility = if (small) View.GONE else View.VISIBLE
            name.textSize = if (small) 14f else 16f
            val at = if (small) Gravity.CENTER_HORIZONTAL else Gravity.START
            (badge.layoutParams as FrameLayout.LayoutParams).gravity = at or Gravity.TOP
            (name.layoutParams as FrameLayout.LayoutParams).gravity = at or Gravity.BOTTOM
        }
    }

    private inner class RunningCard(private val mode: Mode) {
        private val c = ctx
        private val status = c.text("", 14.5f).apply { maxLines = 2; minLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val elapsed = c.text("", 15f, Pal.SUB).apply { fontFeatureSettings = "tnum" }
        private val counters = Counters(c, mode, 24f)
        private var startedAt = 0L
        private var running = false
        val view: LinearLayout = c.vbox(padDp = 14, gapDp = 14) {
            background = c.round(Pal.alpha(Pal.mode(mode), 0x73), 26f, 0x40FFFFFF, 1f)
            addView(c.hbox(12) {
                addView(c.modeBadge(mode, 40))
                addView(c.vbox(gapDp = 4) {
                    addView(c.text(mode.title, 17f, bold = true))
                    addView(status)
                }, lp(0, WRAP, 1f))
                addView(elapsed)
            })
            addView(counters.view)
            addView(c.hbox(10) {
                addView(c.hbox(8) {
                    gravity = Gravity.CENTER
                    background = c.pressable(c.round(Pal.RED, 99f), 99f)
                    contentDescription = "Dừng"
                    addView(c.icon(Ico.STOP, 20)); addView(c.text("Dừng", 16f, bold = true))
                    springy { ctl.stop() }
                }, lp(0, c.dpi(46), 1f))
                addView(c.icon(Ico.TUNE, 46).apply {
                    val pad = c.dpi(12)
                    setPadding(pad, pad, pad, pad)
                    contentDescription = "Cài đặt ${mode.title}"
                    background = c.pressable(c.round(0x2EFFFFFF, 99f), 99f)
                    springy { collapseNow(false); ctl.openApp(mode) }
                })
            })
        }

        fun update(t: Telemetry) {
            running = t.mode == mode
            view.visibility = if (running) View.VISIBLE else View.GONE
            if (!running) return
            startedAt = t.startedAt
            status.text = t.status
            counters.update(t)
            tick()
        }

        fun tick() {
            if (!running || startedAt <= 0L) return
            val sec = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0)
            elapsed.text = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60) else "%02d:%02d".format(sec / 60, sec % 60)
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
        private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val gloss = Paint(Paint.ANTI_ALIAS_FLAG)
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
            // Lens: light pools at the top of the drop, a thin bright rim holds it together.
            gloss.style = Paint.Style.FILL
            gloss.shader = LinearGradient(0f, cy - r, 0f, cy + r, intArrayOf(0x80FFFFFF.toInt(), 0x0DFFFFFF, 0x00FFFFFF, 0x40FFFFFF), floatArrayOf(0f, 0.42f, 0.7f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r - ctx.dp(1f), gloss)
            val inset = ctx.dp(1.5f)
            oval.set(cx - r + inset, cy - r + inset, cx + r - inset, cy + r - inset)
            val col = Pal.phase(phase)
            if (phase == Phase.IDLE) {
                gloss.style = Paint.Style.STROKE; gloss.strokeWidth = ctx.dp(2f)
                gloss.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, intArrayOf(Color.WHITE, 0x66FFFFFF, 0xCCFFFFFF.toInt()), null, Shader.TileMode.CLAMP)
                canvas.drawOval(oval, gloss)
            } else {
                ring.color = col
                ring.alpha = if (phase == Phase.WORKING) 90 else 255
                canvas.drawOval(oval, ring)
            }
            if (phase == Phase.WORKING) { arc.color = col; canvas.drawArc(oval, spin - 90f, 110f, false, arc) }
            if (mode != Mode.NONE || phase == Phase.ERROR) {
                val br = ctx.dp(10.5f)
                val bx = w - br; val by = height - br
                badgeBg.color = if (phase == Phase.ERROR) Pal.RED else Pal.mode(mode)
                canvas.drawCircle(bx, by, br, badgeBg)
                val gs = br * 1.4f
                canvas.icon(if (phase == Phase.ERROR) Ico.ALERT else Ico.of(mode), bx - gs / 2, by - gs / 2, gs, glyph)
            }
        }
    }
}
