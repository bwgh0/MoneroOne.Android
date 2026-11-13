package one.monero.moneroone.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * The tor of this process. Tor never stops on purpose: when tor's main loop returns, tor frees its
 * thread-pool lock while its worker threads still wait on it, and the next wake-up aborts the app
 * ("FORTIFY: pthread_mutex_lock called on a destroyed mutex", seen at the 2nd Tor off in a process).
 * So Tor off turns tor's network off (DisableNetwork) and tor stays in memory, as on iOS.
 */
internal interface TorEngine {
    /**
     * Starts tor with its network on and its SOCKS listener on loopback at [socksPort]. Throws when tor
     * did not start: then no tor ran, and a later start may try again. After a start, [died] runs when
     * tor stops (it cannot run again in this process).
     */
    fun start(socksPort: Int, died: (reason: String) -> Unit)

    /** Tor has opened its control connection, so [setNetwork] and the questions below can reach it. */
    val controlReady: Boolean

    /**
     * Turns tor's network on or off. Off closes tor's SOCKS listener and every connection. With
     * [socksPort], tor listens at that loopback port from now on. Throws when tor does not take it.
     */
    fun setNetwork(enabled: Boolean, socksPort: Int? = null)

    /** Tor's bootstrap progress, 0 to 100, or null. It stays 100 after the network goes off and on again. */
    fun bootstrapProgress(): Int?

    /**
     * Tor has a working circuit now (GETINFO status/circuit-established) and an open circuit that can carry
     * the wallet's connections out to the internet (GETINFO circuit-status). Tor sets circuit-established to
     * false when its network goes off, and to true again once it has built any circuit after the network is
     * back on, an onion-service circuit too. So it alone can say yes while no wallet connection can go out.
     */
    fun circuitEstablished(): Boolean

    /** The loopback port tor itself reports listening on for SOCKS, or null. */
    fun socksPort(): Int?
}

/**
 * Built-in Tor's states, kept apart from the Android service so unit tests run them.
 *
 * - Tor starts the first time Tor is on in this process, and then stays in memory until the process ends.
 * - Off sets the state Off at once (the route goes direct) and then turns tor's network off, once no send's
 *   broadcast runs ([sendsInFlight], at most [sendWaitMs]), as on iOS. An on during that wait keeps it on.
 * - On sets the state Starting at once (no connection until Tor is ready), turns tor's network on, and
 *   gives Ready only when tor has bootstrapped, has a circuit and reports its SOCKS listener. Tor's
 *   bootstrap stays at 100 after its network was off: only the circuit shows that tor works again.
 *   With no circuit after [nudgeMs], tor's network goes off and on once more, as a user toggle does.
 * - A tor that stopped is never started again in this process: Tor on stays Failed (fail closed) until the
 *   next launch. Only a start that failed before tor ran may try again ([retryIfStopped]).
 *
 * [start], [stop] and [retryIfStopped] never block: tor's work runs in one worker, one step at a time,
 * and a newer step cancels a bootstrap wait of an older one.
 */
