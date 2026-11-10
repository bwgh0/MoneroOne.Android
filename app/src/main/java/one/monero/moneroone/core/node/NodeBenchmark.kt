package one.monero.moneroone.core.node

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import one.monero.moneroone.core.network.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import one.monero.moneroone.core.wallet.DefaultNodes
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.cert.CertPathValidatorException
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Latency probe for the node list, credential-aware. */
object NodeBenchmark {
    const val UNREACHABLE = -1L
    const val UNAUTHORIZED = -2L
    private const val PATH = "/get_info"

    /**
     * Round-trip time of GET /get_info in ms, [UNREACHABLE] when the node does
     * not answer HTTP 200, [UNAUTHORIZED] when it demands RPC credentials that
     * are missing or rejected. Only 200 counts: a node answering 403 (e.g. a
     * CDN or restricted proxy in front) is not usable by wallet2 RPC, and
     * auto-select must never save a node the wallet layer can't talk to.
     * For an authenticated node the timed request is the authenticated one,
     * which is what every wallet RPC after the first costs. A [tls] node is
     * timed over https, as on iOS. [plainRetry] false: a [tls] node whose
     * certificate Android does not trust gets no plain-HTTP retry. [trustPresented]
     * true: such a node is asked again over TLS that trusts only the certificate
     * it presented (iOS NodeLoginProbe accepts it), else it counts as
     * [UNREACHABLE] (no answer about its login).
     */
    suspend fun measure(
        uri: String,
        credentials: NodeCredentials?,
        route: TorConfig = TorNetwork.current,
        tls: Boolean = DefaultNodes.isTls(uri),
        plainRetry: Boolean = true,
        trustPresented: Boolean = false,
    ): Long = withContext(Dispatchers.IO) {
        val onion = isOnionNode(uri)
        if (onion && !route.enabled) return@withContext UNREACHABLE
        try {
            // monerod (epee) keeps the digest nonce per TCP connection, so the answer must travel on the
            // socket that got the challenge: TorNetwork clients pool one connection.
            TorNetwork.withClient(route, directTimeoutSeconds = 5) { routed ->
                val start = System.currentTimeMillis()
                var streamOpened = UNREACHABLE
                // Tor opens a stream to an onion service only after the service reached the node's port.
                val client = if (!onion) routed else routed.newBuilder().eventListener(object : EventListener() {
                    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                        if (streamOpened < 0) streamOpened = System.currentTimeMillis() - start
                    }
                }).build()
                probe(client, uri, credentials, tls, plainRetry, trustPresented) { e ->
                    // The Monero One onion services forward to TLS-only RPC. wallet2 reaches it with TLS
                    // autodetect; a plain HTTP check gets a closed stream. A timeout still counts as down.
                    if (streamOpened >= 0 && e !is InterruptedIOException) streamOpened else throw e
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            UNREACHABLE
        }
    }

    /**
     * The sync error's login check (NodeLoginCheck): GET /get_info with the login the wallet uses, over https
     * when the node is marked TLS ([tls]: a default's mark, the custom https:// mark or port 443). It never
     * goes out in plain text to a TLS node, so neither the request nor the digest answer can be read on the
     * way. A TLS node with a certificate Android does not trust (monerod's self-signed one) is asked again
     * over TLS that trusts only the certificate it presented, as iOS accepts it. wallet2 does not check that
     * certificate either (SSL autodetect), so the check sends nothing the wallet does not send. No trust-all
     * TrustManager: Google Play flags one. A node that requires verified TLS (node.monero.one and its
     * subdomains, DefaultNodes.requiresVerifiedTls) keeps the verified check: wallet2 accepts no other
     * certificate there, so the check accepts none either.
     */
    suspend fun checkLogin(uri: String, credentials: NodeCredentials?, tls: Boolean): Long =
        measure(uri, credentials, tls = tls, plainRetry = false, trustPresented = loginTrustsPresented(uri, tls))

    /** Whether [checkLogin] may trust the certificate a [tls] node presents: never for one that requires verified TLS. */
    internal fun loginTrustsPresented(uri: String, tls: Boolean): Boolean =
        !(tls && DefaultNodes.requiresVerifiedTls(uri, setOf(uri)))

    /**
     * GET /get_info on [client], with [credentials] when the node asks for a login. [onFailure] maps a failed
     * first request (default: throw it). A [tls] node with a certificate Android does not trust: see [measure].
     */
    internal fun probe(
        client: OkHttpClient,
        uri: String,
        credentials: NodeCredentials?,
        tls: Boolean,
        plainRetry: Boolean,
        trustPresented: Boolean,
        onFailure: (IOException) -> Long = { throw it },
    ): Long {
        val scheme = if (tls) "https" else "http"
        val url = "$scheme://$uri$PATH"
        val first = try {
            request(client, url, authorization = null)
        } catch (e: IOException) {
            if (tls && e.isCertificateFailure()) {
                if (trustPresented) return overPresentedCertificate(client, uri, credentials)
                // Many TLS nodes use the self-signed certificate monerod makes, which Android does
                // not trust. wallet2 never checks the certificate (SSL autodetect). The check here
                // keeps it, so such a node is timed over plain HTTP, as before it was marked TLS.
                if (plainRetry) return overPlainHttp(client, uri, credentials)
            }
            return onFailure(e)
        }
        return answer(client, url, first, credentials)
    }

    private class Reply(val code: Int, val millis: Long, val challenges: List<String>)

    /** The latency for the node's first reply, after the login when it asks for one. */
    private fun answer(client: OkHttpClient, url: String, first: Reply, credentials: NodeCredentials?): Long =
        when (first.code) {
            HttpURLConnection.HTTP_OK -> first.millis
            HttpURLConnection.HTTP_UNAUTHORIZED -> {
                val authorization = credentials?.let { login ->
                    first.challenges.firstNotNullOfOrNull { DigestAuth.authorization(it, "GET", PATH, login) }
                }
                if (authorization == null) {
                    UNAUTHORIZED
                } else {
                    val second = request(client, url, authorization)
                    when (second.code) {
                        HttpURLConnection.HTTP_OK -> second.millis
                        HttpURLConnection.HTTP_UNAUTHORIZED -> UNAUTHORIZED
                        else -> UNREACHABLE
                    }
                }
            }
            else -> UNREACHABLE
        }

    /**
     * Times a TLS node whose certificate Android does not trust over plain HTTP. This
     * retry never sends the login, because the user entered the node as TLS: a node
     * that asks for one counts as up, and the wallet checks the login when it connects.
     */
    private fun overPlainHttp(client: OkHttpClient, uri: String, credentials: NodeCredentials?): Long {
        val url = "http://$uri$PATH"
        val first = request(client, url, authorization = null)
        if (first.code == HttpURLConnection.HTTP_UNAUTHORIZED && credentials != null) return first.millis
        return answer(client, url, first, credentials = null)
    }

    /**
     * Asks a TLS node with a certificate Android does not trust over TLS that trusts only the certificate the
     * node presents in a first handshake, which sends no request. The second connection checks that the node
     * presents the same certificate. Nothing goes out in plain text.
     */
    private fun overPresentedCertificate(client: OkHttpClient, uri: String, credentials: NodeCredentials?): Long {
        val url = "https://$uri$PATH"
        val presented = presentedCertificate(client, url) ?: return UNREACHABLE
        val pinned = trustingOnly(client, presented)
        return answer(pinned, url, request(pinned, url, authorization = null), credentials)
    }

    /** The node's certificate, read in a handshake that never completes: no request goes out. */
    private fun presentedCertificate(client: OkHttpClient, url: String): X509Certificate? {
        val recorder = CertificateRecorder()
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(recorder), null) }
        val recording = client.newBuilder().sslSocketFactory(context.socketFactory, recorder).build()
        try {
            request(recording, url, authorization = null)
        } catch (_: IOException) {
            // Expected: the recorder refuses every certificate.
        }
        return recorder.certificate
    }

    /** A client whose TLS trusts [certificate] alone, for the host name too. */
    private fun trustingOnly(client: OkHttpClient, certificate: X509Certificate): OkHttpClient {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("node", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val trust = factory.trustManagers.filterIsInstance<X509TrustManager>().first()
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return client.newBuilder()
            .sslSocketFactory(context.socketFactory, trust)
            // monerod's certificate names no host. The trust manager above has checked the certificate; this
            // checks that it is the one the node presented.
            .hostnameVerifier { _, session ->
                runCatching { session.peerCertificates.firstOrNull() == certificate }.getOrDefault(false)
            }
            .build()
    }

    /** Keeps the server certificate it is shown and trusts none: every check throws. */
    private class CertificateRecorder : X509TrustManager {
        @Volatile var certificate: X509Certificate? = null

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("No client certificates")

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            certificate = chain?.firstOrNull()
            throw CertificateException("Certificate read only, never trusted")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun IOException.isCertificateFailure(): Boolean =
        this is SSLPeerUnverifiedException ||
            (this is SSLHandshakeException && generateSequence(cause) { it.cause }
                .any { it is CertificateException || it is CertPathValidatorException })

    private fun request(client: OkHttpClient, url: String, authorization: String?): Reply {
        val builder = Request.Builder().url(url).get()
        authorization?.let { builder.header("Authorization", it) }
        val start = System.currentTimeMillis()
        // Closing the body hands the connection back to the (one-slot) pool.
        client.newCall(builder.build()).execute().use { response: Response ->
            val millis = System.currentTimeMillis() - start
            return Reply(response.code, millis, response.headers("WWW-Authenticate"))
        }
    }
}
