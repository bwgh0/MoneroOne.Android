package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.SeedPassphrase
import one.monero.moneroone.core.wallet.seed.LegacyMnemonic
import one.monero.moneroone.core.wallet.seed.Polyseed
import one.monero.moneroone.core.wallet.seed.SeedFormat
import one.monero.moneroone.core.wallet.seed.SeedPhraseValidator
import one.monero.moneroone.core.wallet.seed.SeedPhraseValidator.Verdict
import one.monero.moneroone.core.wallet.seed.SeedWordLists
import java.util.Locale

/**
 * Seed passphrases (port of iOS SeedPassphraseDerivation): the same words
 * with a passphrase open a different wallet. Each derivation is the one the
 * reference wallets use, so a seed and passphrase from another wallet open
 * the same funds here:
 *
 * - 25 words: the wallet2 seed offset (monero-wallet-cli, Feather). The
 *   wallet's own seed is the offset key as 25 words in the seed's language.
 * - 16 words, encrypted (the Polyseed feature bit, Cake): the passphrase
 *   decrypts the words to a plain Polyseed, which keeps its birthday.
 * - 16 words, plain (Feather): the wallet2 offset on the Polyseed key, as
 *   25 English words. The typed Polyseed's birthday starts the scan.
 * - 24 words: the BIP39 passphrase (the PBKDF2 salt), then the usual BIP39
 *   path, as 25 English words.
 *
 * The app stores the wallet's own seed (it opens the wallet with no
 * passphrase and names its cache, so open, heal, Reset Sync, the duplicate
 * check and the address check run unchanged on it) and the words the user
 * wrote down. It never stores the passphrase. Every result is decoded again
 * before it is returned; a result that does not decode back to the same key
 * fails with [Failure.INVALID].
 *
 * Words come back in the form a restore without a passphrase stores
 * (validator list words, lowercased), so the effective words typed as a
 * plain seed are the same wallet and the same cache id.
 */
object SeedPassphraseDerivation {

    /** The longest passphrase, in UTF-8 bytes, as typed and in NFKD. One cap for every seed type. */
    const val BYTE_LIMIT = SeedPassphrase.BYTE_LIMIT

    enum class Failure {
        EMPTY,
        TOO_LONG,

        /** The words do not decode, or a derived seed does not decode back. */
        INVALID
    }

    class FailedException(val failure: Failure) : Exception("Seed passphrase: $failure")

    /** A restore with a passphrase. No toString: it holds seed words. */
    class Restored(
        /** The wallet's own seed: words that open the wallet with no passphrase. */
        val words: List<String>,
        val seedType: SeedType,
        /** The words the user typed, as a restore stores them (Backup Seed shows them). */
        val displayWords: List<String>,
        val displayType: SeedType,
        /**
         * The birthday of the plain Polyseed, for both 16-word cases (the
         * decrypted words, or the typed plain Polyseed whose 25-word seed
         * carries no birthday). The scan starts at [Polyseed.restoreHeight]
         * of it. Null for 25 and 24 words.
         */
        val polyseedBirthdayUnix: Long?
    )

    /** A new wallet with a passphrase. No toString: it holds seed words. */
    class Created(
        /** The words the user writes down. */
        val displayWords: List<String>,
        val displayType: SeedType,
        /** The wallet's own seed. */
        val walletWords: List<String>,
        val walletType: SeedType
    )

    /** True when [passphrase] is over [BYTE_LIMIT], as typed or in its NFKD form. */
    fun isTooLong(passphrase: String): Boolean = SeedPassphrase.isTooLong(passphrase)

    /**
     * [passphrase] without the characters that nobody can see or type again:
     * the control characters (Unicode category Cc: U+0000 to U+001F and
     * U+007F to U+009F, so line breaks and tabs) and the line and paragraph
     * separators U+2028 and U+2029. A paste can carry them. Spaces and every
     * other character stay; nothing is trimmed. The passphrase field passes
     * each entry through this (iOS withoutControlCharacters).
     */
    fun withoutControlCharacters(passphrase: String): String =
        passphrase.filterNot { it.isISOControl() || it == '\u2028' || it == '\u2029' }

