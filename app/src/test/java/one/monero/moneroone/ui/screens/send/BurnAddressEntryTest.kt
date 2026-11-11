package one.monero.moneroone.ui.screens.send

import io.horizontalsystems.monerokit.MoneroAddress
import one.monero.moneroone.core.contacts.Contacts
import one.monero.moneroone.core.openalias.AddressCheck
import one.monero.moneroone.core.wallet.MoneroAddressReference
import one.monero.moneroone.core.wallet.SendAddressCheck
import one.monero.moneroone.core.wallet.TransferDestination
import one.monero.moneroone.core.wallet.WalletInfo
import one.monero.moneroone.paymentlinks.ClaimDestinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1 (AUDIT-FIXES.md): no Send entry lets a burn address through, even with a wallet2 that would accept it
 * (0.18.5.x refuses them; a later one may not). Each entry here is where the flow stops: an address that
 * fails it never reaches Review, so no transfer is built. The kit refuses it again on its own
 * (MoneroAddressTest, BurnAddressTest on a device).
 *
 * These run on the JVM: a burn address is refused before the native wallet2 check is asked.
 */
class BurnAddressEntryTest {

    /** A wallet2 that accepts every address: the worst case. */
    private val acceptsAll: (String) -> Boolean = { true }

    private val velvet = "42ey1afDFnn4886T7196doS9GPMzexD9gXpsZJDwVjeRVdFCSoHnv7KPbBeGpzJBzHRCAs9UxqeoyFQMYbqSWYTfJJQAWDm"
    private val realSpend = MoneroAddress.decode(velvet)!!.spendKey
    private val realView = MoneroAddress.decode(velvet)!!.viewKey
    private val zero = ByteArray(32)
    private val identity = ByteArray(32).also { it[0] = 1 }
    private val order8 = hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05")

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun address(tag: Int, spend: ByteArray, view: ByteArray): String {
        var data = byteArrayOf(tag.toByte()) + spend + view
        if (tag == 19 || tag == 54 || tag == 25) data += ByteArray(8) { 0x5A }
        return MoneroAddressReference.base58(data + MoneroAddressReference.keccak256(data).copyOf(4))
    }

    private val canonicalBurn = "41d7FXjswpK1111111111111111111111111111111111111111111111111111111111111111111111111111112KhNi4"
    private val abbey = "41fJjQDhryD11111111111111111111111111111111112N1GuTZeagfRbbKcALdcZev4QXGGuoLh2x36LhaxLSxCc2YDhi"

    /** Mainnet standard (18), integrated (19) and subaddress (42) burn forms, plus testnet and stagenet ones. */
    private val burns: Map<String, String> by lazy {
        val out = linkedMapOf("canonical burn" to canonicalBurn, "abbey" to abbey)
        for (tag in listOf(18, 19, 42, 53, 54, 63, 24, 25, 36)) {
            out["tag $tag zero keys"] = address(tag, zero, zero)
            out["tag $tag zero spend"] = address(tag, zero, realView)
            out["tag $tag zero view"] = address(tag, realSpend, zero)
            out["tag $tag identity spend"] = address(tag, identity, realView)
            out["tag $tag order-8 view"] = address(tag, realSpend, order8)
        }
        out
    }

    private val mainnetBurns get() = burns.filterKeys { !it.startsWith("tag") || it.startsWith("tag 18 ") || it.startsWith("tag 19 ") || it.startsWith("tag 42 ") }

    @Test
    fun `the built burn address is the canonical one`() {
        assertEquals(canonicalBurn, address(18, zero, zero))
    }

    @Test
    fun `the send check refuses every burn form even when wallet2 accepts it`() {
        for ((label, burn) in burns) {
            assertFalse(label, SendAddressCheck.isSendable(burn, acceptsAll))
        }
    }

    /** Must not break: real addresses in each mainnet form still pass, and wallet2 still has the last word. */
    @Test
    fun `real addresses still pass and wallet2 still decides`() {
        for (real in listOf(velvet, address(19, realSpend, realView), address(42, realSpend, realView))) {
            assertTrue(real, SendAddressCheck.isSendable(real, acceptsAll))
            assertFalse(real, SendAddressCheck.isSendable(real) { false })
        }
        assertEquals(velvet, address(18, realSpend, realView))
        // The send check passes the exact text it was given to wallet2.
        var asked: String? = null
        SendAddressCheck.isSendable(velvet) { asked = it; true }
        assertEquals(velvet, asked)
    }

    @Test
    fun `typed, pasted and prefilled addresses refuse a burn address`() {
        // SendScreen's Continue, the field's row, the deep-link prefill and the own-wallet card all use this.
        for ((label, burn) in mainnetBurns) assertFalse(label, isValidMoneroAddress(burn))
    }

    @Test
    fun `QR codes and monero links refuse a burn address`() {
        for ((label, burn) in mainnetBurns) {
            assertNull(label, parseMoneroUri("monero:$burn?tx_amount=1"))
            assertNull(label, parseMoneroUri(burn))
            // A link tapped from another app, also while Send is open (NavGraph reads it this way).
            assertEquals(label, PaymentRequestResult.Invalid(PaymentRequestError.INVALID_ADDRESS), readMoneroUri("monero:$burn?tx_amount=1"))
            assertNull(label, parsePaymentRequest("monero:$burn", ::isValidMoneroAddress))
        }
    }

    @Test
    fun `an OpenAlias record with a burn address is invalid`() {
        for ((label, burn) in mainnetBurns) assertEquals(label, AddressCheck.INVALID, openAliasAddressCheck(burn))
    }

    @Test
    fun `the address book refuses a burn address`() {
        for ((label, burn) in mainnetBurns) assertNull(label, Contacts.kindOf(burn, ::isValidMoneroAddress))
    }

    @Test
    fun `Transfer never sends to a burn address saved on a wallet`() {
        for ((label, burn) in mainnetBurns) {
            val wallet = WalletInfo(id = "w", name = "Wallet", cachedPrimaryAddress = burn)
            assertEquals(label, TransferDestination.NeedsOpen, TransferDestination.of(wallet, needsRestore = false) { isValidMoneroAddress(it) })
        }
    }

    @Test
    fun `a payment link claim never sweeps to a burn address`() {
        for ((label, burn) in mainnetBurns) assertFalse(label, ClaimDestinations.isSavedMainAddress(burn))
    }
}
