package com.luigi.wasoundstickers

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Fotogramas fijos (miniaturas, imagen, GIF), extraídos igual que el motor.
// ---------------------------------------------------------------------------------------------

/** Mismo retriever y rotación que StickerEngine, para que las miniaturas coincidan con el sticker. Un solo hilo. */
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
            StickerEngine.Kind.STICKER -> Unit // se ve animado con AnimatedImageDrawable
        }
    }

    fun frameAt(timeMs: Long, maxSide: Int): Bitmap? = when (kind) {
        StickerEngine.Kind.VIDEO -> videoFrame(timeMs, maxSide)
        StickerEngine.Kind.GIF -> gifFrame(timeMs, maxSide)
        StickerEngine.Kind.IMAGE -> image
        StickerEngine.Kind.STICKER -> null
    }

    private fun videoFrame(timeMs: Long, maxSide: Int): Bitmap? {
        val r = retriever ?: return null
        val swap = rotation == 90 || rotation == 270
        val displayW = (if (swap) height else width).coerceAtLeast(1)
        val displayH = (if (swap) width else height).coerceAtLeast(1)
        val scale = maxSide.toFloat() / max(displayW, displayH)
        val raw = try {
            // CLOSEST (no _SYNC): vídeos con pocos keyframes darían la misma miniatura en todas las celdas.
            r.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST,
                max(1, (displayW * scale).roundToInt()), max(1, (displayH * scale).roundToInt()))
        } catch (e: Exception) {
            null
        } ?: return null
        val soft = if (raw.config == Bitmap.Config.HARDWARE) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
        return StickerEngine.orientRetrieverFrame(soft, rotation, displayW, displayH)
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

// ---------------------------------------------------------------------------------------------
// Encuadre: dónde va el fotograma y qué cuadrado acaba en el sticker.
// ---------------------------------------------------------------------------------------------

/**
 * Capa del encuadre: dibuja el fotograma (si hay [bitmap] o [drawable]; con vídeo va el TextureView
 * debajo), oscurece lo que queda fuera del [crop] y deja moverlo (un dedo), hacer zoom (pellizco)
 * o recortar libre tirando de las esquinas.
 */
