package com.luigi.wasoundstickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    @Test
    fun `beta mas nueva gana a la anterior`() {
        assertTrue(UpdateChecker.compareVersions("0.9.0-beta.3", "0.9.0-beta.2") > 0)
        assertTrue(UpdateChecker.compareVersions("0.9.0-beta.10", "0.9.0-beta.9") > 0)
    }

    @Test
    fun `estable gana a cualquier beta de la misma version`() {
        assertTrue(UpdateChecker.compareVersions("0.9.0", "0.9.0-beta.9") > 0)
        assertTrue(UpdateChecker.compareVersions("0.9.0-beta.9", "0.9.0") < 0)
    }

    @Test
    fun `los numeros mandan sobre la etiqueta`() {
        assertTrue(UpdateChecker.compareVersions("0.10.0-beta.1", "0.9.0") > 0)
        assertTrue(UpdateChecker.compareVersions("1.0.0", "0.9.9") > 0)
        assertEquals(0, UpdateChecker.compareVersions("0.9.0-beta.2", "0.9.0-beta.2"))
    }

    @Test
    fun `novedades salen limpias de las notas de la release`() {
        val body = """
            # Sound Stickers 0.9.0-beta.3

            > [!WARNING]
            > Aviso.

            ## Novedades

            - **Creación más rápida.** Ver [detalles](https://example.com) y `código`.
            - Segundo punto.

            ## Instalación

            - No debe salir.
        """.trimIndent()
        assertEquals(
            listOf("Creación más rápida. Ver detalles y código.", "Segundo punto."),
            UpdateChecker.highlights(body)
        )
        assertEquals(emptyList<String>(), UpdateChecker.highlights("Sin sección de novedades"))
    }

    @Test
    fun `fps baja gradualmente segun lo que sobra`() {
        // Sobra poco: un escalón por debajo.
        assertEquals(24, StickerEngine.nextFps(30, 0.85))
        // Sobra mucho (la mitad): salta directo al escalón adecuado.
        assertEquals(12, StickerEngine.nextFps(30, 0.45))
        // 60 fps con el doble de tamaño: ~30 → 24 (con margen).
        assertEquals(24, StickerEngine.nextFps(60, 0.5))
        // Nunca por debajo del mínimo ni igual al actual.
        assertEquals(4, StickerEngine.nextFps(5, 0.01))
        assertEquals(4, StickerEngine.nextFps(4, 0.5))
    }
}
