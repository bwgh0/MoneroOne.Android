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
 * Upgrade from 1.1.0 (the switch on, no key yet): the PIN pad shows once, and the PIN that unlocks makes the
 * key ([pinVerified]). Biometrics then work as before. Nobody is locked out: the PIN always works.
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
            // 1.1.0 had no key: the PIN pad shows, and the PIN that unlocks makes it.
            BiometricKeys.KeyCipher.Missing -> null
        }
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
        prefs.edit().putBoolean(ENABLED_KEY, true).apply()
        return true
    }

    /** Turn biometrics off: the switch and the key. */
    fun disable() {
        prefs.edit().putBoolean(ENABLED_KEY, false).apply()
        keys.delete()
    }

    /**
     * The right PIN was entered (unlock or an in-app PIN check). Biometrics on with no key (an upgrade from
     * 1.1.0) get their key now, for the biometrics enrolled now.
     */
    fun pinVerified() {
        if (isEnabled && keys.cipher() == BiometricKeys.KeyCipher.Missing) {
            Timber.d("Biometrics: making the Keystore entry after the unlock (upgrade)")
            if (!keys.create()) Timber.w("Biometrics: no Keystore entry made after the unlock")
        }
    }

    companion object {
        const val ENABLED_KEY = "biometrics_enabled"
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
