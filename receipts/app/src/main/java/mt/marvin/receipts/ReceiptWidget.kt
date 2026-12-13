package mt.marvin.receipts

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/** 1x1 round widget: tap to scan. A small number shows how many batches are still waiting to send. */
class ReceiptWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) = refresh(c)

    companion object {
        fun refresh(c: Context) {
            val mgr = AppWidgetManager.getInstance(c)
            val ids = mgr.getAppWidgetIds(ComponentName(c, ReceiptWidget::class.java))
            if (ids.isEmpty()) return
            val v = RemoteViews(c.packageName, R.layout.widget)
            val open = Intent(c, ReviewActivity::class.java).setAction(ReviewActivity.ACTION_SCAN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            v.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            val waiting = Outbox.pending(c).size
            v.setViewVisibility(R.id.badge, if (waiting > 0) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.badge, "$waiting")
            mgr.updateAppWidget(ids, v)
        }
    }
}
