package one.monero.moneroone.widget

import android.content.Context
import kotlinx.serialization.json.Json

object WidgetDataStore {

    private const val PREFS_NAME = "monero_widget_data"
    private const val KEY_PRICE = "price"
    private const val KEY_CHANGE_24H = "change_24h"
    private const val KEY_CURRENCY_CODE = "currency_code"
    private const val KEY_CURRENCY_SYMBOL = "currency_symbol"
    private const val KEY_BALANCE = "balance"
    private const val KEY_UNLOCKED_BALANCE = "unlocked_balance"
    private const val KEY_TRANSACTIONS = "transactions"
    private const val KEY_WALLET_WIDGET_ENABLED = "wallet_widget_enabled"
    private const val KEY_PRICE_UPDATED_AT = "price_updated_at"

    fun savePrice(context: Context, price: Double, change24h: Double?, currencyCode: String, currencySymbol: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_PRICE, price.toFloat())
            .putFloat(KEY_CHANGE_24H, (change24h ?: 0.0).toFloat())
            .putString(KEY_CURRENCY_CODE, currencyCode)
            .putString(KEY_CURRENCY_SYMBOL, currencySymbol)
            .putLong(KEY_PRICE_UPDATED_AT, System.currentTimeMillis())
            .apply()
    }

    fun getPriceUpdatedAt(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_PRICE_UPDATED_AT, 0L)

    fun getPrice(context: Context): Float =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_PRICE, 0f)

    fun getChange24h(context: Context): Float =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_CHANGE_24H, 0f)

    fun getCurrencySymbol(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CURRENCY_SYMBOL, "$") ?: "$"

    /** The saved price's currency code ("usd"); null before the first price. */
    fun getCurrencyCode(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CURRENCY_CODE, null)

    // Balance data
    private const val KEY_BALANCE_UPDATED_AT = "balance_updated_at"
    private const val KEY_SYNC_STATUS = "sync_status"

    fun saveBalance(context: Context, balance: Long, unlockedBalance: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_BALANCE, balance)
            .putLong(KEY_UNLOCKED_BALANCE, unlockedBalance)
            .putLong(KEY_BALANCE_UPDATED_AT, System.currentTimeMillis())
            .apply()
    }

    fun getBalance(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_BALANCE, 0L)

    fun getUnlockedBalance(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_UNLOCKED_BALANCE, 0L)

    fun getBalanceUpdatedAt(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_BALANCE_UPDATED_AT, 0L)

    fun saveSyncStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SYNC_STATUS, status)
            .apply()
    }

    fun getSyncStatus(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SYNC_STATUS, "synced") ?: "synced"

    // Transaction data (stored as simple pipe-delimited string)
    // Format: "direction|amount|timestamp;direction|amount|timestamp;..."
    fun saveTransactions(context: Context, transactions: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRANSACTIONS, transactions)
            .putLong(KEY_BALANCE_UPDATED_AT, System.currentTimeMillis())
            .apply()
    }

    fun getTransactions(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TRANSACTIONS, "") ?: ""

    // Price widget charts: every range's samples, in their own prefs file so the frequent
    // balance writes do not carry them (iOS widgetPriceCharts.json).
    private const val CHARTS_PREFS_NAME = "monero_widget_charts"
    private const val KEY_CHARTS = "charts"
    private const val KEY_PRICE_RANGE = "price_range"
    private const val KEY_HIDES_AMOUNTS = "hides_amounts"
    // The 24h half-hour sparkline and its high/low, from before the range charts; removed on the next save.
    private val LEGACY_CHART_KEYS = listOf("sparkline", "sparkline_end", "sparkline_currency", "high_24h", "low_24h", "chart_points")
    private val chartsJson = Json { ignoreUnknownKeys = true }
    private val chartsLock = Any()

    /** Saves [charts]; a saved range that [charts] lacks stays (see [WidgetPriceCharts.keepingRanges]). */
    fun savePriceCharts(context: Context, charts: WidgetPriceCharts) {
        synchronized(chartsLock) {
            val merged = charts.keepingRanges(loadPriceCharts(context))
            context.getSharedPreferences(CHARTS_PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_CHARTS, chartsJson.encodeToString(WidgetPriceCharts.serializer(), merged))
                .commit()
            val legacy = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (LEGACY_CHART_KEYS.any(legacy::contains)) {
                legacy.edit().apply { LEGACY_CHART_KEYS.forEach(::remove) }.apply()
            }
        }
    }

    fun loadPriceCharts(context: Context): WidgetPriceCharts? {
        val text = context.getSharedPreferences(CHARTS_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CHARTS, null) ?: return null
        return runCatching { chartsJson.decodeFromString(WidgetPriceCharts.serializer(), text) }.getOrNull()
    }

    /** The range every Price widget charts ("1D", "7D", "1M", "1Y"). "1D" until a range is tapped. */
    fun getPriceRange(context: Context): String {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_PRICE_RANGE, null)
        return saved?.takeIf { it in WidgetPriceCharts.RANGES } ?: "1D"
    }

    fun setPriceRange(context: Context, range: String) {
        if (range !in WidgetPriceCharts.RANGES) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_PRICE_RANGE, range)
            .commit()
    }

    /** The eye on the Wallet widget: the amounts show as dots. */
    fun hidesAmounts(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_HIDES_AMOUNTS, false)

    fun setHidesAmounts(context: Context, hides: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HIDES_AMOUNTS, hides)
            .commit()
    }

    // Wallet widget enable/disable
    fun setWalletWidgetEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WALLET_WIDGET_ENABLED, enabled)
            .apply()
    }

    fun isWalletWidgetEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WALLET_WIDGET_ENABLED, false)
}
