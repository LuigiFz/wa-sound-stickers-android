package com.luigi.wasoundstickers

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fotogramas para la vista previa, extraídos igual que el motor (mismo retriever y rotación),
 * para que lo que se ve aquí coincida con el sticker final. No es thread-safe: usar en un solo hilo.
 */
private class FrameSource(
    private val context: Context,
    private val uri: Uri,
    private val kind: StickerEngine.Kind,
    private val width: Int,
    private val height: Int,
    rotation: Int
) {
    private val rotation = ((rotation % 360) + 360) % 360
    private var retriever: MediaMetadataRetriever? = null
    private var movie: Movie? = null
    private var image: Bitmap? = null

    init {
        when (kind) {
            StickerEngine.Kind.VIDEO -> retriever = MediaMetadataRetriever().apply { setDataSource(context, uri) }
            StickerEngine.Kind.GIF -> {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                movie = bytes?.let { Movie.decodeByteArray(it, 0, it.size) }
            }
            StickerEngine.Kind.IMAGE -> image = decodeImage(720)
        }
    }

    /** exact=false usa el keyframe más cercano (rápido, para miniaturas). */
    fun frameAt(timeMs: Long, maxSide: Int, exact: Boolean): Bitmap? = when (kind) {
        StickerEngine.Kind.VIDEO -> videoFrame(timeMs, maxSide, exact)
        StickerEngine.Kind.GIF -> gifFrame(timeMs, maxSide)
        StickerEngine.Kind.IMAGE -> image
    }

    private fun videoFrame(timeMs: Long, maxSide: Int, exact: Boolean): Bitmap? {
        val r = retriever ?: return null
        val swap = rotation == 90 || rotation == 270
        val displayW = (if (swap) height else width).coerceAtLeast(1)
        val displayH = (if (swap) width else height).coerceAtLeast(1)
        val scale = maxSide.toFloat() / max(displayW, displayH)
        val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val raw = try {
            r.getScaledFrameAtTime(timeMs * 1000, option,
                max(1, (displayW * scale).roundToInt()), max(1, (displayH * scale).roundToInt()))
        } catch (e: Exception) {
            null
        } ?: return null
        val soft = if (raw.config == Bitmap.Config.HARDWARE) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
        return StickerEngine.rotate(soft, rotation)
    }

    private fun gifFrame(timeMs: Long, maxSide: Int): Bitmap? {
        val m = movie ?: return null
        val w = m.width().coerceAtLeast(1)
        val h = m.height().coerceAtLeast(1)
        val scale = min(1f, maxSide.toFloat() / max(w, h))
        val out = Bitmap.createBitmap(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.scale(scale, scale)
        m.setTime((timeMs % m.duration().coerceAtLeast(1)).toInt())
        m.draw(canvas, 0f, 0f)
        return out
    }

    private fun decodeImage(maxSide: Int): Bitmap? {
        var sample = 1
        while (max(width, height) / sample > maxSide * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    fun close() {
        runCatching { retriever?.release() }
        retriever = null
    }
}

/** Muestra el fotograma completo y el cuadrado que acaba en el sticker (Llenar) o el cuadrado con bordes (Encajar). */
class CropPreviewView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var fit: Boolean = false
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.WHITE
    }
    private val checkA = Paint().apply { color = Color.rgb(0x2A, 0x2F, 0x36) }
    private val checkB = Paint().apply { color = Color.rgb(0x1C, 0x20, 0x26) }
    private val dimPath = Path()

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        // Caja en unidades del fotograma: Llenar = fotograma con cuadrado dentro; Encajar = cuadrado con fotograma dentro.
        val q = if (fit) max(w, h) else min(w, h)
        val unionW = if (fit) q else w
        val unionH = if (fit) q else h
        val k = min(width / unionW, height / unionH) * 0.94f
        val ox = (width - unionW * k) / 2f
        val oy = (height - unionH * k) / 2f
        val square = RectF(ox + (unionW - q) / 2f * k, oy + (unionH - q) / 2f * k, 0f, 0f).apply {
            right = left + q * k
            bottom = top + q * k
        }
        val frame = RectF(ox + (unionW - w) / 2f * k, oy + (unionH - h) / 2f * k, 0f, 0f).apply {
            right = left + w * k
            bottom = top + h * k
        }

        if (fit) drawChecker(canvas, square)
        canvas.drawBitmap(bmp, null, frame, bitmapPaint)
        if (!fit) {
            dimPath.reset()
            dimPath.fillType = Path.FillType.EVEN_ODD
            dimPath.addRect(frame, Path.Direction.CW)
            dimPath.addRect(square, Path.Direction.CW)
            canvas.drawPath(dimPath, dimPaint)
        }
        canvas.drawRect(square, strokePaint)
    }

    private fun drawChecker(canvas: Canvas, area: RectF) {
        val cell = 8f * density
        canvas.save()
        canvas.clipRect(area)
        var y = area.top
        var row = 0
        while (y < area.bottom) {
            var x = area.left
            var col = row
            while (x < area.right) {
                canvas.drawRect(x, y, x + cell, y + cell, if (col % 2 == 0) checkA else checkB)
                x += cell
                col++
            }
            y += cell
            row++
        }
        canvas.restore()
    }
}

