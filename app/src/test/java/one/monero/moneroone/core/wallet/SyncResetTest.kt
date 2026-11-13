package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * DA2: Sync Settings wrote the new restore height on the wallet's row at the tap on Update. The reset
 * then waited for the wallet lock, and it was dropped when the user tapped another wallet meanwhile.
 * The first wallet showed the new date and block, and it never rescanned.
 */
class SyncResetTest {
    private val oldHeight = 3_200_000L
    private val oldDate = 1_710_000_000_000L
    private val newHeight = 3_400_000L
    private val newDate = 1_740_000_000_000L

    private fun wallet(id: String) = WalletInfo(
        id = id,
        name = id,
        restoreHeight = oldHeight,
        restoreDateMillis = oldDate,
        derivedWalletId = "cache-$id"
    )

    private fun storeOf(vararg wallets: WalletInfo) =
        WalletStore(FakeSharedPreferences()).apply { wallets.forEach(::addWallet) }

    private fun WalletStore.row(id: String) = wallets().first { it.id == id }

    /** The rows after [reset] got the wallet lock with [open] as the open wallet. */
    private fun WalletStore.afterReset(reset: SyncReset, open: WalletInfo?): WalletStore = apply {
        val target = reset.target(open) ?: return@apply
        updateWallet(reset.rowToScan(row(target.id)))
    }

    @Test fun `a dropped reset leaves the row's restore height as it was`() {
        val a = wallet("A")
        val b = wallet("B")
        // Update on A, then a tap on B before the reset got the lock.
        val reset = SyncReset("A", newHeight, newDate)
        assertNull(reset.target(open = b))
        val store = storeOf(a, b).afterReset(reset, open = b)
        assertEquals(a, store.row("A"))
        assertEquals(b, store.row("B"))
    }

    @Test fun `a reset with no open wallet resets nothing`() {
        val a = wallet("A")
        val reset = SyncReset("A", newHeight, newDate)
        assertNull(reset.target(open = null))
        assertEquals(a, storeOf(a).afterReset(reset, open = null).row("A"))
    }

    @Test fun `Update saves the height and the date on the wallet of the tap only`() {
        val a = wallet("A")
        val b = wallet("B")
        val store = storeOf(a, b).afterReset(SyncReset("A", newHeight, newDate), open = a)
        assertEquals(a.copy(restoreHeight = newHeight, restoreDateMillis = newDate), store.row("A"))
        assertEquals(b, store.row("B"))
    }

    @Test fun `A, B, A before the reset runs resets A with the new height`() {
        val a = wallet("A")
        val reset = SyncReset("A", newHeight, newDate)
        assertEquals(a, reset.target(open = a))
        assertEquals(newHeight, reset.rowToScan(a).restoreHeight)
    }

    @Test fun `Reset Sync Data keeps the wallet's own height and date`() {
        val a = wallet("A")
        val reset = SyncReset("A")
        assertEquals(a, reset.target(open = a))
        assertEquals(a, storeOf(a).afterReset(reset, open = a).row("A"))
    }

    @Test fun `a height with no date keeps the row's date`() {
        val row = SyncReset("A", newHeight).rowToScan(wallet("A"))
        assertEquals(newHeight, row.restoreHeight)
        assertEquals(oldDate, row.restoreDateMillis)
    }

    @Test fun `a reset never writes its height on another wallet's row`() {
        val b = wallet("B")
        assertEquals(b, SyncReset("A", newHeight, newDate).rowToScan(b))
    }
}
