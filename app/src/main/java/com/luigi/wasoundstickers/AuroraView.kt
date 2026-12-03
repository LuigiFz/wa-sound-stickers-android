package com.luigi.wasoundstickers

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fondo "aurora" muy sutil: tres manchas de color que se desplazan lentamente.
 * Da la sensación de cristal líquido sin coste de blur en tiempo real.
 */
class AuroraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 28000
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isInEditMode && !animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xFF05070A.toInt())

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val angle = (phase * 2f * PI).toFloat()

        blob(
            canvas,
            w * (0.16f + 0.07f * sin(angle)),
            h * (0.10f + 0.05f * cos(angle * 0.8f)),
            w * 0.78f,
            0x3330D158
        )
        blob(
            canvas,
            w * (0.96f + 0.06f * cos(angle + 1.4f)),
            h * (0.36f + 0.07f * sin(angle + 0.7f)),
            w * 0.82f,
            0x2A0A84FF
        )
        blob(
            canvas,
            w * (0.48f + 0.12f * sin(angle + 2.1f)),
            h * (0.96f + 0.04f * cos(angle + 2.7f)),
            w * 0.92f,
            0x2425D3C0
        )
        blob(canvas, w * 0.5f, -h * 0.08f, w * 0.9f, 0x12FFFFFF)

        // Viñeta suave para que el contenido central respire.
        paint.shader = RadialGradient(
            w * 0.5f, h * 0.42f, h * 0.78f,
            intArrayOf(0x00000000, 0x55000000),
            floatArrayOf(0.35f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    private fun blob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        if (radius <= 0f) return
        paint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(color, color and 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
    }
}
