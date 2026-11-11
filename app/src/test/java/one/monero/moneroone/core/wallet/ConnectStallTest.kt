package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.MoneroKit.SyncError
import io.horizontalsystems.monerokit.SyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A kit that never hears from its node leaves "Reaching node..." for the node error (1.1.0 (22) reports).
 * A kit whose node sends data stays, also before the first block (wallet2's first refresh, QA 2026-11-06).
 */
class ConnectStallTest {

    private val limit = ConnectStall.DIRECT_TIMEOUT_MS
    private val step = ConnectStall.CHECK_INTERVAL_MS
    private val chunk = ConnectStall.MIN_PROGRESS_BYTES
    private val stall = ConnectStall(limit)
    private val reaching = SyncState.Connecting(waiting = false)

    private fun check(bytes: Long?, nowMs: Long, online: Boolean = true, state: SyncState = reaching) =
        stall.check(state, online, bytes, nowMs)

    @Test fun `a silent node ends the wait at the time limit, once`() {
        assertFalse(check(1_000, 0))
        assertFalse(check(1_000, limit - 1))
        assertTrue(check(1_000, limit))
        // The node error is up; the same wait is not reported again.
        assertFalse(check(1_000, limit + step))
        assertFalse(check(1_000, 10 * limit))
    }

    @Test fun `a wallet that is not open yet counts as silent`() {
        assertFalse(check(null, 0))
        assertFalse(check(null, limit - 1))
        assertTrue(check(null, limit))
    }

    @Test fun `a silent node ends the wait at the same time limits as before, direct and through a proxy`() {
        for (proxied in listOf(false, true)) {
            val timeout = ConnectStall.timeoutMs(proxied)
            val stall = ConnectStall(timeout)
            var t = 0L
            var ended: Long? = null
            while (t <= 3 * timeout && ended == null) {
                if (stall.check(reaching, online = true, bytesReceived = 512, nowMs = t)) ended = t
                t += step
            }
            assertEquals(timeout, ended)
        }
    }

    @Test fun `data from the node keeps the wait going, with no block for many time limits`() {
        // wallet2 pulls blocks the wallet has: about 1 MB/s, no new block, for 10 time limits.
        var bytes = 0L
        var t = 0L
        while (t <= 10 * limit) {
            assertFalse("at $t ms", check(bytes, t))
            bytes += 5 * 1024 * 1024
            t += step
        }
    }

    @Test fun `a slow node that sends a little in each check keeps the wait going`() {
        // 4 KB per 5 s check (0.8 KB/s): 16 KB come in every 20 s, well inside the limit.
        var bytes = 0L
        var t = 0L
        while (t <= 10 * limit) {
            assertFalse("at $t ms", check(bytes, t))
            bytes += 4 * 1024
            t += step
        }
    }

    @Test fun `data that stops ends the wait one time limit after the last data`() {
        var bytes = 0L
        var t = 0L
        while (t <= 3 * limit) {
            assertFalse(check(bytes, t))
            bytes += chunk
            t += step
        }
        bytes -= chunk
        val lastData = t - step
        // The node goes silent: the count runs from the last check that saw data.
        while (t < lastData + limit) {
            assertFalse("at $t ms", check(bytes, t))
            t += step
        }
        assertTrue(check(bytes, lastData + limit))
    }

    @Test fun `a trickle under the minimum per time limit ends the wait`() {
        // 1 KB per check: 12 KB in a minute, below one 16 KB read.
        var bytes = 0L
        var t = 0L
        var ended: Long? = null
        while (t <= 3 * limit && ended == null) {
            if (check(bytes, t)) ended = t
            bytes += 1024
            t += step
        }
        assertEquals(limit, ended)
    }

    @Test fun `data after a reported silence allows a new report after the next silence`() {
        assertFalse(check(0, 0))
        assertTrue(check(0, limit))
        assertFalse(check(chunk, limit + step))
        assertFalse(check(chunk, 2 * limit + step - 1))
        assertTrue(check(chunk, 2 * limit + step))
    }

    @Test fun `a count that starts again from 0 at a new open is data once it grows`() {
        assertFalse(check(10 * chunk, 0))
        // The wallet closed and opened again: its count restarted and is still under one read.
        assertFalse(check(null, step))
        assertFalse(check(1_000, 2 * step))
        // It grew by a full read since the new open: the count starts again.
        assertFalse(check(chunk + 1_000, 3 * step))
        assertFalse(check(chunk + 1_000, 3 * step + limit - 1))
        assertTrue(check(chunk + 1_000, 3 * step + limit))
    }

    @Test fun `an answer from the node starts the count again`() {
        check(0, 0)
        assertFalse(check(0, limit - 1, state = SyncState.Syncing(0.01, 1_000)))
        assertFalse(check(0, limit))
        assertFalse(check(0, 2 * limit - 1))
        assertTrue(check(0, 2 * limit))
    }

    @Test fun `a new wait after a reported one is reported again`() {
        check(0, 0)
        assertTrue(check(0, limit))
        check(0, limit + 1, state = SyncState.NotSynced(SyncError.StartError("Wallet.Status: Status_Ok//ConnectionStatus_Disconnected")))
        check(0, limit + 2)
        assertTrue(check(0, 2 * limit + 2))
    }

    @Test fun `a kit waiting for another kit, syncing, synced or stopped never stalls`() {
        for (state in listOf(
            SyncState.Connecting(waiting = true),
            SyncState.Syncing(0.5, 100),
            SyncState.Synced,
            SyncState.NotSynced(SyncError.NotStarted),
        )) {
            val stall = ConnectStall(limit)
            assertFalse(stall.check(state, online = true, bytesReceived = 0, nowMs = 0))
            assertFalse(state.toString(), stall.check(state, online = true, bytesReceived = 0, nowMs = 10 * limit))
        }
    }

    @Test fun `time offline does not count`() {
        check(0, 0)
        assertFalse(check(0, limit, online = false))
        assertFalse(check(0, limit + 1))
        assertFalse(check(0, 2 * limit))
        assertTrue(check(0, 2 * limit + 1))
    }

    @Test fun `offline resets a reported wait and the byte mark`() {
        check(0, 0)
        assertTrue(check(0, limit))
        assertFalse(check(0, limit + step, online = false))
        // Back online: a new wait, measured from the count at its start (the bytes before it are not new).
        val back = limit + 2 * step
        assertFalse(check(5 * chunk, back))
        assertFalse(check(5 * chunk, back + step))
        assertFalse(check(5 * chunk, back + limit - 1))
        assertTrue(check(5 * chunk, back + limit))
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

    // A stalled stream to a node the user picked (no failover): the session restarts, and a silence after
    // the restart gets a 2nd restart one time limit later (QA 2026-11-10, HashVault over Tor).
    @Test fun `after a restart the same silence is reported again one time limit later`() {
        check(378_000, 0)
        assertTrue(check(378_000, limit))
        stall.rearm(limit)
        assertFalse(check(378_000, limit + step))
        assertFalse(check(378_000, 2 * limit - 1))
        assertTrue(check(378_000, 2 * limit))
        assertFalse(check(378_000, 2 * limit + step))
    }

    @Test fun `data from the new session after a restart keeps the wait going`() {
        check(378_000, 0)
        assertTrue(check(378_000, limit))
        stall.rearm(limit)
        // The new session's count starts again from 0 and its node answers.
        assertFalse(check(2 * chunk, limit + step))
        assertFalse(check(2 * chunk, 2 * limit))
        assertFalse(check(2 * chunk, 2 * limit + step - 1))
        assertTrue(check(2 * chunk, limit + step + limit))
    }

    @Test fun `a failover moves to another node, else the session restarts on the same one`() {
        assertEquals(ConnectStall.Recovery.FAILOVER, ConnectStall.recovery(failover = true, waitsForTor = false, broadcastsInFlight = 0))
        assertEquals(ConnectStall.Recovery.FAILOVER, ConnectStall.recovery(failover = true, waitsForTor = true, broadcastsInFlight = 1))
        assertEquals(ConnectStall.Recovery.RESTART, ConnectStall.recovery(failover = false, waitsForTor = false, broadcastsInFlight = 0))
    }

    @Test fun `no restart while a broadcast is in flight or Tor is not ready, it waits for the next report`() {
        assertEquals(ConnectStall.Recovery.WAIT, ConnectStall.recovery(failover = false, waitsForTor = false, broadcastsInFlight = 1))
        assertEquals(ConnectStall.Recovery.WAIT, ConnectStall.recovery(failover = false, waitsForTor = true, broadcastsInFlight = 0))
        // The wait re-arms: the next silence after it is reported again.
        check(0, 0)
        assertTrue(check(0, limit))
        stall.rearm(limit)
        assertTrue(check(0, 2 * limit))
    }
}
