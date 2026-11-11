package one.monero.moneroone.ui.screens.send

import one.monero.moneroone.ui.screens.send.SendBlockedReason.Companion.Lock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Continue on the Send amount stays gray when the amount is more than Available. One line
 * under the amount says why: more than the wallet has, or funds that are still locked (and
 * when they unlock, when known). iOS SendBlockedReasonTests.
 */
class SendBlockedReasonTest {

    private fun xmr(value: String?): Long =
        value?.toBigDecimalOrNull()?.movePointRight(12)?.toLong() ?: 0L

    private fun reason(amount: String?, unlocked: String, balance: String, minutes: Int? = null) =
        SendBlockedReason.of(xmr(amount), xmr(unlocked), xmr(balance), minutes)

    private fun confirmed(confirmations: Long, height: Long) = Lock(confirmations, height, isPending = false, isFailed = false)

    @Test fun noLineWhileTheAmountCanGo() {
        assertNull(reason(null, "2", "3"))
        assertNull(reason("", "2", "3"))
        assertNull(reason("0", "2", "3"))
        assertNull(reason("1.5", "2", "3"))
        assertNull("All of Available can go", reason("2", "2", "3"))
        assertNull(reason("0", "0", "0"))
    }

    @Test fun amountAboveTheBalance() {
        assertEquals(SendBlockedReason.AboveAvailable, reason("3.01", "2", "3"))
        assertEquals(SendBlockedReason.AboveAvailable, reason("1", "0", "0"))
        assertEquals("Nothing is locked", SendBlockedReason.AboveAvailable, reason("2.5", "2", "2"))
    }

    @Test fun amountThatWaitsOnLockedFunds() {
        assertEquals(SendBlockedReason.Locked(null), reason("2.5", "2", "3"))
        assertEquals(SendBlockedReason.Locked(14), reason("3", "2", "3", minutes = 14))
        assertEquals("All funds locked", SendBlockedReason.Locked(20), reason("0.5", "0", "1", minutes = 20))
    }

    /** A hardware wallet's balance can read lower than Available for a moment. */
    @Test fun balanceBelowAvailableCountsAsAvailable() {
        assertEquals(SendBlockedReason.AboveAvailable, reason("2.5", "2", "1"))
    }

    @Test fun unlockMinutesFromTheLastLockedTransaction() {
        val locks = listOf(confirmed(500, 500), confirmed(7, 993), confirmed(3, 997))
        assertEquals("7 blocks at about 2 minutes", 14, SendBlockedReason.unlockMinutesOf(locks, 1_000))
    }

    @Test fun unlockMinutesCountsNewBlocks() {
        // The kit reported 3 confirmations; the daemon is 5 blocks further.
        assertEquals(10, SendBlockedReason.unlockMinutesOf(listOf(confirmed(3, 995)), 1_000))
        // No daemon height yet: the kit's count stands.
        assertEquals(14, SendBlockedReason.unlockMinutesOf(listOf(confirmed(3, 995)), null))
    }

    @Test fun pendingTransactionUnlocksInAbout20Minutes() {
        val pool = Lock(confirmations = 0, blockHeight = 0, isPending = true, isFailed = false)
        assertEquals(20, SendBlockedReason.unlockMinutesOf(listOf(pool), 1_000))
    }

    @Test fun noMinutesWithoutALockedTransaction() {
        assertNull(SendBlockedReason.unlockMinutesOf(emptyList(), 1_000))
        assertNull(SendBlockedReason.unlockMinutesOf(listOf(confirmed(10, 990)), 1_000))
        val failed = Lock(confirmations = 0, blockHeight = 0, isPending = false, isFailed = true)
        assertNull(SendBlockedReason.unlockMinutesOf(listOf(failed), 1_000))
    }
}
