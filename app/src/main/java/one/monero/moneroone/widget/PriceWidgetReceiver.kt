package one.monero.moneroone.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent

class PriceWidgetReceiver : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == PriceWidget.ACTION_SELECT_RANGE) {
            intent.getStringExtra(PriceWidget.EXTRA_RANGE)?.let { PriceWidget.selectRange(context, it) }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        PriceWidget().onUpdate(context, appWidgetManager, appWidgetIds)
    }

    override fun onEnabled(context: Context) {
        PriceWidget().onEnabled(context)
    }

    override fun onDisabled(context: Context) {
        PriceWidget().onDisabled(context)
    }
}
