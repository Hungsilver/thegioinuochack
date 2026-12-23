package com.autoproduce.waterworld.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase
import com.autoproduce.waterworld.data.Telemetry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** White ink on sea-coloured glass; colour is kept for state and for each mode's identity. */
object Pal {
    val INK = Color.parseColor("#061434")
    val TEXT = Color.WHITE
    val SUB = 0xCCEAF2FF.toInt()
    val DIM = 0x8CEAF2FF.toInt()
    /** Tint of a glass surface: enough navy for white text to stay readable over any picture. */
    const val GLASS = 0x66103064
    /** Recess inside a glass surface. */
    const val WELL = 0x33040F2C
    const val LINE = 0x24FFFFFF
    val CYAN = Color.parseColor("#5AD7FF")
    val GREEN = Color.parseColor("#34D06B")
    val AMBER = Color.parseColor("#FFB340")
    val RED = Color.parseColor("#FF4D5E")
    val FARM = Color.parseColor("#43B95A")
    val MERGE = Color.parseColor("#9B6BFF")
    val INTEL = Color.parseColor("#1E9BF5")
    val SIEGE = Color.parseColor("#FF6B47")

    fun phase(p: Phase): Int = when (p) {
        Phase.WORKING -> GREEN
        Phase.WAITING -> AMBER
        Phase.ERROR -> RED
        Phase.IDLE -> DIM
    }

    fun mode(m: Mode): Int = when (m) {
        Mode.FARM -> FARM
        Mode.MERGE -> MERGE
        Mode.INTEL -> INTEL
        Mode.SIEGE -> SIEGE
        Mode.NONE -> CYAN
    }

    /** [c] at [a] (0..255) opacity. */
    fun alpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((a ushr s and 255) + ((b ushr s and 255) - (a ushr s and 255)) * t).roundToInt() shl s
        return ch(24) or ch(16) or ch(8) or ch(0)
    }
}

// ---------------------------------------------------------------------- basics

const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

fun Context.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
fun Context.dpi(v: Int): Int = dp(v.toFloat()).toInt()
fun View.dpi(v: Int): Int = context.dpi(v)
fun View.dp(v: Float): Float = context.dp(v)

fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

fun Context.round(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp)
        if (strokeDp > 0f) setStroke(dp(strokeDp).toInt().coerceAtLeast(1), strokeColor)
    }

/** [bg] that lights up while a finger is on it. */
fun Context.pressable(bg: GradientDrawable?, radiusDp: Float): Drawable = StateListDrawable().apply {
    setExitFadeDuration(180)
    addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.LayerDrawable(listOfNotNull(bg?.constantState?.newDrawable(), round(0x24FFFFFF, radiusDp)).toTypedArray()))
    addState(intArrayOf(), bg ?: ColorDrawable(0))
}

private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

fun Context.text(s: CharSequence, sizeSp: Float = 15f, color: Int = Pal.TEXT, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = when {
            bold && sizeSp >= 20f -> Typeface.DEFAULT_BOLD
            bold -> medium
            else -> Typeface.DEFAULT
        }
        includeFontPadding = false
        setLineSpacing(0f, 1.15f)
    }

fun Context.vbox(padDp: Int = 0, gapDp: Int = 0, build: LinearLayout.() -> Unit = {}): LinearLayout = box(LinearLayout.VERTICAL, padDp, gapDp, build)

fun Context.hbox(gapDp: Int = 0, build: LinearLayout.() -> Unit = {}): LinearLayout =
    box(LinearLayout.HORIZONTAL, 0, gapDp) { gravity = Gravity.CENTER_VERTICAL; build() }

private fun Context.box(dir: Int, padDp: Int, gapDp: Int, build: LinearLayout.() -> Unit) = LinearLayout(this).apply {
    orientation = dir
    if (padDp > 0) setPadding(dpi(padDp), dpi(padDp), dpi(padDp), dpi(padDp))
    if (gapDp > 0) {
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(dpi(gapDp), dpi(gapDp)); setColor(0) }
    }
    build()
}

fun Context.divider(): View = View(this).apply { setBackgroundColor(Pal.LINE); layoutParams = lp(MATCH, max(1, dpi(1) / 2)) }

// ---------------------------------------------------------------------- glass surfaces

/** Gives [this] a glass background; its shadow comes from the same outline. */
fun <T : View> T.glass(b: Backdrop, radiusDp: Float = 26f, tint: Int = Pal.GLASS, liftDp: Float = 6f): T = apply {
    background = GlassDrawable(this, b, dp(radiusDp), tint)
    elevation = dp(liftDp)
    if (Build.VERSION.SDK_INT >= 28) { outlineSpotShadowColor = 0xFF020A20.toInt(); outlineAmbientShadowColor = 0xFF020A20.toInt() }
}

