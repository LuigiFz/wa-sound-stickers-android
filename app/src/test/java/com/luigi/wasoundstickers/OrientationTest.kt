package com.luigi.wasoundstickers

import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationTest {

    /** Dónde acaba el punto (x, y), centrado en el sticker: primero espejo y luego giro a la derecha. */
    private fun place(c: Crop, x: Int, y: Int): Pair<Int, Int> {
        var px = if (c.mirror) -x else x
        var py = y
        repeat(c.turns) { val nx = -py; py = px; px = nx } // 90° a la derecha con y hacia abajo
        return px to py
    }

    @Test
    fun `cuatro giros vuelven al principio`() {
        var c = Crop.FULL
        repeat(4) { c = c.rotatedRight() }
        assertEquals(Crop.FULL, c)
    }

    @Test
    fun `girar lleva lo de arriba a la derecha`() {
        assertEquals(1 to 0, place(Crop.FULL.rotatedRight(), 0, -1))
    }

    @Test
    fun `voltear siempre es un espejo horizontal de lo que se ve, con cualquier giro`() {
        for (turns in 0..3) for (mirror in listOf(false, true)) {
            val before = Crop.FULL.copy(turns = turns, mirror = mirror)
            val (x, y) = place(before, 2, 1)
            assertEquals("turns=$turns mirror=$mirror", -x to y, place(before.flipped(), 2, 1))
        }
    }

    @Test
    fun `mover, ampliar o elegir otro encuadre conserva el giro`() {
        val turned = Crop(0.2f, 0.2f, 0.6f, 0.6f).rotatedRight().flipped()
        assertEquals(3 to true, turned.moved(0.1f, 0f).let { it.turns to it.mirror })
        assertEquals(3 to true, turned.scaled(0.5f).let { it.turns to it.mirror })
        assertEquals(3 to true, turned.withCorner(2, 0.9f, 0.9f).let { it.turns to it.mirror })
        assertEquals(Crop.FULL.copy(turns = 3, mirror = true), turned.withFrameOf(Crop.FULL))
    }
}
