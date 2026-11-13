package one.monero.moneroone.core.node

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * The sync error's login check (NodeBenchmark.checkLogin, its probe) on a custom https node with monerod's kind of
 * self-signed certificate: as iOS NodeLoginProbe, it gets the node's answer about the login over TLS, and
 * never sends a byte in plain text.
 */
class NodeBenchmarkLoginTlsTest {

    private lateinit var node: FakeTlsNode

    @Before fun start() { node = FakeTlsNode() }

    @After fun stop() { node.close() }

    /** checkLogin's request on a direct client (TorNetwork needs the app's settings). */
    private fun login(credentials: NodeCredentials?, trustPresented: Boolean = true): Long =
        runCatching {
            NodeBenchmark.probe(OkHttpClient(), node.uri, credentials, tls = true, plainRetry = false, trustPresented = trustPresented)
        }.getOrDefault(NodeBenchmark.UNREACHABLE)

    @Test fun aRejectedLoginIsReportedOverTls() {
        assertEquals(NodeBenchmark.UNAUTHORIZED, login(NodeCredentials("wrong", "pw")))
        assertEquals("plain connections", 0, node.plain.get())
        assertTrue("the login went over TLS", node.requests.any { it.authorized })
    }

    @Test fun anAcceptedLoginAnswersOverTls() {
        val result = login(NodeCredentials(FakeTlsNode.USER, "pw"))
        assertTrue("latency, got $result", result >= 0)
        assertEquals("plain connections", 0, node.plain.get())
    }

    @Test fun noLoginStillGetsTheNodesAnswer() {
        assertEquals(NodeBenchmark.UNAUTHORIZED, login(null))
        assertEquals("plain connections", 0, node.plain.get())
    }

    @Test fun withoutTrustingThePresentedCertificateNothingIsSent() {
        assertEquals(NodeBenchmark.UNREACHABLE, login(NodeCredentials("wrong", "pw"), trustPresented = false))
        assertEquals("plain connections", 0, node.plain.get())
        assertTrue("no request reached the node", node.requests.isEmpty())
    }

    @Test fun onlyNodesThatRequireVerifiedTlsKeepTheVerifiedCheck() {
        assertFalse(NodeBenchmark.loginTrustsPresented("node.monero.one:443", tls = true))
        assertFalse(NodeBenchmark.loginTrustsPresented("us.node.monero.one:18089", tls = true))
        assertTrue(NodeBenchmark.loginTrustsPresented("my-node.example:18089", tls = true))
        assertTrue(NodeBenchmark.loginTrustsPresented("nodes.hashvault.pro:443", tls = true))
    }

    /**
     * A fake monerod RPC with --rpc-login over TLS (a self-signed certificate that names no host). It counts
     * plain-text connections it gets. Every request gets 401 with a Digest challenge, except one that logs in as [USER].
     */
    /** As [NodeBenchmark.measure] maps it: an exception is "no answer". An Error would end the app, so it is not caught. */
    private fun probed(uri: String, credentials: NodeCredentials?): Long = try {
        NodeBenchmark.probe(OkHttpClient(), uri, credentials, tls = true, plainRetry = false, trustPresented = true)
    } catch (e: Exception) {
        NodeBenchmark.UNREACHABLE
    }

    // DI1 (iOS: a saved node with port 180891 crashed Remote Node). A saved node is not checked again when
    // it is read, so the check itself must refuse a bad port: no answer, and no connection to another port.
    @Test fun aSavedNodeWithABadPortGetsNoAnswerAndNoConnection() {
        val host = node.uri.substringBeforeLast(':')
        listOf("180891", "65536", "0", "-1", "abc", "99999999999999999999").forEach { port ->
            assertEquals(port, NodeBenchmark.UNREACHABLE, probed("$host:$port", null))
        }
        assertTrue("nothing reached the node", node.requests.isEmpty())
        assertEquals("plain connections", 0, node.plain.get())
    }

    // DI2 (iOS: a reply with Content-Length 9223372036854775807 crashed the login check). The check reads the
    // status and the challenge, never the body: a wrong length costs at most the answer.
    @Test fun aReplyWithAHugeOrNegativeContentLengthDoesNotBreakTheLoginCheck() {
        listOf("9223372036854775807", "99999999999999999999", "-1", "-9223372036854775808", "abc").forEach { length ->
            node.contentLength = length
            val refused = probed(node.uri, NodeCredentials("wrong", "pw"))
            assertTrue("$length: $refused", refused == NodeBenchmark.UNAUTHORIZED || refused == NodeBenchmark.UNREACHABLE)
            val accepted = probed(node.uri, NodeCredentials(FakeTlsNode.USER, "pw"))
            assertTrue("$length: $accepted", accepted >= 0 || accepted == NodeBenchmark.UNREACHABLE)
        }
    }

    private class FakeTlsNode : AutoCloseable {
        class Seen(val authorized: Boolean)

        val plain = AtomicInteger()
        /** When set: the Content-Length of each reply, as a broken or hostile node sends it. */
        @Volatile var contentLength: String? = null
        val requests: MutableList<Seen> = Collections.synchronizedList(mutableListOf())
        private val context = SSLContext.getInstance("TLS").apply {
            val store = KeyStore.getInstance("PKCS12")
            FakeTlsNode::class.java.getResourceAsStream("/tls/selfsigned-node.p12")!!.use { store.load(it, PASSWORD) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASSWORD) }
            init(keys.keyManagers, null, null)
        }
        private val server: ServerSocket =
            context.serverSocketFactory.createServerSocket(0, 20, InetAddress.getLoopbackAddress())
        val uri: String get() = "${InetAddress.getLoopbackAddress().hostAddress}:${server.localPort}"
        private val thread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread { serve(socket) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }

        private fun serve(socket: Socket) = (socket as SSLSocket).use {
            socket.soTimeout = 10_000
            try {
                socket.startHandshake()
            } catch (e: SSLException) {
                // Plain HTTP on the TLS port: "Unsupported or unrecognized SSL message" (plaintext).
                val message = e.message.orEmpty().lowercase()
                if ("unrecognized ssl message" in message || "plaintext" in message) plain.incrementAndGet()
                return@use
            }
            runCatching { answer(socket) }
        }

        private fun answer(socket: SSLSocket) {
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val output = socket.getOutputStream()
            while (true) {
                val head = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                if (head.isEmpty()) return
                val authorization = head.firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }
                requests += Seen(authorization != null)
                val reply = if (authorization?.contains("username=\"$USER\"") == true) {
                    "HTTP/1.1 200 OK\r\nContent-Length: ${contentLength ?: "2"}\r\n\r\n{}"
                } else {
                    "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Digest qop=\"auth\",algorithm=MD5," +
                        "realm=\"monero-rpc\",nonce=\"abc123\",stale=false\r\nContent-Length: ${contentLength ?: "0"}\r\n\r\n"
                }
                output.write(reply.toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }
        }

        override fun close() {
            server.close()
            thread.join(1_000)
        }

        companion object {
            const val USER = "good"
            private val PASSWORD = "test".toCharArray()
        }
    }
}
