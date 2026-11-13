package one.monero.moneroone.regression

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.horizontalsystems.hdwalletkit.Mnemonic
import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.data.NodeInfo
import io.horizontalsystems.monerokit.data.TxData
import io.horizontalsystems.monerokit.model.NetworkType
import io.horizontalsystems.monerokit.model.OpenAlias
import io.horizontalsystems.monerokit.model.PendingTransaction
import io.horizontalsystems.monerokit.model.Wallet
import io.horizontalsystems.monerokit.model.WalletListener
import io.horizontalsystems.monerokit.model.WalletManager
import io.horizontalsystems.monerokit.toElectrum
import io.horizontalsystems.monerokit.util.NativeCrypto
import io.horizontalsystems.monerokit.util.NodeSockets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

/**
 * R6, ABI coverage: every JNI binding of libmonerujo that Kotlin can reach runs at least once, and its
 * answer is checked against a known value where there is one. wallet2 version 0.18.5.4 inserted a virtual in the
 * middle of Wallet's vtable; a binding compiled against a header that does not match the library calls
 * the wrong slot, and that shows only when the binding runs (a crash or a wrong answer).
 *
 * Needs the local regtest chain (`mo regtest`): -e regtestHost localhost, with adb reverse for 18081,
 * 18083 and 18095. One run takes about two minutes.
 *
 * Not reachable from Kotlin, so not run (the C++ functions exist, nothing declares them): Coins.getCount,
 * KeyStoreHelper.slowHash, Wallet.getLastSubaddress, Wallet.getStatusJ, Wallet.isSynchronizedJ,
 * WalletManager.createWalletFromDeviceJ, WalletManager.createWalletJ, WalletManager.findWallets.
 */
@RunWith(AndroidJUnit4::class)
class Wallet2ApiCoverageTest {

    private val covered = Collections.synchronizedSet(mutableSetOf<String>())
    private val manager get() = WalletManager.getInstance()

    private fun <T> call(name: String, block: () -> T): T {
        val value = block()
        covered += name
        Log.i(TAG, "$name -> ${value.toString().take(80)}")
        return value
    }

    /** A private native, by reflection. */
    private fun <T> reflect(target: Any, cls: Class<*>, name: String, types: Array<Class<*>>, vararg args: Any?): T {
        val m = cls.getDeclaredMethod(name, *types).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return call(name) { m.invoke(target, *args) as T }
    }

    private class Recorder : WalletListener {
        val events = Collections.synchronizedList(mutableListOf<String>())
        override fun moneySpent(txId: String, amount: Long) { events += "spent $txId $amount" }
        override fun moneyReceived(txId: String, amount: Long) { events += "received $txId $amount" }
        override fun unconfirmedMoneyReceived(txId: String, amount: Long) { events += "unconfirmed $txId $amount" }
        override fun newBlock(height: Long) { events += "block $height" }
        override fun updated() { events += "updated" }
        override fun refreshed() { events += "refreshed" }
        fun has(prefix: String) = synchronized(events) { events.any { it.startsWith(prefix) } }
    }

    /** This process's log lines from the kit's C++ side. */
    private fun ndkLog(): String = Runtime.getRuntime()
        .exec(arrayOf("logcat", "-d", "--pid=${android.os.Process.myPid()}", "-s", "WalletNDK:D"))
        .inputStream.bufferedReader().use { it.readText() }

