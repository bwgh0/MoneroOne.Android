package one.monero.moneroone.core.network

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * A Tor toggle in Settings calls [TorNetwork.save] on the main thread. It must not close a TLS connection
 * there: the close writes close_notify, and Android kills the app (NetworkOnMainThreadException).
 * Needs the network (one HTTPS fetch).
 */
@RunWith(AndroidJUnit4::class)
class TorNetworkMainThreadTest {

    @Test
    fun saveOnMainThreadClosesIdleTlsConnectionOffIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        TorNetwork.initialize(instrumentation.targetContext)
        val client = OkHttpClient.Builder().connectionPool(ConnectionPool(1, 5, TimeUnit.MINUTES)).build()
        TorNetwork.track(client)
        try {
            client.newCall(Request.Builder().url(TLS_URL).build()).execute().use { it.body?.string() }
            assertEquals("one idle TLS connection before the save", 1, client.connectionPool.idleConnectionCount())

            var thrown: Throwable? = null
            instrumentation.runOnMainSync {
                try {
                    TorNetwork.save(TorNetwork.current)
                } catch (t: Throwable) {
                    thrown = t
                }
            }
            assertNull("save() on the main thread threw", thrown)

            // The old route's connection still closes, off the main thread.
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (client.connectionPool.connectionCount() > 0 && SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(20)
            }
            assertEquals("connections left after the save", 0, client.connectionPool.connectionCount())
        } finally {
            TorNetwork.untrack(client)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private companion object {
        const val TLS_URL = "https://monero.one/"
    }
}
