package com.kadu.ilha

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View

/**
 * "Vidro líquido": preenchimento translúcido em degradê + borda clara que brilha
 * no canto de cima (como no iOS 26/27). Fica bonito sobre o fundo desfocado.
 */
class GlassDrawable(
    private val radius: Float,
    private val base: Int,
    private val strokePx: Float,
    private val topAlpha: Int = 0x30,
    private val bottomAlpha: Int = 0x14,
) : Drawable() {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    private val rect = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rect.set(bounds)
        rect.inset(strokePx / 2f, strokePx / 2f)
        fill.shader = LinearGradient(
            0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            Ui.withAlpha(base, topAlpha), Ui.withAlpha(base, bottomAlpha), Shader.TileMode.CLAMP
        )
        stroke.shader = LinearGradient(
            bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
            intArrayOf(
                Ui.withAlpha(Color.WHITE, 0xA0),
                Ui.withAlpha(Color.WHITE, 0x18),
                Ui.withAlpha(Color.WHITE, 0x10),
                Ui.withAlpha(Color.WHITE, 0x60),
            ),
            floatArrayOf(0f, 0.4f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val r = radius.coerceAtMost(rect.height() / 2f).coerceAtMost(rect.width() / 2f)
        canvas.drawRoundRect(rect, r, r, fill)
        canvas.drawRoundRect(rect, r, r, stroke)
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        val r = radius.coerceAtMost(b.height() / 2f).coerceAtMost(b.width() / 2f)
        outline.setRoundRect(b, r)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Barra grossa vertical estilo iOS (brilho/volume): arraste para cima ou para baixo.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class GlassSlider(
    ctx: Context,
    private val icon: String,
    private val maxValue: Int,
    start: Int,
    fgColor: Int,
    private val onChange: (Int) -> Unit,
) : View(ctx) {

    private var value = start.coerceIn(0, maxValue.coerceAtLeast(1))
    private val radiusPx = ctx.dpf(26f)
    private val glass = GlassDrawable(radiusPx, fgColor, ctx.dpf(1f))
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.withAlpha(Color.WHITE, 0xF2) }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ctx.dpf(22f)
        textAlign = Paint.Align.CENTER
    }
    private val clip = Path()
    private val box = RectF()
    private var downY = 0f
    private var downValue = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        glass.setBounds(0, 0, w, h)
        box.set(0f, 0f, w.toFloat(), h.toFloat())
        val r = radiusPx.coerceAtMost(w / 2f)
        clip.reset()
        clip.addRoundRect(box, r, r, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        glass.draw(canvas)
        val frac = value.toFloat() / maxValue.coerceAtLeast(1)
        val top = height * (1f - frac)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), fillPaint)
        canvas.restore()
        val y = height - ctx().dpf(18f)
        canvas.drawText(icon, width / 2f, y, iconPaint)
    }

    private fun ctx() = context

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downY = event.y
                downValue = value
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val delta = ((downY - event.y) / height.coerceAtLeast(1)) * maxValue
                val nv = (downValue + delta).toInt().coerceIn(0, maxValue)
                if (nv != value) {
                    value = nv
                    invalidate()
                    onChange(nv)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
