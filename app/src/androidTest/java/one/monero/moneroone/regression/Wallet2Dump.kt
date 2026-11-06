package one.monero.moneroone.regression

import androidx.test.platform.app.InstrumentationRegistry
import io.horizontalsystems.monerokit.model.CoinsInfo
import io.horizontalsystems.monerokit.model.TransactionInfo
import io.horizontalsystems.monerokit.model.Wallet
import io.horizontalsystems.monerokit.model.WalletManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The state of one wallet2 wallet as JSON, so the old and the new library can be compared field by
 * field (wallet2 regression pass, R1). It reads only the kit's model API (Wallet, WalletManager,
 * TransactionInfo, CoinsInfo), which is the same in the old and the new kit, so this file builds
 * against both.
 *
 * Keys under "volatile" change with the chain tip or the library version; a diff skips them.
 */
object Wallet2Dump {

    /** One `.keys` password for every test wallet: the low-level API takes any string. */
    val PASSWORD = "c3".repeat(32)

    val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    fun args(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    /** Test files live here, away from the app's own wallets folder. */
    val root: File get() = File(context.filesDir, "regression").apply { mkdirs() }

    fun write(name: String, json: JSONObject): File =
        File(root, "out/$name.json").apply { parentFile!!.mkdirs(); writeText(json.toString(1)) }

    fun dump(wallet: Wallet, account0Subaddresses: Int = 50, otherSubaddresses: Int = 10, extraAccounts: Int = 2): JSONObject {
        val numAccounts = wallet.numAccounts
        val accounts = JSONArray()
        for (a in 0 until numAccounts + extraAccounts) {
            val known = a < numAccounts
            val numSub = if (known) wallet.getNumSubaddresses(a) else 0
            val rows = JSONArray()
            for (i in 0 until maxOf(numSub, if (a == 0) account0Subaddresses else otherSubaddresses)) {
                rows.put(JSONObject().apply {
                    put("index", i)
                    put("address", wallet.getSubaddress(a, i))
                    if (i < numSub) put("label", wallet.getSubaddressLabel(a, i))
                })
            }
            accounts.put(JSONObject().apply {
                put("index", a)
                put("known", known)
                put("numSubaddresses", numSub)
                if (known) {
                    put("balance", wallet.getBalance(a))
                    put("unlocked", wallet.getUnlockedBalance(a))
                }
                put("subaddresses", rows)
            })
        }

        val txs = mutableListOf<JSONObject>()
        val before = wallet.accountIndex
        for (a in 0 until numAccounts) {
            wallet.accountIndex = a
            wallet.refreshHistory()
            for (t in wallet.history.all) txs += txJson(wallet, t)
        }
        wallet.accountIndex = before
        wallet.refreshHistory()
        txs.sortWith(compareBy({ it.getLong("height") }, { it.getString("hash") }, { it.getString("direction") }, { it.getInt("account") }))

        val coins = coins(wallet)
        val perSubaddress = JSONObject()
        coins.filter { !it.getBoolean("spent") }.groupBy { "${it.getInt("account")}/${it.getInt("index")}" }.toSortedMap()
            .forEach { (key, list) -> perSubaddress.put(key, list.sumOf { it.getLong("amount") }) }

        return JSONObject().apply {
            put("primary", wallet.address)
            put("nettype", wallet.nettype())
            put("watchOnly", wallet.isWatchOnly)
            put("restoreHeight", wallet.restoreHeight)
            put("secretViewKey", wallet.secretViewKey)
            put("publicViewKey", wallet.publicViewKey)
            put("publicSpendKey", wallet.publicSpendKey)
            put("secretSpendKey", wallet.secretSpendKey)
            put("seed", wallet.getSeed(""))
            put("seedLanguage", wallet.seedLanguage)
            put("integrated", wallet.getIntegratedAddress("0123456789abcdef"))
            put("numAccounts", numAccounts)
            put("balanceAll", wallet.balanceAll)
            put("unlockedAll", wallet.unlockedBalanceAll)
            put("accounts", accounts)
            put("txCount", txs.size)
            put("txs", JSONArray(txs))
            put("coinCount", coins.size)
            put("spentCoinCount", coins.count { it.getBoolean("spent") })
            put("coins", JSONArray(coins))
            put("unspentPerSubaddress", perSubaddress)
            put("volatile", JSONObject().apply {
                put("lib", WalletManager.moneroVersion())
                put("walletHeight", wallet.blockChainHeight)
                put("daemonHeight", runCatching { wallet.daemonBlockChainHeight }.getOrDefault(-1L))
                put("confirmations", JSONObject().apply { for (t in txs) put(t.getString("hash") + "/" + t.getString("direction"), t.optLong("confirmationsVolatile")) })
            })
        }.also { o -> o.getJSONArray("txs").let { arr -> for (i in 0 until arr.length()) arr.getJSONObject(i).remove("confirmationsVolatile") } }
    }

    private fun txJson(wallet: Wallet, t: TransactionInfo): JSONObject = JSONObject().apply {
        put("hash", t.hash)
        put("direction", t.direction.name)
        put("amount", t.amount)
        put("fee", t.fee)
        put("height", t.blockheight)
        put("timestamp", t.timestamp)
        put("account", t.accountIndex)
        put("subaddress", t.addressIndex)
        put("paymentId", t.paymentId)
        put("pending", t.isPending)
        put("failed", t.isFailed)
        put("unlockTime", t.unlockTime)
        put("label", t.subaddressLabel)
        put("note", wallet.getUserNote(t.hash))
        put("transfers", JSONArray().apply {
            t.transfers.orEmpty().sortedWith(compareBy({ it.address }, { it.amount })).forEach { put(JSONObject().put("address", it.address).put("amount", it.amount)) }
        })
        if (t.direction == TransactionInfo.Direction.Direction_Out) put("txKey", wallet.getTxKey(t.hash))
        put("confirmationsVolatile", t.confirmations)
    }

    private val coinFields = listOf("accountIndex", "addressIndex", "amount", "blockheight", "txHash", "spent", "frozen", "unlockTime", "unlocked")
        .associateWith { CoinsInfo::class.java.getDeclaredField(it).apply { isAccessible = true } }

    fun coins(wallet: Wallet): List<JSONObject> {
        val list = mutableListOf<JSONObject>()
        val before = wallet.accountIndex
        for (a in 0 until wallet.numAccounts) {
            wallet.accountIndex = a
            for (c in wallet.getCoinsInfos(false)) {
                fun f(n: String) = coinFields.getValue(n).get(c)
                list += JSONObject().apply {
                    put("account", f("accountIndex"))
                    put("index", f("addressIndex"))
                    put("amount", f("amount"))
                    put("height", f("blockheight"))
                    put("txHash", f("txHash"))
                    put("spent", f("spent"))
                    put("frozen", f("frozen"))
                    put("unlockTime", f("unlockTime"))
                    put("unlocked", f("unlocked"))
                }
            }
        }
        wallet.accountIndex = before
        list.sortWith(compareBy({ it.getString("txHash") }, { it.getLong("amount") }, { it.getInt("account") }, { it.getInt("index") }))
        return list
    }

    /** VmHWM (peak resident memory) of this process in kB. */
    fun peakRssKb(): Long = File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }
        .filter { it.isDigit() }.toLong()

