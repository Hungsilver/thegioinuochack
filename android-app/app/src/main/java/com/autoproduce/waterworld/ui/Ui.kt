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
