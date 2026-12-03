package com.luigi.wasoundstickers

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Log a fichero en el almacenamiento de la app, porque algunas ROM no exponen logcat.
 * Se puede leer con:
 *   adb shell cat /sdcard/Android/data/com.luigi.wasoundstickers/files/debug.log
 */
object DebugLog {

    private var file: File? = null

    fun init(context: Context) {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        file = File(dir, "debug.log")
        // Conservar la sesión anterior: si la app se reinicia a mitad de un fallo, no se pierde el rastro.
        try {
            file?.takeIf { it.exists() }?.copyTo(File(dir, "debug.prev.log"), overwrite = true)
            file?.writeText("")
        } catch (_: Exception) { }
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
        d("sesión iniciada · v$version · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}")
    }

    @Synchronized
    fun d(message: String) {
        Log.d("WSS", message)
        append("D", message, null)
    }

    @Synchronized
    fun e(message: String, error: Throwable? = null) {
        Log.e("WSS", message, error)
        append("E", message, error)
    }

    private fun append(level: String, message: String, error: Throwable?) {
        try {
            val target = file ?: return
            val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            val text = buildString {
                append(timestamp).append(' ').append(level).append(' ').append(message).append('\n')
                if (error != null) append(error.stackTraceToString()).append('\n')
            }
            target.appendText(text)
        } catch (_: Exception) { }
    }
}
