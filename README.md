# Nixdeck

Nixdeck is an Android remote for Linux computers and Samsung Tizen TVs on your local network. Pair a Linux computer to run configured shell scripts, use the built-in Shutdown and Sleep controls, or send a Wake-on-LAN packet. Samsung TV controls connect directly from the app. [Android app setup](android/README.md)

## Connect a Linux computer

- **NixOS**. Import `nixdeck.nixosModules.default` and set `services.nixdeck.enable = true;`. Set `services.nixdeck.openFirewall = true;` to let the module open the discovery and service ports. [NixOS installation](server/README.md#nixos-installation)
- **From source**. Run `cargo run --release -- run` from the `server/` directory. Allow UDP port `5831` and TCP port `5832` on the local firewall. [Linux service guide](server/README.md)

Open the computer in Nixdeck on Android and tap **Pair device**. Enter the six-digit code from the Linux desktop notification, or run `nixdeck pair` on the host to print it. For a source build, run `./target/release/nixdeck pair` from `server/`.

## Add a script button

Each entry maps the button name to the complete script. In NixOS, use an indented string for multiple lines.

```nix
services.nixdeck.commands = {
  show_disk_usage = ''
    set -e
    printf '%s\n' 'Disk usage'
    df -h /
  '';
};
```

For a manually launched service, put the same name and script in [commands.json](server/commands.json) and use `\n` for each line break.

```json
{
  "show_disk_usage": "set -e\nprintf '%s\\n' 'Disk usage'\ndf -h /"
}
```

Apply the NixOS configuration or save the JSON file, then refresh the device in Android. Nixdeck runs the script in a single `/bin/sh` process as the Linux service user. On NixOS, use `nixdeck logs` to see the output. With a manually launched service, output appears in its terminal. [Script configuration](server/README.md#configure-command-scripts)
