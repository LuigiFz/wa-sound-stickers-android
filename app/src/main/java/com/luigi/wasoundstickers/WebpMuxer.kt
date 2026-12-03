package com.luigi.wasoundstickers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Muxer WebP animado, escrito desde cero según el contenedor RIFF de Google.
 * No depende de libwebp: recibe cuadros WebP ya codificados y los envuelve en ANIM/ANMF.
 */
object WebpMuxer {

    data class Frame(val data: ByteArray, val durationMs: Int)

    private fun le32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun u24(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte()
    )

    private fun chunk(fourcc: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(fourcc.toByteArray(Charsets.US_ASCII))
        out.write(le32(data.size))
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    /** Extrae VP8 / VP8L / ALPH de un WebP estático generado por Bitmap.compress. */
    private fun frameChunks(webp: ByteArray): List<Pair<String, ByteArray>> {
        val chunks = ArrayList<Pair<String, ByteArray>>()
        if (webp.size < 12) return chunks
        var offset = 12
        while (offset + 8 <= webp.size) {
            val fourcc = String(webp, offset, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(webp, offset + 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN).int
            if (size < 0 || offset + 8 + size > webp.size) break
            val data = webp.copyOfRange(offset + 8, offset + 8 + size)
            if (fourcc == "VP8 " || fourcc == "VP8L" || fourcc == "ALPH") {
                chunks.add(fourcc to data)
            }
            offset += 8 + size + (size and 1)
        }
        return chunks
    }

    fun build(frames: List<Frame>, side: Int, exif: ByteArray): ByteArray {
        require(frames.isNotEmpty()) { "No hay cuadros para el sticker" }

        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))

        // VP8X: animación + EXIF (+ alfa si algún cuadro lo trae, p. ej. modo Encajar), lienzo cuadrado.
        val hasAlpha = frames.any { frame -> frameChunks(frame.data).any { it.first == "ALPH" || it.first == "VP8L" } }
        val vp8x = ByteArray(10)
        vp8x[0] = (0x02 or 0x08 or (if (hasAlpha) 0x10 else 0)).toByte()
        u24(side - 1).copyInto(vp8x, 4)
        u24(side - 1).copyInto(vp8x, 7)
        body.write(chunk("VP8X", vp8x))

        // ANIM: fondo transparente, bucle infinito.
        val anim = ByteArray(6)
        anim[4] = 0
        anim[5] = 0
        body.write(chunk("ANIM", anim))

        for (frame in frames) {
            val payload = ByteArrayOutputStream()
            val parts = frameChunks(frame.data)
            require(parts.isNotEmpty()) { "Cuadro WebP inválido" }
            for ((fourcc, data) in parts) payload.write(chunk(fourcc, data))

            val header = ByteArray(16)
            u24(0).copyInto(header, 0)   // x
            u24(0).copyInto(header, 3)   // y
            u24(side - 1).copyInto(header, 6)
            u24(side - 1).copyInto(header, 9)
            u24(frame.durationMs.coerceIn(1, 0xFFFFFF)).copyInto(header, 12)
            header[15] = 0x02            // disponer al fondo, sin mezcla
            body.write(chunk("ANMF", header + payload.toByteArray()))
        }

        body.write(chunk("EXIF", exif))

        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream(8 + bodyBytes.size)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(bodyBytes.size))
        out.write(bodyBytes)
        return out.toByteArray()
    }
}
