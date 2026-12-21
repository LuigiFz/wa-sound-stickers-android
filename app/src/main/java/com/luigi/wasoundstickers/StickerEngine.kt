package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Orquestador: audio -> Opus/Ogg, cuadros -> WebP animado con EXIF de WhatsApp.
 * Todo ocurre en el dispositivo; no hay red ni servidores.
 */
object StickerEngine {

    enum class Kind {
        VIDEO, GIF, IMAGE,
        /** Sticker WebP animado ya hecho (p. ej. de WhatsApp): se le añade audio sin tocar sus cuadros. */
        STICKER;

        /** Sin audio propio: la línea de tiempo es la del audio aparte. */
        val audioTimeline: Boolean get() = this == IMAGE || this == STICKER
    }

    data class Result(
        val webp: ByteArray,
        val audio: ByteArray,
        val audioMime: String,
        val audioContainer: String,
        val side: Int,
        val fps: Int,
        val frames: Int,
        val durationMs: Long,
        val seconds: Int,
        val packName: String,
        val publisher: String,
        val audioBitrate: Int,
        /** Lo pedido por el usuario; si difiere de side/fps, el motor lo bajó para no pasar de 1 MB. */
        val requestedSide: Int = side,
        val requestedFps: Int = fps,
        val quality: Int = START_QUALITY,
        /** fps del vídeo original (si se conocen): pedir más no aporta cuadros nuevos. */
        val sourceFps: Int? = null
    ) {
        val animated: Boolean get() = frames > 1
        /** Lo máximo alcanzable: lo pedido, limitado por los fps del original. */
        val reachableFps: Int get() = sourceFps?.let { minOf(it, requestedFps) } ?: requestedFps
        val reduced: Boolean get() = side < requestedSide || fps < reachableFps
        /** Sin audio es un sticker normal de WhatsApp. */
        val hasSound: Boolean get() = audio.isNotEmpty()
    }

    /**
     * WhatsApp Web rechaza por dentro los stickers que duran más de 10 s
     * (WAWebReceivedStickerLimits.STICKER_MAX_ANIMATION_DURATION_MS): el envío se queda colgado y el
     * mensaje parpadea en el chat sin llegar a salir.
     */
    const val MAX_ANIMATION_MS = 10_000L
    private const val SAFE_BYTES = 900_000
    private const val MAX_STICKER_BYTES = 1_000_000
    private const val START_QUALITY = 72
    private const val MIN_QUALITY = 45
    private const val QUALITY_STEP = 14
    private const val MAX_FIT_ATTEMPTS = 10
    /** Escalones de fps al ajustar a 1 MB: se baja de forma gradual, no a la mitad. */
    private val FPS_STEPS = intArrayOf(60, 48, 30, 24, 20, 15, 12, 10, 8, 6, 5, 4)
    private val SIDE_STEPS = intArrayOf(512, 448, 384, 320, 256, 192, 160)
    private const val MAX_IMAGE_TARGET = 4096
    private const val USE_NATIVE_DECODER = false
    /** Decodificación secuencial por ByteBuffer/Image (sin Surface); cae al retriever si falla. */
    private const val USE_SEQUENTIAL_DECODER = true

    fun create(
        context: Context,
        visualUri: Uri,
        kind: Kind,
        startMs: Long,
        durationMs: Long,
        audioUri: Uri?,
        side: Int,
        fps: Int,
        packName: String,
        publisher: String,
        visualWidth: Int,
        visualHeight: Int,
        visualRotation: Int,
        syncMs: Long = 0,
        crop: Crop = Crop.FULL,
        /** false: sin audio aparte ni pista propia, sale un sticker normal (mudo). */
        withSound: Boolean = true,
        voiceFx: VoiceFx = VoiceFx.NONE,
        /** Texto encima de cada cuadro; no aplica a un sticker importado (no se recodifica). */
        text: StickerText? = null,
        onProgress: (Float, String) -> Unit
    ): Result {
        require(durationMs >= 200) { context.getString(R.string.clip_too_short) }
        require(durationMs <= MAX_ANIMATION_MS) { context.getString(R.string.max_10s) }
        DebugLog.d("create kind=$kind start=${startMs}ms dur=${durationMs}ms audioAparte=${audioUri != null} sonido=$withSound texto=${text?.takeUnless { it.isEmpty }?.let { "${it.font}/${it.style}" }} side=$side fps=$fps sync=$syncMs crop=$crop")

        val encodedAudio = if (withSound) {
            onProgress(0.02f, context.getString(R.string.preparing_audio))
            val audioStart = ((if (audioUri == null || kind.audioTimeline) startMs else 0L) + syncMs).coerceAtLeast(0L)
            AudioPipeline.encode(context, audioUri ?: visualUri, audioStart, durationMs, voiceFx).also {
                DebugLog.d("audio listo: ${it.container} ${it.bytes.size}B ${it.mimeType}")
                onProgress(0.16f, context.getString(R.string.audio_ready, it.container.uppercase()))
            }
        } else null

        val soundSha = encodedAudio?.let {
            Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(it.bytes), Base64.NO_WRAP)
        }
        val exif = buildExif(packName, publisher, soundSha)

