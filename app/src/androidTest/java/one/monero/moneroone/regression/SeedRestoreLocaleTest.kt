package one.monero.moneroone.regression

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.util.Helper
import io.horizontalsystems.monerokit.util.RestoreHeight
import kotlinx.coroutines.runBlocking
import one.monero.moneroone.core.wallet.SeedType
import one.monero.moneroone.core.wallet.SeedValidation
import one.monero.moneroone.core.wallet.WalletFilePasswords
import one.monero.moneroone.core.wallet.seed.Polyseed
import one.monero.moneroone.core.wallet.seed.SeedWordLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale
import java.util.UUID
import io.horizontalsystems.monerokit.model.WalletManager as NativeWalletManager

/**
 * R2: seed restore by date and by height while the phone runs in Thai, Arabic or Japanese (other
 * calendars and digits), for every legacy language, BIP39 and Polyseed, through the app's chain: the
 * restore screen's date -> height (RestoreHeight), the string the ViewModel hands the kit, the kit's
 * recovery, then open, store, close, reopen. The height in the wallet file must be the one the same date
 * gives in English, and never 0. iOS had a bug like this (a restore by date in Thai started at block 0).
 * Runs every set `-e rounds N` times (default 3). No network: the node is a closed local port.
 */
@RunWith(AndroidJUnit4::class)
class SeedRestoreLocaleTest {

    private val context get() = Wallet2Dump.context

    private val locales = listOf(
        "th-TH", "th-TH-u-ca-buddhist-nu-thai", "ar-EG", "ar-SA-u-nu-arab", "ja-JP", "ja-JP-u-ca-japanese", "en-US"
    ).map { Locale.forLanguageTag(it) }

    /** UTC midnights, as the Material date picker gives them. */
    private val dates = listOf("2016-07-01", "2021-11-20", "2024-02-29", "2025-12-31")
        .map { LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }

    private fun withLocale(locale: Locale, block: () -> Unit) {
        val saved = Locale.getDefault()
        Locale.setDefault(locale)
        try { block() } finally { Locale.setDefault(saved) }
    }

    @Test
    fun restoreByDateAndHeightInEveryLocale() = runBlocking<Unit> {
        SeedWordLists.initialize(context)
        val rounds = Wallet2Dump.args("rounds")?.toIntOrNull() ?: 3
        assertTrue(rounds >= 3)

        // The reference: what each date gives in English.
        val reference = mutableListOf<Long>()
        withLocale(Locale.US) { dates.forEach { reference += RestoreHeight.getInstance().getHeight(Date(it)) } }
        assertTrue("reference heights $reference", reference.all { it > 0 } && reference == reference.sorted())
        val polyRef = mutableMapOf<String, Long>()
        val goldens = Goldens.all()
        withLocale(Locale.US) { goldens.filter { it.birthdayUnix != null }.forEach { polyRef[it.name] = Polyseed.restoreHeight(it.birthdayUnix!!) } }
        Log.i(TAG, "reference $reference polyseed $polyRef")

        var restores = 0
        for (round in 1..rounds) {
            for (locale in locales) withLocale(locale) {
                // The restore screen's date -> height, in this locale.
                val heights = dates.map { RestoreHeight.getInstance().getHeight(Date(it)) }
                assertEquals("$locale: date -> height", reference, heights)
                goldens.filter { it.birthdayUnix != null }.forEach {
                    assertEquals("$locale ${it.name}: Polyseed birthday height", polyRef[it.name], Polyseed.restoreHeight(it.birthdayUnix!!))
                }
            }
            for ((i, g) in goldens.withIndex()) {
                val locale = locales[(i + round) % locales.size]
                // By date (the ViewModel passes height.toString()), or by a typed height every other seed.
                val byDate = (i + round) % 2 == 0
                val expected = if (g.birthdayUnix != null) polyRef.getValue(g.name) else if (byDate) reference[i % reference.size] else TYPED_HEIGHT
                withLocale(locale) {
                    val heightText = if (g.birthdayUnix != null) Polyseed.restoreHeight(g.birthdayUnix).toString()
                    else if (byDate) RestoreHeight.getInstance().getHeight(Date(dates[i % dates.size])).toString()
                    else TYPED_HEIGHT.toString()
                    runBlocking { restoreRoundTrip(g, heightText, expected, "$locale round $round") }
                }
                restores++
            }
            Log.i(TAG, "round $round/$rounds ok")
        }
        // Digits the Arabic keyboard can type reach the kit as Unicode digits; record what the kit makes of them.
        withLocale(Locale.forLanguageTag("ar-EG")) {
            Log.i(TAG, "arabic-indic digits: ${String.format(Locale.forLanguageTag("ar-EG"), "%d", TYPED_HEIGHT)} -> ${String.format(Locale.forLanguageTag("ar-EG"), "%d", TYPED_HEIGHT).toLongOrNull()}")
        }
        Log.i(TAG, "PASS rounds=$rounds restores=$restores locales=${locales.size}")
    }

    private suspend fun restoreRoundTrip(g: Goldens.Golden, heightText: String, expected: Long, where: String) {
        // Goldens holds what reaches wallet2 (BIP39 and Polyseed already converted); lowercase as restoreNormalized does.
        val validated = SeedValidation.validate(g.words.map { it.lowercase(Locale.ROOT) }, SeedType.ELECTRUM_25)
        g.address?.let { assertEquals("${g.name} $where: validated primary", it, validated.primaryAddress) }
        val id = "locale-test-${UUID.randomUUID()}"
        val file = File(Helper.getWalletRoot(context), id)
        val password = WalletFilePasswords.throwaway()
        try {
            val kit = MoneroKit.getInstance(context, validated.electrum, heightText, id, password, DEAD_NODE, false)
            try {
                kit.start()
                g.address?.let { assertEquals("${g.name} $where: kit primary", it, kit.checkedWalletFilePrimaryAddress) }
            } finally {
                kit.release()
                kit.stop()
            }
            val manager = NativeWalletManager.getInstance()
            val wallet = manager.openWallet(file.absolutePath, password)
            try {
                assertTrue("${g.name} $where: open ${wallet.status}", wallet.status.isOk)
                assertEquals("${g.name} $where: restore height (text '$heightText')", expected, wallet.restoreHeight)
                g.spendKey?.let { assertEquals("${g.name} $where: spend key", it, wallet.secretSpendKey) }
                assertTrue(wallet.store())
            } finally {
                assertTrue(wallet.close())
            }
            val reopened = manager.openWallet(file.absolutePath, password)
            try {
                assertTrue("${g.name} $where: reopen ${reopened.status}", reopened.status.isOk)
                assertEquals("${g.name} $where: reopened height", expected, reopened.restoreHeight)
                g.address?.let { assertEquals(it, reopened.address) }
            } finally {
                assertTrue(reopened.close())
            }
        } finally {
            MoneroKit.deleteWallet(context, id)
        }
    }

    private companion object {
        const val TAG = "SeedLocaleTest"
        const val TYPED_HEIGHT = 3_123_456L
        const val DEAD_NODE = "localhost:1"
    }
}
