# Nixdeck Android app

Open this directory in Android Studio, or build a debug APK with `./gradlew assembleDebug`.

On launch, the app shows previously discovered computers and scans the local network for new ones. It saves each computer's name, address, and MAC address on the phone, and shows **Online** or **Offline** beside each device name. Open a device to check its status and load commands; swipe down from the top of its detail screen to refresh both. Use the back button in the app bar to return to the list.

Select **Pair**, then enter the six-digit code printed in the Linux service terminal. The app saves the pairing token on the phone, displays the command names from the Linux `commands.json` file, and runs a configured command when you tap its button. Linux discards command output. Select **Remove device** to delete the saved device and pairing token from the phone, even when offline. When the device is online, the app also attempts to revoke the token on Linux. Removing an offline device does not revoke its token on Linux. A later network scan can discover the device again.

Paired phones can run all commands configured on Linux as the Linux service user. The service uses plain HTTP on the local network. Use it only on a trusted Wi-Fi network and configure only commands you are willing to run from the phone.
