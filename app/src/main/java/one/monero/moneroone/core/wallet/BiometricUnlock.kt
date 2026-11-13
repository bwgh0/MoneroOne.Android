package one.monero.moneroone.core.wallet

import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import timber.log.Timber
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Biometric unlock and send approval (android-findings H1). A fingerprint or face counts only when it
 * unlocks a Keystore key that Android made for the biometrics enrolled at that time: the prompt carries a
 * cipher of that key (BiometricPrompt.CryptoObject), and a success is real only when the cipher then works.
 *
 * A newly enrolled finger or face on the phone kills the key for good
 * (setInvalidatedByBiometricEnrollment). Biometrics then turn off and the app asks for the PIN; the user
 * turns them on again in Settings, with the PIN. A thief who knows the phone's screen lock and enrolls a
 * finger gets the PIN pad.
 *
 * Upgrade from 1.1.0 (the switch on, no key yet): the first prompt after the update makes the key for the
 * biometrics enrolled then, one time ([cipherAfterUpgrade]; audit 2, UB2). A 1.1.0 user who opens the app and
 * sends by biometric, and no longer knows the PIN, would otherwise be locked out by the update. After that
 * one time, only a right PIN makes a key ([pinVerified], [enable]).
 */
class BiometricUnlock(private val prefs: SharedPreferences, private val keys: BiometricKeys) {

    /** The user's switch (Settings > Security > Biometrics, or onboarding). */
    val isEnabled: Boolean get() = prefs.getBoolean(ENABLED_KEY, false)

    /**
     * The cipher for the next biometric prompt, or null when the prompt must not show (the PIN only).
     * [deviceReady]: the phone has a strong biometric enrolled (BiometricManager). A key that a new
     * enrollment killed turns biometrics off here.
     */
    fun promptCipher(deviceReady: Boolean): Cipher? {
        if (!isEnabled || !deviceReady) return null
        return when (val key = keys.cipher()) {
            is BiometricKeys.KeyCipher.Ready -> key.cipher
            BiometricKeys.KeyCipher.Invalidated -> {
                Timber.w("Biometrics: the enrollment changed; turned off until Settings turns them on again")
                disable()
                null
            }
            // 1.1.0 had no key: the first prompt after the update makes it, one time. Else the PIN pad.
            BiometricKeys.KeyCipher.Missing -> cipherAfterUpgrade()
        }
    }

    /**
     * The one-time step after the update from 1.1.0, which left the switch on with no key: make the key for
     * the biometrics enrolled now. This trusts the enrolled biometrics once more, as 1.1.0 did at every
     * unlock. The flag is saved first, with commit(): the step can never run a second time, so a key that is
     * missing later (and a finger that a thief enrolls later) gets the PIN pad. A switch that this version
     * turns on carries the flag ([enable]), so a fresh install never comes here.
     */
    private fun cipherAfterUpgrade(): Cipher? {
        if (prefs.getBoolean(KEY_UPGRADE_DONE_KEY, false)) return null
        if (!prefs.edit().putBoolean(KEY_UPGRADE_DONE_KEY, true).commit()) return null
        Timber.d("Biometrics: making the Keystore entry for the enrolled biometrics (upgrade from 1.1.0)")
        if (!keys.create()) {
            Timber.w("Biometrics: no Keystore entry made at the upgrade")
            return null
        }
        return (keys.cipher() as? BiometricKeys.KeyCipher.Ready)?.cipher
    }

    /**
     * The prompt said yes: true only when its cipher, now unlocked by that biometric, works. A callback that
     * fires without a real authentication (a hook, a bug) has a cipher the Keystore refuses.
     */
    fun confirms(cipher: Cipher?): Boolean {
        if (cipher == null || !isEnabled) return false
        return try {
            cipher.doFinal(CHALLENGE)
            true
        } catch (e: Exception) {
            Timber.w(e, "Biometrics: the prompt's cipher failed")
            false
        }
    }

