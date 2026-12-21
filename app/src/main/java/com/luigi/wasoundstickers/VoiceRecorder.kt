package com.luigi.wasoundstickers

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import com.google.android.material.button.MaterialButton
import java.io.File

/**
 * Botón de grabar la voz: mantener pulsado y soltar, o un toque para empezar y otro para parar.
 * La grabación se queda en la caché de la app.
 */
class VoiceRecorder(
    private val context: Context,
    private val button: MaterialButton,
    private val askPermission: () -> Unit,
    private val onStart: () -> Unit,
    private val onRecorded: (Uri) -> Unit,
    private val onProblem: (String) -> Unit
) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    /** El toque actual empezó con la grabación ya en marcha: al soltar, se para. */
    private var pressToStop = false

    private val tick = object : Runnable {
        override fun run() {
            val seconds = (SystemClock.uptimeMillis() - startedAt) / 1000f
            button.text = context.getString(R.string.recording, seconds)
            button.postDelayed(this, TICK_MS)
        }
    }

    init {
        bindTouch()
        showIdle()
        // TalkBack y teclado no pueden mantener pulsado: un clic empieza y otro para.
        button.setOnClickListener { if (recorder != null) stop() else start() }
    }

    @SuppressLint("ClickableViewAccessibility") // el clic accesible está en setOnClickListener
    private fun bindTouch() = button.setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // El panel se desplaza: que no se quede con el dedo a mitad de la grabación.
                view.parent.requestDisallowInterceptTouchEvent(true)
                pressToStop = recorder != null
                if (!pressToStop) start()
            }
            MotionEvent.ACTION_UP ->
                if (pressToStop || SystemClock.uptimeMillis() - startedAt >= HOLD_MS) stop()
            MotionEvent.ACTION_CANCEL -> stop()
        }
        true
    }

    private fun start() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermission()
            return
        }
        onStart()
        val target = File(context.cacheDir, "$PREFIX${System.nanoTime()}.m4a")
        @Suppress("DEPRECATION")
        val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        try {
            next.setAudioSource(MediaRecorder.AudioSource.MIC)
            next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            next.setAudioSamplingRate(48_000)
            next.setAudioEncodingBitRate(128_000)
            next.setMaxDuration(StickerEngine.MAX_ANIMATION_MS.toInt())
            next.setOutputFile(target)
            next.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stop()
            }
            next.prepare()
            next.start()
        } catch (e: Exception) {
            DebugLog.e("voz: no se pudo grabar", e)
            next.release()
            target.delete()
            onProblem(context.getString(R.string.mic_failed))
            return
        }
        recorder = next
        file = target
        startedAt = SystemClock.uptimeMillis()
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        button.backgroundTintList = ColorStateList.valueOf(context.getColor(R.color.danger))
        tick.run()
    }

    /** Termina la grabación en marcha, si la hay, y la entrega. */
    fun stop() {
        val current = recorder ?: return
        val recorded = file ?: return
        recorder = null
        file = null
        button.removeCallbacks(tick)
        showIdle()
        // stop() lanza si no llegó a grabarse nada.
        val ok = runCatching { current.stop() }.isSuccess
        current.release()
        if (!ok || SystemClock.uptimeMillis() - startedAt < MIN_MS) {
            recorded.delete()
            onProblem(context.getString(R.string.too_short))
            return
        }
        DebugLog.d("voz: grabados ${recorded.length()}B")
        onRecorded(Uri.fromFile(recorded))
        context.cacheDir.listFiles { f -> f.name.startsWith(PREFIX) && f != recorded }?.forEach { it.delete() }
    }

    private fun showIdle() {
        button.text = context.getString(R.string.record_idle)
        button.backgroundTintList = ColorStateList.valueOf(context.getColor(R.color.surface_3))
    }

    companion object {
        private const val PREFIX = "voz_"
        private const val HOLD_MS = 400L
        private const val MIN_MS = 500L
        private const val TICK_MS = 100L

        fun isVoice(uri: Uri): Boolean = uri.scheme == "file" && uri.lastPathSegment?.startsWith(PREFIX) == true
    }
}
