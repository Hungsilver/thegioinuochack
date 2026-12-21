package com.autoproduce.waterworld.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.autoproduce.waterworld.data.Mode
import com.autoproduce.waterworld.data.Phase

/** Shared look for the app screens and the floating panel: deep-sea navy, cyan water, harvest gold. */
object Pal {
    val BG = Color.parseColor("#081227")
    val BG2 = Color.parseColor("#0D1B3A")
    val CARD = Color.parseColor("#13254D")
    val CARD_HI = Color.parseColor("#1A3166")
    val LINE = Color.parseColor("#26407A")
    val TEXT = Color.parseColor("#F2F6FF")
    val SUB = Color.parseColor("#9DB0D6")
    val DIM = Color.parseColor("#6A7FA8")
    val CYAN = Color.parseColor("#3CD2FF")
    val GOLD = Color.parseColor("#FFC94A")
    val GREEN = Color.parseColor("#3DDC84")
    val AMBER = Color.parseColor("#FFB13B")
    val RED = Color.parseColor("#FF5C6C")
    val FARM = Color.parseColor("#7BD66A")
    val MERGE = Color.parseColor("#B78CFF")
    val INTEL = Color.parseColor("#38BDF8")
    val SIEGE = Color.parseColor("#FF7A59")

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
}

/** Round tinted badge holding an emoji, used for mode icons everywhere. */
fun Context.iconBadge(m: Mode, sizeDp: Int = 40): TextView = text(m.icon, sizeDp * 0.48f).apply {
    gravity = Gravity.CENTER
    includeFontPadding = false
    background = round(Pal.alpha(Pal.mode(m), 0x33), 999f, Pal.alpha(Pal.mode(m), 0x88), 1f)
    layoutParams = lp(dpi(sizeDp), dpi(sizeDp))
}

/** Title + subtitle on the left, an on/off switch on the right; the whole row toggles. */
fun Context.switchRow(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
    val sw = SwitchCompat(this).apply {
        isChecked = value
        thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Color.WHITE, Pal.SUB))
        trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.GREEN, Pal.LINE))
        setOnCheckedChangeListener { _, v -> onChange(v) }
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    return hbox(12) {
        setPadding(0, dpi(4), 0, dpi(4))
        isClickable = true
        background = ripple(round(Color.TRANSPARENT, 12f))
        setOnClickListener { sw.toggle() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Switch::class.java.name
                info.isCheckable = true
                info.isChecked = sw.isChecked
            }
        }
        addView(vbox(gapDp = 3) {
            addView(text(title, 14.5f, Pal.TEXT, bold = true))
            if (sub != null) addView(text(sub, 12f, Pal.SUB))
        }, lp(0, WRAP, 1f))
        addView(sw, lp(WRAP, WRAP))
    }
}

/** − value + control. */
fun Context.stepper(title: String, sub: String?, value: Int, min: Int, max: Int, step: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
    var v = value
    val label = text(fmt(v), 15f, Pal.TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        minWidth = dpi(68)
        setPadding(dpi(4), 0, dpi(4), 0)
    }
    lateinit var minus: TextView
    lateinit var plus: TextView
    fun paint() {
        minus.alpha = if (v > min) 1f else 0.35f
        plus.alpha = if (v < max) 1f else 0.35f
    }
    fun btn(s: String, d: Int, desc: String) = text(s, 20f, Pal.CYAN, bold = true).apply {
        gravity = Gravity.CENTER
        contentDescription = "$desc $title"
        background = ripple(round(Pal.BG2, 999f, Pal.LINE, 1f))
        setOnClickListener {
            val nv = (v + d).coerceIn(min, max)
            if (nv != v) { v = nv; label.text = fmt(v); paint(); onChange(v) }
        }
    }
    minus = btn("−", -step, "Giảm")
    plus = btn("+", step, "Tăng")
    paint()
    return hbox(8) {
        addView(vbox(gapDp = 3) {
            addView(text(title, 14.5f, Pal.TEXT, bold = true))
            if (sub != null) addView(text(sub, 12f, Pal.SUB))
        }, lp(0, WRAP, 1f))
        addView(minus, lp(dpi(38), dpi(38)))
        addView(label, lp(WRAP, WRAP))
        addView(plus, lp(dpi(38), dpi(38)))
    }
}

