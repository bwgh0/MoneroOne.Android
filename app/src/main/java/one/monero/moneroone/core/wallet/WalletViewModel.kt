package one.monero.moneroone.core.wallet

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.horizontalsystems.hdwalletkit.Mnemonic
import io.horizontalsystems.monerokit.Balance
import io.horizontalsystems.monerokit.BroadcastsInFlight
import io.horizontalsystems.monerokit.CakeWalletStyleConverter
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.PreparedTransactionLostException
import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.SignedTransaction
import io.horizontalsystems.monerokit.SyncState
import io.horizontalsystems.monerokit.TransactionNotSentException
import io.horizontalsystems.monerokit.data.Subaddress
import io.horizontalsystems.monerokit.model.NetworkType
import io.horizontalsystems.monerokit.model.TransactionInfo
import io.horizontalsystems.monerokit.toElectrum
import io.horizontalsystems.monerokit.util.Helper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import one.monero.moneroone.core.network.TorNetwork
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import one.monero.moneroone.core.openalias.OpenAliasPinStore
import one.monero.moneroone.core.review.ReviewPromptGate
import one.monero.moneroone.data.model.Currency
import one.monero.moneroone.data.model.CurrentPrice
import one.monero.moneroone.data.repository.PriceRepository
import one.monero.moneroone.data.util.XmrFormat
import one.monero.moneroone.paymentlinks.PaymentLinkStore
import one.monero.moneroone.widget.PriceWidget
import one.monero.moneroone.widget.WalletWidget
import one.monero.moneroone.widget.WidgetDataStore
import one.monero.moneroone.core.node.CustomNodeTls
import one.monero.moneroone.core.node.NodeBenchmark
import one.monero.moneroone.core.node.NodeCredentialStore
import one.monero.moneroone.core.util.NetworkMonitor
import one.monero.moneroone.core.wallet.seed.Polyseed
import one.monero.moneroone.core.wallet.seed.SeedFormat
import one.monero.moneroone.core.wallet.seed.SeedPhraseValidator
import timber.log.Timber
import java.io.File
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID

data class WalletState(
    val hasWallet: Boolean = false,
    val isInitializing: Boolean = false,
    val syncState: SyncState = SyncState.NotSynced(MoneroKit.SyncError.NotStarted),
    /** The sync stopped on a custom node that rejected the RPC login (see [NodeLoginCheck]). */
    val nodeLoginFailed: Boolean = false,
    val balance: Balance = Balance(0, 0),
    val transactions: List<TransactionInfo> = emptyList(),
    /** The only source of receive addresses for the UI; null while none are loaded. */
    val addresses: ReceiveAddresses? = null,
    val receiveIndex: Int = 0,
    val error: String? = null
)

/**
 * Receive addresses read from the kit of the wallet [walletId] (a
 * [WalletInfo] id). Screens show them only while [walletId] is the active
 * wallet: a kit still held for the wallet just left must never lend it its
 * addresses.
 */
data class ReceiveAddresses(
    val walletId: String,
    /** Index 0 is the primary address. Look entries up by [Subaddress.addressIndex]. */
    val list: List<Subaddress>,
    /** False while the wallet file is not open and the kit derives the addresses from the seed. */
    val complete: Boolean,
    /**
     * The wallet's keys failed a check (a null spend key, or a wallet file that
     * does not derive from the stored seed). [list] is then empty, and the
     * screens show an error in place of any address (fail closed, iOS parity).
     */
    val blocked: Boolean
) {
    /**
     * The address to show for [selectedIndex]: that address when the list has
     * it, else the primary (iOS effectiveAddressIndex). The choice itself is
     * kept, because the list is shorter before the wallet file opens. Null
     * while nothing may be shown.
     */
    fun shownAddress(selectedIndex: Int): Subaddress? {
        if (blocked) return null
        return list.firstOrNull { it.addressIndex == selectedIndex }
            ?: list.firstOrNull { it.addressIndex == 0 }
    }
}

/** The published addresses when they belong to [walletId] (the active wallet), else null. */
fun WalletState.addressesOf(walletId: String?): ReceiveAddresses? =
    addresses?.takeIf { walletId != null && it.walletId == walletId }

data class PendingSeed(
    val words: List<String>,
    val type: SeedType
)

enum class SeedType {
    ELECTRUM_25,    // 25-word Monero legacy
    BIP39_24,       // 24-word BIP39 (Standard)

    /**
     * 16-word Polyseed (restore only). The 16 words are stored; the kit
     * opens the wallet through the 25 legacy words of the same spend key
     * (SeedValidation.kitSeed). Builds before Polyseed restore cannot read
     * this type and hide the wallet (WalletStore keeps the row).
     */
    POLYSEED_16
}

/**
 * The live price the wallet screens show. The app keeps one live price, as
 * iOS PriceService does: each price the Price tab fetches (at start, on
 * resume when stale, every five minutes) replaces the wallet's own. So when
 * the wallet's fetch at launch fails, the balance card gets a price without
 * a pull to refresh. Only a price in the selected currency is taken.
 */
internal object LivePrice {
    /** What the wallet shows once the Price tab has [fetched] a price in [fetchedIn]; null while it waits for one. */
    fun afterPriceTab(shown: CurrentPrice?, selected: Currency, fetched: CurrentPrice?, fetchedIn: Currency): CurrentPrice? =
        if (fetched != null && fetchedIn == selected) fetched else shown
}

/**
 * The balance to save for a wallet. A kit's balance starts at 0 and gets its first real value when its
 * wallet file opens. A kit that waits for built-in Tor, or whose start failed before the open, never
 * opens the file: the save of that 0 showed a funded wallet as 0 XMR.
 */
internal object SavedBalance {
    /** [kitBalance] once the kit's wallet file has opened; null before that: there is nothing to save. */
    fun of(kitBalance: Balance, walletFileOpened: Boolean): Balance? = kitBalance.takeIf { walletFileOpened }
}

/**
 * A reset of a wallet's sync data, as the tap asked for it. The reset waits for the wallet lock, so it
 * keeps the wallet of the tap and, from Sync Settings, the restore point to scan from. The wallet's row
 * gets that restore point only when the reset runs. Written at the tap, it stayed on a wallet whose
 * reset was dropped: the wallet showed the new date and block, and never rescanned.
 */
internal data class SyncReset(
    val walletId: String,
    val restoreHeight: Long? = null,
    val restoreDateMillis: Long? = null
) {
    /** The wallet to reset: the open wallet, while it is still the wallet of the tap. Null: nothing is reset. */
    fun target(open: WalletInfo?): WalletInfo? = open?.takeIf { it.id == walletId }

    /** [row] with this reset's restore point. Reset Sync Data has none: the row keeps its own. */
    fun rowToScan(row: WalletInfo): WalletInfo =
        if (restoreHeight == null || row.id != walletId) row
        else row.copy(restoreHeight = restoreHeight, restoreDateMillis = restoreDateMillis ?: row.restoreDateMillis)
}

class DuplicateWalletException(val existingName: String) :
    Exception("This wallet is already added as \"$existingName\"")

class InvalidSeedException :
    Exception("Invalid seed phrase. Check the words and try again.")

/** The kit could not create/open the wallet for a seed that passed validation. */
class WalletOpenException(message: String) : Exception(message)

class WalletViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext

    private val prefs: SharedPreferences =
        context.getSharedPreferences("monero_wallet", Context.MODE_PRIVATE)

    /** Biometric unlock and send approval, bound to a Keystore key (BiometricUnlock). */
    val biometrics = BiometricUnlock(prefs, KeystoreBiometricKeys)

    private val _walletState = MutableStateFlow(WalletState())
    val walletState: StateFlow<WalletState> = _walletState.asStateFlow()

    private val _isLocked = MutableStateFlow(true)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _pendingSeed = MutableStateFlow<PendingSeed?>(null)
    val pendingSeed: StateFlow<PendingSeed?> = _pendingSeed.asStateFlow()

    private val _pin = MutableStateFlow<String?>(null)

    // --- Multi-wallet state ---

    private val _wallets = MutableStateFlow<List<WalletInfo>>(emptyList())
    val wallets: StateFlow<List<WalletInfo>> = _wallets.asStateFlow()

    private val _activeWallet = MutableStateFlow<WalletInfo?>(null)
    val activeWallet: StateFlow<WalletInfo?> = _activeWallet.asStateFlow()

    /**
     * Epoch token bumped on every active-wallet change. Key the per-wallet UI
     * subtree on this so no stale per-wallet state survives a switch.
     */
    private val _walletSessionId = MutableStateFlow(0L)
    val walletSessionId: StateFlow<Long> = _walletSessionId.asStateFlow()

    /**
     * Depth counter of open add-wallet-flow screens; suppresses auto-lock
     * while > 0. A counter (not a boolean) because during navigation
     * transitions the incoming screen composes before the outgoing one
     * disposes, and a boolean would be reset to false by the outgoing screen.
     * It counts screen keys, not calls: each screen keeps its key in saved
     * state, so a screen that the Activity recreates for a configuration
     * change registers again under the same key and the count stays balanced.
     */
    private val addWalletFlowScreens = mutableSetOf<String>()
    private val _addWalletFlowDepth = MutableStateFlow(0)
    val addWalletFlowActive: StateFlow<Boolean>
        get() = _addWalletFlowActiveView
    private val _addWalletFlowActiveView = MutableStateFlow(false)

    /**
     * Serializes every wallet lifecycle transition (switch / add / delete /
     * reset / refresh / node change / unlock-open). Two transitions
     * interleaving their kit teardown + reopen leaves the kit slot and
     * [_walletState] divergent (M1).
     */
    private val walletMutationMutex = Mutex()

    /** Wallets whose delete waits behind [walletMutationMutex]: a switch to them is refused. */
    private val pendingDeleteIds = mutableSetOf<String>()

    private val _seedVerification = MutableStateFlow<Map<String, SeedVerification>>(emptyMap())
    val seedVerification: StateFlow<Map<String, SeedVerification>> = _seedVerification.asStateFlow()
    private val keyMismatchCacheIds: Set<String>
        get() = _seedVerification.value.filterValues { it == SeedVerification.MISMATCH }.keys

    /** Orders address reads (Main only): a read that started before a newer one never overwrites it. */
    private var addressReadSeq = 0L
    private var appliedAddressReadSeq = 0L

    // Price data
    private val priceRepository = PriceRepository()
    private val _fiatMode = MutableStateFlow(prefs.getBoolean("fiat_mode", false))
    val fiatMode = _fiatMode.asStateFlow()
    fun setFiatMode(enabled: Boolean) {
        prefs.edit().putBoolean("fiat_mode", enabled).apply()
        _fiatMode.value = enabled
    }

    private val _priceHistory = MutableStateFlow<List<one.monero.moneroone.data.model.HistoricalPrice>>(emptyList())
    val priceHistory = _priceHistory.asStateFlow()
    private var historyJob: Job? = null
    private var historyCurrency: Currency? = null
    private var historyFetchedAt = 0L

    private fun refreshHistory() {
        if (!_walletState.value.hasWallet) return
        val currency = _selectedCurrency.value
        if (historyCurrency == currency && (historyJob?.isActive == true || System.currentTimeMillis() - historyFetchedAt < 3_600_000)) return
        historyJob?.cancel()
        historyCurrency = currency
        historyJob = viewModelScope.launch {
            priceRepository.fetchHistory(currency, context.cacheDir).onSuccess {
                if (_selectedCurrency.value == currency && _walletState.value.hasWallet) {
                    _priceHistory.value = it
                    historyFetchedAt = System.currentTimeMillis()
                }
            }
        }
    }
    private val _currentPrice = MutableStateFlow<CurrentPrice?>(null)
    val currentPrice: StateFlow<CurrentPrice?> = _currentPrice.asStateFlow()
    private var priceFetchJob: Job? = null
    private var fetchingCurrency: Currency? = null

    // Selected currency (single source of truth for WalletScreen)
    private val _selectedCurrency = MutableStateFlow(Currency.USD)
    val selectedCurrency: StateFlow<Currency> = _selectedCurrency.asStateFlow()

    // Send state tracking
    private val sendCoordinator = SendCoordinator()
    val sendState: StateFlow<SendState> = sendCoordinator.state

    // Encrypted storage for seeds, per-wallet PIN hashes and node RPC credentials
    private val encryptedPrefs: SharedPreferences by lazy { SecurePrefs.open(context) }

    private val store by lazy { WalletStore(prefs) }
    private val secrets by lazy { WalletSecrets(encryptedPrefs) }
    private val walletFilePasswords by lazy { WalletFilePasswords.get(context) }
    private val nodeCredentials by lazy { NodeCredentialStore(encryptedPrefs) }

    // A sync error on a node that rejects the login names the login, as on iOS: one check per error.
    private val nodeLoginCheck = NodeLoginCheck(
        scope = viewModelScope,
        measure = { node, login, tls -> NodeBenchmark.checkLogin(node, login, tls) },
        customTls = { CustomNodeTls(prefs).all() },
        onChange = { failed ->
            _walletState.update { it.copy(nodeLoginFailed = failed) }
            // The node rejects the login: a failed start on it is not tried again (it would fail the same way).
            if (failed) WalletManager.kit?.cancelStartRetry()
        }
    )

    init {
        loadSelectedCurrency()
        try {
            WalletMigration.migrateIfNeeded(prefs, secrets, store)
        } catch (e: Exception) {
            // Keystore/EncryptedSharedPreferences failures must not crash the
            // constructor into a loop; migration is idempotent and will be
            // retried next launch.
            Timber.e(e, "Wallet migration failed; continuing with existing state")
        }
        dropUncheckedCachedAddresses()
        loadWalletsFromStore()
        // Defer price fetch until a wallet exists. Avoids leaking IP to
        // monero.one before the user has generated/restored a key.
        if (_walletState.value.hasWallet) {
            fetchPrice()
        }
        checkAndApplyAutoLock()
        // The kit does not try again after a start or a refresh that had no network (SyncRecovery).
        viewModelScope.launch { NetworkMonitor.networkReturns.collect { startWallet() } }
        // Built-in Tor bootstrapped, or came back on another port: the price and a wallet opened without
        // it (WalletManager.kitWaitsForTor) go on its route now.
        viewModelScope.launch {
            TorNetwork.config.map { if (it.runsBuiltInTor) it.builtInPort else null }.distinctUntilChanged().collect { port ->
                if (port == null) return@collect
                if (_walletState.value.hasWallet) fetchPrice()
                reopenOnTorRoute()
            }
        }
        // Built-in Tor stopped by itself: a wallet still on its old port opens again with no route, and waits.
        viewModelScope.launch {
            TorNetwork.config.map { it.builtInStopped }.distinctUntilChanged().collect { if (it) reopenOnTorRoute() }
        }
        // The rating ask waits for the first send that went out. It only watches every send's result.
        val reviewPrompt = ReviewPromptGate(prefs)
        viewModelScope.launch { sendState.collect(reviewPrompt::sendStateChanged) }
    }

    // =========================================================================
    // Store loading / orphan sweep
    // =========================================================================

    private fun loadWalletsFromStore() {
        // Missing secrets/PIN metadata does not prove a wallet is disposable.
        // Retain its row and files for recovery; only explicit removal may erase them.
        val list = store.wallets()

        _wallets.value = list
        val active = list.firstOrNull { it.id == store.activeWalletId() } ?: list.firstOrNull()
        _activeWallet.value = active
        if (active != null && active.id != store.activeWalletId()) {
            store.setActiveWalletId(active.id)
        }
        refreshHasWallet()
        active?.let { paintCachedState(it) }
    }

    /**
     * Builds before the address fixes could cache one wallet's primary address
     * on another wallet's row (a tap during a start). Drop every cached primary
     * address once; each wallet caches its own checked one when it next opens.
     */
    private fun dropUncheckedCachedAddresses() {
        if (prefs.getBoolean(CACHED_ADDRESSES_CHECKED_KEY, false)) return
        try {
            val rows = store.wallets()
            if (rows.any { it.cachedPrimaryAddress != null }) {
                store.saveWallets(rows.map { it.copy(cachedPrimaryAddress = null) })
            }
            prefs.edit().putBoolean(CACHED_ADDRESSES_CHECKED_KEY, true).apply()
        } catch (e: Exception) {
            Timber.e(e, "Dropping cached primary addresses failed; retrying next launch")
        }
    }

    private fun refreshHasWallet() {
        val list = _wallets.value
        val has = list.isNotEmpty() && list.any {
            runCatching { secrets.pinHash(it.id) }.getOrNull() != null
        }
        _walletState.update { it.copy(hasWallet = has) }
    }

    /**
     * Paint the cached balance so the UI is instant before unlock/sync. Receive
     * addresses are never painted from the cache: they come from the wallet's
     * own kit ([publishAddresses]).
     */
    private fun paintCachedState(info: WalletInfo) {
        _walletState.update {
            it.copy(
                balance = Balance(info.cachedBalance ?: 0L, info.cachedUnlockedBalance ?: 0L),
                addresses = null
            )
        }
    }

    // Never sweep unknown wallet files at startup. Missing/corrupt metadata cannot
    // prove that their keys (including transaction keys) are safe to destroy.

    /** Choose a fresh cache id without touching any existing wallet files. */
    private suspend fun retainFilesForRebuild(info: WalletInfo, words: List<String>): WalletInfo {
        val reserved = store.wallets().flatMap { it.allCacheIds }.toSet()
        val rebuilt = withContext(Dispatchers.IO) {
            val root = Helper.getWalletRoot(context)
            WalletRecovery.rebuild(info, words, reserved) { id ->
                listOf("", ".keys", ".address.txt", ".unportable", ".rekey-backup", ".empty-keys").any { suffix ->
                    File(root, id + suffix).exists()
                }
            }
        }
        // Merge only recovery fields: a rename or address update may have landed while suspended.
        return checkNotNull(mergeWalletUpdate(info.id) {
            it.copy(
                syncResetCount = rebuilt.syncResetCount,
                derivedWalletId = rebuilt.derivedWalletId,
                retainedCacheIds = (it.retainedCacheIds + rebuilt.retainedCacheIds).distinct()
            )
        }) { "Wallet was removed during recovery" }
    }

    /**
     * Delete every file wallet2 writes for one cache id. MoneroKit.deleteWallet
     * covers the cache, `.keys`, `.address.txt`, the kit's `.rekey-backup`
     * copies and its `.empty-keys[-N]` folders; wallet2 also drops a `<id>.unportable` marker next to the cache
     * on store().
     */
    private fun deleteWalletFiles(cacheId: String) {
        MoneroKit.deleteWallet(context, cacheId)
        runCatching { File(Helper.getWalletRoot(context), "$cacheId.unportable").delete() }
        // The password goes only with the `.keys` file that needs it.
        if (!MoneroKit.keysFile(context, cacheId).exists()) walletFilePasswords.delete(cacheId)
    }

    // =========================================================================
    // Currency / price
    // =========================================================================

    private fun loadSelectedCurrency() {
        val currencyCode = prefs.getString("selected_currency", Currency.USD.code)
        _selectedCurrency.value = Currency.entries.find { it.code == currencyCode } ?: Currency.USD
    }

    fun checkAndApplyAutoLock() {
        val key = AutoLockRule.BACKGROUND_STAMP_KEY
        val wentAway = LockClock.read(prefs, key)
        // The wall-clock stamp of 1.1.0 and older: a process that lived through the update cannot exist.
        if (prefs.contains(LEGACY_BACKGROUND_TIMESTAMP_KEY)) prefs.edit().remove(LEGACY_BACKGROUND_TIMESTAMP_KEY).apply()
        if (wentAway == null) return

        val timeoutSeconds = prefs.getInt("auto_lock_timeout", 60)
        // Time away on a clock the user cannot set; null after a reboot (the app then locks).
        val awayMs = LockClock.elapsedMs(wentAway, LockClock.now(getApplication()))

        // Clear the stamp so we don't re-check
        LockClock.remove(prefs.edit(), key).apply()

        // A connection idle this long may have died silently (NAT timeout, network change); a request
        // sent on it hangs for wallet2's 3.5 min RPC timeout, so start the node connection fresh.
        if (awayMs == null || awayMs / 1000 >= WalletManager.RECYCLE_AFTER_BACKGROUND_S) {
            WalletManager.recycleConnection("back after ${awayMs?.div(1000)}s in the background")
        }

        // The add-wallet flow pauses auto-lock for a short time away only (AutoLockRule.ADD_WALLET_PAUSE_MS).
        if (AutoLockRule.shouldLock(timeoutSeconds, awayMs, addWalletFlowOpen = _addWalletFlowDepth.value > 0)) {
            Timber.d("Auto-lock triggered: away=${awayMs?.div(1000)}s, timeout=${timeoutSeconds}s")
            _isLocked.value = true
        }
    }

    /**
     * Register ([active]) or drop the add-wallet-flow screen [screenKey].
     * Registering a key twice counts it once.
     */
    fun setAddWalletFlowActive(active: Boolean, screenKey: String) {
        if (active) addWalletFlowScreens += screenKey else addWalletFlowScreens -= screenKey
        _addWalletFlowDepth.value = addWalletFlowScreens.size
        val open = addWalletFlowScreens.isNotEmpty()
        _addWalletFlowActiveView.value = open
        if (!open) {
            // Add-wallet flow fully closed (completed OR abandoned). A seed
            // generated for a wallet that was never created must not stay
            // in memory.
            _pendingSeed.value = null
        }
    }

    private fun fetchPrice() {
        refreshHistory()
        val currency = _selectedCurrency.value

        // If already fetching for this currency, don't restart
        if (fetchingCurrency == currency && priceFetchJob?.isActive == true) {
            return
        }

        // Cancel only if fetching for a DIFFERENT currency (prevents stale data)
        priceFetchJob?.cancel()
        fetchingCurrency = currency

        priceFetchJob = viewModelScope.launch {
            priceRepository.fetchCurrentPrice(currency)
                .onSuccess { result ->
                    // Only update if this is still the selected currency
                    if (_selectedCurrency.value == currency) {
                        _currentPrice.value = result
                        Timber.d("Price updated for $currency: ${result.price}")
                        // Update widget data
                        WidgetDataStore.savePrice(
                            context,
                            result.price,
                            result.change24h,
                            currency.code,
                            currency.symbol
                        )
                        // The 24h line and its high/low come from ChartViewModel.
                        // Off Main: the redraw makes binder calls per widget.
                        viewModelScope.launch(Dispatchers.IO) { PriceWidget.updateAll(context) }
                    }
                    fetchingCurrency = null
                }
                .onFailure { e ->
                    Timber.e(e, "Failed to fetch price for $currency")
                    // Retry once after a short delay (handles rate limiting from CurrencyScreen)
                    kotlinx.coroutines.delay(1000)
                    priceRepository.fetchCurrentPrice(currency)
                        .onSuccess { result ->
                            if (_selectedCurrency.value == currency) {
                                _currentPrice.value = result
                            }
                        }
                    fetchingCurrency = null
                }
        }
    }

    fun refreshPrice(currency: Currency? = null) {
        if (currency != null && currency != _selectedCurrency.value) {
            // CRITICAL: Switching to different currency - clear stale price FIRST
            // This prevents showing old price with new symbol
            Timber.d("refreshPrice: switching from ${_selectedCurrency.value} to $currency, clearing stale price")
            _currentPrice.value = null
            _priceHistory.value = emptyList()
            historyFetchedAt = 0L
            _selectedCurrency.value = currency
            // Persist to SharedPreferences so selection survives app restart
            prefs.edit().putString("selected_currency", currency.code).apply()
        } else if (currency != null) {
            _selectedCurrency.value = currency
            // Also persist even if same currency (defensive)
            prefs.edit().putString("selected_currency", currency.code).apply()
        }
        fetchPrice()
    }

    /** The Price tab's price, [price] in [currency] ([LivePrice]). */
    fun takePriceTabPrice(currency: Currency, price: CurrentPrice?) {
        _currentPrice.value = LivePrice.afterPriceTab(_currentPrice.value, _selectedCurrency.value, price, currency)
    }

    // =========================================================================
    // Kit lifecycle
    // =========================================================================

    fun unlockWithBiometrics() {
        _isLocked.value = false
        viewModelScope.launch { walletMutationMutex.withLock { openActiveWalletSettled() } }
    }

    /**
     * Open (or resume) the kit for the active wallet. The cache id used to
     * open is ALWAYS the wallet's persisted derivedWalletId — derived and
     * persisted through the single shared function if missing (lockstep).
     */
    private suspend fun openActiveWallet(healed: Boolean = false) {
        val active = _activeWallet.value ?: run {
            Timber.w("openActiveWallet: no active wallet")
            return
        }

        val seedData = secrets.loadSeed(active.id) ?: run {
            Timber.w("openActiveWallet: no stored seed for wallet ${active.id}")
            return
        }

        var info = active
        if (info.derivedWalletId == null) {
            // Legacy row without an id: derive + persist BEFORE opening.
            info = mergeWalletUpdate(active.id) {
                it.copy(
                    derivedWalletId = it.derivedWalletId
                        ?: WalletCacheIds.derivedWalletId(seedData.first, it.syncResetCount)
                )
            } ?: return
            Timber.i("Populated missing derivedWalletId for wallet ${info.id}")
        }
        val cacheId = info.derivedWalletId!!

        // Kit already held for this exact wallet (lock/unlock, or a fresh
        // ViewModel after the Activity was recreated while the process lived):
        // (re)start it. A fresh VM has NO collectors on that kit — attach them
        // and repaint from the kit's live values, or the UI stays frozen on
        // the cached snapshot for good (the drop(1) collectors skip current values).
        WalletManager.kit?.let { running ->
            if (WalletManager.currentWalletId == cacheId) {
                if (observedKit !== running) {
                    setupKitObservers(running)
                    val liveSync = running.syncStateFlow.value
                    val notStarted = liveSync is SyncState.NotSynced &&
                        liveSync.error is MoneroKit.SyncError.NotStarted
                    _walletState.update {
                        it.copy(
                            balance = running.balance,
                            transactions = running.allTransactionsFlow.value,
                            syncState = if (notStarted) SyncState.Connecting(waiting = false) else liveSync
                        )
                    }
                }
                WalletManager.start()
                reopenOnTorRoute()
                // An abandon from a tap that since came back to this wallet (B, C, B) can land after
                // the start it was meant for: this start then gives up although the wallet is active.
                if (startWasAbandoned(running) && _activeWallet.value?.id == info.id && !reopenRequested) {
                    Timber.d("openActiveWallet: late abandon for ${info.id}; starting again")
                    WalletManager.start()
                }
                // A wallet tapped during the start is opened next (openActiveWalletSettled).
                if (_activeWallet.value?.id != info.id) return
                publishAddresses(info, running)
                return
            }
        }

        try {
            _walletState.update { it.copy(syncState = SyncState.Connecting(waiting = false)) }

            val (seedWords, seedType) = seedData
            val nodeUri = getSelectedNode()
            Timber.d("openActiveWallet: wallet=${info.id} cacheId=$cacheId node=$nodeUri seedType=$seedType")

            // A Keystore failure (Unreadable) fails this open, writes nothing, and the next open tries
            // again. A damaged entry or a lost Keystore key is set aside and reads as Missing.
            val walletPassword = try {
                withContext(Dispatchers.IO) { walletFilePasswords.forKitWallet(context, cacheId, cacheId) }
            } catch (e: WalletFilePasswordException.Missing) {
                // The file was re-keyed and its password is gone (or can never decrypt again), so it
                // never opens again. Keep it and rebuild from the seed under a new cache id, as for an
                // unloadable cache. The old file never gets a new password.
                if (healed) throw e
                Timber.e("openActiveWallet: cache $cacheId has no stored file password; rebuilding the cache, files kept")
                check(!hasSeedMismatch(info.id)) { "Seed phrase doesn't match current wallet; original files preserved" }
                retainFilesForRebuild(info, seedData.first)
                openActiveWallet(healed = true)
                return
            }

            val kit = WalletManager.initialize(
                context = context,
                seed = moneroSeed(seedWords, seedType),
                restoreDateOrHeight = info.restoreHeight.toString(),
                walletId = cacheId,
                walletPassword = walletPassword,
                node = nodeCredentials.kitNodeString(nodeUri),
                trustNode = false,
                networkType = NetworkType.NetworkType_Mainnet
            )

            // A coalesced switch repainted for another wallet while this kit
            // was being built: never attach it to the new wallet's UI.
            if (_activeWallet.value?.id != info.id) {
                Timber.d("openActiveWallet: active wallet changed during open of ${info.id}; releasing")
                WalletManager.stopAndRelease()
                return
            }

            setupKitObservers(kit)
            // A rebuilt cache (Reset Sync, heal) gets the user's subaddresses back before refresh starts.
            kit.requiredSubaddressCount = requiredSubaddressCount(info)
            // Checked against the wallet file when it opened before: a keys file that a power cut left
            // empty is made again from the seed only when the seed gives this address (PL1).
            kit.knownPrimaryAddress = info.cachedPrimaryAddress

            // Until the wallet file is open, the kit derives the addresses from the seed.
            publishAddresses(info, kit)
            if (_activeWallet.value?.id != info.id) return

            WalletManager.start()
            reopenOnTorRoute()

            // Neither started nor failed: the start was abandoned for a newer tap or a node change (see
            // WalletManager.abandonStart), whose transition opens the right wallet next.
            if (startWasAbandoned(kit)) {
                Timber.d("openActiveWallet: start of ${info.id} abandoned")
                return
            }
            // A wallet tapped during the start is opened next (openActiveWalletSettled). Nothing below
            // may write under that wallet's identity.
            if (_activeWallet.value?.id != info.id) {
                Timber.d("openActiveWallet: active wallet changed during the start of ${info.id}")
                return
            }

            // An unloadable cache (process killed mid-store, downgrade to an
            // older wallet2, disk damage) used to leave the wallet on
            // "Not connected" for good; the keys/seed are intact, so rebuild
            // the cache from the seed once (in-session heal, iOS parity).
            val startState = kit.syncStateFlow.value
            if (!healed && startState is SyncState.NotSynced && isUnloadableCacheError(startState.error)) {
                Timber.w("openActiveWallet: cache $cacheId failed to load; rebuilding it from the seed")
                cancelKitObservers()
                WalletManager.stopAndRelease()
                check(!hasSeedMismatch(info.id)) { "Seed phrase doesn't match current wallet; original files preserved" }
                retainFilesForRebuild(info, seedData.first)
                openActiveWallet(healed = true)
                return
            }

            publishAddresses(info, kit)
        } catch (e: Exception) {
            Timber.e(e, "Failed to open wallet")
            _walletState.update {
                it.copy(
                    syncState = SyncState.NotSynced(MoneroKit.SyncError.NotStarted),
                    error = e.message
                )
            }
        }
    }

    /**
     * The kit was opened on another route than the current one: before built-in Tor bootstrapped
     * (it waits, unstarted), or on a port Tor no longer uses. Open it again on Tor's route. Queued behind
     * the open in progress, as a node change is. A Tor that stopped by itself has no route: the wallet
     * opens again as before Tor bootstrapped (it waits, unstarted), so nothing dials Tor's old port.
     */
    private fun reopenOnTorRoute() {
        if (WalletManager.kit == null) return
        val route = TorNetwork.current
        if (route.waitsForTor && !route.builtInStopped || !route.runsBuiltInTor && !WalletManager.kitWaitsForTor) return
        val proxy = runCatching { route.kitProxy }.getOrNull() ?: return
        if (WalletManager.kitProxy == proxy || reopenRequested) return
        Timber.d(
            if (route.builtInStopped) "Built-in Tor stopped: the wallet leaves its old port"
            else "Built-in Tor is ready: opening the wallet on its route"
        )
        changeNode()
    }

    /** Neither started nor failed: an abandon (WalletManager.abandonStart) made the start give up. */
    private fun startWasAbandoned(kit: MoneroKit): Boolean =
        !kit.isStarted && kit.syncStateFlow.value is SyncState.Connecting

    private suspend fun moneroSeed(words: List<String>, type: SeedType): Seed = when (type) {
        SeedType.BIP39_24 -> Seed.Bip39(words, "")
        // ELECTRUM_25: the list words (a stored row stays as it is). The first
        // call reads the word lists, and Polyseed key derivation runs PBKDF2:
        // keep both off Main.
        SeedType.ELECTRUM_25, SeedType.POLYSEED_16 -> withContext(Dispatchers.Default) { SeedValidation.kitSeed(words, type) }
    }

    /**
     * How many subaddresses wallet2 must hold in account 0 when this wallet
     * opens (iOS parity: a rebuilt cache gets the user's subaddresses back).
     * Each value in [WalletInfo.userCreatedSubaddressIndices] is a count:
     * the created index + 1. Builds before the kit fix recorded the list size
     * minus one, and that list had one index past wallet2's table, so their
     * values have the same meaning. The selected index must exist too.
     */
    private fun requiredSubaddressCount(info: WalletInfo): Int =
        maxOf(info.userCreatedSubaddressIndices.maxOrNull() ?: 0, selectedAddressIndex(info.id) + 1)

    /** One read of a kit's addresses (see [publishAddresses]). */
    private class AddressRead(val list: List<Subaddress>, val complete: Boolean, val keyMismatch: Boolean, val fileChecked: Boolean)

    /**
     * Read [kit]'s receive addresses and publish them for [info]. This is the
     * only source of the addresses that Receive and the address picker show.
     *
     * Nothing is published when the active wallet or the running kit changed
     * while the list was read. The list is blocked (published empty) when the
     * primary address carries a null spend key, or when the open wallet file
     * does not derive from the stored seed: a burn address, or an address the
     * backed-up words cannot spend from, must never be shown (fail closed, iOS
     * parity). Only a primary address checked against the wallet file is
     * cached on the wallet's row.
     */
    private suspend fun publishAddresses(info: WalletInfo, kit: MoneroKit) {
        val cacheId = info.derivedWalletId ?: return
        val selected = selectedAddressIndex(info.id)
        val seq = ++addressReadSeq
        val read = withContext(Dispatchers.IO) {
            runCatching { readAddresses(kit, selected) }
                .onFailure { Timber.w(it, "publishAddresses: reading the address list failed") }
                .getOrNull()
        } ?: return
        if (_activeWallet.value?.id != info.id || WalletManager.kit !== kit ||
            WalletManager.currentWalletId != cacheId
        ) {
            Timber.d("publishAddresses: the wallet or its kit changed during the read; list dropped")
            return
        }
        if (seq < appliedAddressReadSeq) return
        appliedAddressReadSeq = seq
        val primary = read.list.firstOrNull { it.addressIndex == 0 }?.address
        _seedVerification.update { states ->
            states + (cacheId to SeedVerification.afterRead(
                states[cacheId], read.fileChecked,
                read.keyMismatch || !SeedValidation.isPlausiblePrimaryAddress(primary)
            ))
        }
        val blocked = cacheId in keyMismatchCacheIds || !SeedValidation.isPlausiblePrimaryAddress(primary)
        if (blocked) {
            Timber.e("Receive addresses of wallet ${info.id} blocked: its keys failed a check")
            // Whatever the row cached before is not a checked address of this wallet.
            mergeWalletUpdate(info.id) {
                if (it.cachedPrimaryAddress == null) it else it.copy(cachedPrimaryAddress = null)
            }
        }
        _walletState.update {
            it.copy(
                receiveIndex = selectedAddressIndex(info.id),
                addresses = ReceiveAddresses(
                    walletId = info.id,
                    list = if (blocked) emptyList() else read.list,
                    complete = read.complete,
                    blocked = blocked
                )
            )
        }
        // A node that does not answer closes the file again before start() returns: the address that
        // the file showed during the open is checked, so the row caches it without a node.
        if (!blocked && read.fileChecked && primary != null) {
            mergeWalletUpdate(info.id) {
                if (it.cachedPrimaryAddress == primary) it else it.copy(cachedPrimaryAddress = primary)
            }
        }
        requestReceiveReconciliation()
    }

    /**
     * Before the wallet file is open the kit derives addresses from the seed,
     * index 0 only: add the selected index the same way so Receive shows it at
     * once. Every read checks the list's own primary address against the one
     * the stored seed derives, so a file that opened during the read is
     * checked too. Returns null when the file opened or closed during the
     * read. Runs JNI; call off Main.
     */
    private fun readAddresses(kit: MoneroKit, selected: Int): AddressRead? {
        val open = kit.isWalletOpen
        var list = kit.getSubaddresses()
        if (!open && selected > 0 && list.none { it.addressIndex == selected }) {
            kit.getSubaddress(0, selected)?.let { list = list + it }
        }
        if (kit.isWalletOpen != open) return null
        val primary = list.firstOrNull { it.addressIndex == 0 }?.address
        val filePrimary = if (open) primary else kit.checkedWalletFilePrimaryAddress
        val mismatch = (primary != null && primary != kit.seedPrimaryAddress()) ||
            (filePrimary != null && filePrimary != kit.seedPrimaryAddress())
        if (mismatch) Timber.e("Wallet file primary address differs from the stored seed's")
        return AddressRead(list, open, mismatch, filePrimary != null)
    }

    /**
     * Kit start failures that are about the WALLET (seed recovery/creation,
     * unreadable cache), not the node. These must never trigger node
     * failover, and during an add they mean the add failed.
     */
    private fun isWalletLevelStartError(error: Throwable): Boolean = SyncRecovery.isWalletLevel(error)

    /** The kit found wallet files but wallet2 could not load them (openWallet returned null). */
    private fun isUnloadableCacheError(error: Throwable): Boolean =
        error is MoneroKit.SyncError.InvalidNode && error.message == "Invalid wallet"

    /** The phrase of the create flow in progress, held for the life of that flow. */
    private val createFlowSeed = CreateFlowSeed(_pendingSeed)

    /**
     * Issue the recovery phrase for the create flow [flowId] (its
     * NavBackStackEntry id) and hold it in [pendingSeed]. A flow gets one
     * phrase: asking again returns the words it was shown, or null once they
     * are gone. It never gets a second phrase.
     */
    fun generateNewSeed(seedType: SeedType, flowId: String): List<String>? = createFlowSeed.issue(flowId) {
        val mnemonic = Mnemonic()

        val words = when (seedType) {
            SeedType.ELECTRUM_25, SeedType.POLYSEED_16 -> {
                // Electrum 25-word seeds are generated by the Monero wallet itself,
                // not by BIP39 mnemonic, and Android restores Polyseeds but does not
                // create them. Only BIP39_24 is used for new wallet creation.
                Timber.w("$seedType generation not supported, falling back to BIP39-24")
                mnemonic.generate(Mnemonic.EntropyStrength.VeryHigh) // 24 words
            }
            SeedType.BIP39_24 -> {
                mnemonic.generate(Mnemonic.EntropyStrength.VeryHigh) // 24 words
            }
        }

        Timber.d("Generated ${words.size}-word seed for type $seedType")
        PendingSeed(words, seedType)
    }

    /** How the create screen of [flowId] starts; [savedIssued] is its saved record of a shown phrase. */
    fun createFlowStart(flowId: String, savedIssued: Boolean): CreateFlowStart =
        if (_addOutcomes.value[flowId] == true) CreateFlowStart.COMPLETED
        else createFlowSeed.start(flowId, savedIssued)

    /** True while [pendingSeed] holds the phrase issued to the create flow [flowId]. */
    fun holdsPendingSeed(flowId: String): Boolean = createFlowSeed.holds(flowId)

    /** The create flow [flowId] ended for real (back, cancel, completion, lock): drop its phrase. */
    fun discardPendingSeed(flowId: String) = createFlowSeed.discard(flowId)

    fun nextWalletName(): String = WalletStore.nextWalletName(_wallets.value.map { it.name })

    /**
     * Create a new wallet from a fresh seed. Returns true on success.
     * Rejects duplicate seeds by derived cache id.
     *
     * [passphrase]: null for none. With one, the wallet is the passphrase
     * seed of [seed] (SeedPassphraseDerivation.create) and [seed] is kept as
     * the words the user wrote down. The passphrase itself is never stored;
     * the caller holds it in memory only. An empty or too long passphrase
     * fails the add.
     */
    suspend fun createWallet(
        seed: List<String>,
        seedType: SeedType,
        flowId: String,
        name: String? = null,
        emoji: String = "💰",
        passphrase: String? = null
    ): Boolean = addForScreen(flowId) { onOpened ->
        val created = if (passphrase == null) null else
            passphraseDerivation { SeedPassphraseDerivation.create(seed, passphrase) } ?: return@addForScreen false
        addWalletInternal(
            seed = created?.walletWords ?: seed,
            seedType = created?.walletType ?: seedType,
            display = created?.let { it.displayWords to it.displayType },
            name = name,
            emoji = emoji,
            restoreHeight = MoneroKit.restoreHeightForNewWallet(),
            restoreDateMillis = System.currentTimeMillis(),
            onOpened = onOpened
        ).also { added ->
            // Kept until now so that a failed add can be retried with the same words.
            if (added) createFlowSeed.discard(flowId)
            // Its first payment gets the bigger Money arrives moment.
            if (added) _activeWallet.value?.id?.let { MoneyArrivesStore.get(context).markCreatedInApp(it) }
        }
    }

    /**
     * How the wallet add that each create or restore screen started has ended,
     * by the screen's NavBackStackEntry id (true = the wallet was added). The
     * add runs in viewModelScope: an Activity recreated during the add (a fold,
     * a dark-mode switch) used to cancel it halfway, rollback included. The
     * recreated screen finds the outcome here and finishes its flow.
     */
    private val _addOutcomes = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val addOutcomes: StateFlow<Map<String, Boolean>> = _addOutcomes.asStateFlow()

    /** The screen [flowId] has left for good: forget how its add ended. */
    fun clearAddOutcome(flowId: String) = _addOutcomes.update { it - flowId }

    /**
     * Screens (NavBackStackEntry ids) whose add is still running. A screen that
     * the Activity recreated keeps its button busy with it: the old screen's
     * own busy flag is gone, and a second tap would start a second add.
     */
    private val _addsInFlight = MutableStateFlow<Set<String>>(emptySet())
    val addsInFlight: StateFlow<Set<String>> = _addsInFlight.asStateFlow()

    /** Main only. */
    private val addJobs = mutableMapOf<String, Deferred<Boolean>>()

    /**
     * Runs [add] for the screen [flowId], or waits for the add it already runs.
     * [add] calls its argument once the new wallet's file is open and derives
     * from its seed: the screen moves on then, while the add finishes.
     */
    private suspend fun addForScreen(flowId: String, add: suspend (onOpened: () -> Unit) -> Boolean): Boolean {
        val job = addJobs[flowId] ?: viewModelScope.async(start = CoroutineStart.LAZY) {
            var movedOn = false
            try {
                val added = add {
                    movedOn = true
                    _addOutcomes.update { it + (flowId to true) }
                }
                _addOutcomes.update {
                    when {
                        !movedOn -> it + (flowId to added)
                        // The screen has left and may have cleared its outcome: never put it back.
                        added -> it
                        // Not expected (wallet-level failures come before the open): the rollback ran.
                        else -> it - flowId
                    }
                }
                added
            } finally {
                addJobs -= flowId
                _addsInFlight.update { it - flowId }
            }
        }.also { job ->
            addJobs[flowId] = job
            _addsInFlight.update { it + flowId }
            job.start()
        }
        return job.await()
    }

    /**
     * Restore a wallet from an existing seed, for the screen [flowId] (see
     * [addOutcomes]). Returns true on success.
     *
     * [passphrase]: null for none. With one, the wallet is the one [seed]
     * opens with it (SeedPassphraseDerivation.restore: the wallet2 seed
     * offset for 25 words and a plain Polyseed, Polyseed decryption for an
     * encrypted one, the BIP39 passphrase for 24 words), and [seed] is kept
     * as the words the user wrote down. The passphrase itself is never
     * stored; the caller holds it in memory only.
     */
    suspend fun restoreWallet(
        seed: List<String>,
        restoreHeight: String?,
        flowId: String,
        restoreDateMillis: Long? = null,
        name: String? = null,
        emoji: String = "💰",
        passphrase: String? = null
    ): Boolean = addForScreen(flowId) { onOpened ->
        restoreNormalized(seed, restoreHeight, restoreDateMillis, name, emoji, passphrase, onOpened)
    }

    /**
     * Runs a seed passphrase derivation off Main. A failure (empty, too long,
     * words that do not decode) is shown as an invalid seed and gives null.
     * So is any other throw: the kit's native code throws a RuntimeException
     * for an error on its side, and that must not leave the add and stop the app.
     */
    private suspend fun <T> passphraseDerivation(derive: () -> T): T? = try {
        withContext(Dispatchers.Default) { derive() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Never the message: only the kind of failure goes to the log.
        val failure = (e as? SeedPassphraseDerivation.FailedException)?.failure ?: e.javaClass.simpleName
        Timber.w("Passphrase derivation failed: $failure")
        _walletState.update { it.copy(isInitializing = false, error = InvalidSeedException().message) }
        null
    }

    private suspend fun restoreNormalized(
        seed: List<String>,
        restoreHeight: String?,
        restoreDateMillis: Long?,
        name: String?,
        emoji: String,
        passphrase: String?,
        onOpened: () -> Unit
    ): Boolean {
        // Locale.ROOT: the app ships Turkish, where lowercase() turns "I" into a dotless "ı".
        val typed = seed.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val format = SeedFormat.forWordCount(typed.size) ?: run {
            _walletState.update {
                it.copy(error = "Invalid seed word count: ${typed.size}. Only 16 (Polyseed), 24 (BIP39) or 25 (Monero legacy) words supported.")
            }
            return false
        }
        if (passphrase != null) {
            // The derivation runs the same validator on the typed words and
            // stores the same list-word forms as the path below.
            val restored = passphraseDerivation { SeedPassphraseDerivation.restore(typed, passphrase) } ?: return false
            val birthdayUnix = restored.polyseedBirthdayUnix
            return addWalletInternal(
                seed = restored.words,
                seedType = restored.seedType,
                display = restored.displayWords to restored.displayType,
                name = name,
                emoji = emoji,
                // A Polyseed's birthday starts the scan, as below; the 25 words
                // of a plain Polyseed with a passphrase carry none of their own.
                restoreHeight = if (birthdayUnix != null) Polyseed.restoreHeight(birthdayUnix) else restoreHeight?.toLongOrNull() ?: 0L,
                restoreDateMillis = if (birthdayUnix != null) birthdayUnix * 1000 else restoreDateMillis ?: 0L,
                onOpened = onOpened
            )
        }
        // Defense in depth: the entry screen enables Continue only for a valid
        // phrase; check again with the same validator before anything is
        // persisted. Save the list words the restore reads (prefixes expanded,
        // BIP39 in the kit's NFKD form), so the same seed typed differently
        // derives the same cache id (new wallets only; stored rows never change).
        val verdict = withContext(Dispatchers.Default) { SeedPhraseValidator.validate(format, typed) }
        if (verdict !is SeedPhraseValidator.Verdict.Valid) {
            Timber.w("restoreWallet rejected: invalid $format phrase")
            _walletState.update { it.copy(isInitializing = false, error = InvalidSeedException().message) }
            return false
        }
        val normalized = verdict.restoreWords.map { it.lowercase(Locale.ROOT) }
        val birthdayUnix = verdict.polyseedBirthdayUnix
        val seedType = when (format) {
            SeedFormat.POLYSEED -> SeedType.POLYSEED_16
            SeedFormat.BIP39 -> SeedType.BIP39_24
            SeedFormat.LEGACY -> SeedType.ELECTRUM_25
        }
        return addWalletInternal(
            seed = normalized,
            seedType = seedType,
            name = name,
            emoji = emoji,
            // A Polyseed carries its creation date: scan from a month before it (iOS parity),
            // never later, whatever the screen passed.
            restoreHeight = if (birthdayUnix != null) Polyseed.restoreHeight(birthdayUnix) else restoreHeight?.toLongOrNull() ?: 0L,
            restoreDateMillis = if (birthdayUnix != null) birthdayUnix * 1000 else restoreDateMillis ?: 0L,
            onOpened = onOpened
        )
    }

    /**
     * [onOpened] runs once the new wallet's file is open and derives from
     * [seed], while the kit's first node contact still runs (see
     * [AddWalletStart]). The add returns when the whole start is done.
     *
     * [seed] opens the wallet. [display]: for a wallet with a passphrase, the
     * words the user wrote down and their type (iOS displayMnemonic); the
     * wallet then gets [WalletInfo.hasPassphrase].
     */
    private suspend fun addWalletInternal(
        seed: List<String>,
        seedType: SeedType,
        display: Pair<List<String>, SeedType>? = null,
        name: String?,
        emoji: String,
        restoreHeight: Long,
        restoreDateMillis: Long,
        onOpened: () -> Unit = {}
    ): Boolean = walletMutationMutex.withLock {
        val previousActive = _activeWallet.value
        var persisted: WalletInfo? = null
        try {
            _walletState.update { it.copy(isInitializing = true, error = null) }
            if (display != null && (display.first.isEmpty() || display.first.any { it.isBlank() })) throw InvalidSeedException()

            // Duplicate-seed rejection against EVERY row's base derivation —
            // stored id equality alone misses migrated (legacy UUID id) and
            // reset (sha(seed+N)) wallets.
            val derived = WalletCacheIds.derivedWalletId(seed, 0)
            // Off Main: comparing Polyseed rows derives their keys (PBKDF2).
            val wallets = _wallets.value
            withContext(Dispatchers.Default) {
                WalletCacheIds.findWalletWithSeed(seed, wallets) { id -> secrets.loadSeed(id)?.first }
            }?.let { throw DuplicateWalletException(it.name) }

            // Validate + convert the seed BEFORE anything is persisted or the
            // running kit is touched: BIP39 checksum, Electrum wordlist +
            // checksum word, non-null derived keys and a plausible primary
            // address. A typo'd or degenerate seed must fail here, not after
            // the wallet is stored as active (and never as a burn address).
            val kitSeed = try {
                withContext(Dispatchers.Default) { SeedValidation.validate(seed, seedType) }.electrum
            } catch (e: InvalidSeedException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "addWallet: seed validation failed")
                throw InvalidSeedException()
            }

            // Before anything is persisted: a password that cannot be made or read fails the add here.
            val walletPassword = withContext(Dispatchers.IO) { walletFilePasswords.forKitWallet(context, derived, derived) }

            // Snapshot the outgoing wallet's live data before switching away.
            snapshotActiveWalletCache()

            val info = WalletInfo(
                id = UUID.randomUUID().toString(),
                name = name?.trim().takeUnless { it.isNullOrEmpty() } ?: nextWalletName(),
                emoji = emoji.ifEmpty { "💰" },
                source = WalletSource.fromSeedType(seedType),
                createdAt = System.currentTimeMillis(),
                restoreHeight = restoreHeight,
                restoreDateMillis = restoreDateMillis,
                derivedWalletId = derived,
                hasPassphrase = display != null
            )
            Timber.d("addWallet: id=${info.id} cacheId=$derived name=${info.name} height=$restoreHeight")

            // Secrets first, then store (a row without a seed is cleaned at launch).
            secrets.saveSeed(info.id, seed, seedType, display)
            // One app-wide PIN: 2nd+ wallets inherit the existing hash.
            existingPinHash()?.let { secrets.savePinHash(info.id, it) }

            store.addWallet(info)
            store.setActiveWalletId(info.id)
            _wallets.value = store.wallets()
            _activeWallet.value = info
            _walletSessionId.value += 1
            persisted = info

            cancelKitObservers()
            // The widget turns to the new wallet: nothing of the wallet before stays on it.
            WidgetDataStore.showWallet(context, 0L, 0L, "connecting")
            redrawWidgets()

            val kit = WalletManager.initialize(
                context = context,
                seed = kitSeed,
                restoreDateOrHeight = restoreHeight.toString(),
                walletId = derived,
                walletPassword = walletPassword,
                node = nodeCredentials.kitNodeString(getSelectedNode()),
                trustNode = false,
                networkType = NetworkType.NetworkType_Mainnet
            )

            setupKitObservers(kit)
            refreshHasWallet()

            _walletState.update {
                it.copy(
                    isInitializing = false,
                    balance = Balance(0, 0),
                    transactions = emptyList(),
                    addresses = null,
                    error = null
                )
            }

            publishAddresses(info, kit)
            val seedPrimary = withContext(Dispatchers.Default) { runCatching { kit.seedPrimaryAddress() }.getOrNull() }
            AddWalletStart.startSignallingOpen(
                start = { WalletManager.start() },
                opened = {
                    AddWalletStart.walletFileVerified(
                        isOpen = kit.isWalletOpen,
                        filePrimary = kit.checkedWalletFilePrimaryAddress,
                        seedPrimary = seedPrimary,
                        state = kit.syncStateFlow.value
                    )
                },
                onOpened = onOpened
            )
            // Second line of defense: the kit reports a wallet-level failure
            // (recovery/creation error) through its sync state, not an
            // exception. Treat it as a failed add so the row is rolled back
            // instead of persisting a wallet that can never open.
            val startState = kit.syncStateFlow.value
            if (startState is SyncState.NotSynced && isWalletLevelStartError(startState.error)) {
                throw WalletOpenException(startState.error.message ?: "Wallet could not be created")
            }
            publishAddresses(info, kit)
            return true
        } catch (e: DuplicateWalletException) {
            Timber.w("addWallet rejected: duplicate of ${e.existingName}")
            _walletState.update { it.copy(isInitializing = false, error = e.message) }
            return false
        } catch (e: InvalidSeedException) {
            // Expected user error (nothing was persisted): no stack trace.
            Timber.w("addWallet rejected: invalid seed")
            _walletState.update { it.copy(isInitializing = false, error = e.message) }
            return false
        } catch (e: Exception) {
            Timber.e(e, "Failed to add wallet")
            // Roll back cleanly: remove the half-added wallet and put the
            // previous active wallet back in charge (its kit was already torn
            // down by WalletManager.initialize, so reopen it).
            persisted?.let { rollbackFailedAdd(it, previousActive) }
            _walletState.update {
                it.copy(isInitializing = false, error = e.message ?: "Failed to create wallet")
            }
            return false
        }
    }

    /**
     * Undo a wallet add that failed after persisting: wipe the new row's
     * secrets + store entry, restore the previous active wallet, and reopen
     * its kit so the session keeps running (H1: an invalid restore must not
     * brick the session or steal active).
     */
    private suspend fun rollbackFailedAdd(added: WalletInfo, previous: WalletInfo?) {
        Timber.w("Rolling back failed wallet add ${added.id} (${added.name})")
        try {
            // A wallet-level start error may already have scheduled a node
            // failover; it belongs to the failed row, not the one we restore.
            failoverJob?.cancel()
            failoverAttempts = 0
            cancelKitObservers()
            WalletManager.stopAndRelease()
            // The attempted restore may have opened pre-existing recovery files.
            // Keep all artifacts rather than guessing which keys are disposable.
            secrets.deleteWalletSecrets(added.id)
            store.removeWallet(added.id)
            prefs.edit().remove(added.keyPrefix + RESTORED_FROM_SEED_SUFFIX).apply()
            store.setActiveWalletId(previous?.id)
            val list = store.wallets()
            _wallets.value = list
            val prev = previous?.let { p -> list.firstOrNull { it.id == p.id } }
            _activeWallet.value = prev
            _walletState.update { it.copy(addresses = null) }
            _walletSessionId.value += 1
            refreshHasWallet()
            if (prev != null) {
                paintCachedState(prev)
                WidgetDataStore.showWallet(context, prev.cachedBalance ?: 0L, prev.cachedUnlockedBalance ?: 0L, "connecting")
                redrawWidgets()
                openActiveWallet()
            } else {
                WidgetDataStore.showNoWallet(context)
                redrawWidgets()
            }
        } catch (e: Exception) {
            Timber.e(e, "rollbackFailedAdd failed")
        }
    }

    private fun existingPinHash(): String? {
        _wallets.value.forEach { w ->
            secrets.pinHash(w.id)?.let { return it }
        }
        return null
    }

    // =========================================================================
    // Two-phase instant switch (iOS 2dc6eb7 port)
    // =========================================================================

    /**
     * Bumped by every phase-1 repaint. Phase 2 of an in-flight switch compares
     * it before attaching observers so a wallet tapped mid-swap (coalesced
     * below) never ends up with the previous target's kit under its name.
     */
    private var switchGeneration = 0
    private var switchInFlight = false

    /**
     * Open whatever wallet is active and keep going until no tap repainted
     * for another one meanwhile (openActiveWallet bails on a stale
     * generation). Every mutex-held open goes through here so a wallet tapped
     * during the post-unlock open, a node change or a switch is honoured.
     */
    private suspend fun openActiveWalletSettled() {
        switchInFlight = true
        try {
            var gen: Int
            do {
                gen = switchGeneration
                openActiveWallet()
            } while (gen != switchGeneration)
        } finally {
            switchInFlight = false
        }
    }

    /**
     * Returns true when the tap was taken (the switcher may collapse), false
     * when another lifecycle transition (delete, reset, node change, add) owns
     * the mutex — the caller keeps the rows open, as iOS does.
     */
    fun switchWallet(id: String): Boolean {
        val outgoing = _activeWallet.value
        if (outgoing?.id == id) return false
        // Its row stays visible until the queued delete runs; it must not become active meanwhile.
        if (id in pendingDeleteIds) return false
        val target = _wallets.value.firstOrNull { it.id == id } ?: return false
        val locked = walletMutationMutex.tryLock()
        // A switch is already tearing down / opening: repaint for the new
        // target now and let that switch's phase 2 open whatever is active
        // when it gets there (last tap wins). Any other transition: drop.
        if (!locked && !switchInFlight) return false
        val coalesced = !locked

        // ---- Phase 1: synchronous repaint under the new identity ----
        val oldKit = WalletManager.kit
        val outgoingBalance = oldKit?.balanceToSave()

        // Cancel old collectors BEFORE anything async — the old wallet must
        // not republish into the new wallet's UI, even for a frame.
        cancelKitObservers()
        failoverJob?.cancel()
        failoverAttempts = 0

        _activeWallet.value = target
        store.setActiveWalletId(target.id)
        _walletState.update {
            it.copy(
                balance = Balance(target.cachedBalance ?: 0L, target.cachedUnlockedBalance ?: 0L),
                transactions = emptyList(),
                addresses = null,
                syncState = SyncState.Connecting(waiting = false),
                error = null
            )
        }
        // No in-memory seed may survive the switch.
        _pendingSeed.value = null
        _walletSessionId.value += 1
        switchGeneration += 1

        // Widget shows the new active wallet's cached data immediately, and no rows of the wallet just left.
        WidgetDataStore.showWallet(context, target.cachedBalance ?: 0L, target.cachedUnlockedBalance ?: 0L, "connecting")

        if (coalesced) {
            Timber.d("switchWallet: coalesced onto the in-flight switch -> ${target.id}")
            // The kit being started is for the wallet just left: don't wait out its first node contact.
            WalletManager.abandonStart()
            viewModelScope.launch(Dispatchers.IO) { WalletWidget.updateAll(context) }
            return true
        }
        switchInFlight = true

        // ---- Phase 2: async persist outgoing + full teardown + reopen ----
        viewModelScope.launch {
            try {
                // (switchInFlight stays true until openActiveWalletSettled
                // clears it, so taps during the persist/teardown coalesce too.)
                // The widget redraw and the outgoing cache are best effort: a
                // failure there must not skip the reopen below, or the old kit
                // keeps running under the new wallet's name.
                try {
                    // RemoteViews + logo bitmap per widget: off the main thread so
                    // the collapse animation above stays smooth.
                    withContext(Dispatchers.IO) { WalletWidget.updateAll(context) }
                } catch (e: Exception) {
                    Timber.w(e, "switchWallet: widget redraw failed")
                }
                // The outgoing kit still runs for the wallet just left.
                if (outgoing != null && outgoingBalance != null && WalletManager.kit === oldKit &&
                    WalletManager.currentWalletId == outgoing.derivedWalletId
                ) {
                    try {
                        // Merge cached fields onto the freshest row — writing the
                        // captured copy back would revert a concurrent rename etc.
                        // Its primary address was cached when its list was published.
                        mergeWalletUpdate(outgoing.id) {
                            it.copy(
                                cachedBalance = outgoingBalance.all,
                                cachedUnlockedBalance = outgoingBalance.unlocked
                            )
                        }
                    } catch (e: Exception) {
                        Timber.w(e, "switchWallet: caching the outgoing balance failed")
                    }
                }
                // KitManager allows exactly one running kit — await teardown
                // before opening the new wallet.
                WalletManager.stopAndRelease()
                openActiveWalletSettled()
            } catch (e: Exception) {
                Timber.e(e, "switchWallet phase 2 failed")
                _walletState.update {
                    it.copy(syncState = SyncState.NotSynced(MoneroKit.SyncError.NotStarted), error = e.message)
                }
            } finally {
                // openActiveWalletSettled clears it too; a failure before it must not leave later
                // taps coalescing onto a switch that is over.
                switchInFlight = false
                walletMutationMutex.unlock()
            }
        }
        return true
    }

    /**
     * Read-modify-write a wallet row against the FRESH store state (M2):
     * re-reading right before the write means an update that landed while a
     * caller was suspended (rename, restore height, subaddress indices) is
     * never reverted by writing back a stale captured copy.
     * Returns the resulting row, or null when the wallet no longer exists.
     */
    private fun mergeWalletUpdate(id: String, transform: (WalletInfo) -> WalletInfo): WalletInfo? {
        val row = store.wallets().firstOrNull { it.id == id } ?: return null
        val updated = transform(row)
        if (updated != row) {
            store.updateWallet(updated)
            _wallets.value = store.wallets()
            if (_activeWallet.value?.id == id) {
                _activeWallet.value = updated
            }
        }
        return updated
    }

    /** This kit's balance once its wallet file has opened ([SavedBalance]). The kit sets the address after the balance: read it first. */
    private fun MoneroKit.balanceToSave(): Balance? {
        val opened = checkedWalletFilePrimaryAddress != null
        return SavedBalance.of(balance, opened)
    }

    /**
     * Persist the live balance of the active wallet into the store. Its primary
     * address is cached only by [publishAddresses], after the key checks.
     */
    private fun snapshotActiveWalletCache() {
        val active = _activeWallet.value ?: return
        val kit = WalletManager.kit ?: return
        if (WalletManager.currentWalletId != active.derivedWalletId) return
        val balance = kit.balanceToSave() ?: return
        // Merge ONLY the cached fields onto the freshest row.
        mergeWalletUpdate(active.id) {
            it.copy(
                cachedBalance = balance.all,
                cachedUnlockedBalance = balance.unlocked
            )
        }
    }

    // =========================================================================
    // Rename / delete
    // =========================================================================

    /**
     * Persist a drag reorder: [movedId] lands right before [beforeId] (or
     * last). Store order is what the switcher shows; the active wallet keeps
     * its slot like any other row.
     */
    fun reorderWallets(movedId: String, beforeId: String?) {
        val fresh = store.wallets()
        val reordered = WalletStore.reordered(fresh, movedId, beforeId)
        if (reordered == fresh) return
        store.saveWallets(reordered)
        _wallets.value = reordered
    }

    fun renameWallet(id: String, name: String, emoji: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        mergeWalletUpdate(id) { it.copy(name = trimmed, emoji = emoji.ifEmpty { it.emoji }) }
    }

    /**
     * Delete one wallet and its retained recovery files, then cancel all
     * per-wallet work. Auto-switches to the first remaining
     * wallet, or falls back to Welcome when none remain.
     */
    fun deleteWallet(id: String) {
        val target = _wallets.value.firstOrNull { it.id == id } ?: return
        Timber.i("deleteWallet: ${target.id} (${target.name})")
        pendingDeleteIds += id

        viewModelScope.launch {
            try {
                walletMutationMutex.withLock {
                    // Decided under the lock: a tap that coalesced onto a switch in flight may have made
                    // this wallet active while the delete waited.
                    deleteWalletLocked(id, wasActive = _activeWallet.value?.id == id)
                }
            } finally {
                pendingDeleteIds -= id
            }
        }
    }

    private suspend fun deleteWalletLocked(id: String, wasActive: Boolean) {
        val removed = store.wallets().firstOrNull { it.id == id } ?: return
        // Cancel per-wallet work first so nothing fires against the next wallet.
        if (wasActive) {
            cancelKitObservers()
            failoverJob?.cancel()
            failoverAttempts = 0
            WalletManager.clear()
        }

        // Explicit removal includes recovery copies, but never files referenced by another row.
        val otherIds = (store.wallets().filterNot { it.id == id }.flatMap { it.allCacheIds } +
            listOfNotNull(WalletMigration.legacyCacheId(prefs))).toSet()
        if (!store.hasUndecodableRows()) {
            withContext(NonCancellable + Dispatchers.IO) {
                (removed.allCacheIds - otherIds).forEach { deleteWalletFiles(it) }
            }
        }
        // The last shared QR image holds a receive address, maybe this wallet's. The file is not keyed by
        // wallet, and each share makes it again. Before the secrets go: a cancel here leaves the row whole.
        withContext(NonCancellable + Dispatchers.IO) { File(context.cacheDir, "shared").deleteRecursively() }
        secrets.deleteWalletSecrets(id)
        // Its last balance and its recent incoming transaction IDs (a plain preferences file).
        MoneyArrivesStore.get(context).forget(id)
        store.removeWallet(id)
        // Its rows elsewhere go back to "Sent" and "Received".
        SendNameStore.get(context).removeWallet(id)
        prefs.edit()
            .remove("wallet.$id.selected_address_index")
            .remove(removed.keyPrefix + RESTORED_FROM_SEED_SUFFIX)
            .remove(removed.keyPrefix + RESTORE_HINT_DISMISSED_SUFFIX)
            .apply()
        val remaining = store.wallets()
        _wallets.value = remaining

        if (!wasActive) {
            refreshHasWallet()
            return
        }

        // A wallet with its own delete queued must not become active.
        val next = remaining.firstOrNull { it.id !in pendingDeleteIds }
        if (next != null) {
            store.setActiveWalletId(next.id)
            _activeWallet.value = next
            _walletState.update {
                it.copy(
                    balance = Balance(next.cachedBalance ?: 0L, next.cachedUnlockedBalance ?: 0L),
                    transactions = emptyList(),
                    addresses = null,
                    syncState = SyncState.Connecting(waiting = false),
                    error = null
                )
            }
            _walletSessionId.value += 1
            // The widget must not keep the deleted wallet's balance and rows.
            WidgetDataStore.showWallet(context, next.cachedBalance ?: 0L, next.cachedUnlockedBalance ?: 0L, "connecting")
            redrawWidgets()
            refreshHasWallet()
            openActiveWallet()
        } else {
            store.setActiveWalletId(null)
            _activeWallet.value = null
            _pendingSeed.value = null
            _pin.value = null
            _isLocked.value = false
            _walletSessionId.value += 1
            _walletState.value = WalletState(hasWallet = false)
            WidgetDataStore.showNoWallet(context)
            redrawWidgets()
        }
    }

    /**
     * Full local wipe of ALL wallets (PIN brute-force protection / "Forgot
     * PIN" / Settings "Remove All Wallets from Device"). Wallet caches are
     * deleted immediately. Global app settings
     * (theme, currency, nodes, auto-lock) are PRESERVED.
     */
    fun removeWallet() {
        // NonCancellable: this runs while the UI navigates away, and a half-done
        // wipe (kit stopped, seed still on disk) is worse than either outcome.
        viewModelScope.launch(NonCancellable) {
            walletMutationMutex.withLock { removeWalletLocked() }
        }
    }

    private suspend fun removeWalletLocked() {
        run {
            try {
                cancelKitObservers()
                failoverJob?.cancel()
                WalletManager.clear()

                val all = store.wallets()
                withContext(Dispatchers.IO) {
                    // An explicit full wipe also removes retained or unrecognized wallet artifacts.
                    val diskIds = Helper.getWalletRoot(context).listFiles().orEmpty()
                        .map { WalletCacheIds.cacheBaseName(it.name) }
                        .filter { WalletCacheIds.isCacheIdShaped(it) }
                    (all.flatMap { it.allCacheIds } + diskIds).toSet().forEach { deleteWalletFiles(it) }
                }
                all.forEach { secrets.deleteWalletSecrets(it.id) }
                // A row that does not decode has no id here: its seed goes with this sweep of every wallet's
                // keys. A store that cannot list its keys must not stop the wipe.
                runCatching { secrets.deleteAllWalletSecrets() }
                    .onFailure { Timber.e(it, "Remove All: could not sweep the wallet secrets") }
                prefs.edit().apply {
                    all.forEach {
                        remove("wallet.${it.id}.selected_address_index")
                        remove(it.keyPrefix + RESTORED_FROM_SEED_SUFFIX)
                        remove(it.keyPrefix + RESTORE_HINT_DISMISSED_SUFFIX)
                    }
                }.apply()
                store.deleteAll()
                // The full wipe takes the payment links and their envelope words too. A failed
                // wipe must not keep the app unlocked with the old state: the reset below still runs.
                try {
                    PaymentLinkStore.wipe(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Remove All: could not remove the payment links")
                }
                resetFailedAttempts()
                // The next first wallet sets biometrics up again, with a new key.
                biometrics.disable()

                // Widget cache holds the removed wallets' balance and recent tx hashes.
                context.getSharedPreferences("monero_widget_data", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .apply()
                // The Price widget's charts go too, as on iOS (WidgetDataManager.clear).
                context.getSharedPreferences("monero_widget_charts", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .apply()
                // A redraw that throws must not skip the rest of the wipe: the reset below still runs.
                try {
                    withContext(Dispatchers.IO) { WalletWidget.updateAll(context) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Remove All: could not redraw the widgets")
                }

                // OpenAlias pins record which names were paid.
                OpenAliasPinStore.create(context).clearAll()

                // The names of sends between the removed wallets.
                SendNameStore.get(context).wipe()

                // The contacts of this phone.
                one.monero.moneroone.core.contacts.ContactStore.get(context).wipe()

                // Reset state
                _wallets.value = emptyList()
                _activeWallet.value = null
                _seedVerification.value = emptyMap()
                _pendingSeed.value = null
                _pin.value = null
                _isLocked.value = true
                _walletSessionId.value += 1
                _walletState.value = WalletState(hasWallet = false)

                // Money arrives holds each wallet's last balance and recent incoming transaction IDs. After
                // the reset: the Wallet screen saves them for the open wallet, and none is open now.
                MoneyArrivesStore.get(context).wipe()
                // The last shared QR image holds a receive address.
                withContext(Dispatchers.IO) { File(context.cacheDir, "shared").deleteRecursively() }
            } catch (e: Exception) {
                Timber.e(e, "Failed to remove wallets")
                _walletState.update { it.copy(error = e.message) }
            }
        }
    }

    // =========================================================================
    // Kit observers
    // =========================================================================

    private var kitObserverJobs: List<Job> = emptyList()

    /** The kit instance the current collectors are attached to (null = none). */
    private var observedKit: MoneroKit? = null

    /** Sync status last written for the widget by the current collectors (null = none yet). */
    private var widgetSyncStatus: String? = null

    /**
     * Widget redraws (RemoteViews, a logo bitmap and binder calls per widget) run on one IO worker,
     * coalesced: sync reports land every couple of seconds and used to redraw on Main, stalling taps.
     */
    private val widgetRedraws: Channel<Unit> by lazy {
        Channel<Unit>(Channel.CONFLATED).also { redraws ->
            viewModelScope.launch(Dispatchers.IO) {
                for (ignored in redraws) WalletWidget.updateAll(context)
            }
        }
    }

    private fun redrawWidgets() {
        widgetRedraws.trySend(Unit)
    }

    private fun cancelKitObservers() {
        kitObserverJobs.forEach { it.cancel() }
        kitObserverJobs = emptyList()
        observedKit = null
        nodeLoginCheck.reset()
    }

    /**
     * Observe the given kit instance DIRECTLY (not the WalletManager mirror
     * flows) so a replaced kit can never replay stale values into a new
     * wallet's UI. Collectors are cancelled on every re-init/switch/delete.
     */
    private fun setupKitObservers(kit: MoneroKit) {
        cancelKitObservers()
        observedKit = kit
        widgetSyncStatus = null

        kitObserverJobs = listOf(
            viewModelScope.launch {
                kit.syncStateFlow.collect { syncState ->
                    // Skip the constructor default so it can't stomp the
                    // Connecting state painted by the switch/open path.
                    if (syncState is SyncState.NotSynced && syncState.error is MoneroKit.SyncError.NotStarted) {
                        return@collect
                    }
                    when (syncState) {
                        is SyncState.NotSynced -> {
                            Timber.d("SyncState: NotSynced, error=${syncState.error}")
                            maybeFailover(syncState)
                            WalletManager.nodeOf(kit)?.let { (node, login) ->
                                nodeLoginCheck.onSyncError(syncState, node, login)
                            } ?: nodeLoginCheck.reset()
                        }
                        is SyncState.Connecting -> {
                            Timber.d("SyncState: Connecting, waiting=${syncState.waiting}")
                        }
                        is SyncState.Syncing -> {
                            Timber.d("SyncState: Syncing, progress=${syncState.progress}")
                            failoverAttempts = 0
                        }
                        is SyncState.Synced -> {
                            Timber.d("SyncState: Synced")
                            failoverAttempts = 0
                            // Balance is authoritative once synced (covers the
                            // drained-wallet edge the drop(1) below can hide).
                            val syncedBalance = kit.balance
                            _walletState.update { it.copy(balance = syncedBalance) }
                            // The widget has the same edge.
                            if (WidgetDataStore.saveBalanceIfChanged(context, syncedBalance.all, syncedBalance.unlocked)) redrawWidgets()
                            snapshotActiveWalletCache()
                            // wallet2 grows its subaddress table when funds reach an index near its end.
                            _activeWallet.value?.let { active ->
                                viewModelScope.launch { publishAddresses(active, kit) }
                            }
                        }
                    }
                    if (syncState !is SyncState.NotSynced) nodeLoginCheck.reset()
                    _walletState.update { it.copy(syncState = syncState) }
                    val statusKey = when (syncState) {
                        is SyncState.Synced -> "synced"
                        is SyncState.Syncing -> "syncing"
                        is SyncState.Connecting -> "connecting"
                        else -> "offline"
                    }
                    // Syncing reports every couple of seconds; the widget shows only the status.
                    if (statusKey != widgetSyncStatus) {
                        widgetSyncStatus = statusKey
                        WidgetDataStore.saveSyncStatus(context, statusKey)
                        redrawWidgets()
                    }
                }
            },
            viewModelScope.launch {
                // A kit that hears nothing from its node ends in the node error (ConnectStall). Data from the
                // node (wallet2's byte count) is an answer, also before the kit reports a block.
                val stall = ConnectStall(ConnectStall.timeoutMs(proxied = !WalletManager.kitProxy.isNullOrEmpty()))
                while (true) {
                    delay(ConnectStall.CHECK_INTERVAL_MS)
                    val online = NetworkMonitor.isConnected.value
                    val state = kit.syncStateFlow.value
                    // Read only while reaching the node: a getter on the open wallet, under the kit's read lock.
                    val bytes = if (state is SyncState.Connecting && !state.waiting) kit.bytesReceived else null
                    if (bytes != null) Timber.d("SyncState: reaching the node, %d bytes from it", bytes)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (stall.check(state, online, bytes, now) && onConnectStall(kit)) stall.rearm(now)
                }
            },
            viewModelScope.launch {
                // drop(1): the StateFlow's initial Balance(0,0) default must not
                // overwrite the cached balance painted during a switch.
                kit.balanceFlow.drop(1).collect { balance ->
                    Timber.d("Balance updated")
                    _walletState.update { it.copy(balance = balance) }
                    persistCachedBalance(balance)
                    // Update balance widget
                    WidgetDataStore.saveBalance(context, balance.all, balance.unlocked)
                    redrawWidgets()
                }
            },
            viewModelScope.launch {
                kit.allTransactionsFlow.drop(1).collect { transactions ->
                    Timber.d("Transactions updated: count=${transactions.size}")
                    _walletState.update { it.copy(transactions = transactions) }
                    requestReceiveReconciliation()
                    // Update transactions widget (store last 4 for the iOS-style large layout)
                    WidgetDataStore.saveTransactions(context, WidgetDataStore.transactionRows(transactions))
                    redrawWidgets()
                }
            }
        )
    }

    /**
     * [kit] has stayed in Connecting past ConnectStall's time limit: its node does not answer. Show the
     * node error and fail over, as for a start that failed. A later answer from the kit replaces the error.
     * With no failover (a node the user picked, or every default tried), the session restarts on the same
     * node and route, so the next request dials a new connection: a stalled stream otherwise waits out
     * wallet2's 3.5 min RPC timeout. True when the stall check counts again, for a next restart.
     */
    private fun onConnectStall(kit: MoneroKit): Boolean {
        if (observedKit !== kit) return false
        val error = ConnectStall.error()
        Timber.w("SyncState: still connecting after the time limit, no answer from the node")
        _walletState.update { it.copy(syncState = error) }
        val failover = maybeFailover(error)
        return when (ConnectStall.recovery(failover, TorNetwork.current.waitsForTor, BroadcastsInFlight.count.value)) {
            ConnectStall.Recovery.FAILOVER -> false
            ConnectStall.Recovery.WAIT -> {
                Timber.d("SyncState: no restart now (a send in flight, or Tor not ready), at the next stall")
                true
            }
            ConnectStall.Recovery.RESTART -> {
                WalletManager.recycleConnection("no answer from the node")
                true
            }
        }
    }

    private fun persistCachedBalance(balance: Balance) {
        val active = _activeWallet.value ?: return
        mergeWalletUpdate(active.id) {
            it.copy(cachedBalance = balance.all, cachedUnlockedBalance = balance.unlocked)
        }
    }

    // --- PBKDF2 PIN hashing ---

    private companion object {
        const val FAILOVER_RETRY_DELAY_MS = 5_000L

        // PIN rate limiting thresholds: PinFailureRule (30 s wait from 5, 5 min from 10, wipe at 20).
        const val RATE_LIMIT_WIPE_ATTEMPTS = PinFailureRule.WIPE_AT

        // Failed attempts on the unlock screen only (see getUnlockFailedAttempts).
        const val UNLOCK_FAIL_COUNT_KEY = "pin_unlock_fail_count"

        // When the last failure started the lockout, on the boot clock (LockClock).
        const val PIN_FAIL_STAMP_KEY = "pin_fail_stamp"

        // The failure count whose lockout has run out: a reboot after it does not start it again.
        const val PIN_LOCKOUT_SERVED_KEY = "pin_lockout_served"

        // 1.1.0 and older: wall-clock times the user could set (android-findings M3). Only removed now.
        const val LEGACY_PIN_FAIL_TIMESTAMP_KEY = "pin_fail_timestamp"
        const val LEGACY_BACKGROUND_TIMESTAMP_KEY = "background_timestamp"

        // Set once the cached primary addresses of older builds were dropped.
        const val CACHED_ADDRESSES_CHECKED_KEY = "wallet_store.cached_addresses_checked"

        // Legacy keys (after WalletInfo.keyPrefix) from the 1.0.9 (15) restore hint. The app only removes them now.
        const val RESTORED_FROM_SEED_SUFFIX = ".restored_from_seed"
        const val RESTORE_HINT_DISMISSED_SUFFIX = ".empty_restore_hint_dismissed"
    }

    // --- PIN rate limiting (GLOBAL — lockout is app-wide) ---

    private val _pinLockoutSeconds = MutableStateFlow(0L)
    val pinLockoutSeconds: StateFlow<Long> = _pinLockoutSeconds.asStateFlow()

    private val _pinAttemptsRemaining = MutableStateFlow(RATE_LIMIT_WIPE_ATTEMPTS)
    val pinAttemptsRemaining: StateFlow<Int> = _pinAttemptsRemaining.asStateFlow()

    private fun getFailedAttempts(): Int {
        return encryptedPrefs.getInt("pin_fail_count", 0)
    }

    /**
     * Failed attempts on the unlock screen only: the count the wipe reads, as in 1.1.0 (audit 2, UB1). A PIN
     * gate inside the unlocked app (Backup Seed, Change PIN, send, the Biometrics switch) shares the waits of
     * [getFailedAttempts] but never moves this count, so a user who opens the app by fingerprint and types
     * wrong PINs at a gate is never wiped for it. From the 10th wrong PIN in a row a gate failure locks the
     * app (android-findings M3, [PinFailureRule.locksApp]), so the gates are no endless way to guess. Builds
     * before this key had one count; they start from it.
     */
    private fun getUnlockFailedAttempts(): Int =
        if (encryptedPrefs.contains(UNLOCK_FAIL_COUNT_KEY)) encryptedPrefs.getInt(UNLOCK_FAIL_COUNT_KEY, 0)
        else getFailedAttempts()

    /**
     * [atUnlock]: the failure was on the unlock screen, so it counts toward the wipe too; one at a gate
     * inside the app may lock the app.
     */
    private fun recordFailedAttempt(atUnlock: Boolean) {
        val before = PinFailCounts(lockout = getFailedAttempts(), wipe = getUnlockFailedAttempts())
        val after = PinFailureRule.afterWrongPin(before, atUnlock)
        val unlockCount = after.wipe
        val editor = encryptedPrefs.edit()
            .putInt("pin_fail_count", after.lockout)
            .putInt(UNLOCK_FAIL_COUNT_KEY, unlockCount)
            .remove(PIN_LOCKOUT_SERVED_KEY)
            .remove(LEGACY_PIN_FAIL_TIMESTAMP_KEY)
        LockClock.write(editor, PIN_FAIL_STAMP_KEY, LockClock.now(getApplication())).apply()
        _pinAttemptsRemaining.value = (RATE_LIMIT_WIPE_ATTEMPTS - unlockCount).coerceAtLeast(0)
        if (PinFailureRule.locksApp(atUnlock, after.lockout)) {
            Timber.w("Too many wrong entries at an in-app gate: the app locks")
            _isLocked.value = true
        }
    }

    private fun resetFailedAttempts() {
        // Nothing to reset on almost every unlock: skip the encrypted write.
        if (getFailedAttempts() != 0 || getUnlockFailedAttempts() != 0 ||
            LockClock.read(encryptedPrefs, PIN_FAIL_STAMP_KEY) != null ||
            encryptedPrefs.contains(LEGACY_PIN_FAIL_TIMESTAMP_KEY)
        ) {
            val editor = encryptedPrefs.edit()
                .putInt("pin_fail_count", 0)
                .putInt(UNLOCK_FAIL_COUNT_KEY, 0)
                .remove(PIN_LOCKOUT_SERVED_KEY)
                .remove(LEGACY_PIN_FAIL_TIMESTAMP_KEY)
            LockClock.remove(editor, PIN_FAIL_STAMP_KEY).apply()
        }
        _pinAttemptsRemaining.value = RATE_LIMIT_WIPE_ATTEMPTS
        _pinLockoutSeconds.value = 0L
    }

    // The counters live in EncryptedSharedPreferences (Keystore-backed
    // decrypts): read them off Main so the keypad never waits on them.
    suspend fun shouldWipeWallet(): Boolean = withContext(Dispatchers.IO) {
        PinFailureRule.wipes(getUnlockFailedAttempts())
    }

    suspend fun getRemainingLockoutMs(): Long = withContext(Dispatchers.IO) { remainingLockoutMs() }

    /**
     * The lockout runs on the boot clock (LockClock), so a clock set forward does not end it. After a reboot
     * the time served is not known: the lockout starts again, unless it had already run out.
     */
    private fun remainingLockoutMs(): Long {
        val attempts = getFailedAttempts()
        val delayMs = PinFailureRule.waitMs(attempts)
        if (delayMs == 0L) return 0L
        if (encryptedPrefs.getInt(PIN_LOCKOUT_SERVED_KEY, -1) == attempts) return 0L
        val now = LockClock.now(getApplication())
        val remaining = LockClock.remainingMs(delayMs, LockClock.read(encryptedPrefs, PIN_FAIL_STAMP_KEY), now)
        when (remaining) {
            null -> LockClock.write(encryptedPrefs.edit(), PIN_FAIL_STAMP_KEY, now).apply()
            0L -> encryptedPrefs.edit().putInt(PIN_LOCKOUT_SERVED_KEY, attempts).apply()
        }
        return remaining ?: delayMs
    }

    suspend fun refreshLockoutState() = withContext(Dispatchers.IO) {
        val remaining = remainingLockoutMs()
        _pinLockoutSeconds.value = (remaining + 999) / 1000 // ceil to seconds
        _pinAttemptsRemaining.value = (RATE_LIMIT_WIPE_ATTEMPTS - getUnlockFailedAttempts()).coerceAtLeast(0)
    }

    // PBKDF2 itself lives in PinHash (native rounds through the kit).
    private suspend fun hashPin(pin: String): String = withContext(Dispatchers.Default) {
        PinHash.create(pin)
    }

    private suspend fun verifyPinHash(pin: String, stored: String): Boolean = withContext(Dispatchers.Default) {
        PinHash.verify(pin, stored)
    }

    /** Reads encrypted storage: call from a background dispatcher. */
    private fun storedPinHash(): String? {
        _activeWallet.value?.let { active ->
            secrets.pinHash(active.id)?.let { return it }
        }
        return existingPinHash()
    }

    private suspend fun migratePinIfNeeded(pin: String, storedHash: String) {
        if (PinHash.needsRehash(storedHash)) {
            val newHash = hashPin(pin)
            withContext(Dispatchers.IO) {
                _wallets.value.forEach { secrets.savePinHash(it.id, newHash) }
            }
            Timber.d("PIN hash migrated to current format (${PinHash.ITERATIONS} iterations)")
        }
    }

    /**
     * Set the app-wide PIN. The hash is written to EVERY wallet's per-wallet
     * entry in encrypted storage (iOS keeps per-wallet pinhash/salt).
     */
    suspend fun setPin(pin: String) {
        val pinHash = hashPin(pin)
        // Under the lifecycle mutex so an add in flight cannot inherit a
        // stale hash and leave one wallet on a different PIN.
        walletMutationMutex.withLock {
            withContext(Dispatchers.IO) {
                store.wallets().forEach { secrets.savePinHash(it.id, pinHash) }
            }
        }
        _pin.value = pin
        _isLocked.value = false
        // Only mark wallet as having been fully set up after PIN is also saved
        refreshHasWallet()
        // The generated seed has been persisted encrypted by now; drop the copy
        // held for the confirmation step rather than keeping it for the session.
        _pendingSeed.value = null
        fetchPrice()
    }

    /**
     * One PIN check at a time: two checks in flight (a fast backspace and retype
     * during a check) could both pass the lockout check, and one failure could
     * be lost in the counter's read and write.
     */
    private val pinCheckMutex = Mutex()

    suspend fun verifyPin(enteredPin: String): Boolean {
        return pinCheckMutex.withLock {
            // Rate limiting + stored hash: encrypted reads, off Main.
            val storedHash = withContext(Dispatchers.IO) {
                if (remainingLockoutMs() > 0) null else storedPinHash()
            } ?: return false

            val t0 = android.os.SystemClock.elapsedRealtime()
            val isValid = verifyPinHash(enteredPin, storedHash)
            Timber.d("verifyPin: PBKDF2 check took ${android.os.SystemClock.elapsedRealtime() - t0} ms")

            if (isValid) {
                withContext(Dispatchers.IO) {
                    resetFailedAttempts()
                    // A 1.1.0 user with biometrics on gets the bound key with this PIN.
                    biometrics.pinVerified()
                }
                migratePinIfNeeded(enteredPin, storedHash)
                _pin.value = enteredPin
                _isLocked.value = false
                viewModelScope.launch { walletMutationMutex.withLock { openActiveWalletSettled() } }
            } else {
                withContext(Dispatchers.IO) { recordFailedAttempt(atUnlock = true) }
                refreshLockoutState()
            }

            isValid
        }
    }

    /**
     * PIN check for re-authorising a sensitive action (broadcasting a
     * transaction, showing the seed, changing the PIN) without unlocking or
     * re-initialising the wallet. Shares the unlock rate limiter, and locks the
     * app from the 10th wrong PIN in a row, so this cannot be used as an
     * unthrottled PIN oracle. It never moves the wipe count (see
     * getUnlockFailedAttempts). Returns false without a check while a lockout runs.
     */
    suspend fun verifyPinForAction(enteredPin: String): Boolean {
        return pinCheckMutex.withLock {
            val storedHash = withContext(Dispatchers.IO) {
                if (remainingLockoutMs() > 0) null else storedPinHash()
            } ?: return false
            val isValid = verifyPinHash(enteredPin, storedHash)

            if (isValid) {
                withContext(Dispatchers.IO) {
                    resetFailedAttempts()
                    biometrics.pinVerified()
                }
                migratePinIfNeeded(enteredPin, storedHash)
            } else {
                withContext(Dispatchers.IO) { recordFailedAttempt(atUnlock = false) }
                refreshLockoutState()
            }

            isValid
        }
    }

    /**
     * Change the app-wide PIN. Two-pass over all wallets (port of iOS
     * `reencryptAllWallets`): first verify every wallet's secret is readable,
     * then write the new hash for every wallet in one write, so a failure or a
     * process kill leaves every wallet on the old PIN or every wallet on the
     * new one (iOS IG4, IG5). The seeds are not encrypted with the PIN and are
     * not written here.
     */
    suspend fun changePin(oldPin: String, newPin: String): Boolean {
        if (!verifyPinForAction(oldPin)) return false

        val allWallets = _wallets.value
        // Pass 1: every wallet's seed must be readable before anything is written.
        val readable = withContext(Dispatchers.IO) {
            allWallets.all { it.isViewOnly || secrets.hasSeed(it.id) }
        }
        if (!readable) {
            Timber.e("changePin aborted: not all wallet secrets readable")
            return false
        }

        // Pass 2: write the new hash everywhere, serialized against adds so
        // a wallet added mid-change cannot keep the old hash.
        val pinHash = hashPin(newPin)
        val saved = walletMutationMutex.withLock {
            withContext(Dispatchers.IO) {
                secrets.savePinHashes(store.wallets().map { it.id }, pinHash)
            }
        }
        if (!saved) {
            Timber.e("changePin failed: the write did not reach the store")
            return false
        }
        _pin.value = newPin
        return true
    }

    // =========================================================================
    // Secret export (gated on expected wallet id — iOS a31683d)
    // =========================================================================

    /**
     * Seed of the ACTIVE wallet. [expectedWalletId] (captured when the
     * secret-export screen opened) is required, so a mid-view wallet switch can
     * never leak another wallet's seed; returns null on mismatch or when no seed
     * is stored. The create flow's phrase is never served here: that flow reads
     * [pendingSeed] (iOS a31683d class).
     */
    fun getSeedPhrase(expectedWalletId: String): List<String>? {
        val active = _activeWallet.value
        if (active == null || active.id != expectedWalletId) {
            Timber.w("getSeedPhrase: wallet mismatch (expected $expectedWalletId, active ${active?.id})")
            return null
        }
        return backupSeedOf(active)?.words
    }

    fun getSeedType(expectedWalletId: String): SeedType? {
        val active = _activeWallet.value
        if (active == null || active.id != expectedWalletId) return null
        return backupSeedOf(active)?.type
    }

    /**
     * True when the words [getSeedPhrase] serves for this wallet open it only
     * with its passphrase: Backup Seed then adds "This wallet also needs its
     * passphrase." (iOS BackupView needsPassphrase).
     */
    fun seedNeedsPassphrase(expectedWalletId: String): Boolean {
        val active = _activeWallet.value
        if (active == null || active.id != expectedWalletId) return false
        return backupSeedOf(active)?.needsPassphrase == true
    }

    private fun backupSeedOf(wallet: WalletInfo): WalletSecrets.BackupSeed? = secrets.backupSeed(wallet.id, wallet.hasPassphrase)

    /**
     * The 25 legacy words of a BIP39 or Polyseed wallet (the same keys). Derives keys: call off Main.
     * Null for words that need a passphrase: another form of the same words would
     * open a different wallet (iOS shows no alternate formats then).
     */
    fun getElectrumSeedPhrase(expectedWalletId: String): List<String>? {
        val active = _activeWallet.value ?: return null
        if (active.id != expectedWalletId) return null
        if (seedNeedsPassphrase(expectedWalletId)) return null
        val (words, type) = secrets.loadSeed(active.id) ?: return null
        return when (type) {
            SeedType.BIP39_24 -> CakeWalletStyleConverter.getLegacySeedFromBip39(words, "")
            SeedType.POLYSEED_16 -> runCatching { SeedValidation.polyseedLegacyWords(words) }.getOrNull()
            SeedType.ELECTRUM_25 -> null
        }
    }

    // =========================================================================
    // Settings
    // =========================================================================

    /**
     * Turn biometrics on (makes the bound key) or off. On only right after the PIN was entered: onboarding's
     * new PIN, or the PIN check in Settings. False when the key could not be made (biometrics stay off).
     */
    fun setBiometricsEnabled(enabled: Boolean): Boolean =
        if (enabled) biometrics.enable() else { biometrics.disable(); true }

    fun setAutoLockTimeout(seconds: Int) {
        prefs.edit().putInt("auto_lock_timeout", seconds).apply()
    }

    /** Per-wallet selected receive-address index. */
    fun selectedAddressIndex(): Int {
        val active = _activeWallet.value ?: return 0
        return selectedAddressIndex(active.id)
    }

    private fun selectedAddressIndex(walletId: String): Int =
        prefs.getInt("wallet.$walletId.selected_address_index", 0)

    fun setSelectedAddressIndex(index: Int) {
        val active = _activeWallet.value ?: return
        val addresses = _walletState.value.addressesOf(active.id) ?: return
        if (addresses.blocked || addresses.list.none { it.addressIndex == index }) return
        val count = ReceiveAddressLogic.usage(_walletState.value.transactions)[index]?.payments ?: 0
        storeReceiveSelection(active.id, index, count)
    }

    private fun storeReceiveSelection(walletId: String, index: Int, baseline: Int?) {
        val prefix = "wallet.$walletId"
        prefs.edit().putInt("$prefix.selected_address_index", index).apply {
            if (baseline == null) remove("$prefix.receive_manual_count")
            else putInt("$prefix.receive_manual_count", baseline)
        }.apply()
        if (_activeWallet.value?.id == walletId) _walletState.update { it.copy(receiveIndex = index) }
    }

    val freshReceiveAddress: Boolean get() = prefs.getBoolean("fresh_receive_address", true)

    fun setFreshReceiveAddress(enabled: Boolean) {
        prefs.edit().putBoolean("fresh_receive_address", enabled).apply()
        requestReceiveReconciliation()
    }

    fun renameReceiveAddress(walletId: String, index: Int, label: String): Boolean {
        val info = _activeWallet.value?.takeIf { it.id == walletId } ?: return false
        val addresses = _walletState.value.addressesOf(info.id) ?: return false
        if (index == 0 || addresses.blocked || addresses.list.none { it.addressIndex == index }) return false
        val clean = label.trim().take(80)
        mergeWalletUpdate(info.id) {
            it.copy(addressLabels = if (clean.isEmpty()) it.addressLabels - index else it.addressLabels + (index to clean))
        }
        // A name reserves the address, and rotation moves past reserved ones.
        // Naming the address Receive shows keeps it there until it gets paid
        // instead, as on iOS.
        if (clean.isNotEmpty() && index == selectedAddressIndex(info.id) &&
            !prefs.contains("wallet.${info.id}.receive_manual_count")) {
            val count = ReceiveAddressLogic.usage(_walletState.value.transactions)[index]?.payments ?: 0
            storeReceiveSelection(info.id, index, count)
        }
        requestReceiveReconciliation()
        return true
    }

    // The worker serializes address creation with wallet switches and coalesces scan updates.
    private val receiveReconciliations: Channel<Unit> by lazy {
        Channel<Unit>(Channel.CONFLATED).also { requests ->
            viewModelScope.launch {
                for (ignored in requests) walletMutationMutex.withLock {
                    val info = _activeWallet.value ?: return@withLock
                    val kit = WalletManager.kit ?: return@withLock
                    val state = _walletState.value
                    val addresses = state.addressesOf(info.id) ?: return@withLock
                    if (state.syncState !is SyncState.Synced || addresses.blocked || !addresses.complete ||
                        WalletManager.currentWalletId != info.derivedWalletId) return@withLock
                    val rows = ReceiveAddressLogic.rows(addresses.list, kit.allTransactionsFlow.value, info.addressLabels)
                    val selected = selectedAddressIndex(info.id)
                    val baselineKey = "wallet.${info.id}.receive_manual_count"
                    val baseline = if (prefs.contains(baselineKey)) prefs.getInt(baselineKey, 0) else null
                    val next = ReceiveAddressLogic.nextIndex(selected, baseline, rows, freshReceiveAddress)
                    if (next != null) {
                        if (next != selected) storeReceiveSelection(info.id, next, null)
                    } else if (freshReceiveAddress) {
                        createSubaddressLocked(info.id, manual = false)
                    }
                }
            }
        }
    }

    private fun requestReceiveReconciliation() { receiveReconciliations.trySend(Unit) }

    fun changeNode(resetFailover: Boolean = true) {
        if (resetFailover) {
            failoverAttempts = 0
            failoverJob?.cancel()
        }
        // An open in flight is for the old node: don't queue behind its first node contact.
        if (switchInFlight) WalletManager.abandonStart()
        reopenRequested = true
        viewModelScope.launch {
            walletMutationMutex.withLock { reopenActiveWallet(errorPrefix = "Failed to change node") }
        }
    }

    /**
     * Stop the kit and open the active wallet again (node change, failover, refresh); wallet files are
     * kept, so sync resumes. Runs as a switch does: a wallet tapped meanwhile coalesces onto it (last tap
     * wins) instead of being refused, which left the switcher dead while a node change or failover was
     * in flight.
     */
    private suspend fun reopenActiveWallet(errorPrefix: String) {
        reopenRequested = false
        switchInFlight = true
        try {
            _walletState.update { it.copy(syncState = SyncState.Connecting(waiting = false)) }
            cancelKitObservers()
            WalletManager.stopAndRelease()
            openActiveWalletSettled()
        } catch (e: Exception) {
            Timber.e(e, errorPrefix)
            _walletState.update {
                it.copy(
                    syncState = SyncState.NotSynced(MoneroKit.SyncError.NotStarted),
                    error = "$errorPrefix: ${e.message}"
                )
            }
        } finally {
            switchInFlight = false
        }
    }

    private var failoverJob: Job? = null
    private var failoverAttempts = 0

    /** A node change or refresh is queued: it reopens the wallet itself, so an abandoned start is not retried. */
    private var reopenRequested = false

    // Support P1: "disconnected, always — on any node". Retrying the same dead
    // node can never self-heal, so when a connection fails and auto-select is on,
    // advance to the next default node. Bounded to one full pass over the list;
    // a successful sync (or a manual node change) resets the budget.
    /** True when the wallet moves to another node (a failover is queued or runs). */
    private fun maybeFailover(state: SyncState.NotSynced): Boolean {
        if (state.error is MoneroKit.SyncError.NotStarted) return false
        // Built-in Tor is not ready: no node can answer, and that is not the node's fault.
        if (TorNetwork.current.waitsForTor) return false
        // A seed/cache problem is not a node problem: rotating the global node
        // setting cannot fix it and silently changes every wallet's node.
        if (isWalletLevelStartError(state.error)) return false
        if (_wallets.value.isEmpty() || _activeWallet.value == null) return false
        if (!prefs.getBoolean("auto_select_node", true)) return false
        // Clearnet defaults only, as on iOS: an onion node is never picked for the user.
        val candidates = DefaultNodes.URIS
        if (failoverAttempts >= candidates.size) return false
        if (failoverJob?.isActive == true) return true

        failoverJob = viewModelScope.launch {
            delay(FAILOVER_RETRY_DELAY_MS)
            val current = getSelectedNode()
            val next = candidates[(candidates.indexOf(current) + 1).mod(candidates.size)]
            failoverAttempts++
            Timber.w("Node failover $failoverAttempts/${candidates.size}: $current -> $next (${state.error.message})")
            prefs.edit().putString("selected_node", next).apply()
            changeNode(resetFailover = false)
        }
        return true
    }

    fun refreshSync() {
        failoverAttempts = 0
        if (switchInFlight) WalletManager.abandonStart()
        reopenRequested = true
        viewModelScope.launch {
            walletMutationMutex.withLock { reopenActiveWallet(errorPrefix = "Failed to refresh") }
        }
    }

    /**
     * Reset sync under a fresh cache id after verifying its seed. Keep the old
     * files (including spend and transaction keys) until explicit wallet removal.
     * Sync Settings passes the restore point to scan from ([SyncReset]).
     */
    fun resetSync(restoreHeight: Long? = null, restoreDateMillis: Long? = null) {
        failoverAttempts = 0
        // The wallet of the tap: the reset waits for the lock, and a wallet tapped meanwhile is not the one to reset.
        val reset = SyncReset(_activeWallet.value?.id ?: return, restoreHeight, restoreDateMillis)
        viewModelScope.launch {
            walletMutationMutex.withLock { resetSyncLocked(reset) }
        }
    }

    private suspend fun resetSyncLocked(reset: SyncReset) {
        try {
            val active = reset.target(_activeWallet.value) ?: run {
                Timber.d("resetSync: the wallet changed before the reset ran; nothing reset")
                return
            }
            // The rescan finds every payment again: the next synced look takes them as seen.
            MoneyArrivesStore.get(context).resetBaseline(active.id)
            val seedData = secrets.loadSeed(active.id) ?: run {
                Timber.w("No stored seed, cannot reset sync")
                _walletState.update { it.copy(error = "No wallet seed to reset sync") }
                return
            }

            // Never replace a wallet whose stored seed has not been verified against its file.
            check(verifySeedForExport(active.id)) {
                "Cannot reset sync until the seed matches the wallet file. Original files preserved."
            }
            cancelKitObservers()
            WalletManager.stopAndRelease()
            retainFilesForRebuild(active, seedData.first)
            // The row gets the new restore point with its new files, so the row and the scan agree.
            mergeWalletUpdate(active.id, reset::rowToScan)
            _walletState.update {
                it.copy(
                    balance = Balance(0, 0),
                    transactions = emptyList(),
                    addresses = null,
                    syncState = SyncState.Connecting(waiting = false),
                    error = null
                )
            }
            openActiveWallet()
            Timber.d("resetSync: Wallet resync started successfully")
        } catch (e: Exception) {
            Timber.e(e, "Failed to reset sync")
            _walletState.update {
                it.copy(
                    syncState = SyncState.NotSynced(MoneroKit.SyncError.NotStarted),
                    error = "Failed to reset sync: ${e.message}"
                )
            }
        }
    }

    /**
     * The user's selected node as a bare host:port (fallback: the install's
     * default), safe to log and compare. Any RPC login lives in
     * [nodeCredentials]; only the kit start composes the two.
     */
    private fun getSelectedNode(): String {
        nodeCredentials.migrateInline(prefs)
        val savedNode = prefs.getString("selected_node", null)
        val node = savedNode ?: DefaultNodes.initial(context)
        Timber.d("getSelectedNode: savedNode=$savedNode, using node=$node")
        return node
    }

    /**
     * Get debug info from MoneroKit for diagnostics.
     */
    fun getDebugInfo(): String {
        return try {
            val statusMap = WalletManager.kit?.statusInfo()
            if (statusMap != null) {
                statusMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
            } else {
                "MoneroKit not initialized"
            }
        } catch (e: Exception) {
            "Error getting debug info: ${e.message}"
        }
    }

    fun lock() {
        viewModelScope.launch { snapshotActiveWalletCache() }
        _isLocked.value = true
        _pin.value = null
    }

    /**
     * Restart the active wallet's kit if its sync dropped (the app resumed, or
     * the network came back).
     * Only that wallet's own kit, and never while a lifecycle transition owns
     * the kit: its teardown and reopen start the right one. A resume during a
     * switch or an add used to restart the kit being released.
     *
     * A wallet on a node error opens again, as iOS refresh() restarts a wallet
     * in .error (SyncRecovery). A start of a running kit does nothing, and the
     * kit can keep showing a failed refresh after the node answers again.
     */
    fun startWallet() {
        val active = _activeWallet.value ?: return
        if (walletMutationMutex.isLocked || WalletManager.currentWalletId != active.derivedWalletId) return
        val syncState = _walletState.value.syncState
        if (SyncRecovery.reopens(syncState)) {
            Timber.d("startWallet: opening the wallet again after ${syncState.description}")
            // The reopen tries this node again; a failover queued for the error would move off it.
            failoverJob?.cancel()
            refreshSync()
            return
        }
        viewModelScope.launch {
            try {
                WalletManager.start()
            } catch (e: Exception) {
                Timber.e(e, "Failed to start wallet")
                _walletState.update { it.copy(error = e.message) }
            }
        }
    }

    fun stopWallet() {
        viewModelScope.launch {
            try {
                WalletManager.stop()
            } catch (e: Exception) {
                Timber.e(e, "Failed to stop wallet")
            }
        }
    }

    /**
     * Sends what the Send screen asks for. The kit saves [SendRequest.memo] as a local note, as iOS does.
     * [prepared]: the transfer the review built and showed; only that transfer may go out.
     * [beforeCommit]: as in the send below (a send to one of your wallets saves its name there).
     */
    fun send(
        flow: SendFlow,
        request: SendRequest,
        prepared: PreparedSend? = null,
        beforeCommit: ((SignedTransaction) -> Unit)? = null,
        playChime: Boolean = true
    ) = send(
        flow, request.address, request.amount, memo = request.memo, isSweepAll = request.sweepAll,
        beforeCommit = beforeCommit,
        prepared = prepared?.signed,
        preparedMatches = prepared?.matches(request.address, request.amount, request.sweepAll) ?: true,
        playChime = playChime
    )

    /**
     * [beforeCommit] gets the signed transaction and its txids before the broadcast (a payment link saves them
     * on its record); when it throws, nothing is broadcast and the send fails with its message.
     * [prepared]: the transaction [prepareSend] built for the review, broadcast as it is (its fee is the one
     * the review showed). When it is gone (the wallet closed, or another build replaced it), or
     * [preparedMatches] is false (it is not the transfer the review showed), nothing is broadcast and the
     * send fails.
     */
    fun send(
        flow: SendFlow,
        address: String,
        amount: Long,
        memo: String? = null,
        isSweepAll: Boolean = false,
        beforeCommit: ((SignedTransaction) -> Unit)? = null,
        prepared: SignedTransaction? = null,
        preparedMatches: Boolean = true,
        /** False when the screen plays the chime itself (the Sent screen plays it as its circle closes). */
        playChime: Boolean = true
    ) {
        val operation = sendCoordinator.begin(flow, _activeWallet.value?.id, isSweepAll || amount > 0L)
            ?: return
        viewModelScope.launch {
            var error: String? = null
            var unconfirmed = false
            var partlySent = false
            var txHash = ""
            // The txid of the signed transaction, kept for the Sent screen. The caller's check runs first:
            // when it throws, nothing is broadcast.
            val signedCheck: (SignedTransaction) -> Unit = { signed ->
                beforeCommit?.invoke(signed)
                txHash = signed.txids.firstOrNull().orEmpty()
            }
            try {
                // Null kit (switch/reset/node-change teardown window) must be a
                // LOUD failure — a silent no-op here reported Success for a
                // payment that was never sent (M3).
                val kit = WalletManager.kit
                if (flow.walletId != _activeWallet.value?.id || kit == null ||
                    WalletManager.currentWalletId != _activeWallet.value?.derivedWalletId
                ) {
                    error =
                        "Wallet is not connected yet. Wait for the wallet to reconnect and try again."
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    // The kit saves the memo as a local note, as iOS does.
                    when {
                        prepared == null -> kit.send(amount, address, memo, sweepAll = isSweepAll, beforeCommit = signedCheck)
                        // Only the transfer the review showed may go out.
                        !preparedMatches -> throw PreparedTransactionLostException()
                        else -> kit.sendPrepared(prepared, memo, beforeCommit = signedCheck)
                    }
                }
                // It went out: a failed chime must not turn the send into a failure.
                if (playChime) runCatching { one.monero.moneroone.core.util.SoundFeedback.sendComplete(context) }
            } catch (e: TransactionNotSentException) {
                // A stop or a node change came before the broadcast: nothing went out.
                Timber.w(e, "Send not broadcast: the wallet was closing")
                error = "Wallet is not connected yet. Wait for the wallet to reconnect and try again."
            } catch (e: Exception) {
                Timber.e(e, "Failed to send transaction")
                error = e.message ?: "Transaction failed"
                unconfirmed = SendOutcome.mayHaveGoneOut(e)
                partlySent = SendOutcome.partlySent(e)
                // The wallet syncs again now, so Activity shows the payment if it went out.
                if (unconfirmed && flow.walletId == _activeWallet.value?.id) refreshSync()
            } finally {
                sendCoordinator.finish(operation, error, txHash, unconfirmed, partlySent)
            }
        }
    }

    fun resetSendState(flow: SendFlow) {
        sendCoordinator.dismiss(flow)
    }

    /**
     * Builds and signs a transfer of [amount] to [address] (or a sweep) at the send priority, without sending it.
     * Its fee is the one it pays for every input it spends; [estimateFee] counts one input. [send] with it as
     * `prepared` broadcasts this same transaction. Throws when there is no wallet or the build fails. Off Main.
     */
    fun prepareSend(address: String, amount: Long, memo: String? = null, isSweepAll: Boolean = false): SignedTransaction {
        val kit = WalletManager.kit ?: throw IllegalStateException("Wallet is not connected")
        return kit.prepareSend(amount, address, memo, sweepAll = isSweepAll)
    }

    /** The transaction [prepareSend] built for [prepared] still waits to go out on the open wallet. Off Main. */
    fun isPrepared(prepared: SignedTransaction): Boolean = WalletManager.kit?.isPrepared(prepared) == true

    /** The transfer [prepareSend] built for [prepared] still waits to go out on the open wallet. Off Main. */
    fun isPrepared(prepared: PreparedSend): Boolean = isPrepared(prepared.signed)

    fun estimateFee(address: String, amount: Long, isSweepAll: Boolean = false): Long {
        return try {
            WalletManager.kit?.estimateFee(amount, address, null, sweepAll = isSweepAll) ?: 0L
        } catch (e: Exception) {
            Timber.e(e, "Failed to estimate fee")
            0L
        }
    }

    fun seedVerificationFor(walletId: String): SeedVerification {
        val cacheId = _wallets.value.firstOrNull { it.id == walletId }?.derivedWalletId
        return _seedVerification.value[cacheId] ?: SeedVerification.UNKNOWN
    }

    fun hasSeedMismatch(walletId: String): Boolean = seedVerificationFor(walletId) == SeedVerification.MISMATCH

    /**
     * The wallet's keys are not on this phone (iOS needsRestore): it has no seed in secure storage,
     * so no PIN can open it. Transfer shows such a wallet under To, disabled, with "Needs restore".
     */
    fun needsRestore(walletId: String): Boolean {
        val wallet = _wallets.value.firstOrNull { it.id == walletId } ?: return false
        return !wallet.isViewOnly && !secrets.hasSeed(wallet.id)
    }

    fun seedMatchesWalletFile(walletId: String): Boolean = seedVerificationFor(walletId) == SeedVerification.VERIFIED

    /** Check the local file directly: backing up does not require a working node connection. */
    suspend fun verifySeedForExport(walletId: String): Boolean = withContext(Dispatchers.Main) {
        val info = _activeWallet.value?.takeIf { it.id == walletId } ?: return@withContext false
        val kit = WalletManager.kit ?: return@withContext false
        if (WalletManager.currentWalletId != info.derivedWalletId) return@withContext false
        info.derivedWalletId?.let { cacheId ->
            _seedVerification.update { states ->
                if (states[cacheId] == SeedVerification.MISMATCH) states
                else states + (cacheId to SeedVerification.UNKNOWN)
            }
        }
        publishAddresses(info, kit)
        _activeWallet.value?.id == walletId && seedMatchesWalletFile(walletId)
    }

    /** Read the active wallet's addresses again (Receive or the picker came back to the front). */
    fun refreshAddresses() {
        val info = _activeWallet.value ?: return
        val kit = WalletManager.kit ?: return
        if (WalletManager.currentWalletId != info.derivedWalletId) return
        viewModelScope.launch { publishAddresses(info, kit) }
    }

    /**
     * Create the next subaddress of the active wallet. Only a wallet whose file
     * is open and whose addresses passed the key checks can create one; the
     * new list is published when it is done. Returns false when nothing was
     * created.
     */
    suspend fun createSubaddress(): Boolean {
        val walletId = _activeWallet.value?.id ?: return false
        return walletMutationMutex.withLock { createSubaddressLocked(walletId, manual = true) }
    }

    private suspend fun createSubaddressLocked(walletId: String, manual: Boolean): Boolean {
        val info = _activeWallet.value?.takeIf { it.id == walletId } ?: return false
        val kit = WalletManager.kit ?: return false
        val shown = _walletState.value.addressesOf(info.id) ?: return false
        if (WalletManager.currentWalletId != info.derivedWalletId || !shown.complete || shown.blocked) return false
        val rows = ReceiveAddressLogic.rows(shown.list, kit.allTransactionsFlow.value, info.addressLabels)
        if (ReceiveAddressLogic.unusedAfterLastUsed(rows) >= ReceiveAddressLogic.STOP_THRESHOLD) return false
        val created = withContext(Dispatchers.IO) {
            runCatching { kit.addSubaddress() }.onFailure { Timber.w(it, "createSubaddress failed") }.getOrNull()
        } ?: return false
        // Persist for the wallet that created it, even if a switch was requested during the native call.
        val required = created.addressIndex + 1
        mergeWalletUpdate(info.id) {
            it.copy(userCreatedSubaddressIndices = (it.userCreatedSubaddressIndices + required).distinct())
        }
        storeReceiveSelection(info.id, created.addressIndex, if (manual) 0 else null)
        publishAddresses(info, kit)
        return _activeWallet.value?.id == info.id
    }

    suspend fun transactionKey(walletId: String, hash: String): String? = walletMutationMutex.withLock {
        val info = _activeWallet.value?.takeIf { it.id == walletId } ?: return@withLock null
        val kit = WalletManager.kit ?: return@withLock null
        if (_isLocked.value || WalletManager.currentWalletId != info.derivedWalletId ||
            _walletState.value.transactions.none { it.hash == hash && it.direction == TransactionInfo.Direction.Direction_Out }) return@withLock null
        val key = withContext(Dispatchers.IO) { runCatching { kit.transactionKey(hash) }.getOrNull() }
        if (_activeWallet.value?.id != walletId || WalletManager.kit !== kit || _isLocked.value) return@withLock null
        key?.takeIf { it.length >= 64 && it.length % 64 == 0 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } && it.any { c -> c != '0' } }
    }

    fun formatXmr(atomicUnits: Long): String = XmrFormat.format(atomicUnits)

    fun parseXmr(xmrString: String): Long {
        return try {
            val xmr = BigDecimal(xmrString)
            xmr.multiply(BigDecimal(1_000_000_000_000L))
                .setScale(0, java.math.RoundingMode.DOWN)
                .longValueExact()
        } catch (e: ArithmeticException) {
            -1L
        } catch (e: Exception) {
            -1L
        }
    }

    override fun onCleared() {
        super.onCleared()
        // Zero sensitive in-memory state
        _pin.value = null
        _pendingSeed.value = null
        // Don't stop kit if background sync is enabled — the service keeps it alive
        if (!prefs.getBoolean("background_sync_enabled", false)) {
            WalletManager.stop()
        }
    }
}