    fun currentRssKb(): Long = File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }
        .filter { it.isDigit() }.toLong()
}

/**
 * The local regtest chain of `mo regtest` (no real funds). The host comes from the regtestHost
 * instrumentation argument: `localhost` after `adb reverse tcp:18081 tcp:18081` (and 18083, 18095).
 * Port 18081 = monerod, 18083 = the faucet wallet, 18095 = the proxy the wallets use.
 */
class Regtest(private val host: String) {
    val walletNode get() = "$host:18095"
    val faucetAddress: String by lazy { rpc(18083, "get_address", JSONObject()).getString("address") }

    fun height(): Long = rpc(18081, "get_info", JSONObject()).getLong("height")

    fun mine(blocks: Int) {
        rpc(18081, "generateblocks", JSONObject().put("amount_of_blocks", blocks).put("wallet_address", faucetAddress))
    }

    /** One faucet transfer; mines a block and tries again while the faucet's own outputs are locked. */
    fun fund(address: String, atomic: Long): String {
        var last: Exception? = null
        repeat(6) {
            try {
                runCatching { rpc(18083, "refresh", JSONObject()) }
                val destination = JSONObject().put("amount", atomic).put("address", address)
                return rpc(18083, "transfer", JSONObject().put("destinations", JSONArray().put(destination)).put("priority", 0))
                    .getString("tx_hash")
            } catch (e: Exception) {
                last = e
                mine(2)
                Thread.sleep(1_000)
            }
        }
        throw IllegalStateException("faucet transfer failed", last)
    }

    fun rpc(port: Int, method: String, params: JSONObject): JSONObject {
        val connection = URL("http://$host:$port/json_rpc").openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 180_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("jsonrpc", "2.0").put("id", "0").put("method", method).put("params", params)
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        val response = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        response.optJSONObject("error")?.let { throw IllegalStateException("$method: $it") }
        return response.getJSONObject("result")
    }
}