/** Single-choice row of equal pills. */
fun Context.segmented(options: List<String>, selected: Int, accent: Int, onPick: (Int) -> Unit): LinearLayout {
    val box = hbox(6) {
        setPadding(dpi(4), dpi(4), dpi(4), dpi(4))
        background = round(Pal.BG2, 999f, Pal.LINE, 1f)
    }
    var cur = selected
    fun paint() {
        for (i in 0 until box.childCount) {
            val t = box.getChildAt(i) as TextView
            val on = i == cur
            t.setTextColor(if (on) Pal.BG else Pal.TEXT)
            t.typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
            t.background = ripple(round(if (on) accent else Color.TRANSPARENT, 999f))
            t.isSelected = on
        }
    }
    options.forEachIndexed { i, s ->
        box.addView(text(s, 13.5f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dpi(9), 0, dpi(9))
            setOnClickListener { if (cur != i) { cur = i; paint(); onPick(i) } }
        }, lp(0, WRAP, 1f))
    }
    paint()
    return box
}

/** Vertical single-choice list (radio style) for options too long for a segmented row. */
fun Context.choiceList(options: List<Pair<String, String?>>, selected: Int, accent: Int, onPick: (Int) -> Unit): LinearLayout {
    val box = vbox(gapDp = 6)
    var cur = selected
    val rows = ArrayList<Triple<LinearLayout, TextView, TextView>>()
    fun paint() = rows.forEachIndexed { i, (row, dot, title) ->
        val on = i == cur
        row.background = ripple(round(if (on) Pal.alpha(accent, 0x22) else Pal.BG2, 14f, if (on) accent else Pal.LINE, 1f))
        dot.text = if (on) "●" else "○"
        dot.setTextColor(if (on) accent else Pal.DIM)
        title.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        row.isSelected = on
    }
    options.forEachIndexed { i, (t, sub) ->
        val dot = text("○", 16f).apply { gravity = Gravity.CENTER }
        val title = text(t, 14f, Pal.TEXT)
        val row = hbox(10) {
            setPadding(dpi(12), dpi(10), dpi(12), dpi(10))
            isClickable = true
            setOnClickListener { if (cur != i) { cur = i; paint(); onPick(i) } }
            addView(dot, lp(dpi(20), WRAP))
            addView(vbox(gapDp = 2) {
                addView(title)
                if (sub != null) addView(text(sub, 11.5f, Pal.SUB))
            }, lp(0, WRAP, 1f))
        }
        rows += Triple(row, dot, title)
        box.addView(row)
    }
    paint()
    return box
}

/** Thin divider line. */
fun Context.divider(): View = View(this).apply {
    setBackgroundColor(Pal.LINE)
    layoutParams = lp(MATCH, 1)
    alpha = 0.6f
}

fun Context.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
fun Context.dpi(v: Int): Int = dp(v.toFloat()).toInt()
fun View.dpi(v: Int): Int = context.dpi(v)

fun Context.round(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp)
        if (strokeDp > 0f) setStroke(dp(strokeDp).toInt().coerceAtLeast(1), strokeColor)
    }

fun Context.ripple(bg: Drawable, rippleColor: Int = 0x33FFFFFF): Drawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null)

fun Context.text(s: CharSequence, sizeSp: Float = 14f, color: Int = Pal.TEXT, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
        setLineSpacing(0f, 1.12f)
    }

fun Context.vbox(padDp: Int = 0, gapDp: Int = 0, build: LinearLayout.() -> Unit = {}): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (padDp > 0) setPadding(dpi(padDp), dpi(padDp), dpi(padDp), dpi(padDp))
        if (gapDp > 0) { showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; dividerDrawable = gap(gapDp) }
        build()
    }

fun Context.hbox(gapDp: Int = 0, build: LinearLayout.() -> Unit = {}): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (gapDp > 0) { showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; dividerDrawable = gap(gapDp) }
        build()
    }

private fun Context.gap(d: Int) = GradientDrawable().apply { setSize(dpi(d), dpi(d)); setColor(Color.TRANSPARENT) }

/** Pill button. */
fun Context.pill(label: CharSequence, fill: Int, textColor: Int = Pal.BG, sizeSp: Float = 15f, onClick: (View) -> Unit): TextView =
    text(label, sizeSp, textColor, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dpi(18), dpi(12), dpi(18), dpi(12))
        background = ripple(round(fill, 999f))
        isClickable = true
        setOnClickListener(onClick)
    }

/** Quiet outlined chip. */
fun Context.chip(label: CharSequence, onClick: (View) -> Unit): TextView =
    text(label, 13f, Pal.TEXT).apply {
        gravity = Gravity.CENTER
        setPadding(dpi(12), dpi(9), dpi(12), dpi(9))
        background = ripple(round(Pal.BG2, 999f, Pal.LINE, 1f))
        isClickable = true
        setOnClickListener(onClick)
    }

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)

const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
