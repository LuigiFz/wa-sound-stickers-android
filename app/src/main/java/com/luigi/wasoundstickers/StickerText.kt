package com.luigi.wasoundstickers

import androidx.annotation.StringRes
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.max
import kotlin.math.min

/**
 * Texto encima del sticker. Se coloca por su centro (fracciones del lado) y se dibuja igual en el
 * sticker final y en la vista previa del editor.
 */
data class StickerText(
    val text: String,
    val font: Font = Font.BLOCK,
    val color: Int = Color.WHITE,
    val style: Style = Style.OUTLINE,
    /** Centro del texto, como fracción del lado (0..1). */
    val centerX: Float = 0.5f,
    val centerY: Float = DEFAULT_CENTER_Y,
    /** Altura de letra como fracción del lado del sticker. */
    val size: Float = DEFAULT_SIZE
) {
    /** Familias del sistema: sin descargar ni empaquetar fuentes. Si falta una, Android usa la normal. */
    enum class Font(@StringRes val label: Int, private val family: String, private val weight: Int) {
        BLOCK(R.string.font_block, "sans-serif-black", Typeface.NORMAL),
        CLASSIC(R.string.font_classic, "serif", Typeface.BOLD),
        NARROW(R.string.font_narrow, "sans-serif-condensed", Typeface.BOLD),
        TYPEWRITER(R.string.font_typewriter, "monospace", Typeface.BOLD),
        SCRIPT(R.string.font_script, "cursive", Typeface.BOLD),
        COMIC(R.string.font_comic, "casual", Typeface.BOLD);

        val typeface: Typeface get() = Typeface.create(family, weight)
    }

    enum class Style(@StringRes val label: Int) {
        OUTLINE(R.string.style_outline),
        BOX(R.string.style_box),
        SHADOW(R.string.style_shadow),
        PLAIN(R.string.style_plain)
    }

    val isEmpty: Boolean get() = text.isBlank()

    /** Texto maquetado a [LAYOUT_SIDE]; [left]/[top] colocan el maquetado dentro del cuadrado. */
    private class Laid(val layout: StaticLayout, val paint: TextPaint, val left: Float, val top: Float, val box: RectF)

    private fun lay(): Laid? {
        val content = text.trim()
        if (content.isEmpty()) return null
        val side = LAYOUT_SIDE
        val width = (side * WRAP).toInt()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font.typeface
            textSize = side * size.coerceIn(MIN_SIZE, MAX_SIZE)
        }
        var layout = build(content, paint, width)
        // Si no cabe en el cuadrado, se encoge en vez de cortarse.
        while (layout.height > side * WRAP && paint.textSize > side * MIN_SIZE) {
            paint.textSize *= SHRINK
            layout = build(content, paint, width)
        }
        var inkLeft = Float.MAX_VALUE
        var inkRight = 0f
        for (i in 0 until layout.lineCount) {
            inkLeft = min(inkLeft, layout.getLineLeft(i))
            inkRight = max(inkRight, layout.getLineRight(i))
        }
        val pad = paint.textSize * PAD
        val inkW = inkRight - inkLeft + 2 * pad
        val inkH = layout.height + 2 * pad
        // El centro se limita para que el texto no se salga del sticker.
        val cx = (centerX * side).coerceIn(inkW / 2f, max(inkW / 2f, side - inkW / 2f))
        val cy = (centerY * side).coerceIn(inkH / 2f, max(inkH / 2f, side - inkH / 2f))
        val left = cx - (inkLeft + inkRight) / 2f
        val top = cy - layout.height / 2f
        val box = RectF(left + inkLeft - pad, top - pad, left + inkRight + pad, top + layout.height + pad)
        return Laid(layout, paint, left, top, box)
    }

    /** Caja que ocupa el texto en un cuadrado de lado [side] (para tocarlo y marcarlo en el editor). */
    fun bounds(side: Float): RectF? = lay()?.box?.let {
        val k = side / LAYOUT_SIDE
        RectF(it.left * k, it.top * k, it.right * k, it.bottom * k)
    }

    /**
     * Dibuja el texto en un cuadrado de lado [scaledSide] con origen en (0, 0) del lienzo.
     * Se maqueta siempre a [LAYOUT_SIDE] y se escala: los saltos de línea de la vista previa
     * son los mismos que los del sticker.
     */
    fun draw(canvas: Canvas, scaledSide: Float) {
        if (scaledSide <= 0f) return
        val laid = lay() ?: return
        val paint = laid.paint
        val layout = laid.layout
        canvas.save()
        canvas.scale(scaledSide / LAYOUT_SIDE, scaledSide / LAYOUT_SIDE)
        canvas.translate(laid.left, laid.top)
        val contrast = contrastColor()
        when (style) {
            Style.OUTLINE -> {
                // StaticLayout dibuja con este mismo paint: primero el contorno y encima el relleno.
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = max(1f, paint.textSize * OUTLINE)
                paint.color = contrast
                layout.draw(canvas)
                paint.style = Paint.Style.FILL
            }
            Style.BOX -> drawLineBoxes(canvas, layout, paint.textSize, contrast)
            Style.SHADOW -> paint.setShadowLayer(paint.textSize * 0.14f, 0f, paint.textSize * 0.06f, SHADOW_COLOR)
            Style.PLAIN -> Unit
        }
        paint.color = color
        layout.draw(canvas)
        canvas.restore()
    }

    /** Sobre un cuadro ya hecho del sticker (mutable, cuadrado). */
    fun drawOn(frame: Bitmap) = draw(Canvas(frame), frame.width.toFloat())

    /** Fondo redondeado detrás de cada línea, como los textos de las historias. */
    private fun drawLineBoxes(canvas: Canvas, layout: StaticLayout, textSize: Float, fill: Int) {
        val padX = textSize * 0.28f
        val padY = textSize * 0.06f
        val radius = textSize * 0.22f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
        for (i in 0 until layout.lineCount) {
            if (layout.getLineRight(i) <= layout.getLineLeft(i)) continue
            canvas.drawRoundRect(
                layout.getLineLeft(i) - padX, layout.getLineTop(i) - padY,
                layout.getLineRight(i) + padX, layout.getLineBottom(i) + padY,
                radius, radius, paint
            )
        }
    }

    private fun build(content: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(content, 0, content.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

    /** Negro tras colores claros y blanco tras oscuros: el texto se lee sobre cualquier vídeo. */
    private fun contrastColor(): Int {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255
        return if (luminance > 0.35) Color.BLACK else Color.WHITE
    }

    companion object {
        const val DEFAULT_SIZE = 0.13f
        const val DEFAULT_CENTER_Y = 0.8f
        const val MIN_SIZE = 0.05f
        const val MAX_SIZE = 0.3f
        private const val LAYOUT_SIDE = 512f
        private const val WRAP = 0.9f
        private const val SHRINK = 0.9f
        private const val OUTLINE = 0.16f
        private const val PAD = 0.12f
        private const val SHADOW_COLOR = 0xB0000000.toInt()

        val COLORS = intArrayOf(
            Color.WHITE, Color.BLACK, 0xFFFFD60A.toInt(), 0xFF30D158.toInt(),
            0xFFFF453A.toInt(), 0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt()
        )
    }
}
