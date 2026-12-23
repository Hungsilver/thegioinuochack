package com.autoproduce.waterworld.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.core.graphics.PathParser
import com.autoproduce.waterworld.data.Mode
import kotlin.math.min

/** One line-icon family on a 24×24 grid, round strokes. */
enum class Ico(d: String, val filled: Boolean = false) {
    HOME("M4 11 L12 4 L20 11 V18.5 A1.5 1.5 0 0 1 18.5 20 H5.5 A1.5 1.5 0 0 1 4 18.5 Z M10 20 V14.5 H14 V20"),
    LOG("M5 6.5 H19 M5 12 H19 M5 17.5 H13"),
    TUNE("M4 7 H13 M18.5 7 H20 M15.8 4.5 A2.5 2.5 0 1 0 15.8 9.5 A2.5 2.5 0 1 0 15.8 4.5 M4 17 H5.5 M11 17 H20 M8.2 14.5 A2.5 2.5 0 1 0 8.2 19.5 A2.5 2.5 0 1 0 8.2 14.5"),
    FARM("M12 21 V10.5 M12 14 C12 9.5 8.5 7 4 7 C4 11.5 7.5 14 12 14 M12 10.5 C12 6.5 15 3.8 20 3.8 C20 8 17 10.5 12 10.5"),
    MERGE("M4 6 A2 2 0 0 1 6 4 H12 A2 2 0 0 1 14 6 V12 A2 2 0 0 1 12 14 H6 A2 2 0 0 1 4 12 Z M10 17 V18 A2 2 0 0 0 12 20 H18 A2 2 0 0 0 20 18 V12 A2 2 0 0 0 18 10 H17"),
    INTEL("M12 3.5 A8.5 8.5 0 1 0 20.5 12 M12 8 A4 4 0 1 0 16 12 M12 12 L18.5 5.5"),
    SIEGE("M5 20 V5 H8.2 V8 H10.4 V5 H13.6 V8 H15.8 V5 H19 V20 Z M10 20 V16.5 A2 2 0 0 1 14 16.5 V20"),
    PLAY("M8.5 5.8 V18.2 L18.5 12 Z", filled = true),
    STOP("M7.5 7.5 H16.5 V16.5 H7.5 Z", filled = true),
    RIGHT("M9.5 5.5 L16 12 L9.5 18.5"),
    LEFT("M14.5 5.5 L8 12 L14.5 18.5"),
    DOWN("M5.5 9 L12 15.5 L18.5 9"),
    ARROW_UP("M12 19 V5.5 M6 11.5 L12 5.5 L18 11.5"),
    ARROW_DOWN("M12 5 V18.5 M6 12.5 L12 18.5 L18 12.5"),
    CHECK("M5 12.5 L10 17.5 L19 7"),
    CLOSE("M6.5 6.5 L17.5 17.5 M17.5 6.5 L6.5 17.5"),
    PLUS("M12 6 V18 M6 12 H18"),
    MINUS("M6 12 H18"),
    COPY("M9.5 8.5 H18 A1.5 1.5 0 0 1 19.5 10 V18.5 A1.5 1.5 0 0 1 18 20 H9.5 A1.5 1.5 0 0 1 8 18.5 V10 A1.5 1.5 0 0 1 9.5 8.5 Z M4.5 15 V5.5 A1.5 1.5 0 0 1 6 4 H15"),
    TRASH("M4.5 7 H19.5 M9.5 7 V4.5 H14.5 V7 M6.5 7 L7.5 20 H16.5 L17.5 7"),
    SHIELD("M12 3 L19 5.8 V11 C19 15.8 16.2 19.2 12 21 C7.8 19.2 5 15.8 5 11 V5.8 Z M9 11.8 L11.2 14 L15.2 9.8"),
    POWER("M12 3.5 V11.5 M7 6.5 A8 8 0 1 0 17 6.5"),
    ALERT("M12 6 V13.2 M12 17.6 V17.7"),
    ;

    val path: android.graphics.Path = PathParser.createPathFromPathData(d)

    companion object {
        fun of(m: Mode): Ico = when (m) {
            Mode.FARM -> FARM
            Mode.MERGE -> MERGE
            Mode.INTEL -> INTEL
            Mode.SIEGE -> SIEGE
            Mode.NONE -> HOME
        }
    }
}

/** Draws [i] centred in a box of [size] px at ([x], [y]). */
fun Canvas.icon(i: Ico, x: Float, y: Float, size: Float, p: Paint) {
    val k = size / 24f
    save()
    translate(x, y); scale(k, k)
    p.style = if (i.filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
    p.strokeWidth = 2f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
    drawPath(i.path, p)
    restore()
}

class IconDrawable(private val ico: Ico, color: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(c: Canvas) {
        val s = min(bounds.width(), bounds.height()).toFloat()
        c.icon(ico, bounds.exactCenterX() - s / 2, bounds.exactCenterY() - s / 2, s, p)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

fun Context.icon(i: Ico, sizeDp: Int = 22, color: Int = Pal.TEXT): ImageView = ImageView(this).apply {
    setImageDrawable(IconDrawable(i, color))
    layoutParams = lp(dpi(sizeDp), dpi(sizeDp))
}

/** App-icon style tile of a mode: its colour lit from above, white glyph. */
private class BadgeDrawable(private val m: Mode, private val d: Float) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val g = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    override fun draw(c: Canvas) {
        val r = RectF(bounds); val rad = r.width() * 0.3f
        val col = Pal.mode(m)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, Pal.mix(col, 0xFFFFFFFF.toInt(), 0.22f), Pal.mix(col, 0xFF061434.toInt(), 0.28f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = d
        p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0xA0FFFFFF.toInt(), 0x10FFFFFF, Shader.TileMode.CLAMP)
        r.inset(d / 2, d / 2)
        c.drawRoundRect(r, rad, rad, p)
        val s = bounds.width() * 0.6f
        c.icon(Ico.of(m), bounds.exactCenterX() - s / 2, bounds.exactCenterY() - s / 2, s, g)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

fun Context.modeBadge(m: Mode, sizeDp: Int): ImageView = ImageView(this).apply {
    setImageDrawable(BadgeDrawable(m, dp(1f)))
    layoutParams = lp(dpi(sizeDp), dpi(sizeDp))
}
