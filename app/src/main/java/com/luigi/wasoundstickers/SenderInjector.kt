package com.luigi.wasoundstickers

import android.content.res.AssetManager
import android.util.Base64
import android.webkit.WebView
import org.json.JSONObject

data class PendingSticker(
    val webp: ByteArray,
    val audio: ByteArray,
    val audioMime: String,
    val seconds: Int,
    val side: Int,
    val animated: Boolean,
    val frames: Int
)

/**
 * Pasa el sticker al WebView de WhatsApp Web en trozos de base64 para no
 * superar el límite de una sola llamada del puente JavaScript.
 */
object SenderInjector {

    private const val CHUNK = 180_000

    fun send(webView: WebView, assets: AssetManager, pending: PendingSticker, configJson: String) {
        val webp = Base64.encodeToString(pending.webp, Base64.NO_WRAP)
        val audio = Base64.encodeToString(pending.audio, Base64.NO_WRAP)

        webView.evaluateJavascript(
            "window.__WSS={webpChunks:[],audioChunks:[],cfg:$configJson};",
            null
        )

        push(webView, "webpChunks", webp) {
            push(webView, "audioChunks", audio) {
                val script = assets.open("sender/sender.js")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                webView.evaluateJavascript(script, null)
            }
        }
    }

    private fun push(webView: WebView, field: String, base64: String, done: () -> Unit) {
        val chunks = base64.chunked(CHUNK)
        fun step(index: Int) {
            if (index >= chunks.size) {
                done()
                return
            }
            val js = "window.__WSS.$field.push(${JSONObject.quote(chunks[index])});"
            webView.evaluateJavascript(js) { step(index + 1) }
        }
        step(0)
    }
}
