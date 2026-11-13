package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.CakeWalletStyleConverter
import io.horizontalsystems.monerokit.Seed
import one.monero.moneroone.core.wallet.SeedPassphraseDerivation.Failure
import one.monero.moneroone.core.wallet.SeedPassphraseDerivation.FailedException
import one.monero.moneroone.core.wallet.seed.SeedTestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * Seed passphrase app logic on the JVM: the derivations that need no native
 * code (encrypted Polyseed, BIP39) against the iOS goldens, and the
 * must-not-break items of security-audit/android-funds.md that hold in pure
 * code (storage, flag, cache id, duplicate check, heal input, Backup Seed
 * data). The 25-word and plain-Polyseed offsets run cn_slow_hash (native):
 * SeedPassphraseGoldenTest (androidTest) covers them end to end.
 */
class SeedPassphraseAppTest {

    private val en1 = "raven tail swear infant grief assist regular lamp duck valid someone little harsh puppy airport language".split(" ")
    private val en1Encrypted = "soup festival edge attend unusual hawk slush grocery lady still knock way bubble shallow receive admit".split(" ")
    private val bip39 = List(23) { "abandon" } + "art"
    private val trezorWords = ("orphans afar wonders suffice hectare because fossil earth copy mohawk hawk pyramid beer " +
        "piloted aspire yellow adept liar tutor jolted quote irony kiosk meant kiosk").split(" ")

    @Before
    fun setUp() = SeedTestSupport.init()

    private fun failureOf(block: () -> Unit): Failure? = try {
        block()
        null
    } catch (e: FailedException) {
        e.failure
    }

    // --- Derivation goldens (iOS) ---------------------------------------------

    @Test
    fun `an encrypted Polyseed with its passphrase restores the plain Polyseed (item 4)`() {
        val restored = SeedPassphraseDerivation.restore(en1Encrypted, "password")
        assertEquals(en1, restored.words)
        assertEquals(SeedType.POLYSEED_16, restored.seedType)
        assertEquals(en1Encrypted, restored.displayWords)
        assertEquals(SeedType.POLYSEED_16, restored.displayType)
        // Encryption keeps the birthday: the scan starts where the plain Polyseed's would.
        assertEquals(1_638_397_746L, restored.polyseedBirthdayUnix)
        // Typed as the cells may hold it: upper case, prefixes.
        val typed = en1Encrypted.map { it.uppercase(Locale.ROOT).take(4) }
        assertEquals(en1, SeedPassphraseDerivation.restore(typed, "password").words)
        assertEquals(en1Encrypted, SeedPassphraseDerivation.restore(typed, "password").displayWords)
    }

    @Test
    fun `24 words use the BIP39 passphrase and store 25 legacy words (items 1, 9)`() {
        val restored = SeedPassphraseDerivation.restore(bip39, "TREZOR")
        assertEquals(trezorWords, restored.words)
        assertEquals(SeedType.ELECTRUM_25, restored.seedType)
        assertEquals(bip39, restored.displayWords)
        assertEquals(SeedType.BIP39_24, restored.displayType)
        assertNull(restored.polyseedBirthdayUnix)
        // Not the no-passphrase wallet of the same words.
        assertNotEquals(CakeWalletStyleConverter.getLegacySeedFromBip39(bip39, ""), restored.words)
    }

    @Test
    fun `create writes down the encrypted Polyseed or the BIP39 words`() {
        val polyseed = SeedPassphraseDerivation.create(en1, "password")
        assertEquals(en1Encrypted, polyseed.displayWords)
        assertEquals(SeedType.POLYSEED_16, polyseed.displayType)
        assertEquals(en1, polyseed.walletWords)
        assertEquals(SeedType.POLYSEED_16, polyseed.walletType)

        val created = SeedPassphraseDerivation.create(bip39, "TREZOR")
        assertEquals(bip39, created.displayWords)
        assertEquals(SeedType.BIP39_24, created.displayType)
        assertEquals(trezorWords, created.walletWords)
        assertEquals(SeedType.ELECTRUM_25, created.walletType)
    }

