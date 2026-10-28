package one.monero.moneroone.ui.screens.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.core.network.*
import one.monero.moneroone.ui.components.*
import one.monero.moneroone.ui.theme.ErrorRed
import one.monero.moneroone.ui.theme.MoneroOrange
import one.monero.moneroone.ui.theme.SuccessGreen

/**
 * The Tor section of Node settings: the toggle, then Built-in (Tor inside the app, the default) or
 * Custom proxy (a SOCKS5 proxy such as Orbot). Built-in shows Tor's status line; Custom proxy keeps
 * its address, its check and its Orbot texts.
 */
@Composable
internal fun TorProxySection(
    config: TorConfig,
    builtInTor: BuiltInTor.State = BuiltInTor.State.Off,
    onRetry: () -> Unit = {},
    onChange: (TorConfig) -> Unit,
) {
    var confirmEnable by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var checkedAddress by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf<Boolean?>(null) }
    var checkAttempt by remember { mutableIntStateOf(0) }
    val custom = config.mode == TorMode.Custom

    // Only a custom proxy is probed: built-in Tor reports its own state.
    LaunchedEffect(config.enabled, custom, config.address, checkAttempt) {
        if (!config.enabled || !custom) { available = null; checking = false; return@LaunchedEffect }
        checking = true
        available = null
        checkedAddress = config.address
        try { available = TorProxyProbe.available(config.address) } finally { checking = false }
    }

    SettingsSectionHeader(tr("Tor Proxy"))
    GlassCard(Modifier.fillMaxWidth(), cornerRadius = 16.dp, shadow = false) {
        Column {
            // Built-in Tor needs nothing else running. A custom proxy asks first, as before.
            val toggle: (Boolean) -> Unit = {
                when {
                    !it -> onChange(config.copy(enabled = false))
                    custom -> confirmEnable = true
                    else -> onChange(config.copy(enabled = true))
                }
            }
            // One TalkBack element with title, subtitle and switch state, as VoiceOver reads the iOS Toggle.
            // Touch still goes to the switch alone.
            Row(Modifier.padding(16.dp).semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = ToggleableState(config.enabled)
                onClick { toggle(!config.enabled); true }
            }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("Use Tor Proxy"), style = MaterialTheme.typography.titleSmall)
                    Text(tr("Route traffic through SOCKS5 proxy"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.clearAndSetSemantics {}) { MoneroSwitch(checked = config.enabled, onCheckedChange = toggle) }
            }
            if (config.enabled) {
                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                GlassSegmentedPicker(
                    options = TorMode.entries,
                    selectedOption = config.mode,
                    onOptionSelected = { if (it != config.mode) onChange(config.copy(mode = it)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    labelSelector = { tr(if (it == TorMode.BuiltIn) "Built-in" else "Custom proxy") }
                )
                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                if (!custom) {
                    BuiltInTorStatus(builtInTor, Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
                } else {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tr("Proxy address"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(config.address, style = MaterialTheme.typography.bodyLarge)
                        }
                        IconButton(onClick = { editing = true }) { Icon(Icons.Default.Edit, tr("Edit Proxy"), tint = MoneroOrange) }
                    }
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr(when {
                            checking -> "Checking..."
                            checkedAddress == config.address && available == true -> "Proxy available"
                            else -> "Proxy unavailable. Start Orbot or check the proxy address."
                        }), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { checkAttempt++; onRetry() }, enabled = !checking) { Text(tr("Retry")) }
                    }
                }
            }
        }
    }
    // Custom proxy keeps its texts. Built-in Tor needs nothing else running.
    Text(tr(when {
            !custom -> "Monero One runs Tor itself. Wallet sync, prices and name lookups go through it."
            config.enabled -> "Wallet sync, node checks, and prices use this proxy. If it is unavailable, connections stay offline."
            else -> "Requires Orbot or a local Tor daemon"
        }),
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)

    if (confirmEnable) AlertDialog(
        onDismissRequest = { confirmEnable = false }, title = { Text(tr("Tor Proxy Required")) },
        text = { Text(tr("Monero One does not include Tor. Start Orbot or another Tor proxy before turning this on.")) },
        confirmButton = { TextButton(onClick = {
            confirmEnable = false
            if (parseProxyEndpoint(config.address) != null) onChange(config.copy(enabled = true)) else editing = true
        }) { Text(tr("Turn On")) } },
        dismissButton = { DismissTextButton(onClick = { confirmEnable = false }) { Text(tr("Cancel")) } }
    )
    if (editing) {
        var input by remember { mutableStateOf(config.address) }
        val endpoint = parseProxyEndpoint(input)
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(tr("Edit Proxy")) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MoneroTextField(value = input, onValueChange = { input = it }, singleLine = true,
                    label = { Text(tr("Proxy address")) }, placeholder = { Text(DEFAULT_TOR_PROXY) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), isError = endpoint == null)
                Text(tr("Use an IP address and port, for example 127.0.0.1:9050."), style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(enabled = endpoint != null, onClick = {
                endpoint?.let { onChange(config.copy(address = it.address)); editing = false }
            }) { Text(tr("Save")) } },
            dismissButton = { DismissTextButton(onClick = { editing = false }) { Text(tr("Cancel")) } })
    }
}

/**
 * Built-in Tor's status line: "Connecting to Tor… NN%" with the percent rolling, then "Connected to Tor",
 * or the failure line. The dot is brand while Tor connects, green once connected, red on failure.
 * The states cross-fade, as on iOS.
 */
@Composable
private fun BuiltInTorStatus(state: BuiltInTor.State, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val connecting = MoneroOrange
    val connected = SuccessGreen
    val failed = ErrorRed
    AnimatedContent(
        targetState = state,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(Motion.crossFade()) togetherWith fadeOut(Motion.crossFade())).using(SizeTransform(clip = false))
        },
        contentKey = { it::class },
        label = "torStatus",
    ) { shown ->
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            when (shown) {
                is BuiltInTor.State.Ready -> {
                    StatusDot(connected)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Connected to Tor"), style = style, color = color)
                }
                BuiltInTor.State.Failed -> {
                    StatusDot(failed)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Tor could not connect. No node will connect until it does."), style = style, color = color)
                }
                else -> {
                    StatusDot(connecting, pulsing = true)
                    Spacer(Modifier.width(8.dp))
                    val progress = (shown as? BuiltInTor.State.Starting)?.progress ?: 0
                    RollingText(tr("Connecting to Tor… %s%%", progress), style = style, color = color, countsDown = false)
                }
            }
        }
    }
}
