package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.max
import kotlin.math.min

/**
 * Decodifica un tramo de vídeo de una sola pasada con MediaCodec, leyendo los píxeles con
 * getOutputImage (YUV_420_888), sin Surface ni ImageReader (ese camino se colgaba en el
 * dispositivo de pruebas). Mucho más rápido que pedir cada cuadro a MediaMetadataRetriever,
 * que vuelve a decodificar desde el keyframe en cada llamada.
 *
 * Cualquier problema (formato no soportado, 10 bits, sin progreso en 2 s) lanza una excepción
 * y el motor vuelve al retriever.
 */
object SequentialDecoder {

    private const val TIMEOUT_US = 10_000L
    private const val WATCHDOG_MS = 2_000L

    class Unsupported(message: String) : Exception(message)

    /**
     * Entrega [count] cuadros equiespaciados en [startMs, startMs + durationMs), en el centro de
     * cada intervalo (igual que el motor con el retriever). Cada cuadro es el primero decodificado
     * con tiempo ≥ al instante pedido. [onFrame] recibe el cuadro SIN girar y no debe reciclarlo.
     * Devuelve cuántos cuadros entregó.
     */
    fun decode(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        count: Int,
        targetWidth: Int,
        targetHeight: Int,
        onFrame: (index: Int, bitmap: Bitmap) -> Unit
    ): Int {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw Unsupported("sin pista de vídeo")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw Unsupported("sin mime")
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            // Para diagnosticar en otros teléfonos: qué códec y qué fps reales trae el vídeo.
            val sourceFps = runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
            DebugLog.d("decoder ${decoder.name} $mime fps origen=${sourceFps ?: "?"} cuadros pedidos=$count")
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val targetsUs = LongArray(count) { ((startMs + (it + 0.5) * durationMs / count) * 1000).toLong() }
            val info = MediaCodec.BufferInfo()
            var next = 0
            var inputDone = false
            var lastFrame: Bitmap? = null
            var lastProgress = System.currentTimeMillis()

            while (next < count) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex) ?: throw Unsupported("sin buffer de entrada")
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex >= 0) {
                    lastProgress = System.currentTimeMillis()
                    val endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val pts = info.presentationTimeUs
                    if (info.size > 0 && pts >= targetsUs[next]) {
                        val image = decoder.getOutputImage(outIndex) ?: throw Unsupported("getOutputImage nulo")
                        val bitmap = try {
                            toBitmap(image, targetWidth, targetHeight)
                        } finally {
                            image.close()
                        }
                        // Si el vídeo tiene menos fps que el sticker, un cuadro cubre varios instantes.
                        while (next < count && targetsUs[next] <= pts) {
                            onFrame(next, bitmap)
                            next++
                        }
                        lastFrame = bitmap
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (endOfStream) break
                } else if (System.currentTimeMillis() - lastProgress > WATCHDOG_MS) {
                    throw Unsupported("sin cuadros en ${WATCHDOG_MS} ms")
                }
            }

            // Final del vídeo antes del último instante: repetir el último cuadro.
            val tail = lastFrame
            if (tail != null) while (next < count) onFrame(next++, tail)
            return next
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /**
     * YUV_420_888 → ARGB, diezmando por un factor entero para acercarse a [targetW]×[targetH]
     * (el motor reescala después con filtro). BT.601 rango limitado, aritmética entera.
     */
    private fun toBitmap(image: Image, targetW: Int, targetH: Int): Bitmap {
        if (image.format != ImageFormat.YUV_420_888) throw Unsupported("formato ${image.format}")
        val crop = image.cropRect
        val srcW = crop.width()
        val srcH = crop.height()
        val step = max(1, min(srcW / max(1, targetW), srcH / max(1, targetH)))
        val outW = max(1, srcW / step)
        val outH = max(1, srcH / step)

        val planes = image.planes
        val y = planes[0]
        val u = planes[1]
        val v = planes[2]
        val yBytes = ByteArray(y.buffer.remaining()).also { y.buffer.get(it) }
        val uBytes = ByteArray(u.buffer.remaining()).also { u.buffer.get(it) }
        val vBytes = ByteArray(v.buffer.remaining()).also { v.buffer.get(it) }
        val yRow = y.rowStride
        val yPix = y.pixelStride
        val uvRow = u.rowStride
        val uvPix = u.pixelStride

        val pixels = IntArray(outW * outH)
        var o = 0
        for (oy in 0 until outH) {
            val sy = crop.top + oy * step
            val yBase = sy * yRow
            val uvBase = (sy shr 1) * uvRow
            for (ox in 0 until outW) {
                val sx = crop.left + ox * step
                val yy = ((yBytes[yBase + sx * yPix].toInt() and 0xFF) - 16).coerceAtLeast(0) * 1192
                val uvIndex = uvBase + (sx shr 1) * uvPix
                val cb = (uBytes[uvIndex].toInt() and 0xFF) - 128
                val cr = (vBytes[uvIndex].toInt() and 0xFF) - 128
                val r = ((yy + 1634 * cr) shr 10).coerceIn(0, 255)
                val g = ((yy - 833 * cr - 400 * cb) shr 10).coerceIn(0, 255)
                val b = ((yy + 2066 * cb) shr 10).coerceIn(0, 255)
                pixels[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }
}
