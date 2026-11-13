package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.Balance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * AB1: a funded wallet showed 0 XMR after the user left it while it waited for built-in Tor. The
 * switch saved the kit's start value 0 over the wallet's saved balance.
 */
class SavedBalanceTest {
    private val startValue = Balance(0, 0)
    private val funded = Balance(all = 2_500_000_000_000L, unlocked = 1_000_000_000_000L)

    /** A wallet row as the switch and the add save it: only a value replaces the saved balance. */
    private fun WalletInfo.leftWith(kitBalance: Balance, walletFileOpened: Boolean): WalletInfo =
        SavedBalance.of(kitBalance, walletFileOpened)
            ?.let { copy(cachedBalance = it.all, cachedUnlockedBalance = it.unlocked) }
            ?: this

    private fun wallet(id: String, balance: Balance?) = WalletInfo(
        id = id,
        name = id,
        emoji = "💰",
        source = WalletSource.BIP39,
        createdAt = 1L,
        restoreHeight = 0L,
        derivedWalletId = "cache-$id",
        cachedBalance = balance?.all,
        cachedUnlockedBalance = balance?.unlocked
    )

    @Test fun `a kit whose wallet file never opened has no balance to save`() =
        assertNull(SavedBalance.of(startValue, walletFileOpened = false))

    @Test fun `a kit whose wallet file opened saves its balance`() =
        assertEquals(funded, SavedBalance.of(funded, walletFileOpened = true))

    @Test fun `an open wallet that holds nothing saves 0`() =
        assertEquals(startValue, SavedBalance.of(startValue, walletFileOpened = true))

    @Test fun `a restart keeps the saved balance until the file is open again`() =
        assertNull(SavedBalance.of(funded, walletFileOpened = false))

    @Test fun `A keeps its balance through A, B, A while the kits wait for Tor`() {
        var a = wallet("A", funded)
        var b = wallet("B", Balance(7, 7))
        // Tap B: A's kit waits for built-in Tor, its file never opened.
        a = a.leftWith(startValue, walletFileOpened = false)
        assertEquals(funded.all, a.cachedBalance)
        assertEquals(funded.unlocked, a.cachedUnlockedBalance)
        // Tap A: B's kit waits too.
        b = b.leftWith(startValue, walletFileOpened = false)
        assertEquals(7L, b.cachedBalance)
        assertEquals(7L, b.cachedUnlockedBalance)
    }

    @Test fun `a wallet left after its file opened gets the file's balance`() {
        val spent = Balance(all = 1_000L, unlocked = 0L)
        val a = wallet("A", funded).leftWith(spent, walletFileOpened = true)
        assertEquals(1_000L, a.cachedBalance)
        assertEquals(0L, a.cachedUnlockedBalance)
    }
}
