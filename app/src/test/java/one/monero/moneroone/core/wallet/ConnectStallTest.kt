package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.MoneroKit.SyncError
import io.horizontalsystems.monerokit.SyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A kit that never hears from its node leaves "Reaching node..." for the node error (1.1.0 (22) reports). */
class ConnectStallTest {

    private val limit = ConnectStall.DIRECT_TIMEOUT_MS
    private val stall = ConnectStall(limit)
    private val reaching = SyncState.Connecting(waiting = false)

    @Test fun `a kit still reaching the node at the time limit has stalled, once`() {
        assertFalse(stall.check(reaching, online = true, nowMs = 0))
        assertFalse(stall.check(reaching, online = true, nowMs = limit - 1))
        assertTrue(stall.check(reaching, online = true, nowMs = limit))
        // The node error is up; the same wait is not reported again.
        assertFalse(stall.check(reaching, online = true, nowMs = limit + ConnectStall.CHECK_INTERVAL_MS))
        assertFalse(stall.check(reaching, online = true, nowMs = 10 * limit))
    }

    @Test fun `an answer from the node starts the count again`() {
        stall.check(reaching, online = true, nowMs = 0)
        assertFalse(stall.check(SyncState.Syncing(0.01, 1_000), online = true, nowMs = limit - 1))
        assertFalse(stall.check(reaching, online = true, nowMs = limit))
        assertFalse(stall.check(reaching, online = true, nowMs = 2 * limit - 1))
        assertTrue(stall.check(reaching, online = true, nowMs = 2 * limit))
    }

    @Test fun `a new wait after a reported one is reported again`() {
        stall.check(reaching, online = true, nowMs = 0)
        assertTrue(stall.check(reaching, online = true, nowMs = limit))
        stall.check(SyncState.NotSynced(SyncError.StartError("Wallet.Status: Status_Ok//ConnectionStatus_Disconnected")), online = true, nowMs = limit + 1)
        stall.check(reaching, online = true, nowMs = limit + 2)
        assertTrue(stall.check(reaching, online = true, nowMs = 2 * limit + 2))
    }

    @Test fun `a kit waiting for another kit, syncing, synced or stopped never stalls`() {
        for (state in listOf(
            SyncState.Connecting(waiting = true),
            SyncState.Syncing(0.5, 100),
            SyncState.Synced,
            SyncState.NotSynced(SyncError.NotStarted),
        )) {
            val stall = ConnectStall(limit)
            assertFalse(stall.check(state, online = true, nowMs = 0))
            assertFalse(state.toString(), stall.check(state, online = true, nowMs = 10 * limit))
        }
    }

    @Test fun `time offline does not count`() {
        stall.check(reaching, online = true, nowMs = 0)
        assertFalse(stall.check(reaching, online = false, nowMs = limit))
        assertFalse(stall.check(reaching, online = true, nowMs = limit + 1))
        assertFalse(stall.check(reaching, online = true, nowMs = 2 * limit))
        assertTrue(stall.check(reaching, online = true, nowMs = 2 * limit + 1))
    }

    @Test fun `the stall error is a node error that opens the wallet again on resume`() {
        val error = ConnectStall.error()
        assertEquals(ConnectStall.MESSAGE, error.error.message)
        assertTrue(SyncRecovery.reopens(error))
        assertFalse(SyncRecovery.isWalletLevel(error.error))
    }

    @Test fun `a proxy gets more time, and a direct node at least iOS's 30 s`() {
        assertTrue(ConnectStall.timeoutMs(proxied = true) > ConnectStall.timeoutMs(proxied = false))
        assertTrue(ConnectStall.timeoutMs(proxied = false) >= 30_000L)
    }
}
