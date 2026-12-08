package com.kiran.nixdeck

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kiran.nixdeck.ui.theme.NixdeckTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL

private const val DISCOVERY_PORT = 5831
private const val DISCOVERY_WINDOW_MS = 5_000L

private data class NixdeckMachine(
    val name: String,
    val hostname: String,
    val address: String,
    val port: Int,
    val macAddress: String,
    val alive: Boolean = true,
)

private sealed interface DiscoveryState {
    data object CheckingPaired : DiscoveryState
    data object Searching : DiscoveryState
    data class Found(val machines: List<NixdeckMachine>) : DiscoveryState
    data class Failed(val message: String) : DiscoveryState
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NixdeckTheme {
                NixdeckDiscoveryScreen()
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun NixdeckDiscoveryScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = remember { context.getSharedPreferences("paired_devices", 0) }
    val knownMachines = remember {
        mutableStateMapOf<String, NixdeckMachine>().apply {
            val saved = runCatching {
                JSONObject(preferences.getString("known_devices", "{}").orEmpty())
            }.getOrDefault(JSONObject())
            saved.keys().forEach { key ->
                runCatching {
                    val item = saved.getJSONObject(key)
                    val hostname = item.optString("hostname", "linux")
                    put(key, NixdeckMachine(
                        name = hostname,
                        hostname = hostname,
                        address = item.optString("address"),
                        port = item.optInt("port", 5832),
                        macAddress = item.optString("mac_address", "unknown"),
                        alive = false,
                    ))
                }
            }
        }
    }
    val pairedTokens = remember {
        mutableStateMapOf<String, String>().apply {
            preferences.all.forEach { (host, token) ->
                if (host != "known_devices" && token is String) put(host, token)
            }
        }
    }
    val commandNames = remember { mutableStateMapOf<String, List<String>>() }
    val commandErrors = remember { mutableStateMapOf<String, String>() }
    val runningCommands = remember { mutableStateMapOf<String, String>() }
    var refreshKey by remember { mutableStateOf(0) }
    var selectedDeviceKey by remember { mutableStateOf<String?>(null) }
    var wakingDeviceKey by remember { mutableStateOf<String?>(null) }
    var wakeStatus by remember { mutableStateOf<String?>(null) }
    var detailRefreshKey by remember { mutableStateOf(0) }
    var refreshingDetails by remember { mutableStateOf(false) }
    val removedDuringScan = remember { mutableSetOf<String>() }
    var pairingMachine by remember { mutableStateOf<NixdeckMachine?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingInProgress by remember { mutableStateOf(false) }
    var hasLanPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var state by remember {
        mutableStateOf<DiscoveryState>(
            if (hasLanPermission) DiscoveryState.CheckingPaired
            else DiscoveryState.Failed("Allow local network access to find Nixdeck computers."),
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasLanPermission = granted
        if (granted) refreshKey++
        else state = DiscoveryState.Failed("Local network access is needed to discover computers on Wi-Fi.")
    }

    val openPairing: (NixdeckMachine) -> Unit = { machine ->
        pairingCode = ""
        pairingError = null
        pairingMachine = machine
    }
    val runCommand: (NixdeckMachine, String) -> Unit = { machine, commandName ->
        val token = pairedTokens[machine.address]
        if (token != null && machine.address !in runningCommands) {
            runningCommands[machine.address] = commandName
            commandErrors.remove(machine.address)
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { runRemoteCommand(machine, token, commandName) }
                } catch (error: Exception) {
                    commandErrors[machine.address] = error.message ?: "Could not run command."
                } finally {
                    runningCommands.remove(machine.address)
                }
            }
        }
    }
    val removeMachine: (NixdeckMachine) -> Unit = { machine ->
        val token = pairedTokens[machine.address]
        val key = deviceKey(machine)
        removedDuringScan.add(key)
        knownMachines.remove(key)
        preferences.edit().remove(machine.address).apply()
        pairedTokens.remove(machine.address)
        commandNames.remove(machine.address)
        commandErrors.remove(machine.address)
        saveKnownMachines(preferences, knownMachines)
        selectedDeviceKey = null
        wakeStatus = null
        if (machine.alive && token != null) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { unpairFromMachine(machine, token) }
                }
            }
        }
    }
    val wakeMachine: (NixdeckMachine) -> Unit = { machine ->
        val key = deviceKey(machine)
        if (wakingDeviceKey == null) {
            wakingDeviceKey = key
            wakeStatus = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { sendWakeOnLan(machine.macAddress) }
                    wakeStatus = "Wake-on-LAN packet sent."
                } catch (error: Exception) {
                    wakeStatus = error.message ?: "Could not send Wake-on-LAN packet."
                } finally {
                    wakingDeviceKey = null
                }
            }
        }
    }

    LaunchedEffect(refreshKey) {
        if (!hasLanPermission) return@LaunchedEffect
        removedDuringScan.clear()
        val reachableDevices = mutableSetOf<String>()
        state = DiscoveryState.CheckingPaired
        state = try {
            coroutineScope {
                knownMachines.values.toList().forEach { machine ->
                    val token = pairedTokens[machine.address] ?: return@forEach
                    launch {
                        val commands = withContext(Dispatchers.IO) {
                            runCatching { getCommandNames(machine, token) }
                        }
                        val key = deviceKey(machine)
                        val currentMachine = knownMachines[key] ?: return@launch
                        knownMachines[key] = currentMachine.copy(alive = commands.isSuccess)
                        if (commands.isSuccess) {
                            reachableDevices.add(key)
                            commandNames[machine.address] = commands.getOrThrow()
                        } else {
                            commandNames.remove(machine.address)
                        }
                        saveKnownMachines(preferences, knownMachines)
                    }
                }
            }
            state = DiscoveryState.Searching
            val machines = withContext(Dispatchers.IO) { discoverMachines() }
            knownMachines.keys.toList().forEach { key ->
                knownMachines[key]?.let { knownMachines[key] = it.copy(alive = key in reachableDevices) }
            }
            machines.forEach { discovered ->
                val machine = discovered.copy(alive = true)
                val key = deviceKey(machine)
                if (key in removedDuringScan) return@forEach
                val previous = knownMachines[key]
                if (previous != null && previous.address != machine.address) {
                    pairedTokens.remove(previous.address)?.let { token ->
                        preferences.edit().remove(previous.address).putString(machine.address, token).apply()
                        pairedTokens[machine.address] = token
                    }
                }
                knownMachines[key] = machine
            }
            saveKnownMachines(preferences, knownMachines)
            DiscoveryState.Found(machines).also {
                knownMachines.values.filter { machine -> machine.alive }.forEach { machine ->
                    val token = pairedTokens[machine.address] ?: return@forEach
                    try {
                        commandNames[machine.address] = withContext(Dispatchers.IO) {
                            getCommandNames(machine, token)
                        }
                        if (deviceKey(machine) !in knownMachines) commandNames.remove(machine.address)
                    } catch (_: Exception) {
                        commandNames.remove(machine.address)
                    }
                }
            }
        } catch (error: Exception) {
            knownMachines.keys.toList().forEach { key ->
                knownMachines[key]?.let { knownMachines[key] = it.copy(alive = false) }
            }
            DiscoveryState.Failed(error.localizedMessage ?: "Could not scan this network.")
        }
    }

    val pairedMachines = knownMachines.values
        .filter { pairedTokens.containsKey(it.address) }
        .sortedBy { it.name }
    val otherMachines = knownMachines.values
        .filterNot { pairedTokens.containsKey(it.address) }
        .sortedBy { it.name }
    val scanning = state is DiscoveryState.CheckingPaired || state is DiscoveryState.Searching
    val selectedMachine = selectedDeviceKey?.let(knownMachines::get)

    BackHandler(enabled = selectedMachine != null) { selectedDeviceKey = null }

    LaunchedEffect(selectedDeviceKey, detailRefreshKey) {
        wakeStatus = null
        val key = selectedDeviceKey ?: return@LaunchedEffect
        val machine = knownMachines[key] ?: return@LaunchedEffect
        if (!hasLanPermission) return@LaunchedEffect
        refreshingDetails = true
        commandErrors.remove(machine.address)
        try {
            val result = withContext(Dispatchers.IO) {
                refreshMachine(machine, pairedTokens[machine.address])
            }
            val current = knownMachines[key] ?: return@LaunchedEffect
            knownMachines[key] = current.copy(alive = result.alive)
            commandNames[machine.address] = result.commands
            result.error?.let { commandErrors[machine.address] = it }
        } finally {
            refreshingDetails = false
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Surface(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Nixdeck",
                        modifier = Modifier.align(Alignment.Center).padding(vertical = 16.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (selectedMachine != null) {
                        TextButton(
                            modifier = Modifier.align(Alignment.CenterStart),
                            onClick = { selectedDeviceKey = null },
                        ) { Text("← Back") }
                    }
                }
            }
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(contentPadding),
        ) {
            if (scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (selectedMachine != null) {
                PullToRefreshBox(
                    isRefreshing = refreshingDetails,
                    onRefresh = { if (!refreshingDetails) detailRefreshKey++ },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            Text(selectedMachine.name, style = MaterialTheme.typography.titleLarge)
                        }
                        item {
                            MachineCard(
                                machine = selectedMachine,
                                paired = pairedTokens.containsKey(selectedMachine.address),
                                commands = commandNames[selectedMachine.address].orEmpty(),
                                runningCommand = runningCommands[selectedMachine.address],
                                error = commandErrors[selectedMachine.address],
                                refreshing = refreshingDetails,
                                onRun = { command -> runCommand(selectedMachine, command) },
                            )
                        }
                    }
                }
                if (!selectedMachine.alive && selectedMachine.macAddress.isValidMacAddress()) {
                    Button(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                        enabled = wakingDeviceKey != deviceKey(selectedMachine),
                        onClick = { wakeMachine(selectedMachine) },
                    ) {
                        Text(
                            if (wakingDeviceKey == deviceKey(selectedMachine)) "Sending…" else "Wake device",
                        )
                    }
                }
                wakeStatus?.let { message ->
                    Text(
                        message,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!pairedTokens.containsKey(selectedMachine.address) && selectedMachine.alive) {
                    Button(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                        onClick = { openPairing(selectedMachine) },
                    ) {
                        Text("Pair")
                    }
                }
                TextButton(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    onClick = { removeMachine(selectedMachine) },
                ) { Text("Remove device", color = MaterialTheme.colorScheme.error) }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 24.dp,
                        vertical = 16.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (pairedMachines.isNotEmpty()) {
                        item {
                            Text("Paired devices", style = MaterialTheme.typography.titleMedium)
                        }
                        items(pairedMachines, key = { deviceKey(it) }) { machine ->
                            DeviceListCard(machine, paired = true) {
                                selectedDeviceKey = deviceKey(machine)
                            }
                        }
                        item {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Text("Network scan", style = MaterialTheme.typography.titleMedium)
                            when (val current = state) {
                                DiscoveryState.CheckingPaired -> Text("Checking paired devices…")
                                DiscoveryState.Searching -> Text("Searching for Nixdeck devices…")
                                is DiscoveryState.Failed -> Text(current.message)
                                is DiscoveryState.Found -> Text("${current.machines.count { it.alive }} device(s) online")
                            }
                        }
                        item {
                            Text("Other devices", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    items(otherMachines, key = { deviceKey(it) }) { machine ->
                        DeviceListCard(machine, paired = false) {
                            selectedDeviceKey = deviceKey(machine)
                        }
                    }
                }
            }
            if (selectedMachine == null) {
                Button(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 37 && !hasLanPermission) {
                            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        } else {
                            refreshKey++
                        }
                    },
                ) {
                    Text(if (hasLanPermission) "Scan again" else "Allow local network access")
                }
            }
        }
    }

    pairingMachine?.let { machine ->
        AlertDialog(
            onDismissRequest = { if (!pairingInProgress) pairingMachine = null },
            title = { Text("Pair with ${machine.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the six-digit code shown in the Linux service terminal.")
                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                        label = { Text("Pairing code") },
                        singleLine = true,
                    )
                    pairingError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pairingCode.length == 6 && !pairingInProgress,
                    onClick = {
                        pairingInProgress = true
                        pairingError = null
                        scope.launch {
                            try {
                                val token = withContext(Dispatchers.IO) { pairWithMachine(machine, pairingCode) }
                                preferences.edit().putString(machine.address, token).apply()
                                pairedTokens[machine.address] = token
                                knownMachines[deviceKey(machine)] = machine
                                saveKnownMachines(preferences, knownMachines)
                                val names = withContext(Dispatchers.IO) { getCommandNames(machine, token) }
                                commandNames[machine.address] = names
                                pairingMachine = null
                            } catch (error: Exception) {
                                pairingError = error.message ?: "Pairing failed. Check the code and try again."
                            }
                            pairingInProgress = false
                        }
                    },
                ) {
                    if (pairingInProgress) CircularProgressIndicator()
                    else Text("Pair")
                }
            },
            dismissButton = {
                TextButton(enabled = !pairingInProgress, onClick = { pairingMachine = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun MachineCard(
    machine: NixdeckMachine,
    paired: Boolean,
    commands: List<String>,
    runningCommand: String?,
    error: String?,
    refreshing: Boolean,
    onRun: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(machine.name, style = MaterialTheme.typography.titleMedium)
            Text("${machine.hostname} · ${machine.address}:${machine.port}", style = MaterialTheme.typography.bodyMedium)
            Text("${if (machine.alive) "Online" else "Offline"} · MAC ${machine.macAddress}",
                color = if (machine.alive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (paired) {
                Text("Paired", color = MaterialTheme.colorScheme.primary)
                if (machine.alive) {
                    Text(
                        if (refreshing) "Loading commands…"
                        else if (commands.isEmpty()) "No commands configured" else "Available commands",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    commands.forEach { name ->
                        Button(enabled = runningCommand == null && !refreshing, onClick = { onRun(name) }) {
                            Text(if (runningCommand == name) "Running…" else name)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } else if (machine.alive) {
                Text("Pair with this device to view and run its commands.")
            }
        }
    }
}

@Composable
private fun DeviceListCard(machine: NixdeckMachine, paired: Boolean, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    machine.name,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (machine.alive) "Online" else "Offline",
                    color = if (machine.alive) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
                if (paired) Text("Paired", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall)
            }
            Text(
                "${machine.hostname} · ${machine.address} · ${machine.macAddress}",
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                fontSize = 10.sp,
            )
        }
    }
}

private fun pairWithMachine(machine: NixdeckMachine, code: String): String {
    val response = sendJsonRequest(machine, "/pair", JSONObject().put("code", code).toString())
    return JSONObject(response).getString("token")
}

private fun String.isValidMacAddress(): Boolean =
    matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$"))

private fun sendWakeOnLan(macAddress: String) {
    require(macAddress.isValidMacAddress()) { "This device has no valid MAC address for Wake-on-LAN." }
    val macBytes = macAddress.split(":").map { it.toInt(16).toByte() }
    val packet = ByteArray(6 + 16 * macBytes.size)
    packet.fill(0xFF.toByte(), 0, 6)
    repeat(16) { repetition ->
        macBytes.forEachIndexed { index, byte -> packet[6 + repetition * macBytes.size + index] = byte }
    }
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.send(
            DatagramPacket(
                packet,
                packet.size,
                InetAddress.getByName("255.255.255.255"),
                9,
            ),
        )
    }
}

private fun getCommandNames(machine: NixdeckMachine, token: String): List<String> {
    val connection = openConnection(machine, "/commands")
    connection.setRequestProperty("Authorization", "Bearer $token")
    return try {
        val response = readResponse(connection)
        val json = JSONObject(response)
        val array = json.getJSONArray("commands")
        List(array.length()) { index -> array.getString(index) }
    } finally {
        connection.disconnect()
    }
}

private data class MachineRefreshResult(
    val alive: Boolean,
    val commands: List<String> = emptyList(),
    val error: String? = null,
)

private fun refreshMachine(machine: NixdeckMachine, token: String?): MachineRefreshResult {
    val connection = openConnection(machine, "/commands")
    connection.readTimeout = 5_000
    token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
    return try {
        // An HTTP response confirms the service is reachable, even if pairing is required.
        val status = connection.responseCode
        if (token == null && status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            MachineRefreshResult(alive = true)
        } else {
            try {
                val array = JSONObject(readResponse(connection)).getJSONArray("commands")
                MachineRefreshResult(
                    alive = true,
                    commands = List(array.length()) { array.getString(it) },
                )
            } catch (error: Exception) {
                MachineRefreshResult(alive = true, error = error.message ?: "Could not load commands.")
            }
        }
    } catch (_: IOException) {
        MachineRefreshResult(alive = false)
    } finally {
        connection.disconnect()
    }
}

private fun runRemoteCommand(
    machine: NixdeckMachine,
    token: String,
    commandName: String,
) {
    val connection = openConnection(machine, "/run")
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Authorization", "Bearer $token")
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    try {
        val body = JSONObject().put("name", commandName).toString()
        connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        if (connection.responseCode !in 200..299) readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun unpairFromMachine(machine: NixdeckMachine, token: String) {
    val connection = openConnection(machine, "/pairing")
    connection.requestMethod = "DELETE"
    connection.setRequestProperty("Authorization", "Bearer $token")
    try {
        if (connection.responseCode !in 200..299) readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun sendJsonRequest(machine: NixdeckMachine, path: String, body: String): String {
    val connection = openConnection(machine, path)
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    return try {
        connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun openConnection(machine: NixdeckMachine, path: String): HttpURLConnection {
    val host = if (machine.address.contains(':')) "[${machine.address}]" else machine.address
    return (URL("http://$host:${machine.port}$path").openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        readTimeout = 35_000
    }
}

private fun readResponse(connection: HttpURLConnection): String {
    val status = connection.responseCode
    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    if (status !in 200..299) {
        val message = runCatching { JSONObject(body).optString("error") }.getOrNull()
        throw IOException(message?.takeIf { it.isNotBlank() } ?: "Server returned HTTP $status")
    }
    return body
}

private fun discoverMachines(): List<NixdeckMachine> {
    val found = linkedMapOf<String, NixdeckMachine>()
    DatagramSocket(null).use { socket ->
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(DISCOVERY_PORT))
        socket.soTimeout = 500
        val deadline = System.currentTimeMillis() + DISCOVERY_WINDOW_MS
        val buffer = ByteArray(2048)

        while (System.currentTimeMillis() < deadline) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                // Recheck the scan deadline.
                continue
            }
            try {
                val json = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                if (json.optString("protocol") != "nixdeck-discovery-v1") continue
                val address = packet.address.hostAddress ?: continue
                val hostname = json.optString("hostname", "linux")
                val machine = NixdeckMachine(
                    name = hostname,
                    hostname = hostname,
                    address = address,
                    port = json.optInt("port", 5832),
                    macAddress = json.optString("mac_address", "unknown"),
                )
                found[deviceKey(machine)] = machine
            } catch (_: Exception) {
                // Ignore unrelated or malformed packets on the discovery port.
            }
        }
    }
    return found.values.toList()
}

private fun deviceKey(machine: NixdeckMachine): String =
    machine.macAddress.takeIf { it.isNotBlank() && it != "unknown" } ?: machine.hostname.ifBlank { machine.address }

private fun saveKnownMachines(
    preferences: android.content.SharedPreferences,
    machines: Map<String, NixdeckMachine>,
) {
    val json = JSONObject()
    machines.forEach { (key, machine) ->
        json.put(key, JSONObject()
            .put("name", machine.name)
            .put("hostname", machine.hostname)
            .put("address", machine.address)
            .put("port", machine.port)
            .put("mac_address", machine.macAddress))
    }
    preferences.edit().putString("known_devices", json.toString()).apply()
}
