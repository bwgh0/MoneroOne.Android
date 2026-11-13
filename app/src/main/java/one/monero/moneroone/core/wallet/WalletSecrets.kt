package one.monero.moneroone.core.wallet

import android.content.SharedPreferences

/**
 * Per-wallet secrets in EncryptedSharedPreferences ("secure_wallet_data"),
 * scoped under `wallet.<id>.` prefixes. Mirrors iOS per-wallet keychain
 * accounts (`one.monero.MoneroOne.wallet.<UUID>`).
 *
 * The PIN is one app-wide PIN UX-wise, but its hash is stored per wallet
 * (iOS parity); PIN change rewrites every wallet's entry in one write
 * ([savePinHashes], see WalletViewModel.changePin). PIN rate-limit counters
 * stay GLOBAL — lockout is app-wide.
 */
class WalletSecrets(private val prefs: SharedPreferences) {

    private fun seedKey(id: String) = "wallet.$id.seed_words"
    private fun seedTypeKey(id: String) = "wallet.$id.seed_type"
    private fun pinHashKey(id: String) = "wallet.$id.pin_hash"
    private fun displaySeedKey(id: String) = "wallet.$id.display_seed_words"
    private fun displaySeedTypeKey(id: String) = "wallet.$id.display_seed_type"

    /**
     * [words] open the wallet (for a wallet with a passphrase, the seed
     * SeedPassphraseDerivation gives). [display]: for a wallet with a
     * passphrase, the words the user wrote down and their type (iOS
     * `displaySeed`). One edit, so the two slots never disagree; a save with
     * no [display] removes an old one. The passphrase is never stored.
     */
    fun saveSeed(id: String, words: List<String>, type: SeedType, display: Pair<List<String>, SeedType>? = null) {
        val edit = prefs.edit()
            .putString(seedKey(id), words.joinToString(" "))
            .putString(seedTypeKey(id), type.name)
        if (display != null) {
            // Commit-guard exception, approved by the user 2026-11-11: the
            // written-down words of a passphrase wallet go in the same
            // encrypted store as the seed above, so Backup Seed shows the
            // words the user wrote. They open the wallet only with the
            // passphrase, and the passphrase is never stored.
            edit.putString(displaySeedKey(id), display.first.joinToString(" ")) // approved exception, see above
                .putString(displaySeedTypeKey(id), display.second.name) // approved exception, see above
        } else {
            edit.remove(displaySeedKey(id)).remove(displaySeedTypeKey(id))
        }
        edit.apply()
    }

    /** The words the user wrote down, for a wallet with a passphrase (see [saveSeed]), or null. */
    fun loadDisplaySeed(id: String): Pair<List<String>, SeedType>? {
        val words = prefs.getString(displaySeedKey(id), null) ?: return null
        val typeName = prefs.getString(displaySeedTypeKey(id), null) ?: return null
        val type = runCatching { SeedType.valueOf(typeName) }.getOrNull() ?: return null
        return words.split(" ") to type
    }

    fun loadSeed(id: String): Pair<List<String>, SeedType>? {
        val words = prefs.getString(seedKey(id), null) ?: return null
        val typeName = prefs.getString(seedTypeKey(id), null) ?: return null
        val type = runCatching { SeedType.valueOf(typeName) }.getOrNull() ?: return null
        return words.split(" ") to type
    }

    fun hasSeed(id: String): Boolean = prefs.getString(seedKey(id), null) != null

    /** What Backup Seed shows. [needsPassphrase]: the words open the wallet only with its passphrase. No toString: it holds seed words. */
    class BackupSeed(val words: List<String>, val type: SeedType, val needsPassphrase: Boolean)

