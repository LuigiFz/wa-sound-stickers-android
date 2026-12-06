package com.luigi.wasoundstickers

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/** «Border beam»: un haz de luz que recorre el borde redondeado sin parar (para «procesando»). */
class BorderBeamDrawable(
    private val cornerRadius: Float,
    strokeWidth: Float,
    accent: Int
) : Drawable(), Animatable {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.strokeWidth = strokeWidth
    }
    private val colors = intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, accent, Color.WHITE, Color.TRANSPARENT)
    private val stops = floatArrayOf(0f, 0.55f, 0.85f, 0.95f, 1f)
    private val rect = RectF()
    private val rotation = Matrix()
    private var angle = 0f
    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val inset = paint.strokeWidth / 2f
        rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        val shader = SweepGradient(rect.centerX(), rect.centerY(), colors, stops)
        rotation.setRotate(angle, rect.centerX(), rect.centerY())
        shader.setLocalMatrix(rotation)
        paint.shader = shader
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
    }

    override fun start() { if (!animator.isStarted) animator.start() }
    override fun stop() { animator.cancel() }
    override fun isRunning(): Boolean = animator.isRunning
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
