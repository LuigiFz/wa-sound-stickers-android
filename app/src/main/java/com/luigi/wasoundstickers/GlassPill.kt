package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * Cápsula de cristal líquido para botones flotantes sobre el vídeo, con el mismo acabado que la
 * lupa en reposo de [LiquidGlassBar]: velo oscuro para que los iconos se lean sobre cualquier
 * fotograma, brillo más claro arriba y canto especular (luz arriba a la izquierda).
 */
class GlassPill @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val shape = Path()
    private val bounds = RectF()
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 0x0B, 0x0E, 0x12) }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = Color.argb(14, 255, 255, 255)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    init {
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = rimPaint.strokeWidth / 2f
        bounds.set(inset, inset, w - inset, h - inset)
        val radius = bounds.width().coerceAtMost(bounds.height()) / 2f
        shape.reset()
        shape.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.argb(46, 255, 255, 255), Color.argb(10, 255, 255, 255), Shader.TileMode.CLAMP
        )
        rimPaint.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.argb(170, 255, 255, 255), Color.argb(25, 255, 255, 255), Color.argb(90, 255, 255, 255)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, veilPaint)
        canvas.drawPath(shape, sheenPaint)
        canvas.drawPath(shape, glowPaint)
        canvas.drawPath(shape, rimPaint)
    }
}
