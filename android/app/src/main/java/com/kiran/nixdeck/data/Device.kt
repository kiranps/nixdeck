package com.kiran.nixdeck.data

enum class DeviceKind { Computer, SamsungTv }

data class Device(
    val name: String,
    val hostname: String,
    val address: String,
    val port: Int = 5832,
    val macAddress: String = "unknown",
    val deviceId: String = "",
    val kind: DeviceKind = DeviceKind.Computer,
) {
    val key: String
        get() {
            val identity = deviceId.takeIf { it.isNotBlank() }?.let { "id:$it" }
                ?: macAddress.takeIf { canWake }?.lowercase()
                ?: hostname.ifBlank { address }
            return if (kind == DeviceKind.SamsungTv) "samsung:$identity" else identity
        }

    /** Stable service IDs take precedence; older saved entries migrate on discovery. */
    fun matches(other: Device): Boolean {
        if (kind != other.kind) return false
        if (deviceId.isNotBlank() && other.deviceId.isNotBlank()) return deviceId == other.deviceId
        return key == other.key || endpoint == other.endpoint ||
            (canWake && other.canWake && macAddress.equals(other.macAddress, ignoreCase = true)) ||
            ((deviceId.isNotBlank() || other.deviceId.isNotBlank()) &&
                hostname.isNotBlank() && hostname == other.hostname) ||
            ((!canWake || !other.canWake) && hostname.isNotBlank() && hostname == other.hostname)
    }

    val tokenKey: String get() = if (kind == DeviceKind.SamsungTv) key else address

    val canWake: Boolean
        get() = macAddress.matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$"))

    val endpoint: String
        get() = "${if (address.contains(':')) "[$address]" else address}:$port"
}

enum class DeviceStatus { Unknown, Online, Standby, Offline }

enum class DevicePowerState { Unknown, On, Standby }

enum class BatteryStatus { Unknown, Charging, Discharging, Full, NotCharging }

data class BatteryInfo(val percentage: Int, val status: BatteryStatus = BatteryStatus.Unknown) {
    init { require(percentage in 0..100) }
}

data class DeviceCheck(
    val status: DeviceStatus,
    val commands: List<String> = emptyList(),
    val error: String? = null,
    val powerState: DevicePowerState = DevicePowerState.Unknown,
    val battery: BatteryInfo? = null,
)

data class SavedDevices(
    val devices: List<Device> = emptyList(),
    val tokens: Map<String, String> = emptyMap(),
)

interface DeviceRepository {
    suspend fun load(): SavedDevices
    suspend fun save(saved: SavedDevices)
    suspend fun discover(): List<Device>
    suspend fun check(device: Device, token: String?): DeviceCheck
    suspend fun requestPairing(device: Device)
    suspend fun pair(device: Device, code: String): String
    suspend fun run(device: Device, token: String, command: String)
    suspend fun revoke(device: Device, token: String)
    suspend fun wake(device: Device)
}
