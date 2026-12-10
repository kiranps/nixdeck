package com.kiran.nixdeck.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.ui.components.DeckButton
import com.kiran.nixdeck.ui.components.DeckIcons
import com.kiran.nixdeck.ui.theme.DeckBackground
import com.kiran.nixdeck.ui.theme.DeckBorder
import com.kiran.nixdeck.ui.theme.DeckViolet

@Composable
fun NixdeckApp(viewModel: DevicesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        viewModel.setPermission(granted)
    }
    val requestPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 37) {
            if (permissionDenied && !ActivityCompat.shouldShowRequestPermissionRationale(
                    context as Activity, Manifest.permission.ACCESS_LOCAL_NETWORK,
                )) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            } else permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHost.showSnackbar(it)
            viewModel.dismissMessage()
        }
    }
    BackHandler(enabled = state.selectedKey != null && state.pairing == null, onBack = viewModel::goBack)

    Scaffold(
        containerColor = DeckBackground,
        topBar = {
            Column(Modifier.background(DeckBackground).statusBarsPadding()) {
                Box(Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                    Row(
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(12.dp).background(DeckViolet))
                        Text("NIXDECK", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (state.selectedKey != null) {
                        IconButton(onClick = viewModel::goBack, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                            Icon(DeckIcons.Back, contentDescription = "Back to devices")
                        }
                        IconButton(
                            onClick = { if (state.hasPermission) viewModel.refreshSelected() else requestPermission() },
                            enabled = state.selectedDevice?.refreshing != true,
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                        ) { Icon(DeckIcons.Refresh, contentDescription = "Refresh device") }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = DeckBorder)
            }
        },
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            if (state.selectedKey == null) {
                Column(Modifier.fillMaxWidth().background(DeckBackground).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    DeckButton(
                        text = when {
                            !state.hasPermission -> "Allow local network access"
                            state.scanning -> "Scanning your network…"
                            else -> "Scan for devices"
                        },
                        onClick = { if (state.hasPermission) viewModel.scan() else requestPermission() },
                        icon = DeckIcons.Refresh,
                        loading = state.scanning,
                        enabled = !state.loading,
                        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val selected = state.selectedDevice
            if (selected == null) {
                DevicesScreen(
                    state = state,
                    onOpenDevice = viewModel::openDevice,
                    onScan = viewModel::scan,
                    onRequestPermission = requestPermission,
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                )
            } else {
                DeviceDetailScreen(
                    entry = selected,
                    hasPermission = state.hasPermission,
                    onRefresh = { if (state.hasPermission) viewModel.refreshSelected() else requestPermission() },
                    onPair = viewModel::showPairing,
                    onRun = viewModel::runCommand,
                    onWake = viewModel::wakeDevice,
                    onRemove = viewModel::removeDevice,
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                )
            }
        }
    }
    state.pairing?.let { pairing ->
        val device = state.devices.find { it.device.key == pairing.deviceKey }?.device
        if (device != null) PairingDialog(
            name = device.name,
            television = device.kind == DeviceKind.SamsungTv,
            state = pairing,
            onCodeChange = viewModel::setPairingCode,
            onConfirm = viewModel::pair,
            onDismiss = viewModel::dismissPairing,
        )
    }
}
