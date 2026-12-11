package co.mivibra.tv

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/** Descarga la APK nueva y abre el instalador de Android. */
object Updater {
    fun apkFile(a: android.content.Context): File = File(File(a.cacheDir, "updates").apply { mkdirs() }, "MiVibraTV-update.apk")

    /** true si Android ya permite que esta app instale actualizaciones. */
    fun canInstall(a: android.content.Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || a.packageManager.canRequestPackageInstalls()

    /** Abre el ajuste "Instalar apps desconocidas" de MiVibra TV. */
    fun askPermission(a: android.content.Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { a.startActivity(i) } catch (_: Exception) {
            a.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Instala con el instalador de sesiones de Android (avisa si falla y no se queda colgado en «Instalando…»);
     *  si este equipo no lo permite, abre el instalador clásico. */
    fun install(a: android.content.Context, f: File) {
        val ctx = a.applicationContext
        android.widget.Toast.makeText(ctx, "Preparando la instalación…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            try { session(ctx, f) }
            catch (e: Exception) { android.os.Handler(android.os.Looper.getMainLooper()).post { try { legacy(a, f) } catch (_: Exception) {} } }
        }.start()
    }
    private fun session(a: android.content.Context, f: File) {
        val pi = a.packageManager.packageInstaller
        val params = android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        params.setSize(f.length())
        val sid = pi.createSession(params)
        try {
            pi.openSession(sid).use { s ->
                s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 1 shl 16) }; s.fsync(out) }
                val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
                val pend = android.app.PendingIntent.getBroadcast(a, sid, Intent(a, InstallReceiver::class.java), flags)
                s.commit(pend.intentSender)
            }
        } catch (e: Exception) { try { pi.abandonSession(sid) } catch (_: Exception) {}; throw e }
    }
    private fun legacy(a: android.content.Context, f: File) {
        val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        a.startActivity(i)
    }
}

/** Resultado del instalador: pide la confirmación del usuario o avisa por qué no se pudo instalar */
class InstallReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: android.content.Context, i: Intent) {
        val st = i.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999)
        when (st) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val m = i.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val why = when (st) {
                    android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED -> "Instalación cancelada"
                    android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE -> "No hay espacio suficiente en el equipo para instalar"
                    android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT -> "La versión instalada no coincide con esta (firma distinta). Desinstala y vuelve a instalar"
                    android.content.pm.PackageInstaller.STATUS_FAILURE_BLOCKED -> "El equipo bloqueó la instalación"
                    else -> "No se pudo instalar" + (if (m.isNotBlank()) ": $m" else "")
                }
                android.widget.Toast.makeText(c, why, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
