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
import one.monero.moneroone.core.network.BuiltInTor
import one.monero.moneroone.core.network.OnionRetryCircuits
import one.monero.moneroone.core.network.TorNetwork
import one.monero.moneroone.core.network.builtInTorOnionHost
import one.monero.moneroone.core.network.kitRouteIsStale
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
        // Use Tor turned on (or the route moved) while a kit starts on the old route: it gives up now. Its
        // start also checks the route itself (MoneroKit.startAllowed); this aborts its node contact at once.
        // Built-in Tor stopped by itself: a running kit would dial its old port at each retry, and another app
        // can listen there. It stops here, also with no screen open (background sync). It never goes direct.
        scope.launch {
            TorNetwork.config.collect { route ->
                if (!kitRouteStale()) return@collect
                abandonStart()
                if (route.builtInStopped) stop()
            }
        }
    }

    // Set while initialize() builds a kit (kit is null then): an abandonStart() meanwhile applies to the new kit.
    @Volatile
    private var building = false
    @Volatile
    private var abandonedWhileBuilding = false

    /** The running kit was made for another route than the saved one (see [kitRouteIsStale]). */
    private fun kitRouteStale(): Boolean {
        val proxy = kitProxy ?: return false
        return kitRouteIsStale(proxy, runCatching { TorNetwork.route }.getOrNull())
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
        abandonedWhileBuilding = false
        building = true
        try {
            val proxy = TorNetwork.route.kitProxy
            check(proxy.isNotEmpty() || !one.monero.moneroone.core.network.isOnionNode(node)) {
                "Tor is required for this node"
            }
            // The Monero One nodes are reached over verified TLS only, as on iOS; every other node autodetects.
            val requireTls = DefaultNodes.requiresVerifiedTls(context, NodeCredentialStore.splitInline(node).first)
            val newKit = withContext(Dispatchers.IO) {
                MoneroKit.getInstance(
                    context = context,
                    seed = seed,
                    restoreDateOrHeight = restoreDateOrHeight,
                    walletId = walletId,
                    walletPassword = walletPassword,
                    node = node,
                    trustNode = trustNode,
                    proxyAddress = proxy,
                    requireVerifiedTls = requireTls
                )
            }
            // Every start of this kit checks that the route is still the one it was made for: Use Tor turned
            // on during the build, or later, makes the start give up before it contacts the node.
            newKit.startAllowed = { !kitRouteIsStale(proxy, runCatching { TorNetwork.route }.getOrNull()) }
            // An onion node on built-in Tor: tor puts every wallet stream to it on one circuit and keeps a circuit
            // that stopped carrying data, so each retry landed on it until a relaunch (N8). Close it first.
            val retryCircuits = OnionRetryCircuits()
            newKit.beforeRetry = {
                builtInTorOnionHost(runCatching { TorNetwork.route }.getOrNull(), node)?.let { onion ->
                    val closed = BuiltInTor.closeStuckOnionCircuits(onion, retryCircuits)
                    Timber.d("WalletManager: closed %d onion circuit(s) to the node before the retry", closed)
                }
            }

            kit = newKit
            currentWalletId = walletId
            currentNode = NodeCredentialStore.splitInline(node)
            kitProxy = proxy
            resetFlows()
            observeKit(newKit, retryCircuits)
            Timber.d("WalletManager: initialized kit for walletId=$walletId, route=%s, %s",
                when { proxy.isEmpty() -> "direct"; proxy == one.monero.moneroone.core.network.TOR_PENDING_PROXY -> "waiting for Tor"; else -> "SOCKS $proxy" },
                if (requireTls) "verified TLS required" else "TLS autodetect")
            // A tap during the build (another wallet, a node change, Use Tor on) found no kit to abandon.
            if (abandonedWhileBuilding || kitRouteStale()) {
                Timber.d("WalletManager: the new kit's start is abandoned (%s)",
                    if (abandonedWhileBuilding) "a tap during its build" else "the route changed")
                newKit.abandonStart()
            }
            return newKit
        } finally {
            building = false
            abandonedWhileBuilding = false
        }
    }

    private fun resetFlows() {
        _syncStateFlow.value = SyncState.NotSynced(MoneroKit.SyncError.NotStarted)
        _balanceFlow.value = Balance(0, 0)
        _transactionsFlow.value = emptyList()
    }

    private fun observeKit(kit: MoneroKit, retryCircuits: OnionRetryCircuits) {
        observeJobs.forEach { it.cancel() }
        observeJobs = listOf(
            // Each refresh pass that reports Syncing or Synced: the node answers, retries start over.
            scope.launch { kit.lastBlockUpdatedFlow.collect { retryCircuits.succeeded() } },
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
        // The kit's own check (startAllowed) refuses it too; this logs why.
        if (k === kit && kitRouteStale()) Timber.d("WalletManager.start(): the route changed since the kit was made")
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
        val k = kit ?: run {
            // The next kit is being built: its start gives up as soon as it begins.
            if (building) abandonedWhileBuilding = true
            return
        }
        scope.launch(Dispatchers.IO) { k.abandonStart() }
    }

    /**
     * Start the running kit's wallet session again so the next RPC dials a fresh connection
     * (MoneroKit.recycleConnection): a request sent on a connection that died silently otherwise stalls sync
     * for wallet2's 3.5 min timeout. No socket is cut (a cut in the TLS handshake made wallet2 go plain).
     */
    fun recycleConnection(reason: String) {
        val k = kit ?: return
        // A kit on an old route is replaced next (the route change reopens the wallet): no new connection.
        if (kitRouteStale()) {
            Timber.d("WalletManager: no recycle ($reason), the route changed")
            return
        }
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
