package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Capa sobre el editor con el texto del sticker, en el cuadrado del sticker tal como se ve.
 * Con la herramienta Texto abierta ([editing]) el texto se arrastra y se pellizca; si no, solo
 * reacciona al tocar encima del texto (para abrir la herramienta) y deja pasar el resto al encuadre.
 */
class StickerTextOverlay @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var text: StickerText? = null
        set(value) {
            field = value
            invalidate()
        }

    var editing = false
        set(value) {
            field = value
            invalidate()
        }

    /** Posición o tamaño cambiados con el dedo. */
    var onChange: ((StickerText) -> Unit)? = null

    /** Toque sin arrastrar sobre el texto. */
    var onTap: (() -> Unit)? = null

    private val area = RectF()
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var scaled = false

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val t = text ?: return false
            scaled = true
            val size = (t.size * detector.scaleFactor).coerceIn(StickerText.MIN_SIZE, StickerText.MAX_SIZE)
            publish(t.copy(size = size))
            return true
        }
    })

    /** Cuadrado del sticker en coordenadas de esta capa. */
    fun setArea(square: RectF) {
        if (square == area) return
        area.set(square)
        invalidate()
    }

    private val placeholderText = context.getString(R.string.type_your_text)

    /** Lo que se ve: el texto, o una muestra mientras se edita vacío. */
    private fun shown(): StickerText? {
        val t = text ?: return null
        return when {
            !t.isEmpty -> t
            editing -> t.copy(text = placeholderText)
            else -> null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val t = shown() ?: return
        if (area.isEmpty) return
        canvas.save()
        canvas.translate(area.left, area.top)
        val placeholder = text?.isEmpty == true
        if (placeholder) canvas.saveLayerAlpha(0f, 0f, area.width(), area.height(), PLACEHOLDER_ALPHA)
        t.draw(canvas, area.width())
        if (placeholder) canvas.restore()
        if (editing) {
            t.bounds(area.width())?.let {
                it.inset(-3f * density, -3f * density)
                canvas.drawRoundRect(it, 6f * density, 6f * density, framePaint)
            }
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val t = text ?: return false
        if (area.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!editing && !hit(event.x, event.y)) return false
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                moved = false
                scaled = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // Al poner o quitar un dedo, se sigue desde el dedo que queda: sin saltos.
                val keep = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
                lastX = event.getX(keep)
                lastY = event.getY(keep)
            }
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1 && !scaler.isInProgress) {
                if (!moved && hypot(event.x - downX, event.y - downY) > slop) moved = true
                if (moved) {
                    val side = area.width()
                    val current = text ?: t
                    publish(
                        current.copy(
                            centerX = current.centerX + (event.x - lastX) / side,
                            centerY = current.centerY + (event.y - lastY) / side
                        )
                    )
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved && !scaled) onTap?.invoke()
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        scaler.onTouchEvent(event)
        return true
    }

    private fun hit(x: Float, y: Float): Boolean {
        val box = shown()?.bounds(area.width()) ?: return false
        box.offset(area.left, area.top)
        box.inset(-slop, -slop)
        return box.contains(x, y)
    }

    /** Ajusta el centro a donde de verdad queda el texto (no se sale del sticker) y avisa. */
    private fun publish(next: StickerText) {
        val shownNext = if (next.isEmpty) next.copy(text = placeholderText) else next
        val fitted = shownNext.bounds(1f)?.let { next.copy(centerX = it.centerX(), centerY = it.centerY()) } ?: next
        text = fitted
        onChange?.invoke(fitted)
    }

    private companion object {
        const val PLACEHOLDER_ALPHA = 140
    }
}
