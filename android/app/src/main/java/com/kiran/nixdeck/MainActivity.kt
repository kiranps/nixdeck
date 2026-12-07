package com.kiran.nixdeck

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.kiran.nixdeck.ui.theme.NixdeckTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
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
)

private sealed interface DiscoveryState {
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
private fun NixdeckDiscoveryScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = remember { context.getSharedPreferences("paired_devices", 0) }
    val pairedTokens = remember {
        mutableStateMapOf<String, String>().apply {
            preferences.all.forEach { (host, token) -> if (token is String) put(host, token) }
        }
    }
    val commandNames = remember { mutableStateMapOf<String, List<String>>() }
    val commandErrors = remember { mutableStateMapOf<String, String>() }
    val runningCommands = remember { mutableStateMapOf<String, String>() }
    var refreshKey by remember { mutableStateOf(0) }
    var unpairingHost by remember { mutableStateOf<String?>(null) }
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
            if (hasLanPermission) DiscoveryState.Searching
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

    LaunchedEffect(refreshKey) {
        if (!hasLanPermission) return@LaunchedEffect
        state = DiscoveryState.Searching
        state = try {
            val machines = withContext(Dispatchers.IO) { discoverMachines() }
            DiscoveryState.Found(machines).also {
                machines.forEach { machine ->
                    val token = pairedTokens[machine.address] ?: return@forEach
                    try {
                        commandNames[machine.address] = withContext(Dispatchers.IO) {
                            getCommandNames(machine, token)
                        }
                    } catch (_: Exception) {
                        commandNames.remove(machine.address)
                    }
                }
            }
        } catch (error: Exception) {
            DiscoveryState.Failed(error.localizedMessage ?: "Could not scan this network.")
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Nixdeck", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Computers running Nixdeck on your Wi-Fi network",
                style = MaterialTheme.typography.bodyLarge,
            )
            when (val current = state) {
                DiscoveryState.Searching -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Searching for five seconds…")
                }
                is DiscoveryState.Failed -> Text(current.message)
                is DiscoveryState.Found -> {
                    if (current.machines.isEmpty()) {
                        Text("No Nixdeck computers found. Check that both devices are on the same Wi-Fi network.")
                    } else {
                        Text("Found ${current.machines.size} computer${if (current.machines.size == 1) "" else "s"}")
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(current.machines, key = { it.address }) { machine ->
                                MachineCard(
                                    machine = machine,
                                    paired = pairedTokens.containsKey(machine.address),
                                    commands = commandNames[machine.address].orEmpty(),
                                    runningCommand = runningCommands[machine.address],
                                    error = commandErrors[machine.address],
                                    unpairing = unpairingHost == machine.address,
                                    onPair = {
                                        pairingCode = ""
                                        pairingError = null
                                        pairingMachine = machine
                                    },
                                    onRun = { commandName ->
                                        val token = pairedTokens[machine.address]
                                        if (token != null && machine.address !in runningCommands) {
                                            runningCommands[machine.address] = commandName
                                            commandErrors.remove(machine.address)
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        runRemoteCommand(machine, token, commandName)
                                                    }
                                                } catch (error: Exception) {
                                                    commandErrors[machine.address] = error.message ?: "Could not run command."
                                                } finally {
                                                    runningCommands.remove(machine.address)
                                                }
                                            }
                                        }
                                    },
                                    onUnpair = {
                                        val token = pairedTokens[machine.address]
                                        if (token != null && unpairingHost == null) {
                                            unpairingHost = machine.address
                                            commandErrors.remove(machine.address)
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        unpairFromMachine(machine, token)
                                                    }
                                                    preferences.edit().remove(machine.address).apply()
                                                    pairedTokens.remove(machine.address)
                                                    commandNames.remove(machine.address)
                                                } catch (error: Exception) {
                                                    commandErrors[machine.address] = error.message ?: "Could not unpair from Linux."
                                                } finally {
                                                    unpairingHost = null
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 37 && !hasLanPermission) {
                    permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                } else {
                    refreshKey++
                }
            }) {
                Text(if (hasLanPermission) "Scan again" else "Allow local network access")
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
    unpairing: Boolean,
    onPair: () -> Unit,
    onRun: (String) -> Unit,
    onUnpair: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(machine.name, style = MaterialTheme.typography.titleMedium)
            Text("${machine.hostname} · ${machine.address}:${machine.port}", style = MaterialTheme.typography.bodyMedium)
            if (paired) {
                Text("Paired", color = MaterialTheme.colorScheme.primary)
                Text(if (commands.isEmpty()) "No commands configured" else "Available commands", style = MaterialTheme.typography.titleSmall)
                commands.forEach { name ->
                    Button(enabled = runningCommand == null, onClick = { onRun(name) }) {
                        Text(if (runningCommand == name) "Running…" else name)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(enabled = !unpairing, onClick = onUnpair) {
                    Text(if (unpairing) "Unpairing…" else "Unpair")
                }
            } else {
                Button(onClick = onPair) { Text("Pair") }
            }
        }
    }
}

private fun pairWithMachine(machine: NixdeckMachine, code: String): String {
    val response = sendJsonRequest(machine, "/pair", JSONObject().put("code", code).toString())
    return JSONObject(response).getString("token")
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
                found[address] = NixdeckMachine(
                    name = json.optString("name", "Nixdeck computer"),
                    hostname = json.optString("hostname", "linux"),
                    address = address,
                    port = json.optInt("port", 5832),
                )
            } catch (_: Exception) {
                // Ignore unrelated or malformed packets on the discovery port.
            }
        }
    }
    return found.values.toList()
}
