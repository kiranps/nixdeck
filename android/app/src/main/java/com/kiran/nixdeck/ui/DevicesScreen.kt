package com.kiran.nixdeck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.ui.components.DeckButton
import com.kiran.nixdeck.ui.components.DeckIcons
import com.kiran.nixdeck.ui.components.DeckPanel
import com.kiran.nixdeck.ui.components.InfoPanel
import com.kiran.nixdeck.ui.components.SectionLabel
import com.kiran.nixdeck.ui.components.StatusBadge
import com.kiran.nixdeck.ui.theme.DeckBackground
import com.kiran.nixdeck.ui.theme.DeckBorder
import com.kiran.nixdeck.ui.theme.DeckInk
import com.kiran.nixdeck.ui.theme.DeckViolet
import com.kiran.nixdeck.ui.theme.DeckMuted
import com.kiran.nixdeck.ui.theme.DeckRaised

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    onOpenDevice: (String) -> Unit,
    onScan: () -> Unit,
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by rememberSaveable { mutableStateOf("All") }
    val visibleDevices = state.devices.filter {
        when (filter) {
            "Paired" -> it.paired
            "Online" -> it.status == DeviceStatus.Online
            else -> true
        }
    }
    LazyColumn(
        modifier = modifier.testTag("devices_list"),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("YOUR LOCAL CONTROL DECK")
                Text("Your devices.", style = MaterialTheme.typography.headlineLarge)
                Text("Computers and TVs, controlled from your phone.", color = DeckMuted, style = MaterialTheme.typography.bodyLarge)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatBlock(
                    value = state.devices.count { it.status == DeviceStatus.Online }.toString(),
                    label = "ONLINE", accent = true, modifier = Modifier.weight(1f),
                )
                StatBlock(
                    value = state.devices.count { it.paired }.toString(),
                    label = "PAIRED", modifier = Modifier.weight(1f),
                )
            }
        }
        if (!state.hasPermission) {
            item {
                InfoPanel("Let’s find your devices", "Allow local network access to discover and control Nixdeck devices on your Wi-Fi.")
            }
        }
        if (state.loading || state.scanning) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(if (state.loading) "LOADING YOUR DECK" else "SEARCHING THE LOCAL NETWORK")
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = DeckViolet, trackColor = DeckRaised)
                }
            }
        }
        state.scanError?.let { message ->
            item {
                InfoPanel("Scan needs attention", message, error = true) {
                    DeckButton(
                        "Try again", onClick = { if (state.hasPermission) onScan() else onRequestPermission() },
                        secondary = true, enabled = !state.scanning,
                    )
                }
            }
        }
        if (state.devices.isNotEmpty()) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("All", "Paired", "Online").forEach { label ->
                        FilterChip(
                            selected = filter == label,
                            onClick = { filter = label },
                            label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                            shape = RectangleShape,
                            border = BorderStroke(1.dp, if (filter == label) DeckViolet else DeckBorder),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DeckViolet,
                                selectedLabelColor = DeckBackground,
                            ),
                        )
                    }
                }
            }
            item { SectionLabel("DEVICES", visibleDevices.size.toString().padStart(2, '0')) }
        }
        if (visibleDevices.isEmpty() && !state.loading) {
            item {
                DeckPanel {
                    Icon(DeckIcons.Computer, contentDescription = null, tint = DeckViolet, modifier = Modifier.size(40.dp))
                    Text(
                        if (state.devices.isEmpty()) "Your deck starts here." else "No ${filter.lowercase()} devices.",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        when {
                            state.scanning -> "Looking for Nixdeck computers and Samsung TVs. They’ll appear here when the scan finishes."
                            state.devices.isEmpty() -> "Connect to the same network as your computer or Samsung TV, turn it on, then scan for devices."
                            else -> "Choose another filter or scan your network again."
                        },
                        color = DeckMuted, style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
        items(visibleDevices, key = { it.device.key }) { entry ->
            DeviceCard(entry, onClick = { onOpenDevice(entry.device.key) })
        }
    }
}

@Composable
private fun StatBlock(value: String, label: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    val foreground = if (accent) DeckBackground else DeckInk
    Column(
        modifier = modifier.background(if (accent) DeckViolet else DeckRaised).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(value, style = MaterialTheme.typography.headlineLarge, color = foreground)
        Text(label, style = MaterialTheme.typography.labelMedium, color = foreground)
    }
}

@Composable
private fun DeviceCard(entry: DeviceUiState, onClick: () -> Unit) {
    DeckPanel(onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (entry.device.kind == DeviceKind.SamsungTv) DeckIcons.Television else DeckIcons.Computer, contentDescription = null,
                tint = if (entry.status == DeviceStatus.Online) DeckViolet else DeckMuted,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.weight(1f))
            StatusBadge(entry.status, entry.refreshing)
        }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(entry.device.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(entry.device.address, fontFamily = FontFamily.Monospace, color = DeckMuted, style = MaterialTheme.typography.bodyMedium)
            if (entry.device.kind == DeviceKind.Computer && entry.status == DeviceStatus.Online) {
                entry.battery?.let { BatteryIndicator(it) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (entry.paired) "PAIRED DEVICE" else "NOT PAIRED",
                modifier = Modifier.weight(1f), color = DeckMuted, style = MaterialTheme.typography.labelSmall,
            )
            Icon(DeckIcons.Arrow, contentDescription = null, tint = DeckViolet, modifier = Modifier.size(24.dp))
        }
    }
}
