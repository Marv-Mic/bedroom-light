package mt.marvin.bedroomlight

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One-time setup: paste the Shelly cloud key. */
class SettingsActivity : Activity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun field(label: String, value: String, secret: Boolean, parent: LinearLayout): EditText {
        parent.addView(TextView(this).apply {
            text = label; setTextColor(0xFF8A8A8A.toInt()); textSize = 13f
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        val e = EditText(this).apply {
            setText(value); setTextColor(0xFFF2F2F2.toInt()); textSize = 16f; isSingleLine = true
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = GradientDrawable().apply { setColor(0xFF161616.toInt()); cornerRadius = dp(12).toFloat() }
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
            setBackgroundColor(0xFF0B0B0B.toInt())
        }
        col.addView(TextView(this).apply {
            text = "Bedroom light"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFF2F2F2.toInt())
        })
        col.addView(TextView(this).apply {
            text = "Paste your Shelly cloud key once. In the Shelly app: User settings → Authorization cloud key. " +
                "It stays on this phone.\n\nThen long-press your home screen → Widgets → Bedroom light, and resize it to 1×1, 2×1 or 4×1."
            textSize = 15f; setTextColor(0xFF8A8A8A.toInt())
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        val key = field("Cloud key", Light.key(this), true, col)
        val srv = field("Server", Light.server(this), false, col)
        val dev = field("Device ID", Light.device(this), false, col)

        val msg = TextView(this).apply { textSize = 14f; setTextColor(0xFF8A8A8A.toInt()) }
        val save = button("Save and test", 0xFFFFA043.toInt(), 0xFF1A1310.toInt())
        col.addView(save, LinearLayout.LayoutParams(MATCH_PARENT, dp(54)).apply { topMargin = dp(24) })
        col.addView(msg, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        save.setOnClickListener {
            Light.saveSettings(this, key.text.toString(), srv.text.toString(), dev.text.toString())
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

        // Updates
        val upd = TextView(this).apply { textSize = 14f; setTextColor(0xFF8A8A8A.toInt()) }
        val updBtn = button("Check for update", 0xFF161616.toInt(), 0xFFF2F2F2.toInt())
        col.addView(upd, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        col.addView(updBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(8) })
        upd.text = "Version: build ${Updater.current(this)}"
        updBtn.setOnClickListener { checkOrInstall(upd, updBtn) }

        // Activity log
        val logTitle = TextView(this).apply {
            text = "Recent activity"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFF2F2F2.toInt())
        }
        logView = TextView(this).apply {
            textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(0xFF8A8A8A.toInt()); setTextIsSelectable(true)
        }
        col.addView(logTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        col.addView(logView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF0B0B0B.toInt()); addView(col) })

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        updateStatus = upd
        updateButton = updBtn
        if (intent?.getBooleanExtra("update", false) == true) checkOrInstall(upd, updBtn)
        else Thread {
            val v = Updater.newer(this)
            if (v != null) runOnUiThread { upd.text = "Build $v is available (you have ${Updater.current(this)})."; updBtn.text = "Install update" }
        }.start()
    }

    private var logView: TextView? = null
    private var updateStatus: TextView? = null
    private var updateButton: TextView? = null

    override fun onResume() {
        super.onResume()
        logView?.text = Light.logText(this).ifEmpty { "Nothing yet." }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        val s = updateStatus; val b = updateButton
        if (i.getBooleanExtra("update", false) && s != null && b != null) checkOrInstall(s, b)
    }

    private fun checkOrInstall(status: TextView, btn: TextView) {
        if (!packageManager.canRequestPackageInstalls()) {
            status.text = "Allow \"Install unknown apps\" for Bedroom light, then come back and tap again."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        status.text = "Checking…"
        Thread {
            val v = Updater.newer(this)
            if (v == null) { runOnUiThread { status.text = "Up to date (build ${Updater.current(this)})."; btn.text = "Check for update" }; return@Thread }
            runOnUiThread { status.text = "Downloading build $v…" }
            try {
                Updater.install(this)
                runOnUiThread { status.text = "Installing build $v…" }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Update failed: " + (e.message ?: "unknown error") }
            }
        }.start()
    }
}