/** Glass gives a little under the finger and springs back. */
@SuppressLint("ClickableViewAccessibility")
fun <T : View> T.springy(onClick: (View) -> Unit): T = apply {
    isClickable = true
    setOnClickListener(onClick)
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(110).setInterpolator(null).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(OvershootInterpolator(3.2f)).start()
        }
        false
    }
}

/** Capsule button. */
fun Context.glassButton(b: Backdrop, label: String, ico: Ico? = null, tint: Int = Pal.GLASS, color: Int = Pal.TEXT, heightDp: Int = 50, onClick: (View) -> Unit): LinearLayout =
    hbox(8) {
        gravity = Gravity.CENTER
        setPadding(dpi(20), 0, dpi(20), 0)
        minimumHeight = dpi(heightDp)
        glass(b, 99f, tint)
        if (ico != null) addView(icon(ico, 20, color))
        addView(text(label, 16f, color, bold = true).apply { maxLines = 1 })
        contentDescription = label
        springy(onClick)
    }

/** Round icon button. */
fun Context.glassIcon(b: Backdrop, ico: Ico, desc: String, sizeDp: Int = 46, tint: Int = Pal.GLASS, color: Int = Pal.TEXT, onClick: (View) -> Unit): ImageView =
    icon(ico, sizeDp, color).apply {
        val p = dpi(sizeDp) * 27 / 100
        setPadding(p, p, p, p)
        contentDescription = desc
        glass(b, 99f, tint)
        springy(onClick)
    }

/** Small capsule for use inside a glass surface, where more glass would only add noise. */
fun Context.softButton(label: String, onClick: (View) -> Unit): TextView = text(label, 14f, Pal.TEXT, bold = true).apply {
    gravity = Gravity.CENTER
    setPadding(dpi(16), 0, dpi(16), 0)
    minHeight = dpi(36)
    background = pressable(round(0x2EFFFFFF, 99f), 99f)
    setOnClickListener(onClick)
}

/** Live numbers of a mode; keeps its views so frequent updates don't rebuild anything. */
class Counters(private val c: Context, private val mode: Mode, private val sizeSp: Float) {
    private val nums = ArrayList<TextView>()
    val view: LinearLayout = c.hbox(8) {
        Telemetry().counters(mode).forEach { (k, _) ->
            addView(c.vbox(gapDp = 3) {
                val n = c.text("0", sizeSp, Pal.TEXT, bold = true)
                nums += n
                addView(n); addView(c.text(k, 12.5f, Pal.SUB).apply { maxLines = 1 })
            }, lp(0, WRAP, 1f))
        }
    }
    fun update(t: Telemetry) = t.counters(mode).forEachIndexed { i, (_, v) -> nums[i].text = "$v" }
}

// ---------------------------------------------------------------------- liquid controls

/**
 * Row of choices under one drop of glass. Tap a choice or drag the drop; it stretches on the way like
 * liquid. Used for the tab bar (icons) and for short pickers (labels only).
 */
