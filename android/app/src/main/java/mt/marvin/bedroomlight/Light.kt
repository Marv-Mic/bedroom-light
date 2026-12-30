package mt.marvin.bedroomlight

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.roundToInt

data class LightState(val on: Boolean, val brightness: Int, val ct: Int)

/** What the cloud says about the bulb, including where it sits on the home network. */
data class BulbInfo(val state: LightState, val online: Boolean, val ip: String, val ssid: String)

/** Talks to the Shelly cloud and keeps the last known bulb state. */
object Light {
    const val DEFAULT_SERVER = "shelly-292-eu.shelly.cloud"
    const val DEFAULT_DEVICE = "0892724226ec"

    fun isWarm(s: LightState) = s.on && s.ct <= 3200 && s.brightness <= 2
    fun isWhite(s: LightState) = s.on && s.ct >= 6000 && s.brightness >= 90

    private fun prefs(c: Context) = c.getSharedPreferences("light", Context.MODE_PRIVATE)
    fun key(c: Context) = prefs(c).getString("key", "") ?: ""
    fun server(c: Context) = prefs(c).getString("srv", DEFAULT_SERVER) ?: DEFAULT_SERVER
    fun device(c: Context) = prefs(c).getString("dev", DEFAULT_DEVICE) ?: DEFAULT_DEVICE

    // The cloud key only ever goes to Shelly's own servers, whatever ends up in the Server box.
    private val SHELLY_HOST = Regex("^[a-z0-9-]+\\.shelly\\.cloud$")
    fun isShellyServer(s: String) = SHELLY_HOST.matches(s)

    /** False (and nothing saved) if the server isn't a Shelly one. */
    fun saveSettings(c: Context, key: String, srv: String, dev: String): Boolean {
        val cleanSrv = srv.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/')
        if (cleanSrv.isNotEmpty() && !isShellyServer(cleanSrv)) return false
        prefs(c).edit()
            .putString("key", key.trim())
            .putString("srv", cleanSrv.ifEmpty { DEFAULT_SERVER })
            .putString("dev", dev.trim().ifEmpty { DEFAULT_DEVICE })
            .apply()
        return true
    }

    fun cached(c: Context): LightState {
        val p = prefs(c)
        // Once the bulb's own timer has run out, the light is off even if nobody has asked it yet.
        val offAt = p.getLong("offAt", 0)
        val timedOut = offAt > 0 && System.currentTimeMillis() >= offAt
        return LightState(p.getBoolean("on", false) && !timedOut, p.getInt("br", 50), p.getInt("ct", 4000))
    }

    fun cacheAge(c: Context) = System.currentTimeMillis() - prefs(c).getLong("stamp", 0)

    /** [offAt] is when the bulb's own timer switches it off, or 0 if no timer is running. */
    fun store(c: Context, s: LightState, offAt: Long = 0) {
        prefs(c).edit()
            .putBoolean("on", s.on).putInt("br", s.brightness).putInt("ct", s.ct)
            .putLong("offAt", offAt)
            .putLong("stamp", System.currentTimeMillis())
            .apply()
    }

    // The Shelly cloud allows one request per second. The gap is measured from when the
    // previous request *finished*, because the cloud counts arrival times, not send times.
    private const val GAP_MS = 1500L
    private val lock = Any()
    private var lastDone = 0L

    class HttpError(val code: Int, msg: String) : Exception(msg)

    private fun post(c: Context, path: String, body: JSONObject): String {
        synchronized(lock) {
            var last: Exception? = null
            for (attempt in 1..3) {
                val wait = lastDone + GAP_MS - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                val started = System.currentTimeMillis()
                try {
                    val text = request(c, path, body)
                    log(c, "$path ok ${System.currentTimeMillis() - started}ms" + if (attempt > 1) " (try $attempt)" else "")
                    return text
                } catch (e: HttpError) {
                    log(c, "$path HTTP ${e.code} ${System.currentTimeMillis() - started}ms")
                    if (e.code == 401) throw e
                    last = e
                } catch (e: Exception) {
                    log(c, "$path ${e.javaClass.simpleName}: ${e.message}")
                    last = e
                } finally {
                    lastDone = System.currentTimeMillis()
                }
            }
            throw last ?: Exception("Couldn't reach the bulb")
        }
    }

