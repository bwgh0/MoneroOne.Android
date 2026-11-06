package one.monero.moneroone.regression

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.horizontalsystems.hdwalletkit.Mnemonic
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.data.NodeInfo
import io.horizontalsystems.monerokit.data.TxData
import io.horizontalsystems.monerokit.model.PendingTransaction
import io.horizontalsystems.monerokit.model.PendingTransaction.Priority
import io.horizontalsystems.monerokit.model.TransactionInfo
import io.horizontalsystems.monerokit.model.Wallet
import io.horizontalsystems.monerokit.model.WalletManager
import io.horizontalsystems.monerokit.toElectrum
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * wallet2 regression pass (old library vs new library), run by hand with `am instrument`, one method
 * at a time. The same file builds against the old kit (wallet2 version 0.18.3.4, v1.1.0-23) and the new one
 * (version 0.18.5.4), and each run writes JSON to files/regression/out for a diff on the Mac.
 *
 * - [regtestMoneyPaths]: the money paths on the local regtest chain (receive to primary, subaddress and a
 *   second account; locked and insufficient funds; every priority; sends in a row; spend right after
 *   unlock; send from a second account; sweep; payment id; notes; tx keys; a view-only wallet sees the
 *   incoming funds and cannot send). Balances are checked to the piconero. Args: regtestHost, tag.
 * - [dumpCache]: opens a wallet file another run wrote (a copy), dumps it before and after a refresh.
 *   Args: src (tag/wallet, e.g. old/A), out, regtestHost.
 * - [restoreFromSeed]: restores a wallet of a [regtestMoneyPaths] run from its seed and dumps it.
 *   Args: src (tag/wallet), out, regtestHost.
 * - [viewOnlyMainnet]: a public view-only mainnet wallet from a fixed height: sync time, peak memory,
 *   dump. Args: node, height, out. Never sends. Emulators only.
 * - [goldens]: addresses, subaddresses and keys of the golden seeds, no network. Args: out.
 */
@RunWith(AndroidJUnit4::class)
class Wallet2RegressionTest {

    private val manager get() = WalletManager.getInstance()
    private val root get() = Wallet2Dump.root
    private val steps = JSONArray()

    private fun note(step: String, vararg values: Pair<String, Any?>) {
        val o = JSONObject().put("step", step)
        values.forEach { o.put(it.first, it.second ?: JSONObject.NULL) }
        steps.put(o)
        Log.i(TAG, o.toString())
    }

    private fun arg(name: String): String {
        val value = Wallet2Dump.args(name)
        assumeTrue("needs -e $name", !value.isNullOrEmpty())
        return value!!
    }

    private fun newSeed(): List<String> =
        Seed.Bip39(Mnemonic().generate(Mnemonic.EntropyStrength.VeryHigh), "").toElectrum().let { (it as Seed.Electrum).mnemonic }

    private fun recover(file: File, words: List<String>, height: Long): Wallet {
        file.parentFile!!.mkdirs()
        val wallet = manager.recoveryWallet(file, Wallet2Dump.PASSWORD, words.joinToString(" "), "", height)
        assertTrue("recover: ${wallet.status.errorString}", wallet.status.isOk)
        return wallet
    }

    private fun connect(wallet: Wallet) {
        assertTrue("init: ${wallet.status.errorString}", wallet.init(0))
        wallet.setTrustedDaemon(true)
        assertTrue("refresh: ${wallet.status.errorString}", wallet.refresh())
    }

    private fun txData(destination: String, amount: Long, priority: Priority) = TxData().apply {
        setDestination(destination)
        setAmount(amount)
        mixin = MoneroKit.MIXIN
        this.priority = priority
    }

    private class Sent(val name: String, val txid: String, val amount: Long, val fee: Long, val txKey: String, val account: Int, val destination: String, val estimate: Long)

