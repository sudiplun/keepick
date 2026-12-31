package sudiplun.keepick.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import sudiplun.keepick.R
import sudiplun.keepick.UiState

/**
 * The timers. Nothing here is a secret: idle minutes, what happens when the app leaves the
 * screen, and how long the clipboard keeps a copied value.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: UiState,
    onBack: () -> Unit,
    onIdleMinutes: (Int) -> Unit,
    onBackgroundLockEnabled: (Boolean) -> Unit,
    onBiometricEnabled: (Boolean) -> Unit,
    onThemeMode: (String) -> Unit,
    onBackgroundSeconds: (Int) -> Unit,
    onClipboardSeconds: (Int) -> Unit,
) {
    val backgroundOn = state.backgroundLockSeconds >= 0

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.settings)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                    )
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Text(
                    stringResource(R.string.settings_theme),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeChip(
                        stringResource(R.string.theme_system),
                        "system",
                        state.themeMode,
                        onThemeMode,
                    )
                    ThemeChip(
                        stringResource(R.string.theme_light),
                        "light",
                        state.themeMode,
                        onThemeMode,
                    )
                    ThemeChip(
                        stringResource(R.string.theme_dark),
                        "dark",
                        state.themeMode,
                        onThemeMode,
                    )
                }
            }

            NumberField(
                label = stringResource(R.string.settings_idle_lock),
                hint = stringResource(R.string.settings_never_zero),
                value = state.idleLockMinutes,
                onChange = onIdleMinutes,
                range = 0..240,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_background),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        stringResource(R.string.settings_background_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = backgroundOn, onCheckedChange = onBackgroundLockEnabled)
            }

            if (backgroundOn) {
                NumberField(
                    label = stringResource(R.string.settings_background_seconds),
                    hint = stringResource(R.string.settings_right_away_zero),
                    value = state.backgroundLockSeconds,
                    onChange = onBackgroundSeconds,
                    range = 0..600,
                )
            }

            if (state.biometricAvailable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onBiometricEnabled(!state.biometricEnabled) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.settings_biometric),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            stringResource(
                                when {
                                    !state.biometricEnabled -> R.string.settings_biometric_hint
                                    state.hasBiometricCredential -> R.string.settings_biometric_on
                                    else -> R.string.settings_biometric_unlock_once
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = state.biometricEnabled, onCheckedChange = onBiometricEnabled)
                }
            }

            NumberField(
                label = stringResource(R.string.settings_clipboard),
                hint = stringResource(R.string.settings_never_zero),
                value = state.clipboardSeconds,
                onChange = onClipboardSeconds,
                range = 0..600,
            )

            Text(
                stringResource(R.string.locked_footnote),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ThemeChip(label: String, value: String, current: String, onChange: (String) -> Unit) {
    FilterChip(
        selected = current == value,
        onClick = { onChange(value) },
        label = { Text(label) },
    )
}

/** A whole-number field that writes every valid value back as it is typed. */
@Composable
private fun NumberField(
    label: String,
    hint: String,
    value: Int,
    onChange: (Int) -> Unit,
    range: IntRange,
) {
    var text by remember { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { typed ->
            text = typed.filter { it.isDigit() }.take(4)
            text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        supportingText = { Text(hint) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
