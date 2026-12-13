package mt.marvin.receipts

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Opens from the app icon: Gmail setup, what's waiting/sent, and Check for update. */
class SettingsActivity : Activity() {
    private lateinit var status: LinearLayout
    private lateinit var email: EditText
    private lateinit var pass: EditText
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
        col.addView(Ui.text(c, "Snap receipts and your accountant logs them from Gmail.", 14f, R.color.muted)
            .apply { setPadding(0, dp(4), 0, dp(16)) })
        col.addView(Ui.button(c, "Scan receipts", primary = true) {
            startActivity(Intent(c, ReviewActivity::class.java).setAction(ReviewActivity.ACTION_SCAN))
        }.apply { textSize = 17f; setPadding(0, dp(17), 0, dp(17)) })

        col.addView(Ui.label(c, "OUTBOX"))
        status = card()
        col.addView(status)

        col.addView(Ui.label(c, "GMAIL"))
        val g = card()
        g.addView(Ui.text(c, "Receipts are emailed from your Gmail to your own +receipts address. " +
            "Use a Google app password (not your normal password). It stays on this phone.", 14f, R.color.muted))
        email = field("Your Gmail address", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply { setText(p.getString("email", "")) }
        pass = field("App password (16 letters)", InputType.TYPE_TEXT_VARIATION_PASSWORD).apply { setText(p.getString("password", "")) }
        g.addView(email, fieldLp()); g.addView(pass, fieldLp())
        val btns = Ui.row(c)
        btns.addView(Ui.button(c, "Get app password") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/apppasswords")))
        }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        btns.addView(Ui.button(c, "Save & test", primary = true) { saveAndTest() }, Ui.lp(0, WRAP_CONTENT, 1f))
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
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@SettingsActivity, R.color.card, 22)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun field(hintText: String, variation: Int) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Ui.color(this@SettingsActivity, R.color.muted))
        setTextColor(Ui.color(this@SettingsActivity, R.color.fg))
        background = Ui.round(this@SettingsActivity, R.color.bg, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = InputType.TYPE_CLASS_TEXT or variation
        isSingleLine = true
    }

    private fun fieldLp() = Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }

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
                if (held) "Held until your Gmail details below work."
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

    private fun saveAndTest() {
        val e = email.text.toString().trim()
        val pw = pass.text.toString().replace(" ", "")
        if (!e.contains("@") || pw.isEmpty()) { show("Enter your Gmail address and app password."); return }
        Outbox.prefs(this).edit().putString("email", e).putString("password", pw).apply()
        show("Sending a test email…")
        thread {
            val msg = try {
                Mailer.send(e, pw, Outbox.plusAddress(e), "[Receipts app] Test",
                    "This is a test from the Receipts app. It isn't a receipt; nothing to log.", emptyList())
                Outbox.clearErrors(this); Outbox.kick(this)
                "Works. A test email went to ${Outbox.plusAddress(e)}."
            } catch (x: Mailer.AuthError) {
                "Gmail refused it. Check the address and make a new app password."
            } catch (x: Exception) {
                "Couldn't reach Gmail: ${x.message}. Saved anyway; it'll retry."
            }
            runOnUiThread { show(msg); renderStatus() }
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
