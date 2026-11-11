package one.monero.moneroone.ui.screens.send

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.horizontalsystems.hdwalletkit.Mnemonic
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.model.WalletManager
import io.horizontalsystems.monerokit.toElectrum
import io.horizontalsystems.monerokit.util.Helper
import one.monero.moneroone.core.contacts.Contacts
import one.monero.moneroone.core.openalias.AddressCheck
import one.monero.moneroone.core.wallet.TransferDestination
import one.monero.moneroone.core.wallet.WalletInfo
import one.monero.moneroone.paymentlinks.ClaimDestinations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Must not break (B1, AUDIT-FIXES.md): with the burn-address guard in, every Send entry still takes a real
 * address and keeps it exactly as given: the primary address, a subaddress and an integrated address that
 * wallet2 itself makes for a new wallet. On a device, so wallet2's own check runs too.
 */
@RunWith(AndroidJUnit4::class)
class SendDestinationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val walletId = "send-dest-${UUID.randomUUID()}"

    @After
    fun tearDown() {
        MoneroKit.deleteWallet(context, walletId)
    }

    private fun realAddresses(): Map<String, String> {
        val seed = Seed.Bip39(Mnemonic().generate(Mnemonic.EntropyStrength.VeryHigh), "").toElectrum()
        val wallet = WalletManager.getInstance().recoveryWallet(
            Helper.getWalletFile(context, walletId), "", seed.mnemonic.joinToString(" "), seed.passphrase,
            MoneroKit.restoreHeightForNewWallet()
        )
        try {
            assertTrue(wallet.status.errorString, wallet.status.isOk)
            return linkedMapOf(
                "primary" to wallet.address,
                "subaddress 1" to wallet.getSubaddress(0, 1),
                "subaddress 7" to wallet.getSubaddress(0, 7),
                "integrated" to wallet.getIntegratedAddress("0123456789abcdef")
            )
        } finally {
            wallet.close()
        }
    }

    @Test
    fun everySendEntryKeepsARealAddressAsGiven() {
        val addresses = realAddresses()
        assertEquals(106, addresses.getValue("integrated").length)
        for ((label, address) in addresses) {
            assertTrue("typed or pasted: $label", isValidMoneroAddress(address))
            assertEquals("QR: $label", address, parseMoneroUri("monero:$address?tx_amount=1.5")?.address)
            assertEquals("QR, plain: $label", address, parseMoneroUri(address)?.address)
            val link = readMoneroUri("monero:$address?tx_amount=1.5")
            assertEquals("link: $label", address, (link as? PaymentRequestResult.Valid)?.data?.address)
            assertEquals("OpenAlias: $label", AddressCheck.VALID, openAliasAddressCheck(address))
            assertNotNull("contacts: $label", Contacts.kindOf(address, ::isValidMoneroAddress))
        }
        val primary = addresses.getValue("primary")
        val wallet = WalletInfo(id = "w", name = "Wallet", cachedPrimaryAddress = primary)
        assertEquals(
            TransferDestination.Ready(primary),
            TransferDestination.of(wallet, needsRestore = false) { isValidMoneroAddress(it) }
        )
        assertTrue("claim", ClaimDestinations.isSavedMainAddress(primary))
    }
}
