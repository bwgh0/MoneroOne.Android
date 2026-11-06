package one.monero.moneroone.core.wallet

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.util.Helper
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import one.monero.moneroone.core.wallet.seed.Ed25519Scalar
import one.monero.moneroone.core.wallet.seed.SeedFormat
import one.monero.moneroone.core.wallet.seed.SeedPasteParser
import one.monero.moneroone.core.wallet.seed.SeedPhraseValidator
import one.monero.moneroone.core.wallet.seed.SeedWordLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.UUID
import io.horizontalsystems.monerokit.model.WalletManager as NativeWalletManager

/**
 * On a device: seed restore through the real wallet2 library, in every
 * legacy language and BIP39, the same chain the restore screen runs:
 * paste parsing, [SeedPhraseValidator], the ViewModel's second check
 * (restoreNormalized), [SeedValidation.validate] (the kit handoff), then
 * the kit's start (recover the wallet file, open it, read the primary
 * address) against a dead node. Then each wallet file is opened, stored
 * and closed by hand: on iOS the close (~WalletImpl) corrupted the heap
 * now and then on wallet2 version 0.18.5.4 (a boost build-flag mismatch, iOS
 * only). The whole set runs [ROUNDS] times so a rare crash shows.
 *
 * Vectors: legacy-vectors.json (shared with the unit tests and iOS
 * LegacyLanguageRestoreTests; keyHex reduced mod l is the secret spend
 * key) and the BIP39 and velvet goldens of [NativeWalletCreationTest],
 * which also pin the secret view key. Public test seeds with no funds.
 * No network: the node is a closed local port.
 */
@RunWith(AndroidJUnit4::class)
class NativeSeedRestoreTest {

