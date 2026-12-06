package com.luigi.wasoundstickers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerImportTest {

    /** Un WebP estático mínimo (como el de Bitmap.compress) con un chunk VP8L de relleno. */
    private fun fakeFrame(fill: Byte): ByteArray {
        val payload = ByteArray(6) { fill }
        val body = "WEBP".toByteArray() + "VP8L".toByteArray() + le32(payload.size) + payload
        return "RIFF".toByteArray() + le32(body.size) + body
    }

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun ByteArray.contains(part: ByteArray): Boolean =
        (0..size - part.size).any { i -> part.indices.all { this[i + it] == part[it] } }

    @Test
    fun `sticker animado conserva sus cuadros y cambia solo el EXIF`() {
        val oldExif = "EXIF-VIEJO".toByteArray()
        val newExif = "EXIF-NUEVO-CON-SONIDO".toByteArray()
        val original = WebpMuxer.build(
            listOf(WebpMuxer.Frame(fakeFrame(1), 40), WebpMuxer.Frame(fakeFrame(2), 60)), 512, oldExif
        )

        val out = WebpMuxer.replaceExif(original, newExif)

        assertEquals(WebpMuxer.Info(512, 512, 2, 100), WebpMuxer.animationInfo(out))
        assertTrue(out.contains(newExif))
        assertFalse(out.contains(oldExif))
        // Tamaño RIFF coherente con el archivo.
        assertArrayEquals(le32(out.size - 8), out.copyOfRange(4, 8))
        // Flag EXIF puesto en VP8X.
        assertTrue(out[20].toInt() and 0x08 != 0)
    }

    @Test
    fun `un webp estatico o basura no cuenta como sticker animado`() {
        assertNull(WebpMuxer.animationInfo(fakeFrame(1)))
        assertNull(WebpMuxer.animationInfo(ByteArray(40)))
    }

    @Test
    fun `recorte cuadrado centrado segun la orientacion`() {
        assertEquals(Crop(0.21875f, 0f, 0.78125f, 1f), Crop.centeredSquare(1920, 1080))
        assertEquals(Crop.FULL, Crop.centeredSquare(500, 500))
    }

    @Test
    fun `mover y hacer zoom nunca saca el recorte del fotograma`() {
        val c = Crop(0.2f, 0.2f, 0.6f, 0.6f).moved(5f, -5f)
        assertArrayEquals(floatArrayOf(0.6f, 0f, 1f, 0.4f), floatArrayOf(c.left, c.top, c.right, c.bottom), 1e-5f)
        val zoomedOut = Crop(0.6f, 0.6f, 1f, 1f).scaled(10f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(zoomedOut.left, zoomedOut.top, zoomedOut.right, zoomedOut.bottom), 1e-5f)
        val zoomedIn = Crop.FULL.scaled(0.001f)
        assertEquals(Crop.MIN, zoomedIn.width, 1e-4f)
    }

    @Test
    fun `esquina libre cambia la proporcion y respeta el minimo`() {
        val c = Crop.FULL.withCorner(2, 0.5f, 0.25f)
        assertEquals(Crop(0f, 0f, 0.5f, 0.25f), c)
        val tiny = Crop.FULL.withCorner(0, 1f, 1f)
        assertEquals(1f - Crop.MIN, tiny.left, 1e-4f)
    }

    @Test
    fun `un recorte no cuadrado se encaja con bordes transparentes`() {
        // 1000×500 px de recorte en un sticker de 512: ancho completo, centrado en vertical.
        val p = Crop.placement(Crop.FULL, 1000, 500, 512)
        assertArrayEquals(floatArrayOf(0f, 128f, 512f, 256f), p, 1e-3f)
    }
}
