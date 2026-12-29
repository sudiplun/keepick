package mirecad.omakeepick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import mirecad.omakeepick.EntryView
import mirecad.omakeepick.R
import mirecad.omakeepick.data.SecretField

private const val MASK = "••••••••"

/**
 * The details of one entry. Passwords, URLs, notes and custom values are masked until shown,
 * and a shown value hides itself after ten seconds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntrySheet(
    view: EntryView,
    onDismiss: () -> Unit,
    onReveal: (SecretField) -> Unit,
    onHide: (SecretField) -> Unit,
    onCopy: (SecretField, String) -> Unit,
    onRefreshTotp: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Newer Material 3 versions start the sheet hidden, so open it as soon as it is composed.
    LaunchedEffect(sheetState) { sheetState.show() }
    val entry = view.entry
    val usernameLabel = stringResource(R.string.username)
    val passwordLabel = stringResource(R.string.password)
    val urlLabel = stringResource(R.string.url)
    val notesLabel = stringResource(R.string.notes)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                entry.title.ifEmpty { stringResource(R.string.untitled) },
                style = MaterialTheme.typography.headlineSmall,
            )
            if (entry.group.isNotEmpty()) {
                Text(
                    entry.group,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            ValueRow(
                label = usernameLabel,
                value = entry.username,
                onCopy = { onCopy(SecretField.Username, usernameLabel) },
            )

            if (entry.hasPassword) {
                MaskedRow(
                    label = passwordLabel,
                    value = view.revealed[SecretField.Password.key],
                    onReveal = { onReveal(SecretField.Password) },
                    onHide = { onHide(SecretField.Password) },
                    onCopy = { onCopy(SecretField.Password, passwordLabel) },
                )
            }

            if (entry.hasUrl) {
                MaskedRow(
                    label = urlLabel,
                    value = view.revealed[SecretField.Url.key],
                    onReveal = { onReveal(SecretField.Url) },
                    onHide = { onHide(SecretField.Url) },
                    onCopy = { onCopy(SecretField.Url, urlLabel) },
                )
            }

            if (entry.hasTotp) {
                TotpRow(view = view, onCopy = onCopy, onRefreshTotp = onRefreshTotp)
            }

            if (entry.hasNotes) {
                MaskedRow(
                    label = notesLabel,
                    value = view.revealed[SecretField.Notes.key],
                    onReveal = { onReveal(SecretField.Notes) },
                    onHide = { onHide(SecretField.Notes) },
                    onCopy = { onCopy(SecretField.Notes, notesLabel) },
                )
            }

            for (name in view.customFields) {
                val field = SecretField.Custom(name)
                MaskedRow(
                    label = name,
                    value = view.revealed[field.key],
                    onReveal = { onReveal(field) },
                    onHide = { onHide(field) },
                    onCopy = { onCopy(field, name) },
                )
            }
        }
    }
}

@Composable
private fun TotpRow(
    view: EntryView,
    onCopy: (SecretField, String) -> Unit,
    onRefreshTotp: () -> Unit,
) {
    val totpLabel = stringResource(R.string.totp)
    val totp = view.totp
    var secondsLeft by remember(totp) { mutableIntStateOf(totp?.secondsLeft ?: 0) }
    LaunchedEffect(totp) {
        while (totp != null && secondsLeft > 0) {
            delay(1_000)
            secondsLeft -= 1
        }
        if (totp != null) onRefreshTotp()
    }
    ValueRow(
        label = totpLabel,
        value = if (view.totpError) {
            stringResource(R.string.totp_invalid)
        } else {
            totp?.code ?: "—"
        },
        trailing = if (totp != null && !view.totpError) {
            stringResource(R.string.seconds_left, secondsLeft)
        } else {
            null
        },
        onCopy = { onCopy(SecretField.Totp, totpLabel) },
        canCopy = totp != null && !view.totpError,
        monospaceValue = true,
    )
}

@Composable
private fun ValueRow(
    label: String,
    value: String,
    onCopy: () -> Unit,
    canCopy: Boolean = true,
    trailing: String? = null,
    monospaceValue: Boolean = false,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (monospaceValue) FontFamily.Monospace else FontFamily.Default,
            )
            if (trailing != null) {
                Text(
                    trailing,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onCopy, enabled = canCopy) {
            Icon(
                Icons.Default.ContentCopy,
                contentDescription = stringResource(R.string.copy) + " " + label,
            )
        }
    }
}

@Composable
private fun MaskedRow(
    label: String,
    value: String?,
    onReveal: () -> Unit,
    onHide: () -> Unit,
    onCopy: () -> Unit,
) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth()) {
            Text(
                value ?: MASK,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (value != null) FontFamily.Monospace else FontFamily.Default,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = if (value == null) onReveal else onHide) {
                Icon(
                    if (value == null) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = stringResource(if (value == null) R.string.show else R.string.hide) +
                        " " + label,
                )
            }
            IconButton(onClick = onCopy) {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.copy) + " " + label,
                )
            }
        }
    }
}
