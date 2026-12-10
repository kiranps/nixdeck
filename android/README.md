# Nixdeck Android app

Open this directory in Android Studio, or build a debug APK with `./gradlew assembleDebug`.

On launch, the app shows previously discovered devices and scans the local network for new ones. It saves each device's name, address, and MAC address on the phone, and shows **Online** or **Offline** beside each device name. Open a device to check its status and load commands; swipe down from the top of its detail screen to refresh both. Use the back button in the app bar to return to the list.

With an updated Linux service, the app also saves its persistent device ID. IP,
network, hostname, and interface changes update that computer's existing entry
and migrate its pairing token to the new address. Older saved entries merge on
first discovery using the MAC, endpoint, or hostname; distinct device IDs remain
separate even if two computers share a hostname or reuse an IP address.

Select **Pair**, then enter the six-digit code printed in the Linux service terminal. The app saves the pairing token on the phone, displays the command names from the Linux `commands.json` file, and runs a configured command when you tap its button. Linux discards command output. Select **Remove device** to delete the saved device and pairing token from the phone, even when offline. When the device is online, the app also attempts to revoke the token on Linux. Removing an offline device does not revoke its token on Linux. A later network scan can discover the device again.

Paired phones can run all commands configured on Linux as the Linux service user. The service uses plain HTTP on the local network. Use it only on a trusted Wi-Fi network and configure only commands you are willing to run from the phone.

On NixOS, setting `services.nixdeck.desktopControls.user` to the desktop login
adds `volume_up`, `volume_down`, `mute`, and `lock` buttons through the existing
command list. Refresh the device after applying the host configuration. See
[desktop control setup](../linux/README.md#volume-mute-and-screen-lock) for
requirements and permissions.

## Samsung Tizen TVs

Samsung TV control runs directly in Kotlin on Android; no Python installation or
Linux service is required for the TV. This ports the behavior of the
`samsung_tv` Python controller using Samsung's local v2 API.

1. Turn on the TV and connect the phone to the same local network. Tap **Scan for
   devices**. The app searches for Samsung TVs using SSDP and reads their metadata
   on port 8001. Saved TVs stay in the list when in standby.
2. Open the TV, tap **Pair device**, and choose **Allow** on the TV when Nixdeck
   requests access. No six-digit code is needed. The TV-issued token is saved in
   the app's private preferences and reused on later connections to port 8002.
3. The TV detail screen has one power icon. When the TV is online, it sends
   Samsung's `KEY_POWER` to turn it off, matching the Python implementation.
   This is a toggle key, so the app checks reachability and any reported standby
   state first. Samsung does not acknowledge key execution, and some models may
   report network reachability while the screen is off. The app reports that the
   signal was sent rather than claiming the screen is off.
4. When the TV is offline, the power icon sends Wake-on-LAN magic packets to
   limited and LAN-interface broadcast addresses on UDP ports 9 and 7, repeated
   three times. Wake sockets are explicitly bound to the phone’s Wi-Fi or Ethernet
   network so cellular/VPN routing does not choose the broadcast path. The app then
   checks for startup. Enable network/remote power-on in the
   TV settings. The app fetches the IP and reported MAC address automatically
   during discovery; there are no manual address fields. If the TV does not
   report a valid MAC, it stays listed and can still be paired and turned off,
   but Wake-on-LAN is unavailable. Power-on depends on the TV's standby network
   support and the reported MAC matching its active network interface.

TV names decode escaped quotes and omit a leading screen-size label such as
`55&quot;`. This also cleans previously saved TV names.

The TV's own device ID identifies it across IP/network changes; its pairing token
is keyed by that identity, separately from computer tokens. A scan while the TV
is on updates its saved address. When the TV is off after an address change, wake
uses its saved MAC and does not require the current IP.

Removing a TV forgets its local token. To revoke the TV-side grant, remove Nixdeck
from the TV's Device Connection Manager. Samsung's self-signed remote certificate
is accepted only by the dedicated TV WebSocket client, matching the Python
library's connection behavior. Use TV control on a trusted local network.

This supports Tizen TVs with Samsung's v2 remote API and token authentication.
Older Samsung remote protocols and SmartThings/cloud control are not included.

## UI and architecture

The app uses a fixed dark neo-brutalist theme: charcoal surfaces, violet accents, square controls, strong outlines, and offset panel borders. The device list includes online and paired counts, filters, permission guidance, and scan feedback. Device details expose selectable connection information, refresh controls, standalone command buttons with progress, Wake-on-LAN, and device removal with confirmation. Status always includes text rather than relying on color alone. Layouts scroll and support larger system font sizes; content width is constrained on tablets.

- `data/Device.kt` defines device identity, reachability, saved data, and the repository interface.
- `data/AndroidDeviceRepository.kt` handles preferences, discovery, HTTP requests, and Wake-on-LAN on the IO dispatcher. Existing saved devices and pairing tokens remain compatible.
- `data/SamsungTvClient.kt` handles Samsung SSDP discovery, v2 metadata, token pairing, and WebSocket power commands.
- `ui/DevicesViewModel.kt` owns immutable screen state and operations across configuration changes. It serializes saves, handles coroutine cancellation, migrates pairing tokens when an address changes, and prevents stale refreshes or scans from restoring removed devices.
- `ui/` contains the app shell, device list, details, pairing dialog, and Android Studio previews. `ui/components/` and `ui/theme/` contain shared controls and design tokens.

Run `./gradlew testDebugUnitTest lintDebug assembleDebug` for unit tests, static checks, and the debug build. With an Android device connected, run `./gradlew connectedDebugAndroidTest` to check navigation, pull-to-refresh, and offline removal. The UI tests use an in-memory repository and do not run commands on real computers.

An opt-in hardware diagnostic can wake the first saved Samsung TV from a connected
phone. Build/install the app and test APK, then run:

```sh
adb shell am instrument -w -e class com.kiran.nixdeck.SamsungTvWakeTest -e wakeTv true com.kiran.nixdeck.test/androidx.test.runner.AndroidJUnitRunner
```

This test sends real Wake-on-LAN packets and checks that the TV leaves standby.
It is skipped unless `wakeTv=true` is explicitly supplied. See Android’s
[`Network.bindSocket` documentation](https://developer.android.com/reference/android/net/Network#bindSocket(java.net.DatagramSocket))
for the per-socket network selection used by the wake sender.
