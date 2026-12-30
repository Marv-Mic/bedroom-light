package mt.marvin.bedroomlight

import android.app.Activity
import android.content.Context
import android.os.Build
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

/** The Google Play version: Play itself downloads and installs, in its own screen over the app. Only runs when you tap the button. */
object Updater {
    fun current(c: Context): Long {
        val pi = c.packageManager.getPackageInfo(c.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }

    /** say: the line above the button. button: the button's own text. */
    fun tap(a: Activity, say: (String) -> Unit, @Suppress("UNUSED_PARAMETER") button: (String) -> Unit) {
        say("Checking…")
        val play = AppUpdateManagerFactory.create(a)
        play.appUpdateInfo
            .addOnSuccessListener { info ->
                val now = info.updateAvailability()
                if (now != UpdateAvailability.UPDATE_AVAILABLE && now != UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    say("Up to date (build ${current(a)}).")
                } else {
                    say("Version: build ${current(a)}")
                    play.startUpdateFlow(info, a, AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build())
                        .addOnFailureListener { say("Google Play couldn't start the update. Try again.") }
                }
            }
            .addOnFailureListener { say("Couldn't check with Google Play. Are you online?") }
    }
}