    /**
     * The wallet that [words] with [passphrase] open. [words] are cells or
     * stored words the validator accepts (Valid, or Encrypted for an
     * encrypted Polyseed). Slow (cn_slow_hash or PBKDF2): call off Main.
     * Throws [FailedException].
     */
    fun restore(words: List<String>, passphrase: String): Restored {
        check(passphrase)
        val format = SeedFormat.forWordCount(words.size) ?: fail()
        return when (val verdict = SeedPhraseValidator.validate(format, words)) {
            is Verdict.Valid -> when (format) {
                SeedFormat.LEGACY -> Restored(
                    words = legacyOffset(verdict.restoreWords, passphrase),
                    seedType = SeedType.ELECTRUM_25,
                    displayWords = stored(verdict.restoreWords),
                    displayType = SeedType.ELECTRUM_25,
                    polyseedBirthdayUnix = null
                )
                SeedFormat.POLYSEED -> Restored(
                    words = polyseedOffset(verdict.restoreWords, passphrase),
                    seedType = SeedType.ELECTRUM_25,
                    displayWords = stored(verdict.restoreWords),
                    displayType = SeedType.POLYSEED_16,
                    polyseedBirthdayUnix = verdict.polyseedBirthdayUnix ?: fail()
                )
                SeedFormat.BIP39 -> {
                    val effective = SeedPassphrase.bip39LegacyWords(verdict.restoreWords, passphrase) ?: fail()
                    Restored(
                        words = englishKeyWords(effective),
                        seedType = SeedType.ELECTRUM_25,
                        displayWords = stored(verdict.restoreWords),
                        displayType = SeedType.BIP39_24,
                        polyseedBirthdayUnix = null
                    )
                }
            }
            is Verdict.Encrypted -> {
                val plain = polyseedCrypt(verdict.restoreWords, passphrase, encrypted = false)
                if (plain.polyseedBirthdayUnix != verdict.polyseedBirthdayUnix) fail()
                Restored(
                    words = plain.words,
                    seedType = SeedType.POLYSEED_16,
                    displayWords = stored(verdict.restoreWords),
                    displayType = SeedType.POLYSEED_16,
                    polyseedBirthdayUnix = plain.polyseedBirthdayUnix
                )
            }
            else -> fail()
        }
    }

    /**
     * A new wallet with a passphrase, from freshly made [words] (16 or 24).
     * 16 words: the user writes down the encrypted Polyseed and the wallet is
     * the plain one. 24 words: the user writes down the BIP39 words and the
     * wallet is their passphrase seed. Throws [FailedException].
     */
    fun create(words: List<String>, passphrase: String): Created {
        check(passphrase)
        // The last guard behind the field. Only here: a restore must take
        // each passphrase that another wallet could have made.
        if (passphrase != withoutControlCharacters(passphrase)) fail()
        return when (words.size) {
            SeedFormat.POLYSEED.wordCount -> {
                val plain = SeedPhraseValidator.validate(SeedFormat.POLYSEED, words) as? Verdict.Valid ?: fail()
                val display = polyseedCrypt(plain.restoreWords, passphrase, encrypted = true).words
                val wallet = stored(plain.restoreWords)
                // The written words must open this wallet again.
                val again = restore(display, passphrase)
                if (again.words != wallet || again.seedType != SeedType.POLYSEED_16) fail()
                Created(display, SeedType.POLYSEED_16, wallet, SeedType.POLYSEED_16)
            }
            SeedFormat.BIP39.wordCount -> {
                val restored = restore(words, passphrase)
                if (restored.displayType != SeedType.BIP39_24) fail()
                Created(restored.displayWords, SeedType.BIP39_24, restored.words, restored.seedType)
            }
            else -> fail()
        }
    }

    // --- Private --------------------------------------------------------------

    private fun fail(failure: Failure = Failure.INVALID): Nothing = throw FailedException(failure)

    private fun check(passphrase: String) {
        if (passphrase.isEmpty()) fail(Failure.EMPTY)
        if (isTooLong(passphrase)) fail(Failure.TOO_LONG)
    }

    /** Validator restore words in the form restoreNormalized stores (Locale.ROOT: Turkish has a dotless "ı"). */
    private fun stored(words: List<String>): List<String> = words.map { it.lowercase(Locale.ROOT) }

