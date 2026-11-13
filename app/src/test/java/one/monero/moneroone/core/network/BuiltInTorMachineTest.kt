package one.monero.moneroone.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import one.monero.moneroone.core.network.BuiltInTor.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

/**
 * Built-in Tor's states (F2: the 2nd Tor off in a process crashed the app, because each off stopped tor).
 * Tor starts once per process and is never stopped: off and on only turn its network off and on.
 */
class BuiltInTorMachineTest {
    private class FakeEngine : TorEngine {
        @Volatile var controlOpen = true
        @Volatile var progress = 100
        @Volatile var failStart = false
        @Volatile var networkOn = false
        @Volatile var port: Int? = null
        @Volatile var died: ((String) -> Unit)? = null
        /** Tor builds a circuit as soon as its network is on. False: no circuit until [circuit] is set. */
        @Volatile var autoCircuit = true
        @Volatile var circuit = false
        /** As tor after its main guards were marked down at an on (F2 open): no exit circuit until an off. */
        @Volatile var stuck = false
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun start(socksPort: Int, died: (reason: String) -> Unit) {
            calls += "start $socksPort"
            if (failStart) throw IOException("TorService did not bind")
            this.died = died
            port = socksPort
            networkOn = true
            circuit = autoCircuit
        }

        override val controlReady: Boolean get() = controlOpen

        override fun setNetwork(enabled: Boolean, socksPort: Int?) {
            if (!controlOpen) throw IOException("no control connection")
            calls += "network " + (if (enabled) "on" else "off") + (socksPort?.let { " $it" } ?: "")
            if (socksPort != null) port = socksPort
            networkOn = enabled
            if (!enabled) stuck = false
            circuit = enabled && autoCircuit && !stuck
        }

        // As in tor: the bootstrap stays at 100 while the network is off; the circuit does not.
        override fun bootstrapProgress(): Int? = progress
        override fun socksPort(): Int? = if (networkOn) port else null
        override fun circuitEstablished(): Boolean = networkOn && circuit