    private fun request(c: Context, path: String, body: JSONObject): String {
        val host = server(c)
        if (!isShellyServer(host)) throw Exception("Server isn't a Shelly address")
        val url = URL("https://$host/v2/devices/api/$path?auth_key=" + URLEncoder.encode(key(c), "UTF-8"))
        val con = url.openConnection() as HttpURLConnection
        try {
            con.requestMethod = "POST"
            con.instanceFollowRedirects = false
            con.connectTimeout = 8000
            con.readTimeout = 8000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = con.responseCode
            val stream = if (code in 200..299) con.inputStream else con.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401) throw HttpError(code, "Cloud key not accepted")
            if (code == 429) throw HttpError(code, "Shelly busy, try again")
            if (code !in 200..299) throw HttpError(code, "Shelly error $code")
            return text
        } finally {
            con.disconnect()
        }
    }

    // Small activity log shown in the app, to track down any remaining errors.
    private val timeFmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.UK)

    fun log(c: Context, line: String) {
        val p = prefs(c)
        val lines = (p.getString("log", "") ?: "").lines().filter { it.isNotBlank() }
        val next = (listOf(timeFmt.format(java.util.Date()) + "  " + line) + lines).take(25)
        p.edit().putString("log", next.joinToString("\n")).apply()
    }

    fun logText(c: Context) = prefs(c).getString("log", "") ?: ""

    fun fetch(c: Context): LightState = info(c).state

    fun info(c: Context): BulbInfo {
        val body = JSONObject()
            .put("ids", JSONArray().put(device(c)))
            .put("select", JSONArray().put("status"))
        val txt = post(c, "get", body).trim()
        val d: JSONObject = if (txt.startsWith("[")) {
            JSONArray(txt).getJSONObject(0)
        } else {
            val o = JSONObject(txt)
            o.optJSONArray("data")?.optJSONObject(0) ?: o
        }
        val st = d.optJSONObject("status") ?: JSONObject()
        var comp: JSONObject? = null
        val it = st.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (Regex("^(cct|light|white):0$").matches(k)) { comp = st.optJSONObject(k); break }
        }
        val cc = comp ?: st.optJSONArray("lights")?.optJSONObject(0) ?: JSONObject()
        val on = when {
            cc.has("output") -> cc.optBoolean("output")
            cc.has("ison") -> cc.optBoolean("ison")
            else -> cc.optBoolean("on")
        }
        val br = cc.optDouble("brightness", 50.0).roundToInt()
        val ct = when {
            cc.has("ct") -> cc.optDouble("ct").roundToInt()
            cc.has("temp") -> cc.optDouble("temp").roundToInt()
            cc.has("temperature") -> cc.optDouble("temperature").roundToInt()
            else -> 4000
        }
        val s = LightState(on, br, ct)
        val started = cc.optLong("timer_started_at", 0)
        val secs = cc.optLong("timer_duration", 0)
        store(c, s, if (on && started > 0 && secs > 0) (started + secs) * 1000 else 0)
        val wifi = st.optJSONObject("wifi") ?: JSONObject()
        val online = when (val o = d.opt("online")) { is Boolean -> o; is Number -> o.toInt() != 0; else -> true }
        return BulbInfo(s, online, wifi.optString("sta_ip", ""), wifi.optString("ssid", ""))
    }

    /** Saves the new state straight away (so the widget updates instantly), then sends it. */
    fun set(c: Context, s: LightState) = send(c, s, 0)

    /** Switches on; the bulb itself switches off again after [seconds], whatever the phone is doing. */
    fun setFor(c: Context, s: LightState, seconds: Int) = send(c, s, seconds)

    private fun send(c: Context, s: LightState, seconds: Int) {
        store(c, s, if (seconds > 0) System.currentTimeMillis() + seconds * 1000L else 0)
        val b = JSONObject().put("id", device(c)).put("channel", 0).put("on", s.on)
        if (s.on) b.put("brightness", s.brightness).put("temperature", s.ct)
        if (seconds > 0) b.put("toggle_after", seconds)
        post(c, "set/light", b)
    }

    /** Off, warm or white. Warm/white turn the light off if it is already on that preset. */
    fun decide(cur: LightState, which: String): LightState {
        return when (which) {
            "warm" -> if (isWarm(cur)) cur.copy(on = false) else LightState(true, 1, 2700)
            "white" -> if (isWhite(cur)) cur.copy(on = false) else LightState(true, 100, 6500)
            else -> cur.copy(on = false)
        }
    }

    // Triangle: off at the top, warm 100% bottom-left, white 100% bottom-right.
    private val VO = floatArrayOf(0.5f, 0.06f)
    private val VY = floatArrayOf(0.06f, 0.94f)
    private val VW = floatArrayOf(0.94f, 0.94f)
    private val CO = intArrayOf(24, 22, 21)
    private val CY = intArrayOf(255, 160, 67)
    private val CW = intArrayOf(235, 242, 255)

    /** Weights for (off, warm, white) at a point in 0..1 space. */
    fun bary(x: Float, y: Float): FloatArray {
        val d = (VY[1] - VW[1]) * (VO[0] - VW[0]) + (VW[0] - VY[0]) * (VO[1] - VW[1])
        val a = ((VY[1] - VW[1]) * (x - VW[0]) + (VW[0] - VY[0]) * (y - VW[1])) / d
        val b = ((VW[1] - VO[1]) * (x - VW[0]) + (VO[0] - VW[0]) * (y - VW[1])) / d
        return floatArrayOf(a, b, 1 - a - b)
    }

    fun clamp(x: Float, y: Float): FloatArray {
        val w = bary(x, y).map { max(0f, it) }
        val s = w.sum()
        return floatArrayOf(w[0] / s, w[1] / s, w[2] / s)
    }

    /** Where the triangle's dot can stop: off, then the same levels on warm, middle and white. */
    val stops: List<LightState> = buildList {
        add(LightState(false, 1, 4600))
        for (b in listOf(5, 25, 50, 70, 100)) {
            add(LightState(true, b, 2700))
            if (b > 5) add(LightState(true, b, 4600)) // no room for a middle stop near the tip
            add(LightState(true, b, 6500))
        }
    }

    /** The stop closest to a touch, measured on screen (w and h are the triangle's size). */
    fun snap(x: Float, y: Float, w: Int, h: Int): LightState {
        val t = pos(clamp(x, y))
        return stops.minBy {
            val p = pos(fromLight(it))
            val dx = (p[0] - t[0]) * w
            val dy = (p[1] - t[1]) * h
            dx * dx + dy * dy
        }
    }

    fun fromLight(s: LightState): FloatArray {
        val o = if (s.on) 1 - s.brightness / 100f else 1f
        val t = ((s.ct - 2700) / 3800f).coerceIn(0f, 1f)
        val r = 1 - o
        return floatArrayOf(o, r * (1 - t), r * t)
    }

    fun pos(bc: FloatArray) = floatArrayOf(
        bc[0] * VO[0] + bc[1] * VY[0] + bc[2] * VW[0],
        bc[0] * VO[1] + bc[1] * VY[1] + bc[2] * VW[1]
    )

    fun color(bc: FloatArray): Int {
        val r = (CO[0] * bc[0] + CY[0] * bc[1] + CW[0] * bc[2]).roundToInt().coerceIn(0, 255)
        val g = (CO[1] * bc[0] + CY[1] * bc[1] + CW[1] * bc[2]).roundToInt().coerceIn(0, 255)
        val b = (CO[2] * bc[0] + CY[2] * bc[1] + CW[2] * bc[2]).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Colour of the bulb as shown on the widget: its mix at full brightness, grey when off. */
    fun bulbColor(s: LightState): Int {
        if (!s.on) return 0xFF3A3A3A.toInt()
        val t = ((s.ct - 2700) / 3800f).coerceIn(0f, 1f)
        return color(floatArrayOf(0f, 1 - t, t))
    }

    fun statusText(s: LightState) = if (s.on) "${s.brightness}%" else "OFF"
    fun detailText(s: LightState) = if (s.on) "${s.ct}K" else ""
}
