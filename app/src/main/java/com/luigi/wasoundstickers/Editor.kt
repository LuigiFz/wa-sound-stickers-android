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
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        }
    }

    fun frameAt(timeMs: Long, maxSide: Int): Bitmap? = when (kind) {
        StickerEngine.Kind.VIDEO -> videoFrame(timeMs, maxSide)
        StickerEngine.Kind.GIF -> gifFrame(timeMs, maxSide)
        StickerEngine.Kind.IMAGE -> image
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
 * Capa del encuadre. Con [bitmap] lo dibuja; sin él (vídeo) solo dibuja encima del TextureView:
 * Llenar = oscurece lo que se recorta; Encajar = ajedrez en los bordes transparentes.
 */
class CropPreviewView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var fit: Boolean = false
        set(value) { field = value; invalidate(); (parent as? View)?.requestLayout() }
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
    private val checkA = Paint().apply { color = Color.rgb(0x2A, 0x2F, 0x36) }
    private val checkB = Paint().apply { color = Color.rgb(0x1C, 0x20, 0x26) }
    private val path = Path()
    private val frame = RectF()
    private val square = RectF()

    private fun contentSize(): Pair<Float, Float>? {
        bitmap?.let { return it.width.toFloat() to it.height.toFloat() }
        if (contentWidth <= 0 || contentHeight <= 0) return null
        return contentWidth.toFloat() to contentHeight.toFloat()
    }

    /** Calcula, para una vista de w×h, el rectángulo del fotograma y el del sticker. */
    fun layoutRects(w: Int, h: Int, outFrame: RectF, outSquare: RectF): Boolean {
        val (cw, ch) = contentSize() ?: return false
        // Caja en unidades del contenido: Llenar = contenido con el cuadrado dentro; Encajar = cuadrado con el contenido dentro.
        val q = if (fit) max(cw, ch) else min(cw, ch)
        val unionW = if (fit) q else cw
        val unionH = if (fit) q else ch
        val k = min(w / unionW, h / unionH) * 0.94f
        val ox = (w - unionW * k) / 2f
        val oy = (h - unionH * k) / 2f
        outSquare.set(ox + (unionW - q) / 2f * k, oy + (unionH - q) / 2f * k, 0f, 0f)
        outSquare.right = outSquare.left + q * k
        outSquare.bottom = outSquare.top + q * k
        outFrame.set(ox + (unionW - cw) / 2f * k, oy + (unionH - ch) / 2f * k, 0f, 0f)
        outFrame.right = outFrame.left + cw * k
        outFrame.bottom = outFrame.top + ch * k
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!layoutRects(width, height, frame, square)) return
        if (fit) drawChecker(canvas)
        bitmap?.let { canvas.drawBitmap(it, null, frame, bitmapPaint) }
        if (!fit) {
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addRect(frame, Path.Direction.CW)
            path.addRect(square, Path.Direction.CW)
            canvas.drawPath(path, dimPaint)
        }
        canvas.drawRect(square, strokePaint)
    }

    /** Ajedrez solo en (cuadrado − fotograma), así vale tanto debajo como encima del vídeo. */
    private fun drawChecker(canvas: Canvas) {
        val cell = 8f * density
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(square, Path.Direction.CW)
        path.addRect(frame, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        var y = square.top
        var row = 0
        while (y < square.bottom) {
            var x = square.left
            var col = row
            while (x < square.right) {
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
                drag = when {
                    abs(event.x - (sx - handleW / 2)) <= touchSlop -> Drag.START
                    abs(event.x - (ex + handleW / 2)) <= touchSlop -> Drag.END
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
    private val timeLabel: TextView
) {
    private companion object {
        const val THUMBS = 10
        const val THUMB_SIDE = 200
        const val STATIC_SIDE = 720
        const val TICK_MS = 33L
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val worker = executor.asCoroutineDispatcher()
    @Volatile private var source: FrameSource? = null
    private var loadJob: Job? = null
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
    private var surface: Surface? = null

    private var playing = false
    private var loopStartedAt = 0L
    /** Saltos pendientes antes de arrancar vídeo y audio juntos (evita que el audio vaya por delante). */
    private var pendingSeeks = 0
    private var loopRunning = false

    var fit: Boolean = false
        set(value) {
            field = value
            crop.fit = value
            updateInfo()
        }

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
    }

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
        crop.contentWidth = displayW
        crop.contentHeight = displayH
        texture.visibility = if (kind == StickerEngine.Kind.VIDEO) View.VISIBLE else View.GONE
        strip.visibility = if (kind == StickerEngine.Kind.IMAGE) View.GONE else View.VISIBLE
        strip.reset(if (kind == StickerEngine.Kind.IMAGE) 0 else THUMBS)
        updateInfo()

        if (kind == StickerEngine.Kind.VIDEO) prepareVideo(uri)
        prepareAudio()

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
            if (kind == StickerEngine.Kind.IMAGE || durationMs <= 0) return@launch
            for (i in 0 until THUMBS) {
                if (!isActive) return@launch
                val t = ((i + 0.5) * durationMs / THUMBS).toLong()
                strip.setThumb(i, withContext(worker) { opened.frameAt(t, THUMB_SIDE) })
            }
        }
    }

    /** Audio aparte (o null = audio del propio vídeo). */
    fun setAudio(audioUri: Uri?) {
        if (audioUri == this.audioUri) return
        this.audioUri = audioUri
        val wasPlaying = playing
        pause()
        prepareAudio()
        if (wasPlaying) play()
    }

    fun setSync(ms: Long) {
        syncMs = ms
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
        } else if (playing) {
            restartLoop()
        } else {
            updateTime(0)
        }
    }

    fun play() {
        if (uri == null) return
        playing = true
        playButton.setIconResource(R.drawable.ic_pause)
        playButton.contentDescription = "Pausar"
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
        playButton.contentDescription = "Reproducir"
    }

    fun release() {
        stopPlayers()
        loadJob?.cancel()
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
        audio?.let { runCatching { it.seekTo(audioStartMs(), MediaPlayer.SEEK_CLOSEST) }.onFailure { onSeekDone() } }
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
    private fun audioStartMs(): Long = ((if (audioUri == null) startMs else 0L) + syncMs).coerceAtLeast(0L)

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
        runCatching { audioPlayer?.release() }
        audioPlayer = null
        audioReady = false
        val src = audioUri ?: (if (kind == StickerEngine.Kind.VIDEO) uri else null) ?: return
        audioPlayer = MediaPlayer().apply {
            try {
                setDataSource(context, src)
                isLooping = false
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
        if (displayW <= 0 || displayH <= 0) {
            info.text = ""
            return
        }
        val ratio = aspectLabel(displayW, displayH)
        val effect = when {
            abs(displayW - displayH) <= 2 -> "ya es cuadrado: no se recorta nada"
            fit -> if (displayH > displayW) "bordes transparentes a los lados"
                   else "bordes transparentes arriba y abajo"
            displayH > displayW -> "se recorta arriba y abajo"
            else -> "se recortan los lados"
        }
        info.text = "$displayW×$displayH · $ratio → sticker 1:1 · $effect"
    }
}

/** «9:16», «4:3»… o la proporción decimal si no es una común. */
internal fun aspectLabel(width: Int, height: Int): String {
    val common = listOf(1 to 1, 4 to 3, 3 to 4, 16 to 9, 9 to 16, 3 to 2, 2 to 3, 5 to 4, 4 to 5, 21 to 9, 9 to 21, 2 to 1, 1 to 2)
    val r = width.toFloat() / height
    common.firstOrNull { (a, b) -> abs(r - a.toFloat() / b) / r < 0.02f }?.let { (a, b) -> return "$a:$b" }
    return if (r >= 1f) "%.2f:1".format(r) else "1:%.2f".format(1f / r)
}