class CropPreviewView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate(); (parent as? View)?.requestLayout() }
    /** Sticker animado importado: se dibuja tal cual, sin recorte. */
    var drawable: Drawable? = null
        set(value) {
            field?.callback = null
            (field as? AnimatedImageDrawable)?.stop()
            field = value
            value?.callback = this
            invalidate()
            (parent as? View)?.requestLayout()
        }
    var crop: Crop = Crop.FULL
        set(value) { field = value; invalidate() }
    var editable = true
    /** El usuario cambió el recorte a mano. */
    var onCropChanged: ((Crop) -> Unit)? = null
    /** Tamaño del contenido (ya rotado) cuando no hay bitmap. */
    var contentWidth = 0
        set(value) { field = value; invalidate(); (parent as? View)?.requestLayout() }
    var contentHeight = 0
        set(value) { field = value; invalidate(); (parent as? View)?.requestLayout() }

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.WHITE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(90, 255, 255, 255)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.green_bright)
    }
    private val handleLen = 18f * density
    private val cornerSlop = 30f * density
    private val path = Path()
    private val frame = RectF()
    private val cropRect = RectF()

    private var dragCorner = -1
    private var moving = false
    private var lastX = 0f
    private var lastY = 0f
    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            // Separar los dedos = acercar = recorte más pequeño.
            update(crop.scaled(1f / detector.scaleFactor))
            return true
        }
    })

    override fun verifyDrawable(who: Drawable): Boolean = who === drawable || super.verifyDrawable(who)

    private fun contentSize(): Pair<Float, Float>? {
        bitmap?.let { return it.width.toFloat() to it.height.toFloat() }
        drawable?.let { if (it.intrinsicWidth > 0) return it.intrinsicWidth.toFloat() to it.intrinsicHeight.toFloat() }
        if (contentWidth <= 0 || contentHeight <= 0) return null
        return contentWidth.toFloat() to contentHeight.toFloat()
    }

    /** Calcula, para una vista de w×h, el rectángulo del fotograma y el del recorte. */
    fun layoutRects(w: Int, h: Int, outFrame: RectF, outCrop: RectF): Boolean {
        val (cw, ch) = contentSize() ?: return false
        val k = min(w / cw, h / ch) * 0.94f
        val ox = (w - cw * k) / 2f
        val oy = (h - ch * k) / 2f
        outFrame.set(ox, oy, ox + cw * k, oy + ch * k)
        val c = if (drawable != null) Crop.FULL else crop
        outCrop.set(
            ox + c.left * cw * k, oy + c.top * ch * k,
            ox + c.right * cw * k, oy + c.bottom * ch * k
        )
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!layoutRects(width, height, frame, cropRect)) return
        bitmap?.let { canvas.drawBitmap(it, null, frame, bitmapPaint) }
        drawable?.let {
            it.setBounds(frame.left.roundToInt(), frame.top.roundToInt(), frame.right.roundToInt(), frame.bottom.roundToInt())
            it.draw(canvas)
            return
        }
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(frame, Path.Direction.CW)
        path.addRect(cropRect, Path.Direction.CW)
        canvas.drawPath(path, dimPaint)
        // Tercios, como en cualquier editor de recorte.
        for (i in 1..2) {
            val x = cropRect.left + cropRect.width() * i / 3f
            val y = cropRect.top + cropRect.height() * i / 3f
            canvas.drawLine(x, cropRect.top, x, cropRect.bottom, gridPaint)
            canvas.drawLine(cropRect.left, y, cropRect.right, y, gridPaint)
        }
        canvas.drawRect(cropRect, strokePaint)
        if (!editable) return
        for (corner in 0..3) {
            val (x, y) = cornerPoint(corner)
            val sx = if (corner == 0 || corner == 3) 1 else -1
            val sy = if (corner == 0 || corner == 1) 1 else -1
            canvas.drawLine(x, y, x + sx * handleLen, y, handlePaint)
            canvas.drawLine(x, y, x, y + sy * handleLen, handlePaint)
        }
    }

    private fun cornerPoint(corner: Int): Pair<Float, Float> = when (corner) {
        0 -> cropRect.left to cropRect.top
        1 -> cropRect.right to cropRect.top
        2 -> cropRect.right to cropRect.bottom
        else -> cropRect.left to cropRect.bottom
    }

    private fun update(next: Crop) {
        if (next == crop) return
        crop = next
        onCropChanged?.invoke(next)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editable || drawable != null || !layoutRects(width, height, frame, cropRect)) return false
        scaler.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragCorner = (0..3).firstOrNull { corner ->
                    val (x, y) = cornerPoint(corner)
                    abs(event.x - x) <= cornerSlop && abs(event.y - y) <= cornerSlop
                } ?: -1
                moving = dragCorner < 0
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Con dos dedos solo zoom.
                dragCorner = -1
                moving = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaler.isInProgress || event.pointerCount > 1) return true
                val fw = frame.width().coerceAtLeast(1f)
                val fh = frame.height().coerceAtLeast(1f)
                if (dragCorner >= 0) {
                    update(crop.withCorner(dragCorner, (event.x - frame.left) / fw, (event.y - frame.top) / fh))
                } else if (moving) {
                    update(crop.moved((event.x - lastX) / fw, (event.y - lastY) / fh))
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragCorner = -1
                moving = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}

/** Contenedor del reproductor: coloca el TextureView justo en el rectángulo del fotograma que calcula la capa de encuadre. */
class EditorPreview @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val frame = RectF()
    private val square = RectF()

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val crop = (0 until childCount).map { getChildAt(it) }.filterIsInstance<CropPreviewView>().firstOrNull() ?: return
        val texture = (0 until childCount).map { getChildAt(it) }.filterIsInstance<TextureView>().firstOrNull() ?: return
        if (!crop.layoutRects(width, height, frame, square)) return
        texture.layout(frame.left.roundToInt(), frame.top.roundToInt(), frame.right.roundToInt(), frame.bottom.roundToInt())
    }
}

// ---------------------------------------------------------------------------------------------
// Línea de tiempo con asas.
// ---------------------------------------------------------------------------------------------

