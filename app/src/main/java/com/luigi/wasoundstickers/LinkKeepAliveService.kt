package com.luigi.wasoundstickers

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Servicio en primer plano mientras se vincula WhatsApp.
 *
 * Al meter el código, WhatsApp (teléfono) intercambia claves con la sesión de WhatsApp Web
 * que vive en nuestro WebView. Si la app pasa a segundo plano, Android la congela a los pocos
 * segundos y la vinculación falla ("No se puede vincular"). Un servicio en primer plano evita
 * que el proceso (y el renderer del WebView) se congele. Se para solo al vincular o a los 3 min.
 */
class LinkKeepAliveService : Service() {

    companion object {
        private const val CHANNEL = "link"
        private const val NOTIFICATION_ID = 4201
        private const val TIMEOUT_MS = 3 * 60_000L

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, LinkKeepAliveService::class.java))
            }.onFailure { DebugLog.e("keepalive: no se pudo iniciar", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LinkKeepAliveService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Vinculación de WhatsApp", NotificationManager.IMPORTANCE_LOW)
        )
        // Mismo intent que el lanzador: trae la tarea existente al frente sin recrearla.
        val launch = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val open = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat)
            .setContentTitle("Vinculando WhatsApp…")
            .setContentText("Introduce el código en WhatsApp y vuelve a Sound Stickers.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (e: Exception) {
            DebugLog.e("keepalive: startForeground falló", e)
            stopSelf()
            return START_NOT_STICKY
        }
        DebugLog.d("keepalive: activo")
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopSelf() }, TIMEOUT_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        DebugLog.d("keepalive: parado")
        super.onDestroy()
    }
}
