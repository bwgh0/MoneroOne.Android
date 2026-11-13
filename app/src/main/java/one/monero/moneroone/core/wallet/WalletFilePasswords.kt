package one.monero.moneroone.core.wallet

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.horizontalsystems.monerokit.MoneroKit
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The password of each wallet2 file. The `.keys` file holds the private spend key. Builds up to
 * 1.1.0 (21) encrypted it with the empty password, so anyone with the app's files could read the
 * spend key with no secret. Now each wallet file has its own password: 32 random bytes as hex,
 * encrypted with AES-256-GCM under a non-exportable Android Keystore key, in the prefs file
 * "wallet_file_passwords". The kit re-keys a file from an older build to it when the file opens.
 *
 * Fails closed. A Keystore failure throws [WalletFilePasswordException.Unreadable]: no entry is written
 * and the next open tries again. An entry that can never decrypt again (damaged, or its Keystore key is
 * gone) is set aside, never replaced: it moves to a "lost." name, and its file then has no password.
 * A key that the Keystore keeps and cannot use counts as gone after [UNUSABLE_AFTER] failed reads in a row
 * ([replaceUnusableKey]).
 * A wallet file with no entry gets a new password only when the file is new or still opens with the
 * empty password of older builds. Else the password is missing: [WalletFilePasswordException.Missing],
 * and the app rebuilds the wallet from its seed under a new cache id, keeping the old files. So a lost
 * key never locks a wallet (or its seed) for good.
 *
 * An entry goes only after its wallet files are gone ([delete]). Names: a wallet's cache id, or
 * [envelopeName] for a payment-link envelope.
 */
