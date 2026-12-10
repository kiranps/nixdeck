package com.kiran.nixdeck.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.kiran.nixdeck.data.BatteryInfo
import com.kiran.nixdeck.data.BatteryStatus
import com.kiran.nixdeck.ui.theme.DeckMuted

@Composable
internal fun BatteryIndicator(battery: BatteryInfo) {
    val status = when (battery.status) {
        BatteryStatus.Charging -> " · Charging"
        BatteryStatus.Discharging -> " · Discharging"
        BatteryStatus.Full -> " · Full"
        BatteryStatus.NotCharging -> " · Not charging"
        BatteryStatus.Unknown -> ""
    }
    Text("Battery ${battery.percentage}%$status", color = DeckMuted, style = MaterialTheme.typography.bodyMedium)
}