    private class Plain(val words: List<String>, val polyseedBirthdayUnix: Long)

    /**
     * polyseed_crypt on list words, then the result's own words. [encrypted]:
     * the result must carry the encrypted bit (true) or not (false).
     */
    private fun polyseedCrypt(words: List<String>, passphrase: String, encrypted: Boolean): Plain {
        val decoded = Polyseed.decode(words.joinToString(" "))
        val data = decoded.data
        val language = decoded.language
        if (decoded.status != Polyseed.Status.OK || data == null || language == null) {
            data?.wipe()
            fail()
        }
        val result = try {
            Polyseed.crypt(data, passphrase)
        } finally {
            data.wipe()
        }
        val phrase = try {
            Polyseed.encode(result, language)
        } finally {
            result.wipe()
        }
        val tokens = phrase.split(language.spec.separator).filter { it.isNotEmpty() }
        return when (val verdict = SeedPhraseValidator.validate(SeedFormat.POLYSEED, tokens)) {
            is Verdict.Encrypted -> if (encrypted) Plain(stored(verdict.restoreWords), verdict.polyseedBirthdayUnix) else fail()
            is Verdict.Valid -> if (!encrypted) Plain(stored(verdict.restoreWords), verdict.polyseedBirthdayUnix ?: fail()) else fail()
            else -> fail()
        }
    }

    /** The wallet2 offset on a legacy seed's key, as 25 words of the seed's own list. */
    private fun legacyOffset(words: List<String>, passphrase: String): List<String> {
        val decoded = LegacyMnemonic.decode(words)
        val language = decoded.language
        val key = decoded.key
        decoded.indices?.fill(0)
        try {
            if (decoded.problem != null || language == null || key == null) fail()
            return offsetWords(key, passphrase, language)
        } finally {
            key?.fill(0)
        }
    }

    /**
     * Feather: the wallet2 offset on the Polyseed key (polyseed_keygen, not
     * reduced: account_base::create_from_polyseed with a passphrase), as 25
     * English words.
     */
    private fun polyseedOffset(words: List<String>, passphrase: String): List<String> {
        val decoded = Polyseed.decode(words.joinToString(" "))
        val data = decoded.data
        if (decoded.status != Polyseed.Status.OK || data == null || data.isEncrypted) {
            data?.wipe()
            fail()
        }
        val key = try {
            Polyseed.keygen(data)
        } finally {
            data.wipe()
        }
        try {
            return offsetWords(key, passphrase, SeedWordLists.englishLegacy)
        } finally {
            key.fill(0)
        }
    }

    private fun offsetWords(key: ByteArray, passphrase: String, language: LegacyMnemonic.Language): List<String> {
        val offset = SeedPassphrase.seedOffset(key, passphrase) ?: fail()
        try {
            return keyWords(offset, language)
        } finally {
            offset.fill(0)
        }
    }

    /**
     * A reduced 32-byte key as 25 words of [language], checked to decode back
     * to the same key in the same list, in the stored form.
     */
    private fun keyWords(key: ByteArray, language: LegacyMnemonic.Language): List<String> {
        if (key.size != 32) fail()
        return checkedLegacyWords(LegacyMnemonic.bytesToWords(key, language), language, key)
    }

    /** The kit's 25 English words for a BIP39 passphrase seed, checked the same way. */
    private fun englishKeyWords(words: List<String>): List<String> {
        val decoded = LegacyMnemonic.decode(words)
        val key = decoded.key
        decoded.indices?.fill(0)
        try {
            if (decoded.problem != null || key == null || decoded.language !== SeedWordLists.englishLegacy) fail()
            return checkedLegacyWords(words, SeedWordLists.englishLegacy, key)
        } finally {
            key?.fill(0)
        }
    }

    private fun checkedLegacyWords(words: List<String>, language: LegacyMnemonic.Language, key: ByteArray): List<String> {
        val verdict = SeedPhraseValidator.validate(SeedFormat.LEGACY, words) as? Verdict.Valid ?: fail()
        val result = stored(verdict.restoreWords)
        val check = LegacyMnemonic.decode(result)
        check.indices?.fill(0)
        val same = check.problem == null && check.language === language && key.contentEquals(check.key)
        check.key?.fill(0)
        if (!same) fail()
        return result
    }
}
