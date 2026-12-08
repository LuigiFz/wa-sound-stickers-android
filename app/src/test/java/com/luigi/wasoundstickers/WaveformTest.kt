package com.luigi.wasoundstickers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WaveformTest {

    @Test
    fun `cada barra es el volumen de su tramo y la más alta vale 1`() {
        // Primera mitad en silencio, segunda a volumen constante 0.5.
        val pcm = FloatArray(8) { if (it < 4) 0f else 0.5f }
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), AudioPipeline.binPeaks(pcm, 4), 1e-6f)
    }

    @Test
    fun `audio en silencio da todas las barras a cero`() {
        assertArrayEquals(FloatArray(3), AudioPipeline.binPeaks(FloatArray(10), 3), 0f)
    }

    @Test
    fun `con más barras que muestras no falla`() {
        val bars = AudioPipeline.binPeaks(floatArrayOf(0.2f, -0.4f), 5)
        assertEquals(5, bars.size)
        assertEquals(1f, bars.max(), 1e-6f)
    }
}
