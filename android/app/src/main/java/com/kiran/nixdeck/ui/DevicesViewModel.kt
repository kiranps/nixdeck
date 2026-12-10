package com.kiran.nixdeck.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kiran.nixdeck.data.Device
import com.kiran.nixdeck.data.BatteryInfo
import com.kiran.nixdeck.data.DevicePowerState
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceRepository
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.data.SavedDevices
import com.kiran.nixdeck.data.TV_POWER_TOGGLE
import com.kiran.nixdeck.data.TV_REMOTE_KEYS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DeviceUiState(
    val device: Device,
    val paired: Boolean = false,
    val status: DeviceStatus = DeviceStatus.Unknown,
    val commands: List<String> = emptyList(),
    val refreshing: Boolean = false,
    val runningCommand: String? = null,
    val waking: Boolean = false,
    val checkedAt: Long? = null,
    val error: String? = null,
    val powerState: DevicePowerState = DevicePowerState.Unknown,
    val battery: BatteryInfo? = null,
)

data class PairingState(
    val deviceKey: String,
    val code: String = "",
    val submitting: Boolean = false,
    val error: String? = null,
)

data class DevicesUiState(
    val devices: List<DeviceUiState> = emptyList(),
    val loading: Boolean = true,
    val scanning: Boolean = false,
    val hasPermission: Boolean = false,
    val selectedKey: String? = null,
    val pairing: PairingState? = null,
    val scanError: String? = null,
    val message: String? = null,
) {
    val selectedDevice: DeviceUiState? get() = devices.find { it.device.key == selectedKey }
}

