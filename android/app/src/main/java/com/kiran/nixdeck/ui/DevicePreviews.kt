package com.kiran.nixdeck.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.kiran.nixdeck.data.Device
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.ui.theme.NixdeckTheme

private val previewDevice = Device("studio-linux", "studio-linux", "192.168.1.42", macAddress = "AA:BB:CC:DD:EE:FF")

@Preview(name = "Device list", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DeviceListPreview() {
    NixdeckTheme {
        Surface {
            DevicesScreen(
                DevicesUiState(
                    loading = false, hasPermission = true,
                    devices = listOf(
                        DeviceUiState(previewDevice, paired = true, status = DeviceStatus.Online),
                        DeviceUiState(previewDevice.copy(name = "living-room", hostname = "living-room", address = "192.168.1.63", macAddress = "11:22:33:44:55:66"), status = DeviceStatus.Offline),
                    ),
                ), onOpenDevice = {}, onScan = {}, onRequestPermission = {},
            )
        }
    }
}

@Preview(name = "Device commands", showBackground = true, widthDp = 390, heightDp = 844)
@Preview(name = "Large text", showBackground = true, widthDp = 390, heightDp = 844, fontScale = 1.5f)
@Composable
private fun DeviceDetailPreview() {
    NixdeckTheme {
        Surface {
            DeviceDetailScreen(
                DeviceUiState(previewDevice, paired = true, status = DeviceStatus.Online, commands = listOf("Lock screen", "Suspend")),
                hasPermission = true, onRefresh = {}, onPair = {}, onRun = {}, onWake = {}, onRemove = {},
            )
        }
    }
}
