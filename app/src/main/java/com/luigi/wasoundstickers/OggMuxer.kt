package com.luigi.wasoundstickers

import java.io.ByteArrayOutputStream

/**
 * Muxer Ogg/Opus mínimo (RFC 3533 + RFC 7845).
 * Recibe paquetes Opus ya codificados por MediaCodec y arma OpusHead, OpusTags y páginas de audio.
 */
object OggMuxer {

    private val crcTable = IntArray(256) { index ->
        var r = index shl 24
        repeat(8) {
            r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04c11db7 else r shl 1
        }
        r
    }

    private fun crc(bytes: ByteArray): Int {
        var c = 0
        for (b in bytes) {
            c = (c shl 8) xor crcTable[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        return c
    }

    private fun putIntLe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun putLongLe(out: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            out[offset + i] = ((value shr (8 * i)) and 0xFF).toByte()
        }
    }

    private fun segmentsFor(packet: ByteArray): Int = packet.size / 255 + 1

    private fun page(
        headerType: Int,
        granule: Long,
        serial: Int,
        sequence: Int,
        packets: List<ByteArray>
    ): ByteArray {
        val segments = ArrayList<Int>()
        for (packet in packets) {
            var remaining = packet.size
            while (remaining >= 255) {
                segments.add(255)
                remaining -= 255
            }
            segments.add(remaining)
        }
        require(segments.size <= 255) { "Demasiados segmentos en una página Ogg" }

        val dataSize = packets.sumOf { it.size }
        val headerSize = 27 + segments.size
        val out = ByteArray(headerSize + dataSize)
        out[0] = 'O'.code.toByte()
        out[1] = 'g'.code.toByte()
        out[2] = 'g'.code.toByte()
        out[3] = 'S'.code.toByte()
        out[4] = 0
        out[5] = headerType.toByte()
        putLongLe(out, 6, granule)
        putIntLe(out, 14, serial)
        putIntLe(out, 18, sequence)
        // CRC en 22..25 queda a cero durante el cálculo.
        out[26] = segments.size.toByte()
        for (i in segments.indices) out[27 + i] = segments[i].toByte()

        var offset = headerSize
        for (packet in packets) {
            packet.copyInto(out, offset)
            offset += packet.size
        }
        putIntLe(out, 22, crc(out))
        return out
    }

    fun buildOpus(packets: List<ByteArray>, preSkip: Int, totalSamples: Long): ByteArray {
        require(packets.isNotEmpty()) { "No hay paquetes Opus" }
        val serial = (System.nanoTime() and 0xFFFFFFFFL).toInt()

        val head = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[8] = 1                                   // versión
        head[9] = 1                                   // canales
        head[10] = (preSkip and 0xFF).toByte()
        head[11] = ((preSkip shr 8) and 0xFF).toByte()
        putIntLe(head, 12, 48000)
        // output gain (14..15) y channel mapping (16..18) quedan en cero.

        val vendor = "WA Sound Stickers".toByteArray(Charsets.US_ASCII)
        val tags = ByteArray(8 + 4 + vendor.size + 4)
        "OpusTags".toByteArray(Charsets.US_ASCII).copyInto(tags, 0)
        putIntLe(tags, 8, vendor.size)
        vendor.copyInto(tags, 12)
        // user comment count = 0 en los últimos 4 bytes.

        val out = ByteArrayOutputStream()
        out.write(page(0x02, 0L, serial, 0, listOf(head)))
        out.write(page(0x00, 0L, serial, 1, listOf(tags)))

        var sequence = 2
        var packetIndex = 0
        var sampleCursor = 0L
        val finalGranule = preSkip + totalSamples

        while (packetIndex < packets.size) {
            val group = ArrayList<ByteArray>()
            var segmentCount = 0
            while (packetIndex < packets.size) {
                val packet = packets[packetIndex]
                val needed = segmentsFor(packet)
                if (group.isNotEmpty() && segmentCount + needed > 255) break
                group.add(packet)
                segmentCount += needed
                packetIndex++
            }
            sampleCursor += group.size * 960L
            val last = packetIndex >= packets.size
            val granule = if (last) finalGranule else minOf(finalGranule, preSkip + sampleCursor)
            out.write(page(if (last) 0x04 else 0x00, granule, serial, sequence++, group))
        }
        return out.toByteArray()
    }
}
