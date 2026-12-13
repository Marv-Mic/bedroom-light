package mt.marvin.receipts

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Talks to the small Google script in Marvin's own Drive. */
object Uploader {
    /** The link is wrong or the script isn't shared as "Anyone": retrying won't help until it's fixed. */
    class SetupError(msg: String) : IOException(msg)

    fun post(url: String, body: JSONObject): JSONObject {
        var con = URL(url).openConnection() as HttpURLConnection
        con.instanceFollowRedirects = false
        con.requestMethod = "POST"
        con.doOutput = true
        con.connectTimeout = 15000
        con.readTimeout = 90000
        con.setRequestProperty("Content-Type", "application/json")
        con.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        var code = con.responseCode
        // Google answers with a redirect to where the result is waiting.
        var hops = 0
        while (code in 301..308 && hops++ < 5) {
            val loc = con.getHeaderField("Location") ?: break
            con.disconnect()
            con = URL(loc).openConnection() as HttpURLConnection
            con.instanceFollowRedirects = false
            con.connectTimeout = 15000
            con.readTimeout = 90000
            code = con.responseCode
        }
        try {
            if (code == 404) throw SetupError("The Drive link doesn't work any more. Connect Google Drive again.")
            if (code != 200) throw IOException("Google answered $code")
            val text = con.inputStream.bufferedReader().use { it.readText() }
            val o = try { JSONObject(text) } catch (_: Exception) {
                throw SetupError("The Drive script isn't open to the app. Redeploy it with access \"Anyone\".")
            }
            if (!o.optBoolean("ok")) throw IOException(o.optString("error", "Drive script error"))
            return o
        } finally {
            con.disconnect()
        }
    }
}