/** Tira de miniaturas de todo el clip con el tramo elegido resaltado. Arrastrar mueve el tramo. */
class FilmstripView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var onSeek: ((Float) -> Unit)? = null
    private var thumbs: Array<Bitmap?> = emptyArray()
    private var startFrac = 0f
    private var endFrac = 1f

    private val density = resources.displayMetrics.density
    private val corner = 10f * density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val emptyPaint = Paint().apply { color = Color.rgb(0x1C, 0x20, 0x26) }
    private val dimPaint = Paint().apply { color = Color.argb(185, 0, 0, 0) }
    private val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = context.getColor(R.color.green_bright)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.green_bright) }
    private val clip = Path()
    private val src = Rect()
    private val dst = RectF()

    fun reset(count: Int) {
        thumbs = arrayOfNulls(count)
        invalidate()
    }

    fun setThumb(index: Int, bitmap: Bitmap?) {
        if (index in thumbs.indices) {
            thumbs[index] = bitmap
            invalidate()
        }
    }

    fun setRange(start: Float, end: Float) {
        startFrac = start.coerceIn(0f, 1f)
        endFrac = end.coerceIn(startFrac, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (thumbs.isEmpty()) return
        clip.reset()
        clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), corner, corner, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        val cellW = width.toFloat() / thumbs.size
        for ((i, thumb) in thumbs.withIndex()) {
            dst.set(i * cellW, 0f, (i + 1) * cellW, height.toFloat())
            if (thumb == null) {
                canvas.drawRect(dst, emptyPaint)
                continue
            }
            // centerCrop de la miniatura en su celda
            val cellRatio = dst.width() / dst.height()
            val bmpRatio = thumb.width.toFloat() / thumb.height
            if (bmpRatio > cellRatio) {
                val cw = (thumb.height * cellRatio).roundToInt()
                val left = (thumb.width - cw) / 2
                src.set(left, 0, left + cw, thumb.height)
            } else {
                val ch = (thumb.width / cellRatio).roundToInt()
                val top = (thumb.height - ch) / 2
                src.set(0, top, thumb.width, top + ch)
            }
            canvas.drawBitmap(thumb, src, dst, bitmapPaint)
        }
        val sx = startFrac * width
        val ex = endFrac * width
        canvas.drawRect(0f, 0f, sx, height.toFloat(), dimPaint)
        canvas.drawRect(ex, 0f, width.toFloat(), height.toFloat(), dimPaint)
        canvas.restore()

        val inset = rangePaint.strokeWidth / 2f
        canvas.drawRoundRect(sx + inset, inset, max(sx + inset, ex - inset), height - inset, corner / 2, corner / 2, rangePaint)
        val handleW = 4f * density
        canvas.drawRoundRect(sx, 0f, sx + handleW, height.toFloat(), handleW, handleW, handlePaint)
        canvas.drawRoundRect(ex - handleW, 0f, ex, height.toFloat(), handleW, handleW, handlePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val listener = onSeek ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                listener((event.x / width).coerceIn(0f, 1f))
                return true
            }
        }
        return true
    }
}

/**
 * Coordina la vista previa del recorte: fotograma en el inicio, encuadre Llenar/Encajar,
 * texto de relación de aspecto y tira de miniaturas. Todo el acceso a medios va a un hilo propio.
 */
