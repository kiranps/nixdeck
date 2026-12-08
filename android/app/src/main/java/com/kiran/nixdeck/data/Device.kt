package com.kiran.nixdeck.data

data class Device(
    val name: String,
    val hostname: String,
    val address: String,
    val port: Int = 5832,
    val macAddress: String = "unknown",
) {
    val key: String
        get() = macAddress.takeIf { it.isNotBlank() && it != "unknown" }
            ?: hostname.ifBlank { address }

    val canWake: Boolean
        get() = macAddress.matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$"))

    val endpoint: String
        get() = "${if (address.contains(':')) "[$address]" else address}:$port"
}

enum class DeviceStatus { Unknown, Online, Offline }

data class DeviceCheck(
    val status: DeviceStatus,
    val commands: List<String> = emptyList(),
    val error: String? = null,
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
    suspend fun pair(device: Device, code: String): String
    suspend fun run(device: Device, token: String, command: String)
    suspend fun revoke(device: Device, token: String)
    suspend fun wake(device: Device)
}