        fun count(call: String) = synchronized(calls) { calls.count { it == call } }
        fun last() = synchronized(calls) { calls.lastOrNull() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engines = Collections.synchronizedList(mutableListOf<FakeEngine>())
    @Volatile private var nextEngine: () -> FakeEngine = { FakeEngine() }

    private val sends = MutableStateFlow(0)

    private fun machine(
        stallMs: Long = 60_000,
        nudgeMs: Long = 60_000,
        pickPort: (Int?) -> Int = { it ?: PORT },
        sendWaitMs: Long = 60_000,
    ) = BuiltInTorMachine(
        scope = scope,
        makeEngine = { nextEngine().also { engines += it } },
        pickPort = pickPort,
        now = { System.nanoTime() / 1_000_000 },
        stallMs = stallMs,
        pollMs = 5,
        controlWaitMs = 2_000,
        nudgeMs = nudgeMs,
        sendsInFlight = sends,
        sendWaitMs = sendWaitMs,
    )

    private val engine: FakeEngine get() = engines.single()

    private fun BuiltInTorMachine.awaitState(expected: State) = runBlocking {
        withTimeout(5_000) { state.first { it == expected } }
    }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) throw AssertionError("Timed out: $what")
            Thread.sleep(2)
        }
    }

    @After fun tearDown() = scope.cancel()

    @Test fun onOffTenTimesStartsTorOnceAndNeverStopsIt() {
        val tor = machine()
        repeat(10) { round ->
            tor.start()
            tor.awaitState(State.Ready(PORT))
            assertTrue("round $round: network on", engine.networkOn)
            tor.stop()
            // Off is at once: the route goes direct before tor hears of it.
            assertEquals(State.Off, tor.state.value)
            awaitTrue("round $round: network off") { !engine.networkOn }
        }
        assertEquals(1, engines.size)
        assertEquals(1, engine.count("start $PORT"))
        assertEquals(10, engine.count("network off"))
        assertEquals(9, engine.count("network on"))
        assertEquals("network off", engine.last())
    }

    // iOS parity: Tor off during a send over Tor waits for the broadcast, so the send is not cut.
    @Test fun offDuringASendKeepsTheNetworkUntilTheSendEnds() {
        val tor = machine()
        tor.start()
        tor.awaitState(State.Ready(PORT))
        sends.value = 1
        tor.stop()
        // The route goes direct at once; only tor's network waits.
        assertEquals(State.Off, tor.state.value)
        Thread.sleep(150)
        assertTrue("network kept for the send", engine.networkOn)
        assertEquals(0, engine.count("network off"))

        sends.value = 0
        awaitTrue("network off once the send ended") { !engine.networkOn }
        assertEquals(1, engine.count("network off"))
    }

    @Test fun offDuringASendThatNeverEndsTurnsTheNetworkOffAfterTheLimit() {
        val tor = machine(sendWaitMs = 200)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        sends.value = 1
        val off = System.nanoTime()
        tor.stop()
        awaitTrue("network off after the limit") { !engine.networkOn }
        val waited = (System.nanoTime() - off) / 1_000_000
        assertTrue("waited $waited ms", waited >= 200)
        assertEquals(State.Off, tor.state.value)
    }

    @Test fun onDuringTheSendWaitKeepsTheNetworkAndItsPort() {
        var picks = 0
        val tor = machine(pickPort = { picks++; it ?: PORT })
        tor.start()
        tor.awaitState(State.Ready(PORT))
        sends.value = 1
        tor.stop()
        Thread.sleep(50)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        sends.value = 0
        Thread.sleep(150)
        assertTrue(engine.networkOn)
        assertEquals("the network never went off", 0, engine.count("network off"))
        assertEquals("nor on again", 0, engine.count("network on"))
        assertEquals("no new port", 1, picks)

        // The next off with no send turns the network off at once, and the next on turns it on.
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertEquals(1, engine.count("network on"))
    }

    @Test fun offWithNoSendTurnsTheNetworkOffAtOnce() {
        val tor = machine(sendWaitMs = 60_000)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
    }

    @Test fun offWhileTorStillBootstrapsTurnsItsNetworkOff() {
        nextEngine = { FakeEngine().apply { progress = 40 } }
        val tor = machine()
        tor.start()
        tor.awaitState(State.Starting(40))
        tor.stop()
        assertEquals(State.Off, tor.state.value)
        awaitTrue("network off") { engine.last() == "network off" }
        assertFalse(engine.networkOn)

        engine.progress = 100
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertEquals(1, engine.count("start $PORT"))
    }

    @Test fun offBeforeTorOpensItsControlConnectionWaitsForIt() {
        nextEngine = { FakeEngine().apply { controlOpen = false } }
        val tor = machine()
        tor.start()
        awaitTrue("tor started") { engines.isNotEmpty() }
        tor.stop()
        assertEquals(State.Off, tor.state.value)
        Thread.sleep(50)
        assertFalse(engine.calls.any { it.startsWith("network") })

        engine.controlOpen = true
        awaitTrue("network off once control opens") { engine.last() == "network off" }
        tor.start()
        tor.awaitState(State.Ready(PORT))
    }

    @Test fun readyNeverFollowsAnOff() {
        nextEngine = { FakeEngine().apply { progress = 40 } }
        val tor = machine()
        tor.start()
        tor.awaitState(State.Starting(40))
        tor.stop()
        engine.progress = 100
        Thread.sleep(100)
        assertEquals(State.Off, tor.state.value)
    }

    @Test fun onAfterTorStoppedFailsClosedUntilTheNextLaunch() {
        val tor = machine()
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertFalse(tor.stopped.value)
        engine.died!!("error")
        assertEquals(State.Failed, tor.state.value)
        // DA3: the route learns that tor's port is free for good, so a wallet on it stops.
        assertTrue(tor.stopped.value)

        tor.stop()
        assertEquals(State.Off, tor.state.value)
        assertTrue(tor.stopped.value)
        tor.start()
        // Failed at once: never Starting, never a 2nd tor in this process.
        assertEquals(State.Failed, tor.state.value)
        tor.retryIfStopped()
        Thread.sleep(100)
        assertEquals(State.Failed, tor.state.value)
        assertEquals(1, engines.size)
        assertEquals(1, engine.count("start $PORT"))
        assertEquals(0, engine.count("network on"))
    }

    @Test fun torThatStoppedWhileOffFailsAtTheNextOn() {
        val tor = machine()
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        engine.died!!("stopping")
        assertEquals(State.Off, tor.state.value)
        assertTrue(tor.stopped.value)
        tor.start()
        assertEquals(State.Failed, tor.state.value)
        Thread.sleep(50)
        assertEquals(State.Failed, tor.state.value)
        assertEquals(0, engine.count("network on"))
    }

    @Test fun torThatStopsWhileBootstrappingNeverBecomesReady() {
        nextEngine = { FakeEngine().apply { progress = 40 } }
        val tor = machine()
        tor.start()
        tor.awaitState(State.Starting(40))
        engine.died!!("error")
        engine.progress = 100
        Thread.sleep(100)
        assertEquals(State.Failed, tor.state.value)
    }

    @Test fun aStartThatFailedBeforeTorRanMayTryAgain() {
        nextEngine = { FakeEngine().apply { failStart = true } }
        val tor = machine()
        tor.start()
        tor.awaitState(State.Failed)
        assertEquals(1, engines.size)
        // Failed, but no tor ran and stopped.
        assertFalse(tor.stopped.value)

        nextEngine = { FakeEngine() }
        tor.retryIfStopped()
        tor.awaitState(State.Ready(PORT))
        assertEquals(2, engines.size)
        // A running tor is never started again.
        tor.retryIfStopped()
        Thread.sleep(50)
        assertEquals(2, engines.size)
    }

    @Test fun aStalledBootstrapShowsFailedAndRecovers() {
        nextEngine = { FakeEngine().apply { progress = 40 } }
        val tor = machine(stallMs = 100)
        tor.start()
        tor.awaitState(State.Failed)
        // A slow tor still runs: it has not stopped.
        assertFalse(tor.stopped.value)
        engine.progress = 100
        tor.awaitState(State.Ready(PORT))
    }

    @Test fun quickTogglesEndInTheLastChoice() {
        val tor = machine()
        repeat(10) { tor.start(); tor.stop() }
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertTrue(engine.networkOn)

        repeat(10) { tor.stop(); tor.start() }
        tor.stop()
        assertEquals(State.Off, tor.state.value)
        awaitTrue("last call is network off") { engine.last() == "network off" && !engine.networkOn }
        Thread.sleep(50)
        assertEquals("network off", engine.last())
        assertEquals(1, engines.size)
        assertEquals(1, engine.count("start $PORT"))
    }

    @Test fun onAgainKeepsThePortWhileItIsFreeElseMovesTheListener() {
        val ports = ArrayDeque(listOf(PORT, PORT, 47001))
        val tor = machine(pickPort = { ports.removeFirst() })
        tor.start()
        tor.awaitState(State.Ready(PORT))
        // Wait for each network off: an on that comes before the off ran finds the network still on, and keeps
        // its port (onDuringTheSendWaitKeepsTheNetworkAndItsPort).
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertEquals(1, engine.count("network on"))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        tor.start()
        tor.awaitState(State.Ready(47001))
        assertEquals(1, engine.count("network on 47001"))
    }

    @Test fun onAgainWaitsForANewCircuitNotTheOldBootstrap() {
        val tor = machine()
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        engine.autoCircuit = false
        tor.start()
        // Bootstrap still says 100, the listener is open, but no circuit yet: no connection may go out.
        tor.awaitState(State.Starting(99))
        Thread.sleep(100)
        assertEquals(State.Starting(99), tor.state.value)
        engine.circuit = true
        tor.awaitState(State.Ready(PORT))
    }

    @Test fun noCircuitForLongTurnsTheNetworkOffAndOnAgain() {
        val tor = machine(nudgeMs = 100)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        engine.autoCircuit = false
        tor.start()
        awaitTrue("a 2nd network off and on") { engine.count("network on") >= 2 }
        assertTrue(tor.state.value is State.Starting)
        engine.circuit = true
        tor.awaitState(State.Ready(PORT))
        assertEquals(1, engines.size)
        assertEquals(1, engine.count("start $PORT"))
    }

    @Test fun thirtyOnsWithStuckOnesAllGetReadyWithOneTor() {
        val tor = machine(nudgeMs = 50)
        repeat(30) { round ->
            // Every 4th on, tor comes back with no exit circuit, as cycle 12 of the F2 open run did.
            if (round > 0) engine.stuck = round % 4 == 3
            tor.start()
            tor.awaitState(State.Ready(PORT))
            assertFalse("round $round: still stuck at Ready", engine.stuck)
            tor.stop()
            awaitTrue("round $round: network off") { !engine.networkOn }
        }
        assertEquals(1, engines.size)
        assertEquals(1, engine.count("start $PORT"))
        // Each stuck on took one nudge: an off and an on more.
        assertEquals(30 + 7, engine.count("network off"))
    }

    @Test fun aStuckOnIsNeverReadyBeforeTheNudge() {
        val tor = machine(nudgeMs = 300)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        awaitTrue("network off") { !engine.networkOn }
        engine.stuck = true
        val offs = engine.count("network off")
        tor.start()
        tor.awaitState(State.Starting(99))
        Thread.sleep(150)
        assertEquals(State.Starting(99), tor.state.value)
        assertEquals(offs, engine.count("network off"))
        tor.awaitState(State.Ready(PORT))
        assertEquals(offs + 1, engine.count("network off"))
    }

    @Test fun aStalledCircuitStillShowsFailedInTime() {
        val tor = machine(stallMs = 150, nudgeMs = 50)
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.stop()
        // An on before the off ran finds the network and its circuit still up.
        awaitTrue("network off") { !engine.networkOn }
        engine.autoCircuit = false
        tor.start()
        tor.awaitState(State.Failed)
        engine.circuit = true
        engine.autoCircuit = true
        tor.awaitState(State.Ready(PORT))
    }

    @Test fun repeatedOnOrOffDoesNothing() {
        val tor = machine()
        tor.stop()
        Thread.sleep(30)
        assertTrue(engines.isEmpty())
        tor.start()
        tor.awaitState(State.Ready(PORT))
        tor.start()
        Thread.sleep(30)
        assertEquals(State.Ready(PORT), tor.state.value)
        assertEquals(0, engine.count("network on"))
    }

    private companion object {
        const val PORT = 43121
    }
}
