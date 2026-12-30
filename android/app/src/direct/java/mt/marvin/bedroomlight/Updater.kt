package mt.marvin.bedroomlight

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.net.HttpURLConnection
import java.net.URL

/** Checks the GitHub release for a newer build and installs it in place. Only runs when you tap the button. */
object Updater {
    private const val BASE = "https://github.com/Marv-Mic/bedroom-light/releases/download/widget-latest/"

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

    private var pending: Long? = null

    /** First tap checks, second tap installs. say: the line above the button. button: the button's own text. */
    fun tap(a: Activity, say: (String) -> Unit, button: (String) -> Unit) {
        val v = pending
        if (v == null) {
            say("Checking…")
            Thread {
                val n = newer(a)
                a.runOnUiThread {
                    pending = n
                    if (n == null) say("Up to date (build ${current(a)}).")
                    else { say("Build $n is available (you have ${current(a)})."); button("Update now") }
                }
            }.start()
            return
        }
        if (!a.packageManager.canRequestPackageInstalls()) {
            say("Allow \"Install unknown apps\" for Bedroom light, then come back and tap Update now again.")
            a.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${a.packageName}")))
            return
        }
        say("Downloading build $v…")
        Thread {
            try {
                install(a)
                a.runOnUiThread { say("Installing build $v…") }
            } catch (e: Exception) {
                a.runOnUiThread { say("Update failed: " + (e.message ?: "unknown error")) }
            }
        }.start()
    }

    /** Run in the background. Downloads the APK and hands it to Android's installer. */
    fun install(c: Context) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            // Once the app has updated itself once, Android can let later updates through without a prompt.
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
