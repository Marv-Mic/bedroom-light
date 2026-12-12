package mt.marvin.bedroomlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the GitHub release for a newer build. Installing is left to Chrome and Android's own
 * installer: the app never installs anything itself (that pattern gets flagged by Play Protect).
 */
object Updater {
    private const val BASE = "https://github.com/Marv-Mic/bedroom-light/releases/download/widget-latest/"
    const val APK_URL = BASE + "bedroom-light.apk"
    private const val CHANNEL = "updates"

    fun current(c: Context): Long {
        val pi = c.packageManager.getPackageInfo(c.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }

    /** Newest build number on GitHub, or null if it can't be read. */
    fun latest(): Long? = try {
        val con = URL(BASE + "version.txt").openConnection() as HttpURLConnection
        con.instanceFollowRedirects = true
        con.connectTimeout = 10000
        con.readTimeout = 10000
        try { con.inputStream.bufferedReader().use { it.readText().trim().toLong() } } finally { con.disconnect() }
    } catch (e: Exception) { null }

    fun newer(c: Context): Long? = latest()?.takeIf { it > current(c) }

    fun downloadIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Called from the widget's periodic refresh: at most every 6 hours, notify if there's a new build. */
    fun checkAndNotify(c: Context) {
        val p = c.getSharedPreferences("light", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("updCheck", 0) < 6 * 3600_000L) return
        p.edit().putLong("updCheck", now).apply()
        val v = newer(c) ?: return
        if (p.getLong("updNotified", 0) == v) return
        p.edit().putLong("updNotified", v).apply()
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val tap = PendingIntent.getActivity(c, 21, downloadIntent(), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_bulb)
            .setContentTitle("Bedroom light update")
            .setContentText("Build $v is ready. Tap to download, then tap Install.")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        try { nm.notify(1, n) } catch (_: SecurityException) {}
    }
}
