package com.kiran.nixdeck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.ui.components.DeckPanel
import com.kiran.nixdeck.ui.components.SectionLabel

@Composable
internal fun SamsungTvNavigation(entry: DeviceUiState, hasPermission: Boolean, onRun: (String) -> Unit) {
    val enabled = entry.remoteEnabled(hasPermission)
    DeckPanel {
        SectionLabel("NAVIGATION")
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RemoteKey("▲", "Up", "KEY_UP", enabled, onRun)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteKey("◀", "Left", "KEY_LEFT", enabled, onRun)
                RemoteKey("OK", "Enter", "KEY_ENTER", enabled, onRun)
                RemoteKey("▶", "Right", "KEY_RIGHT", enabled, onRun)
            }
            RemoteKey("▼", "Down", "KEY_DOWN", enabled, onRun)
            RemoteKey("↩", "Return", "KEY_RETURN", enabled, onRun)
        }
    }
}

@Composable
internal fun SamsungTvVolume(entry: DeviceUiState, hasPermission: Boolean, onRun: (String) -> Unit) {
    val enabled = entry.remoteEnabled(hasPermission)
    DeckPanel {
        SectionLabel("VOLUME")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RemoteKey("−", "Volume down", "KEY_VOLDOWN", enabled, onRun)
            RemoteKey("Mute", "Mute", "KEY_MUTE", enabled, onRun)
            RemoteKey("+", "Volume up", "KEY_VOLUP", enabled, onRun)
        }
    }
}

private fun DeviceUiState.remoteEnabled(hasPermission: Boolean): Boolean =
    hasPermission && paired && status == DeviceStatus.Online && !refreshing && runningCommand == null && !waking

@Composable
private fun RemoteKey(label: String, description: String, key: String, enabled: Boolean, onRun: (String) -> Unit) {
    FilledTonalButton(
        onClick = { onRun(key) }, enabled = enabled, contentPadding = PaddingValues(4.dp),
        modifier = Modifier.size(width = 72.dp, height = 56.dp).semantics { contentDescription = description },
    ) { Text(label, maxLines = 1) }
}
