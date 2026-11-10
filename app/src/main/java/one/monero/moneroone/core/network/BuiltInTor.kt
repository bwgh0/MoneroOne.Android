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

    private val machine = BuiltInTorMachine(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        makeEngine = { ServiceTorEngine(appContext ?: throw IOException("No app context for Tor")) },
        pickPort = { previous -> TorRuntime.pickSocksPort(previous) },
        now = SystemClock::elapsedRealtime,
        sendsInFlight = io.horizontalsystems.monerokit.BroadcastsInFlight.count,
    )

    val state: StateFlow<State> = machine.state

    /** Turns Tor on: starts it the first time, else turns its network on. Never blocks. */
    fun start(context: Context) {
        appContext = context.applicationContext
        machine.start()
    }

    /** Turns Tor off: its network goes off and tor stays in memory. Never blocks. */
    fun stop() = machine.stop()

    /** After the network returns or the app comes to the front: try again a start that failed before tor ran. */
    fun retryIfStopped() = machine.retryIfStopped()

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
