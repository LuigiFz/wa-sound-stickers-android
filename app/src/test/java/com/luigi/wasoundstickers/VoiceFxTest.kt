package com.luigi.wasoundstickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceFxTest {

    private val rate = 48000
    private val tone = FloatArray(rate) { 0.5f * sin(2 * PI * 200 * it / rate).toFloat() }

    /** Frecuencia por cruces ascendentes por cero, lejos de los bordes. */
    private fun frequency(pcm: FloatArray): Float {
        val from = rate / 4
        val to = rate * 3 / 4
        val crossings = (from until to).count { pcm[it - 1] < 0f && pcm[it] >= 0f }
        return crossings * rate.toFloat() / (to - from)
    }

    @Test
    fun `ningún efecto cambia la duración ni el volumen máximo`() {
        VoiceFx.entries.forEach { fx ->
            val out = fx.apply(tone, rate)
            assertEquals("$fx", tone.size, out.size)
            assertEquals("$fx", 0.5f, out.maxOf { abs(it) }, 0.01f)
        }
    }

    @Test
    fun `ardilla sube el tono y grave lo baja`() {
        assertEquals(320f, frequency(VoiceFx.SQUIRREL.apply(tone, rate)), 10f)
        assertEquals(140f, frequency(VoiceFx.DEEP.apply(tone, rate)), 10f)
    }

    @Test
    fun `el eco repite el sonido más flojo`() {
        val out = VoiceFx.ECHO.apply(FloatArray(rate).also { it[0] = 1f }, rate)
        assertEquals(0.45f, out[rate * 180 / 1000], 1e-6f)
    }

    @Test
    fun `normal devuelve el mismo audio y el silencio o un audio mínimo no fallan`() {
        assertSame(tone, VoiceFx.NONE.apply(tone, rate))
        VoiceFx.entries.forEach { fx ->
            assertEquals(0f, fx.apply(FloatArray(5000), rate).max(), 0f)
            assertEquals(3, fx.apply(floatArrayOf(0.1f, -0.2f, 0.1f), rate).size)
            assertEquals(0, fx.apply(FloatArray(0), rate).size)
        }
    }
}