        if (kind == Kind.STICKER) {
            onProgress(0.6f, if (withSound) context.getString(R.string.adding_audio) else context.getString(R.string.preparing_sticker))
            val original = context.contentResolver.openInputStream(visualUri)?.use { it.readBytes() }
                ?: throw IllegalStateException(context.getString(R.string.sticker_read_failed))
            val info = WebpMuxer.animationInfo(original)
                ?: throw IllegalStateException(context.getString(R.string.not_animated_sticker))
            if (info.loopMs > MAX_ANIMATION_MS) throw IllegalStateException(context.getString(R.string.import_too_long))
            val webp = WebpMuxer.replaceExif(original, exif)
            if (webp.size > MAX_STICKER_BYTES) throw IllegalStateException(context.getString(R.string.over_1mb))
            val loopFps = (info.frames * 1000.0 / info.loopMs.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
            DebugLog.d("sticker importado: ${info.width}x${info.height} cuadros=${info.frames} vuelta=${info.loopMs}ms bytes=${webp.size}")
            onProgress(1f, context.getString(R.string.sticker_ready))
            return Result(
                webp = webp, audio = encodedAudio?.bytes ?: ByteArray(0), audioMime = encodedAudio?.mimeType.orEmpty(),
                audioContainer = encodedAudio?.container.orEmpty(), side = info.width, fps = loopFps,
                frames = info.frames, durationMs = durationMs, seconds = encodedAudio?.seconds ?: 0,
                packName = packName, publisher = publisher, audioBitrate = encodedAudio?.bitrate ?: 0
            )
        }

        // Pedir más fps que el original solo repite cuadros (y luego se fusionan): se limita al original.
        val sourceFps = if (kind == Kind.VIDEO) videoFrameRate(context, visualUri) else null
        var workSide = side
        var workFps = if (sourceFps != null && sourceFps in 1 until fps) sourceFps else fps
        var quality = START_QUALITY
        var frames = buildFrames(
            context, visualUri, kind, startMs, durationMs,
            workSide, workFps, quality,
            visualWidth, visualHeight, visualRotation, crop, text?.takeUnless { it.isEmpty }, onProgress
        )
        var webp = WebpMuxer.build(frames, workSide, exif)
        DebugLog.d("primer mux: frames=${frames.size} side=$workSide fps=$workFps bytes=${webp.size}")

        // Ajuste a 1 MB: primero calidad, luego fps poco a poco, y el tamaño lo último.
        var attempt = 0
        while (webp.size > SAFE_BYTES && attempt < MAX_FIT_ATTEMPTS) {
            attempt++
            val ratio = SAFE_BYTES.toDouble() / webp.size
            val label = when {
                quality > MIN_QUALITY -> {
                    quality = max(MIN_QUALITY, quality - QUALITY_STEP)
                    context.getString(R.string.adjusting_quality)
                }
                kind != Kind.IMAGE && frames.size > 2 && workFps > FPS_STEPS.last() -> {
                    workFps = nextFps(workFps, ratio)
                    context.getString(R.string.lowering_fps, workFps)
                }
                workSide > SIDE_STEPS.last() -> {
                    workSide = SIDE_STEPS.first { it < workSide }
                    context.getString(R.string.lowering_side, workSide)
                }
                else -> break
            }
            DebugLog.d("ajuste #$attempt bytes=${webp.size} → calidad=$quality fps=$workFps side=$workSide")
            onProgress(0.2f, label)
            frames = buildFrames(
                context, visualUri, kind, startMs, durationMs,
                workSide, workFps, quality,
                visualWidth, visualHeight, visualRotation, crop, text?.takeUnless { it.isEmpty }, onProgress
            )
            webp = WebpMuxer.build(frames, workSide, exif)
        }

        if (webp.size > MAX_STICKER_BYTES) {
            throw IllegalStateException(context.getString(R.string.over_1mb_hint))
        }

        onProgress(1f, context.getString(R.string.sticker_ready))
        DebugLog.d("resultado: webp=${webp.size} audio=${encodedAudio?.bytes?.size ?: 0} side=$workSide fps=$workFps frames=${frames.size}")
        return Result(
            webp = webp,
            audio = encodedAudio?.bytes ?: ByteArray(0),
            audioMime = encodedAudio?.mimeType.orEmpty(),
            audioContainer = encodedAudio?.container.orEmpty(),
            side = workSide,
            fps = workFps,
            frames = frames.size,
            durationMs = durationMs,
            seconds = encodedAudio?.seconds ?: 0,
            packName = packName,
            publisher = publisher,
            audioBitrate = encodedAudio?.bitrate ?: 0,
            requestedSide = side,
            requestedFps = fps,
            quality = quality,
            sourceFps = sourceFps
        )
    }