    private class Vector(
        val name: String,
        /** The wallet2 language (legacy-vectors.json "lang"), or null for the goldens. */
        val lang: String?,
        val phrase: String,
        val address: String,
        val spendKey: String?,
        val viewKey: String?
    )

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val legacyVectors: List<Vector> by lazy {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("legacy-vectors.json")) {
            "legacy-vectors.json is missing from the test APK"
        }
        Json.parseToJsonElement(stream.bufferedReader().readText()).jsonArray.map { element ->
            val o = element.jsonObject
            fun field(name: String) = o.getValue(name).jsonPrimitive.content
            Vector("${field("lang")} (${field("source")})", field("lang"), field("phrase"), field("address"), spendKey(field("keyHex")), null)
        }
    }

    /** keyHex is the 32 seed bytes; wallet2's secret spend key is that value reduced mod l. */
    private fun spendKey(keyHex: String): String {
        val bytes = ByteArray(keyHex.length / 2) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return Ed25519Scalar.reduce32(bytes).joinToString("") { "%02x".format(it) }
    }

    private val goldens = listOf(
        Vector(
            name = "BIP39 abandon x23 art",
            lang = null,
            phrase = (List(23) { "abandon" } + "art").joinToString(" "),
            address = "43Xuqb8woKbELkxbc4U8ZEMk87rx8VingbtWmxXpFiJK6mKHJuK8bGGTrndC4y6DmGPdwQDyJaWgu6ZXCKNfeoRSVMTUBCX",
            spendKey = "4fe2e8fa6ad56846a4b70b5cf85a8a5ff310d8eb5daaf5b11af9591d79fc0a02",
            viewKey = "f6375bd99c5d6ba250660fe1bda555cf1eee558a5076207afb7b12602b66980b"
        ),
        Vector(
            name = "English velvet",
            lang = null,
            phrase = "velvet lymph giddy number token physics poetry unquoted nibs useful sabotage limits benches " +
                "lifestyle eden nitrogen anvil fewest avoid batch vials washing fences goat unquoted",
            address = "42ey1afDFnn4886T7196doS9GPMzexD9gXpsZJDwVjeRVdFCSoHnv7KPbBeGpzJBzHRCAs9UxqeoyFQMYbqSWYTfJJQAWDm",
            spendKey = "148d78d2aba7dbca5cd8f6abcfb0b3c009ffbdbea1ff373d50ed94d78286640e",
            viewKey = "49774391fa5e8d249fc2c5b45dadef13534bf2483dede880dac88f061e809100"
        )
    )

    @Test
    fun everyVectorRestoresOpensStoresAndClosesRepeatedly() = runBlocking<Unit> {
        SeedWordLists.initialize(context)
        val vectors = legacyVectors + goldens
        assertEquals(
            "legacy-vectors.json must cover every language Android restores",
            SeedWordLists.legacy.map { it.spec.englishName }.toSet(),
            legacyVectors.mapNotNull { it.lang }.toSet()
        )
        val rounds = InstrumentationRegistry.getArguments().getString("restoreRounds")?.toIntOrNull() ?: ROUNDS
        assertTrue("run the set at least 3 times", rounds >= 3)
        var restores = 0
        for (round in 1..rounds) {
            for (v in vectors) {
                restoreRoundTrip(v)
                restores++
                Log.i(TAG, "round $round/$rounds ok: ${v.name}")
            }
        }
        Log.i(TAG, "PASS rounds=$rounds vectors=${vectors.size} restores=$restores")
    }

    private suspend fun restoreRoundTrip(v: Vector) {
        // The restore screen: paste, then the validator's restore words.
        val tokens = SeedPasteParser.parse(v.phrase)
        val format = checkNotNull(SeedFormat.forWordCount(tokens.size)) { "${v.name}: ${tokens.size} words" }
        val entered = SeedPhraseValidator.validate(format, tokens)
        check(entered is SeedPhraseValidator.Verdict.Valid) { "${v.name}: the validator rejected the phrase: $entered" }

        // WalletViewModel.restoreNormalized: lowercase, validate again, store lowercase.
        val typed = entered.restoreWords.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val verdict = SeedPhraseValidator.validate(format, typed)
        check(verdict is SeedPhraseValidator.Verdict.Valid) { "${v.name}: restoreNormalized would reject the phrase" }
        val stored = verdict.restoreWords.map { it.lowercase(Locale.ROOT) }
        val seedType = when (format) {
            SeedFormat.POLYSEED -> SeedType.POLYSEED_16
            SeedFormat.BIP39 -> SeedType.BIP39_24
            SeedFormat.LEGACY -> SeedType.ELECTRUM_25
        }

        // addWalletInternal: validation and the kit handoff.
        val validated = SeedValidation.validate(stored, seedType)
        assertEquals("${v.name}: validated primary", v.address, validated.primaryAddress)

        val id = "restore-test-${UUID.randomUUID()}"
        val file = File(Helper.getWalletRoot(context), id)
        // The `.keys` password, as WalletFilePasswords gives the app for each wallet.
        val password = WalletFilePasswords.throwaway()
        try {
            // WalletManager.initialize + start: recover the file, open it, read its primary; the dead node closes it.
            val kit = MoneroKit.getInstance(context, validated.electrum, RESTORE_HEIGHT.toString(), id, password, DEAD_NODE, false)
            try {
                kit.start()
                assertEquals("${v.name}: kit file primary", v.address, kit.checkedWalletFilePrimaryAddress)
                assertEquals("${v.name}: kit seed primary", v.address, kit.seedPrimaryAddress())
            } finally {
                kit.release()
                kit.stop()
            }
            assertTrue("${v.name}: no keys file written", File(file.parentFile, "$id.keys").isFile)

            // Open, store, close: the close deletes WalletImpl, the step that crashed on iOS.
            val manager = NativeWalletManager.getInstance()
            val wallet = manager.openWallet(file.absolutePath, password)
            try {
                assertTrue("${v.name}: open failed: ${wallet.status}", wallet.status.isOk)
                assertEquals("${v.name}: opened address", v.address, wallet.address)
                v.spendKey?.let { assertEquals("${v.name}: secret spend key", it, wallet.secretSpendKey) }
                v.viewKey?.let { assertEquals("${v.name}: secret view key", it, wallet.secretViewKey) }
                assertTrue("${v.name}: store failed: ${wallet.status}", wallet.store())
            } finally {
                assertTrue("${v.name}: close failed", wallet.close())
            }
            assertTrue("${v.name}: store wrote no cache", file.isFile)

            // The stored cache opens again.
            val reopened = manager.openWallet(file.absolutePath, password)
            try {
                assertTrue("${v.name}: reopen failed: ${reopened.status}", reopened.status.isOk)
                assertEquals("${v.name}: reopened address", v.address, reopened.address)
            } finally {
                assertTrue("${v.name}: second close failed", reopened.close())
            }
        } finally {
            MoneroKit.deleteWallet(context, id)
        }
    }

    private companion object {
        const val TAG = "SeedRestoreTest"

        /** At least 3 (the iOS crash showed in 2 of 3 runs); `-e restoreRounds N` overrides. */
        const val ROUNDS = 5

        /** Any fixed height works: recovery reads no chain data. */
        const val RESTORE_HEIGHT = 3_400_000L

        /** Loopback port 1: the connection is refused at once, so nothing leaves the device. */
        const val DEAD_NODE = "127.0.0.1:1"
    }
}