    /** Builds, reads and commits one transfer the way WalletService does (pocket change, then create, commit). */
    private fun send(wallet: Wallet, name: String, destination: String, amount: Long, priority: Priority): Sent {
        val data = txData(destination, amount, priority)
        val estimate = wallet.estimateTransactionFee(data)
        data.createPocketChange(wallet)
        val pending = wallet.createTransaction(data)
        assertEquals("$name create: ${pending.errorString}", PendingTransaction.Status.Status_Ok, pending.status)
        val txid = pending.firstTxId
        val fee = pending.fee
        val sentAmount = pending.amount
        assertEquals("$name: one transaction", 1L, pending.txCount)
        assertTrue("$name commit: ${pending.errorString}", pending.commit("", true))
        val txKey = wallet.getTxKey(txid)
        assertTrue("$name: tx key '$txKey'", Regex("[0-9a-f]{64}").matches(txKey))
        wallet.disposePendingTransaction()
        note(name, "txid" to txid, "amount" to sentAmount, "fee" to fee, "estimate" to estimate, "priority" to priority.name, "account" to wallet.accountIndex)
        return Sent(name, txid, sentAmount, fee, txKey, wallet.accountIndex, destination, estimate)
    }

    /** Creates a transfer that must fail and returns wallet2's error. */
    private fun mustFail(wallet: Wallet, name: String, destination: String, amount: Long): String {
        val data = txData(destination, amount, Priority.Priority_Medium)
        val pending = wallet.createTransaction(data)
        assertNotEquals("$name: wallet2 built it", PendingTransaction.Status.Status_Ok, pending.status)
        val error = pending.errorString
        wallet.disposePendingTransaction()
        note(name, "error" to error)
        return error
    }

    private fun history(wallet: Wallet): List<TransactionInfo> {
        val all = mutableListOf<TransactionInfo>()
        val before = wallet.accountIndex
        for (a in 0 until wallet.numAccounts) {
            wallet.accountIndex = a
            wallet.refreshHistory()
            all += wallet.history.all
        }
        wallet.accountIndex = before
        return all
    }

    private fun refreshAll(vararg wallets: Wallet) = wallets.forEach { assertTrue(it.status.errorString, it.refresh()) }

    // --- R3 at the library level, and the history the old/new dumps compare --------------------------

