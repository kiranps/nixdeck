package com.kiran.nixdeck

import androidx.lifecycle.ViewModelStore
import com.kiran.nixdeck.data.Device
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

    private class FakeRepository(initial: SavedDevices) : DeviceRepository {
        var saved = initial
        var result = DeviceCheck(DeviceStatus.Online)
        var discovery: suspend () -> List<Device> = { emptyList() }
        var runAction: suspend () -> Unit = {}
        var discoveryCalls = 0
        var revocations = 0
        var runs = 0
        val checkTokens = mutableListOf<String?>()
        val checkAddresses = mutableListOf<String>()
        override suspend fun load() = saved
        override suspend fun save(saved: SavedDevices) { this.saved = saved }
        override suspend fun discover(): List<Device> { discoveryCalls++; return discovery() }
        override suspend fun check(device: Device, token: String?): DeviceCheck {
            checkTokens.add(token); checkAddresses.add(device.address); return result
        }
        override suspend fun pair(device: Device, code: String) = "new-token"
        override suspend fun run(device: Device, token: String, command: String) { runs++; runAction() }
        override suspend fun revoke(device: Device, token: String) { revocations++ }
        override suspend fun wake(device: Device) = Unit
    }
}
