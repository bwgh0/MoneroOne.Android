package one.monero.moneroone.ui.screens.settings

import one.monero.moneroone.core.locale.localizedStrings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every text of the Tor section is translated, and the proxy-only wording is gone. */
class TorSectionTextTest {
    @Test fun torSectionTextsAreTranslated() {
        listOf(
            "Tor", "Use Tor", "Wallet sync, prices and name lookups go through Tor.",
            "Built-in", "Custom proxy", "Connecting to Tor… %s%%", "Connected to Tor",
            "Tor could not connect. No node will connect until it does.",
            "Monero One runs Tor itself.",
            "Start Orbot or another Tor proxy before you choose Custom proxy.",
        ).forEach { assertTrue(it, it in localizedStrings) }
    }

    @Test fun oldProxyWordingIsRemoved() {
        listOf(
            "Tor Proxy", "Use Tor Proxy", "Route traffic through SOCKS5 proxy",
            "Monero One does not include Tor. Start Orbot or another Tor proxy before turning this on.",
            "Monero One runs Tor itself. All app traffic goes through it.",
            "Monero One runs Tor itself. Wallet sync, prices and name lookups go through it.",
        ).forEach { assertFalse(it, it in localizedStrings) }
    }
}
