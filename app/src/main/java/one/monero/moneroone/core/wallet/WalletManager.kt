package one.monero.moneroone.core.wallet

import android.content.Context
import io.horizontalsystems.monerokit.Balance
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.SyncState
import io.horizontalsystems.monerokit.model.NetworkType
import io.horizontalsystems.monerokit.model.TransactionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import one.monero.moneroone.core.node.NodeCredentialStore
import one.monero.moneroone.core.node.NodeCredentials
import one.monero.moneroone.core.util.NetworkMonitor
import timber.log.Timber

/**
 * Singleton that owns the one running MoneroKit instance (KitManager allows a
 * single running kit process-wide), shared by WalletViewModel and
 * WalletSyncService.
 *
 * Multi-wallet rules:
 *  - [currentWalletId] tracks which cache id the kit was opened for, so the
 *    caller can tell whether the running kit belongs to the active wallet.
 *  - Collectors are cancelled and flows reset on every (re)initialize so a
 *    replaced kit can never republish stale data into the new wallet's UI
 *    (the old observeKit leak).
 */
object WalletManager {

    /** Back from the background at least this long: the node connection is started fresh. */
    const val RECYCLE_AFTER_BACKGROUND_S = 30L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observeJobs: List<Job> = emptyList()

    init {
        // A connection opened on the previous network is dead after a switch (Wi-Fi <-> cellular).
        scope.launch {
            NetworkMonitor.networkChanges.collect { recycleConnection("default network changed") }
        }
    }

    /** In-flight fire-and-forget stop (see [stop]); joined before any start/reopen. */
    private var pendingStop: Job? = null

    var kit: MoneroKit? = null
        private set

    /** Cache id (walletId) the current kit was opened with, null when no kit. */
    var currentWalletId: String? = null
        private set

    /** Bare node URI and login the current kit was opened with, null when no kit. */
    private var currentNode: Pair<String, NodeCredentials?>? = null

    /** The proxy the current kit was opened with ("" direct), null when no kit. */
    var kitProxy: String? = null
        private set

    /** The current kit was opened while built-in Tor bootstrapped: it may not start, it reopens on Tor's port. */
    val kitWaitsForTor: Boolean get() = kit != null && kitProxy == one.monero.moneroone.core.network.TOR_PENDING_PROXY

    /**
     * The bare node URI and login [kit] was opened with, or null when [kit] is no longer the running kit.
     * The saved node setting can already name another node while this kit still runs on its own.
     */
    fun nodeOf(kit: MoneroKit): Pair<String, NodeCredentials?>? = currentNode.takeIf { kit === this.kit }

    private val _syncStateFlow = MutableStateFlow<SyncState>(
        SyncState.NotSynced(MoneroKit.SyncError.NotStarted)
    )
    val syncStateFlow: StateFlow<SyncState> = _syncStateFlow.asStateFlow()

    private val _balanceFlow = MutableStateFlow(Balance(0, 0))
    val balanceFlow: StateFlow<Balance> = _balanceFlow.asStateFlow()

    private val _transactionsFlow = MutableStateFlow<List<TransactionInfo>>(emptyList())
    val transactionsFlow: StateFlow<List<TransactionInfo>> = _transactionsFlow.asStateFlow()

    /**
     * Create a new MoneroKit instance and wire up flow observers.
     * Any previously held kit is fully stopped (awaited) first.
     */
    suspend fun initialize(
        context: Context,
        seed: Seed,
        restoreDateOrHeight: String,
        walletId: String,
        /** The `.keys` password of [walletId] ([WalletFilePasswords]). */
        walletPassword: String,
        node: String,
        trustNode: Boolean,
        networkType: NetworkType = NetworkType.NetworkType_Mainnet
    ): MoneroKit {
        // Fully tear down any existing kit — cancels collectors BEFORE the new
        // kit exists so nothing stale leaks across.
        stopAndRelease()

        // getInstance derives the Electrum seed from BIP39 (PBKDF2 + keccak)
        // and builds the native service; keep that off the main thread.
        // Fails closed: an unloaded or invalid Tor setting throws instead of connecting directly. While
        // built-in Tor bootstraps the kit gets a closed port (TOR_PENDING_PROXY) and start() skips it.
        val proxy = one.monero.moneroone.core.network.TorNetwork.route.kitProxy
        check(proxy.isNotEmpty() || !one.monero.moneroone.core.network.isOnionNode(node)) {
            "Tor is required for this node"
        }
        val newKit = withContext(Dispatchers.IO) {
            MoneroKit.getInstance(
                context = context,
                seed = seed,
                restoreDateOrHeight = restoreDateOrHeight,
                walletId = walletId,
                walletPassword = walletPassword,
                node = node,
                trustNode = trustNode,
                proxyAddress = proxy
            )
        }

        kit = newKit
        currentWalletId = walletId
        currentNode = NodeCredentialStore.splitInline(node)
        kitProxy = proxy
        resetFlows()
        observeKit(newKit)
        Timber.d("WalletManager: initialized kit for walletId=$walletId, route=%s",
            when { proxy.isEmpty() -> "direct"; proxy == one.monero.moneroone.core.network.TOR_PENDING_PROXY -> "waiting for Tor"; else -> "SOCKS $proxy" })
        return newKit
    }