    @Test
    fun `bad passphrases and words fail`() {
        assertEquals(Failure.EMPTY, failureOf { SeedPassphraseDerivation.restore(bip39, "") })
        assertEquals(Failure.EMPTY, failureOf { SeedPassphraseDerivation.create(bip39, "") })
        assertEquals(Failure.TOO_LONG, failureOf { SeedPassphraseDerivation.restore(bip39, "a".repeat(257)) })
        assertEquals(Failure.TOO_LONG, failureOf { SeedPassphraseDerivation.restore(en1Encrypted, "é".repeat(128)) })
        assertFalse(SeedPassphraseDerivation.isTooLong("a".repeat(SeedPassphraseDerivation.BYTE_LIMIT)))
        // A word changed: the checksum fails.
        val changed = bip39.toMutableList().apply { this[23] = "abandon" }
        assertEquals(Failure.INVALID, failureOf { SeedPassphraseDerivation.restore(changed, "TREZOR") })
        assertEquals(Failure.INVALID, failureOf { SeedPassphraseDerivation.restore(en1.dropLast(1), "password") })
        // Create takes only fresh plain words.
        assertEquals(Failure.INVALID, failureOf { SeedPassphraseDerivation.create(en1Encrypted, "password") })
        assertEquals(Failure.INVALID, failureOf { SeedPassphraseDerivation.create(trezorWords, "password") })
    }

    // --- Characters that nobody can see (DA7) ---------------------------------

    /**
     * What the passphrase field passes on (the iOS vectors of
     * testAPassphraseLosesOnlyTheCharactersNobodyCanSee): no control
     * character (Unicode category Cc), no U+2028, no U+2029. Every other
     * character stays, and nothing is trimmed.
     */
    @Test
    fun `a passphrase loses only the characters nobody can see (DA7)`() {
        val clean = SeedPassphraseDerivation::withoutControlCharacters
        assertEquals("a", clean("a\n"))
        assertEquals("a", clean("a\r\n"))
        assertEquals("a b", clean("a b"))
        assertEquals("abc", clean("\ta\u2028b\u2029c"))
        // Each of the 65 Cc characters: U+0000 to U+001F, U+007F to U+009F.
        val controls = (0x00..0x1F) + (0x7F..0x9F)
        assertEquals(65, controls.size)
        for (control in controls) {
            assertEquals("U+%04X".format(control), "ab", clean("a${control.toChar()}b"))
        }

        val kept = listOf(
            "correct horse", " a ", "a  b", "a b　c", "café 密碼", "é",
            "👩‍💻", "a​b", "﻿a", "~!@#\$%^&*()_+{}|:\"<>?`-=[]\\;',./", ""
        )
        for (passphrase in kept) {
            assertEquals(passphrase.map { it.code }, clean(passphrase).map { it.code })
        }
    }

    /**
     * The whole of Unicode: the function drops a code point when, and only
     * when, its general category is Cc or it is U+2028 or U+2029. This is the
     * rule iOS states (generalCategory == .control, plus the two separators).
     */
    @Test
    fun `the dropped set is Unicode category Cc plus the two separators (DA7)`() {
        var dropped = 0
        for (codePoint in 0..Character.MAX_CODE_POINT) {
            val text = String(Character.toChars(codePoint))
            val hidden = Character.getType(codePoint) == Character.CONTROL.toInt() || codePoint == 0x2028 || codePoint == 0x2029
            val cleaned = SeedPassphraseDerivation.withoutControlCharacters("a${text}b")
            assertEquals("U+%04X".format(codePoint), if (hidden) "ab" else "a${text}b", cleaned)
            if (hidden) dropped++
        }
        assertEquals(67, dropped)
    }

    /** The last guard behind the field: no new wallet gets a passphrase that the user cannot type again. */
    @Test
    fun `create refuses a passphrase with a hidden character (DA7)`() {
        for (hidden in listOf("a\n", "a\r\n", "\ta", "a\u2028b", "a\u2029", "a\u0000", "a\u007F", "a\u0085")) {
            val units = hidden.map { it.code }.toString()
            assertEquals(units, Failure.INVALID, failureOf { SeedPassphraseDerivation.create(bip39, hidden) })
            assertEquals(units, Failure.INVALID, failureOf { SeedPassphraseDerivation.create(en1, hidden) })
        }
        assertNull(failureOf { SeedPassphraseDerivation.create(bip39, " correct horse ") })
    }