internal class BuiltInTorMachine(
    scope: CoroutineScope,
    private val makeEngine: () -> TorEngine,
    private val pickPort: (previous: Int?) -> Int,
    private val now: () -> Long,
    private val stallMs: Long = STALL_MS,
    private val pollMs: Long = POLL_MS,
    private val controlWaitMs: Long = CONTROL_WAIT_MS,
    private val nudgeMs: Long = NUDGE_MS,
    /** The broadcasts (wallet2 commits) in flight in this process, in every wallet. */
    private val sendsInFlight: StateFlow<Int> = MutableStateFlow(0),
    private val sendWaitMs: Long = SEND_WAIT_MS,
) {
    private data class Request(val on: Boolean, val epoch: Long)

    private val lock = Any()
    private val stateFlow = MutableStateFlow<BuiltInTor.State>(BuiltInTor.State.Off)
    val state: StateFlow<BuiltInTor.State> = stateFlow.asStateFlow()

    // The epoch makes each request distinct, so a quick off and on is never merged away.
    private val requests = MutableStateFlow(Request(on = false, epoch = 0))
    private var epoch = 0L
    private var wanted = false
    private var engine: TorEngine? = null
    /** Tor ran and stopped: it cannot run again in this process. */
    private var dead = false
    private val stoppedFlow = MutableStateFlow(false)
    /** Tor ran and stopped by itself ([dead]): its SOCKS port is free, and tor never listens on it again. */
    val stopped: StateFlow<Boolean> = stoppedFlow.asStateFlow()
    /** The last start failed before tor ran: a retry may start it. */
    private var startFailed = false
    /** The SOCKS port tor was told to use. */
    private var configuredPort: Int? = null
    /**
     * Tor's network is on as far as this machine turned it: true after a start or a network on, false from the
     * moment an off is sent. An off that waited for a send and was overtaken by an on leaves it true.
     */
    private var networkOn = false

    init {
        scope.launch { requests.collectLatest(::handle) }
    }

    /** Tor on. Does nothing while it is on already. */
    fun start() = synchronized(lock) {
        if (wanted) return@synchronized
        wanted = true
        startFailed = false
        stateFlow.value = if (dead) BuiltInTor.State.Failed else BuiltInTor.State.Starting(0)
        requests.value = Request(on = true, epoch = ++epoch)
    }

    /** Tor off: the state is Off at once, and tor's network goes off next. Tor stays in memory. */
    fun stop() = synchronized(lock) {
        if (!wanted) return@synchronized
        wanted = false
        startFailed = false
        stateFlow.value = BuiltInTor.State.Off
        requests.value = Request(on = false, epoch = ++epoch)
    }

    /** After the network returns or the app comes to the front: try again a start that failed before tor ran. */
    fun retryIfStopped() = synchronized(lock) {
        if (!wanted || !startFailed || dead) return@synchronized
        startFailed = false
        stateFlow.value = BuiltInTor.State.Starting(0)
        requests.value = Request(on = true, epoch = ++epoch)
    }

    private suspend fun handle(request: Request) {
        if (request.on) turnOn(request) else turnOff()
    }

    private suspend fun turnOn(request: Request) {
        val (current, isDead) = synchronized(lock) { engine to dead }
        if (isDead) {
            Timber.w("BuiltInTor: tor stopped earlier, no node connects until the next launch")
            publish(request, BuiltInTor.State.Failed)
            return
        }
        if (current == null) {
            val started = runCatching {
                val port = pickPort(null)
                makeEngine().also { it.start(port, ::died) } to port
            }.onFailure { Timber.e(it, "BuiltInTor: start failed") }.getOrNull()
            if (started == null) {
                synchronized(lock) {
                    if (request.epoch != epoch) return
                    startFailed = true
                    stateFlow.value = BuiltInTor.State.Failed
                }
                return
            }
            synchronized(lock) {
                engine = started.first
                configuredPort = started.second
                networkOn = true
            }
            Timber.i("BuiltInTor: starting")
            watchBootstrap(started.first, request)
            return
        }
        if (!awaitControl(current)) {
            Timber.w("BuiltInTor: tor has no control connection")
            publish(request, BuiltInTor.State.Failed)
            return
        }
        if (synchronized(lock) { networkOn }) {
            // The off before this on waited for a send and never turned the network off: tor still listens on
            // its port, and its circuits are up.
            Timber.i("BuiltInTor: network still on")
            watchBootstrap(current, request)
            return
        }
        try {
            // Tor closed its listener while its network was off. Keep the port the wallet knows while it is
            // free; when another app took it, tor moves to a new one.
            val previous = synchronized(lock) { configuredPort }
            val port = pickPort(previous)
            current.setNetwork(enabled = true, socksPort = port.takeIf { it != previous })
            synchronized(lock) {
                configuredPort = port
                networkOn = true
            }
            Timber.i("BuiltInTor: network on")
        } catch (e: Exception) {
            Timber.e(e, "BuiltInTor: network on failed")
            publish(request, BuiltInTor.State.Failed)
            return
        }
        watchBootstrap(current, request)
    }

    private suspend fun turnOff() {
        val current = synchronized(lock) { engine } ?: return // Tor never ran in this process.
        // Off right after the first start: tor opens its control connection a moment later.
        if (!awaitControl(current)) return
        // Tor's network off cuts every stream at once. A send whose broadcast runs over tor would then fail
        // after the node may have taken it, and a retry pays twice. So tor keeps its network until the send
        // ends, bounded by wallet2's own commit timeout, as on iOS. Nothing new connects through tor meanwhile:
        // the route is direct already, and the stopping wallet opens no new connection (the kit's CommitGate).
        // An on during the wait cancels it (collectLatest), and the network stays on.
        if (sendsInFlight.value > 0) {
            Timber.i("BuiltInTor: network off once the send in flight ends")
            val ended = withTimeoutOrNull(sendWaitMs) { sendsInFlight.first { it == 0 } } != null
            if (!ended) Timber.w("BuiltInTor: the send did not end in %d ms", sendWaitMs)
        }
        try {
            synchronized(lock) { networkOn = false }
            current.setNetwork(enabled = false)
            Timber.i("BuiltInTor: network off")
        } catch (e: Exception) {
            // The route is direct already, as the user chose. Tor's own relay connections stay up.
            Timber.e(e, "BuiltInTor: network off failed")
        }
    }

    /** True once tor's control connection is open; false when tor stopped or it did not open in time. */
    private suspend fun awaitControl(engine: TorEngine): Boolean {
        val deadline = now() + controlWaitMs
        while (true) {
            if (synchronized(lock) { dead }) return false
            if (engine.controlReady) return true
            if (now() > deadline) return false
            delay(CONTROL_POLL_MS.coerceAtMost(pollMs))
        }
    }

    private suspend fun watchBootstrap(engine: TorEngine, request: Request) {
        val started = now()
        var lastTry = started
        var progress = 0
        while (true) {
            if (engine.controlReady) {
                engine.bootstrapProgress()?.let { progress = maxOf(progress, it) }
                if (progress >= 100) {
                    if (engine.circuitEstablished()) {
                        // Only the port that tor itself reports listening on: never a port another app holds.
                        val port = engine.socksPort()
                        if (port != null) {
                            Timber.i("BuiltInTor: bootstrapped in %d ms", now() - started)
                            publish(request, BuiltInTor.State.Ready(port))
                            return
                        }
                    } else if (now() - lastTry > nudgeMs) {
                        // Bootstrapped, but no circuit that can go out. A slow guard can hold tor here for
                        // minutes. So can a stuck guard choice after the network comes back: when its first
                        // connections fail, tor marks its main guards down for 10 minutes and holds every new
                        // circuit behind an open onion-service circuit. Off closes them all; tor starts again.
                        lastTry = now()
                        Timber.w("BuiltInTor: no exit circuit after %d ms, turning the network off and on", lastTry - started)
                        runCatching { engine.setNetwork(enabled = false); engine.setNetwork(enabled = true) }
                            .onFailure { Timber.e(it, "BuiltInTor: network off and on failed") }
                    }
                }
            }
            val stalled = now() - started > stallMs
            publish(request, if (stalled) BuiltInTor.State.Failed else BuiltInTor.State.Starting(progress.coerceAtMost(99)))
            delay(pollMs)
        }
    }

    /** A state of [request], dropped once a newer request, an off or tor's end came. */
    private fun publish(request: Request, next: BuiltInTor.State) = synchronized(lock) {
        if (request.epoch != epoch || !wanted) return@synchronized
        if (dead && next !is BuiltInTor.State.Failed) return@synchronized
        stateFlow.value = next
    }

    /** Tor stopped by itself. It stays stopped: Tor on fails closed until the next launch. */
    private fun died(reason: String) = synchronized(lock) {
        if (dead) return@synchronized
        dead = true
        stoppedFlow.value = true
        Timber.w("BuiltInTor: tor stopped (%s), no node connects until the next launch", reason)
        if (wanted) stateFlow.value = BuiltInTor.State.Failed
        // Ends a bootstrap wait.
        requests.value = Request(on = wanted, epoch = ++epoch)
    }

    companion object {
        /** Tor still not bootstrapped after this long shows as failed (it keeps trying). */
        const val STALL_MS = 120_000L
        const val POLL_MS = 500L
        /** TorService gives tor 10 s to open its control socket, then reports an error. */
        const val CONTROL_WAIT_MS = 15_000L
        private const val CONTROL_POLL_MS = 100L
        /** After this long bootstrapped with no circuit, tor's network goes off and on again. */
        const val NUDGE_MS = 30_000L
        /** The longest wait for a send's broadcast before tor's network goes off: wallet2's 3.5 min commit timeout and a margin (iOS). */
        const val SEND_WAIT_MS = 240_000L
    }
}
