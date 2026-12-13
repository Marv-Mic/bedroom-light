package mt.marvin.receipts

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Opens from the app icon: Drive setup, what's waiting/sent, and Check for update. */
class SettingsActivity : Activity() {
    private lateinit var status: LinearLayout
    private lateinit var driveStatus: TextView
    private lateinit var setupMsg: TextView
    private lateinit var updateBtn: TextView
    private var newer: Long? = null

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val c = this
        val p = Outbox.prefs(c)
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(Ui.text(c, "Receipts", 28f, bold = true))
        col.addView(Ui.text(c, "Snap receipts and your accountant logs them from Google Drive.", 14f, R.color.muted)
            .apply { setPadding(0, dp(4), 0, dp(16)) })
        col.addView(Ui.button(c, "Scan receipts", primary = true) {
            startActivity(Intent(c, ReviewActivity::class.java).setAction(ReviewActivity.ACTION_SCAN))
        }.apply { textSize = 17f; setPadding(0, dp(17), 0, dp(17)) })

        col.addView(Ui.label(c, "OUTBOX"))
        status = card()
        col.addView(status)

        col.addView(Ui.label(c, "GOOGLE DRIVE"))
        val g = card()
        driveStatus = Ui.text(c, "", 15f, bold = true)
        g.addView(driveStatus)
        g.addView(Ui.text(c, "Receipts upload to the Receipts folder in your Drive through a small script in your own Google account.", 14f, R.color.muted)
            .apply { setPadding(0, dp(4), 0, 0) })
        val btns = Ui.row(c)
        btns.addView(Ui.button(c, "Connect Google Drive", primary = true) { scanCode() }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        btns.addView(Ui.button(c, "Paste link") { pasteLink() }, Ui.lp(0, WRAP_CONTENT, 0.7f))
        g.addView(btns, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })
        setupMsg = Ui.text(c, "", 14f, R.color.muted).apply { setPadding(0, dp(10), 0, 0); visibility = View.GONE }
        g.addView(setupMsg)
        col.addView(g)

        col.addView(Ui.label(c, "APP"))
        val a = card()
        a.addView(Ui.text(c, "Version build ${Updater.current(c)}", 14f, R.color.muted))
        updateBtn = Ui.button(c, "Check for update") { update() }
        a.addView(updateBtn, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        col.addView(a)

        setContentView(ScrollView(c).apply { addView(col) })
        update() // one quick check when you open the app; never in the background
    }

    override fun onResume() {
        super.onResume()
        renderStatus()
        renderDrive()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@SettingsActivity, R.color.card, 22)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun renderStatus() {
        val c = this
        status.removeAllViews()
        val waiting = Outbox.pending(c)
        val fmt = SimpleDateFormat("d MMM, HH:mm", Locale.UK)
        if (waiting.isEmpty()) {
            status.addView(Ui.text(c, "Nothing waiting. Everything has been sent.", 15f))
        } else {
            val held = waiting.any { it.error == "setup" }
            status.addView(Ui.text(c, "${waiting.size} batch${if (waiting.size == 1) "" else "es"} waiting to send", 15f, bold = true))
            status.addView(Ui.text(c,
                if (held) "Held until Google Drive is connected below."
                else "They go automatically as soon as you have internet.", 14f, R.color.muted))
            for (b in waiting) {
                val why = b.info.getProperty("lastTry")?.let { "  ·  last try: $it" } ?: ""
                status.addView(Ui.text(c, "${fmt.format(Date(b.created))}  ·  ${b.tag}  ·  ${b.count} photo(s)$why", 13f, R.color.muted)
                    .apply { setPadding(0, dp(6), 0, 0) })
            }
            status.addView(Ui.button(c, "Send now") { Outbox.clearErrors(c); Outbox.kick(c); Ui.toast(c, "Trying now…") },
                Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        val sent = Outbox.history(c).take(8)
        if (sent.isNotEmpty()) {
            status.addView(Ui.text(c, "Recently sent", 13f, R.color.muted, true).apply { setPadding(0, dp(16), 0, dp(2)) })
            for (o in sent) {
                val bits = listOf(o.optString("tag"), "${o.optInt("count")} photo(s)", o.optString("category"), o.optString("note"))
                    .filter { it.isNotBlank() }
                status.addView(Ui.text(c, fmt.format(Date(o.optLong("time"))) + "  ·  " + bits.joinToString("  ·  "), 13f)
                    .apply { setPadding(0, dp(4), 0, 0); maxLines = 1 })
            }
        }
    }

    private fun renderDrive() {
        val url = Outbox.prefs(this).getString("driveUrl", "")!!
        driveStatus.text = if (url.isBlank()) "Not connected yet" else "Connected"
    }

    /** Scans the code shown on the script's setup page. */
    private fun scanCode() {
        GmsBarcodeScanning.getClient(this,
            GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
            .startScan()
            .addOnSuccessListener { code -> connect(code.rawValue ?: "") }
            .addOnFailureListener { show("Couldn't open the code scanner: ${it.message}. Use Paste link instead.") }
    }

    private fun pasteLink() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this).toString() else ""
        connect(text)
    }

    private fun connect(raw: String) {
        val url = raw.trim()
        if (!url.startsWith("https://script.google.com/") || !url.contains("/exec")) {
            show("That isn't the Receipts script link. It starts with https://script.google.com/ and ends with /exec.")
            return
        }
        show("Checking the link…")
        thread {
            val msg = try {
                Uploader.post(url, JSONObject().put("ping", true))
                Outbox.prefs(this).edit().putString("driveUrl", url).apply()
                Outbox.clearErrors(this); Outbox.kick(this)
                "Connected. Receipts will upload to Drive."
            } catch (x: Exception) {
                "That link didn't work: ${x.message}"
            }
            runOnUiThread { show(msg); renderDrive(); renderStatus() }
        }
    }

    private fun show(s: String) { setupMsg.text = s; setupMsg.visibility = View.VISIBLE }

    private fun update() {
        val target = newer
        if (target != null) {
            updateBtn.text = "Downloading…"
            thread {
                try { Updater.install(applicationContext) } catch (e: Exception) {
                    Ui.toast(this, "Update failed: ${e.message}")
                    runOnUiThread { updateBtn.text = "Update now" }
                }
            }
            return
        }
        updateBtn.text = "Checking…"
        thread {
            val latest = Updater.latest()
            runOnUiThread {
                when {
                    latest == null -> updateBtn.text = "Couldn't check. Try again"
                    latest > Updater.current(this) -> { newer = latest; updateBtn.text = "Update now (build $latest)" }
                    else -> updateBtn.text = "Up to date"
                }
            }
        }
    }
}