/** Miniaturas de todo el clip, tramo resaltado con asas arrastrables y cabezal de reproducción. */
class FilmstripView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Drag { START, END, MOVE }

    /** Propuesta de tramo (fracciones 0..1); quien escucha la ajusta a los límites y llama a [setRange]. */
    var onTrimDrag: ((drag: Drag, start: Float, end: Float) -> Unit)? = null
    var onDragFinished: (() -> Unit)? = null

    private var thumbs: Array<Bitmap?> = emptyArray()
    private var wave: FloatArray? = null
    private var startFrac = 0f
    private var endFrac = 1f
    private var playhead = -1f
    private var drag: Drag? = null
    private var grabOffset = 0f

    private val density = resources.displayMetrics.density
    private val corner = 10f * density
    private val handleW = 14f * density
    private val touchSlop = 22f * density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val emptyPaint = Paint().apply { color = Color.rgb(0x1C, 0x20, 0x26) }
    private val dimPaint = Paint().apply { color = Color.argb(185, 0, 0, 0) }
    private val accent = context.getColor(R.color.green_bright)
    private val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = accent
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x0B, 0x0E, 0x12)
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val waveBandPaint = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val clip = Path()
    private val src = Rect()
    private val dst = RectF()

    fun reset(count: Int) {
        thumbs = arrayOfNulls(count)
        playhead = -1f
        invalidate()
    }

    fun setThumb(index: Int, bitmap: Bitmap?) {
        if (index in thumbs.indices) {
            thumbs[index] = bitmap
            invalidate()
        }
    }

    /** Volumen (0..1) a lo largo de toda la línea de tiempo, o null para no dibujar onda. */
    fun setWave(peaks: FloatArray?) {
        wave = peaks
        invalidate()
    }

    fun setRange(start: Float, end: Float) {
        startFrac = start.coerceIn(0f, 1f)
        endFrac = end.coerceIn(startFrac, 1f)
        invalidate()
    }

    fun setPlayhead(fraction: Float) {
        playhead = fraction
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Las asas se dibujan dentro: la tira ocupa el ancho menos media asa por lado.
        val left = handleW
        val right = width - handleW
        val span = right - left
        clip.reset()
        clip.addRoundRect(left, 0f, right, height.toFloat(), corner, corner, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        if (thumbs.isEmpty()) {
            canvas.drawRect(left, 0f, right, height.toFloat(), emptyPaint)
        } else {
            val cellW = span / thumbs.size
            for ((i, thumb) in thumbs.withIndex()) {
                dst.set(left + i * cellW, 0f, left + (i + 1) * cellW, height.toFloat())
                if (thumb == null) {
                    canvas.drawRect(dst, emptyPaint)
                    continue
                }
                val cellRatio = dst.width() / dst.height()
                val bmpRatio = thumb.width.toFloat() / thumb.height
                if (bmpRatio > cellRatio) {
                    val cw = (thumb.height * cellRatio).roundToInt()
                    val l = (thumb.width - cw) / 2
                    src.set(l, 0, l + cw, thumb.height)
                } else {
                    val ch = (thumb.width / cellRatio).roundToInt()
                    val t = (thumb.height - ch) / 2
                    src.set(0, t, thumb.width, t + ch)
                }
                canvas.drawBitmap(thumb, src, dst, bitmapPaint)
            }
        }
        drawWave(canvas, left, span)
        val sx = left + startFrac * span
        val ex = left + endFrac * span
        canvas.drawRect(left, 0f, sx, height.toFloat(), dimPaint)
        canvas.drawRect(ex, 0f, right, height.toFloat(), dimPaint)
        canvas.restore()

        val inset = rangePaint.strokeWidth / 2f
        canvas.drawRect(sx, inset, ex, height - inset, rangePaint)
        // Asas tipo CapCut, por fuera del tramo.
        canvas.drawRoundRect(sx - handleW, 0f, sx, height.toFloat(), corner / 2, corner / 2, handlePaint)
        canvas.drawRoundRect(ex, 0f, ex + handleW, height.toFloat(), corner / 2, corner / 2, handlePaint)
        val gy = height / 2f
        val gh = height * 0.18f
        canvas.drawLine(sx - handleW / 2, gy - gh, sx - handleW / 2, gy + gh, gripPaint)
        canvas.drawLine(ex + handleW / 2, gy - gh, ex + handleW / 2, gy + gh, gripPaint)

        if (playhead in 0f..1f) {
            val px = left + playhead * span
            canvas.drawLine(px, -2f, px, height + 2f, playheadPaint)
        }
    }

    /**
     * Sin miniaturas (imagen/sticker) la onda es la protagonista: centrada y verde.
     * Con miniaturas va abajo, en blanco sobre una franja oscura para que se lea encima del vídeo.
     */
    private fun drawWave(canvas: Canvas, left: Float, span: Float) {
        val peaks = wave ?: return
        if (peaks.isEmpty()) return
        val h = height.toFloat()
        val alone = thumbs.isEmpty()
        val maxBar = if (alone) h * 0.8f else h * 0.36f
        val baseY = if (alone) h / 2f else h - 4f * density
        if (!alone) canvas.drawRect(left, h - maxBar - 8f * density, left + span, h, waveBandPaint)
        wavePaint.color = if (alone) accent else Color.argb(215, 255, 255, 255)
        val step = span / peaks.size
        for ((i, v) in peaks.withIndex()) {
            val x = left + (i + 0.5f) * step
            val bar = max(2f * density, v * maxBar)
            if (alone) canvas.drawLine(x, baseY - bar / 2f, x, baseY + bar / 2f, wavePaint)
            else canvas.drawLine(x, baseY, x, baseY - bar, wavePaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val listener = onTrimDrag ?: return false
        val span = (width - 2 * handleW).coerceAtLeast(1f)
        val frac = ((event.x - handleW) / span).coerceIn(0f, 1f)
        val sx = handleW + startFrac * span
        val ex = handleW + endFrac * span
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                // Dentro del tramo manda «mover»: con un audio largo el tramo es estrecho y las asas lo tapaban.
                val startDist = abs(event.x - (sx - handleW / 2))
                val endDist = abs(event.x - (ex + handleW / 2))
                drag = when {
                    event.x > sx && event.x < ex -> Drag.MOVE
                    startDist <= touchSlop && startDist <= endDist -> Drag.START
                    endDist <= touchSlop -> Drag.END
                    else -> Drag.MOVE
                }
                grabOffset = if (event.x in sx..ex) frac - startFrac else (endFrac - startFrac) / 2f
                applyDrag(listener, frac)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                applyDrag(listener, frac)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drag = null
                parent?.requestDisallowInterceptTouchEvent(false)
                onDragFinished?.invoke()
                return true
            }
        }
        return true
    }

    private fun applyDrag(listener: (Drag, Float, Float) -> Unit, frac: Float) {
        val current = drag ?: return
        val width = endFrac - startFrac
        when (current) {
            Drag.START -> listener(current, min(frac, endFrac), endFrac)
            Drag.END -> listener(current, startFrac, max(frac, startFrac))
            Drag.MOVE -> {
                val s = (frac - grabOffset).coerceIn(0f, 1f - width)
                listener(current, s, s + width)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Controlador del editor: reproducción en bucle con el audio del sticker + miniaturas.
// ---------------------------------------------------------------------------------------------

/**
 * Reproduce en bucle el tramo [startMs, endMs). El vídeo va mudo; el audio suena en un segundo
 * reproductor desde el mismo punto que usará el motor (audio aparte o del vídeo + sincronía),
 * así lo que se oye aquí es lo que llevará el sticker.
 */
class EditorController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val texture: TextureView,
    private val crop: CropPreviewView,
    private val strip: FilmstripView,
    private val info: TextView,
    private val playButton: MaterialButton,
    private val timeLabel: TextView,
    private val textOverlay: StickerTextOverlay
) {
    private companion object {
        const val THUMBS = 10
        const val THUMB_SIDE = 200
        const val STATIC_SIDE = 720
        const val TICK_MS = 33L
        const val WAVE_BARS = 80
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val worker = executor.asCoroutineDispatcher()
    @Volatile private var source: FrameSource? = null
    private var loadJob: Job? = null
    private var waveJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private var uri: Uri? = null
    private var kind = StickerEngine.Kind.VIDEO
    private var durationMs = 0L
    private var displayW = 0
    private var displayH = 0

    private var audioUri: Uri? = null
    private var syncMs = 0L
    private var startMs = 0L
    private var endMs = 0L

    private var videoPlayer: MediaPlayer? = null
    private var videoReady = false
    private var audioPlayer: MediaPlayer? = null
    private var audioReady = false
    private var fxJob: Job? = null
    /** Lo que hay (o se está preparando) en [audioPlayer] cuando lleva efecto; null si suena el original. */
    private var fxKey: List<Any>? = null
    private var surface: Surface? = null

    private var playing = false
    private var loopStartedAt = 0L
    /** Saltos pendientes antes de arrancar vídeo y audio juntos (evita que el audio vaya por delante). */
    private var pendingSeeks = 0
    private var loopRunning = false

    /** Recorte actual (lo que se mandará al motor). */
    var cropArea: Crop
        get() = crop.crop
        set(value) {
            crop.crop = value
            showOrientation()
            updateInfo()
        }

    private val orientFrame = RectF()
    private val orientCrop = RectF()

    /**
     * Gira y voltea la vista previa (vídeo + recuadro) como saldrá el sticker; con 90°/270° la
     * encoge para que quepa. Al estar transformadas, Android traduce los toques al recuadro solo.
     */
    private fun showOrientation() {
        val c = crop.crop
        val fit = if (c.turns % 2 == 1 && crop.width > 0 && crop.layoutRects(crop.width, crop.height, orientFrame, orientCrop)) {
            min(crop.width / orientFrame.height(), crop.height / orientFrame.width()).coerceAtMost(1f)
        } else {
            1f
        }
        for (v in listOf(texture, crop)) {
            v.rotation = c.turns * 90f
            v.scaleX = if (c.mirror) -fit else fit
            v.scaleY = fit
        }
        placeText()
    }

    /** Texto del sticker (null o vacío: sin texto). Solo se pinta en la vista previa; el motor lo recibe aparte. */
    var stickerText: StickerText?
        get() = textOverlay.text
        set(value) {
            textOverlay.text = value
        }

    private val textArea = RectF()

    /** Lleva la capa de texto al cuadrado del sticker tal como se ve (ya girado y escalado). */
    private fun placeText() {
        if (crop.width == 0 || !crop.layoutRects(crop.width, crop.height, orientFrame, textArea)) return
        crop.matrix.mapRect(textArea)
        textArea.offset(crop.left.toFloat(), crop.top.toFloat())
        // El motor encaja el recorte en un cuadrado: el texto va sobre ese cuadrado, no sobre el recorte.
        val half = max(textArea.width(), textArea.height()) / 2f
        val cx = textArea.centerX()
        val cy = textArea.centerY()
        textArea.set(cx - half, cy - half, cx + half, cy + half)
        textOverlay.setArea(textArea)
    }

    /** Recorte por defecto: el cuadrado centrado (Cuadrado) o el fotograma entero (Completo). */
    fun presetCrop(full: Boolean): Crop =
        if (full) Crop.FULL else Crop.centeredSquare(displayW, displayH)

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (loopRunning) {
                val segment = (endMs - startMs).coerceAtLeast(1)
                // Con vídeo manda su posición real; si no (imagen/GIF), el reloj.
                val video = videoPlayer
                val elapsed = if (video != null && videoReady) {
                    (runCatching { video.currentPosition.toLong() }.getOrDefault(startMs) - startMs)
                } else {
                    SystemClock.uptimeMillis() - loopStartedAt
                }
                if (elapsed >= segment) {
                    restartLoop()
                } else {
                    val pos = startMs + elapsed.coerceIn(0, segment)
                    if (durationMs > 0) strip.setPlayhead(pos.toFloat() / durationMs)
                    updateTime(pos - startMs)
                }
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                surface = Surface(st)
                videoPlayer?.setSurface(surface)
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                videoPlayer?.setSurface(null)
                surface?.release()
                surface = null
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        playButton.setOnClickListener { if (playing) pause() else play() }
        // La escala de 90°/270° depende del tamaño del fotograma, que llega al maquetar.
        crop.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> showOrientation() }
        crop.onCropChanged = {
            placeText()
            updateInfo()
            onUserCrop?.invoke()
        }
    }

    /** El usuario movió, amplió o recortó a mano. */
    var onUserCrop: (() -> Unit)? = null

    fun load(uri: Uri, kind: StickerEngine.Kind, width: Int, height: Int, rotation: Int, durationMs: Long, audioUri: Uri?) {
        stopPlayers()
        loadJob?.cancel()
        this.uri = uri
        this.kind = kind
        this.durationMs = durationMs
        this.audioUri = audioUri
        val swap = kind == StickerEngine.Kind.VIDEO && (rotation % 180 != 0)
        displayW = if (swap) height else width
        displayH = if (swap) width else height

        crop.bitmap = null
        crop.drawable = null
        crop.editable = kind != StickerEngine.Kind.STICKER
        crop.contentWidth = displayW
        crop.contentHeight = displayH
        texture.visibility = if (kind == StickerEngine.Kind.VIDEO) View.VISIBLE else View.GONE
        // Imagen y sticker: la tira (sin miniaturas) elige el tramo del audio.
        strip.reset(if (kind.audioTimeline) 0 else THUMBS)
        loadWave()
        updateInfo()

        if (kind == StickerEngine.Kind.VIDEO) prepareVideo(uri)
        prepareAudio()

        if (kind == StickerEngine.Kind.STICKER) {
            loadJob = scope.launch {
                val animated = withContext(worker) {
                    runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) }
                        .onFailure { DebugLog.e("editor: no se pudo abrir el sticker", it) }
                        .getOrNull()
                } ?: return@launch
                crop.drawable = animated
                (animated as? AnimatedImageDrawable)?.start()
            }
            return
        }

        loadJob = scope.launch {
            val opened = withContext(worker) {
                source?.close()
                source = null
                runCatching { FrameSource(context, uri, kind, width, height, rotation) }
                    .onFailure { DebugLog.e("editor: no se pudo abrir la fuente", it) }
                    .getOrNull()
                    .also { source = it }
            } ?: return@launch
            if (kind != StickerEngine.Kind.VIDEO) crop.bitmap = withContext(worker) { opened.frameAt(0, STATIC_SIDE) }
            if (kind.audioTimeline || durationMs <= 0) return@launch
            for (i in 0 until THUMBS) {
                if (!isActive) return@launch
                val t = ((i + 0.5) * durationMs / THUMBS).toLong()
                strip.setThumb(i, withContext(worker) { opened.frameAt(t, THUMB_SIDE) })
            }
        }
    }

    /** Audio aparte (o null = audio del propio vídeo). */
    /** «Sin sonido»: la vista previa también va muda. */
    var muted = false
        set(value) {
            field = value
            val volume = if (value) 0f else 1f
            audioPlayer?.setVolume(volume, volume)
        }

    fun setAudio(audioUri: Uri?) {
        if (audioUri == this.audioUri) return
        this.audioUri = audioUri
        val wasPlaying = playing
        pause()
        prepareAudio()
        loadWave()
        if (wasPlaying) play()
    }

    /**
     * Onda del audio que cae sobre la línea de tiempo: el del propio vídeo, o el audio aparte de
     * una imagen/sticker. El audio aparte de un vídeo o GIF empieza siempre en 0, no sigue el
     * tramo, así que ahí no se dibuja.
     */
    private fun loadWave() {
        waveJob?.cancel()
        strip.setWave(null)
        val waveUri = when {
            kind == StickerEngine.Kind.VIDEO && audioUri == null -> uri
            kind.audioTimeline -> audioUri
            else -> null
        } ?: return
        val timeline = durationMs.takeIf { it > 0 } ?: return
        // Fuera del hilo de las miniaturas para no retrasarlas.
        waveJob = scope.launch {
            val peaks = withContext(Dispatchers.Default) { AudioPipeline.peaks(context, waveUri, timeline, WAVE_BARS) }
            strip.setWave(peaks)
        }
    }

    /** Efecto de voz: la vista previa suena con el mismo audio que llevará el sticker. */
    var voiceFx = VoiceFx.NONE
        set(value) {
            if (field == value) return
            field = value
            prepareAudio()
        }

    private fun audioSource(): Uri? = audioUri ?: uri.takeIf { kind == StickerEngine.Kind.VIDEO }

    /** El efecto se aplica solo al tramo elegido: si el tramo cambió, hay que rehacerlo. */
    private fun refreshFx() {
        if (voiceFx != VoiceFx.NONE && fxKey != wantedFxKey()) prepareAudio()
    }

    private fun wantedFxKey(): List<Any>? =
        audioSource()?.let { listOf(it, audioStartMs(), endMs - startMs, voiceFx) }

    fun setSync(ms: Long) {
        syncMs = ms
        refreshFx()
        if (playing) restartLoop()
    }

    /** Tramo elegido. Mientras se arrastra (scrub) se pausa y se enseña el fotograma del asa. */
    fun setTrim(startMs: Long, endMs: Long, scrubToMs: Long? = null) {
        this.startMs = startMs
        this.endMs = max(endMs, startMs + 1)
        if (durationMs > 0) strip.setRange(startMs.toFloat() / durationMs, endMs.toFloat() / durationMs)
        if (scrubToMs != null) {
            if (playing) pause()
            if (videoReady) runCatching { videoPlayer?.seekTo(scrubToMs, MediaPlayer.SEEK_CLOSEST) }
            if (durationMs > 0) strip.setPlayhead(scrubToMs.toFloat() / durationMs)
            updateTime(scrubToMs - startMs)
        } else {
            refreshFx()
            if (playing) restartLoop() else updateTime(0)
        }
    }

    fun play() {
        if (uri == null) return
        playing = true
        playButton.setIconResource(R.drawable.ic_pause)
        playButton.contentDescription = context.getString(R.string.pause)
        refreshFx()
        restartLoop()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun pause() {
        playing = false
        loopRunning = false
        pendingSeeks = 0
        handler.removeCallbacks(tick)
        runCatching { if (videoPlayer?.isPlaying == true) videoPlayer?.pause() }
        runCatching { if (audioPlayer?.isPlaying == true) audioPlayer?.pause() }
        playButton.setIconResource(R.drawable.ic_play)
        playButton.contentDescription = context.getString(R.string.play)
    }

    fun release() {
        stopPlayers()
        loadJob?.cancel()
        waveJob?.cancel()
        fxJob?.cancel()
        surface?.release()
        surface = null
        executor.execute { source?.close(); source = null }
        executor.shutdown()
    }

    /** Pausa, salta ambos al inicio y arranca los dos a la vez cuando terminan de saltar. */
    private fun restartLoop() {
        loopRunning = false
        val video = videoPlayer?.takeIf { videoReady }
        val audio = audioPlayer?.takeIf { audioReady }
        runCatching { if (video?.isPlaying == true) video.pause() }
        runCatching { if (audio?.isPlaying == true) audio.pause() }
        pendingSeeks = listOfNotNull(video, audio).size
        if (pendingSeeks == 0) {
            startTogether()
            return
        }
        video?.let { runCatching { it.seekTo(startMs, MediaPlayer.SEEK_CLOSEST) }.onFailure { onSeekDone() } }
        audio?.let { runCatching { it.seekTo(if (fxKey != null) 0L else audioStartMs(), MediaPlayer.SEEK_CLOSEST) }.onFailure { onSeekDone() } }
    }

    private fun onSeekDone() {
        if (pendingSeeks <= 0) return
        pendingSeeks--
        if (pendingSeeks == 0 && playing) startTogether()
    }

    private fun startTogether() {
        if (videoReady) runCatching { videoPlayer?.start() }
        if (audioReady) runCatching { audioPlayer?.start() }
        loopStartedAt = SystemClock.uptimeMillis()
        loopRunning = true
    }

    /** Igual que StickerEngine: (audio aparte ? 0 : inicio del tramo) + sincronía, nunca negativo. */
    private fun audioStartMs(): Long =
        ((if (audioUri == null || kind.audioTimeline) startMs else 0L) + syncMs).coerceAtLeast(0L)

    private fun prepareVideo(uri: Uri) {
        videoReady = false
        videoPlayer = MediaPlayer().apply {
            try {
                setDataSource(context, uri)
                setVolume(0f, 0f)
                isLooping = false
                surface?.let { setSurface(it) }
                setOnSeekCompleteListener { if (loopRunning.not()) onSeekDone() }
                setOnPreparedListener {
                    videoReady = true
                    if (playing) restartLoop() else runCatching { it.seekTo(startMs, MediaPlayer.SEEK_CLOSEST) }
                }
                setOnErrorListener { _, what, extra ->
                    DebugLog.d("editor: error de vídeo $what/$extra")
                    true
                }
                prepareAsync()
            } catch (e: Exception) {
                DebugLog.e("editor: no se pudo preparar el vídeo", e)
            }
        }
    }

    private fun prepareAudio() {
        fxJob?.cancel()
        runCatching { audioPlayer?.release() }
        audioPlayer = null
        audioReady = false
        fxKey = null
        val src = audioSource() ?: return
        if (voiceFx == VoiceFx.NONE) return openAudio(src)
        // Sin tramo todavía (recién cargado): setTrim lo pedirá.
        if (endMs <= startMs) return
        fxKey = wantedFxKey()
        val start = audioStartMs()
        val length = endMs - startMs
        val fx = voiceFx
        fxJob = scope.launch {
            val encoded = withContext(Dispatchers.Default) {
                runCatching { AudioPipeline.encode(context, src, start, length, fx) }
                    .onFailure { DebugLog.e("editor: no se pudo aplicar el efecto", it) }
                    .getOrNull()
            } ?: return@launch
            val file = File(context.cacheDir, "preview_fx.${encoded.container}")
            withContext(Dispatchers.IO) { file.writeBytes(encoded.bytes) }
            openAudio(Uri.fromFile(file))
        }
    }

    private fun openAudio(src: Uri) {
        audioPlayer = MediaPlayer().apply {
            try {
                setDataSource(context, src)
                isLooping = false
                if (muted) setVolume(0f, 0f)
                setOnSeekCompleteListener { if (loopRunning.not()) onSeekDone() }
                setOnPreparedListener {
                    audioReady = true
                    if (playing) restartLoop()
                }
                setOnErrorListener { _, what, extra ->
                    DebugLog.d("editor: error de audio $what/$extra")
                    true
                }
                prepareAsync()
            } catch (e: Exception) {
                DebugLog.e("editor: no se pudo preparar el audio", e)
            }
        }
    }

    private fun stopPlayers() {
        pause()
        runCatching { videoPlayer?.release() }
        runCatching { audioPlayer?.release() }
        videoPlayer = null
        audioPlayer = null
        videoReady = false
        audioReady = false
    }

    private fun updateTime(positionInSegmentMs: Long) {
        val segment = endMs - startMs
        timeLabel.text = "${clock(positionInSegmentMs.coerceIn(0, segment))} / ${clock(segment)}"
    }

    private fun clock(ms: Long): String {
        val tenths = (ms / 100) % 10
        val seconds = ms / 1000
        return "%d:%02d.%d".format(seconds / 60, seconds % 60, tenths)
    }

    private fun updateInfo() {
        if (kind == StickerEngine.Kind.STICKER) {
            info.text = context.getString(R.string.info_imported)
            return
        }
        if (displayW <= 0 || displayH <= 0) {
            info.text = ""
            return
        }
        val c = crop.crop
        val cw = (c.width * displayW).roundToInt().coerceAtLeast(1)
        val ch = (c.height * displayH).roundToInt().coerceAtLeast(1)
        // Girado 90°/270° el recorte se ve tumbado en el sticker.
        val w = if (c.turns % 2 == 1) ch else cw
        val h = if (c.turns % 2 == 1) cw else ch
        val effect = when {
            abs(w - h) <= max(2, max(w, h) / 50) -> context.getString(R.string.fills)
            h > w -> context.getString(R.string.borders_sides)
            else -> context.getString(R.string.borders_top)
        }
        info.text = context.getString(R.string.crop_info, w, h, aspectLabel(w, h), effect)
    }
}

/** «9:16», «4:3»… o la proporción decimal si no es una común. */
internal fun aspectLabel(width: Int, height: Int): String {
    val common = listOf(1 to 1, 4 to 3, 3 to 4, 16 to 9, 9 to 16, 3 to 2, 2 to 3, 5 to 4, 4 to 5, 21 to 9, 9 to 21, 2 to 1, 1 to 2)
    val r = width.toFloat() / height
    common.firstOrNull { (a, b) -> abs(r - a.toFloat() / b) / r < 0.02f }?.let { (a, b) -> return "$a:$b" }
    return if (r >= 1f) "%.2f:1".format(r) else "1:%.2f".format(1f / r)
}
