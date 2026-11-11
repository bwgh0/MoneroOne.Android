package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.MoneroAddress

/**
 * The address check of every Send entry (typed, pasted, QR, monero: link, payment link, OpenAlias,
 * contacts, Transfer). wallet2 accepts burn addresses (the all-zero key, the "abbey" key and the other
 * small-order keys): money sent there is lost. So they are refused here before wallet2 is asked, and the
 * kit refuses them again in validateAddress, prepareSend and send.
 */
object SendAddressCheck {

    /**
     * True when Send may pay [address]: a mainnet address of 95 or 106 characters ('4' or '8') with no
     * burn key, that [wallet2Accepts] passes.
     */
    fun isSendable(address: String, wallet2Accepts: (String) -> Boolean): Boolean {
        if (address.length != 95 && address.length != 106) return false
        if (!address.startsWith("4") && !address.startsWith("8")) return false
        if (SeedValidation.hasNullKeyRun(address) || !MoneroAddress.hasSpendableKeys(address)) return false
        return wallet2Accepts(address)
    }
}
