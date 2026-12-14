package co.mivibra.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Música y lectura en voz alta siguen sonando con la app en segundo plano o la pantalla apagada:
 * mientras suenan, este servicio (con su notificación de controles) evita que Android pause o cierre la app.
 */
class MediaKeepService : Service() {
    companion object {
        private const val CH = "mv_media"
        private const val ID = 7302
        @Volatile var on = false
        @Volatile var title = "MiVibra TV"
        @Volatile var text = ""
        @Volatile var playing = true
        @Volatile var kind = "music"
        fun set(c: Context, active: Boolean, t: String, x: String, isPlaying: Boolean, k: String) {
            title = t.ifBlank { "MiVibra TV" }; text = x; playing = isPlaying; kind = k
            if (!active) {
                if (on) { on = false; try { c.stopService(Intent(c, MediaKeepService::class.java)) } catch (_: Exception) {} }
                MainActivity.keep(false)
                return
            }
            MainActivity.keep(true)
            if (on) { try { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, note(c)) } catch (_: Exception) {}; return }
            on = true
            try { val i = Intent(c, MediaKeepService::class.java); if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) } catch (_: Exception) { on = false }
        }
        private fun act(c: Context, cmd: String, code: Int): PendingIntent =
            PendingIntent.getService(c, code, Intent(c, MediaKeepService::class.java).setAction(cmd), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun note(c: Context): Notification {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "Música y lectura", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(c, ID, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            @Suppress("DEPRECATION")
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CH) else Notification.Builder(c)
            @Suppress("DEPRECATION")
            b.setSmallIcon(R.drawable.mv_ic_audio).setContentTitle(title).setContentText(text)
                .setOngoing(playing).setOnlyAlertOnce(true).setContentIntent(open)
                .addAction(Notification.Action.Builder(null, if (playing) "Pausar" else "Seguir", act(c, "toggle", 1)).build())
            if (kind == "music") @Suppress("DEPRECATION") b.addAction(Notification.Action.Builder(null, "Siguiente", act(c, "next", 2)).build())
            @Suppress("DEPRECATION") b.addAction(Notification.Action.Builder(null, "Detener", act(c, "stop", 3)).build())
            if (Build.VERSION.SDK_INT >= 24) b.setStyle(Notification.MediaStyle().setShowActionsInCompactView(0, if (kind == "music") 1 else 0))
            return b.build()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, note(this))
        } catch (_: Exception) { try { startForeground(ID, note(this)) } catch (_: Exception) {} }
        val cmd = intent?.action
        if (cmd != null) MainActivity.runJs("window.MV&&MV.bgMedia&&MV.bgMedia('$cmd')")
        if (!on) { try { if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true) } catch (_: Exception) {}; stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { on = false; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
