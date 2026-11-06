package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.SyncState

/**
 * A wallet whose kit stays in Connecting (not waiting for another kit) has had no answer from its node:
 * the ladder stands on its 2nd dot, "Reaching node...".
 *
 * wallet2 reports nothing while a request waits. On a node that never answers, the kit's start waits 20 s
 * for TLS and then up to 3.5 min for the plain RPC. On a node whose answers stop after the first bytes,
 * refresh waits 3.5 min per try, four tries. Failover and SyncRecovery act on NotSynced only, so the
 * wallet stood on "Reaching node..." for minutes on each node (1.1.0 (22) reports, 2026-11). iOS ends
 * the same wait after 30 s (MoneroKit.Swift SyncStateManager.connectTimeout).
 *
 * After the time limit the wallet shows the node error ([error]) and fails over, as for a start that
 * failed. The time counts only while the phone is online: offline, the ladder shows "No network".
 */
internal class ConnectStall(private val timeoutMs: Long) {

    private var since: Long? = null
    private var reported = false

    /**
     * True once per wait: the kit has reported [state] Connecting, while [online], for [timeoutMs] at
     * [nowMs]. Any other state, and a time offline, starts the count again.
     */
    fun check(state: SyncState, online: Boolean, nowMs: Long): Boolean {
        if (!online || state !is SyncState.Connecting || state.waiting) {
            since = null
            reported = false
            return false
        }
        val start = since ?: nowMs.also { since = it }
        if (reported || nowMs - start < timeoutMs) return false
        reported = true
        return true
    }

    companion object {
        /** iOS waits 30 s. A node change follows here, so a slow first answer gets more time. */
        const val DIRECT_TIMEOUT_MS = 60_000L

        /** Through a proxy (Tor) the first answer takes longer. */
        const val PROXY_TIMEOUT_MS = 120_000L

        const val CHECK_INTERVAL_MS = 5_000L

        const val MESSAGE = "No answer from the node"

        fun timeoutMs(proxied: Boolean): Long = if (proxied) PROXY_TIMEOUT_MS else DIRECT_TIMEOUT_MS

        /** The node error after a stall: a resume opens the wallet again and failover may move on (SyncRecovery). */
        fun error(): SyncState.NotSynced = SyncState.NotSynced(MoneroKit.SyncError.StartError(MESSAGE))
    }
}