    /**
     * What Backup Seed shows for wallet [id] (iOS BackupView): for a wallet
     * with a passphrase ([hasPassphrase]), the words the user wrote down.
     * Without that slot, the stored seed, which opens the same wallet with no
     * passphrase. Null when the wallet has no stored seed: the wallet cannot
     * open, and the display words alone are never served.
     */
    fun backupSeed(id: String, hasPassphrase: Boolean): BackupSeed? {
        val (words, type) = loadSeed(id) ?: return null
        if (hasPassphrase) {
            loadDisplaySeed(id)?.let { (display, displayType) -> return BackupSeed(display, displayType, needsPassphrase = true) }
        }
        return BackupSeed(words, type, needsPassphrase = false)
    }

    fun savePinHash(id: String, hash: String) {
        prefs.edit().putString(pinHashKey(id), hash).apply()
    }

    /**
     * Change PIN: one hash for every wallet in [ids], in one write that is on disk when this returns. A
     * process kill then leaves every wallet on the old PIN or every wallet on the new one (iOS IG4, IG5),
     * never some on each. False when the write failed: the old entries are put back, nothing changed.
     */
    fun savePinHashes(ids: Collection<String>, hash: String): Boolean {
        val before = ids.associateWith { pinHash(it) }
        val edit = prefs.edit()
        ids.forEach { edit.putString(pinHashKey(it), hash) }
        if (edit.commit()) return true
        // A commit that fails on disk still changes what this process reads.
        val undo = prefs.edit()
        before.forEach { (id, old) -> if (old != null) undo.putString(pinHashKey(id), old) else undo.remove(pinHashKey(id)) }
        undo.apply()
        return false
    }

    fun pinHash(id: String): String? = prefs.getString(pinHashKey(id), null)

    /** Wipe everything belonging to one wallet. */
    fun deleteWalletSecrets(id: String) {
        prefs.edit()
            .remove(seedKey(id))
            .remove(seedTypeKey(id))
            .remove(displaySeedKey(id))
            .remove(displaySeedTypeKey(id))
            .remove(pinHashKey(id))
            .apply()
    }

    /**
     * Remove All: the secrets of every wallet, also of a wallet whose row no
     * longer decodes (its id is not known, so [deleteWalletSecrets] cannot
     * name its keys), and the legacy single-wallet keys ([wipeLegacySecrets]):
     * the migration keeps an incomplete legacy set, which can hold a seed.
     * Only these keys go: the store's other values (node logins, contacts,
     * payment links, PIN counters) have their own wipes.
     */
    fun deleteAllWalletSecrets() {
        // First, in its own write: a store that cannot list its keys below must not keep them.
        wipeLegacySecrets()
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("wallet.") }.forEach { edit.remove(it) }
        edit.apply()
    }

    // --- Legacy single-wallet keys (pre-multiwallet), used by migration ------

    fun legacySeed(): Pair<List<String>, SeedType>? {
        val words = prefs.getString(LEGACY_SEED_WORDS, null) ?: return null
        val typeName = prefs.getString(LEGACY_SEED_TYPE, null) ?: return null
        val type = runCatching { SeedType.valueOf(typeName) }.getOrNull() ?: return null
        return words.split(" ") to type
    }

    /**
     * The single-wallet PIN hash. Builds up to 2858727 kept it in the plain
     * "monero_wallet" prefs; the audit-remediation build (54de740) relocated
     * it into this encrypted store under the same key. Migration checks both.
     */
    fun legacyPinHash(): String? = prefs.getString(LEGACY_PIN_HASH, null)

    /** Wipe every legacy single-wallet secret (seed, seed type, PIN hash). */
    fun wipeLegacySecrets() {
        prefs.edit()
            .remove(LEGACY_SEED_WORDS)
            .remove(LEGACY_SEED_TYPE)
            .remove(LEGACY_PIN_HASH)
            .apply()
    }

    companion object {
        const val LEGACY_SEED_WORDS = "seed_words"
        const val LEGACY_SEED_TYPE = "seed_type"
        const val LEGACY_PIN_HASH = "pin_hash"
    }
}