    /** Restore refuses nothing here: another wallet could have made such a passphrase, and it must still open its wallet. */
    @Test
    fun `restore takes a passphrase with a hidden character (DA7)`() {
        val plain = SeedPassphraseDerivation.restore(bip39, "ab")
        val withTab = SeedPassphraseDerivation.restore(bip39, "a\tb")
        assertNotEquals("The tab is part of the passphrase", plain.words, withTab.words)
    }

    // --- Must-not-break items -------------------------------------------------

    @Test
    fun `the kit gets the stored words with no passphrase, and they are the effective seed (items 1, 3)`() {
        val restored = SeedPassphraseDerivation.restore(bip39, "TREZOR")
        val kit = SeedValidation.kitSeed(restored.words, restored.seedType) as Seed.Electrum
        assertEquals(trezorWords, kit.mnemonic)
        assertEquals("", kit.passphrase)
        // A decrypted Polyseed goes to the kit as the 25 words of the plain Polyseed.
        val plain = SeedPassphraseDerivation.restore(en1Encrypted, "password")
        val polyKit = SeedValidation.kitSeed(plain.words, plain.seedType) as Seed.Electrum
        assertEquals(SeedValidation.polyseedLegacyWords(en1), polyKit.mnemonic)
        assertEquals("", polyKit.passphrase)
        // A passphrase wallet is never stored as BIP39: moneroSeed's Seed.Bip39(words, "") never sees it.
        assertNotEquals(SeedType.BIP39_24, restored.seedType)
        assertNotEquals(SeedType.BIP39_24, SeedPassphraseDerivation.create(bip39, "TREZOR").walletType)
    }

    @Test
    fun `an encrypted Polyseed with no passphrase is still refused (item 4)`() {
        try {
            SeedValidation.kitSeed(en1Encrypted, SeedType.POLYSEED_16)
            fail("kitSeed accepted an encrypted Polyseed")
        } catch (_: InvalidSeedException) {
        }
    }

    @Test
    fun `cache ids hash the effective words, and old ids do not change (item 5)`() {
        // Pinned: the ids of wallets added before passphrases.
        assertEquals("915f0d6b69458d2ab31fda97b70c8769", WalletCacheIds.derivedWalletId(en1, 0))
        assertEquals("69be79ef3c28f55d7cb84db2dd3c18df", WalletCacheIds.derivedWalletId(bip39, 0))

        val ids = listOf("TREZOR", "trezor", "TREZOR ", "ü").map {
            WalletCacheIds.derivedWalletId(SeedPassphraseDerivation.restore(bip39, it).words, 0)
        } + WalletCacheIds.derivedWalletId(bip39, 0)
        assertEquals(ids.size, ids.toSet().size)
        // The encrypted Polyseed with its passphrase IS the plain Polyseed: the same id.
        assertEquals(
            WalletCacheIds.derivedWalletId(en1, 0),
            WalletCacheIds.derivedWalletId(SeedPassphraseDerivation.restore(en1Encrypted, "password").words, 0)
        )
        val wrong = SeedPassphraseDerivation.restore(en1Encrypted, "Password").words
        assertNotEquals(WalletCacheIds.derivedWalletId(en1, 0), WalletCacheIds.derivedWalletId(wrong, 0))
    }

    @Test
    fun `heal and Reset Sync rebuild from the stored effective seed (item 6)`() {
        val restored = SeedPassphraseDerivation.restore(bip39, "TREZOR")
        val secrets = WalletSecrets(FakeSharedPreferences())
        val info = WalletInfo(
            id = "w1", name = "W", derivedWalletId = WalletCacheIds.derivedWalletId(restored.words, 0), hasPassphrase = true
        )
        secrets.saveSeed(info.id, restored.words, restored.seedType, restored.displayWords to restored.displayType)
        // Every heal path reads loadSeed: the effective words.
        val stored = checkNotNull(secrets.loadSeed(info.id))
        assertEquals(restored.words, stored.first)
        assertEquals(SeedType.ELECTRUM_25, stored.second)
        val rebuilt = WalletRecovery.rebuild(info, stored.first, emptySet()) { false }
        assertEquals(WalletCacheIds.derivedWalletId(restored.words, 1), rebuilt.derivedWalletId)
        assertTrue(rebuilt.hasPassphrase)

        // With the effective seed gone, nothing opens or rebuilds from the display words.
        val prefs = FakeSharedPreferences()
        val lost = WalletSecrets(prefs)
        lost.saveSeed("w2", restored.words, restored.seedType, restored.displayWords to restored.displayType)
        prefs.edit().remove("wallet.w2.seed_words").apply()
        assertNull(lost.loadSeed("w2"))
        assertFalse(lost.hasSeed("w2"))
        assertNull(lost.backupSeed("w2", hasPassphrase = true))
    }

