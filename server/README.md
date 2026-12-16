# Nixdeck Linux discovery service

This Rust service announces the computer over local-network UDP broadcast, accepts Android pairing, lists configured command names, and runs a configured command when requested by a paired phone.

## Run

```sh
cargo build --release
./target/release/nixdeck run
```

`nixdeck run` runs the service in the current terminal. On NixOS, the systemd unit runs the same foreground service mode. The installed CLI provides systemd lifecycle commands:

| Command | Action |
| --- | --- |
| `nixdeck start` | Start the service in the background |
| `nixdeck stop` | Stop the background service |
| `nixdeck restart` | Restart the service |
| `nixdeck status` | Show service state and PID |
| `nixdeck run` | Run in the current terminal |
| `nixdeck logs` | Display the latest service logs |
| `nixdeck logs -f` | Stream service logs |
| `nixdeck pair` | Print the pairing code and pairing instructions |

The lifecycle and log commands use systemd and its journal, so they apply to the NixOS system service. Starting or stopping it may require administrator authorization.

## Bump the Linux version

The `server/.bumpversion.toml` configuration updates the crate version in both `Cargo.toml` and the matching `nixdeck` entry in `Cargo.lock`. Versions support stable releases and `dev`/`rc` release stages with a numeric build counter, such as `0.1.1-dev.0` or `0.1.1-rc.1`. Run bump-my-version from this directory:

```sh
bump-my-version bump patch
```

Use `minor` or `major` instead of `patch` when appropriate. `bump-my-version bump build` increments the current stage's number, while `bump-my-version bump release` advances `dev` → `rc` → stable. The command updates the version files without creating a commit or tag. Review and commit the changes, then push a matching `vVERSION` tag to trigger the release workflow.

## NixOS installation

Add Nixdeck as a flake input and import its NixOS module:

```nix
{
  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    nixdeck.url = "github:kiranps/nixdeck";
    nixdeck.inputs.nixpkgs.follows = "nixpkgs";
  };

  outputs = { nixpkgs, nixdeck, ... }: {
    nixosConfigurations.my-host = nixpkgs.lib.nixosSystem {
      system = "x86_64-linux";
      modules = [
        nixdeck.nixosModules.default
        ({ ... }: {
          services.nixdeck = {
            enable = true;
            openFirewall = true;
            commands = {
              show_date = "date";
              list_home = ''
                set -e
                cd "$HOME"
                ls -la
              '';
            };
          };
        })
      ];
    };
  };
}
```

The module installs the `nixdeck` CLI, enables a system-wide service running as an unprivileged `nixdeck` user, stores paired-device tokens under `/var/lib/nixdeck`, and generates `/etc/nixdeck/commands.json` from the configured commands. Firewall access is opt-in. Enabling `openFirewall` opens UDP discovery port `5831` and the configured TCP service port. Each key in `commands` is a command name. Use a Nix `''…''` string for a multi-line shell script.

The Nix package fetches a versioned musl release archive for x86_64 or ARM64 Linux. Before installing a published release, replace the `lib.fakeHash` placeholders in `nix/release-hashes.nix` with the SRI hashes of its release archives.

### Power-off and suspend permissions

Shutdown and Sleep are available automatically, even without a `commands.json`
file or any configured commands. They run `systemctl --no-ask-password poweroff`
and `systemctl --no-ask-password suspend`. Android shows them with power and moon
icons in two equal-width columns. Custom `shutdown` or `sleep` entries override
these defaults; other commands remain available below them.

The module grants power-off and suspend permissions by default because the
background service cannot show an authentication prompt.
`powerManagement.allowedActions` defaults to `[ "power-off" "suspend" ]` and
accepts only `"power-off"` and `"suspend"`. Set
`services.nixdeck.powerManagement.allowedActions = [];` to disable both
permissions, or specify a single entry to allow only that action. Buttons remain
visible, but an action without permission fails. The rule grants selected logind
actions to the `nixdeck` user, including when other users are logged in, and
respects inhibitor locks. It does not grant reboot, hibernate, or permission to
override inhibitors.

Update the Nixdeck input in your host flake (for example, `nix flake update nixdeck` if the input is named `nixdeck`), then run `sudo nixos-rebuild switch --flake .#YOUR_HOST` from your host configuration directory. The module enables polkit for power permissions and desktop notification helpers. The service remains unprivileged and retains its hardening; no sudo rule is needed. Without these permissions, power commands may fail with “interactive authentication” or “Access denied” in the journal.

### Volume, mute, and screen lock

Set the desktop account in your NixOS configuration to add four Android command
buttons automatically:

```nix
services.nixdeck = {
  enable = true;
  desktopControls.user = "alice"; # Your existing desktop login
};
```

After rebuilding NixOS, refresh the device in Android. `volume_up` and
`volume_down` adjust the default PipeWire output by five percentage points;
volume increases are capped at 100%. `mute` toggles that output's mute state.
`lock` asks logind to lock the selected user's graphical session. The desktop
must handle logind lock requests (for example, GNOME or KDE; custom compositors
may need a configured lock handler). The user must be logged in with PipeWire
and WirePlumber available for audio controls.

