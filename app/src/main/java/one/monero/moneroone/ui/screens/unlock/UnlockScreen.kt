package one.monero.moneroone.ui.screens.unlock

import one.monero.moneroone.ui.components.SecureScreen
import one.monero.moneroone.ui.components.boundBiometricOffered
import one.monero.moneroone.ui.components.showBoundBiometricPrompt
import one.monero.moneroone.core.locale.tr
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import one.monero.moneroone.R
import one.monero.moneroone.core.wallet.WalletViewModel
import one.monero.moneroone.ui.components.AnimatedMoneroLogo
import one.monero.moneroone.ui.components.DismissTextButton
import one.monero.moneroone.ui.components.GlassButton
import one.monero.moneroone.ui.components.KeypadKey
import one.monero.moneroone.ui.theme.ErrorRed
import one.monero.moneroone.ui.theme.MoneroOrange
import one.monero.moneroone.ui.theme.MoneroTheme

private const val PIN_LENGTH = 6

/**
 * Height inside the status and navigation bars under which the unlock screen
 * takes the iOS squat layout. The tall layout needs about 754 dp (the 138 dp
 * logo box, the 356 dp number pad, the title, the dots and the gaps), so a
 * 360x740 or 360x800 phone gets the squat layout and does not scroll.
 */
private val UnlockSquatHeight = 760.dp

