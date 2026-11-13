package one.monero.moneroone.core.network

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Tor inside the app (tor-android's [TorService], C tor in this process). [TorNetwork] turns it on while
 * built-in Tor is on and points every route at its SOCKS port once it has bootstrapped.
 *
 * Tor starts the first time it is on in this process and then stays in memory until the process ends:
 * Tor off turns its network off ([BuiltInTorMachine] has the rules). The service is never unbound, as
 * unbinding stops tor ([TorService.onDestroy] sends SHUTDOWN) and a stopped tor crashes the app.
 *
 * Tor's data stays app-private: the library keeps its DataDirectory in `app_TorService/data` and its
 * cached consensus in `cache/TorService`, so later starts are faster. It writes no log file. Its
 * control channel is a Unix socket in that private folder, which no other app can open.
 */
object BuiltInTor {
    sealed interface State {
        data object Off : State
        data class Starting(val progress: Int) : State
        data class Ready(val socksPort: Int) : State
        /**
         * Tor has not bootstrapped in [STALL_MS] (it keeps trying), or it stopped (no node connects until
         * the next launch).
         */
        data object Failed : State
    }

    /** Tor still not bootstrapped after this long shows as failed (it keeps trying). */
    internal const val STALL_MS = BuiltInTorMachine.STALL_MS

    @Volatile private var appContext: Context? = null
    @Volatile private var engine: ServiceTorEngine? = null

    private val machine = BuiltInTorMachine(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        makeEngine = { ServiceTorEngine(appContext ?: throw IOException("No app context for Tor")).also { engine = it } },
        pickPort = { previous -> TorRuntime.pickSocksPort(previous) },
        now = SystemClock::elapsedRealtime,
        sendsInFlight = io.horizontalsystems.monerokit.BroadcastsInFlight.count,
    )

    val state: StateFlow<State> = machine.state

    /** Tor stopped by itself: it gives no SOCKS port again in this process, and its old port is free. */
    val stopped: StateFlow<Boolean> = machine.stopped

    /** Turns Tor on: starts it the first time, else turns its network on. Never blocks. */
    fun start(context: Context) {
        appContext = context.applicationContext
        machine.start()
    }

    /** Turns Tor off: its network goes off and tor stays in memory. Never blocks. */
    fun stop() = machine.stop()

    /** After the network returns or the app comes to the front: try again a start that failed before tor ran. */
    fun retryIfStopped() = machine.retryIfStopped()

    /**
     * Before a retry: closes tor's circuits to [onion] that carry its streams (TorRuntime.joinedRendCircuits) and
     * that [circuits] names as stuck, so the next connection builds a new one. Tor puts every wallet stream to an
     * onion on one such circuit and never retires it when it stops carrying data. Only while tor is ready.
     * Returns how many it closed. Throws when tor does not answer.
     */
    internal fun closeStuckOnionCircuits(onion: String, circuits: OnionRetryCircuits): Int =
        if (state.value is State.Ready) engine?.closeStuckOnionCircuits(onion, circuits) ?: 0 else 0

    /** tor-android's [TorService], bound once and never unbound. */
    private class ServiceTorEngine(private val context: Context) : TorEngine {
        @Volatile private var service: TorService? = null
        private val control: TorControlConnection? get() = service?.torControlConnection

        override fun start(socksPort: Int, died: (reason: String) -> Unit) {
            TorService.getTorrc(context).writeText(TorRuntime.torrc(socksPort))
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when {
                        intent.action == TorService.ACTION_ERROR -> died("error")
                        intent.getStringExtra(TorService.EXTRA_STATUS) == TorService.STATUS_STOPPING -> died("stopping")
                    }
                }
            }
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    service = (binder as? TorService.LocalBinder)?.service
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                    died("service disconnected")
                }
            }
            val broadcasts = LocalBroadcastManager.getInstance(context)
            broadcasts.registerReceiver(receiver,
                IntentFilter(TorService.ACTION_STATUS).apply { addAction(TorService.ACTION_ERROR) })
            if (!context.bindService(Intent(context, TorService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                broadcasts.unregisterReceiver(receiver)
                throw IOException("TorService did not bind")
            }
        }

        override val controlReady: Boolean get() = control != null

        override fun setNetwork(enabled: Boolean, socksPort: Int?) {
            val control = control ?: throw IOException("Tor has no control connection")
            control.setConf(TorRuntime.networkSettings(enabled, socksPort))
        }

        override fun bootstrapProgress(): Int? =
            TorRuntime.bootstrapProgress(runCatching { control?.getInfo("status/bootstrap-phase") }.getOrNull())

        override fun socksPort(): Int? =
            TorRuntime.socksPort(runCatching { control?.getInfo("net/listeners/socks") }.getOrNull())

        override fun circuitEstablished(): Boolean =
            TorRuntime.circuitEstablished(runCatching { control?.getInfo("status/circuit-established") }.getOrNull()) &&
                TorRuntime.exitCircuitOpen(runCatching { control?.getInfo("circuit-status") }.getOrNull())

        fun closeStuckOnionCircuits(onion: String, circuits: OnionRetryCircuits): Int {
            val control = control ?: return 0
            val ids = circuits.toClose(TorRuntime.joinedRendCircuits(control.getInfo("circuit-status"), onion))
            // A circuit that closed meanwhile is gone already: tor answers "552 Unknown circuit".
            return ids.count { id -> runCatching { control.closeCircuit(id, false) }.isSuccess }
        }
    }
}

/** The parts of built-in Tor that need no Android service, kept apart so unit tests run them. */
internal object TorRuntime {
    /** Orbot's SOCKS port: built-in Tor never takes it, so both can run. */
    const val ORBOT_SOCKS_PORT = 9050