The default is `desktopControls.user = null`, which adds no desktop actions.
The network service continues running as `nixdeck`. Separate fixed oneshot
services run these actions as the selected desktop user; polkit allows Nixdeck
to start only those four units. No sudo rule or general service-management
permission is added. Existing entries in `services.nixdeck.commands` override
the generated commands with the same names. Action failures are reported to
Android; detailed desktop-action logs are available with, for example,
`journalctl -u nixdeck-desktop-mute.service`.

### Network and pairing

The service sends a JSON announcement every three seconds to broadcast address `255.255.255.255`, UDP port `5831`. It serves pairing and command-list requests on TCP port `5832` by default. Both ports are within the allowed 5000–9000 range. `NIXDECK_PORT`, if set, must also be within that range. Allow both ports on the local firewall.

Selecting **Pair device** in Android requests a desktop notification containing
the six-digit code. On NixOS, the module creates fixed notification helpers for
configured normal users and delivers the notification through each logged-in
user's session bus. A desktop notification daemon must be running. Nixdeck may
start only these fixed helpers; the network service keeps its unprivileged user.
For a manually launched service, install `notify-send` and run Nixdeck in your
desktop session so it can reach the session bus.

Notification requests are limited to one every 30 seconds. The network response
contains no pairing code. If notifications are unavailable (including on a
headless computer), Android keeps manual code entry available.

The service does not print its six-digit pairing code at startup. To print the current code from a separate terminal while the service is running, run:

```sh
nixdeck pair
```

The command reads the active service over loopback, prints its in-memory pairing code, and tells you to select this computer in the Android app and enter the code. It fails if the service is not running. The code endpoint only accepts loopback connections. If the service uses a non-default port, pass the same `NIXDECK_PORT` value when invoking the command:

```sh
NIXDECK_PORT=5833 nixdeck pair
```

For a manually launched service, paired-device tokens are stored in `paired_devices.json` in its working directory. The NixOS module stores them in `/var/lib/nixdeck/paired_devices.json`.

The service also saves a persistent random device ID beside that file as
`paired_devices.device-id` and includes it in discovery announcements. Keep this
file across restarts and upgrades: Android uses it to recognize the same computer
after IP, network, hostname, or active interface changes. Each computer should
have its own ID; do not copy this file to another computer. Updating both the
service and Android app enables this identity matching. Older saved Android
entries migrate by matching the MAC, endpoint, or hostname on first discovery.

Use **Remove device** in Android to remove a saved computer and its pairing token from the phone. When the computer is online, the app also attempts to revoke the token on Linux. Pairing and command traffic uses plain HTTP on the local network, so use the service on a trusted network.

The Android app expects protocol `nixdeck-discovery-v1` and the same JSON fields: `protocol`, `name`, `hostname`, and `port`.

## Configure command scripts

Each key is the command name shown in Android. Each value is a shell script string. On NixOS, define scripts in `services.nixdeck.commands` and rebuild the host. For a manually launched service, edit `commands.json` in the service's working directory and use `\n` for line breaks.

```json
{
  "show_date": "date",
  "list_home": "set -e\ncd \"$HOME\"\nls -la"
}
```

Swipe down on the device's detail screen in Android to reload the command list. Tapping a name runs the entire script in one `/bin/sh` process as the Linux service user, with a 30-second timeout. Single-line strings such as `"date"` also work. Every paired phone can run the configured scripts and built-in power actions.

Use `nixdeck logs` to view script stdout and stderr or `nixdeck logs -f` to follow them. With `nixdeck run`, script output appears in the current terminal. Set `NIXDECK_COMMANDS_FILE` to load scripts from another file or `NIXDECK_TOKENS_FILE` to store tokens in another location.

## Laptop battery reporting

The authenticated `/commands` response includes optional `battery` metadata with
`percentage` (0–100) and `status` (`charging`, `discharging`, `full`,
`not_charging`, or `unknown`). The service reads system batteries from
`/sys/class/power_supply` on each request, excluding device-scoped peripherals.
No extra permissions or external commands are required. Missing or unreadable
batteries omit the field, preserving desktop and older-client compatibility.

For multiple batteries, remaining energy is combined when all expose energy
measurements; otherwise percentages are averaged. Charge and energy units are
never mixed. The reader follows the kernel’s
[power-supply attributes](https://docs.kernel.org/power/power_supply_class.html).

Android displays battery percentage and charging state on the list and detail
screens after pairing. Both the Linux service and Android app must be updated;
updating only Android cannot add battery data to an older service.

## Local checks

Run `cargo test --locked` for unit checks. After `cargo build --locked`, run
`python3 -m unittest discover -s tests -p test_service.py` for HTTP checks of
pairing notifications, rate limiting, authentication, default power commands,
custom overrides, and multi-line scripts. The HTTP test uses harmless replacements
for power actions and a temporary notification helper.
