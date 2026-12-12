package mt.marvin.bedroomlight

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.net.HttpURLConnection
import java.net.URL

/** Checks the GitHub release for a newer build and installs it in place. */
object Updater {
    private const val BASE = "https://github.com/Marv-Mic/bedroom-light/releases/download/widget-latest/"
    private const val CHANNEL = "updates"

    private fun open(url: String): HttpURLConnection {
        val con = URL(url).openConnection() as HttpURLConnection
        con.instanceFollowRedirects = true
        con.connectTimeout = 10000
        con.readTimeout = 30000
        return con
    }

    fun current(c: Context): Long {
        val pi = c.packageManager.getPackageInfo(c.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }

    /** Newest build number on GitHub, or null if it can't be read. */
    fun latest(): Long? = try {
        val con = open(BASE + "version.txt")
        try { con.inputStream.bufferedReader().use { it.readText().trim().toLong() } } finally { con.disconnect() }
    } catch (e: Exception) { null }

    fun newer(c: Context): Long? = latest()?.takeIf { it > current(c) }

    /** Run in the background. Downloads the APK and hands it to Android's installer. */
    fun install(c: Context) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            // After the first self-update the app owns its updates, so later ones can install without a prompt.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            val con = open(BASE + "bedroom-light.apk")
            try {
                con.inputStream.use { input ->
                    session.openWrite("app.apk", 0, -1).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
            } finally { con.disconnect() }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(c, 20, Intent(c, UpdateReceiver::class.java), flags)
            session.commit(pi.intentSender)
        }
    }

    /** Called from the widget's periodic refresh: at most every 6 hours, notify if there's a new build. */
    fun checkAndNotify(c: Context) {
        val p = c.getSharedPreferences("light", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("updCheck", 0) < 6 * 3600_000L) return
        p.edit().putLong("updCheck", now).apply()
        val v = newer(c) ?: return
        if (p.getLong("updNotified", 0) == v) return
        p.edit().putLong("updNotified", v).apply()
        notify(c, v)
    }

    private fun notify(c: Context, v: Long) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(c, SettingsActivity::class.java)
            .putExtra("update", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(c, 21, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Bedroom light update")
            .setContentText("Build $v is ready. Tap to install.")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        try { nm.notify(1, n) } catch (_: SecurityException) {}
    }
}

/** Gets the installer's result; if Android wants a confirmation tap, shows it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { c.startActivity(confirm) } catch (_: Exception) {}
            }
            PackageInstaller.STATUS_SUCCESS -> LightWidget.toast(c, "Bedroom light updated")
            else -> LightWidget.toast(c, "Update failed: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown"))
        }
    }
}
