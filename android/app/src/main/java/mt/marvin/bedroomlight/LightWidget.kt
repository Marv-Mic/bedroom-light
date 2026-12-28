package mt.marvin.bedroomlight

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.widget.RemoteViews
import android.widget.Toast

class LightWidget : AppWidgetProvider() {

    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) {
        renderAll(c)
        Home.ensureArmed(c)
        val pending = goAsync()
        Thread {
            if (Light.key(c).isNotEmpty()) try { Light.fetch(c) } catch (_: Exception) {}
            renderAll(c)
            pending.finish()
        }.start()
    }

    override fun onAppWidgetOptionsChanged(c: Context, mgr: AppWidgetManager, id: Int, opts: Bundle) {
        renderAll(c)
    }

    companion object {
        const val ACT_OFF = "mt.marvin.bedroomlight.OFF"
        const val ACT_WARM = "mt.marvin.bedroomlight.WARM"
        const val ACT_WHITE = "mt.marvin.bedroomlight.WHITE"

        private const val WARM = 0xFFFFA043.toInt()
        private const val WHITE = 0xFFEBF2FF.toInt()

        fun renderAll(c: Context) {
            val mgr = AppWidgetManager.getInstance(c)
            val ids = mgr.getAppWidgetIds(ComponentName(c, LightWidget::class.java))
            if (ids.isEmpty()) return
            val v = views(c)
            for (id in ids) mgr.updateAppWidget(id, v)
        }

        private fun views(c: Context): RemoteViews {
            val s = Light.cached(c)
            val large = large(c, s)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                RemoteViews(
                    mapOf(
                        SizeF(40f, 40f) to small(c, s),
                        SizeF(110f, 40f) to medium(c, s),
                        SizeF(220f, 40f) to large
                    )
                )
            } else large
        }

        private fun small(c: Context, s: LightState) = RemoteViews(c.packageName, R.layout.w_small).apply {
            setInt(R.id.dot, "setColorFilter", if (s.on) Light.bulbColor(s) else c.getColor(R.color.icon_fg))
            setTextViewText(R.id.status, if (s.on) "${s.brightness}%" else "")
            setViewVisibility(R.id.status, if (s.on) android.view.View.VISIBLE else android.view.View.GONE)
            setOnClickPendingIntent(R.id.root, if (Light.key(c).isEmpty()) settings(c) else panel(c))
        }

        private fun medium(c: Context, s: LightState) = RemoteViews(c.packageName, R.layout.w_medium).apply {
            buttons(c, this, s)
        }

        private fun large(c: Context, s: LightState) = RemoteViews(c.packageName, R.layout.w_large).apply {
            setTextViewText(R.id.status, Light.statusText(s))
            setTextViewText(R.id.detail, Light.detailText(s))
            buttons(c, this, s)
        }

        private fun buttons(c: Context, v: RemoteViews, s: LightState) {
            val noKey = Light.key(c).isEmpty()
            v.setOnClickPendingIntent(R.id.b_off, if (noKey) settings(c) else action(c, ACT_OFF, 1))
            v.setOnClickPendingIntent(R.id.b_warm, if (noKey) settings(c) else action(c, ACT_WARM, 2))
            v.setOnClickPendingIntent(R.id.b_white, if (noKey) settings(c) else action(c, ACT_WHITE, 3))
            v.setOnClickPendingIntent(R.id.b_exp, if (noKey) settings(c) else panel(c))
            v.setInt(R.id.b_off, "setBackgroundResource", if (!s.on) R.drawable.btn_on else R.drawable.btn)
            v.setInt(R.id.b_warm, "setBackgroundResource", if (Light.isWarm(s)) R.drawable.btn_on else R.drawable.btn)
            v.setInt(R.id.b_white, "setBackgroundResource", if (Light.isWhite(s)) R.drawable.btn_on else R.drawable.btn)
            v.setInt(R.id.i_off, "setColorFilter", c.getColor(R.color.icon_fg))
            v.setInt(R.id.i_warm, "setColorFilter", WARM)
            v.setInt(R.id.i_white, "setColorFilter", WHITE)
        }

        private fun action(c: Context, act: String, code: Int): PendingIntent {
            val i = Intent(c, TapReceiver::class.java).setAction(act)
            return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun panel(c: Context): PendingIntent {
            val i = Intent(c, PanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(c, 10, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun settings(c: Context): PendingIntent {
            val i = Intent(c, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(c, 11, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        fun toast(c: Context, msg: String) {
            Handler(Looper.getMainLooper()).post { Toast.makeText(c, msg, Toast.LENGTH_SHORT).show() }
        }
    }
}

/** The widget's buttons. Not exported, so only this app's own widget can press them. */
class TapReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val which = when (i.action) {
            LightWidget.ACT_OFF -> "off"
            LightWidget.ACT_WARM -> "warm"
            LightWidget.ACT_WHITE -> "white"
            else -> return
        }
        val pending = goAsync()
        Thread {
            try {
                val t = Light.decide(Light.cached(c), which)
                Light.store(c, t)
                LightWidget.renderAll(c)
                Light.set(c, t)
            } catch (e: Exception) {
                LightWidget.toast(c, e.message ?: "Couldn't reach the bulb")
                try { Light.fetch(c) } catch (_: Exception) {}
            } finally {
                LightWidget.renderAll(c)
                pending.finish()
            }
        }.start()
    }
}