    @Test
    fun regtestMoneyPaths() {
        val rt = Regtest(arg("regtestHost"))
        val tag = arg("tag")
        manager.setDaemon(NodeInfo.fromString(rt.walletNode))
        val dir = File(root, tag).apply { deleteRecursively(); mkdirs() }
        val seedA = newSeed()
        val seedB = newSeed()
        val start = rt.height()
        val a = recover(File(dir, "A"), seedA, start)
        val b = recover(File(dir, "B"), seedB, start)
        val info = JSONObject().put("lib", WalletManager.moneroVersion()).put("start", start)
            .put("A", JSONObject().put("seed", seedA.joinToString(" ")).put("restoreHeight", start))
            .put("B", JSONObject().put("seed", seedB.joinToString(" ")).put("restoreHeight", start))
        try {
            connect(a)
            connect(b)

            // Subaddresses and a second account.
            a.addSubaddress(0, "Receive 1")
            a.addSubaddress(0, "Receive 2")
            a.addAccount("Second")
            a.addSubaddress(1, "Second 1")
            a.addSubaddress(1, "Second 2")
            b.addSubaddress(0, "B 1")
            assertEquals(2, a.numAccounts)
            assertEquals(3, a.getNumSubaddresses(0))
            assertEquals(3, a.getNumSubaddresses(1))
            assertEquals("Second 2", a.getSubaddressLabel(1, 2))

            // Receive: 6 x 1 XMR to the primary, 1 to (0,1), 0.7 to (1,0), 0.3 to (1,2).
            val funding = List(6) { a.address to XMR } + listOf(a.getSubaddress(0, 1) to XMR, a.getSubaddress(1, 0) to 7 * XMR / 10, a.getSubaddress(1, 2) to 3 * XMR / 10)
            val funded = funding.sumOf { it.second }
            funding.forEach { (address, amount) -> rt.fund(address, amount) }
            rt.mine(1)
            refreshAll(a)
            assertEquals("received", funded, a.balanceAll)
            assertEquals("account 0", 7 * XMR, a.getBalance(0))
            assertEquals("account 1", XMR, a.getBalance(1))
            val lockedErr = mustFail(a, "locked funds", b.address, XMR / 10)
            info.put("lockedError", lockedErr)

            // Spend right after the unlock (10 blocks).
            var unlockMines = 0
            while (a.unlockedBalanceAll < funded && unlockMines < 12) {
                rt.mine(1); unlockMines++; refreshAll(a)
            }
            assertEquals("unlocked after 10 blocks", funded, a.unlockedBalanceAll)
            info.put("unlockMines", unlockMines)
            info.put("insufficientError", mustFail(a, "insufficient funds", b.address, 1000 * XMR))

            // Every priority: wallet2's estimate and the real fee, not sent.
            val fees = JSONArray()
            var lastFee = 0L
            for (p in listOf(Priority.Priority_Low, Priority.Priority_Medium, Priority.Priority_High, Priority.Priority_Default)) {
                val data = txData(b.address, XMR / 20, p)
                val estimate = a.estimateTransactionFee(data)
                val pending = a.createTransaction(data)
                assertEquals("${p.name}: ${pending.errorString}", PendingTransaction.Status.Status_Ok, pending.status)
                val fee = pending.fee
                a.disposePendingTransaction()
                if (p != Priority.Priority_Default) {
                    assertTrue("${p.name} fee $fee below the lower priority's $lastFee", fee >= lastFee)
                    lastFee = fee
                }
                fees.put(JSONObject().put("priority", p.name).put("estimate", estimate).put("fee", fee))
            }
            info.put("priorityFees", fees)
            note("priority fees", "fees" to fees)

            // Sends in a row with no block between: primary, subaddress, integrated address, primary.
            val sends = mutableListOf<Sent>()
            sends += send(a, "send primary", b.address, XMR / 2, Priority.Priority_Medium)
            sends += send(a, "send subaddress", b.getSubaddress(0, 1), XMR / 5, Priority.Priority_Low)
            sends += send(a, "send integrated", b.getIntegratedAddress(PAYMENT_ID), 15 * XMR / 100, Priority.Priority_High)
            sends += send(a, "send fourth", b.address, XMR / 10, Priority.Priority_Default)
            assertTrue(a.setUserNote(sends[0].txid, "R3 note"))
            assertEquals("R3 note", a.getUserNote(sends[0].txid))

            // Unconfirmed: A shows the sends pending, B sees them in the pool.
            refreshAll(a, b)
            val pendingOut = history(a).filter { it.isPending }.map { it.hash }.toSet()
            assertEquals("pending outgoing", sends.map { it.txid }.toSet(), pendingOut)
            val poolIn = history(b).filter { it.isPending && it.direction == TransactionInfo.Direction.Direction_In }.map { it.hash }.toSet()
            note("pool", "pendingOut" to pendingOut.size, "poolIn" to poolIn.size)
            info.put("poolIncomingSeen", poolIn.size)
            rt.mine(1)
            refreshAll(a, b)

            // Send from the second account.
            a.accountIndex = 1
            sends += send(a, "send from account 1", b.address, 4 * XMR / 10, Priority.Priority_Medium)
            a.accountIndex = 0
            rt.mine(10)
            refreshAll(a, b)

            // A larger send that needs several inputs, change outputs among them.
            sends += send(a, "send multi-input", b.getSubaddress(0, 1), 2 * XMR, Priority.Priority_Medium)
            rt.mine(10)
            refreshAll(a, b)

            // B: every incoming amount to the piconero, then send all back to A (0,2).
            val bIn = history(b).filter { it.direction == TransactionInfo.Direction.Direction_In }
            for (s in sends) {
                val got = bIn.filter { it.hash == s.txid }
                assertEquals("${s.name}: B rows", 1, got.size)
                assertEquals("${s.name}: B amount", s.amount, got[0].amount)
                val expectedIndex = if (s.destination == b.getSubaddress(0, 1)) 1 else 0
                assertEquals("${s.name}: B subaddress", expectedIndex, got[0].addressIndex)
                if (s.name == "send integrated") assertEquals("payment id", PAYMENT_ID, got[0].paymentId)
            }
            val received = sends.sumOf { it.amount }
            assertEquals("B balance", received, b.balanceAll)
            assertEquals("B unlocked", received, b.unlockedBalanceAll)
            val sweepData = txData(a.getSubaddress(0, 2), Wallet.SWEEP_ALL, Priority.Priority_Medium)
            val sweep = b.createTransaction(sweepData)
            assertEquals("sweep: ${sweep.errorString}", PendingTransaction.Status.Status_Ok, sweep.status)
            val sweepAmount = sweep.amount
            val sweepFee = sweep.fee
            val sweepIds = sweep.txIds
            assertEquals("sweep: amount + fee = balance", received, sweepAmount + sweepFee)
            assertTrue("sweep commit: ${sweep.errorString}", sweep.commit("", true))
            b.disposePendingTransaction()
            note("sweep", "txids" to JSONArray(sweepIds), "amount" to sweepAmount, "fee" to sweepFee)
            rt.mine(10)
            refreshAll(a, b)
            assertEquals("B after sweep", 0L, b.balanceAll)

            // A to the piconero.
            val expectedA = funded - sends.sumOf { it.amount + it.fee } + sweepAmount
            assertEquals("A balance", expectedA, a.balanceAll)
            assertEquals("A unlocked", expectedA, a.unlockedBalanceAll)
            assertEquals("A account 1", XMR - sends.filter { it.account == 1 }.sumOf { it.amount + it.fee }, a.getBalance(1))

            // History fee and amount = the built transaction; tx key unchanged after the commit.
            val aOut = history(a).filter { it.direction == TransactionInfo.Direction.Direction_Out }
            for (s in sends) {
                val row = aOut.single { it.hash == s.txid }
                assertEquals("${s.name}: history fee", s.fee, row.fee)
                assertEquals("${s.name}: history amount", s.amount, row.amount)
                assertEquals("${s.name}: history account", s.account, row.accountIndex)
                assertEquals("${s.name}: tx key", s.txKey, a.getTxKey(s.txid))
                assertFalse(row.isPending)
            }
            val aIn = history(a).filter { it.direction == TransactionInfo.Direction.Direction_In }
            assertEquals("A incoming rows", funding.size + sweepIds.size, aIn.size)
            assertTrue("sweep lands on (0,2)", aIn.filter { it.hash in sweepIds }.all { it.accountIndex == 0 && it.addressIndex == 2 })

            // View-only A: sees every incoming output, cannot send.
            val viewOnly = manager.createWalletWithKeys(File(dir, "A-view"), Wallet2Dump.PASSWORD, "English", start, a.address, a.secretViewKey, "")
            try {
                assertTrue(viewOnly.status.errorString, viewOnly.status.isOk)
                assertTrue(viewOnly.isWatchOnly)
                connect(viewOnly)
                val vIn = history(viewOnly).filter { it.direction == TransactionInfo.Direction.Direction_In }.associateBy { it.hash }
                for (t in aIn) assertEquals("view-only sees ${t.hash}", t.amount, vIn[t.hash]?.amount)
                val bBefore = b.balanceAll
                val attempt = viewOnly.createTransaction(txData(b.address, XMR / 10, Priority.Priority_Medium))
                val built = attempt.status == PendingTransaction.Status.Status_Ok
                val committed = built && attempt.commit("", true)
                val error = attempt.errorString
                viewOnly.disposePendingTransaction()
                rt.mine(1)
                refreshAll(b)
                assertEquals("a view-only wallet sent funds", bBefore, b.balanceAll)
                assertFalse("a view-only commit succeeded", committed)
                info.put("viewOnly", JSONObject().put("balance", viewOnly.balanceAll).put("incoming", vIn.size).put("built", built).put("error", error))
                note("view-only", "balance" to viewOnly.balanceAll, "built" to built, "error" to error)
                assertTrue(viewOnly.store())
            } finally {
                viewOnly.close()
            }

            // Settle: 20 more blocks, so every output is unlocked in every later dump.
            rt.mine(20)
            refreshAll(a, b)
            assertTrue(a.store())
            assertTrue(b.store())
            info.put("sends", JSONArray().apply {
                sends.forEach { put(JSONObject().put("name", it.name).put("txid", it.txid).put("amount", it.amount).put("fee", it.fee).put("estimate", it.estimate).put("txKey", it.txKey).put("account", it.account)) }
            })
            info.put("sweep", JSONObject().put("txids", JSONArray(sweepIds)).put("amount", sweepAmount).put("fee", sweepFee))
            info.put("A", info.getJSONObject("A").put("balance", a.balanceAll).put("address", a.address))
            info.put("B", info.getJSONObject("B").put("balance", b.balanceAll).put("address", b.address))
            info.put("end", rt.height())
            info.put("steps", steps)
            File(dir, "info.json").writeText(info.toString(1))
            Wallet2Dump.write("$tag-A-live", Wallet2Dump.dump(a))
            Wallet2Dump.write("$tag-B-live", Wallet2Dump.dump(b))
            Log.i(TAG, "PASS regtestMoneyPaths tag=$tag lib=${WalletManager.moneroVersion()} sends=${sends.size}")
        } finally {
            info.put("steps", steps)
            File(dir, "info.json").writeText(info.toString(1))
            a.close()
            b.close()
        }
    }