@SuppressLint("ViewConstructor")
class LiquidBar(ctx: Context, private val items: List<Pair<Ico?, String>>, selected: Int, private val inset: Float, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    private var cur = selected
    private var left = selected.toFloat()
    private var right = selected.toFloat()
    private var grow = 0f
    private var anim: ValueAnimator? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var dragging = false

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        items.forEachIndexed { i, (ico, s) ->
            addView(ctx.vbox(gapDp = 3) {
                gravity = Gravity.CENTER
                if (ico != null) addView(ctx.icon(ico, 24))
                addView(ctx.text(s, if (ico != null) 11f else 14.5f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1 }, lp(MATCH, WRAP))
                contentDescription = s
                isClickable = true
                setOnClickListener { pick(i) } // reached by accessibility services; fingers go to onTouchEvent
            }, lp(0, MATCH, 1f))
        }
        paintItems()
    }

    private fun paintItems() { for (i in items.indices) getChildAt(i).let { it.alpha = if (i == cur) 1f else 0.72f; it.isSelected = i == cur } }

    /** Moves the drop without reporting a pick. */
    fun select(i: Int) { if (i != cur) { cur = i; paintItems() }; settle() }

    private fun pick(i: Int) {
        val changed = i != cur
        select(i)
        if (changed) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick(i) }
    }

    private fun settle() {
        anim?.cancel()
        val l0 = left; val r0 = right; val g0 = grow; val to = cur.toFloat()
        if (l0 == to && r0 == to && g0 == 0f) return
        val spring = OvershootInterpolator(1.1f)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 430; interpolator = null
            addUpdateListener {
                val t = it.animatedFraction
                val lead = spring.getInterpolation(min(1f, t * 1.55f)); val trail = spring.getInterpolation(t)
                val goingRight = to > l0
                left = l0 + (to - l0) * (if (goingRight) trail else lead)
                right = r0 + (to - r0) * (if (goingRight) lead else trail)
                grow = g0 * (1 - t)
                invalidate()
            }
            start()
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val w = (width - 2 * inset) / items.size
        val at = ((e.x - inset) / w - 0.5f).coerceIn(0f, items.size - 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; if (at.roundToInt() == cur) { grow = 1f; invalidate() } }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop) { dragging = true; anim?.cancel(); parent.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    val v = at - left
                    left = at - max(0f, v) * 0.5f; right = at - min(0f, v) * 0.5f; grow = 1f
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> pick(at.roundToInt())
            MotionEvent.ACTION_CANCEL -> settle()
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val w = (width - 2 * inset) / items.size
        val g = grow * dp(3f)
        r.set(inset + left * w - g, inset - g, inset + (right + 1) * w + g, height - inset + g)
        val rad = r.height() / 2
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, 0x4DFFFFFF, 0x26FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1f)
        p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, intArrayOf(0xCCFFFFFF.toInt(), 0x33FFFFFF, 0x80FFFFFF.toInt()), null, Shader.TileMode.CLAMP)
        r.inset(dp(0.5f), dp(0.5f))
        c.drawRoundRect(r, rad, rad, p)
    }
}

/** Switch with a wide drop as its thumb. */
@SuppressLint("ViewConstructor")
class LiquidSwitch(ctx: Context, on: Boolean, private val onChange: (Boolean) -> Unit) : View(ctx) {
    var isOn = on
        private set
    private var t = if (on) 1f else 0f
    private var squash = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(ctx.dp(3f), 0f, ctx.dp(1f), 0x55000A20) }
    private val r = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; layoutParams = lp(ctx.dpi(62), ctx.dpi(30)) }

    fun toggle() {
        isOn = !isOn
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val from = t; val to = if (isOn) 1f else 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = null
            addUpdateListener {
                val f = it.animatedFraction
                t = from + (to - from) * OvershootInterpolator(1.3f).getInterpolation(f)
                squash = 4 * f * (1 - f)
                invalidate()
            }
            start()
        }
        onChange(isOn)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        r.set(0f, 0f, w, h)
        p.color = Pal.mix(0x40FFFFFF, Pal.GREEN, t.coerceIn(0f, 1f))
        c.drawRoundRect(r, h / 2, h / 2, p)
        val m = dp(2.5f)
        val tw = dp(36f) + squash * dp(5f)
        val x = m + (w - 2 * m - tw) * t.coerceIn(-0.03f, 1.03f)
        val sq = squash * dp(1.5f)
        r.set(x, m + sq, x + tw, h - m - sq)
        shade.color = Color.WHITE
        c.drawRoundRect(r, r.height() / 2, r.height() / 2, shade)
    }
}

/** Whole row toggles. */
fun Context.switchRow(title: String, value: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
    val sw = LiquidSwitch(this, value, onChange)
    return hbox(12) {
        minimumHeight = dpi(48)
        contentDescription = title
        isClickable = true
        setOnClickListener { sw.toggle() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Switch::class.java.name
                info.isCheckable = true
                info.isChecked = sw.isOn
            }
        }
        addView(text(title, 16f), lp(0, WRAP, 1f))
        addView(sw)
    }
}

/** Value with − | + in one capsule; holding a side keeps counting, faster and faster. */
@SuppressLint("ClickableViewAccessibility")
fun Context.stepper(title: String, value: Int, min: Int, max: Int, step: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
    var v = value
    val label = text(fmt(v), 16f, Pal.SUB).apply { maxLines = 1 }
    val sides = ArrayList<ImageView>()
    fun paint() { sides[0].alpha = if (v > min) 1f else 0.35f; sides[1].alpha = if (v < max) 1f else 0.35f }
    fun bump(d: Int): Boolean {
        val nv = (v + d).coerceIn(min, max)
        if (nv == v) return false
        v = nv; label.text = fmt(v); paint(); onChange(v)
        return true
    }
    fun side(ico: Ico, d: Int, desc: String) = icon(ico, 20).apply {
        setPadding(dpi(14), dpi(8), dpi(14), dpi(8))
        contentDescription = "$desc $title"
        background = pressable(null, 99f)
        setOnClickListener { bump(d) }
        var wait = 0L
        val rep = object : Runnable { override fun run() { if (isPressed && bump(d)) { wait = max(45L, wait * 4 / 5); postDelayed(this, wait) } } }
        setOnLongClickListener { wait = 180L; post(rep); true }
    }
    sides += side(Ico.MINUS, -step, "Giảm"); sides += side(Ico.PLUS, step, "Tăng")
    paint()
    return hbox(12) {
        minimumHeight = dpi(48)
        addView(text(title, 16f), lp(0, WRAP, 1f))
        addView(label)
        addView(hbox {
            background = round(0x2EFFFFFF, 99f)
            addView(sides[0], lp(dpi(48), dpi(36)))
            addView(View(context).apply { setBackgroundColor(Pal.LINE) }, lp(dpi(1), dpi(18)))
            addView(sides[1], lp(dpi(48), dpi(36)))
        })
    }
}

