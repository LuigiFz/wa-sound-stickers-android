package com.luigi.wasoundstickers

import kotlin.math.max
import kotlin.math.min

/**
 * Recorte libre en fracciones (0..1) del fotograma ya orientado. El sticker es siempre cuadrado:
 * el recorte se encaja en él y, si no es cuadrado, sobran bordes transparentes.
 *
 * Después se aplica al cuadrado [mirror] (espejo horizontal) y luego [turns] × 90° a la derecha,
 * en ese orden, igual que hace una View con scaleX y rotation.
 */
data class Crop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val turns: Int = 0,
    val mirror: Boolean = false
) {

    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** Gira 90° a la derecha tal como se ve. */
    fun rotatedRight(): Crop = copy(turns = (turns + 1) % 4)

    /**
     * Voltea en horizontal tal como se ve, con el giro ya aplicado: espejo·giro(θ) = giro(−θ)·espejo,
     * así que cambia el espejo e invierte el giro.
     */
    fun flipped(): Crop = copy(turns = (4 - turns) % 4, mirror = !mirror)

    /** El recorte de [frame] con el giro y el espejo de este. */
    fun withFrameOf(frame: Crop): Crop = frame.copy(turns = turns, mirror = mirror)

    /** Desplaza sin cambiar el tamaño, sin salirse del fotograma. */
    fun moved(dx: Float, dy: Float): Crop {
        val l = (left + dx).coerceIn(0f, 1f - width)
        val t = (top + dy).coerceIn(0f, 1f - height)
        return copy(left = l, top = t, right = l + width, bottom = t + height)
    }

    /** Zoom (factor < 1 acerca) alrededor del centro del recorte, manteniendo la proporción si cabe. */
    fun scaled(factor: Float): Crop {
        val f = factor.coerceIn(max(MIN / width, MIN / height), min(1f / width, 1f / height))
        val w = width * f
        val h = height * f
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        return copy(left = cx - w / 2f, top = cy - h / 2f, right = cx + w / 2f, bottom = cy + h / 2f).moved(0f, 0f)
    }

    /** Recorte libre: lleva una esquina (0 ↖, 1 ↗, 2 ↘, 3 ↙) a (x, y); la opuesta no se mueve. */
    fun withCorner(corner: Int, x: Float, y: Float): Crop {
        val cx = x.coerceIn(0f, 1f)
        val cy = y.coerceIn(0f, 1f)
        val leftSide = corner == 0 || corner == 3
        val topSide = corner == 0 || corner == 1
        val l = if (leftSide) min(cx, right - MIN) else left
        val r = if (leftSide) right else max(cx, left + MIN)
        val t = if (topSide) min(cy, bottom - MIN) else top
        val b = if (topSide) bottom else max(cy, top + MIN)
        return copy(left = l, top = t, right = r, bottom = b)
    }

    companion object {
        /** Lado mínimo del recorte (fracción del fotograma). */
        const val MIN = 0.08f
        val FULL = Crop(0f, 0f, 1f, 1f)

        /** El cuadrado centrado más grande que cabe en un fotograma de w×h. */
        fun centeredSquare(w: Int, h: Int): Crop {
            if (w <= 0 || h <= 0 || w == h) return FULL
            return if (w > h) {
                val fw = h.toFloat() / w
                Crop((1f - fw) / 2f, 0f, (1f + fw) / 2f, 1f)
            } else {
                val fh = w.toFloat() / h
                Crop(0f, (1f - fh) / 2f, 1f, (1f + fh) / 2f)
            }
        }

        /**
         * Dónde cae el recorte dentro del sticker de [side]: (izq, arriba, ancho, alto) en px.
         * [w]×[h] es el tamaño del fotograma en píxeles.
         */
        fun placement(crop: Crop, w: Int, h: Int, side: Int): FloatArray {
            val cw = crop.width * w
            val ch = crop.height * h
            val scale = side / max(cw, ch).coerceAtLeast(1e-3f)
            val dw = cw * scale
            val dh = ch * scale
            return floatArrayOf((side - dw) / 2f, (side - dh) / 2f, dw, dh)
        }
    }
}