    /**
     * Tor's own settings (torrc). SOCKS on loopback only, at [socksPort]. No HTTP tunnel port, which
     * tor-android opens by default. No Log line: Tor writes no log file.
     */
    fun torrc(socksPort: Int): String = """
        SOCKSPort $TOR_LOOPBACK:$socksPort
        HTTPTunnelPort 0
        ClientOnly 1
        AvoidDiskWrites 1
        SafeLogging 1
    """.trimIndent() + "\n"

    /**
     * The SETCONF settings ("key value") that turn tor's network on or off. With [socksPort], tor's SOCKS
     * listener moves to that loopback port.
     */
    fun networkSettings(enabled: Boolean, socksPort: Int?): List<String> = buildList {
        if (socksPort != null) add("SOCKSPort $TOR_LOOPBACK:$socksPort")
        add("DisableNetwork ${if (enabled) 0 else 1}")
    }

    /** PROGRESS from Tor's reply to GETINFO status/bootstrap-phase, 0 to 100, or null. */
    fun bootstrapProgress(phase: String?): Int? =
        phase?.let { Regex("""\bPROGRESS=(\d{1,3})\b""").find(it) }?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)

    /** Tor's reply to GETINFO status/circuit-established: true only for "1". */
    fun circuitEstablished(reply: String?): Boolean = reply?.trim() == "1"

    /**
     * True when Tor's reply to GETINFO circuit-status has an open (BUILT) circuit to an exit: purpose GENERAL
     * or a linked conflux set, and not an internal or one-hop circuit. Onion-service circuits, circuits that
     * wait for a better guard (GUARD_WAIT) and circuits still in their build do not count.
     */
    fun exitCircuitOpen(circuitStatus: String?): Boolean = circuitStatus.orEmpty().lineSequence().any { line ->
        val fields = line.trim().split(' ')
        fields.size >= 3 && fields[1] == "BUILT" &&
            fields.any { it == "PURPOSE=GENERAL" || it == "PURPOSE=CONFLUX_LINKED" } &&
            fields.none { it.startsWith("BUILD_FLAGS=") && ("IS_INTERNAL" in it || "ONEHOP_TUNNEL" in it) }
    }

    /**
     * The ids of the circuits in Tor's reply to GETINFO circuit-status that carry streams to [onion] (with or
     * without ".onion"): purpose HS_CLIENT_REND, state HSCR_JOINED, REND_QUERY equal to [onion]. Circuits still
     * being set up (HSCR_CONNECTING, HSCR_ESTABLISHED_*) are not listed: those end or join by themselves.
     */
    fun joinedRendCircuits(circuitStatus: String?, onion: String): List<String> {
        val query = onion.trim().lowercase().removeSuffix(".onion")
        if (query.isEmpty()) return emptyList()
        return circuitStatus.orEmpty().lineSequence().map { it.trim().split(' ') }.filter { fields ->
            fields.size >= 3 && fields[0].isNotEmpty() && fields[0].all(Char::isDigit) &&
                "PURPOSE=HS_CLIENT_REND" in fields && "HS_STATE=HSCR_JOINED" in fields &&
                fields.any { it.equals("REND_QUERY=$query", ignoreCase = true) }
        }.map { it[0] }.toList()
    }

    /** The loopback port in Tor's reply to GETINFO net/listeners/socks ("127.0.0.1:43121", quoted), or null. */
    fun socksPort(listeners: String?): Int? = listeners?.split(' ', '\n')?.map { it.trim().trim('"') }
        ?.firstNotNullOfOrNull { listener ->
            if (!listener.startsWith("$TOR_LOOPBACK:")) null
            else listener.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }
        }

    /**
     * A free loopback port for Tor's SOCKS listener, picked at run time and never [ORBOT_SOCKS_PORT].
     * [previous] is kept while it is free, so Tor on again keeps the address the wallet knows.
     */
    fun pickSocksPort(
        previous: Int?,
        isFree: (Int) -> Boolean = ::loopbackPortIsFree,
        ephemeral: () -> Int = ::ephemeralLoopbackPort,
    ): Int {
        if (previous != null && previous != ORBOT_SOCKS_PORT && previous in 1024..65535 && isFree(previous)) return previous
        repeat(20) {
            val port = ephemeral()
            if (port != ORBOT_SOCKS_PORT && port in 1024..65535) return port
        }
        throw IOException("No free port for Tor")
    }

    private fun loopbackPortIsFree(port: Int): Boolean =
        runCatching { ServerSocket(port, 1, InetAddress.getByName(TOR_LOOPBACK)).close() }.isSuccess

    private fun ephemeralLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName(TOR_LOOPBACK)).use { it.localPort }
}

/**
 * Which of a node's joined onion circuits to close before a retry or a session restart (N8). The first step
 * after a success closes them all: the try that failed used them. A later step in a row closes only the ones
 * that were already joined at the step before (two failed tries on one circuit). One that joined since stays:
 * after a slow rendezvous it can be a new, working circuit (FX1). [succeeded] (Synced or a height move) starts
 * over. One per kit.
 */
internal class OnionRetryCircuits {
    private var inARow = false
    private var joinedAtLastStep = emptySet<String>()

    /** The circuits of [joinedNow] (ids, TorRuntime.joinedRendCircuits) to close now. */
    @Synchronized fun toClose(joinedNow: List<String>): List<String> {
        val close = if (inARow) joinedNow.filter { it in joinedAtLastStep } else joinedNow
        joinedAtLastStep = joinedNow.toSet() - close.toSet()
        inARow = true
        return close
    }

    @Synchronized fun succeeded() {
        inARow = false
        joinedAtLastStep = emptySet()
    }
}
