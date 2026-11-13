package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DA6: Remove All and a wallet delete left the removed wallet's last balance and its recent incoming
 * transaction IDs in the Money arrives preferences (a plain file).
 */
class MoneyArrivesStoreTest {
    private val prefs = FakeSharedPreferences()
    private val store = MoneyArrivesStore(prefs)
    private val balance = 2_500_000_000_000L

    private fun baselineOf(id: String) = ArrivalBaseline(3_400_000L, listOf("tx1-$id", "tx2-$id"))

    /** Everything the app saves for one wallet. */
    private fun fill(id: String) {
        store.save(id, baselineOf(id), firstPaymentShown = true)
        store.saveBalance(id, balance)
        store.markCreatedInApp(id)
    }

    @Test fun `a filled wallet has a value under each of its keys`() {
        fill("A")
        assertEquals(setOf("height_A", "recent_A", "first_shown_A", "balance_A", "created_A"), prefs.all.keys)
    }

    @Test fun `a deleted wallet leaves no value, and the other wallet keeps its own`() {
        fill("A")
        fill("B")
        store.forget("A")
        assertTrue(prefs.all.keys.none { it.endsWith("_A") })
        assertNull(store.baseline("A"))
        assertNull(store.lastBalance("A"))
        assertFalse(store.createdInApp("A"))
        assertFalse(store.firstPaymentShown("A"))
        assertEquals(baselineOf("B"), store.baseline("B"))
        assertEquals(balance, store.lastBalance("B"))
        assertTrue(store.createdInApp("B"))
        assertTrue(store.firstPaymentShown("B"))
    }

    @Test fun `Remove All leaves no balance and no transaction ID`() {
        fill("A")
        fill("B")
        // A wallet that an older build deleted: that build kept its values.
        fill("deleted-in-1.1.0")
        store.wipe()
        assertTrue(prefs.all.isEmpty())
        assertNull(store.baseline("A"))
        assertNull(store.lastBalance("B"))
    }
}
