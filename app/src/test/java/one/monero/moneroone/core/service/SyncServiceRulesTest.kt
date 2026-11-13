package one.monero.moneroone.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The background sync service: the stop before the dataSync limit and the pending starts. */
class SyncServiceRulesTest {

    private val hour = 60 * 60 * 1000L
    private val left = 1_000_000L

    @Test
    fun stopsOneMinuteBeforeTheSixHourLimit() {
        assertEquals(left + 6 * hour - 60_000L, SyncTimeLimit.stopAt(left))
    }

    @Test
    fun keepsRunningBeforeTheStopTime() {
        assertFalse(SyncTimeLimit.shouldStop(left + 5 * hour, left, appInForeground = false))
        assertFalse(SyncTimeLimit.shouldStop(SyncTimeLimit.stopAt(left) - 1, left, appInForeground = false))
    }

    @Test
    fun stopsAtTheStopTimeInTheBackground() {
        assertTrue(SyncTimeLimit.shouldStop(SyncTimeLimit.stopAt(left), left, appInForeground = false))
        assertTrue(SyncTimeLimit.shouldStop(left + 7 * hour, left, appInForeground = false))
    }

    @Test
    fun waitsWhileTheAppIsInTheForeground() {
        assertFalse(SyncTimeLimit.shouldStop(left + 7 * hour, left, appInForeground = true))
    }

    @Test
    fun aStartWithNoStopKeepsRunning() {
        val starts = PendingStarts()
        starts.sent()
        assertTrue(starts.any())
        assertFalse(starts.ran())
        assertFalse(starts.any())
    }

    @Test
    fun aStopWhileAStartIsPendingStopsAfterThatStart() {
        val starts = PendingStarts()
        starts.sent()
        starts.stopWhenStarted()
        assertTrue(starts.ran())
        assertFalse(starts.any())
    }

    @Test
    fun aStopWaitsForTheLastPendingStart() {
        val starts = PendingStarts()
        starts.sent()
        starts.sent()
        starts.stopWhenStarted()
        assertFalse(starts.ran())
        assertTrue(starts.ran())
    }

    @Test
    fun aNewStartCancelsAWaitingStop() {
        val starts = PendingStarts()
        starts.sent()
        starts.stopWhenStarted()
        starts.sent()
        assertFalse(starts.ran())
        assertFalse(starts.ran())
    }

    @Test
    fun aStopWithNoPendingStartDoesNotWait() {
        val starts = PendingStarts()
        starts.stopWhenStarted()
        starts.sent()
        assertFalse(starts.ran())
    }

    @Test
    fun moreRunsThanStartsDoNotGoNegative() {
        val starts = PendingStarts()
        assertFalse(starts.ran())
        assertFalse(starts.any())
        starts.sent()
        assertTrue(starts.any())
    }

    // AB3: the notification's wallet name and its sync state come from the same wallet.

    private fun wallet(id: String) = one.monero.moneroone.core.wallet.WalletInfo(id = id, name = id, derivedWalletId = "cache-$id")

    @Test
    fun aSwitchInFlightShowsNoNameOverTheStateOfTheWalletJustLeft() {
        // The store already holds B; the kit of A still runs and reports.
        assertNull(SyncNotificationWallet.named(wallet("B"), kitWalletId = "cache-A"))
    }

    @Test
    fun noKitShowsNoName() {
        // Between the stop of A's kit and the build of B's, the holder keeps A's last state.
        assertNull(SyncNotificationWallet.named(wallet("B"), kitWalletId = null))
        assertNull(SyncNotificationWallet.named(wallet("B").copy(derivedWalletId = null), kitWalletId = null))
    }

    @Test
    fun theRunningWalletIsNamed() {
        assertEquals("B", SyncNotificationWallet.named(wallet("B"), kitWalletId = "cache-B")?.name)
        assertNull(SyncNotificationWallet.named(null, kitWalletId = "cache-B"))
    }
}
