package one.monero.moneroone.core.alert

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import one.monero.moneroone.MainActivity
import one.monero.moneroone.R
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.data.model.AlertCondition
import one.monero.moneroone.data.model.Currency
import one.monero.moneroone.core.network.TorNetwork
import one.monero.moneroone.data.repository.PriceRepository
import timber.log.Timber
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class PriceAlertWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val WORK_NAME = "price_alert_check"
        // v2: hidden from the lock screen. Channel settings cannot be changed
        // after creation, so the id is versioned instead.
        const val CHANNEL_ID = "price_alerts_v2"

        fun schedule(context: Context) {
            // Flex window plus a random phase so checks don't hit monero.one
            // on an exact 15-minute clock an observer could fingerprint.
            val request = PeriodicWorkRequestBuilder<PriceAlertWorker>(
                15, TimeUnit.MINUTES,
                5, TimeUnit.MINUTES
            )
                .setInitialDelay(Random.nextLong(TimeUnit.MINUTES.toMillis(5)), TimeUnit.MILLISECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
            Timber.d("Price alert worker scheduled")
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            Timber.d("Price alert worker cancelled")
        }
    }

    override suspend fun doWork(): Result {
        // No fetch until a wallet exists. Avoids leaking IP to monero.one
        // before the user has generated/restored a key.
        val prefs = context.getSharedPreferences("monero_wallet", Context.MODE_PRIVATE)
        if (prefs.getString("wallet_id", null) == null) {
            return Result.success()
        }

        val manager = PriceAlertManager(context)

        if (!manager.hasEnabledAlerts()) {
            Timber.d("No enabled alerts, skipping check")
            return Result.success()
        }

        // WorkManager can start this before Application.onCreate loads the Tor setting.
        TorNetwork.initialize(context)
        // Built-in Tor starts with the process: this run waits for it, or is skipped, never sent without it.
        if (!TorNetwork.awaitRoute(TorNetwork.BACKGROUND_WAIT_MS)) {
            Timber.d("Built-in Tor is not ready: skipping this run")
            return Result.success()
        }
        val priceRepository = PriceRepository()
        val pricesResult = priceRepository.fetchAllPrices()

        pricesResult.onSuccess { prices ->
            val triggered = manager.checkAlerts(prices)
            triggered.forEach { alert ->
                sendNotification(alert, prices)
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to fetch prices for alert check")
        }

        return Result.success()
    }

    private fun sendNotification(alert: one.monero.moneroone.data.model.PriceAlert, prices: Map<Currency, Double>) {
        val currency = Currency.entries.find { it.code == alert.currencyCode } ?: return
        val currentPrice = prices[currency] ?: return

        val format = NumberFormat.getCurrencyInstance(Locale.getDefault())
        try {
            format.currency = java.util.Currency.getInstance(currency.code.uppercase())
        } catch (_: Exception) {}
        val target = format.format(alert.targetPrice)
        val now = format.format(currentPrice)
        // iOS PriceAlertNotificationManager text, in the app's language.
        val body = when (alert.condition) {
            AlertCondition.ABOVE -> tr("Monero is now above %s (currently %s)", target, now)
            AlertCondition.BELOW -> tr("Monero is now below %s (currently %s)", target, now)
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context, alert.id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.monero_orange))
            .setContentTitle(tr("XMR Price Alert"))
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        val nm = context.getSystemService(NotificationManager::class.java)
        nm.notify(alert.id.hashCode(), notification)
    }
}