@Composable
fun UnlockScreen(
    walletViewModel: WalletViewModel,
    onUnlocked: () -> Unit,
    onResetWallet: () -> Unit
) {
    SecureScreen()
    var pin by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val lockoutSeconds by walletViewModel.pinLockoutSeconds.collectAsState()
    val attemptsRemaining by walletViewModel.pinAttemptsRemaining.collectAsState()
    val isLockedOut = lockoutSeconds > 0

    // Refresh lockout state on screen load and countdown
    LaunchedEffect(Unit) {
        walletViewModel.refreshLockoutState()
    }
    LaunchedEffect(isLockedOut) {
        while (walletViewModel.getRemainingLockoutMs() > 0) {
            walletViewModel.refreshLockoutState()
            delay(1000)
        }
        walletViewModel.refreshLockoutState()
    }

    // Check if wallet should be wiped due to too many attempts.
    // onResetWallet performs the wipe (NavGraph calls removeWallet) — calling
    // removeWallet here too ran the full wipe twice.
    LaunchedEffect(attemptsRemaining) {
        if (walletViewModel.shouldWipeWallet()) {
            onResetWallet()
        }
    }

    // On, the phone ready, and a live bound key. A new fingerprint or face killed the key: biometrics are
    // off now and the PIN unlocks. An upgrade from 1.1.0 has no key yet: this first check makes it, one time.
    var biometricAvailable by remember { mutableStateOf(boundBiometricOffered(context, walletViewModel.biometrics)) }

    fun onDigitPress(digit: String) {
        if (isLockedOut || pin.length >= PIN_LENGTH) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        pin += digit
        errorMessage = null

        if (pin.length == PIN_LENGTH) {
            val entered = pin // a backspace landing before the launch runs must not change it
            scope.launch {
                // As on iOS: a right PIN just cross-fades to the wallet; a wrong one gets the error haptic.
                if (walletViewModel.verifyPin(entered)) {
                    onUnlocked()
                } else {
                    view.performHapticFeedback(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            HapticFeedbackConstants.REJECT
                        } else {
                            HapticFeedbackConstants.LONG_PRESS
                        }
                    )
                    errorMessage = if (isLockedOut) {
                        tr("Too many attempts. Try again in %ss", lockoutSeconds)
                    } else {
                        tr("Incorrect PIN")
                    }
                    pin = ""
                }
            }
        }
    }

    fun onBackspace() {
        if (pin.isNotEmpty()) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            pin = pin.dropLast(1)
            errorMessage = null
        }
    }

    fun showBiometricPrompt() {
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(tr("Unlock Monero One"))
            .setSubtitle(tr("Use fingerprint or face to unlock"))
            .setNegativeButtonText(tr("Use PIN"))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        // Errors and failures in the prompt fall back to the PIN pad.
        val shown = showBoundBiometricPrompt(context, walletViewModel.biometrics, promptInfo) {
            walletViewModel.unlockWithBiometrics()
            onUnlocked()
        }
        if (!shown) biometricAvailable = false
    }

    // Try biometric on first load if available (with delay to ensure UI is ready)
    LaunchedEffect(Unit) {
        if (biometricAvailable) {
            delay(300) // Small delay for UI to be fully ready
            showBiometricPrompt()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
    ) {
        // iOS UnlockView: a 120 logo and 32 between the stack items. Squat
        // (iPhone SE, a 360x740 phone): an 88 logo, 20 between the items and
        // 16 around the column (iOS .padding()).
        val squat = maxHeight < UnlockSquatHeight
        val logoSize = if (squat) 88.dp else 120.dp
        val stackGap = if (squat) 20.dp else 32.dp
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Fills the space inside the system bars; scrolls only when
                // even the squat layout does not fit (landscape, large text).
                .verticalScroll(scroll, enabled = scroll.maxValue > 0)
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = if (squat) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.weight(0.5f))

            // Monero logo: the iOS hero logo, with its float, glow and shine
            AnimatedMoneroLogo(size = logoSize)

            Spacer(modifier = Modifier.height(stackGap))

            Text(
                text = "Monero One",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(if (squat) stackGap else 48.dp))

            // PIN dots
            PinDots(
                enteredLength = pin.length,
                totalLength = PIN_LENGTH
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Lockout countdown
            if (isLockedOut) {
                Text(
                    text = tr("Too many attempts. Try again in %ss", lockoutSeconds),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ErrorRed
                )
            }

            // Error message
            AnimatedVisibility(
                visible = errorMessage != null && !isLockedOut,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Text(
                    text = errorMessage ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ErrorRed
                )
            }

            // Attempts remaining warning
            if (attemptsRemaining in 1..10) {
                Text(
                    text = tr("%s attempts remaining before wallet wipe", attemptsRemaining),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.weight(0.5f))

            // Number pad
            NumberPad(
                onDigitPress = ::onDigitPress,
                onBackspace = ::onBackspace,
                onBiometric = if (biometricAvailable) ::showBiometricPrompt else null
            )

            TextButton(onClick = { showResetDialog = true }) {
                Text(
                    text = tr("Forgot PIN?"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = {
                Text(
                    text = tr("Remove Wallet from Device?"),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = tr("This removes wallet data from this device only. Your wallet still exists on the blockchain and can be recovered with your seed phrase."),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetWallet()
                        showResetDialog = false
                    }
                ) {
                    Text(tr("Remove"), color = ErrorRed)
                }
            },
            dismissButton = {
                DismissTextButton(onClick = { showResetDialog = false }) {
                    Text(tr("Cancel"))
                }
            }
        )
    }
}

@Composable
private fun PinDots(
    enteredLength: Int,
    totalLength: Int
) {
    Row(
        modifier = Modifier.padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        repeat(totalLength) { index ->
            val isFilled = index < enteredLength
            val scale by animateFloatAsState(
                targetValue = if (isFilled) 1.2f else 1f,
                animationSpec = tween(100),
                label = "scale$index"
            )

            Box(
                modifier = Modifier
                    .size(16.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(
                        if (isFilled) MoneroOrange else MoneroTheme.colors.gray.copy(alpha = 0.3f)
                    )
            )
        }
    }
}

@Composable
private fun NumberPad(
    onDigitPress: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometric: (() -> Unit)?
) {
    val buttons = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(if (onBiometric != null) "bio" else "", "0", "⌫")
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        buttons.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                row.forEach { button ->
                    when (button) {
                        "" -> Spacer(modifier = Modifier.size(80.dp))
                        "bio" -> {
                            IconButton(
                                onClick = { onBiometric?.invoke() },
                                modifier = Modifier.size(80.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fingerprint,
                                    contentDescription = tr("Biometric unlock"),
                                    modifier = Modifier.size(32.dp),
                                    tint = MoneroOrange
                                )
                            }
                        }
                        "⌫" -> {
                            KeypadKey(onPress = onBackspace) { onClick ->
                                IconButton(
                                    onClick = onClick,
                                    modifier = Modifier.size(80.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = tr("Backspace"),
                                        modifier = Modifier.size(28.dp),
                                        tint = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                            }
                        }
                        else -> {
                            KeypadKey(onPress = { onDigitPress(button) }) { onClick ->
                                NumberButton(
                                    digit = button,
                                    onClick = onClick
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberButton(
    digit: String,
    onClick: () -> Unit
) {
    GlassButton(
        onClick = onClick,
        modifier = Modifier.size(80.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = digit,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
    }
}