    // --- Dumps -------------------------------------------------------------------------------------

    /** Copies src's files (so the original stays as the other library wrote it), opens the copy, dumps it. */
    @Test
    fun dumpCache() {
        val src = File(root, arg("src"))
        val out = arg("out")
        val copy = File(root, "copies/$out/${src.name}").apply { parentFile!!.deleteRecursively(); parentFile!!.mkdirs() }
        src.copyTo(copy)
        File("${src.path}.keys").copyTo(File("${copy.path}.keys"))
        val wallet = manager.openWallet(copy.path, Wallet2Dump.PASSWORD)
        try {
            assertTrue("open: ${wallet.status.errorString}", wallet.status.isOk)
            val json = JSONObject().put("cache", Wallet2Dump.dump(wallet))
            Wallet2Dump.args("regtestHost")?.let { host ->
                manager.setDaemon(NodeInfo.fromString(Regtest(host).walletNode))
                connect(wallet)
                json.put("refreshed", Wallet2Dump.dump(wallet))
            }
            Wallet2Dump.write(out, json)
            Log.i(TAG, "PASS dumpCache $out lib=${WalletManager.moneroVersion()}")
        } finally {
            wallet.close()
        }
    }

    @Test
    fun restoreFromSeed() {
        val (tag, name) = arg("src").split("/")
        val out = arg("out")
        val rt = Regtest(arg("regtestHost"))
        val meta = JSONObject(File(root, "$tag/info.json").readText()).getJSONObject(name)
        manager.setDaemon(NodeInfo.fromString(rt.walletNode))
        val file = File(root, "restores/$out/wallet").apply { parentFile!!.deleteRecursively() }
        val wallet = recover(file, meta.getString("seed").split(" "), meta.getLong("restoreHeight"))
        try {
            // A second account and the same subaddress counts, so the dump has the same rows to compare.
            val started = SystemClock.elapsedRealtime()
            connect(wallet)
            val json = JSONObject().put("restored", Wallet2Dump.dump(wallet)).put("syncMs", SystemClock.elapsedRealtime() - started)
            assertTrue(wallet.store())
            Wallet2Dump.write(out, json)
            Log.i(TAG, "PASS restoreFromSeed $out lib=${WalletManager.moneroVersion()}")
        } finally {
            wallet.close()
        }
    }

