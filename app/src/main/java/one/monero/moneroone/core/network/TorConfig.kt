package one.monero.moneroone.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

const val DEFAULT_TOR_PROXY = "127.0.0.1:9050"

data class ProxyEndpoint(val host: String, val port: Int) {
    val address: String get() = if (':' in host) "[$host]:$port" else "$host:$port"
    fun socketAddress() = InetSocketAddress(InetAddress.getByName(host), port)
}

/** Numeric proxy endpoints keep configuration and native wallet routing identical, without DNS. */
fun parseProxyEndpoint(input: String): ProxyEndpoint? {
    val raw = input.trim().removePrefix("socks5://").removePrefix("socks://")
    if (raw.any { it.isWhitespace() } || raw.any { it in "/@?#%" }) return null
    val host: String
    val portText: String
    if (raw.startsWith('[')) {
        val end = raw.indexOf(']')
        if (end < 2 || raw.getOrNull(end + 1) != ':') return null
        host = raw.substring(1, end)
        if (':' !in host || host.any { it !in "0123456789abcdefABCDEF:." }) return null
        if (runCatching { InetAddress.getByName(host) }.isFailure) return null
        portText = raw.substring(end + 2)
    } else {
        if (raw.count { it == ':' } != 1) return null
        val name = raw.substringBefore(':')
        host = if (name.equals("localhost", true)) "127.0.0.1" else name
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { p -> p.isEmpty() || p.any { it !in '0'..'9' } ||
                p.length > 3 || p.length > 1 && p.startsWith('0') || p.toIntOrNull() !in 0..255 }) return null
        portText = raw.substringAfter(':')
    }
    if (portText.isEmpty() || portText.any { it !in '0'..'9' }) return null
    val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return ProxyEndpoint(host, port)
}

/** Where Tor runs: inside the app ([BuiltIn], the default), or behind a SOCKS5 proxy such as Orbot ([Custom]). */
enum class TorMode(val saved: String) {
    BuiltIn("builtin"), Custom("custom");

    companion object {
        fun fromSaved(value: String?): TorMode? = entries.firstOrNull { it.saved == value }

        /**
         * The mode of a saved setting. Before built-in Tor, Tor on meant a SOCKS5 proxy (Orbot): such a
         * user keeps it. Everyone else, Tor on for the first time included, gets built-in Tor.
         */
        fun migrated(saved: String?, torEnabled: Boolean): TorMode =
            fromSaved(saved) ?: if (torEnabled) Custom else BuiltIn
    }
}

/** Built-in Tor listens on this address only. */
const val TOR_LOOPBACK = "127.0.0.1"

/**
 * The wallet kit's proxy while built-in Tor bootstraps: loopback port 9, which only root may listen on,
 * so no app can stand in for Tor there and every connection is refused. The kit opens the wallet offline
 * on it and is not started; it reopens on Tor's port once Tor is ready.
 */
const val TOR_PENDING_PROXY = "$TOR_LOOPBACK:9"

/**
 * The app's connection route. [address] is the Custom proxy, kept while another mode is on.
 * [builtInPort] is built-in Tor's SOCKS port once it has bootstrapped, else null: it is not saved.
 * [builtInStopped]: built-in Tor is on, and its tor stopped by itself. It gives no port again in this
 * process, and its old port is free for any app. Not saved.
 */
data class TorConfig(
    val enabled: Boolean = false,
    val address: String = DEFAULT_TOR_PROXY,
    val mode: TorMode = TorMode.BuiltIn,
    val builtInPort: Int? = null,
    val builtInStopped: Boolean = false,
) {
    /** Null only with Tor off. Tor on without a usable proxy throws: it never becomes direct. */
    fun endpoint(): ProxyEndpoint? = when {
        !enabled -> null
        mode == TorMode.Custom -> parseProxyEndpoint(address) ?: throw IOException("Invalid Tor proxy address")
        else -> builtInPort?.let { ProxyEndpoint(TOR_LOOPBACK, it) } ?: throw IOException("Tor is not ready")
    }
    val walletProxy: String get() = endpoint()?.address.orEmpty()
    fun javaProxy(): Proxy = endpoint()?.let { Proxy(Proxy.Type.SOCKS, it.socketAddress()) } ?: Proxy.NO_PROXY

    /** Built-in Tor is on and has not bootstrapped: nothing may connect yet. */
    val waitsForTor: Boolean get() = enabled && mode == TorMode.BuiltIn && builtInPort == null

    /** The wallet kit's proxy: [TOR_PENDING_PROXY] while built-in Tor bootstraps, else [walletProxy]. */
    val kitProxy: String get() = if (waitsForTor) TOR_PENDING_PROXY else walletProxy

    /** Built-in Tor must run for this setting. */
    val runsBuiltInTor: Boolean get() = enabled && mode == TorMode.BuiltIn

    /**
     * This route once built-in Tor reports its SOCKS [port] (null: not ready) and whether it [stopped] by
     * itself. A tor that stopped has no port, whatever its last state said. Another setting takes neither.
     */
    fun withBuiltInTor(port: Int?, stopped: Boolean): TorConfig =
        copy(builtInPort = port.takeIf { runsBuiltInTor && !stopped }, builtInStopped = stopped && runsBuiltInTor)
}

/**
 * Waits up to [timeoutMs] while built-in Tor bootstraps. False: it still is not ready. The route then has
 * no proxy and every connection on it fails; nothing may go another way.
 */
suspend fun StateFlow<TorConfig>.awaitUsable(timeoutMs: Long): Boolean {
    if (!value.waitsForTor) return true
    return withTimeoutOrNull(timeoutMs) { first { !it.waitsForTor } } != null
}

/**
 * True when a wallet kit made with [kitProxy] must not start on [route] (the saved route now; null when it
 * cannot be read): its connections would leave on another route than the user's. Use Tor turned on after
 * a kit was made on the direct route is the case that leaks. A SOCKS kit while built-in Tor restarts is not
 * stale: it has no direct path, and Tor may come back on its port. A SOCKS kit of a built-in Tor that
 * stopped by itself is stale: tor never listens on that port again, and another app can. Fails closed.
 */
fun kitRouteIsStale(kitProxy: String, route: TorConfig?): Boolean {
    if (route == null) return true
    val now = runCatching { route.kitProxy }.getOrNull() ?: return true
    if (now == kitProxy) return false
    return !(route.waitsForTor && !route.builtInStopped && kitProxy.isNotEmpty())
}

private fun nodeHost(uri: String): String = uri.substringAfterLast('@').substringBefore('/').substringBeforeLast(':')

fun isOnionNode(uri: String): Boolean = nodeHost(uri).endsWith(".onion", ignoreCase = true)

/**
 * The onion host of [node] when the wallet reaches it through built-in Tor on [route], else null: only then
 * can the app close tor's circuits to it (Orbot and a Custom proxy have no control channel in the app).
 */
fun builtInTorOnionHost(route: TorConfig?, node: String): String? =
    nodeHost(node).lowercase().takeIf { route?.runsBuiltInTor == true && isOnionNode(node) }
