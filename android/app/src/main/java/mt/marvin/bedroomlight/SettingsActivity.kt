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
                runOnUiThread { msg.text = text }
            }.start()
        }

        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF0B0B0B.toInt()); addView(col) })
    }
}
