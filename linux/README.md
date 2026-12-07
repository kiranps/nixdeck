# Nixdeck Linux discovery service

This Rust service announces the computer over local-network UDP broadcast, accepts Android pairing, lists configured command names, and runs a configured command when requested by a paired phone.

## Run

```sh
cargo run --release
```

The service sends a JSON announcement every three seconds to broadcast address `255.255.255.255`, UDP port `5831`. It serves pairing and command-list requests on TCP port `5832` by default. Both ports are within the allowed 5000–9000 range. `NIXDECK_PORT`, if set, must also be within that range. Allow both ports on the local firewall.

At startup, the service prints a six-digit pairing code in the terminal. Enter this code in the Android app when pairing. Paired-device tokens are stored in `paired_devices.json` in the current working directory.

Commands are configured as a JSON object in `commands.json`, where each key is the display name and each value is the command text:

```json
{
  "show_date": "date",
  "list_home": "ls -la ~"
}
```

Tapping a command name in the app sends that name to Linux. The service looks up its value in `commands.json` and runs that value with `/bin/sh` as the Linux service user. It discards stdout and stderr, stops commands after 30 seconds, and returns no command output to Android. Override the paths with `NIXDECK_COMMANDS_FILE` and `NIXDECK_TOKENS_FILE` if needed.

Use **Unpair** in Android to revoke that phone's token on Linux and remove the saved token from the phone. Paired phones can run every command in this file with the Linux service user's permissions. Pairing and command traffic currently uses plain HTTP on the local network, so use the service only on a trusted Wi-Fi network and include only commands you are willing to run from the phone.

The Android app expects protocol `nixdeck-discovery-v1` and the same JSON fields: `protocol`, `name`, `hostname`, and `port`.
