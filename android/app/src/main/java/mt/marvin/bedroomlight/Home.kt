package mt.marvin.bedroomlight

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.Calendar
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Switches the light on for 10 minutes when the phone gets home.
 *
 * Arriving: Android wakes the app once when the phone is back on Wi-Fi (ARRIVE).
 * Leaving is noticed by whichever comes first: mobile data taking over (LEAVE), the Wi-Fi switch being
 * flipped (TOGGLE), or a tiny look every 15 minutes at whether the phone is on Wi-Fi (CHECK), which
 * uses no network and is what works with mobile data off. "Home" is the Wi-Fi where the bulb itself
 * answers, so no location permission is needed and no network name is stored.
 */
object Home {
    const val SECONDS = 600
    const val JOB_LEAVE = 1
    const val JOB_ARRIVE = 2
    const val JOB_REFRESH = 3
    const val JOB_CHECK = 4
    const val JOB_TOGGLE = 5

    // Shorter gaps are Wi-Fi hiccups, not somebody coming home.
    const val MIN_AWAY_MS = 5 * 60_000L

    // If the cloud can't be reached for this long after getting home, don't surprise anyone with a late light.
    const val MAX_LATE_MS = 5 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("on", false)

    /** The three times of day. [key] is where the setting is stored ("night" is from before there were three). */
    enum class Part(val key: String, val label: String, val white: Boolean, val level: Int) {
        DAY("day", "Day", true, 100),
        EVENING("night", "Evening (sunset to midnight)", false, 50),
        NIGHT("late", "Night (midnight to 7:00)", false, 1)
    }

    fun part(hour: Int, dark: Boolean) = when {
        hour < 7 -> Part.NIGHT
        hour >= 12 && dark -> Part.EVENING
        else -> Part.DAY
    }

    fun partNow() = part(Calendar.getInstance().get(Calendar.HOUR_OF_DAY), isNight(System.currentTimeMillis()))

    /** What the light does on arrival at that time of day. */
    fun look(c: Context, p: Part): LightState {
        val white = prefs(c).getBoolean(p.key + "White", p.white)
        return LightState(true, prefs(c).getInt(p.key + "Level", p.level), if (white) 6500 else 2700)
    }

