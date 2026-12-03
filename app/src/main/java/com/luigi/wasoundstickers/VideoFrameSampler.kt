package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodifica el vídeo en orden con MediaCodec y entrega cuadros ya escalados.
 * Mucho más rápido que pedir un frame por seek a MediaMetadataRetriever.
 */
object VideoFrameSampler {

    fun sample(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        fps: Int,
        side: Int,
        rotation: Int,
        onFrame: (Bitmap) -> Boolean
    ): Int {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val candidate = extractor.getTrackFormat(i)
            val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                track = i
                format = candidate
                break
            }
        }
        require(track >= 0 && format != null) { "El archivo no tiene pista de vídeo" }
        extractor.selectTrack(track)

        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val rot = ((rotation % 360) + 360) % 360
        val displayW = if (rot == 90 || rot == 270) height else width
        val displayH = if (rot == 90 || rot == 270) width else height
        val scale = max(side.toFloat() / displayW.coerceAtLeast(1), side.toFloat() / displayH.coerceAtLeast(1))
        val reqW = max(2, ((displayW * scale).roundToInt()) and 0xFFFFFFFE.toInt())
        val reqH = max(2, ((displayH * scale).roundToInt()) and 0xFFFFFFFE.toInt())

        val reader = ImageReader.newInstance(reqW, reqH, ImageFormat.YUV_420_888, 3)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, reader.surface, null, 0)
        codec.start()

        val seekMs = (startMs - 600L).coerceAtLeast(0L)
        if (seekMs > 0L) {
            extractor.seekTo(seekMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        }

        val count = max(1, (durationMs * fps / 1000.0).roundToInt())
        val stepUs = 1_000_000L / fps
        var nextUs = startMs * 1000L
        val endUs = (startMs + durationMs) * 1000L
        var emitted = 0

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone && emitted < count) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val render = !isConfig && !isEos
                    val ptsUs = info.presentationTimeUs
                    codec.releaseOutputBuffer(outIndex, render)

                    if (render) {
                        var image = reader.acquireLatestImage()
                        var tries = 0
                        while (image == null && tries < 6) {
                            tries++
                            try { Thread.sleep(2) } catch (e: InterruptedException) { }
                            image = reader.acquireLatestImage()
                        }
                        if (image != null) {
                            try {
                                if (ptsUs >= nextUs && ptsUs <= endUs + stepUs) {
                                    val bitmap = imageToBitmap(image)
                                    val keep = onFrame(bitmap)
                                    bitmap.recycle()
                                    emitted++
                                    nextUs += stepUs
                                    if (!keep) outputDone = true
                                }
                            } finally {
                                image.close()
                            }
                        }
                    }

                    if (isEos) outputDone = true
                }
            }
        } finally {
            try { codec.stop() } catch (e: Exception) { }
            codec.release()
            reader.close()
            extractor.release()
        }

        require(emitted > 0) { "El decoder no produjo cuadros" }
        return emitted
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPixel = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPixel = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPixel = vPlane.pixelStride
        val yLimit = yBuffer.limit()
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val yBase = y * yRow
            val uvBase = (y / 2) * uRow
            val vvBase = (y / 2) * vRow
            for (x in 0 until w) {
                val yi = yBase + x * yPixel
                val ui = uvBase + (x / 2) * uPixel
                val vi = vvBase + (x / 2) * vPixel
                val yv = if (yi < yLimit) yBuffer.get(yi).toInt() and 0xFF else 16
                val uv = if (ui < uLimit) uBuffer.get(ui).toInt() and 0xFF else 128
                val vv = if (vi < vLimit) vBuffer.get(vi).toInt() and 0xFF else 128
                val c = yv - 16
                val d = uv - 128
                val e = vv - 128
                val r = (298 * c + 409 * e + 128) shr 8
                val g = (298 * c - 100 * d - 208 * e + 128) shr 8
                val b = (298 * c + 516 * d + 128) shr 8
                pixels[y * w + x] =
                    (0xFF shl 24) or
                        (r.coerceIn(0, 255) shl 16) or
                        (g.coerceIn(0, 255) shl 8) or
                        b.coerceIn(0, 255)
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
