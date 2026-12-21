package com.luigi.wasoundstickers

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Audio nativo: decodifica cualquier pista con MediaExtractor/MediaCodec,
 * la pasa a mono 48 kHz y la codifica a Opus (Ogg) con fallback AAC (M4A).
 */
object AudioPipeline {

    data class Encoded(
        val bytes: ByteArray,
        val mimeType: String,
        val seconds: Int,
        val bitrate: Int,
        val container: String
    )

    private const val SAMPLE_RATE = 48000
    private const val MAX_AUDIO_BYTES = 1_000_000
    private const val PRE_SKIP = 312

    fun encode(
        context: Context, uri: Uri, startMs: Long, durationMs: Long, fx: VoiceFx = VoiceFx.NONE
    ): Encoded {
        DebugLog.d("audio: decode uri=$uri start=${startMs}ms dur=${durationMs}ms efecto=$fx")
        val pcm = fadeEdges(fx.apply(decodeMono48k(context, uri, startMs, durationMs), SAMPLE_RATE))
        DebugLog.d("audio: pcm samples=${pcm.size}")
        var bitrate = bitrateFor(durationMs)
        val seconds = max(1, (durationMs / 1000.0).roundToInt())

        var opusFailure: Throwable? = null
        try {
            var packets = encodeOpus(pcm, bitrate)
            var ogg = OggMuxer.buildOpus(packets, PRE_SKIP, pcm.size.toLong())
            if (ogg.size > MAX_AUDIO_BYTES) {
                bitrate = max(12000, bitrate / 2)
                packets = encodeOpus(pcm, bitrate)
                ogg = OggMuxer.buildOpus(packets, PRE_SKIP, pcm.size.toLong())
            }
            if (ogg.size > MAX_AUDIO_BYTES) {
                throw IllegalStateException(context.getString(R.string.audio_over_1mb))
            }
            DebugLog.d("audio: Ogg ${ogg.size}B bitrate=$bitrate")
            return Encoded(ogg, "audio/ogg; codecs=opus", seconds, bitrate, "ogg")
        } catch (t: Throwable) {
            DebugLog.e("audio: Opus falló, probando AAC", t)
            opusFailure = t
        }

        // WhatsApp también acepta audio/mp4: útil si el equipo no trae encoder Opus.
        var aacBitrate = max(16000, bitrate)
        var m4a = encodeAacToM4a(context, pcm, aacBitrate)
        if (m4a.size > MAX_AUDIO_BYTES) {
            aacBitrate = max(16000, aacBitrate / 2)
            m4a = encodeAacToM4a(context, pcm, aacBitrate)
        }
        if (m4a.size > MAX_AUDIO_BYTES) {
            throw IllegalStateException(context.getString(R.string.audio_over_1mb), opusFailure)
        }
        DebugLog.d("audio: AAC ${m4a.size}B")
        return Encoded(m4a, "audio/mp4", seconds, aacBitrate, "m4a")
    }

    /**
     * Onda para la línea de tiempo: volumen (0..1) de [bars] tramos iguales de los primeros
     * [durationMs]. Null si el archivo no tiene audio o no se puede decodificar.
     */
    fun peaks(context: Context, uri: Uri, durationMs: Long, bars: Int): FloatArray? =
        // shortcut: decodifica todo a 48 kHz en memoria (~25 MB para 60 s); acumular por tramos si da OOM.
        runCatching { binPeaks(decodeMono48k(context, uri, 0, durationMs), bars) }
            .onFailure { DebugLog.e("audio: sin onda", it) }
            .getOrNull()

    /** RMS de cada tramo, normalizado para que el más alto valga 1. */
    internal fun binPeaks(pcm: FloatArray, bars: Int): FloatArray {
        val out = FloatArray(bars)
        if (pcm.isEmpty()) return out
        for (b in 0 until bars) {
            val from = (b.toLong() * pcm.size / bars).toInt()
            val to = max(from + 1, ((b + 1).toLong() * pcm.size / bars).toInt())
            var sum = 0.0
            for (i in from until to) sum += pcm[i] * pcm[i]
            out[b] = sqrt(sum / (to - from)).toFloat()
        }
        val top = out.max()
        if (top > 0f) for (b in out.indices) out[b] /= top
        return out
    }

    private fun bitrateFor(durationMs: Long): Int {
        val seconds = max(1.0, durationMs / 1000.0)
        val value = ((0.9 * MAX_AUDIO_BYTES * 8) / seconds).toInt()
        return value.coerceIn(12000, 32000)
    }

    // ------------------------------------------------------------------ decode

