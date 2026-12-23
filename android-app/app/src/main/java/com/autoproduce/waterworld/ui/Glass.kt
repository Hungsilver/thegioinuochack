package com.autoproduce.waterworld.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.autoproduce.waterworld.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Liquid glass, drawn by hand so it looks the same from Android 8 up (RenderEffect needs 12, AGSL 13):
 * a surface shows a small blurred picture of what is behind it, bent near its edge like a thick lens,
 * then a tint and a light rim.
 */

/** Blurred picture of what lies behind glass, positioned in screen pixels. */
class Backdrop {
    internal var shader: BitmapShader? = null
    internal var scale = 1f
    internal var x0 = 0f
    internal var y0 = 0f

    fun set(small: Bitmap, screenPerPixel: Float, x: Float = 0f, y: Float = 0f) {
        shader = BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        scale = screenPerPixel; x0 = x; y0 = y
    }
}

/** Three box blurs ≈ a gaussian; only ever used on pictures of a few thousand pixels. */
internal fun blur(px: IntArray, w: Int, h: Int, r: Int) {
    val tmp = IntArray(px.size)
    repeat(3) {
        boxPass(px, tmp, w, h, r)  // rows, written transposed
        boxPass(tmp, px, h, w, r)  // columns, transposed back
    }
}

private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
    val n = 2 * r + 1
    for (y in 0 until h) {
        val row = y * w
        var sr = 0; var sg = 0; var sb = 0
        for (i in -r..r) {
            val c = src[row + i.coerceIn(0, w - 1)]
            sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255
        }
        for (x in 0 until w) {
            dst[x * h + y] = (255 shl 24) or (sr / n shl 16) or (sg / n shl 8) or (sb / n)
            val a = src[row + min(x + r + 1, w - 1)]; val b = src[row + max(x - r, 0)]
            sr += (a shr 16 and 255) - (b shr 16 and 255)
            sg += (a shr 8 and 255) - (b shr 8 and 255)
            sb += (a and 255) - (b and 255)
        }
    }
}

private fun Bitmap.blurred(r: Int): Bitmap {
    val px = IntArray(width * height)
    getPixels(px, 0, width, 0, 0, width, height)
    blur(px, width, height, r)
    return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
}

/** Backdrop made from one picture of the whole screen (the game frame, or the app under a dialog). */
fun screenBackdrop(shot: Bitmap, screenW: Int, blurRadius: Int = 3): Backdrop {
    val w = 120
    val small = Bitmap.createScaledBitmap(shot, w, max(1, shot.height * w / shot.width), true)
    return Backdrop().apply { set(small.blurred(blurRadius), screenW / w.toFloat()) }
}

/** Small picture of [v] as it is on screen now. */
fun snapshot(v: View): Bitmap {
    val k = 120f / v.width
    val b = Bitmap.createBitmap(120, max(1, (v.height * k).toInt()), Bitmap.Config.ARGB_8888)
    v.draw(Canvas(b).apply { scale(k, k) })
    return b
}

/**
 * Keeps a [Backdrop] in step with whatever part of [stage] is under [glass], so floating bars bend the
 * content scrolling beneath them. Only invalidates when the picture really changed.
 */
class LiveBackdrop(private val stage: View, private val glass: View) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    val backdrop = Backdrop()
    private var last: IntArray? = null
    private val a = IntArray(2)
    private val b = IntArray(2)

    init { glass.addOnAttachStateChangeListener(this) }

    override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnPreDrawListener(this) }
    override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnPreDrawListener(this) }

    override fun onPreDraw(): Boolean {
        if (glass.width == 0 || !glass.isShown) return true
        glass.getLocationOnScreen(a); stage.getLocationOnScreen(b)
        val pad = 4 * K
        val x = a[0] - pad; val y = a[1] - pad
        val w = ((glass.width + 2 * pad) / K).roundToInt(); val h = ((glass.height + 2 * pad) / K).roundToInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp).apply { scale(1 / K, 1 / K); translate(b[0] - x, b[1] - y) })
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        if (last?.contentEquals(px) == true) return true
        last = px.copyOf()
        blur(px, w, h, 2)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        backdrop.set(bmp, K, x, y)
        glass.invalidate()
        return true
    }

    private companion object { const val K = 7f }
}