    @Test
    fun `the duplicate check compares effective words (item 8)`() {
        val restored = SeedPassphraseDerivation.restore(bip39, "TREZOR")
        val stored = mapOf("pass" to restored.words)
        val row = WalletInfo(id = "pass", name = "Pass", derivedWalletId = WalletCacheIds.derivedWalletId(restored.words, 0), hasPassphrase = true)
        fun duplicate(words: List<String>) = WalletCacheIds.findWalletWithSeed(words, listOf(row)) { stored[it] }

        // The same words and passphrase again: refused.
        assertEquals(row, duplicate(SeedPassphraseDerivation.restore(bip39, "TREZOR").words))
        // The effective words typed as a plain seed open the same wallet: refused.
        assertEquals(row, duplicate(trezorWords))
        // The words without the passphrase, or with another one: other wallets.
        assertNull(duplicate(bip39))
        assertNull(duplicate(SeedPassphraseDerivation.restore(bip39, "trezor").words))

        // Polyseed: the encrypted words with the passphrase are the plain Polyseed's wallet.
        val plainRow = WalletInfo(id = "plain", name = "Plain", derivedWalletId = WalletCacheIds.derivedWalletId(en1, 0))
        val plainStored = mapOf("plain" to en1)
        assertEquals(
            plainRow,
            WalletCacheIds.findWalletWithSeed(SeedPassphraseDerivation.restore(en1Encrypted, "password").words, listOf(plainRow)) { plainStored[it] }
        )
    }

    @Test
    fun `storage keeps both slots and the flag, never the passphrase (item 10)`() {
        val passphrase = "Correct Horse ü 42"
        val restored = SeedPassphraseDerivation.restore(bip39, passphrase)
        val prefs = FakeSharedPreferences()
        val secrets = WalletSecrets(prefs)
        secrets.saveSeed("w", restored.words, restored.seedType, restored.displayWords to restored.displayType)
        assertEquals(restored.words to SeedType.ELECTRUM_25, secrets.loadSeed("w"))
        assertEquals(bip39 to SeedType.BIP39_24, secrets.loadDisplaySeed("w"))

        val info = WalletInfo(id = "w", name = "W", hasPassphrase = true)
        val json = WalletStore.encodeWallets(listOf(info))
        assertTrue(json.contains("\"hasPassphrase\":true"))
        assertTrue(WalletStore.decodeWallets(json).single().hasPassphrase)
        // Rows from builds before the flag decode as no passphrase.
        assertFalse(WalletStore.decodeWallets("""[{"id":"old","name":"Old"}]""").single().hasPassphrase)

        // The passphrase is in no stored value, in no form.
        val values = prefs.all.values.map { it.toString() } + json
        for (form in listOf(passphrase, passphrase.lowercase(Locale.ROOT), passphrase.replace(" ", ""))) {
            assertTrue("the passphrase was stored", values.none { it.contains(form) })
        }
        assertTrue(prefs.all.keys.none { it.contains("passphrase") })
    }

