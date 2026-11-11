package one.monero.moneroone.core.network

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import one.monero.moneroone.core.util.NetworkMonitor
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * One saved route for wallet setup, node checks, prices, and background price workers. With built-in Tor
 * on, the route has no proxy until Tor has bootstrapped, and every connection fails until then.
 */
object TorNetwork {
    private var preferences: SharedPreferences? = null
    private var appContext: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clients = mutableSetOf<OkHttpClient>()
    private val configState = MutableStateFlow(TorConfig())
    val config = configState.asStateFlow()
    val current: TorConfig get() = configState.value

    /**
     * Loads the saved route, and starts built-in Tor when it is on (app launch, or a background worker
     * in a new process). Safe to call again: background workers call it too, as they can run first.
     */
    @Synchronized fun initialize(context: Context) {
        if (preferences != null) return
        val prefs = context.applicationContext.getSharedPreferences("monero_wallet", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("tor_enabled", false)
        val savedMode = prefs.getString("tor_mode", null)
        val mode = TorMode.migrated(savedMode, enabled)
        if (savedMode == null) prefs.edit().putString("tor_mode", mode.saved).commit()
        configState.value = TorConfig(enabled, prefs.getString("tor_proxy", DEFAULT_TOR_PROXY) ?: DEFAULT_TOR_PROXY, mode)
        appContext = context.applicationContext
        preferences = prefs
        scope.launch { BuiltInTor.state.collect(::builtInTorChanged) }
        scope.launch { NetworkMonitor.networkReturns.collect { BuiltInTor.retryIfStopped() } }
        applyBuiltInTor()
    }

    /** Built-in Tor bootstrapped, stopped or moved: the route follows its SOCKS port. */
    @Synchronized private fun builtInTorChanged(state: BuiltInTor.State) {
        val port = (state as? BuiltInTor.State.Ready)?.socksPort
        val config = configState.value
        val next = config.copy(builtInPort = port.takeIf { config.runsBuiltInTor })
        if (next == config) return
        configState.value = next
        cancelClients()
    }

    /** Built-in Tor's network is on while the saved route needs it, and off otherwise (tor stays in memory). */
    private fun applyBuiltInTor() {
        val context = appContext ?: return
        if (configState.value.runsBuiltInTor) BuiltInTor.start(context) else BuiltInTor.stop()
    }

    /** How long a background run waits for built-in Tor (WorkManager allows a run 10 minutes). */
    const val BACKGROUND_WAIT_MS = 90_000L

    /**
     * For background work: waits up to [timeoutMs] for the route to be usable. False means built-in Tor
     * has not bootstrapped in time: skip this run, never send it another way.
     */
    suspend fun awaitRoute(timeoutMs: Long): Boolean {
        if (!configState.value.waitsForTor) return true
        return withTimeoutOrNull(timeoutMs) { configState.first { !it.waitsForTor } } != null
    }

    /** The app came to the front: try again a built-in Tor start that failed before tor ran. */
    fun foregrounded() {
        if (configState.value.runsBuiltInTor) BuiltInTor.retryIfStopped()
    }

    /**
     * The route for a new connection. Before the saved setting is loaded, the default route is direct even
     * when Tor is on, so nothing may connect until then.
     */
    val route: TorConfig
        @Synchronized get() {
            if (preferences == null) throw IOException("Connection settings are not loaded")
            return configState.value
        }

    @Synchronized fun save(config: TorConfig) {
        require(!config.enabled || config.mode == TorMode.BuiltIn || parseProxyEndpoint(config.address) != null) {
            "Invalid Tor proxy address"
        }
        // Written at once: after a crash, a lost write would reopen the wallet on the old, maybe direct, route.
        preferences?.edit()?.putBoolean("tor_enabled", config.enabled)?.putString("tor_proxy", config.address)
            ?.putString("tor_mode", config.mode.saved)?.commit()
        // The port is Tor's, not the caller's: only a running, bootstrapped built-in Tor gives one.
        val port = (BuiltInTor.state.value as? BuiltInTor.State.Ready)?.socksPort
        configState.value = config.copy(builtInPort = port.takeIf { config.runsBuiltInTor })
        cancelClients()
        applyBuiltInTor()
    }

    /**
     * Switching routes cannot reuse a connection of the old one or accept its late response. The calls are
     * cancelled at once (no I/O: it closes the raw sockets). The idle connections close on an I/O thread:
     * closing a TLS connection writes close_notify, and [save] runs on the main thread. The short delay is
     * safe: no call on the new route uses an old client, and an old client's result is refused ([withClient]
     * makes a new client per call and checks the route before and after it; a tracked DoH client checks it
     * before each request).
     */
    private fun cancelClients() {
        val old = clients.toList()
        old.forEach { it.dispatcher.cancelAll() }
        if (old.isNotEmpty()) scope.launch(Dispatchers.IO) { old.forEach { it.connectionPool.evictAll() } }
    }

    /**
     * For a client built outside [withClient] (OpenAlias DoH): [save] cancels its calls. Pair with [untrack].
     */
    @Synchronized fun track(client: OkHttpClient) { clients += client }

    @Synchronized fun untrack(client: OkHttpClient) { clients -= client }

    /** Throws unless [route] is still the saved route: no new connection may use an old one. */
    fun ensureRoute(route: TorConfig) {
        if (route != this.route) throw IOException("Connection settings changed")
    }

    fun <T> withClient(route: TorConfig = current, directTimeoutSeconds: Long = 10, block: (OkHttpClient) -> T): T {
        val client = synchronized(this) {
            if (route != this.route) throw IOException("Connection settings changed")
            newClient(route, directTimeoutSeconds).also { clients += it }
        }
        try {
            val result = block(client)
            if (route != current) throw IOException("Connection settings changed")
            return result
        } finally {
            synchronized(this) { clients -= client }
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    internal fun newClient(route: TorConfig, directTimeoutSeconds: Long = 10): OkHttpClient {
        val timeout = if (route.enabled) 30L else directTimeoutSeconds
        return OkHttpClient.Builder()
            .proxy(route.javaProxy()) // Explicit SOCKS proxy: no ProxySelector/direct fallback.
            .apply {
                if (route.enabled) dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> =
                        throw UnknownHostException("Destination DNS must use the Tor proxy")
                })
            }
            .connectionPool(ConnectionPool(1, 30, TimeUnit.SECONDS))
            .connectTimeout(timeout, TimeUnit.SECONDS).readTimeout(timeout, TimeUnit.SECONDS)
            .writeTimeout(timeout, TimeUnit.SECONDS).callTimeout(timeout * 2, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
