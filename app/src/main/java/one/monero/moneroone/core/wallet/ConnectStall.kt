package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.SyncState

/**
 * A wallet whose kit stays in Connecting (not waiting for another kit) while its node sends no data has had
 * no answer from its node: the ladder stands on its 2nd dot, "Reaching node...".
 *
 * wallet2 reports nothing while a request waits. On a node that never answers, the kit's start waits 20 s
 * for TLS and then up to 3.5 min for the plain RPC. On a node whose answers stop after the first bytes,
 * refresh waits 3.5 min per try, four tries. Failover and SyncRecovery act on NotSynced only, so the
 * wallet stood on "Reaching node..." for minutes on each node (1.1.0 (22) reports, 2026-11). iOS ends
 * the same wait after 30 s (MoneroKit.Swift SyncStateManager.connectTimeout).
 *
 * Connecting alone is not silence. The kit leaves it only at a new block, and on each open wallet2's first
 * refresh pulls again up to 1023 blocks the wallet already has (it asks an untrusted node from the last
 * 1024-block boundary), which report no new block. Over Tor that took 4 min with data flowing (QA,
 * 2026-11-06). So the count runs only while wallet2's own node connection reads less than
 * [MIN_PROGRESS_BYTES] ([MoneroKit.bytesReceived]); more data starts it again.
 *
 * After the time limit the wallet shows the node error ([error]) and fails over, as for a start that
 * failed. With no failover (a node the user picked, or every default tried), the session restarts on the
 * same node and route instead ([recovery]), and the count starts again ([rearm]): wallet2 would wait out
 * its 3.5 min RPC timeout on the stalled stream (a frozen Tor stream to HashVault, QA 2026-11-10).
 * The time counts only while the phone is online: offline, the ladder shows "No network".
 */
internal class ConnectStall(private val timeoutMs: Long) {

    /** Start of the current time with no data. */
    private var since: Long? = null

    /** Bytes received at the last data seen; null before an open wallet has reported a count. */
    private var mark: Long? = null

    private var reported = false

    /**
     * True once per silent wait: the kit has reported [state] Connecting, while [online], and wallet2 has
     * read less than [MIN_PROGRESS_BYTES] from the node ([bytesReceived], null when no wallet is open) for
     * [timeoutMs] at [nowMs]. Any other state, and a time offline, starts the count again. So does data
     * from the node, which also allows a new report after a later silence.
     */
    fun check(state: SyncState, online: Boolean, bytesReceived: Long?, nowMs: Long): Boolean {
        if (!online || state !is SyncState.Connecting || state.waiting) {
            since = null
            mark = null
            reported = false
            return false
        }
        val start = since
        if (start == null) {
            since = nowMs
            mark = bytesReceived
            return false
        }
        if (bytesReceived != null) {
            // No count before, or a count below the last one (a new open of the wallet): it started from 0.
            val from = mark?.takeIf { bytesReceived >= it } ?: 0L
            mark = from
            if (bytesReceived - from >= MIN_PROGRESS_BYTES) {
                since = nowMs
                mark = bytesReceived
                reported = false
                return false
            }
        }
        if (reported || nowMs - start < timeoutMs) return false
        reported = true
        return true
    }

    /**
     * The report at [nowMs] restarted the session, or a restart waits ([Recovery.WAIT]): a silence that goes
     * on from [nowMs] is reported again after the full time limit.
     */
    fun rearm(nowMs: Long) {
        since = nowMs
        reported = false
    }

    /** What follows a report: the wallet moves to another node, its session restarts, or that waits. */
    enum class Recovery { FAILOVER, RESTART, WAIT }

    companion object {
        /** iOS waits 30 s. A node change follows here, so a slow first answer gets more time. */
        const val DIRECT_TIMEOUT_MS = 60_000L

        /** Through a proxy (Tor) the first answer takes longer. */
        const val PROXY_TIMEOUT_MS = 120_000L

        const val CHECK_INTERVAL_MS = 5_000L

        /**
         * Data that counts as an answer: one full read of wallet2's 16 KB buffer. wallet2 keeps a request
         * open while each read brings a byte, so a node that trickles less than this per time limit
         * (0.27 KB/s direct) still ends the wait; no sync can move at that rate.
         */
        const val MIN_PROGRESS_BYTES = 16L * 1024

        const val MESSAGE = "No answer from the node"

        fun timeoutMs(proxied: Boolean): Long = if (proxied) PROXY_TIMEOUT_MS else DIRECT_TIMEOUT_MS

        /**
         * After a report: a [failover] moves to another node. Otherwise the session restarts on the same node
         * and route, but not while a broadcast is in flight ([broadcastsInFlight], a stop waits for it and a
         * cut could hide a send the node took) or while built-in Tor is not ready ([waitsForTor]): those wait
         * for the next report.
         */
        fun recovery(failover: Boolean, waitsForTor: Boolean, broadcastsInFlight: Int): Recovery = when {
            failover -> Recovery.FAILOVER
            waitsForTor || broadcastsInFlight > 0 -> Recovery.WAIT
            else -> Recovery.RESTART
        }

        /** The node error after a stall: a resume opens the wallet again and failover may move on (SyncRecovery). */
        fun error(): SyncState.NotSynced = SyncState.NotSynced(MoneroKit.SyncError.StartError(MESSAGE))
    }
}
