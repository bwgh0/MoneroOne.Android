package one.monero.moneroone.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import one.monero.moneroone.data.model.Currency
import one.monero.moneroone.data.model.PriceDataPoint
import one.monero.moneroone.core.network.TorNetwork
import one.monero.moneroone.data.repository.PriceRepository
import one.monero.moneroone.core.wallet.WalletStore
import timber.log.Timber
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class PriceUpdateWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val WORK_NAME = "price_widget_update"

        fun schedule(context: Context) {
            // Flex window plus a random phase so fetches don't hit monero.one
            // on an exact 30-minute clock an observer could fingerprint.
            val request = PeriodicWorkRequestBuilder<PriceUpdateWorker>(
                30, TimeUnit.MINUTES,
                10, TimeUnit.MINUTES
            )
                .setInitialDelay(Random.nextLong(TimeUnit.MINUTES.toMillis(10)), TimeUnit.MILLISECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
            Timber.d("Price widget worker scheduled")
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            Timber.d("Price widget worker cancelled")
        }
    }

    override suspend fun doWork(): Result {
        val prefs = context.getSharedPreferences("monero_wallet", Context.MODE_PRIVATE)
        // No fetch until a wallet exists. Avoids leaking IP to monero.one
        // before the user has generated/restored a key.
        if (!WalletStore.hasAnyWallet(context)) {
            return Result.success()
        }

        val currencyCode = prefs.getString("selected_currency", Currency.USD.code) ?: Currency.USD.code
        val currency = Currency.entries.find { it.code == currencyCode } ?: Currency.USD

        // WorkManager can start this before Application.onCreate loads the Tor setting.
        TorNetwork.initialize(context)
        // Built-in Tor starts with the process: this run waits for it, or is skipped, never sent without it.
        if (!TorNetwork.awaitRoute(TorNetwork.BACKGROUND_WAIT_MS)) {
            Timber.d("Built-in Tor is not ready: skipping this run")
            return Result.success()
        }
        val priceRepository = PriceRepository()
        val result = priceRepository.fetchCurrentPrice(currency).getOrElse { e ->
            Timber.e(e, "Failed to fetch price for widget update")
            return Result.success()
        }
        WidgetDataStore.savePrice(context, result.price, result.change24h, currency.code, currency.symbol)
        // The samples of the range the Price widget shows, saved with the price (iOS background
        // price check). The other saved ranges stay.
        val range = WidgetPriceCharts.timeRange(WidgetDataStore.getPriceRange(context))
        if (range != null && result.usdToSelectedRate > 0) {
            priceRepository.fetchChartData(range).onSuccess { samples ->
                val tip = PriceDataPoint(result.lastUpdated, result.price / result.usdToSelectedRate)
                WidgetDataStore.savePriceCharts(
                    context,
                    WidgetPriceCharts.of(mapOf(range to samples), tip, result.usdToSelectedRate, currency.code)
                )
            }.onFailure { e ->
                Timber.w(e, "Failed to fetch the ${range.apiRange} chart for the widget")
            }
        }
        PriceWidget.updateAll(context)

        return Result.success()
    }
}
