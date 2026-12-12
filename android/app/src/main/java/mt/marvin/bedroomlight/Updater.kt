package mt.marvin.bedroomlight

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
}
