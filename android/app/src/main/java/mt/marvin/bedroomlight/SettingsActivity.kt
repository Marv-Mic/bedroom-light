package mt.marvin.bedroomlight

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** One-time setup: paste the Shelly cloud key. */
class SettingsActivity : Activity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun field(label: String, value: String, secret: Boolean, parent: LinearLayout): EditText {
        parent.addView(TextView(this).apply {
            text = label; setTextColor(getColor(R.color.muted)); textSize = 13f
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        val e = EditText(this).apply {
            setText(value); setTextColor(getColor(R.color.icon_fg)); textSize = 16f; isSingleLine = true
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = GradientDrawable().apply { setColor(getColor(R.color.icon_bg)); cornerRadius = dp(12).toFloat() }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        parent.addView(e, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        return e
    }

    private fun button(label: String, bg: Int, fg: Int) = TextView(this).apply {
        text = label; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(fg)
        gravity = android.view.Gravity.CENTER
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(16).toFloat() }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(28))
            setBackgroundColor(getColor(R.color.icon_bg))
        }
        col.addView(TextView(this).apply {
            text = "Bedroom light"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(getColor(R.color.icon_fg))
        })
        col.addView(TextView(this).apply {
            text = "Paste your Shelly cloud key once. In the Shelly app: User settings → Authorization cloud key. " +
                "It stays on this phone.\n\nThen long-press your home screen → Widgets → Bedroom light, and resize it to 1×1, 2×1 or 4×1."
            textSize = 15f; setTextColor(getColor(R.color.muted))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        val key = field("Cloud key", Light.key(this), true, col)
        val srv = field("Server", Light.server(this), false, col)
        val dev = field("Device ID", Light.device(this), false, col)

        val msg = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.muted)) }
        val save = button("Save and test", getColor(R.color.icon_fg), getColor(R.color.icon_bg))
        col.addView(save, LinearLayout.LayoutParams(MATCH_PARENT, dp(54)).apply { topMargin = dp(24) })
        col.addView(msg, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        save.setOnClickListener {
            if (!Light.saveSettings(this, key.text.toString(), srv.text.toString(), dev.text.toString())) {
                msg.text = "The server must end in .shelly.cloud. Nothing was saved."
                return@setOnClickListener
            }
            msg.text = "Testing…"
            Thread {
                val text = try {
                    val s = Light.fetch(this)
                    "Connected. The light is " + (if (s.on) "on at ${s.brightness}%, ${s.ct}K." else "off.")
                } catch (e: Exception) {
                    "Couldn't connect: " + (e.message ?: "unknown error")
                }
                LightWidget.renderAll(this)
                runOnUiThread { msg.text = text; logView?.text = Light.logText(this) }
            }.start()
        }

        homeSection(col)

        // Updates
        val upd = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.muted)) }
        val updBtn = button("Check for update", getColor(R.color.icon_bg), getColor(R.color.icon_fg))
        col.addView(upd, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        col.addView(updBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(8) })
        upd.text = "Version: build ${Updater.current(this)}"
        updBtn.setOnClickListener { checkOrInstall(upd, updBtn) }

        // Activity log
        val logTitle = TextView(this).apply {
            text = "Recent activity"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(getColor(R.color.icon_fg))
        }
        logView = TextView(this).apply {
            textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(getColor(R.color.muted)); setTextIsSelectable(true)
        }
        col.addView(logTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        col.addView(logView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        setContentView(ScrollView(this).apply { setBackgroundColor(getColor(R.color.icon_bg)); addView(col) })


    }

    /** "Light on when I get home": on/off switch plus what it does by day and by night. */
    private fun homeSection(col: LinearLayout) {
        val status = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.muted)) }
        val sw = Switch(this).apply {
            text = "Light on when I get home"; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.icon_fg)); isChecked = Home.enabled(context)
        }
        fun show() { status.text = if (Home.enabled(this)) Home.summary(this) else "Switches off by itself after 10 minutes." }
        show()
        sw.setOnCheckedChangeListener { _, on ->
            if (!on) { Home.disable(this); show(); return@setOnCheckedChangeListener }
            status.text = "Looking for your bulb on this Wi-Fi…"
            sw.isEnabled = false
            Thread {
                val error = try { Home.enable(this); null } catch (e: Exception) { e.message ?: "Couldn't reach the bulb" }
                runOnUiThread {
                    sw.isEnabled = true
                    if (error != null) sw.isChecked = false // runs the listener, which resets the text
                    if (error != null) status.text = error else show()
                    logView?.text = Light.logText(this)
                }
            }.start()
        }
        col.addView(sw, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        lookRow(col, "Day", false)
        lookRow(col, "Night (sunset to sunrise)", true)
        col.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        val test = button("Test now", getColor(R.color.icon_bg), getColor(R.color.icon_fg))
        test.setOnClickListener {
            if (!Home.enabled(this)) { status.text = "Switch this on first, then test."; return@setOnClickListener }
            test.isEnabled = false
            status.text = "Testing…"
            Thread {
                val result = Home.test(this)
                runOnUiThread {
                    test.isEnabled = true
                    status.text = "$result\n\nTo test the whole thing, switch Wi-Fi off, wait until the history below says " +
                        "\"on mobile data\", then switch it back on. For the next 15 minutes there's no need to stay away."
                    showHistory()
                }
            }.start()
        }
        col.addView(test, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(12) })
        homeView = TextView(this).apply {
            textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(getColor(R.color.muted)); setTextIsSelectable(true)
        }
        col.addView(homeView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        showHistory()
    }

    /** Brightness slider with a button that flips between white and warm. */
    private fun lookRow(col: LinearLayout, name: String, night: Boolean) {
        val label = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.icon_fg)) }
        val colour = button("", getColor(R.color.icon_fg), getColor(R.color.icon_bg))
        val bar = SeekBar(this).apply { max = 99; progress = Home.look(context, night).brightness - 1 }
        fun isWhite() = Home.look(this, night).ct >= 4000
        fun paint() {
            colour.text = if (isWhite()) "White" else "Warm"
            label.text = "$name: ${colour.text} ${bar.progress + 1}%"
        }
        colour.setOnClickListener { Home.setLook(this, night, !isWhite(), bar.progress + 1); paint() }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) = paint()
            override fun onStartTrackingTouch(b: SeekBar) {}
            override fun onStopTrackingTouch(b: SeekBar) = Home.setLook(this@SettingsActivity, night, isWhite(), b.progress + 1)
        })
        paint()
        val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(bar, LinearLayout.LayoutParams(0, dp(48), 1f))
        row.addView(colour, LinearLayout.LayoutParams(dp(84), dp(42)))
        col.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })
        col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private var homeView: TextView? = null
    private fun showHistory() { homeView?.text = Home.history(this).ifEmpty { "No comings or goings seen yet." } }

    // Keeps the history current while this screen is open.
    private val prefsChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == "history") runOnUiThread { showHistory() }
    }

    override fun onPause() {
        getSharedPreferences("home", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsChanged)
        super.onPause()
    }

    private var logView: TextView? = null

    override fun onResume() {
        super.onResume()
        Home.ensureArmed(this)
        getSharedPreferences("home", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsChanged)
        showHistory()
        logView?.text = Light.logText(this).ifEmpty { "Nothing yet." }
    }

    private var pending: Long? = null

    private fun checkOrInstall(status: TextView, btn: TextView) {
        val v = pending
        if (v == null) {
            status.text = "Checking…"
            Thread {
                val n = Updater.newer(this)
                runOnUiThread {
                    pending = n
                    if (n == null) status.text = "Up to date (build ${Updater.current(this)})."
                    else { status.text = "Build $n is available (you have ${Updater.current(this)})."; btn.text = "Update now" }
                }
            }.start()
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            status.text = "Allow \"Install unknown apps\" for Bedroom light, then come back and tap Update now again."
            startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:$packageName")))
            return
        }
        status.text = "Downloading build $v…"
        Thread {
            try {
                Updater.install(this)
                runOnUiThread { status.text = "Installing build $v…" }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Update failed: " + (e.message ?: "unknown error") }
            }
        }.start()
    }
}
