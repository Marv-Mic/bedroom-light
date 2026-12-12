package mt.marvin.bedroomlight

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.content.Intent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** Floating panel over the home screen: drag the dot on the triangle, or tap a preset. */
class PanelActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val latest = AtomicReference<LightState?>(null)
    private var lastSend = 0L
    private val delayed = Runnable { flush() }

    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var tri: TriangleView
    private lateinit var bOff: TextView
    private lateinit var bWarm: TextView
    private lateinit var bWhite: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(2) * 3 / 4, stroke)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, 0)

        val root = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { finish() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(getColor(R.color.card_bg), 32, getColor(R.color.card_bg))
            setPadding(dp(20), dp(18), dp(20), dp(18))
            isClickable = true
        }
        root.addView(card, FrameLayout.LayoutParams(dp(360), WRAP_CONTENT, Gravity.CENTER).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        })

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        status = TextView(this).apply {
            setTextColor(getColor(R.color.icon_fg)); textSize = 22f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        detail = TextView(this).apply { setTextColor(getColor(R.color.muted)); textSize = 13f; gravity = Gravity.END }
        top.addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(detail)
        val gear = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            setColorFilter(getColor(R.color.icon_fg))
            background = rounded(getColor(R.color.icon_bg), 22)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Settings and updates"
            setOnClickListener {
                startActivity(Intent(this@PanelActivity, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            }
        }
        top.addView(gear, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(12) })
        card.addView(top)

        tri = TriangleView(this) { s, final -> picked(s, final) }
        card.addView(tri, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        val hint = TextView(this).apply {
            text = "Drag: up = off · left = warm · right = white"
            setTextColor(getColor(R.color.muted)); textSize = 12f; gravity = Gravity.CENTER
        }
        card.addView(hint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        val row = LinearLayout(this)
        bOff = preset("Off"); bWarm = preset("Warm 1%"); bWhite = preset("White 100%")
        for (v in listOf(bOff, bWarm, bWhite)) {
            row.addView(v, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
        }
        bOff.setOnClickListener { presetTap("off") }
        bWarm.setOnClickListener { presetTap("warm") }
        bWhite.setOnClickListener { presetTap("white") }
        card.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        setContentView(root)
        show(Light.cached(this))

        if (Light.key(this).isNotEmpty()) io.execute {
            try { val s = Light.fetch(this); ui.post { show(s) }; LightWidget.renderAll(this) } catch (_: Exception) {}
        }
    }

    private fun preset(label: String) = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; textSize = 13f
        setTextColor(getColor(R.color.icon_fg)); typeface = Typeface.DEFAULT_BOLD
        background = rounded(getColor(R.color.icon_bg), 18)
    }

    private fun show(s: LightState) {
        status.text = Light.statusText(s)
        detail.text = Light.detailText(s)
        tri.bc = Light.fromLight(s)
        tri.lit = s.on
        bOff.background = rounded(getColor(R.color.icon_bg), 18, if (!s.on) getColor(R.color.icon_fg) else 0)
        bWarm.background = rounded(getColor(R.color.icon_bg), 18, if (Light.isWarm(s)) getColor(R.color.icon_fg) else 0)
        bWhite.background = rounded(getColor(R.color.icon_bg), 18, if (Light.isWhite(s)) getColor(R.color.icon_fg) else 0)
    }

    // While dragging, send at most about once a second (the cloud's limit); always send where you let go.
    private fun picked(s: LightState, final: Boolean) {
        status.text = Light.statusText(s)
        detail.text = Light.detailText(s)
        latest.set(s)
        ui.removeCallbacks(delayed)
        val gap = System.currentTimeMillis() - lastSend
        if (final || gap > 1200) flush() else ui.postDelayed(delayed, 1200 - gap)
        if (final) show(s)
    }

    private fun flush() {
        lastSend = System.currentTimeMillis()
        io.execute {
            val s = latest.getAndSet(null) ?: return@execute
            try { Light.set(this, s) } catch (e: Exception) { LightWidget.toast(this, e.message ?: "Couldn't reach the bulb") }
            LightWidget.renderAll(this)
        }
    }

    private fun presetTap(which: String) {
        io.execute {
            try {
                val t = Light.decide(Light.cached(this), which)
                ui.post { show(t) }
                Light.set(this, t)
            } catch (e: Exception) {
                LightWidget.toast(this, e.message ?: "Couldn't reach the bulb")
            }
            LightWidget.renderAll(this)
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
    }

    override fun onDestroy() {
        ui.removeCallbacks(delayed)
        if (latest.get() != null) flush()
        io.shutdown()
        super.onDestroy()
    }

    @Suppress("unused")
    private fun View.gone() { visibility = View.GONE }
}