class TrimPreviewController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val box: View,
    private val crop: CropPreviewView,
    private val strip: FilmstripView,
    private val info: TextView
) {
    private companion object {
        const val THUMBS = 8
        const val PREVIEW_SIDE = 720
        const val THUMB_SIDE = 200
        const val DEBOUNCE_MS = 150L
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val worker = executor.asCoroutineDispatcher()
    @Volatile private var source: FrameSource? = null
    private var loadJob: Job? = null
    private var frameJob: Job? = null
    private var kind = StickerEngine.Kind.VIDEO
    private var displayW = 0
    private var displayH = 0
    private var durationMs = 0L
    private var lastStartMs = -1L

    var fit: Boolean = false
        set(value) {
            field = value
            crop.fit = value
            updateInfo()
        }

    fun load(uri: Uri, kind: StickerEngine.Kind, width: Int, height: Int, rotation: Int, durationMs: Long) {
        loadJob?.cancel()
        frameJob?.cancel()
        this.kind = kind
        this.durationMs = durationMs
        val swap = kind == StickerEngine.Kind.VIDEO && (rotation % 180 != 0)
        displayW = if (swap) height else width
        displayH = if (swap) width else height
        lastStartMs = -1L
        crop.bitmap = null
        box.visibility = View.VISIBLE
        strip.visibility = if (kind == StickerEngine.Kind.IMAGE) View.GONE else View.VISIBLE
        strip.reset(if (kind == StickerEngine.Kind.IMAGE) 0 else THUMBS)
        updateInfo()

        loadJob = scope.launch {
            val opened = withContext(worker) {
                source?.close()
                source = null
                runCatching { FrameSource(context, uri, kind, width, height, rotation) }
                    .onFailure { DebugLog.e("vista previa: no se pudo abrir", it) }
                    .getOrNull()
                    .also { source = it }
            } ?: return@launch
            crop.bitmap = withContext(worker) { opened.frameAt(0, PREVIEW_SIDE, exact = true) }
            if (kind == StickerEngine.Kind.IMAGE || durationMs <= 0) return@launch
            for (i in 0 until THUMBS) {
                if (!isActive) return@launch
                val t = ((i + 0.5) * durationMs / THUMBS).toLong()
                strip.setThumb(i, withContext(worker) { opened.frameAt(t, THUMB_SIDE, exact = false) })
            }
        }
    }

    /** Llamar al mover los sliders. */
    fun onTrim(startSec: Float, endSec: Float) {
        if (box.visibility != View.VISIBLE) return
        if (durationMs > 0) strip.setRange(startSec * 1000f / durationMs, endSec * 1000f / durationMs)
        if (kind == StickerEngine.Kind.IMAGE) return
        val startMs = (startSec * 1000).toLong()
        if (startMs == lastStartMs) return
        lastStartMs = startMs
        frameJob?.cancel()
        frameJob = scope.launch {
            delay(DEBOUNCE_MS)
            val current = source ?: return@launch
            val bmp = withContext(worker) { current.frameAt(startMs, PREVIEW_SIDE, exact = true) }
            if (bmp != null && isActive) crop.bitmap = bmp
        }
    }

    private fun updateInfo() {
        if (displayW <= 0 || displayH <= 0) {
            info.text = ""
            return
        }
        val ratio = aspectLabel(displayW, displayH)
        val effect = when {
            abs(displayW - displayH) <= 2 -> "ya es cuadrado: no se recorta nada"
            fit -> if (displayH > displayW) "se añaden bordes transparentes a los lados"
                   else "se añaden bordes transparentes arriba y abajo"
            displayH > displayW -> "se recorta arriba y abajo"
            else -> "se recortan los lados"
        }
        info.text = "$displayW×$displayH · $ratio → sticker 1:1 · $effect"
    }

    fun release() {
        loadJob?.cancel()
        frameJob?.cancel()
        executor.execute { source?.close(); source = null }
        executor.shutdown()
    }
}

/** «9:16», «4:3»… o la proporción decimal si no es una común. */
internal fun aspectLabel(width: Int, height: Int): String {
    val common = listOf(1 to 1, 4 to 3, 3 to 4, 16 to 9, 9 to 16, 3 to 2, 2 to 3, 5 to 4, 4 to 5, 21 to 9, 9 to 21, 2 to 1, 1 to 2)
    val r = width.toFloat() / height
    common.firstOrNull { (a, b) -> abs(r - a.toFloat() / b) / r < 0.02f }?.let { (a, b) -> return "$a:$b" }
    return if (r >= 1f) "%.2f:1".format(r) else "1:%.2f".format(1f / r)
}
