package one.monero.moneroone.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.*
import org.junit.Test

/** Built-in Tor's settings and the parts of its start that need no Android service. */
class BuiltInTorRuntimeTest {
    @Test fun torrcListensOnLoopbackOnlyAtThePickedPort() {
        val torrc = TorRuntime.torrc(43121).lines()
        assertTrue(torrc.contains("SOCKSPort 127.0.0.1:43121"))
        assertEquals(1, torrc.count { it.startsWith("SOCKSPort") })
    }
    @Test fun torrcClosesTheHttpTunnelAndWritesNoLog() {
        val torrc = TorRuntime.torrc(43121)
        assertTrue(torrc.lines().contains("HTTPTunnelPort 0"))
        assertTrue(torrc.lines().contains("ClientOnly 1"))
        assertFalse(torrc.lines().any { it.startsWith("Log") })
        assertFalse(torrc.contains("ControlPort"))
        assertFalse(torrc.contains("9050"))
    }
    @Test fun portChoiceNeverTakesOrbotsPort() {
        val ports = ArrayDeque(listOf(9050, 9050, 47001))
        assertEquals(47001, TorRuntime.pickSocksPort(null, isFree = { true }, ephemeral = { ports.removeFirst() }))
        assertEquals(47002, TorRuntime.pickSocksPort(9050, isFree = { true }, ephemeral = { 47002 }))
    }
    @Test fun portChoiceKeepsThePreviousPortWhileItIsFree() {
        assertEquals(43121, TorRuntime.pickSocksPort(43121, isFree = { true }, ephemeral = { fail(); 0 }))
        assertEquals(47003, TorRuntime.pickSocksPort(43121, isFree = { false }, ephemeral = { 47003 }))
        // A privileged or invalid port is never kept.
        assertEquals(47004, TorRuntime.pickSocksPort(80, isFree = { true }, ephemeral = { 47004 }))
        assertEquals(47005, TorRuntime.pickSocksPort(70000, isFree = { true }, ephemeral = { 47005 }))
    }
    @Test fun portChoiceGivesUpRatherThanUseABadPort() {
        assertThrows(IOException::class.java) { TorRuntime.pickSocksPort(null, isFree = { true }, ephemeral = { 9050 }) }
        assertThrows(IOException::class.java) { TorRuntime.pickSocksPort(null, isFree = { true }, ephemeral = { 0 }) }
    }
    @Test fun portChoiceAtRunTimeGivesAFreeLoopbackPort() {
        val port = TorRuntime.pickSocksPort(null)
        assertNotEquals(TorRuntime.ORBOT_SOCKS_PORT, port)
        assertTrue(port in 1024..65535)
        ServerSocket(port, 1, InetAddress.getByName(TOR_LOOPBACK)).close()
    }
    @Test fun portChoiceLeavesAPortThatAnotherAppHolds() {
        ServerSocket(0, 1, InetAddress.getByName(TOR_LOOPBACK)).use { taken ->
            assertNotEquals(taken.localPort, TorRuntime.pickSocksPort(taken.localPort))
        }
    }
    @Test fun torOffAndOnAreNetworkSettingsNotAStop() {
        assertEquals(listOf("DisableNetwork 1"), TorRuntime.networkSettings(enabled = false, socksPort = null))
        assertEquals(listOf("DisableNetwork 0"), TorRuntime.networkSettings(enabled = true, socksPort = null))
        assertEquals(listOf("SOCKSPort 127.0.0.1:47001", "DisableNetwork 0"),
            TorRuntime.networkSettings(enabled = true, socksPort = 47001))
    }
    @Test fun readsCircuitEstablished() {
        assertTrue(TorRuntime.circuitEstablished("1"))
        assertTrue(TorRuntime.circuitEstablished("1\n"))
        assertFalse(TorRuntime.circuitEstablished("0"))
        assertFalse(TorRuntime.circuitEstablished(""))
        assertFalse(TorRuntime.circuitEstablished(null))
    }
    @Test fun anExitCircuitIsABuiltGeneralCircuitOrALinkedConfluxSet() {
        val g = "\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA~guard"
        val m = "\$BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB~middle"
        val x = "\$CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC~exit"
        val path = "$g,$m,$x"
        assertTrue(TorRuntime.exitCircuitOpen(
            "1375 BUILT $path BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL TIME_CREATED=2026-11-06T22:46:11.777209"))
        assertTrue(TorRuntime.exitCircuitOpen(
            "\n12 LAUNCHED BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL\n" +
                "13 BUILT $path BUILD_FLAGS=NEED_CAPACITY,NEED_UPTIME PURPOSE=CONFLUX_LINKED CONFLUX_ID=2BDC\n"))
        // Cycle 12 of the F2 open run: circuit-established=1, but only an onion-service circuit was open
        // and every exit circuit waited for a better guard. No wallet connection could go out.
        assertFalse(TorRuntime.exitCircuitOpen(
            "20 BUILT $path BUILD_FLAGS=IS_INTERNAL,NEED_CAPACITY,NEED_UPTIME PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_JOINED\n" +
                "21 GUARD_WAIT $path BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL\n" +
                "22 GUARD_WAIT $path BUILD_FLAGS=NEED_CAPACITY PURPOSE=MEASURE_TIMEOUT\n" +
                "23 EXTENDED $g,$m BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL\n" +
                "24 BUILT $path BUILD_FLAGS=NEED_CAPACITY,NEED_UPTIME PURPOSE=CONFLUX_UNLINKED CONFLUX_ID=2BDC\n" +
                "25 BUILT $path BUILD_FLAGS=IS_INTERNAL,NEED_CAPACITY PURPOSE=GENERAL\n" +
                "26 BUILT $g BUILD_FLAGS=ONEHOP_TUNNEL,IS_INTERNAL,NEED_CAPACITY PURPOSE=GENERAL"))
        assertFalse(TorRuntime.exitCircuitOpen(""))
        assertFalse(TorRuntime.exitCircuitOpen(null))
    }
    @Test fun readsBootstrapProgress() {
        assertEquals(0, TorRuntime.bootstrapProgress("NOTICE BOOTSTRAP PROGRESS=0 TAG=starting SUMMARY=\"Starting\""))
        assertEquals(45, TorRuntime.bootstrapProgress("NOTICE BOOTSTRAP PROGRESS=45 TAG=requesting_descriptors SUMMARY=\"Asking for relay descriptors\""))
        assertEquals(100, TorRuntime.bootstrapProgress("NOTICE BOOTSTRAP PROGRESS=100 TAG=done SUMMARY=\"Done\""))
        assertNull(TorRuntime.bootstrapProgress(null))
        assertNull(TorRuntime.bootstrapProgress("NOTICE BOOTSTRAP TAG=done"))
        assertEquals(100, TorRuntime.bootstrapProgress("PROGRESS=250"))
    }
    @Test fun readsOnlyALoopbackSocksListener() {
        assertEquals(43121, TorRuntime.socksPort("\"127.0.0.1:43121\""))
        assertEquals(43121, TorRuntime.socksPort("127.0.0.1:43121"))
        assertEquals(43121, TorRuntime.socksPort("\"[::1]:9150\" \"127.0.0.1:43121\""))
        assertNull(TorRuntime.socksPort("\"0.0.0.0:43121\""))
        assertNull(TorRuntime.socksPort("\"unix:/data/tor/socks\""))
        assertNull(TorRuntime.socksPort(""))
        assertNull(TorRuntime.socksPort(null))
    }
    // N8: the rendezvous circuit that carried the wallet's streams to the onion stopped carrying data while its
    // link stayed up, and tor put every retry on it. Only that onion's joined circuits are closed.
    @Test fun listsOnlyTheJoinedRendezvousCircuitsOfTheOnion() {
        val onion = "a".repeat(56)
        val other = "b".repeat(56)
        val path = "\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA~g,\$BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB~m"
        val flags = "BUILD_FLAGS=IS_INTERNAL,NEED_CAPACITY,NEED_UPTIME"
        val status = "\n" +
            "13 BUILT $path $flags PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_JOINED REND_QUERY=$onion TIME_CREATED=2026-11-11T16:55:18.515665\n" +
            "14 BUILT $path $flags PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_JOINED REND_QUERY=$other TIME_CREATED=2026-11-11T16:55:19.0\n" +
            "15 BUILT $path $flags PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_CONNECTING REND_QUERY=$onion\n" +
            "16 BUILT $path $flags PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_ESTABLISHED_WAITING REND_QUERY=$onion\n" +
            "17 BUILT $path $flags PURPOSE=HS_CLIENT_INTRO HS_STATE=HSCI_INTRO_SENT REND_QUERY=$onion\n" +
            "18 BUILT $path BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL TIME_CREATED=2026-11-11T16:51:55.875251\n" +
            "21 BUILT $path $flags PURPOSE=HS_CLIENT_REND HS_STATE=HSCR_JOINED REND_QUERY=${onion.uppercase()}\n"
        assertEquals(listOf("13", "21"), TorRuntime.joinedRendCircuits(status, onion))
        assertEquals(listOf("13", "21"), TorRuntime.joinedRendCircuits(status, "$onion.onion"))
        assertEquals(listOf("14"), TorRuntime.joinedRendCircuits(status, other.uppercase() + ".ONION"))
        assertEquals(emptyList<String>(), TorRuntime.joinedRendCircuits(status, "c".repeat(56)))
        assertEquals(emptyList<String>(), TorRuntime.joinedRendCircuits(status, ".onion"))
        assertEquals(emptyList<String>(), TorRuntime.joinedRendCircuits("", onion))
        assertEquals(emptyList<String>(), TorRuntime.joinedRendCircuits(null, onion))
    }

