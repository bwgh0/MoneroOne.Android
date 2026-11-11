package one.monero.moneroone.ui.components

import one.monero.moneroone.core.locale.tr
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import one.monero.moneroone.core.wallet.WalletViewModel
import one.monero.moneroone.ui.theme.ErrorRed

/** The lockout line of every PIN re-authentication gate (seconds rounded up). */
fun pinLockoutMessage(lockedForMs: Long): String =
    tr("Too many attempts. Try again in %ss", (lockedForMs + 999) / 1000)

/**
 * Re-authentication gate for irreversible actions (currently: broadcasting a
 * transaction). Prefers a strong biometric when the user has enabled it, and
 * always offers the wallet PIN as the fallback.
 *
 * The unlock rate limiter is deliberately shared: [WalletViewModel.verifyPin]
 * enforces lockout, so repeated wrong PINs here back off exactly as they do on
 * the unlock screen.
 */
@Composable
fun AuthGateDialog(
    walletViewModel: WalletViewModel,
    title: String,
    subtitle: String,
    onAuthenticated: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var biometricAttempted by remember { mutableStateOf(false) }

    // Bound to the unlock key (BiometricUnlock): a fingerprint or face added since biometrics were turned on
    // gets the PIN field only, and biometrics turn off.
    var biometricAvailable by remember { mutableStateOf(boundBiometricOffered(context, walletViewModel.biometrics)) }

    fun promptBiometric() {
        val shown = showBoundBiometricPrompt(
            context,
            walletViewModel.biometrics,
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButtonText(tr("Use PIN"))
                // Must match the class of the unlock key: strong biometrics only.
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build()
        ) { onAuthenticated() }
        // Errors and failures in the prompt fall through to the PIN field: the user must still be able to
        // send if the sensor fails.
        if (!shown) biometricAvailable = false
    }

    LaunchedEffect(Unit) {
        if (biometricAvailable && !biometricAttempted) {
            biometricAttempted = true
            promptBiometric()
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(securePolicy = SecureScreens.dialogPolicy),
        title = { Text(title) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(20.dp))
                PinEntryField(
                    value = pin,
                    onValueChange = { pin = it; error = null },
                    isError = error != null,
                    onComplete = { entered ->
                        scope.launch {
                            if (walletViewModel.verifyPinForAction(entered)) {
                                onAuthenticated()
                            } else {
                                val lockedFor = walletViewModel.getRemainingLockoutMs()
                                error = if (lockedFor > 0) {
                                    pinLockoutMessage(lockedFor)
                                } else {
                                    tr("Incorrect PIN")
                                }
                                pin = ""
                            }
                        }
                    }
                )
                error?.let {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorRed,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            if (biometricAvailable) {
                TextButton(onClick = { promptBiometric() }) { Text(tr("Use biometrics")) }
            }
        },
        dismissButton = {
            DismissTextButton(onClick = onCancel) { Text(tr("Cancel")) }
        }
    )
}
