package one.monero.moneroone.core.wallet

import java.security.MessageDigest

/**
 * Seed-derived wallet cache ids + orphan-sweep decision logic.
 *
 * THE single place cache ids are derived. Both the code that persists
 * `WalletInfo.derivedWalletId` and the code that opens/creates the kit MUST
 * go through [derivedWalletId] — persisting an id the kit did not derive (or
 * vice versa) makes the launch sweep delete a live cache, destroying wallet2
 * per-transaction keys permanently (iOS 6f1053f).
 *
 * Formula mirrors iOS `MoneroWallet.walletCacheId`:
 *   stableWalletId(seedPhrase + resetSuffix)   // mainnet contributes no suffix
 * where resetSuffix = decimal syncResetCount when > 0, else absent (never "0").
 */
object WalletCacheIds {

    /** First 16 bytes of SHA-256 as lowercase hex (32 chars). */
    fun stableWalletId(identifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(identifier.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    /**
     * Cache id for a seed-based wallet. [seedWords] are the words as stored
     * (joined with single spaces).
     */
    fun derivedWalletId(seedWords: List<String>, syncResetCount: Int): String {
        val resetSuffix = if (syncResetCount > 0) syncResetCount.toString() else ""
        return stableWalletId(seedWords.joinToString(" ") + resetSuffix)
    }

    // --- Duplicate-seed detection --------------------------------------------

    /**
     * Find an existing wallet that holds the same seed. Comparison is by BASE
     * derivation (syncResetCount 0, no suffix) so it catches every row shape:
     *  - fresh rows: stored `derivedWalletId` IS the base id;
     *  - reset rows: stored id is `sha(seed+N)` — recompute base from the
     *    row's stored seed;
     *  - migrated rows: stored id is the legacy random UUID (not seed-derived
     *    at all) — recompute base from the row's stored seed.
     *  - rows saved with a prefix typo ("abbxy" for "abbey") before restores
     *    were canonicalized: wallet2 reads both as the same wallet, so with
     *    [matchPrefixTypos] the canonical forms are compared too. The row's
     *    own id stays as it is.
     *  - a 16-word Polyseed and the 25 legacy words of the same spend key
     *    (Backup Seed shows both) are one wallet: with [matchPrefixTypos]
     *    their legacy words are compared too.
     * Rows whose seed cannot be read and whose stored id doesn't match are
     * skipped (they cannot be proven duplicates).
     *
     * A caller that deletes data on a match (the migration wipes a duplicate
     * legacy wallet, and its cache is then swept) passes [matchPrefixTypos]
     * false: a typo form then becomes its own row, and its cache is kept.
     *
     * Comparing Polyseeds derives their keys (PBKDF2): call off Main.
     */
    fun findWalletWithSeed(
        seedWords: List<String>,
        wallets: List<WalletInfo>,
        matchPrefixTypos: Boolean = true,
        storedSeedOf: (walletId: String) -> List<String>?
    ): WalletInfo? {
        val base = derivedWalletId(seedWords, 0)
        val canonical = SeedValidation.canonicalElectrumWords(seedWords)
        val legacy by lazy { legacyWordsOf(seedWords) }
        return wallets.firstOrNull { row ->
            row.derivedWalletId == base ||
                storedSeedOf(row.id)?.let { stored ->
                    derivedWalletId(stored, 0) == base ||
                        (matchPrefixTypos && SeedValidation.canonicalElectrumWords(stored) == canonical) ||
                        (matchPrefixTypos && (seedWords.size == 16 || stored.size == 16) &&
                            legacy != null && legacyWordsOf(stored) == legacy)
                } == true
        }
    }

    /** The 25 legacy words wallet2 restores for a stored seed (a Polyseed's derived words), or null. */
    private fun legacyWordsOf(words: List<String>): List<String>? = when (words.size) {
        16 -> runCatching { SeedValidation.polyseedLegacyWords(words) }.getOrNull()
        25 -> SeedValidation.canonicalElectrumWords(words)
        else -> null
    }

    // --- Orphan-cache sweep -------------------------------------------------

    private val HEX_32 = Regex("^[0-9a-fA-F]{32}$")

    /** Legacy single-wallet cache names were java.util.UUID strings. */
    private val LEGACY_UUID = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )

    /** The kit's aside folder of a wallet whose keys file was empty: `<id>.empty-keys`, `<id>.empty-keys-2` and up. */
    private val EMPTY_KEYS_ASIDE = Regex("""\.empty-keys(-\d+)?$""")

    /** True when [name] has the shape of a wallet cache id we manage. */
    fun isCacheIdShaped(name: String): Boolean =
        HEX_32.matches(name) || LEGACY_UUID.matches(name)

    /**
     * Reduce a wallet-dir file name to its cache base name.
     * Wallet files are `<id>`, `<id>.keys`, `<id>.address.txt`, plus the
     * `<id>.unportable` marker wallet2 drops next to the cache on store(),
     * and the kit's `<id>.rekey-backup` folder (the copies of a wallet-file
     * password change that did not finish; `.partial` while it is copied)
     * and `<id>.empty-keys[-N]` folders (the files that a start set aside
     * when the keys file was empty).
     */
    fun cacheBaseName(fileName: String): String = fileName
        .replace(EMPTY_KEYS_ASIDE, "")
        .removeSuffix(".address.txt")
        .removeSuffix(".keys")
        .removeSuffix(".unportable")
        .removeSuffix(".rekey-backup.partial")
        .removeSuffix(".rekey-backup")

    /**
     * Decide which cache base names are orphans safe to delete.
     * Port of iOS `WalletManager.orphanedCacheDirNames`:
     *  - if ANY wallet's id is unresolved, sweep NOTHING (returns empty)
     *  - never delete a known id
     *  - only delete names matching an expected cache-id shape
     */
    fun orphanedCacheBaseNames(
        entries: Collection<String>,
        knownIds: Set<String>,
        allWalletIdsKnown: Boolean
    ): List<String> {
        if (!allWalletIdsKnown) return emptyList()
        return entries
            .map { cacheBaseName(it) }
            .distinct()
            .filter { name -> name !in knownIds && isCacheIdShaped(name) }
    }
}
