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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.torproject.jni.TorService
import timber.log.Timber
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Tor inside the app (tor-android's [TorService], C tor in this process). [TorNetwork] starts it while
 * built-in Tor is on and points every route at its SOCKS port once it has bootstrapped.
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
        /** Tor stopped, or has not bootstrapped in [STALL_MS]. While it runs it keeps trying. */
        data object Failed : State
    }

    /** Tor still not bootstrapped after this long shows as failed (it keeps trying). */
    internal const val STALL_MS = 120_000L
    private const val POLL_MS = 500L
    private const val THREAD_EXIT_WAIT_MS = 15_000L
    private const val CONTROL_WAIT_MS = 10_000L
    private val RESTART_DELAYS_MS = longArrayOf(2_000L, 10_000L, 30_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFlow = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = stateFlow.asStateFlow()

    private var appContext: Context? = null
    private var wanted = false
    private var session: Session? = null
    private var opener: Job? = null
    private var lastPort: Int? = null
    private var restarts = 0

    /** Starts Tor, or does nothing while it runs or starts. */
    fun start(context: Context) = synchronized(this) {
        appContext = context.applicationContext
        wanted = true
        if (session != null || opener?.isActive == true) return@synchronized
        if (stateFlow.value !is State.Starting) stateFlow.value = State.Starting(0)
        opener = scope.launch { open() }
    }

    /** Stops Tor. */
    fun stop() = synchronized(this) {
        wanted = false
        restarts = 0
        opener?.cancel()
        opener = null
        session?.close()
        session = null
        stateFlow.value = State.Off
    }

    /** After the network returns or the app comes to the front: start again a Tor that stopped. */
    fun retryIfStopped() = synchronized(this) {
        val context = appContext ?: return@synchronized
        if (!wanted || session != null || opener?.isActive == true) return@synchronized
        restarts = 0
        start(context)
    }

    private suspend fun open() {
        // A Tor that is still shutting down shares this process: a second one may not run beside it.
        if (!awaitTorThreadExit()) {
            Timber.w("BuiltInTor: the previous Tor did not stop")
            synchronized(this) { if (wanted && session == null) stateFlow.value = State.Failed }
            return
        }
        synchronized(this) {
            val context = appContext
            if (!wanted || session != null || context == null) return
            try {
                val port = TorRuntime.pickSocksPort(lastPort).also { lastPort = it }
                TorService.getTorrc(context).writeText(TorRuntime.torrc(port))
                session = Session(context).also { it.bind() }
                Timber.i("BuiltInTor: starting")
            } catch (e: Exception) {
                Timber.e(e, "BuiltInTor: start failed")
                stateFlow.value = State.Failed
                scheduleRestart()
            }
        }
    }

    /** Tor's own thread ([TorService] names it "tor") has ended. */
    private suspend fun awaitTorThreadExit(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + THREAD_EXIT_WAIT_MS
        while (torThreadAlive()) {
            if (SystemClock.elapsedRealtime() > deadline) return false
            delay(100)
        }
        return true
    }

    private fun torThreadAlive(): Boolean {
        var group = Thread.currentThread().threadGroup
        while (group?.parent != null) group = group.parent
        val threads = arrayOfNulls<Thread>((group?.activeCount() ?: 0) * 2 + 16)
        val count = group?.enumerate(threads, true) ?: 0
        return (0 until count).any { threads[it]?.let { t -> t.name == "tor" && t.isAlive } == true }
    }

    private fun publish(owner: Session, next: State) = synchronized(this) {
        if (session === owner && stateFlow.value != next) stateFlow.value = next
    }

    /** Tor stopped by itself: report it and start again a few times. */
    private fun ended(owner: Session, reason: String) = synchronized(this) {
        if (session !== owner) return@synchronized
        Timber.w("BuiltInTor: Tor stopped (%s)", reason)
        owner.close()
        session = null
        stateFlow.value = State.Failed
        scheduleRestart()
    }

    /** The state stays Failed until the next run publishes progress. */
    private fun scheduleRestart() {
        val wait = RESTART_DELAYS_MS.getOrNull(restarts++) ?: return
        opener = scope.launch {
            delay(wait)
            synchronized(this@BuiltInTor) { if (!wanted || session != null) return@launch }
            open()
        }
    }

    /** One run of Tor: the service binding and the bootstrap watch. */
    private class Session(private val context: Context) {
        @Volatile private var service: TorService? = null
        @Volatile private var closed = false
        private var watcher: Job? = null

        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? TorService.LocalBinder)?.service
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                ended(this@Session, "service disconnected")
            }
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when {
                    intent.action == TorService.ACTION_ERROR -> ended(this@Session, "error")
                    intent.getStringExtra(TorService.EXTRA_STATUS) == TorService.STATUS_STOPPING ->
                        ended(this@Session, "stopping")
                }
            }
        }

        fun bind() {
            LocalBroadcastManager.getInstance(context).registerReceiver(receiver,
                IntentFilter(TorService.ACTION_STATUS).apply { addAction(TorService.ACTION_ERROR) })
            if (!context.bindService(Intent(context, TorService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                LocalBroadcastManager.getInstance(context).unregisterReceiver(receiver)
                throw IOException("TorService did not bind")
            }
            watcher = scope.launch { watch() }
        }

        private suspend fun watch() {
            val started = SystemClock.elapsedRealtime()
            var progress = 0
            while (!closed) {
                val control = service?.torControlConnection
                if (control != null) {
                    val phase = runCatching { control.getInfo("status/bootstrap-phase") }.getOrNull()
                    TorRuntime.bootstrapProgress(phase)?.let { progress = maxOf(progress, it) }
                    if (progress >= 100) {
                        // Only the port that Tor itself reports listening on: never a port another app holds.
                        val port = TorRuntime.socksPort(runCatching { control.getInfo("net/listeners/socks") }.getOrNull())
                        if (port != null) {
                            Timber.i("BuiltInTor: bootstrapped in %d ms", SystemClock.elapsedRealtime() - started)
                            synchronized(BuiltInTor) { if (session === this) restarts = 0 }
                            publish(this, State.Ready(port))
                            return
                        }
                    }
                }
                val stalled = SystemClock.elapsedRealtime() - started > STALL_MS
                publish(this, if (stalled) State.Failed else State.Starting(progress.coerceAtMost(99)))
                delay(POLL_MS)
            }
        }

        /** Unbinding stops Tor ([TorService.onDestroy] sends SHUTDOWN). */
        fun close() {
            if (closed) return
            closed = true
            watcher?.cancel()
            runCatching { LocalBroadcastManager.getInstance(context).unregisterReceiver(receiver) }
            scope.launch {
                // TorService can stop Tor only through its control socket: before that is open, an unbind
                // would leave Tor running with nothing to stop it.
                val deadline = SystemClock.elapsedRealtime() + CONTROL_WAIT_MS
                while (service != null && service?.torControlConnection == null &&
                    SystemClock.elapsedRealtime() < deadline) delay(100)
                withContext(Dispatchers.Main) { runCatching { context.unbindService(connection) } }
            }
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

    /** PROGRESS from Tor's reply to GETINFO status/bootstrap-phase, 0 to 100, or null. */
    fun bootstrapProgress(phase: String?): Int? =
        phase?.let { Regex("""\bPROGRESS=(\d{1,3})\b""").find(it) }?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)

    /** The loopback port in Tor's reply to GETINFO net/listeners/socks ("127.0.0.1:43121", quoted), or null. */
    fun socksPort(listeners: String?): Int? = listeners?.split(' ', '\n')?.map { it.trim().trim('"') }
        ?.firstNotNullOfOrNull { listener ->
            if (!listener.startsWith("$TOR_LOOPBACK:")) null
            else listener.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }
        }

    /**
     * A free loopback port for Tor's SOCKS listener, picked at run time and never [ORBOT_SOCKS_PORT].
     * [previous] is kept while it is free, so a restart of Tor keeps the address the wallet knows.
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