    @Test
    fun `Backup Seed shows the written-down words for a passphrase wallet (items 2, 10)`() {
        val restored = SeedPassphraseDerivation.restore(bip39, "TREZOR")
        val secrets = WalletSecrets(FakeSharedPreferences())
        secrets.saveSeed("w", restored.words, restored.seedType, restored.displayWords to restored.displayType)

        val shown = checkNotNull(secrets.backupSeed("w", hasPassphrase = true))
        assertEquals(bip39, shown.words)
        assertEquals(SeedType.BIP39_24, shown.type)
        // The line "This wallet also needs its passphrase." and no other forms (getElectrumSeedPhrase is null).
        assertTrue(shown.needsPassphrase)

        // A wallet without the flag, or a lost display slot: the stored seed, which opens the wallet as it is.
        val plain = checkNotNull(secrets.backupSeed("w", hasPassphrase = false))
        assertEquals(restored.words, plain.words)
        assertFalse(plain.needsPassphrase)
        secrets.saveSeed("w", restored.words, restored.seedType)
        assertNull(secrets.loadDisplaySeed("w"))
        val fallback = checkNotNull(secrets.backupSeed("w", hasPassphrase = true))
        assertEquals(restored.words, fallback.words)
        assertEquals(SeedType.ELECTRUM_25, fallback.type)
        assertFalse(fallback.needsPassphrase)

        // A normal wallet is unchanged.
        secrets.saveSeed("n", bip39, SeedType.BIP39_24)
        val normal = checkNotNull(secrets.backupSeed("n", hasPassphrase = false))
        assertEquals(bip39, normal.words)
        assertEquals(SeedType.BIP39_24, normal.type)
        assertFalse(normal.needsPassphrase)
    }

    @Test
    fun `deleting a wallet removes the display slot too`() {
        val prefs = FakeSharedPreferences()
        val secrets = WalletSecrets(prefs)
        secrets.saveSeed("w", trezorWords, SeedType.ELECTRUM_25, bip39 to SeedType.BIP39_24)
        secrets.savePinHash("w", "hash")
        secrets.deleteWalletSecrets("w")
        assertTrue(prefs.all.keys.none { it.startsWith("wallet.w.") })
    }

    /**
     * H7: Remove All knows the ids of the rows that decode. A row that does
     * not decode (a newer build's row, or damage) has no id here, and its
     * seed stayed in the store. Remove All now removes every wallet's keys
     * and the legacy single-wallet keys (R-C6), and nothing else of the store.
     */
    @Test
    fun `Remove All removes the seed of a wallet whose row is not known (H7)`() {
        val prefs = FakeSharedPreferences()
        val secrets = WalletSecrets(prefs)
        secrets.saveSeed("known", bip39, SeedType.BIP39_24)
        secrets.savePinHash("known", "hash")
        secrets.saveSeed("unknown", trezorWords, SeedType.ELECTRUM_25, bip39 to SeedType.BIP39_24)
        secrets.savePinHash("unknown", "hash")
        // The other values of the same store: not a wallet's secrets.
        val others = mapOf(
            "node.node.example.com:18089.username" to "user",
            "contacts.v1" to "[]",
            "paymentlinks.sent.v1" to "[]",
            "wallet_store.cached_addresses_checked" to "1"
        )
        prefs.edit().apply { others.forEach { (key, value) -> putString(key, value) } }.putInt("pin_fail_count", 2).apply()
        // R-C6: the legacy single-wallet keys of an incomplete set that the migration kept (no seed type here).
        val legacy = mapOf(
            WalletSecrets.LEGACY_SEED_WORDS to "legacy words",
            WalletSecrets.LEGACY_PIN_HASH to "legacy hash"
        )
        prefs.edit().apply { legacy.forEach { (key, value) -> putString(key, value) } }.apply()

        // Remove All, as the app runs it: the rows it knows, then the sweep.
        secrets.deleteWalletSecrets("known")
        assertNotEquals("The old code left this seed", null, secrets.loadSeed("unknown"))
        secrets.deleteAllWalletSecrets()

        assertNull(secrets.loadSeed("unknown"))
        assertNull(secrets.loadDisplaySeed("unknown"))
        assertNull(secrets.pinHash("unknown"))
        assertFalse(secrets.hasSeed("known"))
        assertNull(prefs.getString(WalletSecrets.LEGACY_SEED_WORDS, null))
        assertNull(prefs.getString(WalletSecrets.LEGACY_SEED_TYPE, null))
        assertNull(prefs.getString(WalletSecrets.LEGACY_PIN_HASH, null))
        assertEquals(others.keys + "pin_fail_count", prefs.all.keys)
        others.forEach { (key, value) -> assertEquals(value, prefs.getString(key, null)) }
        assertEquals(2, prefs.getInt("pin_fail_count", 0))
    }
}
