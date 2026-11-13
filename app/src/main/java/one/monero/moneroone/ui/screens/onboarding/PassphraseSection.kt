package one.monero.moneroone.ui.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.core.wallet.SeedPassphraseDerivation
import one.monero.moneroone.ui.components.MoneroSwitch
import one.monero.moneroone.ui.components.MoneroTextField
import one.monero.moneroone.ui.theme.ErrorRed

/**
 * "Use a Passphrase" on Restore and Create (iOS PassphraseSection): an
 * off-by-default switch, one footnote line, and when on the passphrase field
 * (with a show/hide eye) and, on Create, a confirm field.
 *
 * The passphrase lives in the caller's memory only: never saved state,
 * prefs or logs.
 *
 * [confirmation] and [onConfirmationChange]: Create only, the second field.
 * [isLocked]: restore of an encrypted Polyseed; the switch is on and stays on.
 */
@Composable
internal fun PassphraseSection(
    isOn: Boolean,
    onToggle: (Boolean) -> Unit,
    passphrase: String,
    onPassphraseChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    confirmation: String? = null,
    onConfirmationChange: ((String) -> Unit)? = null,
    isLocked: Boolean = false
) {
    var isShown by remember { mutableStateOf(false) }
    LaunchedEffect(isOn) { if (!isOn) isShown = false }
    val focusManager = LocalFocusManager.current

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // The row takes the tap and speaks the switch state, as VoiceOver reads the iOS Toggle.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = isOn, enabled = !isLocked, role = Role.Switch, onValueChange = onToggle),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = tr("Use a Passphrase"),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            MoneroSwitch(checked = isOn, onCheckedChange = null, enabled = !isLocked)
        }

        Text(
            text = tr("A passphrase makes a different wallet. You need both the words and the passphrase to restore it."),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (isOn) {
            PassphraseField(
                label = tr("Passphrase"),
                value = passphrase,
                onValueChange = onPassphraseChange,
                isShown = isShown,
                onToggleShown = { isShown = !isShown },
                imeAction = if (onConfirmationChange != null) ImeAction.Next else ImeAction.Done,
                onDone = { focusManager.clearFocus() }
            )
            if (confirmation != null && onConfirmationChange != null) {
                PassphraseField(
                    label = tr("Confirm Passphrase"),
                    value = confirmation,
                    onValueChange = onConfirmationChange,
                    isShown = isShown,
                    onToggleShown = null,
                    imeAction = ImeAction.Done,
                    onDone = { focusManager.clearFocus() }
                )
            }
            passphraseError(passphrase, confirmation)?.let { error ->
                Text(text = error, style = MaterialTheme.typography.bodySmall, color = ErrorRed)
            }
        }
    }
}

/**
 * The line under the fields, or null. Like "PINs don't match", a mismatch
 * shows only once the second entry goes wrong or is as long as the first.
 */
internal fun passphraseError(passphrase: String, confirmation: String?): String? {
    if (SeedPassphraseDerivation.isTooLong(passphrase)) {
        return tr("The passphrase is too long. Use %s bytes or fewer.", SeedPassphraseDerivation.BYTE_LIMIT)
    }
    if (confirmation != null && confirmation.isNotEmpty() && confirmation != passphrase &&
        (!passphrase.startsWith(confirmation) || confirmation.length >= passphrase.length)
    ) {
        return tr("Passphrases don't match")
    }
    return null
}

/**
 * Create's Continue: without a passphrase, always. With one: typed twice the
 * same, under the cap (iOS canContinueSeedType), and with no character that
 * nobody can see (the field drops them; this is the guard behind it).
 */
internal fun canUsePassphrase(passphrase: String, confirmation: String?): Boolean =
    passphrase.isNotEmpty() && !SeedPassphraseDerivation.isTooLong(passphrase) &&
        passphrase == SeedPassphraseDerivation.withoutControlCharacters(passphrase) &&
        (confirmation == null || confirmation == passphrase)

/**
 * One passphrase field: the shared 54 field, hidden by default. A password
 * keyboard: no suggestions, no autocorrect and nothing learned, so the typed
 * bytes stay as typed. A paste can carry a line break or a tab that nobody
 * sees in the field: those never go up (iOS PassphraseField).
 */
@Composable
private fun PassphraseField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isShown: Boolean,
    onToggleShown: (() -> Unit)?,
    imeAction: ImeAction,
    onDone: () -> Unit
) {
    MoneroTextField(
        value = value,
        onValueChange = { onValueChange(SeedPassphraseDerivation.withoutControlCharacters(it)) },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = label },
        placeholder = { Text(label) },
        singleLine = true,
        visualTransformation = if (isShown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = onToggleShown?.let { toggle ->
            {
                IconButton(onClick = toggle) {
                    Icon(
                        imageVector = if (isShown) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (isShown) tr("Hide passphrase") else tr("Show passphrase")
                    )
                }
            }
        }
    )
}
