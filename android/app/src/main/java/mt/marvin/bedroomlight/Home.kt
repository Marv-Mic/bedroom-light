package mt.marvin.bedroomlight

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import org.json.JSONObject
import java.net.InetSocketAddress
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Switches the light on for 10 minutes when the phone gets home.
 *
 * Nothing runs in between: Android is asked to wake the app once when the phone moves to mobile data
 * (LEAVE), and then once when it is back on Wi-Fi (ARRIVE). "Home" is the Wi-Fi where the bulb itself
 * answers, so no location permission is needed and no network name is stored.
 */
object Home {
    const val SECONDS = 600
    const val JOB_LEAVE = 1
    const val JOB_ARRIVE = 2
    const val JOB_REFRESH = 3

    // Shorter gaps are Wi-Fi hiccups, not somebody coming home.
    const val MIN_AWAY_MS = 10 * 60_000L

    // If the cloud can't be reached for this long after getting home, don't surprise anyone with a late light.
    const val MAX_LATE_MS = 5 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("on", false)

    /** What the light does on arrival: White 100% by day and Warm 50% by night unless changed. */
    fun look(c: Context, night: Boolean): LightState {
        val k = if (night) "night" else "day"
        val white = prefs(c).getBoolean(k + "White", !night)
        return LightState(true, prefs(c).getInt(k + "Level", if (night) 50 else 100), if (white) 6500 else 2700)
    }

    fun setLook(c: Context, night: Boolean, white: Boolean, level: Int) {
        val k = if (night) "night" else "day"
        prefs(c).edit().putBoolean(k + "White", white).putInt(k + "Level", level.coerceIn(1, 100)).apply()
    }

    /** True between sunset and sunrise in Malta. Worked out from the clock; the phone's location isn't used. */
    fun isNight(ms: Long): Boolean {
        val lat = Math.toRadians(35.9)
        val lon = 14.4
        val d = ms / 86_400_000.0 - 10957.5 // days since 1 Jan 2000, 12:00 UTC
        val g = Math.toRadians(357.529 + 0.98560028 * d)
        val q = 280.459 + 0.98564736 * d
        val l = Math.toRadians(q + 1.915 * sin(g) + 0.020 * sin(2 * g))
        val e = Math.toRadians(23.439 - 0.00000036 * d)
        val ra = atan2(cos(e) * sin(l), cos(l))
        val dec = asin(sin(e) * sin(l))
        val hour = Math.toRadians(280.46062 + 360.98564737 * d + lon) - ra
        val height = asin(sin(lat) * sin(dec) + cos(lat) * cos(dec) * cos(hour))
        return Math.toDegrees(height) < -0.833
    }

    /** When this arrival was first noticed; 0 while away. */
    fun arrivedAt(c: Context) = prefs(c).getLong("arrivedAt", 0)
    fun setArrivedAt(c: Context, t: Long) = prefs(c).edit().putLong("arrivedAt", t).apply()
    fun leftAt(c: Context) = prefs(c).getLong("leftAt", 0)
    fun setLeftAt(c: Context, t: Long) = prefs(c).edit().putLong("leftAt", t).apply()

    fun summary(c: Context): String {
        val name = prefs(c).getString("name", "") ?: ""
        return "On. Home is " + (if (name.isEmpty()) "your bulb's Wi-Fi" else "\"$name\"") +
            ". The light comes on when you've been away for 10 minutes or more, and goes off after 10 minutes."
    }

    /** Call while on the home Wi-Fi, off the main thread. Throws with a readable message if home can't be confirmed. */
    fun enable(c: Context) {
        if (Light.key(c).isEmpty()) throw Exception("Save your cloud key first.")
        val net = wifi(c) ?: throw Exception("Connect to your home Wi-Fi first, then switch this on.")
        val info = Light.info(c)
        if (!info.online) throw Exception("The bulb is offline. Check its wall switch, then try again.")
        if (!bulbIsHere(c, net, info.ip)) throw Exception("Your bulb isn't on this Wi-Fi. Connect to your home Wi-Fi and try again.")
        prefs(c).edit().putBoolean("on", true).putLong("leftAt", 0).putString("name", info.ssid).apply()
        arm(c, JOB_LEAVE)
    }

    fun disable(c: Context) {
        prefs(c).edit().putBoolean("on", false).putLong("leftAt", 0).apply()
        val js = c.getSystemService(JobScheduler::class.java)
        js.cancel(JOB_LEAVE)
        js.cancel(JOB_ARRIVE)
    }

