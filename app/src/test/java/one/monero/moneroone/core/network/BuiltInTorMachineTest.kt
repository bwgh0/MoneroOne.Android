package one.monero.moneroone.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun start(socksPort: Int, died: (reason: String) -> Unit) {
            calls += "start $socksPort"
            if (failStart) throw IOException("TorService did not bind")
            this.died = died
            port = socksPort
            networkOn = true
        }

        override val controlReady: Boolean get() = controlOpen

        override fun setNetwork(enabled: Boolean, socksPort: Int?) {
            if (!controlOpen) throw IOException("no control connection")
            calls += "network " + (if (enabled) "on" else "off") + (socksPort?.let { " $it" } ?: "")
            if (socksPort != null) port = socksPort
            networkOn = enabled
        }

        override fun bootstrapProgress(): Int? = if (networkOn) progress else null
        override fun socksPort(): Int? = if (networkOn) port else null

        fun count(call: String) = synchronized(calls) { calls.count { it == call } }
        fun last() = synchronized(calls) { calls.lastOrNull() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engines = Collections.synchronizedList(mutableListOf<FakeEngine>())
    @Volatile private var nextEngine: () -> FakeEngine = { FakeEngine() }

    private fun machine(
        stallMs: Long = 60_000,
        pickPort: (Int?) -> Int = { it ?: PORT },
    ) = BuiltInTorMachine(
        scope = scope,
        makeEngine = { nextEngine().also { engines += it } },
        pickPort = pickPort,
        now = { System.nanoTime() / 1_000_000 },
        stallMs = stallMs,
        pollMs = 5,
        controlWaitMs = 2_000,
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
        engine.died!!("error")
        assertEquals(State.Failed, tor.state.value)

        tor.stop()
        assertEquals(State.Off, tor.state.value)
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
        tor.stop()
        tor.start()
        tor.awaitState(State.Ready(PORT))
        assertEquals(1, engine.count("network on"))
        tor.stop()
        tor.start()
        tor.awaitState(State.Ready(47001))
        assertEquals(1, engine.count("network on 47001"))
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