    // N8 rule. Ids are tor circuit ids from joinedRendCircuits, one list per retry step.
    @Test fun theFirstStepAfterAFailureClosesEveryJoinedCircuit() {
        val circuits = OnionRetryCircuits()
        assertEquals(listOf("17"), circuits.toClose(listOf("17")))
        assertEquals(listOf("4", "9"), OnionRetryCircuits().toClose(listOf("4", "9")))
        assertEquals(emptyList<String>(), OnionRetryCircuits().toClose(emptyList()))
    }
    // FX1: try 2 closed the stuck circuit 17; the new circuit 18 joined late in try 3, which failed on time.
    // Try 4 kept 18 (the approved rule had closed it, and every try began a new rendezvous).
    @Test fun aLaterStepKeepsACircuitThatJoinedDuringTheFailedTry() {
        val circuits = OnionRetryCircuits()
        assertEquals(listOf("17"), circuits.toClose(listOf("17")))  // try 2
        assertEquals(emptyList<String>(), circuits.toClose(emptyList()))  // try 3: 18 still connecting
        assertEquals(emptyList<String>(), circuits.toClose(listOf("18")))  // try 4
    }
    @Test fun aLaterStepClosesACircuitThatWasJoinedAtTheStepBefore() {
        val circuits = OnionRetryCircuits()
        assertEquals(listOf("17"), circuits.toClose(listOf("17")))
        assertEquals(emptyList<String>(), circuits.toClose(listOf("18")))
        // 18 carried the failed try too: two failed tries on one circuit. 21 joined since: it stays.
        assertEquals(listOf("18"), circuits.toClose(listOf("18", "21")))
        assertEquals(listOf("21"), circuits.toClose(listOf("21")))
    }
    @Test fun aSuccessStartsOver() {
        val circuits = OnionRetryCircuits()
        assertEquals(listOf("17"), circuits.toClose(listOf("17")))
        assertEquals(emptyList<String>(), circuits.toClose(listOf("18")))
        circuits.succeeded()
        // The next failure: its first step closes all again.
        assertEquals(listOf("18", "30"), circuits.toClose(listOf("18", "30")))
        assertEquals(emptyList<String>(), circuits.toClose(listOf("31")))
    }
}