    /**
     * A public view-only mainnet wallet (no spend key, nothing can be sent) restored at a fixed height:
     * sync time to the tip, peak memory of this process, and the dump.
     */
    @Test
    fun viewOnlyMainnet() {
        val node = arg("node")
        val height = arg("height").toLong()
        val out = arg("out")
        val address = Wallet2Dump.args("address") ?: GENERAL_FUND_ADDRESS
        val viewKey = Wallet2Dump.args("viewKey") ?: GENERAL_FUND_VIEW_KEY
        manager.setDaemon(NodeInfo.fromString(node))
        val file = File(root, "viewonly/$out/wallet").apply { parentFile!!.deleteRecursively(); parentFile!!.mkdirs() }
        val rssBefore = Wallet2Dump.currentRssKb()
        val wallet = manager.createWalletWithKeys(file, Wallet2Dump.PASSWORD, "English", height, address, viewKey, "")
        try {
            assertTrue(wallet.status.errorString, wallet.status.isOk)
            assertTrue(wallet.isWatchOnly)
            assertTrue("init: ${wallet.status.errorString}", wallet.init(0))
            val started = SystemClock.elapsedRealtime()
            var rounds = 0
            do {
                assertTrue("refresh: ${wallet.status.errorString}", wallet.refresh())
                rounds++
            } while (wallet.blockChainHeight < wallet.daemonBlockChainHeight && rounds < 5)
            val syncMs = SystemClock.elapsedRealtime() - started
            val json = JSONObject()
                .put("syncMs", syncMs)
                .put("blocks", wallet.blockChainHeight - height)
                .put("tip", wallet.blockChainHeight)
                .put("rssBeforeKb", rssBefore)
                .put("rssAfterKb", Wallet2Dump.currentRssKb())
                .put("peakRssKb", Wallet2Dump.peakRssKb())
                .put("lib", WalletManager.moneroVersion())
                .put("dump", Wallet2Dump.dump(wallet, account0Subaddresses = 10, otherSubaddresses = 2, extraAccounts = 1))
            Wallet2Dump.write(out, json)
            Log.i(TAG, "PASS viewOnlyMainnet $out syncMs=$syncMs blocks=${wallet.blockChainHeight - height} peakRssKb=${Wallet2Dump.peakRssKb()}")
        } finally {
            wallet.close()
        }
    }

