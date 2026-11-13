package one.monero.moneroone.core.network

import java.io.IOException
import java.net.Proxy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TorConfigTest {
    @Test fun normalizesLocalProxyAndOptionalScheme() {
        assertEquals(ProxyEndpoint("127.0.0.1", 9050), parseProxyEndpoint(" socks5://localhost:9050 "))
        assertEquals(ProxyEndpoint("127.0.0.1", 9150), parseProxyEndpoint("127.0.0.1:9150"))
    }
    @Test fun acceptsBracketedIpv6WithoutResolvingAHostname() {
        assertEquals("[::1]:9050", parseProxyEndpoint("[::1]:9050")?.address)
        assertNull(parseProxyEndpoint("[::::]:9050"))
    }
    @Test fun rejectsNamesCredentialsHttpPathsAndAmbiguousIpLiterals() {
        listOf("example.org:9050", "u:p@127.0.0.1:9050", "http://127.0.0.1:9050", "127.0.0.1:9050/",
            "127.0.0.1:9050?x", "256.0.0.1:9050", "127.00.0.1:9050", "127.1:9050", "::1:9050", "[fe80::1%wlan0]:9050")
            .forEach { assertNull(it, parseProxyEndpoint(it)) }
    }
    @Test fun requiresAValidPort() {
        listOf("127.0.0.1", "127.0.0.1:", "127.0.0.1:0", "127.0.0.1:65536", "127.0.0.1:-1", "127.0.0.1:9 050")
            .forEach { assertNull(it, parseProxyEndpoint(it)) }
    }
    @Test fun enabledInvalidConfigurationNeverBecomesDirect() {
        assertThrows(IOException::class.java) { TorConfig(true, "bad", TorMode.Custom).javaProxy() }
        assertThrows(IOException::class.java) { TorConfig(true, "", TorMode.Custom).walletProxy }
        assertEquals(Proxy.Type.SOCKS, TorConfig(true, mode = TorMode.Custom).javaProxy().type())
        assertEquals(DEFAULT_TOR_PROXY, TorConfig(true, mode = TorMode.Custom).walletProxy)
    }
    @Test fun builtInTorBeforeBootstrapFailsClosed() {
        val waiting = TorConfig(true)
        assertEquals(TorMode.BuiltIn, waiting.mode)
        assertThrows(IOException::class.java) { waiting.endpoint() }
        assertThrows(IOException::class.java) { waiting.javaProxy() }
        assertThrows(IOException::class.java) { waiting.walletProxy }
        assertTrue(waiting.waitsForTor)
        // The wallet kit gets a port no app can listen on, never "" (a direct connection).
        assertEquals(TOR_PENDING_PROXY, waiting.kitProxy)
        assertEquals("127.0.0.1:9", TOR_PENDING_PROXY)
    }
    @Test fun builtInTorAfterBootstrapUsesItsLoopbackPort() {
        val ready = TorConfig(true, builtInPort = 43121)
        assertFalse(ready.waitsForTor)
        assertEquals("127.0.0.1:43121", ready.walletProxy)
        assertEquals(ready.walletProxy, ready.kitProxy)
        assertEquals(Proxy.Type.SOCKS, ready.javaProxy().type())
        assertEquals(java.net.InetSocketAddress("127.0.0.1", 43121), ready.javaProxy().address())
    }
    // DI3: a payment link opened while built-in Tor bootstraps failed its first check at once.
    @Test fun aWaitForBuiltInTorEndsWhenTorIsReadyAndGivesItsRoute() = runBlocking<Unit> {
        val config = MutableStateFlow(TorConfig(true))
        launch {
            delay(50)
            config.value = config.value.copy(builtInPort = 43121)
        }
        assertTrue(config.awaitUsable(10_000))
        assertEquals("127.0.0.1:43121", config.value.walletProxy)
    }
    @Test fun torThatIsNotReadyInTimeNeverBecomesDirect() = runBlocking<Unit> {
        val config = MutableStateFlow(TorConfig(true))
        assertFalse(config.awaitUsable(50))
        assertThrows(IOException::class.java) { config.value.walletProxy }
    }
    @Test fun aRouteThatDoesNotWaitForTorIsUsableAtOnce() = runBlocking<Unit> {
        listOf(TorConfig(), TorConfig(true, mode = TorMode.Custom), TorConfig(true, builtInPort = 43121)).forEach {
            assertTrue(withTimeout(2_000) { MutableStateFlow(it).awaitUsable(60_000) })
        }
    }
    @Test fun builtInTorIgnoresTheSavedCustomAddress() {
        // A custom proxy kept from before must not stand in for built-in Tor.
        assertThrows(IOException::class.java) { TorConfig(true, "127.0.0.1:9150", TorMode.BuiltIn).walletProxy }
        assertEquals("127.0.0.1:50000", TorConfig(true, "127.0.0.1:9150", TorMode.BuiltIn, 50000).walletProxy)
    }
    @Test fun customProxyIgnoresBuiltInTorsPort() {
        val custom = TorConfig(true, "127.0.0.1:9150", TorMode.Custom, builtInPort = 50000)
        assertEquals("127.0.0.1:9150", custom.walletProxy)
        assertFalse(custom.waitsForTor)
        assertFalse(custom.runsBuiltInTor)
    }
    @Test fun toggleOffConnectsDirectlyInBothModes() {
        TorMode.entries.forEach { mode ->
            val off = TorConfig(false, mode = mode)
            assertEquals(Proxy.NO_PROXY, off.javaProxy())
            assertEquals("", off.kitProxy)
            assertFalse(off.waitsForTor)
            assertFalse(off.runsBuiltInTor)
        }
    }
    @Test fun builtInTorRunsOnlyWhileTorIsOnInBuiltInMode() {
        assertTrue(TorConfig(true).runsBuiltInTor)
        assertTrue(TorConfig(true, builtInPort = 43121).runsBuiltInTor)
        assertFalse(TorConfig(true, mode = TorMode.Custom).runsBuiltInTor)
        assertFalse(TorConfig(false).runsBuiltInTor)
    }
    @Test fun builtInIsTheDefaultMode() {
        assertEquals(TorMode.BuiltIn, TorConfig().mode)
        assertEquals(listOf(TorMode.BuiltIn, TorMode.Custom), TorMode.entries)
    }
    @Test fun modeIsSavedByAStableName() {
        assertEquals("builtin", TorMode.BuiltIn.saved)
        assertEquals("custom", TorMode.Custom.saved)
        TorMode.entries.forEach { assertEquals(it, TorMode.fromSaved(it.saved)) }
        assertNull(TorMode.fromSaved(null))
        assertNull(TorMode.fromSaved("orbot"))
    }
    @Test fun migrationKeepsACustomProxyThatWasOn() {
        // Before built-in Tor, Tor on always meant a SOCKS5 proxy such as Orbot.
        assertEquals(TorMode.Custom, TorMode.migrated(saved = null, torEnabled = true))
    }
    @Test fun migrationGivesBuiltInTorToEveryoneElse() {
        assertEquals(TorMode.BuiltIn, TorMode.migrated(saved = null, torEnabled = false))
    }
    @Test fun migrationKeepsAModeThatIsSaved() {
        assertEquals(TorMode.BuiltIn, TorMode.migrated(saved = "builtin", torEnabled = true))
        assertEquals(TorMode.Custom, TorMode.migrated(saved = "custom", torEnabled = false))
        assertEquals(TorMode.Custom, TorMode.migrated(saved = "unknown", torEnabled = true))
    }
    @Test fun disabledProxyRetainsAddressButConnectsDirectly() {
        assertEquals(Proxy.NO_PROXY, TorConfig(false, "127.0.0.1:9150").javaProxy())
        assertEquals("", TorConfig(false).walletProxy)
    }
    @Test fun identifiesOnionNodesWithoutDns() {
        assertTrue(isOnionNode("user:password@test.onion:18081"))
        assertTrue(isOnionNode("TEST.ONION:18081"))
        assertFalse(isOnionNode("not.onion.example:18081"))
    }

    // R5 cycle 27: a kit made on the direct route started 0-20 ms before Use Tor on and connected directly.
    @Test fun aDirectKitIsStaleOnceTorIsOn() {
        val direct = TorConfig()
        assertFalse(kitRouteIsStale("", direct))
        assertTrue("built-in Tor bootstrapping", kitRouteIsStale("", TorConfig(true)))
        assertTrue("built-in Tor ready", kitRouteIsStale("", TorConfig(true, builtInPort = 9150)))
        assertTrue("custom proxy", kitRouteIsStale("", TorConfig(true, mode = TorMode.Custom)))
    }
    @Test fun aKitOnTheCurrentRouteIsNotStale() {
        assertFalse(kitRouteIsStale("127.0.0.1:9150", TorConfig(true, builtInPort = 9150)))
        assertFalse(kitRouteIsStale(TOR_PENDING_PROXY, TorConfig(true)))
        assertFalse(kitRouteIsStale(DEFAULT_TOR_PROXY, TorConfig(true, mode = TorMode.Custom)))
    }
    @Test fun aSocksKitWhileBuiltInTorRestartsIsNotStale() {
        // No direct path, and Tor may come back on the same port.
        assertFalse(kitRouteIsStale("127.0.0.1:9150", TorConfig(true)))
        assertTrue("Tor came back on another port", kitRouteIsStale("127.0.0.1:9150", TorConfig(true, builtInPort = 9151)))
    }
    // DA3: built-in Tor stopped by itself, and the wallet kept dialing its old port, where another app can listen.
    @Test fun aSocksKitIsStaleOnceBuiltInTorStoppedForGood() {
        val stopped = TorConfig(true, builtInPort = 9150).withBuiltInTor(port = null, stopped = true)
        assertTrue(kitRouteIsStale("127.0.0.1:9150", stopped))
        assertTrue("never direct", kitRouteIsStale("", stopped))
        // The kit that replaces it waits on the closed port and is never started.
        assertEquals(TOR_PENDING_PROXY, stopped.kitProxy)
        assertFalse(kitRouteIsStale(TOR_PENDING_PROXY, stopped))
    }
    // R-B1: a payment link's kit is made with walletProxy. It closes once that proxy is stale, and only then.
    @Test fun aKitMadeWithTheWalletProxyIsStaleOnlyOnceTheRouteLeavesIt() {
        val tor = TorConfig(true, builtInPort = 9150)
        for (route in listOf(TorConfig(), tor, TorConfig(true, mode = TorMode.Custom))) {
            assertFalse("$route", kitRouteIsStale(route.walletProxy, route))
        }
        // Built-in Tor restarts: no direct path, and Tor may come back on the same port.
        assertFalse(kitRouteIsStale(tor.walletProxy, tor.withBuiltInTor(port = null, stopped = false)))
        // Tor stopped by itself: its old port is free for any app.
        assertTrue(kitRouteIsStale(tor.walletProxy, tor.withBuiltInTor(port = null, stopped = true)))
        // Use Tor turned on, or off, while the kit runs.
        assertTrue(kitRouteIsStale(TorConfig().walletProxy, TorConfig(true)))
        assertTrue(kitRouteIsStale(tor.walletProxy, TorConfig()))
        // While built-in Tor waits there is no wallet proxy: no such kit is made then.
        assertTrue(runCatching { TorConfig(true).walletProxy }.isFailure)
    }
    @Test fun aStoppedBuiltInTorGivesNoPortAndNoDirectRoute() {
        // Also when tor's last state still names its port.
        val stopped = TorConfig(true).withBuiltInTor(port = 9150, stopped = true)
        assertNull(stopped.builtInPort)
        assertTrue(stopped.builtInStopped)
        assertTrue(stopped.waitsForTor)
        assertThrows(IOException::class.java) { stopped.endpoint() }
        assertThrows(IOException::class.java) { stopped.javaProxy() }
        assertThrows(IOException::class.java) { stopped.walletProxy }
    }
    @Test fun aRunningBuiltInTorKeepsItsPortAndItsKit() {
        val ready = TorConfig(true).withBuiltInTor(port = 9150, stopped = false)
        assertEquals(TorConfig(true, builtInPort = 9150), ready)
        assertFalse(kitRouteIsStale("127.0.0.1:9150", ready))
        // Tor restarts (Use Tor off and on): it may come back on its port, so the kit stays.
        assertFalse(kitRouteIsStale("127.0.0.1:9150", ready.withBuiltInTor(port = null, stopped = false)))
    }
    @Test fun aStoppedBuiltInTorChangesNeitherTheCustomProxyNorTheDirectRoute() {
        val custom = TorConfig(true, mode = TorMode.Custom)
        assertEquals(custom, custom.withBuiltInTor(port = 9150, stopped = true))
        assertFalse(kitRouteIsStale(DEFAULT_TOR_PROXY, custom.withBuiltInTor(port = null, stopped = true)))
        assertFalse(kitRouteIsStale(DEFAULT_TOR_PROXY, custom.copy(builtInStopped = true)))
        assertTrue(kitRouteIsStale("127.0.0.1:9150", custom.copy(builtInStopped = true)))
        val off = TorConfig()
        assertEquals(off, off.withBuiltInTor(port = 9150, stopped = true))
        assertFalse(kitRouteIsStale("", off.withBuiltInTor(port = null, stopped = true)))
    }
    @Test fun aTorKitIsStaleOnceTorIsOff() {
        assertTrue(kitRouteIsStale("127.0.0.1:9150", TorConfig()))
        assertTrue(kitRouteIsStale(TOR_PENDING_PROXY, TorConfig()))
    }
    @Test fun anUnreadableRouteFailsClosed() {
        assertTrue(kitRouteIsStale("", null))
        assertTrue(kitRouteIsStale("", TorConfig(true, "bad", TorMode.Custom)))
    }
    // N8: the onion circuits are closed before a retry only for an onion node on built-in Tor.
    @Test fun givesTheOnionHostOnlyForAnOnionNodeOnBuiltInTor() {
        val onion = "a".repeat(56) + ".onion"
        val builtIn = TorConfig(enabled = true, mode = TorMode.BuiltIn, builtInPort = 43121)
        assertEquals(onion, builtInTorOnionHost(builtIn, "$onion:18089"))
        assertEquals(onion, builtInTorOnionHost(builtIn, "user:password@${onion.uppercase()}:18089"))
        assertEquals(onion, builtInTorOnionHost(builtIn.copy(builtInPort = null), "$onion:18089"))
        assertNull(builtInTorOnionHost(builtIn, "node.monero.one:443"))
        assertNull(builtInTorOnionHost(builtIn, "not.onion.example:18081"))
        assertNull(builtInTorOnionHost(builtIn.copy(enabled = false), "$onion:18089"))
        assertNull(builtInTorOnionHost(TorConfig(true, "127.0.0.1:9050", TorMode.Custom), "$onion:18089"))
        assertNull(builtInTorOnionHost(null, "$onion:18089"))
    }
}
