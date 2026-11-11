package one.monero.moneroone.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent

class WalletWidgetReceiver : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WalletWidget.ACTION_TOGGLE_AMOUNTS) {
            WalletWidget.toggleAmounts(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WalletWidget().onUpdate(context, appWidgetManager, appWidgetIds)
    }
}
