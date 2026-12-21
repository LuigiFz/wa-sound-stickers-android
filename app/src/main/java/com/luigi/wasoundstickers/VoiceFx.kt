package com.luigi.wasoundstickers

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Efectos de voz sobre PCM mono. Ninguno cambia la duración: el sticker y la sincronía no se mueven. */
enum class VoiceFx {
    NONE, SQUIRREL, DEEP, ROBOT, ECHO;

    fun apply(pcm: FloatArray, sampleRate: Int): FloatArray {
        if (pcm.isEmpty()) return pcm
        val out = when (this) {
            NONE -> return pcm
            SQUIRREL -> pitchShift(pcm, SQUIRREL_PITCH, sampleRate)
            DEEP -> pitchShift(pcm, DEEP_PITCH, sampleRate)
            ROBOT -> robot(pcm, sampleRate)
            ECHO -> feedback(pcm, sampleRate * ECHO_MS / 1000, ECHO_DECAY)
        }
        return matchPeak(out, pcm)
    }

    private companion object {
        const val SQUIRREL_PITCH = 1.6f
        const val DEEP_PITCH = 0.7f
        const val ROBOT_HZ = 55.0
        const val ROBOT_COMB_MS = 8
        const val ROBOT_COMB_DECAY = 0.6f
        const val ECHO_MS = 180
        const val ECHO_DECAY = 0.45f
        /** Se compara 1 de cada 4 muestras al buscar el encaje: suficiente para voz y 16 veces más rápido. */
        const val SEARCH_STEP = 4

        /** Alarga el audio sin cambiar el tono y luego lo lee más deprisa (o despacio): cambia solo el tono. */
        fun pitchShift(pcm: FloatArray, factor: Float, sampleRate: Int): FloatArray {
            val stretched = stretch(pcm, factor, sampleRate)
            return FloatArray(pcm.size) { i ->
                val position = i * factor.toDouble()
                val i0 = position.toInt()
                val fraction = (position - i0).toFloat()
                stretched.at(i0) * (1f - fraction) + stretched.at(i0 + 1) * fraction
            }
        }

        /** WSOLA: solapa trozos de 40 ms, eligiendo cada uno donde mejor continúa la onda del anterior. */
        fun stretch(pcm: FloatArray, factor: Float, sampleRate: Int): FloatArray {
            val hop = sampleRate / 50
            val frame = hop * 2
            val search = sampleRate / 100
            val out = FloatArray((pcm.size * factor).toInt() + frame + 2)
            var previous = 0
            var k = 0
            while (k * hop + frame <= out.size) {
                val ideal = (k * hop / factor).roundToInt()
                val from = if (k == 0) 0 else bestMatch(pcm, previous + hop, ideal, search, hop)
                for (i in 0 until frame) {
                    val window = 0.5f - 0.5f * cos(2 * PI * i / frame).toFloat()
                    out[k * hop + i] += pcm.at(from + i) * window
                }
                previous = from
                k++
            }
            return out
        }

        fun bestMatch(pcm: FloatArray, target: Int, ideal: Int, search: Int, length: Int): Int {
            var best = ideal
            var bestScore = 0f
            for (candidate in ideal - search..ideal + search step SEARCH_STEP) {
                var dot = 0f
                var energy = 1e-6f
                for (i in 0 until length step SEARCH_STEP) {
                    val sample = pcm.at(candidate + i)
                    dot += sample * pcm.at(target + i)
                    energy += sample * sample
                }
                val score = dot / sqrt(energy)
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
            return best
        }

        fun robot(pcm: FloatArray, sampleRate: Int): FloatArray {
            val modulated = FloatArray(pcm.size) { i ->
                pcm[i] * sin(2 * PI * ROBOT_HZ * i / sampleRate).toFloat()
            }
            return feedback(modulated, sampleRate * ROBOT_COMB_MS / 1000, ROBOT_COMB_DECAY)
        }

        fun feedback(pcm: FloatArray, delay: Int, decay: Float): FloatArray {
            val out = pcm.copyOf()
            for (i in delay until out.size) out[i] += out[i - delay] * decay
            return out
        }

        /** Mismo volumen máximo que el original: ni satura ni se queda bajo. */
        fun matchPeak(out: FloatArray, original: FloatArray): FloatArray {
            val peak = out.maxOf { abs(it) }
            if (peak == 0f) return out
            val gain = original.maxOf { abs(it) } / peak
            return FloatArray(out.size) { out[it] * gain }
        }

        fun FloatArray.at(index: Int): Float = if (index in indices) this[index] else 0f
    }
}
