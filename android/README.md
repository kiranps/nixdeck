# Nixdeck Android app

Open this directory in Android Studio, or build a debug APK with `./gradlew assembleDebug`.

On launch, the app shows previously discovered devices and scans the local network for new ones. It saves each device's name, address, and MAC address on the phone, and shows **Online** or **Offline** beside each device name. Open a device to check its status and load commands; swipe down from the top of its detail screen to refresh both. Use the back button in the app bar to return to the list. Returning from device details or bringing the app into the foreground refreshes saved device statuses and scans for devices again. If a scan is already running, these events queue one follow-up scan. Local network permission is required.

With an updated Linux service, the app also saves its persistent device ID. IP,
network, hostname, and interface changes update that computer's existing entry
and migrate its pairing token to the new address. Older saved entries merge on
first discovery using the MAC, endpoint, or hostname; distinct device IDs remain
separate even if two computers share a hostname or reuse an IP address.

Select **Pair device** to request a Linux desktop notification, then enter its six-digit code. If the notification cannot be shown, run `nixdeck pair` on Linux and enter the code printed in the terminal. The app saves the pairing token and displays buttons for Shutdown, Sleep, and each command configured on the host. Tap a button to run its script. View the script's output on Linux with `nixdeck logs` or in the terminal where you started the service. [Configure command scripts](../server/README.md#configure-command-scripts)

Select **Remove device** to delete the saved device and pairing token from the phone, even when offline. When the device is online, the app also attempts to revoke the token on Linux. Removing an offline device does not revoke its token on Linux. A later network scan can discover the device again.

Paired phones can run all commands configured on Linux as the Linux service user. The service uses plain HTTP on the local network. Use it only on a trusted Wi-Fi network and configure only commands you are willing to run from the phone.

On NixOS, setting `services.nixdeck.desktopControls.user` to the desktop login
adds `volume_up`, `volume_down`, `mute`, and `lock` buttons through the existing
command list. Refresh the device after applying the host configuration. See
[desktop control setup](../server/README.md#volume-mute-and-screen-lock) for
requirements and permissions.

## Samsung Tizen TVs

Samsung TV control runs directly in Kotlin on Android; no Python installation or
Linux service is required for the TV. This ports the behavior of the
`samsung_tv` Python controller using Samsung's local v2 API.

1. Turn on the TV and connect the phone to the same local network. Tap **Scan for
   devices**. The app searches for Samsung TVs using SSDP and reads their metadata
   at `https://<TV address>:8002/api/v2/`, accepting the TV’s self-signed certificate.
   Status follows the reported `PowerState`: `on` is **Online**, `standby` or `off`
   is **Standby**, and an unrecognized value is **Unchecked**. An unreachable TV
   shows **Offline**. Saved TVs stay listed in standby and the paired power
   toggle remains available.
2. Open the TV, tap **Pair device**, and choose **Allow** on the TV when Nixdeck
   requests access. No six-digit code is needed. The TV-issued token is saved in
   the app's private preferences and reused on later connections to port 8002.
3. The centered power icon always sends Samsung's `KEY_POWER` toggle over the
   paired WebSocket channel, including when the TV reports standby. It connects
   to `wss://<TV address>:8002/api/v2/channels/samsung.remote.control` with the
   Base64 client name and saved token as query parameters, waits for channel
   authorization, and sends the `ms.remote.control` message with `Cmd=Click`,
   `DataOfCmd=KEY_POWER`, `Option=false` (a string), and
   `TypeOfRemote=SendRemoteKey`. Samsung power control does not use Wake-on-LAN.
   The app refreshes the reported state after sending the key. Samsung does not
   acknowledge actual screen power changes, so the app reports the signal sent.
   The TV must keep its WebSocket service available in standby for this to turn
   it on; connection failures are shown without falling back to another protocol.

4. Below power, the navigation pad sends `KEY_UP`, `KEY_DOWN`, `KEY_LEFT`,
   `KEY_RIGHT`, `KEY_ENTER` (OK), and `KEY_RETURN`. Volume buttons send
   `KEY_VOLUP`, `KEY_VOLDOWN`, and `KEY_MUTE`. These controls use the same paired
   WebSocket connection protocol and are enabled when the TV is Online. They
   remain disabled until pairing is complete and while another command runs.

TV names decode escaped quotes while preserving the screen size:
`55&quot; Crystal UHD` displays as `55" Crystal UHD`. A scan updates previously
saved names from the TV’s metadata.

The TV's own device ID identifies it across IP/network changes; its pairing token
is keyed by that identity, separately from computer tokens. A scan while the TV
is reachable updates its saved address. WebSocket power control requires the
TV’s current IP and a saved pairing token; it does not require a MAC address.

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

## Laptop battery

Paired Linux laptops with the updated service show battery percentage and
charging state in their device card and detail page. Readings update whenever
the device status refreshes, including on returning to the list or foregrounding
the app. Battery information is hidden when the device is offline. Desktops,
services without battery support, and Samsung TVs do not show a battery row.
Update the Linux service as well as the Android app to enable these readings.