/** Short single choice. */
fun Context.segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): View =
    LiquidBar(this, options.map { null to it }, selected, dp(3f), onPick).apply {
        background = round(Pal.WELL, 99f)
        layoutParams = lp(MATCH, dpi(42))
    }

/** Longer single choice: a list with a tick. */
fun Context.choiceList(options: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
    var cur = selected
    val ticks = ArrayList<View>()
    fun paint() = ticks.forEachIndexed { i, t -> t.visibility = if (i == cur) View.VISIBLE else View.INVISIBLE; (t.parent as? View)?.isSelected = i == cur }
    return vbox {
        options.forEachIndexed { i, s ->
            if (i > 0) addView(divider())
            addView(hbox(12) {
                minimumHeight = dpi(48)
                addView(text(s, 16f), lp(0, WRAP, 1f))
                addView(icon(Ico.CHECK, 22, Pal.CYAN).also { ticks += it })
                setOnClickListener { if (cur != i) { cur = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); paint(); onPick(i) } }
            })
        }
        paint()
    }
}

// ---------------------------------------------------------------------- dialogs

class SheetAction(val label: String, val primary: Boolean = false, val run: () -> Unit = {})

/** Dialog on a pane of glass over the blurred screen it was opened from. */
fun glassSheet(over: View, title: String, body: View?, actions: List<SheetAction>, cancelable: Boolean = true): Dialog {
    val c = over.context
    val b = screenBackdrop(snapshot(over), over.width)
    val dlg = Dialog(c, android.R.style.Theme_Translucent_NoTitleBar)
    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val card = c.vbox(padDp = 22, gapDp = 18) {
        glass(b, 32f, liftDp = 20f)
        isClickable = true
        addView(c.text(title, 20f, bold = true))
        if (body != null) addView(body, lp(MATCH, WRAP, 1f))
        if (actions.isNotEmpty()) addView(c.hbox(10) {
            actions.forEach { a ->
                addView(c.text(a.label, 16f, if (a.primary) Pal.INK else Pal.TEXT, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = c.pressable(c.round(if (a.primary) Pal.CYAN else 0x2EFFFFFF, 99f), 99f)
                    springy { dlg.dismiss(); a.run() }
                }, lp(0, dpi(48), 1f))
            }
        })
    }
    val root = FrameLayout(c).apply {
        setBackgroundColor(0x66020A20)
        setPadding(dpi(24), dpi(48), dpi(24), dpi(32))
        fitsSystemWindows = false
        if (cancelable) setOnClickListener { dlg.dismiss() }
        addView(card, FrameLayout.LayoutParams(min(over.width - dpi(48), dpi(420)), WRAP, Gravity.CENTER))
    }
    dlg.setCancelable(cancelable)
    dlg.setContentView(root)
    dlg.window?.apply {
        setBackgroundDrawable(ColorDrawable(0))
        setLayout(MATCH, MATCH)
        addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        statusBarColor = 0; navigationBarColor = 0
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
        if (Build.VERSION.SDK_INT >= 28) attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        @Suppress("DEPRECATION") setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    dlg.show()
    root.alpha = 0f; root.animate().alpha(1f).setDuration(160).start()
    card.scaleX = 0.9f; card.scaleY = 0.9f
    card.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(OvershootInterpolator(1.2f)).setUpdateListener { card.invalidate() }.start() // the glass follows its place on screen
    return dlg
}

/** ScrollView whose content melts away under the status bar instead of colliding with it. */
@SuppressLint("ViewConstructor")
class MeltScroll(ctx: Context, topInset: Int) : ScrollView(ctx) {
    init {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(topInset + ctx.dpi(14))
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = OVER_SCROLL_NEVER
    }
    override fun getBottomFadingEdgeStrength() = 0f
    override fun getSolidColor() = 0
}
