package one.monero.moneroone.ui.components

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import one.monero.moneroone.core.wallet.BiometricUnlock

/** The phone has a strong biometric enrolled (the class the unlock key needs). */
fun strongBiometricReady(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
        BiometricManager.BIOMETRIC_SUCCESS

/** Biometrics can be offered now: on, the phone ready, and a live key (a dead key turns them off here). */
fun boundBiometricOffered(context: Context, biometrics: BiometricUnlock): Boolean =
    biometrics.promptCipher(strongBiometricReady(context)) != null

/**
 * Shows the strong-biometric prompt with the unlock key's cipher (BiometricUnlock). [onSuccess] runs only
 * when that cipher works after the prompt. False when no prompt showed: biometrics are off, the key is
 * missing (after the one-time upgrade step only the PIN makes it), or a new enrollment killed it
 * (biometrics are now off). The caller then offers the PIN only. Errors and failures in the prompt fall
 * back to the PIN.
 */
fun showBoundBiometricPrompt(
    context: Context,
    biometrics: BiometricUnlock,
    promptInfo: BiometricPrompt.PromptInfo,
    onSuccess: () -> Unit
): Boolean {
    val activity = context as? FragmentActivity ?: return false
    val cipher = biometrics.promptCipher(strongBiometricReady(context)) ?: return false
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(context),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (biometrics.confirms(result.cryptoObject?.cipher)) onSuccess()
            }
        }
    )
    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    return true
}
