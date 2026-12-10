package com.kiran.nixdeck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kiran.nixdeck.ui.components.DeckButton
import com.kiran.nixdeck.ui.theme.DeckCoral
import com.kiran.nixdeck.ui.theme.DeckMuted

@Composable
fun PairingDialog(
    name: String,
    state: PairingState,
    onCodeChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    television: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(television) { if (!television) focusRequester.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = !state.submitting, dismissOnClickOutside = !state.submitting),
        title = { Text("Pair with $name", style = MaterialTheme.typography.headlineMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (television) {
                    Text("Keep your TV on. Tap Pair device, then choose Allow on the TV when Nixdeck requests access. This can take up to a minute.", color = DeckMuted)
                } else {
                    Text("Enter the six-digit code from the notification on your computer. If no notification appears, run nixdeck pair in a computer terminal.", color = DeckMuted)
                    OutlinedTextField(
                        value = state.code,
                        onValueChange = onCodeChange,
                        enabled = !state.submitting,
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        label = { Text("Pairing code") },
                        placeholder = { Text("000000") },
                        textStyle = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Monospace),
                        singleLine = true,
                        isError = state.error != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (state.code.length == 6 && !state.submitting) onConfirm() }),
                    )
                }
                state.error?.let {
                    Text(it, color = DeckCoral, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        },
        confirmButton = {
            DeckButton(
                if (state.submitting) "Pairing…" else "Pair device", onConfirm,
                enabled = television || state.code.length == 6, loading = state.submitting,
            )
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.submitting) { Text("Cancel") } },
    )
}
