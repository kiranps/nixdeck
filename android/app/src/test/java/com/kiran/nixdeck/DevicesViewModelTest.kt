package com.kiran.nixdeck

import androidx.lifecycle.ViewModelStore
import com.kiran.nixdeck.data.Device
import com.kiran.nixdeck.data.BatteryInfo
import com.kiran.nixdeck.data.BatteryStatus
import com.kiran.nixdeck.data.DevicePowerState
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceCheck
import com.kiran.nixdeck.data.DeviceRepository
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.data.SavedDevices
import com.kiran.nixdeck.ui.DevicesViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DevicesViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val device = Device("workstation", "workstation", "192.168.1.42", macAddress = "AA:BB:CC:DD:EE:FF")

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private fun model(repository: FakeRepository): DevicesViewModel =
        DevicesViewModel(repository).also { store.put("devices", it) }

    @Test fun savedDevicesStartUncheckedAndWaitForPermission() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        val model = model(repository)
        advanceUntilIdle()

        assertFalse(model.state.value.loading)
        assertEquals(DeviceStatus.Unknown, model.state.value.devices.single().status)
        assertTrue(model.state.value.devices.single().paired)
        assertEquals(0, repository.discoveryCalls)
        assertTrue(repository.checkTokens.isEmpty())
    }

    @Test fun openingAndRefreshingDetailsReloadsStatusAndCommands() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        repository.result = DeviceCheck(DeviceStatus.Online, listOf("Lock"))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        assertEquals(listOf("Lock"), model.state.value.selectedDevice?.commands)

        repository.result = DeviceCheck(DeviceStatus.Online, listOf("Suspend", "Lock"))
        model.refreshSelected()
        advanceUntilIdle()
        assertEquals(listOf("Suspend", "Lock"), model.state.value.selectedDevice?.commands)
        assertTrue(repository.checkTokens.all { it == "token" })

        repository.result = DeviceCheck(DeviceStatus.Offline)
        model.refreshSelected()
        advanceUntilIdle()
        assertEquals(DeviceStatus.Offline, model.state.value.selectedDevice?.status)
        assertTrue(model.state.value.selectedDevice!!.commands.isEmpty())
        assertFalse(model.state.value.selectedDevice!!.refreshing)
    }

    @Test fun removingOfflineDevicePersistsRemovalWithoutRevocation() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        repository.result = DeviceCheck(DeviceStatus.Offline)
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        model.removeDevice()
        advanceUntilIdle()

        assertTrue(model.state.value.devices.isEmpty())
        assertNull(model.state.value.selectedKey)
        assertTrue(repository.saved.devices.isEmpty())
        assertTrue(repository.saved.tokens.isEmpty())
        assertEquals(0, repository.revocations)
    }

    @Test fun scanCannotReintroduceDeviceRemovedWhileDiscoveryIsRunning() = runTest {
        val discovery = CompletableDeferred<List<Device>>()
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        repository.discovery = { discovery.await() }
        val model = model(repository)
        model.setPermission(true)
        runCurrent()
        model.openDevice(device.key)
        model.removeDevice()
        discovery.complete(listOf(device))
        advanceUntilIdle()

        assertTrue(model.state.value.devices.isEmpty())
        assertTrue(repository.saved.devices.isEmpty())
        assertFalse(model.state.value.scanning)
    }

    @Test fun addressChangesMigratePairingAndUseNewAddress() = runTest {
        val moved = device.copy(address = "192.168.1.90")
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        repository.discovery = { listOf(moved) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()

        assertEquals(moved.address, model.state.value.devices.single().device.address)
        assertTrue(model.state.value.devices.single().paired)
        assertEquals(mapOf(moved.address to "token"), repository.saved.tokens)
        assertEquals("token", repository.checkTokens.last())
        assertEquals(moved.address, repository.checkAddresses.last())
    }

    @Test fun changedMacAtSameEndpointReplacesSavedDeviceAndKeepsSelectionAndPairing() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        val rediscovered = device.copy(macAddress = "11:22:33:44:55:66")
        repository.discovery = { listOf(rediscovered) }
        model.scan()
        advanceUntilIdle()

        assertEquals(rediscovered, model.state.value.devices.single().device)
        assertEquals(rediscovered.key, model.state.value.selectedKey)
        assertTrue(model.state.value.selectedDevice!!.paired)
        assertEquals(listOf(rediscovered), repository.saved.devices)
        assertEquals(mapOf(device.address to "token"), repository.saved.tokens)
    }

    @Test fun learningMacAtNewAddressMergesLegacyDeviceAndMigratesPairing() = runTest {
        val legacy = device.copy(macAddress = "unknown")
        val moved = device.copy(address = "192.168.1.90")
        val repository = FakeRepository(SavedDevices(listOf(legacy), mapOf(legacy.address to "token")))
        repository.discovery = { listOf(moved) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()

        assertEquals(moved, model.state.value.devices.single().device)
        assertTrue(model.state.value.devices.single().paired)
        assertEquals(mapOf(moved.address to "token"), repository.saved.tokens)
        assertEquals("token", repository.checkTokens.last())
    }

    @Test fun savedDuplicatesAreMergedBeforeScanningAndRemainMergedAfterRestart() = runTest {
        val legacy = device.copy(address = "192.168.1.20", macAddress = "unknown")
        val repository = FakeRepository(SavedDevices(listOf(legacy, device), mapOf(device.address to "token")))
        val model = model(repository)
        advanceUntilIdle()

        assertEquals(device, model.state.value.devices.single().device)
        assertTrue(model.state.value.devices.single().paired)
        assertEquals(listOf(device), repository.saved.devices)
        val restarted = model(repository)
        advanceUntilIdle()
        assertEquals(device, restarted.state.value.devices.single().device)
        assertTrue(restarted.state.value.devices.single().paired)
    }

    @Test fun discoveryWithoutMacPreservesKnownMacAndWakeSupport() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        repository.discovery = { listOf(device.copy(macAddress = "unknown")) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()

        assertEquals(device, model.state.value.devices.single().device)
        assertTrue(model.state.value.devices.single().device.canWake)
    }

    @Test fun repeatedAnnouncementsMergeButDistinctMachinesKeepSeparateRows() = runTest {
        val other = device.copy(address = "192.168.1.90", macAddress = "11:22:33:44:55:66")
        val repository = FakeRepository(SavedDevices())
        repository.discovery = { listOf(
            device.copy(macAddress = "unknown"), device,
            device.copy(macAddress = device.macAddress.lowercase()), other,
        ) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()

        assertEquals(setOf(device.key, other.key), model.state.value.devices.map { it.device.key }.toSet())
        assertEquals(2, model.state.value.devices.size)
        assertEquals(2, repository.saved.devices.size)
    }

    @Test fun removedDeviceCannotReturnWithDifferentMacDuringScan() = runTest {
        val discovery = CompletableDeferred<List<Device>>()
        val repository = FakeRepository(SavedDevices(listOf(device)))
        repository.discovery = { discovery.await() }
        val model = model(repository)
        model.setPermission(true)
        runCurrent()
        model.openDevice(device.key)
        model.removeDevice()
        discovery.complete(listOf(device.copy(macAddress = "11:22:33:44:55:66")))
        advanceUntilIdle()

        assertTrue(model.state.value.devices.isEmpty())
        assertTrue(repository.saved.devices.isEmpty())
    }

    @Test fun networkChangesAndRestartsKeepOnePairedDevice() = runTest {
        val original = device.copy(deviceId = "persistent-installation")
        val repository = FakeRepository(SavedDevices(listOf(original), mapOf(original.address to "token")))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(original.key)

        val moved = original.copy(address = "10.20.30.40", macAddress = "11:22:33:44:55:66", hostname = "renamed")
        repository.discovery = { listOf(moved) }
        model.scan()
        advanceUntilIdle()

        assertEquals(moved, model.state.value.devices.single().device)
        assertEquals(moved, model.state.value.selectedDevice?.device)
        assertTrue(model.state.value.selectedDevice!!.paired)
        assertEquals(mapOf(moved.address to "token"), repository.saved.tokens)
        assertEquals(moved.address, repository.checkAddresses.last())
        assertEquals("token", repository.checkTokens.last())

        val restarted = model(repository)
        restarted.setPermission(true)
        repository.discovery = { listOf(original) }
        advanceUntilIdle()
        assertEquals(original, restarted.state.value.devices.single().device)
        assertTrue(restarted.state.value.devices.single().paired)
        assertEquals(mapOf(original.address to "token"), repository.saved.tokens)
    }

    @Test fun legacyDuplicatesMigrateToStableIdAfterNetworkAndMacChange() = runTest {
        val duplicate = device.copy(address = "192.168.1.90", macAddress = "11:22:33:44:55:66")
        val moved = device.copy(address = "10.0.0.42", macAddress = "22:33:44:55:66:77", deviceId = "persistent-installation")
        val repository = FakeRepository(SavedDevices(listOf(device, duplicate), mapOf(device.address to "token")))
        repository.discovery = { listOf(moved) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()

        assertEquals(moved, model.state.value.devices.single().device)
        assertTrue(model.state.value.devices.single().paired)
        assertEquals(listOf(moved), repository.saved.devices)
        assertEquals(mapOf(moved.address to "token"), repository.saved.tokens)
    }

    @Test fun openingPairingRequestsNotificationOnceAndKeepsManualCodeOnFailure() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        repository.requestPairingAction = { throw java.io.IOException("Run nixdeck pair on the computer.") }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        model.showPairing()
        model.showPairing()
        model.setPairingCode("123456")
        advanceUntilIdle()
        assertEquals(1, repository.pairingRequests)
        assertEquals("123456", model.state.value.pairing?.code)
        assertEquals("Run nixdeck pair on the computer.", model.state.value.pairing?.error)
        model.pair()
        advanceUntilIdle()
        assertTrue(model.state.value.selectedDevice!!.paired)
    }

    @Test fun pairingSuccessIsPreservedWhenCommandFetchFails() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        model.showPairing()
        model.setPairingCode("12x345678")
        assertEquals("123456", model.state.value.pairing?.code)
        repository.result = DeviceCheck(DeviceStatus.Online, error = "Invalid commands configuration")
        model.pair()
        advanceUntilIdle()

        assertNull(model.state.value.pairing)
        assertTrue(model.state.value.selectedDevice!!.paired)
        assertEquals("new-token", repository.saved.tokens[device.address])
        assertEquals("Invalid commands configuration", model.state.value.selectedDevice?.error)
    }

    @Test fun runningCommandPreventsDuplicateExecutionAndReportsCompletion() = runTest {
        val completion = CompletableDeferred<Unit>()
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.address to "token")))
        repository.result = DeviceCheck(DeviceStatus.Online, listOf("Lock"))
        repository.runAction = { completion.await() }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        model.runCommand("Lock")
        model.runCommand("Lock")
        runCurrent()
        assertEquals(1, repository.runs)
        assertEquals("Lock", model.state.value.selectedDevice?.runningCommand)
        completion.complete(Unit)
        advanceUntilIdle()
        assertNull(model.state.value.selectedDevice?.runningCommand)
        assertEquals("Lock completed.", model.state.value.message)
    }

    @Test fun televisionPairsWithoutCodeAndKeepsTokenAndWakeMacAfterAddressChange() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002,
            macAddress = "11:22:33:44:55:66")
        val repository = FakeRepository(SavedDevices(listOf(tv)))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(tv.key)
        advanceUntilIdle()
        model.showPairing()
        model.pair()
        advanceUntilIdle()
        assertEquals(0, repository.pairingRequests)
        assertEquals("", repository.pairingCode)
        assertTrue(model.state.value.selectedDevice!!.paired)
        assertEquals("new-token", repository.saved.tokens[tv.tokenKey])
        assertNull(repository.saved.tokens[tv.address])

        repository.discovery = { listOf(tv.copy(address = "10.0.0.50", macAddress = "unknown")) }
        model.scan()
        advanceUntilIdle()
        assertEquals(1, model.state.value.devices.size)
        assertEquals("10.0.0.50", model.state.value.selectedDevice!!.device.address)
        assertEquals("11:22:33:44:55:66", model.state.value.selectedDevice!!.device.macAddress)
        assertEquals("new-token", repository.saved.tokens[tv.tokenKey])
        assertEquals("new-token", repository.checkTokens.last())
    }

    @Test fun tvAndComputerAtSameAddressHaveSeparatePairings() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002)
        val repository = FakeRepository(SavedDevices(listOf(device, tv), mapOf(device.address to "computer-token")))
        val model = model(repository)
        advanceUntilIdle()
        assertEquals(2, model.state.value.devices.size)
        assertFalse(model.state.value.devices.single { it.device.kind == DeviceKind.SamsungTv }.paired)
        assertTrue(model.state.value.devices.single { it.device.kind == DeviceKind.Computer }.paired)
        model.openDevice(tv.key)
        model.removeDevice()
        advanceUntilIdle()
        assertEquals("computer-token", repository.saved.tokens[device.address])
    }

    @Test fun scanListsTvWithoutPairingUntilUserOpensAndPairsIt() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002)
        val repository = FakeRepository(SavedDevices())
        repository.discovery = { listOf(tv) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        assertEquals(tv, model.state.value.devices.single().device)
        assertEquals(listOf(tv), repository.saved.devices)
        assertFalse(model.state.value.devices.single().paired)
        assertNull(model.state.value.selectedKey)
        assertNull(model.state.value.pairing)
        assertNull(repository.pairingCode)
        assertTrue(repository.saved.tokens.isEmpty())

        model.openDevice(tv.key)
        advanceUntilIdle()
        model.showPairing()
        assertEquals(tv.key, model.state.value.pairing!!.deviceKey)
        model.pair()
        advanceUntilIdle()
        assertTrue(model.state.value.selectedDevice!!.paired)
        assertEquals("new-token", repository.saved.tokens[tv.tokenKey])
    }

    @Test fun tvPowerToggleRefreshesStatus() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002)
        val repository = FakeRepository(SavedDevices(listOf(tv), mapOf(tv.tokenKey to "token")))
        repository.result = DeviceCheck(DeviceStatus.Online, listOf("Power"))
        repository.runAction = { repository.result = DeviceCheck(DeviceStatus.Offline) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(tv.key)
        advanceUntilIdle()
        model.runCommand("Power")
        advanceUntilIdle()
        assertEquals(1, repository.runs)
        assertEquals(DeviceStatus.Offline, model.state.value.selectedDevice!!.status)
        assertNull(model.state.value.selectedDevice!!.runningCommand)
    }

    @Test fun standbyTvTogglesOverPairedConnectionWithoutWakeOnLan() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002,
            macAddress = "unknown")
        val repository = FakeRepository(SavedDevices(listOf(tv), mapOf(tv.tokenKey to "token")))
        repository.result = DeviceCheck(DeviceStatus.Offline)
        repository.runAction = { repository.result = DeviceCheck(DeviceStatus.Online, listOf("Power")) }
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(tv.key)
        advanceUntilIdle()
        model.runCommand("Power")
        model.runCommand("Power")
        advanceUntilIdle()
        assertEquals(1, repository.runs)
        assertEquals(0, repository.wakes)
        assertEquals(DeviceStatus.Online, model.state.value.selectedDevice!!.status)
        assertNull(model.state.value.selectedDevice!!.runningCommand)
        model.wakeDevice()
        advanceUntilIdle()
        assertEquals(0, repository.wakes)
    }

    @Test fun standbyTvShowsStandbyAndUnreachableTvShowsOffline() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002)
        val repository = FakeRepository(SavedDevices(listOf(tv)))
        repository.result = DeviceCheck(DeviceStatus.Standby, powerState = DevicePowerState.Standby)
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(tv.key)
        advanceUntilIdle()
        assertEquals(DeviceStatus.Standby, model.state.value.selectedDevice!!.status)
        assertEquals(DevicePowerState.Standby, model.state.value.selectedDevice!!.powerState)
        repository.result = DeviceCheck(DeviceStatus.Offline)
        model.refreshSelected()
        advanceUntilIdle()
        assertEquals(DeviceStatus.Offline, model.state.value.selectedDevice!!.status)
        assertEquals(DevicePowerState.Unknown, model.state.value.selectedDevice!!.powerState)
    }

    @Test fun returningToListChecksSavedDevicesAndDiscoversNewOnes() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        val model = model(repository)
        model.onForeground(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        val checksBefore = repository.checkTokens.size
        val other = device.copy(name = "other", hostname = "other", address = "192.168.1.99", macAddress = "11:22:33:44:55:66")
        repository.result = DeviceCheck(DeviceStatus.Offline)
        repository.discovery = { listOf(other) }
        model.goBack()
        advanceUntilIdle()
        assertNull(model.state.value.selectedKey)
        assertEquals(2, repository.discoveryCalls)
        assertTrue(repository.checkTokens.size > checksBefore)
        assertEquals(2, model.state.value.devices.size)
        assertEquals(DeviceStatus.Offline, model.state.value.devices.first { it.device.key == device.key }.status)
    }

    @Test fun foregroundRefreshesAgainWithExistingPermissionAndKeepsDetailOpen() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        val model = model(repository)
        model.onForeground(true)
        advanceUntilIdle()
        assertEquals(1, repository.discoveryCalls)
        model.openDevice(device.key)
        advanceUntilIdle()
        val checksBefore = repository.checkTokens.size
        repository.result = DeviceCheck(DeviceStatus.Offline)
        model.onForeground(true)
        advanceUntilIdle()
        assertEquals(2, repository.discoveryCalls)
        assertTrue(repository.checkTokens.size > checksBefore)
        assertEquals(device.key, model.state.value.selectedKey)
        assertEquals(DeviceStatus.Offline, model.state.value.selectedDevice!!.status)
    }

    @Test fun repeatedRefreshEventsDuringScanQueueOnlyOneFollowUpScan() = runTest {
        val discovery = CompletableDeferred<List<Device>>()
        val repository = FakeRepository(SavedDevices(listOf(device)))
        repository.discovery = { discovery.await() }
        val model = model(repository)
        model.onForeground(true)
        runCurrent()
        model.openDevice(device.key)
        model.goBack()
        model.onForeground(true)
        model.onForeground(true)
        runCurrent()
        assertEquals(1, repository.discoveryCalls)
        repository.discovery = { emptyList() }
        discovery.complete(emptyList())
        advanceUntilIdle()
        assertEquals(2, repository.discoveryCalls)
        assertFalse(model.state.value.scanning)
    }

    @Test fun foregroundAndBackDoNotScanWithoutPermission() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device)))
        val model = model(repository)
        model.onForeground(false)
        advanceUntilIdle()
        model.openDevice(device.key)
        model.goBack()
        advanceUntilIdle()
        assertEquals(0, repository.discoveryCalls)
        assertTrue(repository.checkTokens.isEmpty())
        model.onForeground(true)
        advanceUntilIdle()
        assertEquals(1, repository.discoveryCalls)
    }

    @Test fun onlinePairedTvAcceptsRemoteKeysButStandbyDoesNot() = runTest {
        val tv = device.copy(kind = DeviceKind.SamsungTv, deviceId = "uuid:tv", port = 8002)
        val repository = FakeRepository(SavedDevices(listOf(tv), mapOf(tv.tokenKey to "token")))
        repository.result = DeviceCheck(DeviceStatus.Online)
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(tv.key)
        advanceUntilIdle()
        val keys = listOf("KEY_UP", "KEY_DOWN", "KEY_LEFT", "KEY_RIGHT", "KEY_ENTER", "KEY_RETURN", "KEY_VOLUP", "KEY_VOLDOWN", "KEY_MUTE")
        keys.forEach { model.runCommand(it); advanceUntilIdle() }
        assertEquals(keys, repository.executedCommands)
        repository.result = DeviceCheck(DeviceStatus.Standby)
        model.refreshSelected()
        advanceUntilIdle()
        model.runCommand("KEY_UP")
        model.runCommand("KEY_UNSUPPORTED")
        advanceUntilIdle()
        assertEquals(keys, repository.executedCommands)
    }

    @Test fun laptopBatteryUpdatesOnRefreshAndClearsWhenOffline() = runTest {
        val repository = FakeRepository(SavedDevices(listOf(device), mapOf(device.tokenKey to "token")))
        repository.result = DeviceCheck(DeviceStatus.Online, battery = BatteryInfo(73, BatteryStatus.Charging))
        val model = model(repository)
        model.setPermission(true)
        advanceUntilIdle()
        model.openDevice(device.key)
        advanceUntilIdle()
        assertEquals(BatteryInfo(73, BatteryStatus.Charging), model.state.value.selectedDevice!!.battery)
        repository.result = DeviceCheck(DeviceStatus.Online, battery = BatteryInfo(52, BatteryStatus.Discharging))
        model.refreshSelected()
        advanceUntilIdle()
        assertEquals(BatteryInfo(52, BatteryStatus.Discharging), model.state.value.selectedDevice!!.battery)
        repository.result = DeviceCheck(DeviceStatus.Offline)
        model.refreshSelected()
        advanceUntilIdle()
        assertNull(model.state.value.selectedDevice!!.battery)
    }

    private class FakeRepository(initial: SavedDevices) : DeviceRepository {
        var saved = initial
        var pairingCode: String? = null
        var pairingRequests = 0
        var requestPairingAction: suspend () -> Unit = {}
        var result = DeviceCheck(DeviceStatus.Online)
        var discovery: suspend () -> List<Device> = { emptyList() }
        var runAction: suspend () -> Unit = {}
        var discoveryCalls = 0
        var revocations = 0
        val executedCommands = mutableListOf<String>()
        var runs = 0
        var wakes = 0
        var wakeAction: suspend () -> Unit = {}
        val checkTokens = mutableListOf<String?>()
        val checkAddresses = mutableListOf<String>()
        override suspend fun load() = saved
        override suspend fun save(saved: SavedDevices) { this.saved = saved }
        override suspend fun discover(): List<Device> { discoveryCalls++; return discovery() }
        override suspend fun check(device: Device, token: String?): DeviceCheck {
            checkTokens.add(token); checkAddresses.add(device.address); return result
        }
        override suspend fun requestPairing(device: Device) { pairingRequests++; requestPairingAction() }
        override suspend fun pair(device: Device, code: String): String { pairingCode = code; return "new-token" }
        override suspend fun run(device: Device, token: String, command: String) { runs++; executedCommands.add(command); runAction() }
        override suspend fun revoke(device: Device, token: String) { revocations++ }
        override suspend fun wake(device: Device) { wakes++; wakeAction() }
    }
}