    /** fps declarados por la pista de vídeo, o null si el contenedor no los indica. */
    private fun videoFrameRate(context: Context, uri: Uri): Int? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.takeIf { it.containsKey(MediaFormat.KEY_FRAME_RATE) }
                ?.let { runCatching { it.getInteger(MediaFormat.KEY_FRAME_RATE) }
                    .getOrElse { _ -> it.getFloat(MediaFormat.KEY_FRAME_RATE).roundToInt() } }
                ?.takeIf { it > 0 }
        } catch (e: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    /**
     * Siguiente escalón de fps por debajo de [current]. El tamaño crece casi lineal con el número
     * de cuadros, así que se apunta a current × ratio (con margen) para no dar pasos de uno en uno.
     */
    internal fun nextFps(current: Int, ratio: Double): Int {
        val target = current * ratio * 0.95
        val lower = FPS_STEPS.filter { it < current }
        if (lower.isEmpty()) return current
        return lower.firstOrNull { it <= target } ?: lower.last()
    }

    // ------------------------------------------------------------------ cuadros

    private fun buildFrames(
        context: Context,
        uri: Uri,
        kind: Kind,
        startMs: Long,
        durationMs: Long,
        side: Int,
        fps: Int,
        quality: Int,
        visualWidth: Int,
        visualHeight: Int,
        visualRotation: Int,
        crop: Crop,
        text: StickerText?,
        onProgress: (Float, String) -> Unit
    ): List<WebpMuxer.Frame> {
        check(kind != Kind.STICKER) { "Un sticker importado no se recodifica" }
        val count = if (kind == Kind.IMAGE) {
            1
        } else {
            max(1, (durationMs * fps / 1000.0).roundToInt()).coerceAtMost(600)
        }
        val frameDuration = if (kind == Kind.IMAGE) {
            durationMs.toInt().coerceAtLeast(10)
        } else {
            max(10, (durationMs / count).toInt())
        }

        val frames = ArrayList<WebpMuxer.Frame>(count)
        DebugLog.d("buildFrames kind=$kind count=$count side=$side fps=$fps calidad=$quality")

        when (kind) {
            Kind.VIDEO -> {
                val rotation = ((visualRotation % 360) + 360) % 360
                var nativeFrames = 0
                if (USE_NATIVE_DECODER) {
                    try {
                        nativeFrames = VideoFrameSampler.sample(
                            context = context,
                            uri = uri,
                            startMs = startMs,
                            durationMs = durationMs,
                            fps = fps,
                            side = side,
                            rotation = rotation
                        ) { bitmap ->
                            val rotated = rotate(bitmap, rotation)
                            val squared = square(rotated, side, crop)
                            frames.add(WebpMuxer.Frame(encodeFrame(squared, quality, text), frameDuration))
                            if (squared !== rotated) squared.recycle()
                            if (rotated !== bitmap) rotated.recycle()
                            onProgress(
                                0.16f + 0.72f * frames.size.coerceAtMost(count) / count,
                                context.getString(R.string.frame_of, frames.size, count)
                            )
                            true
                        }
                        DebugLog.d("decoder nativo: $nativeFrames cuadros")
                    } catch (e: CancellationException) {
                        throw e // el usuario canceló: no probar con otro decoder
                    } catch (e: Exception) {
                        DebugLog.e("decoder nativo falló; usando MediaMetadataRetriever", e)
                        frames.clear()
                        nativeFrames = 0
                    }
                }

                val displayW = if (rotation == 90 || rotation == 270) visualHeight else visualWidth
                val displayH = if (rotation == 90 || rotation == 270) visualWidth else visualHeight
                val safeW = displayW.coerceAtLeast(1)
                val safeH = displayH.coerceAtLeast(1)
                val scale = decodeScale(side, safeW, safeH, crop)
                val requestW = max(1, (safeW * scale).roundToInt())
                val requestH = max(1, (safeH * scale).roundToInt())

                // 1) Decodificación secuencial (rápida): una pasada por el tramo. Si falla, el retriever.
                if (nativeFrames <= 0 && USE_SEQUENTIAL_DECODER) {
                    val startedAt = System.currentTimeMillis()
                    try {
                        val encoded = arrayOfNulls<ByteArray>(count)
                        // El códec entrega el cuadro sin girar: tamaño objetivo en esa orientación.
                        val swap = rotation % 180 != 0
                        val produced = SequentialDecoder.decode(
                            context, uri, startMs, durationMs, count,
                            targetWidth = if (swap) requestH else requestW,
                            targetHeight = if (swap) requestW else requestH
                        ) { index, bitmap ->
                            val rotated = rotate(bitmap, rotation)
                            val squared = square(rotated, side, crop)
                            encoded[index] = encodeFrame(squared, quality, text)
                            if (squared !== rotated) squared.recycle()
                            if (rotated !== bitmap) rotated.recycle()
                            onProgress(0.16f + 0.72f * (index + 1) / count, context.getString(R.string.frame_of, index + 1, count))
                        }
                        if (produced == count && encoded.all { it != null }) {
                            encoded.forEach { frames.add(WebpMuxer.Frame(it!!, frameDuration)) }
                            nativeFrames = count
                            DebugLog.d("decoder secuencial: $count cuadros en ${System.currentTimeMillis() - startedAt} ms")
                        } else {
                            DebugLog.d("decoder secuencial incompleto ($produced/$count); usando retriever")
                        }
                    } catch (e: CancellationException) {
                        throw e // el usuario canceló: no probar con el retriever
                    } catch (e: Exception) {
                        DebugLog.e("decoder secuencial falló; usando MediaMetadataRetriever", e)
                    }
                }

                // 2) Respaldo fiable: MediaMetadataRetriever, un cuadro cada vez.
                if (nativeFrames <= 0) {
                    frames.clear()
                    val retriever = MediaMetadataRetriever()
                    retriever.setDataSource(context, uri)
                    try {
                        for (i in 0 until count) {
                            val timeUs = (startMs + ((i + 0.5) * durationMs / count).toLong()) * 1000
                            retrieverFrame(retriever, timeUs, requestW, requestH, rotation, safeW, safeH, side, crop, quality, text)
                                ?.let { frames.add(WebpMuxer.Frame(it, frameDuration)) }
                            onProgress(0.16f + 0.72f * (i + 1) / count, context.getString(R.string.frame_of, i + 1, count))
                        }
                    } finally {
                        retriever.release()
                    }
                }
            }

            Kind.GIF -> {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException(context.getString(R.string.gif_read_failed))
                val movie = Movie.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw IllegalStateException(context.getString(R.string.gif_unsupported))
                val gifDuration = movie.duration().coerceAtLeast(1)
                val movieW = movie.width().coerceAtLeast(1)
                val movieH = movie.height().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val (dx, dy, dw, _) = Crop.placement(crop, movieW, movieH, side).toList()
                val scale = dw / (crop.width * movieW)

                for (i in 0 until count) {
                    val time = ((startMs + ((i + 0.5) * durationMs / count).toLong()) % gifDuration).toInt()
                    bitmap.eraseColor(Color.TRANSPARENT)
                    canvas.save()
                    orient(canvas, crop, side)
                    canvas.clipRect(dx, dy, side - dx, side - dy)
                    canvas.translate(dx - crop.left * movieW * scale, dy - crop.top * movieH * scale)
                    canvas.scale(scale, scale)
                    movie.setTime(time)
                    movie.draw(canvas, 0f, 0f)
                    canvas.restore()
                    frames.add(WebpMuxer.Frame(encodeFrame(bitmap, quality, text), frameDuration))
                    onProgress(0.16f + 0.72f * (i + 1) / count, context.getString(R.string.frame_of, i + 1, count))
                }
                bitmap.recycle()
            }

            Kind.IMAGE -> {
                val zoomed = (side / max(crop.width, crop.height)).roundToInt().coerceAtMost(MAX_IMAGE_TARGET)
                val bitmap = decodeImage(context, uri, zoomed)
                val squared = square(bitmap, side, crop)
                frames.add(WebpMuxer.Frame(encodeFrame(squared, quality, text), frameDuration))
                if (squared !== bitmap) squared.recycle()
                bitmap.recycle()
                onProgress(0.88f, context.getString(R.string.image_ready))
            }

            Kind.STICKER -> Unit // descartado por el check de arriba
        }

        if (frames.isEmpty()) throw IllegalStateException(context.getString(R.string.no_frames))
        if (kind == Kind.IMAGE) return frames

        val perFrame = max(10, (durationMs / frames.size).toInt())
        val timed = frames.map { WebpMuxer.Frame(it.data, perFrame) }
        return dedupe(timed)
    }

    private fun dedupe(frames: List<WebpMuxer.Frame>): List<WebpMuxer.Frame> {
        val out = ArrayList<WebpMuxer.Frame>(frames.size)
        for (frame in frames) {
            val last = out.lastOrNull()
            if (last != null && last.data.contentEquals(frame.data)) {
                out[out.size - 1] = WebpMuxer.Frame(
                    last.data,
                    (last.durationMs + frame.durationMs).coerceAtMost(0xFFFFFF)
                )
            } else {
                out.add(frame)
            }
        }
        return out
    }

    // ------------------------------------------------------------------ imagen

    private fun decodeImage(context: Context, uri: Uri, target: Int): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException(context.getString(R.string.image_read_failed))
        }
        var sample = 1
        val maxDimension = max(bounds.outWidth, bounds.outHeight)
        while (maxDimension / sample > target * 2) sample *= 2

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalStateException(context.getString(R.string.image_read_failed))
    }

    /** Un cuadro del vídeo ya orientado, cuadrado y codificado; null si el retriever no lo da. */
    private fun retrieverFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        requestW: Int,
        requestH: Int,
        rotation: Int,
        displayW: Int,
        displayH: Int,
        side: Int,
        crop: Crop,
        quality: Int,
        text: StickerText?
    ): ByteArray? {
        val raw = try {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, requestW, requestH)
        } catch (e: Exception) {
            null
        } ?: try {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        } catch (e: Exception) {
            null
        } ?: return null

        var current = raw
        if (current.config == Bitmap.Config.HARDWARE) {
            val copy = current.copy(Bitmap.Config.ARGB_8888, false)
            current.recycle()
            current = copy
        }
        val rotated = orientRetrieverFrame(current, rotation, displayW, displayH)
        val squared = square(rotated, side, crop)
        val data = encodeFrame(squared, quality, text)
        if (squared !== rotated) squared.recycle()
        if (rotated !== current) rotated.recycle()
        current.recycle()
        return data
    }

    /**
     * Escala a la que pedir el fotograma completo para que el recorte llegue a [side] px.
     * No se amplía por encima del original (salvo que todo él sea menor que el sticker).
     */
    fun decodeScale(side: Int, width: Int, height: Int, crop: Crop): Float {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val wanted = side / max(crop.width * w, crop.height * h).coerceAtLeast(1f)
        return min(wanted, max(1f, side.toFloat() / max(w, h)))
    }

    /** Encaja el recorte en un cuadrado de [side]; lo que sobra queda transparente. */
    private fun square(source: Bitmap, side: Int, crop: Crop): Bitmap {
        val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val (left, top, drawW, drawH) = Crop.placement(crop, source.width, source.height, side).toList()
        val src = Rect(
            (crop.left * source.width).roundToInt(), (crop.top * source.height).roundToInt(),
            (crop.right * source.width).roundToInt(), (crop.bottom * source.height).roundToInt()
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        orient(canvas, crop, side)
        canvas.drawBitmap(source, src, RectF(left, top, left + drawW, top + drawH), paint)
        return output
    }

    /** Giro y espejo del sticker alrededor de su centro (lo dibujado después sale espejado y luego girado). */
    private fun orient(canvas: Canvas, crop: Crop, side: Int) {
        val c = side / 2f
        canvas.rotate(crop.turns * 90f, c, c)
        if (crop.mirror) canvas.scale(-1f, 1f, c, c)
    }

    /**
     * MediaMetadataRetriever ya aplica la rotación de los metadatos en este dispositivo (y en Android
     * moderno en general); girar otra vez dejaba de lado los vídeos de cámara. Solo se gira si el
     * fotograma aún no tiene la orientación de pantalla (por si algún dispositivo no la aplica).
     * Con 180° no se puede saber por la forma: se asume ya aplicada, como con 90/270.
     */
    internal fun orientRetrieverFrame(frame: Bitmap, rotation: Int, displayW: Int, displayH: Int): Bitmap {
        if (rotation % 180 == 0) return frame
        val frameIsPortrait = frame.height > frame.width
        val displayIsPortrait = displayH > displayW
        return if (frameIsPortrait == displayIsPortrait) frame else rotate(frame, rotation)
    }

    internal fun rotate(source: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return source
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun encodeFrame(bitmap: Bitmap, quality: Int, text: StickerText?): ByteArray {
        text?.drawOn(bitmap)
        val out = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }
        if (!safe.compress(format, quality.coerceIn(1, 100), out)) {
            if (safe !== bitmap) safe.recycle()
            throw IllegalStateException("No se pudo codificar el cuadro WebP")
        }
        if (safe !== bitmap) safe.recycle()
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ EXIF

    private fun buildExif(packName: String, publisher: String, soundSha: String?): ByteArray {
        val name = packName.trim().take(128)
        val author = publisher.trim().take(128)
        val meta = JSONObject()
        meta.put("sticker-pack-id", packId(name, author))
        if (name.isNotEmpty()) meta.put("sticker-pack-name", name)
        if (author.isNotEmpty()) meta.put("sticker-pack-publisher", author)
        if (soundSha != null) {
            meta.put("emojis", JSONArray().put("🔊"))
            meta.put("sound-sha256", soundSha)
        }

        val json = meta.toString().toByteArray(Charsets.UTF_8)
        val out = ByteArray(26 + json.size)
        out[0] = 0x4D
        out[1] = 0x4D
        out[2] = 0x00
        out[3] = 0x2A
        writeIntBe(out, 4, 8)
        writeShortBe(out, 8, 1)
        writeShortBe(out, 10, 0x5741)
        writeShortBe(out, 12, 7)
        writeIntBe(out, 14, json.size)
        writeIntBe(out, 18, 26)
        writeIntBe(out, 22, 0)
        json.copyInto(out, 26)
        return out
    }

    private fun packId(name: String, author: String): String {
        if (name.isEmpty() && author.isEmpty()) return UUID.randomUUID().toString()
        val seed = "stickers-con-sonido|$name|$author".toByteArray(Charsets.UTF_8)
        return UUID.nameUUIDFromBytes(seed).toString()
    }

    private fun writeIntBe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value shr 24) and 0xFF).toByte()
        out[offset + 1] = ((value shr 16) and 0xFF).toByte()
        out[offset + 2] = ((value shr 8) and 0xFF).toByte()
        out[offset + 3] = (value and 0xFF).toByte()
    }

    private fun writeShortBe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value shr 8) and 0xFF).toByte()
        out[offset + 1] = (value and 0xFF).toByte()
    }
}
