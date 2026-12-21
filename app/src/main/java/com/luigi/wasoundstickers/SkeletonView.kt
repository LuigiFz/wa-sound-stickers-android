package com.luigi.wasoundstickers

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.max

/**
 * Skeleton de WhatsApp Web: silueta de lista de chats + panel, con pulso y un
 * brillo diagonal que recorre la silueta (shimmer).
 */
class SkeletonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density
    private var pulse = 0.7f
    private var shimmerT = 0f

    private val shimmerShader = LinearGradient(
        0f, 0f, 260f * dp, 260f * dp,
        intArrayOf(0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP
    )
    private val shimmerMatrix = Matrix()

    private val pulseAnimator = ValueAnimator.ofFloat(0.42f, 1f).apply {
        duration = 1100
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            pulse = it.animatedValue as Float
            invalidate()
        }
    }

    private val shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1700
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            shimmerT = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode) return
        if (!pulseAnimator.isStarted) pulseAnimator.start()
        if (!shimmerAnimator.isStarted) shimmerAnimator.start()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator.cancel()
        shimmerAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(0xFF0A1017.toInt())

        val side = w * 0.36f
        paint.color = 0xFF0D141B.toInt()
        canvas.drawRect(0f, 0f, side, h, paint)
        paint.color = 0xFF16222C.toInt()
        canvas.drawRect(side - dp, 0f, side, h, paint)

        val maxDim = max(w, h)
        val offset = (-1.2f + 2.4f * shimmerT) * maxDim
        shimmerMatrix.setTranslate(offset, offset * 0.55f)
        shimmerShader.setLocalMatrix(shimmerMatrix)

        val pad = 16f * dp
        var y = pad + 8f * dp
        var row = 0
        while (y < h - pad && row < 9) {
            circle(canvas, pad + 17f * dp, y + 17f * dp, 17f * dp, 0.20f)
            block(canvas, pad + 44f * dp, y + 8f * dp, side - pad, y + 19f * dp, 7f * dp, 0.18f)
            block(canvas, pad + 44f * dp, y + 25f * dp, side - pad * 2f, y + 33f * dp, 5f * dp, 0.10f)
            y += 52f * dp
            row++
        }

        block(canvas, side + pad, pad, w - pad, pad + 34f * dp, 12f * dp, 0.10f)

        val right = w - pad
        block(canvas, side + pad, pad + 62f * dp, side + (right - side) * 0.58f, pad + 98f * dp, 16f * dp, 0.16f)
        block(canvas, right - (right - side) * 0.5f, pad + 116f * dp, right, pad + 152f * dp, 16f * dp, 0.10f)
        block(canvas, side + pad, pad + 170f * dp, side + (right - side) * 0.46f, pad + 206f * dp, 16f * dp, 0.14f)
        block(canvas, side + pad, pad + 224f * dp, side + (right - side) * 0.62f, pad + 260f * dp, 16f * dp, 0.08f)

        block(canvas, side + pad, h - 54f * dp, right, h - 22f * dp, 16f * dp, 0.09f)

        paint.color = 0xFF8FA3B0.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 11f * dp
        canvas.drawText(context.getString(R.string.connecting_wa), w / 2f, h - 8f * dp, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun circle(canvas: Canvas, cx: Float, cy: Float, radius: Float, alpha: Float) {
        paint.color = color(alpha)
        canvas.drawCircle(cx, cy, radius, paint)
        drawShimmerCircle(canvas, cx, cy, radius)
    }

    private fun block(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        alpha: Float
    ) {
        if (right <= left || bottom <= top) return
        paint.color = color(alpha)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        drawShimmerBlock(canvas, left, top, right, bottom, radius)
    }

    private fun drawShimmerCircle(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        shimmerPaint.shader = shimmerShader
        canvas.drawCircle(cx, cy, radius, shimmerPaint)
        shimmerPaint.shader = null
    }

    private fun drawShimmerBlock(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float
    ) {
        shimmerPaint.shader = shimmerShader
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, shimmerPaint)
        shimmerPaint.shader = null
    }

    private fun color(alpha: Float): Int {
        val a = (255f * alpha * pulse).toInt().coerceIn(0, 255)
        return Color.argb(a, 255, 255, 255)
    }
}
