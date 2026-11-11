package one.monero.moneroone.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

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

    /** A resize: the name shows or hides with the new width (WalletWidget.showsName). */
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) {
        WalletWidget().onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))
    }
}
