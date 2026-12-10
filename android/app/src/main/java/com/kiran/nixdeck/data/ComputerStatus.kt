package com.kiran.nixdeck.data

import org.json.JSONObject

/** Battery metadata is optional so older services and desktops remain compatible. */
internal fun parseComputerCheck(json: JSONObject): DeviceCheck {
    val commands = json.getJSONArray("commands")
    val value = json.optJSONObject("battery")
    val percentage = (value?.opt("percentage") as? Number)?.toDouble()
    val battery = if (value != null && percentage != null && percentage.isFinite() && percentage in 0.0..100.0 && percentage % 1.0 == 0.0) {
        BatteryInfo(percentage.toInt(), when (value.optString("status").lowercase()) {
            "charging" -> BatteryStatus.Charging
            "discharging" -> BatteryStatus.Discharging
            "full" -> BatteryStatus.Full
            "not_charging" -> BatteryStatus.NotCharging
            else -> BatteryStatus.Unknown
        })
    } else null
    return DeviceCheck(
        status = DeviceStatus.Online,
        commands = List(commands.length()) { commands.getString(it) },
        battery = battery,
    )
}
