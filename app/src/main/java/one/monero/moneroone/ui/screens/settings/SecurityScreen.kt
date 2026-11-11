package one.monero.moneroone.ui.screens.settings

import one.monero.moneroone.core.locale.tr
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import one.monero.moneroone.core.wallet.WalletViewModel
import one.monero.moneroone.ui.components.AuthGateDialog
import one.monero.moneroone.ui.components.DismissTextButton
import one.monero.moneroone.ui.components.boundBiometricOffered
import one.monero.moneroone.ui.components.GlassCard
import one.monero.moneroone.ui.components.MoneroSwitch
import one.monero.moneroone.ui.theme.MoneroOrange
import one.monero.moneroone.ui.theme.MoneroTheme
import one.monero.moneroone.ui.theme.SettingsBlue
import one.monero.moneroone.ui.theme.WarningYellow

enum class AutoLockTimeout(val label: String, val seconds: Int) {
    IMMEDIATE("Immediately", 0),
    ONE_MINUTE("1 minute", 60),
    FIVE_MINUTES("5 minutes", 300),
    FIFTEEN_MINUTES("15 minutes", 900),
    NEVER("Never", -1)
}

@Composable
fun SecurityScreen(
    walletViewModel: WalletViewModel,
    onBack: () -> Unit,
    onNavigateToChangePin: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("monero_wallet", Context.MODE_PRIVATE) }

    var showAutoLockDialog by remember { mutableStateOf(false) }

    // The switch shows biometrics on only with a live bound key: a new fingerprint or face turned them off.
    var biometricsEnabled by remember {
        mutableStateOf(boundBiometricOffered(context, walletViewModel.biometrics))
    }
    // Turning biometrics on asks for the PIN first (iOS BiometricPINSheet).
    var askPinForBiometrics by remember { mutableStateOf(false) }
    var selectedAutoLock by remember {
        val savedTimeout = prefs.getInt("auto_lock_timeout", AutoLockTimeout.ONE_MINUTE.seconds)
        mutableStateOf(AutoLockTimeout.entries.find { it.seconds == savedTimeout } ?: AutoLockTimeout.ONE_MINUTE)
    }

    val biometricAvailable = remember {
        val biometricManager = BiometricManager.from(context)
        biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MoneroTheme.colors.bgGrouped)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = tr("Back")
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = tr("Security"),
                style = MaterialTheme.typography.headlineSmall
            )
        }

        // Authentication Section
        SettingsSectionHeader(tr("Authentication"))

        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp, shadow = false) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = if (biometricAvailable) SettingsBlue else MoneroTheme.colors.labelTertiary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("Biometrics"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (biometricAvailable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (biometricAvailable) tr("Use fingerprint or face to unlock") else tr("Not available on this device"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MoneroSwitch(
                    checked = biometricsEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            askPinForBiometrics = true
                        } else {
                            walletViewModel.setBiometricsEnabled(false)
                            biometricsEnabled = false
                        }
                    },
                    enabled = biometricAvailable
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(start = 56.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToChangePin)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MoneroOrange,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("Change PIN"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tr("Update your wallet PIN"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MoneroTheme.colors.labelTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        }

        // Auto-Lock Section
        SettingsSectionHeader(tr("Auto-Lock"))

        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            onClick = { showAutoLockDialog = true },
            cornerRadius = 16.dp,
            shadow = false
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    tint = MoneroOrange,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("Lock After"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tr(selectedAutoLock.label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MoneroTheme.colors.labelTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }

    if (askPinForBiometrics) {
        AuthGateDialog(
            walletViewModel = walletViewModel,
            title = tr("Enable Biometrics"),
            subtitle = tr("Enter PIN to Enable %s", tr("Biometrics")),
            onAuthenticated = {
                askPinForBiometrics = false
                biometricsEnabled = walletViewModel.setBiometricsEnabled(true)
            },
            onCancel = { askPinForBiometrics = false }
        )
    }

    // Auto-Lock Selection Dialog
    if (showAutoLockDialog) {
        AutoLockDialog(
            selected = selectedAutoLock,
            onSelect = { timeout ->
                selectedAutoLock = timeout
                prefs.edit().putInt("auto_lock_timeout", timeout.seconds).apply()
                walletViewModel.setAutoLockTimeout(timeout.seconds)
                showAutoLockDialog = false
            },
            onDismiss = { showAutoLockDialog = false }
        )
    }
}

@Composable
private fun AutoLockDialog(
    selected: AutoLockTimeout,
    onSelect: (AutoLockTimeout) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Lock After")) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AutoLockTimeout.entries.forEach { timeout ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onSelect(timeout) },
                        cornerRadius = 12.dp,
                        shadow = false,
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = tr(timeout.label),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (timeout == selected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = tr("Selected"),
                                        tint = MoneroOrange,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (timeout == AutoLockTimeout.NEVER) {
                                // Yellow marks the glyph only; the text keeps the label color.
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = WarningYellow,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = tr("The wallet stays unlocked until the app is force-closed"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            DismissTextButton(onClick = onDismiss) {
                Text(tr("Cancel"))
            }
        }
    )
}
