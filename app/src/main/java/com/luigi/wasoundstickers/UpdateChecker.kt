package com.luigi.wasoundstickers

import android.content.Context
import org.json.JSONArray
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Aviso de versiones nuevas. Solo LEE la lista pública de Releases del repositorio en GitHub,
 * como mucho una vez al día; no envía ningún dato. Se puede desactivar en Ayuda.
 * Incluye pre-releases (las betas), porque /releases/latest las ignora.
 */
object UpdateChecker {

    private const val API_URL = "https://api.github.com/repos/LuigiFz/wa-sound-stickers-android/releases?per_page=10"
    /** Solo se abren APKs de las Releases de este repositorio. */
    private const val TRUSTED_DOWNLOAD_PREFIX = "https://github.com/LuigiFz/wa-sound-stickers-android/releases/download/"
    private const val TRUSTED_PAGE_PREFIX = "https://github.com/LuigiFz/wa-sound-stickers-android/releases/"
    private const val PREFS = "wss"
    private const val KEY_ENABLED = "updates_enabled"
    private const val KEY_LAST_CHECK = "updates_last_check"
    private const val KEY_DISMISSED = "updates_dismissed"
    private const val INTERVAL_MS = 24 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 8_000

    data class Update(
        val version: String,
        val apkUrl: String,
        val pageUrl: String,
        /** Puntos de «## Novedades» de las notas de la Release, ya sin Markdown. */
        val highlights: List<String> = emptyList()
    )

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** «Más tarde»: no volver a avisar de esta versión (sí de la siguiente). */
    fun dismiss(context: Context, version: String) {
        prefs(context).edit().putString(KEY_DISMISSED, version).apply()
    }

    /**
     * Llamar en un hilo de fondo. Devuelve la versión nueva o null si está desactivado, no toca aún
     * (menos de 24 h), falla la red o no hay nada más nuevo que [currentVersion].
     */
    fun check(context: Context, currentVersion: String): Update? {
        val prefs = prefs(context)
        if (!isEnabled(context)) return null
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < INTERVAL_MS) return null
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

        val body = runCatching { fetch() }
            .onFailure { DebugLog.d("actualizaciones: sin respuesta (${it.javaClass.simpleName})") }
            .getOrNull() ?: return null
        val newest = runCatching { newestRelease(body) }.getOrNull() ?: return null
        DebugLog.d("actualizaciones: instalada=$currentVersion publicada=${newest.version}")
        if (compareVersions(newest.version, currentVersion) <= 0) return null
        if (prefs.getString(KEY_DISMISSED, null) == newest.version) return null
        return newest
    }

    private fun fetch(): String {
        val connection = URL(API_URL).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "SoundStickers-Android")
            if (connection.responseCode != 200) error("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** La release más nueva (no borrador) que tenga un APK de este repositorio. */
    private fun newestRelease(json: String): Update? {
        val releases = JSONArray(json)
        var best: Update? = null
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val version = release.optString("tag_name").removePrefix("v")
            val page = release.optString("html_url")
            val assets = release.optJSONArray("assets") ?: continue
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }
                ?.optString("browser_download_url") ?: continue
            // Validación en la frontera: nunca abrir un enlace que no sea de nuestras Releases.
            if (!apk.startsWith(TRUSTED_DOWNLOAD_PREFIX) || !page.startsWith(TRUSTED_PAGE_PREFIX)) continue
            if (version.isBlank()) continue
            if (best == null || compareVersions(version, best.version) > 0) {
                best = Update(version, apk, page, highlights(release.optString("body")))
            }
        }
        return best
    }

    /** Los puntos de la sección «## Novedades» (máx. 4), sin negritas, enlaces ni código. */
    internal fun highlights(body: String): List<String> {
        val lines = body.lines()
        val start = lines.indexOfFirst { it.trim().matches(Regex("^#{1,3}\\s*Novedades.*", RegexOption.IGNORE_CASE)) }
        if (start < 0) return emptyList()
        return lines.drop(start + 1)
            .takeWhile { !it.trimStart().startsWith("#") }
            .map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") }
            .map { line ->
                line.drop(2)
                    .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
                    .replace("**", "").replace("`", "").replace("*", "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .take(4)
            .map { if (it.length > 140) it.take(137).trimEnd() + "…" else it }
    }

    /**
     * Compara versiones tipo «0.9.0-beta.2»: primero los números; a igualdad, la estable va por delante
     * de cualquier beta; entre betas, por sus partes (numéricas si lo son). >0 si [a] es más nueva.
     */
    internal fun compareVersions(a: String, b: String): Int {
        val (coreA, preA) = a.split('-', limit = 2).let { it[0] to it.getOrNull(1) }
        val (coreB, preB) = b.split('-', limit = 2).let { it[0] to it.getOrNull(1) }
        val numsA = coreA.split('.').map { it.toIntOrNull() ?: 0 }
        val numsB = coreB.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(numsA.size, numsB.size)) {
            val diff = numsA.getOrElse(i) { 0 } - numsB.getOrElse(i) { 0 }
            if (diff != 0) return diff
        }
        if (preA == preB) return 0
        if (preA == null) return 1
        if (preB == null) return -1
        val partsA = preA.split('.')
        val partsB = preB.split('.')
        for (i in 0 until maxOf(partsA.size, partsB.size)) {
            val pa = partsA.getOrNull(i) ?: return -1
            val pb = partsB.getOrNull(i) ?: return 1
            val na = pa.toIntOrNull()
            val nb = pb.toIntOrNull()
            val diff = if (na != null && nb != null) na - nb else pa.compareTo(pb)
            if (diff != 0) return diff
        }
        return 0
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
