# Nixdeck Android app

Open this directory in Android Studio, or build a debug APK with `./gradlew assembleDebug`.

On launch, the app shows previously discovered computers and scans the local network for new ones. It saves each computer's name, address, and MAC address on the phone, and shows **Online** or **Offline** beside each device name. Open a device to check its status and load commands; swipe down from the top of its detail screen to refresh both. Use the back button in the app bar to return to the list.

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

## UI and architecture

The app uses a fixed dark neo-brutalist theme: charcoal surfaces, violet accents, square controls, strong outlines, and offset panel borders. The device list includes online and paired counts, filters, permission guidance, and scan feedback. Device details expose selectable connection information, refresh controls, standalone command buttons with progress, Wake-on-LAN, and device removal with confirmation. Status always includes text rather than relying on color alone. Layouts scroll and support larger system font sizes; content width is constrained on tablets.

- `data/Device.kt` defines device identity, reachability, saved data, and the repository interface.
- `data/AndroidDeviceRepository.kt` handles preferences, discovery, HTTP requests, and Wake-on-LAN on the IO dispatcher. Existing saved devices and pairing tokens remain compatible.
- `ui/DevicesViewModel.kt` owns immutable screen state and operations across configuration changes. It serializes saves, handles coroutine cancellation, migrates pairing tokens when an address changes, and prevents stale refreshes or scans from restoring removed devices.
- `ui/` contains the app shell, device list, details, pairing dialog, and Android Studio previews. `ui/components/` and `ui/theme/` contain shared controls and design tokens.

Run `./gradlew testDebugUnitTest lintDebug assembleDebug` for unit tests, static checks, and the debug build. With an Android device connected, run `./gradlew connectedDebugAndroidTest` to check navigation, pull-to-refresh, and offline removal. The UI tests use an in-memory repository and do not run commands on real computers.