/** The glass itself. [host] is the view it is the background of. */
class GlassDrawable(
    private val host: View,
    private val backdrop: Backdrop,
    private val radius: Float,
    wash: Int = Pal.GLASS,
) : Drawable() {
    private val d = host.resources.displayMetrics.density
    private val lens = 14f * d
    private val body = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.35f) })
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val r = RectF()
    private val q = RectF()
    private val m = Matrix()
    private val loc = IntArray(2)
    private var pressed = false

    /** Colour laid over the blurred picture. */
    var wash: Int = wash
        set(v) { if (field != v) { field = v; invalidateSelf() } }

    override fun onBoundsChange(b: android.graphics.Rect) {
        r.set(b)
        // Light from the top left: bright there, a softer return on the opposite corner.
        rim.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xB8FFFFFF.toInt(), 0x38FFFFFF, 0x1CFFFFFF, 0x70FFFFFF), floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        sheen.shader = LinearGradient(0f, r.top, 0f, r.top + min(r.height(), 90 * d), 0x24FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    private fun corner() = min(radius, min(r.width(), r.height()) / 2)

    override fun draw(c: Canvas) {
        val rad = corner()
        val sh = backdrop.shader
        if (sh != null) {
            host.getLocationOnScreen(loc)
            fun aim(bend: Float) {
                m.setScale(backdrop.scale, backdrop.scale)
                m.postTranslate(backdrop.x0 - loc[0], backdrop.y0 - loc[1])
                if (bend > 0f) m.postScale(max(0.35f, 1 - 2 * bend / r.width()), max(0.35f, 1 - 2 * bend / r.height()), r.centerX(), r.centerY())
                sh.setLocalMatrix(m)
                body.shader = sh
            }
            body.style = Paint.Style.FILL
            aim(0f)
            c.drawRoundRect(r, rad, rad, body)
            // Rings bend more and more towards the edge, like the rounded side of a thick lens.
            body.style = Paint.Style.STROKE
            val step = lens / RINGS
            body.strokeWidth = step + 1f
            for (i in RINGS - 1 downTo 0) {
                val inset = (i + 0.5f) * step
                if (inset * 2 >= min(r.width(), r.height())) continue
                val t = 1f - i / RINGS.toFloat()
                aim(lens * 1.6f * t * t)
                q.set(r); q.inset(inset, inset)
                c.drawRoundRect(q, max(0f, rad - inset), max(0f, rad - inset), body)
            }
        }
        fill.color = wash
        c.drawRoundRect(r, rad, rad, fill)
        if (pressed) { fill.color = 0x2EFFFFFF; c.drawRoundRect(r, rad, rad, fill) }
        c.drawRoundRect(r, rad, rad, sheen)
        q.set(r); q.inset(rim.strokeWidth / 2, rim.strokeWidth / 2)
        c.drawRoundRect(q, rad, rad, rim)
    }

    override fun getOutline(o: Outline) { r.set(bounds); o.setRoundRect(bounds, corner()); o.alpha = 0.55f }
    override fun isStateful() = true
    override fun onStateChange(s: IntArray): Boolean {
        val p = android.R.attr.state_pressed in s
        if (p == pressed) return false
        pressed = p; invalidateSelf(); return true
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object { const val RINGS = 6 }
}

/** Glass moves over a fixed picture when its page scrolls: every surface has to look again. */
fun invalidateGlass(v: View) {
    if (v.background is GlassDrawable) v.invalidate()
    if (v is ViewGroup) for (i in 0 until v.childCount) invalidateGlass(v.getChildAt(i))
}

/** Sea light with the tool's own artwork at the top. [calm] = 1 hides the artwork behind its blur. */
@SuppressLint("ViewConstructor")
class Wallpaper(ctx: Context) : View(ctx) {
    val backdrop = Backdrop()
    var calm = 0f
        set(v) { val n = v.coerceIn(0f, 1f); if (n != field) { field = n; invalidate() } }
    private val soft = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private var sea: Bitmap? = null
    private var blurred: Bitmap? = null
    private var hero: Bitmap? = null
    private var heroX = 0f

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0 || h == 0) return
        val sw = 120; val sh = h * sw / w
        sea = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { paintSea(Canvas(it), sw.toFloat(), sh.toFloat()) }
        val art = BitmapFactory.decodeResource(resources, R.drawable.hero_banner)
        val hh = context.dp(268f)
        val k = hh / art.height
        val hw = (art.width * k).toInt()
        // The two figures sit right of the middle of the picture.
        heroX = -((hw - w) * 0.62f)
        hero = Bitmap.createScaledBitmap(art, hw, hh.toInt(), true).copy(Bitmap.Config.ARGB_8888, true).also {
            it.setHasAlpha(true)
            Canvas(it).drawRect(0f, 0f, hw.toFloat(), hh, Paint().apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                shader = LinearGradient(0f, hh * 0.45f, 0f, hh, -0x1000000, 0, Shader.TileMode.CLAMP)
            })
        }
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        blurred = null
        drawAll(Canvas(small).apply { scale(sw / w.toFloat(), sw / w.toFloat()) }, w, h, 0f)
        blurred = small.blurred(4)
        backdrop.set(blurred!!, w / sw.toFloat())
    }

    private fun paintSea(c: Canvas, w: Float, h: Float) {
        val p = Paint(Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0xFF2F86D8.toInt(), 0xFF1B5FAE.toInt(), 0xFF123C82.toInt(), 0xFF0B2156.toInt()), floatArrayOf(0f, 0.3f, 0.62f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        fun glow(x: Float, y: Float, r: Float, col: Int) {
            p.shader = RadialGradient(x * w, y * h, r * w, col, col and 0xFFFFFF, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
        }
        glow(0.05f, 0.34f, 0.70f, 0x99D58BD8.toInt())
        glow(1.00f, 0.46f, 0.75f, 0x9922C7D6.toInt())
        glow(0.15f, 0.72f, 0.70f, 0x774B6BFF)
        glow(0.95f, 0.86f, 0.70f, 0x8814A5A0.toInt())
        glow(0.30f, 1.02f, 0.55f, 0x66B06CE0)
    }

    private fun drawAll(c: Canvas, w: Int, h: Int, calm: Float) {
        val full = RectF(0f, 0f, w.toFloat(), h.toFloat())
        soft.alpha = 255
        sea?.let { c.drawBitmap(it, null, full, soft) }
        if (calm < 1f) hero?.let { c.drawBitmap(it, heroX, 0f, soft) }
        if (calm > 0f) blurred?.let { soft.alpha = (calm * 255).toInt(); c.drawBitmap(it, null, full, soft); c.drawColor(((calm * 0x38).toInt() shl 24) or 0x061434) }
    }

    override fun onDraw(c: Canvas) = drawAll(c, width, height, calm)
}