    /** Puts the wake-up back if Android has dropped it (for example after a force stop). */
    fun ensureArmed(c: Context) {
        if (!enabled(c)) return
        val js = c.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_LEAVE) == null && js.getPendingJob(JOB_ARRIVE) == null) arm(c, JOB_LEAVE)
    }

    fun arm(c: Context, id: Int) {
        c.getSystemService(JobScheduler::class.java).schedule(job(c, id))
    }

    fun job(c: Context, id: Int): JobInfo {
        val b = JobInfo.Builder(id, ComponentName(c, HomeJob::class.java))
        if (id == JOB_REFRESH) {
            return b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(SECONDS * 1000L + 5000).build()
        }
        val transport = if (id == JOB_LEAVE) NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI
        if (Build.VERSION.SDK_INT >= 28) {
            b.setRequiredNetwork(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addTransportType(transport)
                    .build()
            )
        } else {
            b.setRequiredNetworkType(if (id == JOB_LEAVE) JobInfo.NETWORK_TYPE_METERED else JobInfo.NETWORK_TYPE_UNMETERED)
        }
        // Expedited: runs straight away even if the phone is dozing in a pocket.
        if (Build.VERSION.SDK_INT >= 31) b.setExpedited(true)
        return b.setPersisted(true).setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_LINEAR).build()
    }

    fun wifi(c: Context): Network? {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val n = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(n) ?: return null
        return if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) n else null
    }

    /** True if our own bulb (same device ID) answers at [ip] on this Wi-Fi. Sends nothing secret. */
    fun bulbIsHere(c: Context, net: Network, ip: String): Boolean {
        if (!isPrivateIp(ip)) return false
        for (attempt in 1..3) {
            try {
                net.socketFactory.createSocket().use { s ->
                    s.connect(InetSocketAddress(ip, 80), 3000)
                    s.soTimeout = 3000
                    s.getOutputStream().write("GET /shelly HTTP/1.0\r\nHost: $ip\r\n\r\n".toByteArray())
                    val buf = ByteArray(4096)
                    var n = 0
                    while (n < buf.size) {
                        val r = s.getInputStream().read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                        if (isBulb(String(buf, 0, n), Light.device(c))) return true
                    }
                }
                return false // something answered, but it isn't our bulb
            } catch (_: java.io.IOException) {
                if (attempt < 3) Thread.sleep(1500)
            }
        }
        return false
    }

    fun isPrivateIp(ip: String) =
        Regex("^(10\\.\\d{1,3}|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.\\d{1,3}\\.\\d{1,3}$").matches(ip)

    /** Does this /shelly reply come from the bulb with this device ID (its MAC address)? */
    fun isBulb(reply: String, device: String): Boolean {
        val body = reply.substringAfter("\r\n\r\n", "")
        return try {
            device.isNotEmpty() && JSONObject(body).optString("mac").replace(":", "").equals(device, ignoreCase = true)
        } catch (_: Exception) { false }
    }
}

class HomeJob : JobService() {

    override fun onStartJob(p: JobParameters): Boolean {
        Thread {
            var retry = false
            try {
                when (p.jobId) {
                    Home.JOB_LEAVE -> left()
                    Home.JOB_ARRIVE -> retry = arrived()
                    Home.JOB_REFRESH -> { Light.fetch(this); LightWidget.renderAll(this) }
                }
            } catch (e: Exception) {
                // Cloud not reachable yet (Wi-Fi only just joined): have another go shortly.
                retry = p.jobId == Home.JOB_ARRIVE && Home.enabled(this)
                if (p.jobId == Home.JOB_REFRESH) LightWidget.renderAll(this)
            }
            jobFinished(p, retry)
        }.start()
        return true
    }

    // The connection went away while working: run again when it is back.
    override fun onStopJob(p: JobParameters) = p.jobId != Home.JOB_REFRESH && Home.enabled(this)

    private fun left() {
        if (!Home.enabled(this)) return
        // Keep the first time if we've only passed through some other Wi-Fi since leaving.
        if (Home.leftAt(this) == 0L) Home.setLeftAt(this, System.currentTimeMillis())
        Home.setArrivedAt(this, 0)
        Home.arm(this, Home.JOB_ARRIVE)
    }

    /** Returns true to be run again shortly. */
    private fun arrived(): Boolean {
        if (!Home.enabled(this)) return false
        val net = Home.wifi(this) ?: return true
        if (Home.arrivedAt(this) == 0L) Home.setArrivedAt(this, System.currentTimeMillis())
        val arrived = Home.arrivedAt(this)
        val info = Light.info(this)
        if (!info.online) {
            Light.log(this, "Wi-Fi joined, but the bulb is offline")
            Home.setLeftAt(this, 0)
        } else if (Home.bulbIsHere(this, net, info.ip)) {
            val away = arrived - Home.leftAt(this)
            when {
                away < Home.MIN_AWAY_MS -> Light.log(this, "Home again after ${away / 60_000} min: too short, light left alone")
                System.currentTimeMillis() - arrived > Home.MAX_LATE_MS -> Light.log(this, "Home, but the cloud answered too late: light left alone")
                info.state.on -> Light.log(this, "Home: light already on, left alone")
                else -> {
                    val s = Home.look(this, Home.isNight(System.currentTimeMillis()))
                    Light.setFor(this, s, Home.SECONDS)
                    Light.log(this, "Home: light on at ${s.brightness}%, ${s.ct}K for 10 minutes")
                    Home.arm(this, Home.JOB_REFRESH)
                }
            }
            Home.setLeftAt(this, 0)
        }
        LightWidget.renderAll(this)
        Home.arm(this, Home.JOB_LEAVE)
        return false
    }
}
