package one.monero.moneroone.widget

import io.horizontalsystems.monerokit.model.TransactionInfo
import one.monero.moneroone.core.wallet.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Wallet widget holds of the active wallet. The widget has no wallet name, so the user reads its
 * numbers as the active wallet's: after a switch, an add or a delete it must hold nothing of the wallet
 * before (AR2). A row has no status, so a failed send must not be a row (AT3).
 */
class WalletWidgetDataTest {

    private val xmr = 1_000_000_000_000L
    private val prefs = FakeSharedPreferences()

    private fun tx(incoming: Boolean, amount: Long, timestamp: Long, failed: Boolean = false) =
        TransactionInfo(if (incoming) 0 else 1, false, failed, amount, 10, 50, "hash-$timestamp", timestamp, "", 0, 0, 12, 0, "", emptyList())

    /** The widget of wallet A: 5 XMR, two rows, synced; and what is not the wallet's. */
    private fun widgetOfWalletA() {
        prefs.edit()
            .putLong("balance", 5 * xmr)
            .putLong("unlocked_balance", 5 * xmr)
            .putLong("balance_updated_at", 1_000L)
            .putString("transactions", "in|${5 * xmr}|200;out|$xmr|100")
            .putString("sync_status", "synced")
            .putBoolean("wallet_widget_enabled", true)
            .putFloat("price", 321.5f)
            .apply()
    }

    @Test
    fun afterTheLastWalletIsDeletedTheWidgetHoldsNothingOfIt() {
        widgetOfWalletA()

        WidgetDataStore.showNoWallet(prefs)

        assertEquals(0L, prefs.getLong("balance", 0L))
        assertEquals(0L, prefs.getLong("unlocked_balance", 0L))
        assertEquals("", prefs.getString("transactions", ""))
        // As after Remove All: the widget's own defaults.
        assertFalse(prefs.contains("sync_status"))
        assertFalse(prefs.contains("balance_updated_at"))
        // The widget switch and the Price widget are not the wallet's.
        assertTrue(prefs.getBoolean("wallet_widget_enabled", false))
        assertEquals(321.5f, prefs.getFloat("price", 0f))
    }

    @Test
    fun aSwitchToAnEmptyWalletShowsNoBalanceAndNoRowsOfTheWalletBefore() {
        widgetOfWalletA()

        WidgetDataStore.showWallet(prefs, 0L, 0L, "connecting")

        assertEquals(0L, prefs.getLong("balance", -1L))
        assertEquals(0L, prefs.getLong("unlocked_balance", -1L))
        assertEquals("", prefs.getString("transactions", null))
        assertEquals("connecting", prefs.getString("sync_status", null))
        assertTrue(prefs.getBoolean("wallet_widget_enabled", false))
    }

    @Test
    fun aSwitchShowsTheSavedBalanceOfTheNewWalletAndNoRowsOfTheWalletBefore() {
        widgetOfWalletA()

        WidgetDataStore.showWallet(prefs, 3 * xmr, 2 * xmr, "connecting")

        assertEquals(3 * xmr, prefs.getLong("balance", -1L))
        assertEquals(2 * xmr, prefs.getLong("unlocked_balance", -1L))
        assertEquals("", prefs.getString("transactions", null))
    }

    @Test
    fun aSyncedWalletThatWasSpentToZeroReplacesTheSavedBalance() {
        WidgetDataStore.showWallet(prefs, 5 * xmr, 5 * xmr, "connecting")

        assertTrue(WidgetDataStore.saveBalanceIfChanged(prefs, 0L, 0L))

        assertEquals(0L, prefs.getLong("balance", -1L))
        assertEquals(0L, prefs.getLong("unlocked_balance", -1L))
        // The same balance again writes nothing (Synced reports often).
        assertFalse(WidgetDataStore.saveBalanceIfChanged(prefs, 0L, 0L))
        assertTrue(WidgetDataStore.saveBalanceIfChanged(prefs, 0L, xmr))
    }

    @Test
    fun aFailedSendIsNotARow() {
        val rows = WidgetDataStore.transactionRows(
            listOf(
                tx(incoming = true, amount = 5 * xmr, timestamp = 100),
                tx(incoming = false, amount = 2 * xmr, timestamp = 300, failed = true),
                tx(incoming = false, amount = xmr, timestamp = 200)
            )
        )

        assertEquals("out|$xmr|200;in|${5 * xmr}|100", rows)
    }

    @Test
    fun theRowsAreTheNewestFourThatDidNotFail() {
        val sends = (1L..6L).map { tx(incoming = false, amount = it, timestamp = it, failed = it == 6L) }

        assertEquals("out|5|5;out|4|4;out|3|3;out|2|2", WidgetDataStore.transactionRows(sends))
        assertEquals("", WidgetDataStore.transactionRows(listOf(tx(incoming = false, amount = 1, timestamp = 1, failed = true))))
    }
}