    private fun waitFor(what: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(250)
        }
    }

    @Test
    fun everyReachableBindingRuns() {
        val host = Wallet2Dump.args("regtestHost")
        assumeTrue("needs -e regtestHost", !host.isNullOrEmpty())
        val rt = Regtest(host!!)
        val dir = File(Wallet2Dump.root, "coverage").apply { deleteRecursively(); mkdirs() }
        val pw = Wallet2Dump.PASSWORD

        // --- WalletManager statics, logging, keys from a seed ---
        call("initLogger") { WalletManager.initLogger("monerujo-test", "") }
        call("setLogLevel") { WalletManager.setLogLevel(WalletManager.LOGLEVEL_WARN) }
        call("logDebug") { WalletManager.logDebug("cov", "debug") }
        call("logInfo") { WalletManager.logInfo("cov", "info") }
        call("logWarning") { WalletManager.logWarning("cov", "warning") }
        call("logError") { WalletManager.logError("cov", "error") }
        val version = call("moneroVersion") { WalletManager.moneroVersion() }
        assertTrue("version $version", version.startsWith("0.18."))

        val golden = Goldens.bip39()[1] // English velvet: address and spend key known
        val mnemonic = golden.words.joinToString(" ")
        assertEquals(golden.spendKey, call("generateKey") { WalletManager.getPrivateSpendKey(mnemonic, "") })
        assertEquals(golden.address, call("generateAddress") { WalletManager.getAddress(mnemonic, "", 0, 0) })
        assertEquals(VELVET_VIEW_KEY, WalletManager.getPrivateViewKey(mnemonic, ""))
        assertEquals(64, WalletManager.getPublicSpendKey(mnemonic, "").length)

        // --- Wallet statics ---
        val pid = call("generatePaymentId") { Wallet.generatePaymentId() }
        assertEquals(16, pid.length)
        assertTrue(call("isPaymentIdValid") { Wallet.isPaymentIdValid(pid) })
        assertFalse(Wallet.isPaymentIdValid("xyz"))
        assertTrue(call("isAddressValid") { Wallet.isAddressValid(golden.address, NetworkType.NetworkType_Mainnet.value) })
        assertFalse(Wallet.isAddressValid(golden.address!!.dropLast(1) + "A", NetworkType.NetworkType_Mainnet.value))
        assertNull(call("isKeyValid") { Wallet.isKeyValid(VELVET_VIEW_KEY, golden.address, true, NetworkType.NetworkType_Mainnet.value) })
        assertNotNull(Wallet.isKeyValid(golden.spendKey, golden.address, true, NetworkType.NetworkType_Mainnet.value))
        assertEquals("1.000000000000", call("getDisplayAmount") { Wallet.getDisplayAmount(XMR) })
        assertEquals(1_500_000_000_000L, call("getAmountFromString") { Wallet.getAmountFromString("1.5") })
        assertEquals(250_000_000_000L, call("getAmountFromDouble") { Wallet.getAmountFromDouble(0.25) })
        assertNotEquals(0L, call("getMaximumAllowedAmount") { Wallet.getMaximumAllowedAmount() })

        // --- Native crypto and sockets (kit code, not wallet2) ---
        val dk = call("pbkdf2HmacSha256J") { NativeCrypto.pbkdf2HmacSha256("password".toByteArray(), "salt".toByteArray(), 1, 32) }
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", dk.joinToString("") { "%02x".format(it) })
        call("abortJ") { NodeSockets.abort("localhost:1") }
        call("lookupTxt") { runCatching { OpenAlias.lookupTxt("example.invalid", 0, 2_000) }.getOrNull() }
        call("resolveOpenAlias") { manager.resolveOpenAlias("example.invalid", BooleanArray(1)) }

        // --- Daemon: set it, read the chain ---
        manager.setDaemon(NodeInfo.fromString(rt.walletNode))
        covered += "setDaemonAddressJ"
        assertTrue(call("getDaemonVersion") { manager.daemonVersion } > 0)
        val chainHeight = call("getBlockchainHeight") { manager.blockchainHeight }
        assertTrue("height $chainHeight vs ${rt.height()}", chainHeight >= rt.height() - 2)
        call("getBlockchainTargetHeight") { manager.blockchainTargetHeight }
        assertEquals(120L, call("getBlockTarget") { manager.blockTarget })
        assertTrue(call("getNetworkDifficulty") { manager.networkDifficulty } > 0)
        call("getMiningHashRate") { manager.miningHashRate }
        assertFalse(call("isMining") { manager.isMining })
        // An invalid address: monerod refuses, so nothing starts mining on the shared chain.
        assertFalse(call("startMining") { manager.startMining("not-an-address", false, true) })
        call("stopMining") { manager.stopMining() }
        assertFalse(manager.isMining)
        call("setProxy(manager)") { manager.setProxy("") }

        // --- Wallet files: recover, keys wallet, open, exists, verify, device ---
        val words = (Seed.Bip39(Mnemonic().generate(Mnemonic.EntropyStrength.VeryHigh), "").toElectrum() as Seed.Electrum).mnemonic
        val start = rt.height()
        val fileA = File(dir, "A")
        val a = call("recoveryWalletJ") { manager.recoveryWallet(fileA, pw, words.joinToString(" "), "", start) }
        assertTrue(a.status.errorString, a.status.isOk)
        covered += "statusWithErrorString"
        assertTrue(call("walletExists") { manager.walletExists(fileA) })
        assertTrue(call("verifyWalletPassword") { manager.verifyWalletPassword("${fileA.path}.keys", pw, true) })
        assertFalse(manager.verifyWalletPassword("${fileA.path}.keys", "wrong", true))
        assertEquals(Wallet.Device.Software, call("queryWalletDeviceJ") { manager.queryWalletDevice("${fileA.path}.keys", pw) })
        assertEquals(Wallet.Device.Software, call("getDeviceTypeJ") { a.deviceType })

        val viewOnly = call("createWalletFromKeysJ") {
            manager.createWalletWithKeys(File(dir, "V"), pw, "English", start, golden.address, VELVET_VIEW_KEY, "")
        }
        assertTrue(viewOnly.status.errorString, viewOnly.status.isOk)
        assertTrue(call("isWatchOnly") { viewOnly.isWatchOnly })
        assertFalse(a.isWatchOnly)
        assertTrue(call("closeJ") { viewOnly.close() })

        // --- Wallet reads ---
        assertEquals(NetworkType.NetworkType_Mainnet.value, call("nettype") { a.nettype() })
        assertEquals(64, call("getSecretViewKey") { a.secretViewKey }.length)
        assertEquals(64, call("getSecretSpendKey") { a.secretSpendKey }.length)
        assertEquals(64, call("getPublicViewKey") { a.publicViewKey }.length)
        assertEquals(64, call("getPublicSpendKey") { a.publicSpendKey }.length)
        assertEquals(words.joinToString(" "), call("getSeed") { a.getSeed("") })
        assertEquals("English", call("getSeedLanguage") { a.seedLanguage })
        call("setSeedLanguage") { a.setSeedLanguage("English") }
        assertEquals(start, call("getRestoreHeight") { a.restoreHeight })
        call("setRestoreHeight") { a.setRestoreHeight(start) }
        assertEquals(start, a.restoreHeight)
        assertEquals(fileA.path, call("getPath") { a.path })
        call("getFilename") { a.filename }
        val primary = reflect<String>(a, Wallet::class.java, "getAddressJ", arrayOf(Int::class.java, Int::class.java), 0, 0)
        assertEquals(primary, WalletManager.getAddress(words.joinToString(" "), "", 0, 0))
        val integrated = call("getIntegratedAddress") { a.getIntegratedAddress(pid) }
        assertEquals(pid, call("getPaymentIdFromAddress") { Wallet.getPaymentIdFromAddress(integrated, NetworkType.NetworkType_Mainnet.value) })
        call("setDefaultMixin") { a.setDefaultMixin(0) }
        call("getDefaultMixin") { a.defaultMixin }
        call("addAccount") { a.addAccount("Second") }
        assertEquals(2, call("getNumAccounts") { a.numAccounts })
        call("addSubaddress") { a.addSubaddress(0, "Sub 1") }
        assertEquals(2, call("getNumSubaddresses") { a.getNumSubaddresses(0) })
        call("setSubaddressLabel") { a.setSubaddressLabel(0, 1, "Renamed") }
        assertEquals("Renamed", call("getSubaddressLabel") { a.getSubaddressLabel(0, 1) })
        assertEquals(WalletManager.getAddress(words.joinToString(" "), "", 0, 1), a.getSubaddress(0, 1))
        assertEquals(WalletManager.getAddress(words.joinToString(" "), "", 1, 0), a.getSubaddress(1, 0))

        // --- Connect, refresh, listener ---
        val listener = Recorder()
        call("setListenerJ") { a.setListener(listener) }
        call("setTrustedDaemon") { a.setTrustedDaemon(true) }
        assertTrue(call("trustedDaemon") { a.trustedDaemon() })
        // wallet2's node byte counter (the app's connect-stall check reads it): it grows with each node answer.
        val bytesBefore = call("getBytesReceived") { a.bytesReceived }
        assertTrue("bytes before the node $bytesBefore", bytesBefore >= 0)
        assertTrue(call("initJ") { a.init(0) })
        assertEquals(Wallet.ConnectionStatus.ConnectionStatus_Connected, call("getConnectionStatusJ") { a.connectionStatus })
        assertTrue(call("refresh") { a.refresh() })
        val bytesAfter = a.bytesReceived
        assertTrue("bytes after a refresh $bytesAfter vs $bytesBefore", bytesAfter > bytesBefore)
        assertTrue(call("getBlockChainHeight") { a.blockChainHeight } >= start)
        assertTrue(call("getDaemonBlockChainHeight") { a.daemonBlockChainHeight } >= start)
        call("getDaemonBlockChainTargetHeight") { a.daemonBlockChainTargetHeight }
        assertTrue(call("getApproximateBlockChainHeight") { a.approximateBlockChainHeight } > 3_000_000)

        // Receive through the background refresh: unconfirmed, then confirmed, with the listener seeing both.
        call("startRefresh") { a.startRefresh() }
        val fundTx = rt.fund(a.address, 3 * XMR)
        call("refreshAsync") { a.refreshAsync() }
        // The kit's C++ listener logs the money callbacks (it forwards only updated, newBlock and refreshed to
        // Kotlin): the line proves wallet2 called the right slot with the right amount.
        waitFor("unconfirmed callback") { ndkLog().contains("unconfirmedMoneyReceived ${3 * XMR}") }
        rt.mine(1)
        a.refreshAsync()
        waitFor("received callback") { ndkLog().contains("moneyReceived ${3 * XMR}") }
        waitFor("newBlock callback") { listener.has("block") }
        assertTrue(listener.has("refreshed"))
        call("pauseRefresh") { a.pauseRefresh() }
        assertEquals(3 * XMR, call("getBalance") { a.getBalance(0) })
        assertEquals(3 * XMR, call("getBalanceAll") { a.balanceAll })
        assertEquals(0L, call("getUnlockedBalance") { a.getUnlockedBalance(0) })
        assertEquals(0L, call("getUnlockedBalanceAll") { a.unlockedBalanceAll })
        rt.mine(10)
        assertTrue(a.refresh())
        assertEquals(3 * XMR, a.unlockedBalanceAll)

        // --- History and coins ---
        call("getHistoryJ") { a.history }
        call("refreshJ") { a.refreshHistory() }
        assertEquals(1, a.history.all.size)
        assertEquals(1, call("getCount(history)") { a.history.count })
        val coins = call("getCoinsJ+refresh(coins)") { a.getCoinsInfos(false) }
        assertEquals(1, coins.size)
        covered += "getCoinsJ"; covered += "refresh(coins)"

        // --- Fees and transactions ---
        val faucet = rt.faucetAddress
        val data = TxData().apply { setDestination(faucet); setAmount(XMR / 10); mixin = 0; priority = PendingTransaction.Priority.Priority_Medium }
        val estimate = reflect<Long>(a, Wallet::class.java, "estimateTransactionFee",
            arrayOf(Array<String>::class.java, LongArray::class.java, Int::class.java), arrayOf(faucet), longArrayOf(XMR / 10), 2)
        assertTrue("estimate $estimate", estimate > 0)

        // createTransactionJ (single destination), then dispose without sending.
        val handle = reflect<Long>(a, Wallet::class.java, "createTransactionJ",
            arrayOf(String::class.java, String::class.java, Long::class.java, Int::class.java, Int::class.java, Int::class.java), faucet, "", XMR / 10, 0, 2, 0)
        val single = PendingTransaction::class.java.getDeclaredConstructor(Long::class.java).apply { isAccessible = true }.newInstance(handle)
        assertEquals(single.errorString, PendingTransaction.Status.Status_Ok, call("getStatusJ(pending)") { single.status })
        call("getErrorString") { single.errorString }
        call("disposeTransaction") { a.disposeTransaction(single) }

        // createTransactionMultDest (the app's path), committed.
        val pending = call("createTransactionMultDest") { a.createTransaction(data) }
        assertEquals(pending.errorString, PendingTransaction.Status.Status_Ok, pending.status)
        assertEquals(XMR / 10, call("getAmount") { pending.amount })
        val fee = call("getFee") { pending.fee }
        assertTrue("fee $fee vs estimate $estimate", fee > 0 && fee < XMR / 100)
        call("getDust") { pending.dust }
        assertEquals(1L, call("getTxCount") { pending.txCount })
        val txid = call("getFirstTxIdJ") { pending.firstTxId }
        assertEquals(listOf(txid), call("getTxIdsJ") { pending.txIds })
        assertTrue(pending.errorString, call("commit") { pending.commit("", true) })
        a.disposePendingTransaction()
        assertEquals(64, call("getTxKey") { a.getTxKey(txid) }.length)
        assertTrue(call("setUserNote") { a.setUserNote(txid, "coverage") })
        assertEquals("coverage", call("getUserNote") { a.getUserNote(txid) })
        listener.events.clear()
        a.startRefresh()
        rt.mine(1)
        a.refreshAsync()
        waitFor("spent callback") { ndkLog().contains("moneySpent ${3 * XMR}") }
        assertTrue("updated callback", listener.has("updated"))
        Log.i(TAG, "listener events: ${listener.events.take(12)}")
        a.pauseRefresh()

        // Sweep unmixable: nothing to sweep, wallet2 answers with an error status (it must not crash).
        val unmixable = call("createSweepUnmixableTransactionJ") { a.createSweepUnmixableTransaction() }
        Log.i(TAG, "unmixable: ${unmixable.status} ${unmixable.errorString}")
        a.disposePendingTransaction()

        // Sweep all to the faucet, built, not sent.
        rt.mine(10)
        assertTrue(a.refresh())
        val sweep = call("createSweepTransaction") {
            a.createTransaction(TxData().apply { setDestination(faucet); setAmount(Wallet.SWEEP_ALL); mixin = 0; priority = PendingTransaction.Priority.Priority_Low })
        }
        assertEquals(sweep.errorString, PendingTransaction.Status.Status_Ok, sweep.status)
        assertEquals(a.unlockedBalanceAll, sweep.amount + sweep.fee)
        a.disposePendingTransaction()

        // --- Subaddress lookahead ---
        // This build's wallet2 scans 20 subaddresses past the last known one (account 0 has 2 here). After
        // the call a payment to subaddress 150 shows: wallet2 ran the right slot with the right values.
        call("setSubaddressLookahead") { a.setSubaddressLookahead(5, 200) }
        val farTx = rt.fund(a.getSubaddress(0, 150), XMR / 2)
        rt.mine(1)
        assertTrue(a.refresh())
        a.refreshHistory()
        assertTrue("no payment to subaddress 150 in the history", a.history.all.any { it.hash == farTx && it.addressIndex == 150 })

        // --- Offline, proxy, rescan, interrupt, password, store, re-open ---
        call("setOffline") { a.setOffline(true) }
        a.setOffline(false)
        assertTrue(call("setProxy") { a.setProxy("") })
        call("rescanBlockchainAsyncJ") { a.rescanBlockchainAsync() }
        a.startRefresh()
        call("interruptRefresh") { a.interruptRefresh() }
        a.pauseRefresh()
        assertTrue(a.refresh())
        val balance = a.balanceAll
        val newPw = "d4".repeat(32)
        assertTrue(call("setPassword") { a.setPassword(newPw) })
        assertTrue(call("store") { a.store() })
        assertTrue(manager.verifyWalletPassword("${fileA.path}.keys", newPw, true))
        // Teardown order of WalletService.stop(): abort the node requests, then store and close. The abort is
        // sticky on this wallet only; the reopened wallet below must still reach the node.
        call("abortDaemonRequests") { a.abortDaemonRequests() }
        assertTrue(a.store())
        assertTrue(a.close())

        val reopened = call("openWalletJ") { manager.openWallet(fileA.path, newPw) }
        try {
            assertTrue(reopened.status.errorString, reopened.status.isOk)
            assertEquals(balance, reopened.balanceAll)
            assertEquals("Renamed", reopened.getSubaddressLabel(0, 1))
            assertEquals(2, reopened.numAccounts)
            // Patch 0010: a node that requires verified TLS never falls back to plain HTTP. The regtest node
            // speaks plain HTTP only, so the required-TLS init must not connect.
            call("initWithProxyJ") { reopened.init(0, "", true) }
            assertNotEquals(Wallet.ConnectionStatus.ConnectionStatus_Connected, reopened.connectionStatus)
            assertTrue(call("initWithProxyJ") { reopened.init(0, "") })
            assertEquals(Wallet.ConnectionStatus.ConnectionStatus_Connected, reopened.connectionStatus)
            assertTrue(reopened.refresh())
            assertEquals(balance, reopened.balanceAll)
        } finally {
            reopened.close()
        }

        val missing = EXPECTED - covered
        Log.i(TAG, "covered ${covered.size}: ${covered.sorted()}")
        assertTrue("not covered: $missing", missing.isEmpty())
        Log.i(TAG, "PASS everyReachableBindingRuns lib=$version bindings=${EXPECTED.size}")
    }

    private companion object {
        const val TAG = "Wallet2Coverage"
        const val XMR = 1_000_000_000_000L
        const val VELVET_VIEW_KEY = "49774391fa5e8d249fc2c5b45dadef13534bf2483dede880dac88f061e809100"

        /** Every JNI binding with a Kotlin or Java declaration (115 of the 123 in monerujo.cpp). */
        val EXPECTED = setOf(
            "refresh(coins)", "lookupTxt", "commit", "getAmount", "getDust", "getErrorString", "getFee", "getFirstTxIdJ",
            "getStatusJ(pending)", "getTxCount", "getTxIdsJ", "getCount(history)", "refreshJ", "addAccount", "addSubaddress",
            "createSweepTransaction", "createSweepUnmixableTransactionJ", "createTransactionJ", "createTransactionMultDest",
            "disposeTransaction", "estimateTransactionFee", "generatePaymentId", "getAddressJ", "getAmountFromDouble",
            "getAmountFromString", "getApproximateBlockChainHeight", "getBalance", "getBalanceAll", "getBlockChainHeight",
            "getCoinsJ", "getConnectionStatusJ", "getDaemonBlockChainHeight", "getDaemonBlockChainTargetHeight", "getDefaultMixin",
            "getDeviceTypeJ", "getDisplayAmount", "getFilename", "getHistoryJ", "getIntegratedAddress", "getMaximumAllowedAmount",
            "getNumAccounts", "getNumSubaddresses", "getPath", "getPaymentIdFromAddress", "getPublicSpendKey", "getPublicViewKey",
            "getRestoreHeight", "getSecretSpendKey", "getSecretViewKey", "getSeed", "getSeedLanguage", "getSubaddressLabel",
            "getTxKey", "getUnlockedBalance", "getUnlockedBalanceAll", "getUserNote", "initJ", "initWithProxyJ", "interruptRefresh",
            "isAddressValid", "isKeyValid", "isPaymentIdValid", "isWatchOnly", "nettype", "pauseRefresh", "refresh", "refreshAsync",
            "rescanBlockchainAsyncJ", "setDefaultMixin", "setListenerJ", "setOffline", "setPassword", "setProxy", "setRestoreHeight",
            "setSeedLanguage", "setSubaddressLabel", "setTrustedDaemon", "setUserNote", "startRefresh", "statusWithErrorString",
            "store", "trustedDaemon", "closeJ", "createWalletFromKeysJ", "generateAddress", "generateKey", "getBlockchainHeight",
            "getBlockchainTargetHeight", "getBlockTarget", "getDaemonVersion", "getMiningHashRate", "getNetworkDifficulty",
            "initLogger", "isMining", "logDebug", "logError", "logInfo", "logWarning", "moneroVersion", "openWalletJ",
            "queryWalletDeviceJ", "recoveryWalletJ", "resolveOpenAlias", "setDaemonAddressJ", "setLogLevel", "setProxy(manager)",
            "startMining", "stopMining", "verifyWalletPassword", "walletExists", "pbkdf2HmacSha256J", "abortJ",
            "getBytesReceived", "abortDaemonRequests", "setSubaddressLookahead"
        )
    }
}