class WalletFilePasswords internal constructor(
    private val prefs: SharedPreferences,
    private val sealer: Sealer,
    private val random: SecureRandom = SecureRandom()
) {

    /** Encrypts the entries. The real one is [KeystoreSealer]. */
    interface Sealer {
        fun hasKey(): Boolean

        /** Makes the key. A key that is there is replaced: what it sealed never opens again. */
        fun createKey()
        fun seal(plain: ByteArray, aad: ByteArray): ByteArray
        fun open(sealed: ByteArray, aad: ByteArray): ByteArray
    }

    /**
     * The password of the wallet file [name]. [fileExists]: its `.keys` file is on disk.
     * [opensWithLegacyPassword] runs only for a file with no entry. Keystore and file reads: off Main.
     */
    @Synchronized
    fun passwordFor(name: String, fileExists: Boolean, opensWithLegacyPassword: () -> Boolean): String {
        setAsideIfKeyLost()
        prefs.getString(key(name), null)?.let { stored ->
            val password = try {
                read(name, stored)
            } catch (e: WalletFilePasswordException.Unreadable) {
                // The Keystore has the alias (see above) and did not open the entry with it.
                if (!replaceUnusableKey()) throw e
                return@let
            }
            if (password != null) {
                if (prefs.contains(FAILED_READS)) prefs.edit().remove(FAILED_READS).apply()
                return password
            }
            // Damaged for good: the file of this entry now has no password (or still opens with the
            // empty one of older builds).
            setAside(listOf(key(name)))
        }
        if (fileExists && !opensWithLegacyPassword()) throw WalletFilePasswordException.Missing()
        return create(name)
    }

    /** The kit wallet [walletId] under the password name [name]. JNI, Keystore and file reads: off Main. */
    fun forKitWallet(context: Context, name: String, walletId: String): String =
        passwordFor(name, MoneroKit.keysFile(context, walletId).exists()) {
            MoneroKit.opensWithLegacyPassword(context, walletId)
        }

    fun has(name: String): Boolean = prefs.contains(key(name))

    /** Call only after the wallet files of [name] are gone: a file without its password never opens again. */
    @Synchronized
    fun delete(name: String) {
        prefs.edit().remove(key(name)).remove(LOST_PREFIX + key(name)).commit()
    }

    /**
     * The password in [stored], or null when the entry can never decrypt: not our format, a tag that
     * fails (damaged, or sealed under another name or key), a wrong length. A Keystore failure throws
     * [WalletFilePasswordException.Unreadable].
     */
    private fun read(name: String, stored: String): String? {
        if (!stored.startsWith(FORMAT)) return null
        val sealed = try {
            Base64.getDecoder().decode(stored.removePrefix(FORMAT))
        } catch (_: IllegalArgumentException) {
            return null
        }
        val plain = try {
            sealer.open(sealed, aad(name))
        } catch (_: AEADBadTagException) {
            return null
        } catch (_: IllegalArgumentException) {
            // Too short to hold an IV and a tag.
            return null
        } catch (e: Exception) {
            throw WalletFilePasswordException.Unreadable(e)
        }
        try {
            return if (plain.size == SECRET_BYTES) hex(plain) else null
        } finally {
            plain.fill(0)
        }
    }

    /**
     * The Keystore key is gone (the alias is not there; a Keystore that fails to answer throws instead):
     * no entry can decrypt again, and a new key may only be made once none is left. Set them all aside.
     */
    private fun setAsideIfKeyLost() {
        val keyPresent = try {
            sealer.hasKey()
        } catch (e: Exception) {
            throw WalletFilePasswordException.Unreadable(e)
        }
        if (keyPresent) return
        val lost = prefs.all.keys.filter { it.startsWith(PREFIX) }
        if (lost.isNotEmpty()) setAside(lost)
    }

    /**
     * A read failed in the Keystore while the alias is there. True when the key counts as gone (UA2):
     * [UNUSABLE_AFTER] reads in a row failed, and the key does not seal either. A new key then replaces it
     * and every entry is set aside, as for a lost key. The new key comes first: a Keystore that makes no key
     * now (the fault is not in this key) changes nothing, and an entry that stays reads as damaged later.
     */
    private fun replaceUnusableKey(): Boolean {
        val failed = prefs.getInt(FAILED_READS, 0) + 1
        prefs.edit().putInt(FAILED_READS, failed).apply()
        if (failed < UNUSABLE_AFTER) return false
        try {
            sealer.seal(ByteArray(1), aad(""))
            return false
        } catch (_: Exception) {
        }
        try {
            sealer.createKey()
        } catch (_: Exception) {
            return false
        }
        setAside(prefs.all.keys.filter { it.startsWith(PREFIX) })
        prefs.edit().remove(FAILED_READS).apply()
        return true
    }

    /** Moves the entries [keys] to a "lost." name in one commit. A name already set aside keeps its first entry. */
    private fun setAside(keys: List<String>) {
        val editor = prefs.edit()
        for (key in keys) {
            val stored = prefs.getString(key, null) ?: continue
            if (!prefs.contains(LOST_PREFIX + key)) editor.putString(LOST_PREFIX + key, stored)
            editor.remove(key)
        }
        if (!editor.commit()) {
            throw WalletFilePasswordException.Unreadable(IllegalStateException("an unreadable entry was not set aside"))
        }
    }

    private fun create(name: String): String {
        val secret = ByteArray(SECRET_BYTES).also { random.nextBytes(it) }
        try {
            val password = hex(secret)
            val sealed = try {
                if (!sealer.hasKey()) {
                    // A new key would leave the old entries unreadable for good: they need the old one.
                    check(prefs.all.keys.none { it.startsWith(PREFIX) }) { "the Keystore key is missing" }
                    sealer.createKey()
                }
                try {
                    sealer.seal(secret, aad(name))
                } catch (e: Exception) {
                    // The key is there and does not seal. No entry needs it: a new key loses nothing (UA2).
                    if (prefs.all.keys.any { it.startsWith(PREFIX) }) throw e
                    sealer.createKey()
                    sealer.seal(secret, aad(name))
                }
            } catch (e: Exception) {
                throw WalletFilePasswordException.Unreadable(e)
            }
            val entry = FORMAT + Base64.getEncoder().encodeToString(sealed)
            if (!prefs.edit().putString(key(name), entry).commit()) {
                throw WalletFilePasswordException.Unreadable(IllegalStateException("the entry was not saved"))
            }
            // Read it back: a password that cannot be read again must never encrypt a file.
            val readBack = runCatching { prefs.getString(key(name), null)?.let { read(name, it) } }.getOrNull()
            if (readBack != password) {
                // No file uses it yet (a new file has none, an older file keeps the empty password).
                prefs.edit().remove(key(name)).commit()
                throw WalletFilePasswordException.Unreadable(IllegalStateException("the entry did not read back"))
            }
            return password
        } finally {
            secret.fill(0)
        }
    }

    private fun key(name: String) = PREFIX + name

    // Binds each entry to its name: an entry copied to another name does not decrypt.
    private fun aad(name: String) = "$FORMAT$name".toByteArray(Charsets.UTF_8)

    companion object {
        private const val PREFS_NAME = "wallet_file_passwords"
        private const val PREFIX = "pw."
        private const val LOST_PREFIX = "lost."

        /** How many reads in a row failed in the Keystore with the alias there. */
        private const val FAILED_READS = "failed_reads"
        private const val UNUSABLE_AFTER = 3
        private const val FORMAT = "v1:"
        private const val SECRET_BYTES = 32

        fun envelopeName(linkId: String) = "envelope.$linkId"

        /** A random password that is never stored, for a wallet file that is deleted right after use. */
        fun throwaway(): String = ByteArray(SECRET_BYTES).let { bytes ->
            SecureRandom().nextBytes(bytes)
            hex(bytes).also { bytes.fill(0) }
        }

        private fun hex(bytes: ByteArray): String {
            val chars = "0123456789abcdef"
            val out = CharArray(bytes.size * 2)
            bytes.forEachIndexed { i, b ->
                out[i * 2] = chars[(b.toInt() shr 4) and 0xF]
                out[i * 2 + 1] = chars[b.toInt() and 0xF]
            }
            return String(out)
        }

        @Volatile
        private var instance: WalletFilePasswords? = null

        fun get(context: Context): WalletFilePasswords =
            instance ?: synchronized(this) {
                instance ?: WalletFilePasswords(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                    KeystoreSealer(KEY_ALIAS)
                ).also { instance = it }
            }

        private const val KEY_ALIAS = "one.monero.moneroone.wallet_file_passwords"
    }
}

/** The password of a wallet file cannot be used. Nothing was written. */
sealed class WalletFilePasswordException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause) {
    /** The `.keys` file exists, no password is stored for it, and the empty password does not open it. */
    class Missing : WalletFilePasswordException("The wallet file password is missing")

    /** The Keystore failed to answer, or a new password could not be stored. Nothing was written; try again later. */
    class Unreadable(cause: Throwable) : WalletFilePasswordException("The wallet file password cannot be read", cause)
}

/** AES-256-GCM under a non-exportable Android Keystore key, no user authentication (the kit opens wallets in the background). */
internal class KeystoreSealer(private val alias: String) : WalletFilePasswords.Sealer {

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    override fun hasKey(): Boolean = keyStore().containsAlias(alias)

    override fun createKey() {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generator.generateKey()
    }

    private fun key(): SecretKey = keyStore().getKey(alias, null) as? SecretKey
        ?: throw IllegalStateException("the Keystore key is missing")

    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        val body = cipher.doFinal(plain)
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "unexpected IV length" }
        return iv + body
    }

    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        require(sealed.size > IV_BYTES) { "entry too short" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(aad)
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