    fun setLook(c: Context, p: Part, white: Boolean, level: Int) =
        prefs(c).edit().putBoolean(p.key + "White", white).putInt(p.key + "Level", level.coerceIn(1, 100)).apply()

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
            ". The light comes on when you've been away for about 20 minutes or more, often sooner, and goes off after 10 minutes."
    }

    /** Call while on the home Wi-Fi, off the main thread. Throws with a readable message if home can't be confirmed. */
    fun enable(c: Context) {
        if (Light.key(c).isEmpty()) throw Exception("Save your cloud key first.")
        val net = wifi(c) ?: throw Exception("Connect to your home Wi-Fi first, then switch this on.")
        val info = Light.info(c)
        if (!info.online) throw Exception("The bulb is offline. Check its wall switch, then try again.")
        if (!bulbIsHere(c, net, info.ip)) throw Exception("Your bulb isn't on this Wi-Fi. Connect to your home Wi-Fi and try again.")
        prefs(c).edit().putBoolean("on", true).putLong("leftAt", 0).putString("name", info.ssid).apply()
        ensureArmed(c)
    }

    fun disable(c: Context) {
        prefs(c).edit().putBoolean("on", false).putLong("leftAt", 0).apply()
        val js = c.getSystemService(JobScheduler::class.java)
        js.cancel(JOB_LEAVE)
        js.cancel(JOB_ARRIVE)
        js.cancel(JOB_CHECK)
        js.cancel(JOB_TOGGLE)
    }

    /** Puts the wake-ups back if Android has dropped any (after a force stop, a restart or an update). */
    fun ensureArmed(c: Context) {
        if (!enabled(c)) return
        val js = c.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_LEAVE) == null && js.getPendingJob(JOB_ARRIVE) == null) arm(c, JOB_LEAVE)
        if (js.getPendingJob(JOB_CHECK) == null) arm(c, JOB_CHECK)
        if (js.getPendingJob(JOB_TOGGLE) == null) arm(c, JOB_TOGGLE)
    }

    fun arm(c: Context, id: Int) {
        c.getSystemService(JobScheduler::class.java).schedule(job(c, id))
    }

    fun job(c: Context, id: Int): JobInfo {
        val b = JobInfo.Builder(id, ComponentName(c, HomeJob::class.java))
        if (id == JOB_REFRESH) {
            return b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(SECONDS * 1000L + 5000).build()
        }
        if (id == JOB_CHECK) return b.setPeriodic(15 * 60_000L).setPersisted(true).build()
        if (id == JOB_TOGGLE) {
            return b.addTriggerContentUri(JobInfo.TriggerContentUri(Settings.Global.getUriFor(Settings.Global.WIFI_ON), 0))
                .setTriggerContentUpdateDelay(2000).setTriggerContentMaxDelay(5000).build()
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

    // For 15 minutes after "Test now", the away time and "already on" rules are skipped.
    const val TEST_MS = 15 * 60_000L
    fun testing(c: Context) = System.currentTimeMillis() < prefs(c).getLong("testUntil", 0)

    /** The "Test now" button: does exactly what getting home does. Off the main thread; returns what happened. */
    fun test(c: Context): String {
        prefs(c).edit().putLong("testUntil", System.currentTimeMillis() + TEST_MS).apply()
        ensureArmed(c)
        note(c, "Test now pressed")
        val net = wifi(c)
        if (net == null) note(c, "Test: not on Wi-Fi") else {
            setArrivedAt(c, System.currentTimeMillis())
            try {
                if (arrive(c, net)) note(c, "Test: the bulb doesn't answer on this Wi-Fi")
            } catch (e: Exception) { note(c, "Test failed: " + (e.message ?: "no connection")) }
            LightWidget.renderAll(c)
        }
        return history(c).lineSequence().first()
    }

    /**
     * On some Wi-Fi: if it's home and the rules allow it, switches the light on.
     * Returns true if the bulb hasn't answered yet and it's worth trying again shortly.
     */
    fun arrive(c: Context, net: Network): Boolean {
        val arrived = arrivedAt(c)
        val late = System.currentTimeMillis() - arrived > MAX_LATE_MS
        val info = Light.info(c)
        if (!info.online) {
            note(c, "The bulb is offline, nothing done")
            setLeftAt(c, 0)
            return false
        }
        if (!bulbIsHere(c, net, info.ip)) {
            // Just after joining, the bulb can take a moment to answer, so don't give up on the first try.
            if (System.currentTimeMillis() - arrived < 60_000) return true
            note(c, "The bulb isn't on this Wi-Fi, so not home")
            return false
        }
        val left = leftAt(c)
        val away = if (left > 0) arrived - left else 0
        when {
            !testing(c) && away < MIN_AWAY_MS -> note(c, "Home, but away only ${away / 60_000} min: light left alone")
            late -> note(c, "Home, but the cloud answered too late: light left alone")
            !testing(c) && resting(c) -> note(c, "Wi-Fi is back, but the phone was resting: an outage, light left alone")
            !testing(c) && info.state.on -> note(c, "Home, light already on: left alone")
            else -> {
                val s = look(c, partNow())
                Light.setFor(c, s, SECONDS)
                note(c, "Home: light on at ${s.brightness}% for 10 minutes")
                arm(c, JOB_REFRESH)
            }
        }
        setLeftAt(c, 0)
        return false
    }

    /**
     * True if the phone has clearly not just been carried home: it's charging between midnight and 7,
     * or it has been lying still long enough for Android's deep sleep. Keeps a router outage at night
     * from switching the light on.
     */
    fun resting(c: Context): Boolean {
        if (c.getSystemService(PowerManager::class.java).isDeviceIdleMode) return true
        val battery = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return plugged && Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < 7
    }

    fun newConnection(c: Context, net: Network): Boolean {
        val same = prefs(c).getLong("net", 0) == net.networkHandle
        if (!same) prefs(c).edit().putLong("net", net.networkHandle).apply()
        return !same
    }

    /** Short history of what the app saw and decided, newest first, shown in settings. */
    fun history(c: Context) = prefs(c).getString("history", "") ?: ""

    @Synchronized
    fun note(c: Context, line: String) {
        val t = java.text.SimpleDateFormat("EEE HH:mm:ss", java.util.Locale.UK).format(java.util.Date())
        if (history(c).lineSequence().first().substringAfter("  ") == line) return // don't fill up with repeats
        val lines = listOf("$t  $line") + history(c).lines().filter { it.isNotBlank() }
        prefs(c).edit().putString("history", lines.take(20).joinToString("\n")).apply()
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
                    Home.JOB_CHECK -> { Home.ensureArmed(this); if (Home.wifi(this) == null) left() }
                    Home.JOB_TOGGLE -> {
                        if (Home.wifi(this) == null) left()
                        if (Home.enabled(this)) Home.arm(this, Home.JOB_TOGGLE)
                    }
                    Home.JOB_ARRIVE -> retry = arrived()
                    Home.JOB_REFRESH -> { Light.fetch(this); LightWidget.renderAll(this) }
                }
            } catch (e: Exception) {
                // Cloud not reachable yet (Wi-Fi only just joined): have another go shortly.
                retry = p.jobId == Home.JOB_ARRIVE && Home.enabled(this)
                if (retry) Home.note(this, "Cloud not reached (${e.message ?: e.javaClass.simpleName}), trying again")
                if (p.jobId == Home.JOB_REFRESH) LightWidget.renderAll(this)
            }
            jobFinished(p, retry)
        }.start()
        return true
    }

    // The connection went away while working: run again when it is back.
    override fun onStopJob(p: JobParameters) =
        (p.jobId == Home.JOB_LEAVE || p.jobId == Home.JOB_ARRIVE) && Home.enabled(this)

    private fun left() {
        if (!Home.enabled(this)) return
        // Already known to be away and waiting for Wi-Fi.
        if (getSystemService(JobScheduler::class.java).getPendingJob(Home.JOB_ARRIVE) != null) return
        // Keep the first time if we've only passed through some other Wi-Fi since leaving.
        if (Home.leftAt(this) == 0L) Home.setLeftAt(this, System.currentTimeMillis())
        Home.setArrivedAt(this, 0)
        Home.note(this, "Off Wi-Fi")
        Home.arm(this, Home.JOB_ARRIVE)
    }

    /** Returns true to be run again shortly. */
    private fun arrived(): Boolean {
        if (!Home.enabled(this)) return false
        val net = Home.wifi(this) ?: return true
        // A different connection than last time is a new arrival, even if the last one was never finished.
        if (Home.newConnection(this, net) || Home.arrivedAt(this) == 0L) {
            Home.setArrivedAt(this, System.currentTimeMillis())
            Home.note(this, "On Wi-Fi, checking if it's home")
        }
        val again = Home.arrive(this, net)
        if (again) return true
        LightWidget.renderAll(this)
        Home.arm(this, Home.JOB_LEAVE)
        return false
    }
}
