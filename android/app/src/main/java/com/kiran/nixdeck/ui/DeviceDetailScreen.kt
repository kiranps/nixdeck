package com.kiran.nixdeck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.data.TV_POWER_TOGGLE
import com.kiran.nixdeck.ui.components.DeckButton
import com.kiran.nixdeck.ui.components.DeckIcons
import com.kiran.nixdeck.ui.components.DeckPanel
import com.kiran.nixdeck.ui.components.InfoPanel
import com.kiran.nixdeck.ui.components.SectionLabel
import com.kiran.nixdeck.ui.components.StatusBadge
import com.kiran.nixdeck.ui.theme.DeckBorder
import com.kiran.nixdeck.ui.theme.DeckMuted
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceDetailScreen(
    entry: DeviceUiState,
    hasPermission: Boolean,
    onRefresh: () -> Unit,
    onPair: () -> Unit,
    onRun: (String) -> Unit,
    onWake: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val television = entry.device.kind == DeviceKind.SamsungTv
    var confirmingRemoval by rememberSaveable(entry.device.key) { mutableStateOf(false) }
    PullToRefreshBox(
        isRefreshing = entry.refreshing,
        onRefresh = onRefresh,
        modifier = modifier.testTag("device_details"),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("device_details_list"),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionLabel(if (entry.paired) "DEVICE / PAIRED" else "DEVICE / NOT PAIRED")
                    Text(entry.device.name, style = MaterialTheme.typography.headlineLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(entry.status, entry.refreshing)
                        Text(
                            when {
                                entry.refreshing -> "Refreshing…"
                                entry.checkedAt != null -> "Checked ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.checkedAt))}"
                                else -> "Pull down to check"
                            },
                            color = DeckMuted, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (!hasPermission) {
                item {
                    InfoPanel("Local network access is off", "Allow access to check this device and load its commands.") {
                        DeckButton("Allow access", onRefresh)
                    }
                }
            }
            if (television) {
                item {
                    DeckPanel {
                        SectionLabel("POWER")
                        val online = entry.status == DeviceStatus.Online
                        val busy = entry.waking || entry.runningCommand != null
                        FilledIconButton(
                            onClick = { onRun(TV_POWER_TOGGLE) },
                            enabled = hasPermission && !entry.refreshing && !busy &&
                                entry.paired,
                            modifier = Modifier.align(Alignment.CenterHorizontally).size(64.dp).testTag("tv_power"),
                        ) {
                            if (entry.waking || entry.runningCommand == TV_POWER_TOGGLE) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                            else Icon(DeckIcons.Power, contentDescription = "Toggle TV power", modifier = Modifier.size(32.dp))
                        }
                        if (!entry.paired) {
                            DeckButton("Pair device", onPair, secondary = true,
                                enabled = hasPermission && online && !entry.refreshing && !busy)
                        }
                    }
                }
            }
            if (television) {
                item { SamsungTvNavigation(entry, hasPermission, onRun) }
                item { SamsungTvVolume(entry, hasPermission, onRun) }
            }
            if (!television && entry.status == DeviceStatus.Online && entry.battery != null) {
                item {
                    DeckPanel {
                        SectionLabel("BATTERY")
                        BatteryIndicator(entry.battery)
                    }
                }
            }
            item {
                DeckPanel {
                    SectionLabel("CONNECTION")
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            ConnectionField("TYPE", if (television) "Samsung TV" else "Nixdeck computer")
                            ConnectionField("HOST", entry.device.hostname)
                            ConnectionField("ADDRESS", entry.device.endpoint)
                            ConnectionField("MAC", entry.device.macAddress.takeIf { it != "unknown" } ?: "Not available")
                        }
                    }
                }
            }
            entry.error?.let { error ->
                item {
                    InfoPanel("Something needs attention", error, error = true) {
                        DeckButton("Retry", onRefresh, secondary = true, enabled = !entry.refreshing)
                    }
                }
            }
            if (!television && entry.status == DeviceStatus.Offline) {
                item {
                    InfoPanel("This device is offline.", "Check its power and Wi-Fi connection, then pull down to refresh.") {
                        if (entry.device.canWake) {
                            DeckButton(
                                if (entry.waking) "Sending wake signal…" else "Wake device",
                                onWake, icon = DeckIcons.Bolt, loading = entry.waking,
                                enabled = hasPermission,
                            )
                        }
                    }
                }
            }
            if (!television) {
                item { SectionLabel("COMMANDS", if (entry.paired) entry.commands.size.toString().padStart(2, '0') else null) }
                when {
                    !entry.paired -> item {
                        InfoPanel("Make the connection.", "Pair this computer to see and run its commands from your phone.") {
                            DeckButton(
                                if (entry.status == DeviceStatus.Online) "Pair device" else "Pair when online",
                                onPair, enabled = hasPermission && entry.status == DeviceStatus.Online && !entry.refreshing,
                            )
                        }
                    }
                    entry.refreshing && entry.commands.isEmpty() -> item {
                        InfoPanel("Loading commands…", "Checking the device for its latest command list.")
                    }
                    entry.status != DeviceStatus.Online -> item {
                        InfoPanel("Commands are unavailable.", "Bring the device online and refresh to load its commands.")
                    }
                    entry.error != null && entry.commands.isEmpty() -> item {
                        Text("Refresh after resolving the error to load commands.", color = DeckMuted, style = MaterialTheme.typography.bodyMedium)
                    }
                    entry.commands.isEmpty() -> item {
                        InfoPanel("No commands yet.", "Add commands to this computer’s Nixdeck configuration, then pull down to refresh.")
                    }
                    else -> {
                        val powerCommands = listOf("shutdown", "sleep").filter { it in entry.commands }
                        if (powerCommands.isNotEmpty()) item(key = "power_actions") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                powerCommands.forEach { command ->
                                    DeckButton(
                                        text = if (command == "shutdown") "Shutdown" else "Sleep",
                                        icon = if (command == "shutdown") DeckIcons.Power else DeckIcons.Sleep,
                                        onClick = { onRun(command) },
                                        loading = entry.runningCommand == command,
                                        enabled = hasPermission && !entry.refreshing && entry.runningCommand == null,
                                        modifier = Modifier.weight(1f).testTag("computer_$command"),
                                    )
                                }
                            }
                        }
                        items(entry.commands.filterNot { it in powerCommands }, key = { it }) { command ->
                            DeckButton(
                                text = if (entry.runningCommand == command) "Running $command…" else command,
                                onClick = { onRun(command) },
                                loading = entry.runningCommand == command,
                                enabled = hasPermission && !entry.refreshing && entry.runningCommand == null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 12.dp)) {
                    HorizontalDivider(color = DeckBorder)
                    Text("Swipe down from the top to refresh status and commands.", color = DeckMuted, style = MaterialTheme.typography.bodySmall)
                    DeckButton(
                        "Remove device", onClick = { confirmingRemoval = true }, icon = DeckIcons.Remove,
                        destructive = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
    if (confirmingRemoval) {
        AlertDialog(
            onDismissRequest = { confirmingRemoval = false },
            title = { Text("Remove ${entry.device.name}?") },
            text = { Text(if (television) "This forgets the TV and its token on your phone. To revoke access, remove Nixdeck in the TV’s Device Connection Manager." else "This removes the saved device and pairing from your phone. You can discover it again with a network scan.") },
            confirmButton = {
                DeckButton("Remove device", onClick = { confirmingRemoval = false; onRemove() }, destructive = true)
            },
            dismissButton = { TextButton(onClick = { confirmingRemoval = false }) { Text("Keep device") } },
        )
    }
}

@Composable
private fun ConnectionField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = DeckMuted)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}