    /** Golden seeds, no network: the legacy vectors (13 languages), BIP39 and velvet goldens, and Polyseed. */
    @Test
    fun goldens() {
        val out = arg("out")
        val seeds = Goldens.all()
        val json = JSONObject().put("lib", WalletManager.moneroVersion())
        val dir = File(root, "goldens/$out").apply { deleteRecursively(); mkdirs() }
        for ((i, g) in seeds.withIndex()) {
            val wallet = recover(File(dir, "w$i"), g.words, GOLDEN_HEIGHT)
            try {
                if (g.address != null) assertEquals("${g.name}: primary", g.address, wallet.address)
                if (g.spendKey != null) assertEquals("${g.name}: spend key", g.spendKey, wallet.secretSpendKey)
                // Accounts 1-3 are computed (wallet2 derives any index), no addAccount needed.
                json.put(g.name, Wallet2Dump.dump(wallet, account0Subaddresses = 50, otherSubaddresses = 10, extraAccounts = 3))
            } finally {
                wallet.close()
            }
        }
        Wallet2Dump.write(out, json)
        Log.i(TAG, "PASS goldens $out seeds=${seeds.size} lib=${WalletManager.moneroVersion()}")
    }

    private companion object {
        const val TAG = "Wallet2Regression"
        const val XMR = 1_000_000_000_000L
        const val PAYMENT_ID = "0123456789abcdef"
        const val GOLDEN_HEIGHT = 3_400_000L

        /** The Monero General Fund: its view key is public (getmonero.org), so anyone can watch it. */
        const val GENERAL_FUND_ADDRESS = "44AFFq5kSiGBoZ4NMDwYtN18obc8AemS33DBLWs3H7otXft3XjrpDtQGv7SqSsaBYBb98uNbr2VBBEt7f2wfn3RVGQBEP3A"
        const val GENERAL_FUND_VIEW_KEY = "f359631075708155cc3d92a32b75a7d02a5dcf27756707b47a2b31b21c389501"
    }
}