/** Owns operations across configuration changes; composables only render state and send actions. */
class DevicesViewModel(private val repository: DeviceRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(DevicesUiState())
    val state = mutableState.asStateFlow()
    private val tokens = mutableMapOf<String, String>()
    private val refreshJobs = mutableMapOf<String, Job>()
    private val refreshVersions = mutableMapOf<String, Long>()
    private var nextRefreshVersion = 0L
    private var rescanPending = false
    private val removedDuringScan = mutableListOf<Device>()
    private val saveMutex = Mutex()
    private var pairingRequestJob: Job? = null

    init {
        viewModelScope.launch {
            try {
                val saved = repository.load()
                tokens.putAll(saved.tokens)
                // Prefer the paired record when older app versions saved duplicate identities.
                saved.devices.sortedBy { it.tokenKey in tokens }.forEach(::mergeDevice)
                mutableState.update { it.copy(loading = false) }
                persist()
                if (state.value.hasPermission) scan()
            } catch (error: Exception) {
                error.rethrowCancellation()
                mutableState.update { it.copy(loading = false, scanError = "Could not load saved devices.") }
            }
        }
    }

    fun setPermission(granted: Boolean) {
        val changed = state.value.hasPermission != granted
        mutableState.update { it.copy(hasPermission = granted) }
        if (granted && changed && !state.value.loading) scan()
    }

    fun onForeground(granted: Boolean) {
        val alreadyGranted = state.value.hasPermission
        setPermission(granted)
        // Permission changes already trigger the initial scan once loading finishes.
        if (granted && alreadyGranted) refreshAndScan()
    }

    private fun refreshAndScan() {
        if (!state.value.hasPermission) return
        if (state.value.scanning) rescanPending = true else scan()
    }

    fun scan() {
        if (state.value.scanning || state.value.loading || !state.value.hasPermission) return
        rescanPending = false
        removedDuringScan.clear()
        mutableState.update { it.copy(scanning = true, scanError = null) }
        viewModelScope.launch {
            try {
                // Check saved devices while listening for broadcasts, so paired devices respond quickly.
                state.value.devices.forEach { refresh(it.device.key) }
                val discovered = repository.discover()
                discovered.filterNot { device -> removedDuringScan.any { it.matches(device) } }
                    .forEach { mergeDevice(it, discovered = true) }
                persist()
                state.value.devices.mapNotNull { refresh(it.device.key) }.forEach { it.join() }
            } catch (error: Exception) {
                error.rethrowCancellation()
                mutableState.update { it.copy(scanError = error.message ?: "Could not scan this network. Try again.") }
            } finally {
                mutableState.update { it.copy(scanning = false) }
                if (rescanPending) {
                    rescanPending = false
                    scan()
                }
            }
        }
    }

    fun openDevice(key: String) {
        mutableState.update { it.copy(selectedKey = key) }
        refresh(key)
    }

    fun goBack() {
        val returningToList = state.value.selectedKey != null
        mutableState.update { it.copy(selectedKey = null) }
        if (returningToList) refreshAndScan()
    }

    fun refreshSelected() {
        state.value.selectedKey?.let(::refresh)
    }

    private fun refresh(key: String): Job? {
        if (!state.value.hasPermission) return null
        refreshJobs[key]?.takeIf { it.isActive }?.let { return it }
        val entry = state.value.devices.find { it.device.key == key } ?: return null
        val token = tokens[entry.device.tokenKey]
        val version = ++nextRefreshVersion
        refreshVersions[key] = version
        updateDevice(key) { it.copy(refreshing = true, error = null) }
        return viewModelScope.launch {
            try {
                val result = repository.check(entry.device, token)
                updateDevice(key) { current ->
                    if (current.device.address != entry.device.address || refreshVersions[key] != version) current
                    else current.copy(
                        status = result.status, commands = result.commands, powerState = result.powerState, battery = result.battery,
                        error = result.error, checkedAt = System.currentTimeMillis(),
                    )
                }
            } catch (error: Exception) {
                error.rethrowCancellation()
                if (refreshVersions[key] == version) {
                    updateDevice(key) { it.copy(error = error.message ?: "Could not refresh this device.") }
                }
            } finally {
                if (refreshVersions[key] == version) updateDevice(key) { it.copy(refreshing = false) }
            }
        }.also { refreshJobs[key] = it }
    }

    fun showPairing() {
        val entry = state.value.selectedDevice ?: return
        if (entry.status != DeviceStatus.Online || !state.value.hasPermission || state.value.pairing != null) return
        pairingRequestJob?.cancel()
        mutableState.update { it.copy(pairing = PairingState(entry.device.key)) }
        if (entry.device.kind == DeviceKind.Computer) pairingRequestJob = viewModelScope.launch {
            try {
                repository.requestPairing(entry.device)
            } catch (error: Exception) {
                error.rethrowCancellation()
                mutableState.update { current ->
                    current.copy(pairing = current.pairing?.takeIf { it.deviceKey == entry.device.key }?.copy(
                        error = error.message ?: "Could not request a notification. Run nixdeck pair on the computer.",
                    ) ?: current.pairing)
                }
            }
        }
    }

    fun dismissPairing() {
        if (state.value.pairing?.submitting == true) return
        pairingRequestJob?.cancel()
        mutableState.update { it.copy(pairing = null) }
    }

    fun setPairingCode(code: String) {
        mutableState.update { current ->
            current.copy(pairing = current.pairing?.copy(
                code = code.filter { it in '0'..'9' }.take(6), error = null,
            ))
        }
    }

    fun pair() {
        val pairing = state.value.pairing ?: return
        if (pairing.submitting) return
        val entry = state.value.devices.find { it.device.key == pairing.deviceKey } ?: return
        if (!state.value.hasPermission || (entry.device.kind != DeviceKind.SamsungTv && pairing.code.length != 6)) return
        mutableState.update { it.copy(pairing = pairing.copy(submitting = true, error = null)) }
        viewModelScope.launch {
            try {
                val token = repository.pair(entry.device, pairing.code)
                tokens[entry.device.tokenKey] = token
                refreshJobs.remove(entry.device.key)?.cancel()
                updateDevice(entry.device.key) { it.copy(paired = true) }
                persist()
                mutableState.update { it.copy(pairing = null, message = "Paired with ${entry.device.name}.") }
                refresh(entry.device.key)
            } catch (error: Exception) {
                error.rethrowCancellation()
                mutableState.update { it.copy(pairing = pairing.copy(error = error.message ?: "Pairing failed. Try again.")) }
            }
        }
    }

    fun runCommand(command: String) {
        val entry = state.value.selectedDevice ?: return
        val token = tokens[entry.device.tokenKey] ?: return
        val allowed = if (entry.device.kind == DeviceKind.SamsungTv) {
            command == TV_POWER_TOGGLE || (entry.status == DeviceStatus.Online && command in TV_REMOTE_KEYS)
        } else entry.status == DeviceStatus.Online && command in entry.commands
        if (!state.value.hasPermission || !allowed || entry.refreshing || entry.runningCommand != null || entry.waking) return
        val key = entry.device.key
        updateDevice(key) { it.copy(runningCommand = command, error = null) }
        viewModelScope.launch {
            try {
                repository.run(entry.device, token, command)
                if (entry.device.kind == DeviceKind.SamsungTv && command == TV_POWER_TOGGLE) {
                    delay(2_000)
                    refresh(key)?.join()
                }
                if (entry.device.kind != DeviceKind.SamsungTv || command == TV_POWER_TOGGLE) {
                    mutableState.update { it.copy(message = if (entry.device.kind == DeviceKind.SamsungTv) "$command signal sent." else "$command completed.") }
                }
            } catch (error: Exception) {
                error.rethrowCancellation()
                updateDevice(key) { it.copy(error = error.message ?: "Could not run command.") }
            } finally {
                updateDevice(key) { it.copy(runningCommand = null) }
            }
        }
    }

    fun wakeDevice() {
        val entry = state.value.selectedDevice ?: return
        if (entry.device.kind == DeviceKind.SamsungTv || !state.value.hasPermission || !entry.device.canWake || entry.waking || entry.runningCommand != null) return
        val key = entry.device.key
        updateDevice(key) { it.copy(waking = true, error = null) }
        viewModelScope.launch {
            try {
                repository.wake(entry.device)
                mutableState.update { it.copy(message = "Wake signal sent. Refresh in a moment to check the device.") }
            } catch (error: Exception) {
                error.rethrowCancellation()
                updateDevice(key) { it.copy(error = error.message ?: "Could not send wake signal.") }
            } finally {
                updateDevice(key) { it.copy(waking = false) }
            }
        }
    }

    fun removeDevice() {
        val entry = state.value.selectedDevice ?: return
        val key = entry.device.key
        val token = tokens.remove(entry.device.tokenKey)
        removedDuringScan.add(entry.device)
        refreshVersions.remove(key)
        refreshJobs.remove(key)?.cancel()
        mutableState.update { current -> current.copy(
            devices = current.devices.filterNot { it.device.key == key },
            selectedKey = null, pairing = null, message = "${entry.device.name} removed.",
        ) }
        persist()
        if (token != null && entry.status == DeviceStatus.Online) {
            viewModelScope.launch {
                try {
                    repository.revoke(entry.device, token)
                } catch (error: Exception) {
                    error.rethrowCancellation()
                    // Removing a local device must not depend on its current reachability.
                }
            }
        }
    }

    fun dismissMessage() { mutableState.update { it.copy(message = null) } }

    private fun mergeDevice(device: Device, discovered: Boolean = false) {
        val matches = state.value.devices.filter { it.device.matches(device) }
        val previous = matches.find { it.paired } ?: matches.firstOrNull()
        // Keep known MAC metadata if a later announcement omits it.
        val withMac = if (!device.canWake && previous?.device?.canWake == true) {
            device.copy(macAddress = previous.device.macAddress)
        } else device
        val merged = if (withMac.deviceId.isBlank() && previous != null) {
            withMac.copy(deviceId = previous.device.deviceId)
        } else withMac
        val oldKeys = matches.map { it.device.key }.toSet()
        val token = tokens[merged.tokenKey] ?: matches.firstNotNullOfOrNull { tokens[it.device.tokenKey] }
        matches.forEach { entry ->
            if (entry.device.key != merged.key || entry.device.address != merged.address) {
                refreshVersions.remove(entry.device.key)
                refreshJobs.remove(entry.device.key)?.cancel()
            }
            if (entry.device.tokenKey != merged.tokenKey) tokens.remove(entry.device.tokenKey)
        }
        if (token != null) tokens[merged.tokenKey] = token
        mutableState.update { current ->
            val entry = (previous ?: DeviceUiState(merged)).copy(
                device = merged,
                paired = token != null,
                status = if (discovered) DeviceStatus.Online else previous?.status ?: DeviceStatus.Unknown,
                refreshing = refreshJobs[merged.key]?.isActive == true,
            )
            current.copy(
                devices = (current.devices.filterNot { it.device.key in oldKeys } + entry)
                    .sortedBy { it.device.name.lowercase() },
                selectedKey = if (current.selectedKey in oldKeys) merged.key else current.selectedKey,
                pairing = current.pairing?.let {
                    if (it.deviceKey in oldKeys) it.copy(deviceKey = merged.key) else it
                },
            )
        }
    }

    private fun updateDevice(key: String, transform: (DeviceUiState) -> DeviceUiState) {
        mutableState.update { current -> current.copy(
            devices = current.devices.map { if (it.device.key == key) transform(it) else it },
        ) }
    }

    private fun persist() {
        val saved = SavedDevices(state.value.devices.map { it.device }, tokens.toMap())
        viewModelScope.launch {
            saveMutex.withLock {
                try { repository.save(saved) }
                catch (error: Exception) {
                    error.rethrowCancellation()
                    mutableState.update { it.copy(message = "Could not save devices. Try again.") }
                }
            }
        }
    }
}

private fun Exception.rethrowCancellation() {
    if (this is CancellationException) throw this
}
