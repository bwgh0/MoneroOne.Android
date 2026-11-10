package one.monero.moneroone.core.wallet

import one.monero.moneroone.core.network.isOnionNode
import org.junit.Assert.*
import org.junit.Test

/** As on iOS, only the user's own choice selects an onion node. */
class DefaultNodesTest {
    private val onion = DefaultNodes.TOR.first().uri
    private val cake = "xmr-node.cakewallet.com:18081"
    private val seth = "node.sethforprivacy.com:18089"

    @Test fun autoSelectSkipsAFasterOnionNode() {
        assertEquals(seth, DefaultNodes.fastest(mapOf(onion to 5L, cake to 90L, seth to 40L)))
    }
    @Test fun autoSelectSkipsNodesThatDidNotAnswer() {
        assertEquals(cake, DefaultNodes.fastest(mapOf(seth to -1L, cake to 90L)))
    }
    @Test fun autoSelectPicksNothingWhenOnlyOnionNodesAnswer() {
        assertNull(DefaultNodes.fastest(DefaultNodes.TOR.associate { it.uri to 5L } + (cake to -1L)))
    }
    @Test fun failoverWalksOnlyClearnetDefaults() {
        assertTrue(DefaultNodes.URIS.isNotEmpty())
        assertTrue(DefaultNodes.URIS.none(::isOnionNode))
    }
    @Test fun turningTorOffUnderAnOnionNodeMovesToTheFirstDefault() {
        assertEquals("node.monero.one:443", DefaultNodes.TOR_OFF_FALLBACK)
        assertFalse(isOnionNode(DefaultNodes.TOR_OFF_FALLBACK))
    }
    @Test fun firstRunPicksMoneroOneOverTls() {
        val pick = DefaultNodes.initial(FakeSharedPreferences())
        assertEquals("node.monero.one:443", pick)
        assertTrue(DefaultNodes.isTls(pick))
    }
    @Test fun firstRunPickIsKeptOnLaterLaunches() {
        val prefs = FakeSharedPreferences()
        val first = DefaultNodes.initial(prefs)
        repeat(20) { assertEquals(first, DefaultNodes.initial(prefs)) }
    }
    @Test fun anInstallThatDrewAnotherDefaultKeepsIt() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("initial_node", cake).apply()
        assertEquals(cake, DefaultNodes.initial(prefs))
    }
    @Test fun everyClearnetDefaultIsTlsOnItsOwnPort() {
        DefaultNodes.ALL.forEach { assertTrue(it.uri, it.tls && DefaultNodes.isTls(it.uri)) }
        assertEquals("node.monero.one:443", DefaultNodes.ALL.first().uri)
    }
    @Test fun failoverAndAutoSelectCandidatesAreAllTls() {
        assertTrue(DefaultNodes.URIS.all { DefaultNodes.isTls(it) })
    }
    @Test fun aCustomNodeIsTlsOnlyWhenMarkedOrOnPort443() {
        val custom = "node.example.com:18089"
        assertFalse(DefaultNodes.isTls(custom))
        assertTrue(DefaultNodes.isTls(custom, setOf(custom)))
        assertTrue(DefaultNodes.isTls("node.example.com:443"))
        assertFalse(DefaultNodes.isTls("node.example.com:18081", setOf(custom)))
    }
    @Test fun onionDefaultsAreNotTlsMarked() {
        // Tor encrypts the path; their probe stays plain HTTP as before.
        assertTrue(DefaultNodes.TOR.none { DefaultNodes.isTls(it.uri) })
    }
    // The verified-TLS rule, as iOS's requiresVerifiedTLS: https *.node.monero.one only.
    @Test fun theMoneroOneDefaultRequiresVerifiedTls() {
        assertTrue(DefaultNodes.requiresVerifiedTls("node.monero.one:443"))
    }
    @Test fun otherDefaultsKeepAutodetect() {
        // HashVault and Seth serve monerod's self-signed certificate; Cake keeps today's behavior too.
        for (node in DefaultNodes.ALL.drop(1)) assertFalse(node.uri, DefaultNodes.requiresVerifiedTls(node.uri))
    }
    @Test fun onionNodesKeepAutodetect() {
        assertTrue(DefaultNodes.TOR.none { DefaultNodes.requiresVerifiedTls(it.uri) })
    }
    @Test fun aSubdomainEnteredAsHttpsRequiresVerifiedTls() {
        val marks = setOf("us.node.monero.one:18089", "EU.Node.Monero.One:18089")
        assertTrue(DefaultNodes.requiresVerifiedTls("us.node.monero.one:18089", marks))
        assertTrue(DefaultNodes.requiresVerifiedTls("EU.Node.Monero.One:18089", marks))
        assertTrue(DefaultNodes.requiresVerifiedTls("eu.node.monero.one:443"))
    }
    @Test fun aSubdomainEnteredAsHttpKeepsAutodetect() {
        // iOS: an http:// URL never requires verification.
        assertFalse(DefaultNodes.requiresVerifiedTls("us.node.monero.one:18089"))
        assertFalse(DefaultNodes.requiresVerifiedTls("node.monero.one:18081"))
    }
    @Test fun lookalikeHostsKeepAutodetect() {
        val marks = setOf("evilnode.monero.one:18089", "node.monero.one.example.com:18089", "xnode.monero.one:18089")
        for (uri in marks) assertFalse(uri, DefaultNodes.requiresVerifiedTls(uri, marks))
        assertFalse(DefaultNodes.requiresVerifiedTls("monero.one:443"))
        assertFalse(DefaultNodes.requiresVerifiedTls("[2001:db8::1]:443"))
    }
}
