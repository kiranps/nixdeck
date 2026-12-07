# Nixdeck Android app

Open this directory in Android Studio, or build a debug APK with `./gradlew assembleDebug`.

On launch, the app shows previously discovered computers and scans the local network for new ones. It saves each computer's name, address, and MAC address on the phone, and marks devices online when discovered or offline when they are not found. Select **Pair**, then enter the six-digit code printed in the Linux service terminal. The app saves the pairing token on the phone, displays the command names from the Linux `commands.json` file, and runs a configured command when you tap its button. Linux discards command output. Select **Unpair** to revoke the phone's token on Linux and remove it from the phone.

Paired phones can run all commands configured on Linux as the Linux service user. The service uses plain HTTP on the local network. Use it only on a trusted Wi-Fi network and configure only commands you are willing to run from the phone.