    /** Turn biometrics on. Call only after the PIN was checked. False when the key could not be made. */
    fun enable(): Boolean {
        if (!keys.create()) {
            Timber.w("Biometrics: no Keystore entry made, biometrics stay off")
            disable()
            return false
        }
        // The flag goes in with the switch: a switch turned on here never takes the upgrade step.
        prefs.edit().putBoolean(ENABLED_KEY, true).putBoolean(KEY_UPGRADE_DONE_KEY, true).apply()
        return true
    }

    /** Turn biometrics off: the switch and the key. */
    fun disable() {
        prefs.edit().putBoolean(ENABLED_KEY, false).apply()
        keys.delete()
    }

    /**
     * The right PIN was entered (unlock or an in-app PIN check). Biometrics on with no key (an upgrade from
     * 1.1.0 on a phone that could not take the upgrade step) get their key now, for the biometrics enrolled
     * now. From here on the PIN makes the key, so the upgrade step is over, also when no key could be made.
     * No key means no prompt, so the switch then goes off with it (audit 2, UA4): Settings turns it on again.
     */
    fun pinVerified() {
        if (isEnabled && keys.cipher() == BiometricKeys.KeyCipher.Missing) {
            prefs.edit().putBoolean(KEY_UPGRADE_DONE_KEY, true).commit()
            Timber.d("Biometrics: making the Keystore entry after the unlock (upgrade)")
            if (!keys.create()) {
                Timber.w("Biometrics: no Keystore entry made after the unlock; biometrics turned off")
                disable()
            }
        }
    }

    companion object {
        const val ENABLED_KEY = "biometrics_enabled"

        /** Set once the step after the update from 1.1.0 ran, or can never be needed ([cipherAfterUpgrade]). */
        const val KEY_UPGRADE_DONE_KEY = "biometric_key_upgrade_done"
        private val CHALLENGE = "monero-one-biometric-unlock".toByteArray()
    }
}

/** The Keystore key behind [BiometricUnlock]; a fake in unit tests. */
interface BiometricKeys {
    sealed interface KeyCipher {
        /** A cipher of the key, ready for the prompt. */
        class Ready(val cipher: Cipher) : KeyCipher

        /** A new enrollment (or the removal of every biometric) killed the key. */
        object Invalidated : KeyCipher

        /** No key (never made, or 1.1.0). */
        object Missing : KeyCipher
    }

    fun cipher(): KeyCipher

    /** Makes the key again (an old one goes). False when the Keystore refuses (no biometric enrolled). */
    fun create(): Boolean

    fun delete()
}

/** AES-GCM key in the AndroidKeyStore, usable only right after a strong biometric, dead after a new one. */
object KeystoreBiometricKeys : BiometricKeys {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "monero_one.biometric_unlock.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    override fun cipher(): BiometricKeys.KeyCipher {
        return try {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return BiometricKeys.KeyCipher.Missing
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            BiometricKeys.KeyCipher.Ready(cipher)
        } catch (e: KeyPermanentlyInvalidatedException) {
            BiometricKeys.KeyCipher.Invalidated
        } catch (e: Exception) {
            // A Keystore that cannot load the key cannot vouch for a biometric: treat it as dead.
            Timber.w(e, "Biometrics: the Keystore entry could not be read")
            BiometricKeys.KeyCipher.Invalidated
        }
    }

    override fun create(): Boolean {
        return try {
            delete()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setUserAuthenticationRequired(true)
                    .setInvalidatedByBiometricEnrollment(true)
                    .apply {
                        // Every use needs a strong biometric (no time window, no screen-lock credential).
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                        } else {
                            @Suppress("DEPRECATION")
                            setUserAuthenticationValidityDurationSeconds(-1)
                        }
                    }
                    .build()
            )
            generator.generateKey()
            true
        } catch (e: Exception) {
            Timber.w(e, "Biometrics: Keystore generation failed")
            false
        }
    }

    override fun delete() {
        try {
            keyStore().deleteEntry(ALIAS)
        } catch (e: Exception) {
            Timber.w(e, "Biometrics: Keystore delete failed")
        }
    }
}
