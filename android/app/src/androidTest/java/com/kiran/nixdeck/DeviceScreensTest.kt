package com.kiran.nixdeck

import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.platform.app.InstrumentationRegistry
import com.kiran.nixdeck.data.Device
import com.kiran.nixdeck.data.BatteryInfo
import com.kiran.nixdeck.data.BatteryStatus
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceCheck
import com.kiran.nixdeck.data.DeviceRepository
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.data.SavedDevices
import com.kiran.nixdeck.ui.DeviceDetailScreen
import com.kiran.nixdeck.ui.DeviceUiState
import com.kiran.nixdeck.ui.DevicesViewModel
import com.kiran.nixdeck.ui.NixdeckApp
import com.kiran.nixdeck.ui.theme.NixdeckTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Before

class DeviceScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val device = Device("studio-linux", "studio-linux", "192.168.1.42", macAddress = "AA:BB:CC:DD:EE:FF")

    @Before
    @Suppress("DEPRECATION")
    fun showTestActivity() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Color.rgb(16, 17, 19)),
            )
            activity.window.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            )
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
    }

    @Test fun computerPowerActionsShareOneRowAndSendTheirCommandNames() {
        val sent = mutableListOf<String>()
        compose.setContent {
            NixdeckTheme {
                DeviceDetailScreen(
                    DeviceUiState(device, paired = true, status = DeviceStatus.Online,
                        commands = listOf("shutdown", "sleep")),
                    hasPermission = true, onRefresh = {}, onPair = {}, onRun = { sent.add(it) },
                    onWake = {}, onRemove = {}, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Shutdown"))
        val shutdown = compose.onNodeWithTag("computer_shutdown").fetchSemanticsNode().boundsInRoot
        val sleep = compose.onNodeWithTag("computer_sleep").fetchSemanticsNode().boundsInRoot
        assertEquals(shutdown.top, sleep.top)
        assertEquals(shutdown.width, sleep.width, 1f)
        assertTrue(shutdown.right < sleep.left)
        compose.onNodeWithText("Shutdown").performClick()
        compose.onNodeWithText("Sleep").performClick()
        assertEquals(listOf("shutdown", "sleep"), sent)
    }

    @Test fun offlineDeviceCanBeRemovedAndPullToRefreshIsAvailable() {
        val refreshes = AtomicInteger()
        val removals = AtomicInteger()
        compose.setContent {
            NixdeckTheme {
                Surface {
                    DeviceDetailScreen(
                        DeviceUiState(device, paired = true, status = DeviceStatus.Offline),
                        hasPermission = true,
                        onRefresh = { refreshes.incrementAndGet() }, onPair = {}, onRun = {}, onWake = {},
                        onRemove = { removals.incrementAndGet() }, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        compose.onNodeWithText("OFFLINE").assertIsDisplayed()
        compose.onNodeWithTag("device_details").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertTrue("Pulling down must request a refresh", refreshes.get() > 0)
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Remove device"))
        compose.onNodeWithText("Remove device").performClick()
        compose.onNodeWithText("Remove studio-linux?").assertIsDisplayed()
        compose.onNode(hasText("Remove device") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, removals.get())
    }

    @Test fun deviceListAndCommandsRenderWithTheAppBar() {
        lateinit var model: DevicesViewModel
        compose.runOnUiThread {
            model = DevicesViewModel(PreviewRepository(device))
            model.setPermission(true)
        }
        compose.setContent { NixdeckTheme { NixdeckApp(model) } }
        compose.waitForIdle()
        compose.onNodeWithText("Your devices.").assertIsDisplayed()
        compose.onNodeWithText("Add Samsung TV").assertDoesNotExist()
        compose.onAllNodesWithText("ONLINE")[0].assertIsDisplayed()
        screenshot("deck-devices.png")
        compose.onNodeWithText("studio-linux").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("CONNECTION").assertIsDisplayed()
        screenshot("deck-details.png")
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Lock screen"))
        compose.onNodeWithText("Lock screen").assertIsDisplayed()
        screenshot("deck-commands.png")
        compose.runOnUiThread { androidx.lifecycle.ViewModelStore().apply { put("test", model); clear() } }
    }

    @Test fun largeTextAndLongNamesKeepDeviceControlsReachable() {
        lateinit var model: DevicesViewModel
        val longName = "my-very-long-linux-workstation"
        compose.runOnUiThread {
            model = DevicesViewModel(PreviewRepository(device.copy(name = longName)))
            model.setPermission(true)
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                NixdeckTheme { NixdeckApp(model) }
            }
        }
        compose.waitForIdle()
        screenshot("deck-large-text-list.png")
        compose.onNodeWithTag("devices_list").performScrollToNode(hasText(longName))
        compose.onNodeWithText(longName).performClick()
        compose.waitForIdle()
        screenshot("deck-large-text-detail.png")
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Lock screen"))
        compose.onNodeWithText("Lock screen").assertIsDisplayed()
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Remove device"))
        compose.onNodeWithText("Remove device").assertIsDisplayed()
        compose.runOnUiThread { androidx.lifecycle.ViewModelStore().apply { put("test", model); clear() } }
    }

    @Test fun tvHasOnePowerIconThatTogglesWhenOnline() = tvPowerIcon(DeviceStatus.Online)

    @Test fun tvHasOnePowerIconThatTogglesWhenOffline() = tvPowerIcon(DeviceStatus.Offline)

    @Test fun standbyTvShowsStandbyAndKeepsPowerToggleAvailable() = tvPowerIcon(DeviceStatus.Standby)

    private fun tvPowerIcon(status: DeviceStatus) {
        val wake = AtomicInteger()
        val off = AtomicInteger()
        compose.setContent {
            NixdeckTheme {
                DeviceDetailScreen(
                    DeviceUiState(device.copy(kind = DeviceKind.SamsungTv), paired = true,
                        status = status, commands = listOf("Power")),
                    hasPermission = true, onRefresh = {}, onPair = {},
                    onRun = { off.incrementAndGet() }, onWake = { wake.incrementAndGet() }, onRemove = {},
                )
            }
        }
        if (status == DeviceStatus.Standby) compose.onNodeWithText("STANDBY").assertIsDisplayed()
        compose.onNodeWithTag("tv_power").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Toggle TV power").assertIsDisplayed()
        compose.onNodeWithText("Pair again").assertDoesNotExist()
        compose.onNodeWithText("Turn on").assertDoesNotExist()
        compose.onNodeWithText("Turn off").assertDoesNotExist()
        assertEquals(1, off.get())
        assertEquals(0, wake.get())
    }

    @Test fun samsungNavigationAndVolumeButtonsDispatchTheirKeys() {
        val sent = mutableListOf<String>()
        compose.setContent {
            NixdeckTheme {
                DeviceDetailScreen(
                    DeviceUiState(device.copy(kind = DeviceKind.SamsungTv), paired = true, status = DeviceStatus.Online),
                    hasPermission = true, onRefresh = {}, onPair = {}, onRun = { sent.add(it) }, onWake = {}, onRemove = {},
                )
            }
        }
        val controls = listOf("Up" to "KEY_UP", "Left" to "KEY_LEFT", "Enter" to "KEY_ENTER",
            "Right" to "KEY_RIGHT", "Down" to "KEY_DOWN", "Return" to "KEY_RETURN",
            "Volume down" to "KEY_VOLDOWN", "Mute" to "KEY_MUTE", "Volume up" to "KEY_VOLUP")
        controls.forEach { (description, _) ->
            compose.onNodeWithTag("device_details_list").performScrollToNode(hasContentDescription(description))
            compose.onNodeWithContentDescription(description).performClick()
        }
        assertEquals(controls.map { it.second }, sent)
    }

    @Test fun laptopBatteryAppearsInListAndDetails() {
        lateinit var model: DevicesViewModel
        compose.runOnUiThread {
            model = DevicesViewModel(PreviewRepository(device, BatteryInfo(73, BatteryStatus.Charging)))
            model.setPermission(true)
        }
        compose.setContent { NixdeckTheme { NixdeckApp(model) } }
        compose.waitForIdle()
        compose.onNodeWithTag("devices_list").performScrollToNode(hasText("Battery 73% · Charging"))
        compose.onNodeWithText("Battery 73% · Charging").assertIsDisplayed()
        compose.onNodeWithText("studio-linux").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("device_details_list").performScrollToNode(hasText("Battery 73% · Charging"))
        compose.onNodeWithText("Battery 73% · Charging").assertIsDisplayed()
        compose.runOnUiThread { androidx.lifecycle.ViewModelStore().apply { put("test", model); clear() } }
    }

    private fun screenshot(name: String) {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, name)
        compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private class PreviewRepository(private val device: Device, private val battery: BatteryInfo? = null) : DeviceRepository {
        override suspend fun load() = SavedDevices(
            listOf(device, device.copy(name = "living-room", hostname = "living-room", address = "192.168.1.63", macAddress = "11:22:33:44:55:66")),
            mapOf(device.address to "token"),
        )
        override suspend fun save(saved: SavedDevices) = Unit
        override suspend fun discover() = emptyList<Device>()
        override suspend fun check(device: Device, token: String?) = if (device.key == this.device.key)
            DeviceCheck(DeviceStatus.Online, listOf("Lock screen", "Suspend"), battery = battery) else DeviceCheck(DeviceStatus.Offline)
        override suspend fun requestPairing(device: Device) {}
        override suspend fun pair(device: Device, code: String) = "token"
        override suspend fun run(device: Device, token: String, command: String) = Unit
        override suspend fun revoke(device: Device, token: String) = Unit
        override suspend fun wake(device: Device) = Unit
    }
}
