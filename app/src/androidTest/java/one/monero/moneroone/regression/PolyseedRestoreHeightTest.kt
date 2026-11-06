package one.monero.moneroone.regression

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.horizontalsystems.monerokit.util.RestoreHeight
import one.monero.moneroone.core.wallet.seed.Polyseed
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import io.horizontalsystems.monerokit.model.WalletManager as NativeWalletManager

/**
 * The restore height of a Polyseed wallet, on the old and the new wallet2 (wallet2 version 0.18.5.x counts
 * get_approximate_blockchain_height from its latest fork, so a birthday before mid-2022 would start too late
 * if the app let wallet2 turn the birthday into a height). The app works the height out itself
 * (Polyseed.restoreHeight: birthday minus one month) and hands wallet2 a fixed height; wallet2 must keep that
 * height as given, through store, close and reopen. A height of 0 (no date given) must stay 0.
 * Writes files/regression/out/<out>.json. Builds against the old kit and the new one.
 */
@RunWith(AndroidJUnit4::class)
class PolyseedRestoreHeightTest {

    private val context get() = Wallet2Dump.context

    private fun unix(day: String) = LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toEpochSecond()

    @Test
    fun walletKeepsTheAppsPolyseedHeight() {
        val out = Wallet2Dump.args("out") ?: "polyseed-heights"
        val goldens = Goldens.polyseed()
        val seed = goldens.first { it.name == "polyseed ref_en1" }
        val birthdays = goldens.map { it.name to it.birthdayUnix!! }.filter { it.second < unix("2040-01-01") } +
            listOf("2016-07-01", "2021-11-01", "2022-06-29", "2022-07-01", "2022-08-13", "2023-06-01", "2024-02-29", "2025-12-31", "2026-11-01")
                .map { "date $it" to unix(it) }

        val dir = File(context.filesDir, "regression/polyseed-heights").apply { deleteRecursively(); mkdirs() }
        val manager = NativeWalletManager.getInstance()
        val rows = JSONArray()
        var approxNow = -1L
        for ((i, pair) in (birthdays + ("no date" to -1L)).withIndex()) {
            val (name, birthday) = pair
            val appHeight = if (birthday < 0) 0L else Polyseed.restoreHeight(birthday)
            if (birthday >= 0) {
                // Never later than the birthday: the chain's own height at that day (the app's date table).
                val chainAtBirthday = RestoreHeight.getInstance().getHeight(Date(birthday * 1000))
                assertTrue("$name: app height $appHeight is after the birthday height $chainAtBirthday", appHeight <= chainAtBirthday)
                assertTrue("$name: app height $appHeight more than about 2 months before $chainAtBirthday", birthday < unix("2016-08-01") || chainAtBirthday - appHeight < 45_000)
            }
            val file = File(dir, "w$i")
            val wallet = manager.recoveryWallet(file, Wallet2Dump.PASSWORD, seed.words.joinToString(" "), "", appHeight)
            val created: Long
            try {
                assertTrue("$name: recover ${wallet.status}", wallet.status.isOk)
                created = wallet.restoreHeight
                if (approxNow < 0) approxNow = wallet.approximateBlockChainHeight
                assertTrue(wallet.store())
            } finally {
                wallet.close()
            }
            val reopened = manager.openWallet(file.absolutePath, Wallet2Dump.PASSWORD)
            val after: Long
            try {
                assertTrue("$name: reopen ${reopened.status}", reopened.status.isOk)
                after = reopened.restoreHeight
            } finally {
                reopened.close()
            }
            rows.put(JSONObject().put("name", name).put("birthdayUnix", birthday).put("appHeight", appHeight)
                .put("walletHeight", created).put("reopenedHeight", after))
            Log.i(TAG, "$name birthday=$birthday app=$appHeight wallet=$created reopened=$after")
            assertEquals("$name: wallet2 changed the height", appHeight, created)
            assertEquals("$name: height after reopen", appHeight, after)
        }
        val result = JSONObject().put("rows", rows).put("volatile", JSONObject().put("approximateBlockChainHeightNow", approxNow))
        File(context.filesDir, "regression/out").apply { mkdirs() }.resolve("$out.json").writeText(result.toString(1))
        Log.i(TAG, "PASS rows=${rows.length()} approximateNow=$approxNow")
        dir.deleteRecursively()
    }

    private companion object {
        const val TAG = "PolyseedHeightTest"
    }
}
