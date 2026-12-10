package com.luigi.wasoundstickers

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Historial local de stickers creados: JSON + archivos en filesDir/recents.
 * Sin dependencias, sin nube. Guarda webp + audio y los metadatos para reenviar.
 */
object RecentsStore {

    private const val MAX = 20
    private const val INDEX = "index.json"

    data class Entry(
        val id: Long,
        val createdAt: Long,
        val webp: File,
        val audio: File,
        val audioMime: String,
        val audioContainer: String,
        val side: Int,
        val fps: Int,
        val frames: Int,
        val durationMs: Long,
        val seconds: Int,
        val packName: String,
        val publisher: String,
        val audioBitrate: Int
    ) {
        val animated: Boolean get() = frames > 1
        val hasSound: Boolean get() = audioMime.isNotEmpty()
    }

    private fun dir(context: Context): File =
        File(context.filesDir, "recents").apply { if (!exists()) mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), INDEX)

    private fun readIndex(context: Context): JSONArray {
        val f = indexFile(context)
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
    }

    private fun writeIndex(context: Context, array: JSONArray) {
        indexFile(context).writeText(array.toString())
    }

    private fun fromJson(context: Context, o: JSONObject): Entry {
        val d = dir(context)
        return Entry(
            id = o.getLong("id"),
            createdAt = o.optLong("createdAt", o.getLong("id")),
            webp = File(d, o.getString("webp")),
            audio = File(d, o.getString("audio")),
            audioMime = o.getString("audioMime"),
            audioContainer = o.getString("audioContainer"),
            side = o.getInt("side"),
            fps = o.getInt("fps"),
            frames = o.getInt("frames"),
            durationMs = o.getLong("durationMs"),
            seconds = o.getInt("seconds"),
            packName = o.optString("packName", ""),
            publisher = o.optString("publisher", ""),
            audioBitrate = o.optInt("audioBitrate", 0)
        )
    }

    /** Lista de recientes, el más nuevo primero. Descarta entradas con archivos perdidos. */
    fun list(context: Context): List<Entry> {
        val array = readIndex(context)
        val out = ArrayList<Entry>(array.length())
        for (i in 0 until array.length()) {
            val e = runCatching { fromJson(context, array.getJSONObject(i)) }.getOrNull() ?: continue
            if (e.webp.exists() && (!e.hasSound || e.audio.exists())) out.add(e)
        }
        return out.sortedByDescending { it.createdAt }
    }

    /** Guarda un resultado como nuevo reciente y poda los más viejos sobre MAX. */
    fun save(context: Context, result: StickerEngine.Result): Entry {
        val id = System.currentTimeMillis()
        val ext = if (result.audioMime.contains("mp4")) "m4a" else "ogg"
        val webp = File(dir(context), "$id.webp").apply { writeBytes(result.webp) }
        val audio = File(dir(context), if (result.hasSound) "$id.$ext" else "")
        if (result.hasSound) audio.writeBytes(result.audio)

        val o = JSONObject().apply {
            put("id", id)
            put("createdAt", id)
            put("webp", webp.name)
            put("audio", audio.name)
            put("audioMime", result.audioMime)
            put("audioContainer", result.audioContainer)
            put("side", result.side)
            put("fps", result.fps)
            put("frames", result.frames)
            put("durationMs", result.durationMs)
            put("seconds", result.seconds)
            put("packName", result.packName)
            put("publisher", result.publisher)
            put("audioBitrate", result.audioBitrate)
        }
        val array = readIndex(context)
        array.put(o)
        writeIndex(context, array)
        prune(context)
        return fromJson(context, o)
    }

    fun delete(context: Context, id: Long) {
        val array = readIndex(context)
        val kept = JSONArray()
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            if (item.getLong("id") == id) {
                File(dir(context), item.optString("webp")).delete()
                item.optString("audio").takeIf { it.isNotEmpty() }?.let { File(dir(context), it).delete() }
            } else {
                kept.put(item)
            }
        }
        writeIndex(context, kept)
    }

    /** Reconstruye un Result desde los archivos guardados, listo para reenviar. */
    fun toResult(entry: Entry): StickerEngine.Result = StickerEngine.Result(
        webp = entry.webp.readBytes(),
        audio = if (entry.hasSound) entry.audio.readBytes() else ByteArray(0),
        audioMime = entry.audioMime,
        audioContainer = entry.audioContainer,
        side = entry.side,
        fps = entry.fps,
        frames = entry.frames,
        durationMs = entry.durationMs,
        seconds = entry.seconds,
        packName = entry.packName,
        publisher = entry.publisher,
        audioBitrate = entry.audioBitrate
    )

    private fun prune(context: Context) {
        val entries = list(context)
        if (entries.size <= MAX) return
        entries.drop(MAX).forEach { delete(context, it.id) }
    }
}
