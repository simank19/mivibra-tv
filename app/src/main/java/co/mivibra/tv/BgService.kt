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

/** Mientras se publica una carpeta en la Tienda, la Librería o Música, este servicio con su notificación
 *  ("Publicando… 120 de 400") hace que Android deje seguir trabajando a la app aunque salgas de ella. */
class BgService : Service() {
    companion object {
        private const val CH = "mv_bg"
        private const val ID = 7301
        @Volatile var title = "Publicando"
        @Volatile var text = "Empezando…"
        @Volatile var running = false
        // Se pidió arrancar pero Android aún no llamó onStartCommand: en ese lapso NO se puede detener el servicio
        // (Android cierra la app con "did not then call startForeground")
        @Volatile var starting = false
        private val ui = android.os.Handler(android.os.Looper.getMainLooper())

        // Varias tareas a la vez (publicar una carpeta, bajar juegos o libros): la notificación sigue mientras quede alguna
        private val tasks = java.util.concurrent.ConcurrentHashMap<String, Array<String>>()
        private fun refresh() {
            val v = tasks.values.toList()
            if (v.size == 1) { title = v[0][0]; text = v[0][1] } else if (v.size > 1) { title = v.size.toString() + " tareas en curso"; text = v.joinToString(" · ") { it[0] } }
        }
        fun start(c: Context, t: String) = start(c, "pub", t)
        fun start(c: Context, key: String, t: String) {
            tasks[key] = arrayOf(t, "Empezando…"); refresh()
            if (running || starting) { update(c); return }
            // Las cargas cortas (abrir una lista, bajar una carátula) muchas veces terminan en menos de 3 s:
            // el servicio solo se arranca si siguen trabajando después de ese tiempo
            if (key.startsWith("j:")) { ui.postDelayed({ if (tasks.isNotEmpty() && !running && !starting) launch(c.applicationContext) }, 3000); return }
            launch(c)
        }
        private fun launch(c: Context) {
            starting = true
            try {
                val i = Intent(c, BgService::class.java)
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } catch (_: Exception) { starting = false }
        }
        fun update(c: Context, t: String) = update(c, "pub", t)
        fun update(c: Context, key: String, t: String) { tasks[key]?.let { it[1] = t }; refresh(); update(c) }
        private fun update(c: Context) {
            if (running) try { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, note(c)) } catch (_: Exception) {}
        }
        fun stop(c: Context) = stop(c, "pub")
        fun stop(c: Context, key: String) {
            tasks.remove(key); refresh()
            if (tasks.isEmpty()) {
                // Si todavía está arrancando, se detiene solo apenas Android lo deje (después de startForeground)
                if (running) { running = false; try { c.stopService(Intent(c, BgService::class.java)) } catch (_: Exception) {} }
            } else update(c)
        }
        fun busy() = tasks.isNotEmpty()

        fun note(c: Context): Notification {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "Tareas en segundo plano", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(c, ID, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            @Suppress("DEPRECATION")
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CH) else Notification.Builder(c)
            return b.setSmallIcon(R.drawable.mv_ic_list).setContentTitle(title).setContentText(text)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Siempre se llama startForeground primero (aunque ya no haya tareas): si no, Android cierra la app
        var ok = false
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, note(this))
            ok = true
        } catch (_: Exception) {}
        if (!ok) try { startForeground(ID, note(this)); ok = true } catch (_: Exception) {}
        starting = false
        running = ok
        if (!ok || tasks.isEmpty()) {
            running = false
            try { if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true) } catch (_: Exception) {}
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15+: tiempo máximo de las tareas de sincronización alcanzado → se cierra el servicio sin cerrar la app */
    override fun onTimeout(startId: Int, fgsType: Int) {
        running = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() { running = false; starting = false; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