    private fun resetFlows() {
        _syncStateFlow.value = SyncState.NotSynced(MoneroKit.SyncError.NotStarted)
        _balanceFlow.value = Balance(0, 0)
        _transactionsFlow.value = emptyList()
    }

    private fun observeKit(kit: MoneroKit) {
        observeJobs.forEach { it.cancel() }
        observeJobs = listOf(
            scope.launch {
                kit.syncStateFlow.collect { state ->
                    _syncStateFlow.value = state
                }
            },
            scope.launch {
                kit.balanceFlow.collect { balance ->
                    _balanceFlow.value = balance
                }
            },
            scope.launch {
                kit.allTransactionsFlow.collect { txs ->
                    _transactionsFlow.value = txs
                }
            }
        )
    }

    suspend fun start() {
        awaitPendingStop()
        val k = kit ?: run {
            Timber.w("WalletManager.start() called but kit is null")
            return
        }
        if (k === kit && kitWaitsForTor) {
            Timber.d("WalletManager.start(): waiting for built-in Tor")
            return
        }
        withContext(Dispatchers.IO) { k.start() }
    }

    /**
     * Fire-and-forget stop (ViewModel teardown). The job is remembered so a
     * new ViewModel's start()/initialize() awaits it instead of racing the
     * kit's 1s-delayed stop: start-then-stop left the kit dead until the
     * next resume while the UI showed it as running.
     */
    fun stop() {
        val k = kit ?: return
        // kit.stop() stores the wallet2 cache and closes the wallet on the
        // calling thread; never let that run on Main.
        pendingStop = scope.launch(Dispatchers.IO) {
            try {
                k.stop()
            } catch (e: Exception) {
                Timber.e(e, "WalletManager.stop() failed")
            }
        }
    }

    private suspend fun awaitPendingStop() {
        pendingStop?.join()
        pendingStop = null
    }

    /**
     * Await full teardown of the kit and release the reference. Collectors are
     * cancelled first so no republish can land after release. Flow state
     * (balance, txs) is preserved for UI continuity on node changes.
     */
    suspend fun stopAndRelease() {
        awaitPendingStop()
        observeJobs.forEach { it.cancel() }
        observeJobs = emptyList()
        val k = kit
        try {
            // Native store + close (seconds for a large cache): the wallet
            // switch used to freeze the UI here because viewModelScope is Main.
            // Released first: a start() that picked this kit up meanwhile (an
            // app resume) must not reopen it after the stop. Not cancellable:
            // a release without its stop would leave a start that completes
            // holding the wallet and KitManager's running slot.
            withContext(NonCancellable + Dispatchers.IO) {
                k?.release()
                k?.stop()
            }
        } catch (e: Exception) {
            Timber.w(e, "WalletManager.stopAndRelease() stop failed")
        }
        kit = null
        currentWalletId = null
        currentNode = null
        kitProxy = null
        Timber.d("WalletManager: stopped and released kit")
    }


    /**
     * The kit's start in flight is for a wallet or node the user has already left: make it give up now
     * instead of holding every later transition until wallet2's connection check times out (MoneroKit.abandonStart).
     */
    fun abandonStart() {
        val k = kit ?: return
        scope.launch(Dispatchers.IO) { k.abandonStart() }
    }

    /**
     * Drop the running kit's node connection so the next RPC dials a fresh one (MoneroKit.recycleConnection):
     * a request sent on a connection that died silently otherwise stalls sync for wallet2's 3.5 min timeout.
     */
    fun recycleConnection(reason: String) {
        val k = kit ?: return
        scope.launch(Dispatchers.IO) {
            Timber.d("WalletManager: recycling the node connection ($reason)")
            k.recycleConnection()
        }
    }

    /**
     * Stop and release the kit. Resets flows to defaults.
     */
    suspend fun clear() {
        stopAndRelease()
        resetFlows()
        Timber.d("WalletManager: cleared")
    }
}