    private fun decodeMono48k(context: Context, uri: Uri, startMs: Long, durationMs: Long): FloatArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var trackIndex = -1
        var inputFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                trackIndex = i
                inputFormat = format
                break
            }
        }
        if (trackIndex < 0 || inputFormat == null) {
            extractor.release()
            throw IllegalStateException(context.getString(R.string.no_audio_track))
        }

        extractor.selectTrack(trackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
        val sourceRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = max(1, inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))

        val decoder = MediaCodec.createDecoderByType(mime)
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()

        var pcmRate = sourceRate
        var pcmChannels = channels
        var startSample = startMs * pcmRate / 1000
        var endSample = (startMs + durationMs) * pcmRate / 1000
        val mono = FloatList(((endSample - startSample).toInt()).coerceAtLeast(2048))

        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        var decodedSamples = 0L
        var inputDone = false
        var outputDone = false
        val info = MediaCodec.BufferInfo()

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex)!!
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

                val outIndex = decoder.dequeueOutputBuffer(info, 10_000)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = decoder.outputFormat
                    val newRate = try {
                        outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } catch (e: Exception) {
                        sourceRate
                    }
                    val newChannels = try {
                        max(1, outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    } catch (e: Exception) {
                        channels
                    }
                    pcmRate = newRate
                    pcmChannels = newChannels
                    startSample = startMs * pcmRate / 1000
                    endSample = (startMs + durationMs) * pcmRate / 1000
                    pcmEncoding = try {
                        outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } catch (e: Exception) {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                    DebugLog.d(
                        "audio: decoder in=$sourceRate/$channels out=$pcmRate/$pcmChannels " +
                            "enc=$pcmEncoding"
                    )
                } else if (outIndex >= 0) {
                    if (info.size > 0) {
                        val buffer = decoder.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val frames = appendPcm(
                            buffer, pcmEncoding, pcmChannels,
                            decodedSamples, startSample, endSample, mono
                        )
                        decodedSamples += frames
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }

                if (decodedSamples > endSample + pcmRate) outputDone = true
            }
        } finally {
            try { decoder.stop() } catch (e: Exception) { }
            decoder.release()
            extractor.release()
        }

        if (mono.size == 0) {
            throw IllegalStateException(context.getString(R.string.audio_segment_failed))
        }

        val source = mono.toArray()
        val targetSamples = max(1, (durationMs * SAMPLE_RATE / 1000).toInt())
        DebugLog.d("audio: sourceSamples=${source.size} pcmRate=$pcmRate target=$targetSamples")
        val resampled = FloatArray(targetSamples)
        if (source.size == 1) {
            resampled.fill(source[0])
        } else {
            val ratio = (source.size - 1).toDouble() / (targetSamples - 1).coerceAtLeast(1)
            for (i in 0 until targetSamples) {
                val position = i * ratio
                val i0 = position.toInt()
                val i1 = min(i0 + 1, source.size - 1)
                val fraction = (position - i0).toFloat()
                resampled[i] = source[i0] * (1f - fraction) + source[i1] * fraction
            }
        }

        return resampled
    }

    /** Fundido de 8 ms en los bordes para evitar clics. */
    private fun fadeEdges(pcm: FloatArray): FloatArray {
        val fade = min(384, pcm.size / 2)
        for (i in 0 until fade) {
            val gain = i / fade.toFloat()
            pcm[i] *= gain
            pcm[pcm.size - 1 - i] *= gain
        }
        return pcm
    }

    private fun appendPcm(
        buffer: ByteBuffer,
        encoding: Int,
        channels: Int,
        baseSample: Long,
        startSample: Long,
        endSample: Long,
        out: FloatList
    ): Long {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val frames: Int
        when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> {
                frames = buffer.remaining() / channels
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += ((buffer.get().toInt() and 0xFF) - 128) / 128f
                    }
                    if (baseSample + frame in startSample until endSample) out.add(sum / channels)
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                frames = buffer.remaining() / (4 * channels)
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += buffer.float
                    if (baseSample + frame in startSample until endSample) out.add(sum / channels)
                }
            }
            else -> {
                frames = buffer.remaining() / (2 * channels)
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += buffer.short / 32768f
                    if (baseSample + frame in startSample until endSample) out.add(sum / channels)
                }
            }
        }
        return frames.toLong()
    }

    // ------------------------------------------------------------------ encode

    private fun encodeOpus(pcm: FloatArray, bitrate: Int): List<ByteArray> {
        val format = MediaFormat.createAudioFormat("audio/opus", SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 960 * 2)
        }
        val codec = MediaCodec.createEncoderByType("audio/opus")
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val packets = ArrayList<ByteArray>()
        val info = MediaCodec.BufferInfo()
        val chunk = 960
        var offset = 0
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        buffer.clear()
                        val frames = min(chunk, pcm.size - offset)
                        if (frames <= 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0,
                                offset * 1_000_000L / SAMPLE_RATE,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            for (i in 0 until frames) {
                                shorts.put((pcm[offset + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                            }
                            codec.queueInputBuffer(
                                inIndex, 0, frames * 2,
                                offset * 1_000_000L / SAMPLE_RATE, 0
                            )
                            offset += frames
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val buffer = codec.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val packet = ByteArray(info.size)
                        buffer.get(packet)
                        packets.add(packet)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            try { codec.stop() } catch (e: Exception) { }
            codec.release()
        }
        if (packets.isEmpty()) throw IllegalStateException("El encoder Opus no produjo audio")
        return packets
    }

    private fun encodeAacToM4a(context: Context, pcm: FloatArray, bitrate: Int): ByteArray {
        val file = File(context.cacheDir, "wss_${System.nanoTime()}.m4a")
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 960 * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val info = MediaCodec.BufferInfo()
        val chunk = 960
        var offset = 0
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        buffer.clear()
                        val frames = min(chunk, pcm.size - offset)
                        if (frames <= 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0,
                                offset * 1_000_000L / SAMPLE_RATE,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            for (i in 0 until frames) {
                                shorts.put((pcm[offset + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                            }
                            codec.queueInputBuffer(
                                inIndex, 0, frames * 2,
                                offset * 1_000_000L / SAMPLE_RATE, 0
                            )
                            offset += frames
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (outIndex >= 0) {
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                        val buffer = codec.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex, buffer, info)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            try { if (muxerStarted) muxer.stop() } catch (e: Exception) { }
            try { muxer.release() } catch (e: Exception) { }
            try { codec.stop() } catch (e: Exception) { }
            codec.release()
        }

        return file.readBytes().also { file.delete() }
    }

    private class FloatList(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(1024))
        var size = 0
            private set

        fun add(value: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}
