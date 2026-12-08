# Nix packaging and releases

The repository flake is at the project root. It exports the `nixdeck` package and the `nixosModules.default` module; the package, module, and per-platform release hashes are maintained in this directory.

## Build locally

To build the Rust service for the current machine from source, run this from `linux/`:

```sh
cargo build --release
./target/release/nixdeck run
```

After a matching GitHub release exists and its real hashes are in `release-hashes.nix`, build the packaged release binary from the repository root:

```sh
nix build .#nixdeck
./result/bin/nixdeck run
```

The package fetches a prebuilt release archive for the host architecture. It supports `x86_64-linux` and `aarch64-linux`. The entries in `release-hashes.nix` must contain the real SRI hashes for that release; `lib.fakeHash` placeholders intentionally fail the fetch hash check.

After the tagged GitHub release has finished publishing its archives and `.sha256` files, check out the tagged commit and run this from `linux/` to fetch both checksums and regenerate `nix/release-hashes.nix`:

```sh
make update-release-hashes
```

The target requires `HEAD` to have an exact `v*` tag matching the version in `Cargo.toml`, and requires `make`, `curl`, `git`, `nix`, and standard POSIX utilities on `PATH`. It only replaces the hash file after it has fetched and converted both architecture checksums successfully.

## Install the NixOS module

Add the root flake as an input and import `nixdeck.nixosModules.default` in the NixOS configuration. Configure the service, commands, and firewall as needed:

```nix
services.nixdeck = {
  enable = true;
  openFirewall = true;
  commands = {
    show_date = "date";
    list_home = "ls -la ~";
  };
};
```

The module installs the CLI, enables `nixdeck.service`, stores pairing state in `/var/lib/nixdeck`, and generates `/etc/nixdeck/commands.json`. `openFirewall` defaults to `false`; when enabled, it opens UDP discovery port `5831` and TCP port `services.nixdeck.port` (default `5832`). The CLI provides `start`, `stop`, `restart`, `status`, `run`, `logs`, `logs -f`, and `pair`; see [the Linux README](../README.md) for details.

### Allow power-management commands

Power-off and suspend permissions are enabled by default when Nixdeck is enabled. To expose the commands, add this to a NixOS configuration module:

```nix
{ pkgs, ... }: {
  services.nixdeck = {
    enable = true;
    commands = {
      poweroff = "${pkgs.systemd}/bin/systemctl poweroff";
      suspend = "${pkgs.systemd}/bin/systemctl suspend";
    };
  };
}
```

The allowed-actions list defaults to `[ "power-off" "suspend" ]`; each entry is either `"power-off"` or `"suspend"`. Set `services.nixdeck.powerManagement.allowedActions = [];` to disable the grants, or specify a single entry to restrict them. When Nixdeck is enabled and the list is nonempty, the module enables polkit and appends a rule authorizing only those actions for the `nixdeck` user, including their multiple-session variants. Existing host rules are preserved. Inhibitor overrides and unrelated actions receive no grant from this rule. Commands remain explicitly configured, and the system service keeps its unprivileged user and existing hardening.

Update the host flake's Nixdeck input (`nix flake update nixdeck` when that is the input name), then apply the configuration with `sudo nixos-rebuild switch --flake .#YOUR_HOST`. Run those commands from your host configuration directory.

### Check module permissions

Run `nix flake check` from the repository root, or build `.#checks.x86_64-linux.power-management` (use `aarch64-linux` on ARM64). The check evaluates the module's disabled, default, explicit opt-out, individual-action, combined-action, and invalid-action configurations. It also executes the generated JavaScript against a mocked polkit API to verify authorization boundaries and existing-rule composition. It never issues a power command or changes host policy.

## Publish a release

The GitHub Actions workflow at `.github/workflows/release.yml` runs when a `v*` tag is pushed. The tag version must match `version` in `linux/Cargo.toml`, because the Nix package derives its release URL from that value.

1. Set the Cargo package version, commit the source, and push the commit.
2. Tag that commit with the matching version, for example `v0.1.0`, and push the tag:

   ```sh
   git tag v0.1.0
   git push origin v0.1.0
   ```

3. The workflow cross-builds `x86_64-unknown-linux-musl` and `aarch64-unknown-linux-musl`, then publishes `nixdeck-vVERSION-TARGET.tar.gz` archives and `.sha256` checksum files to the GitHub release.
4. After the release workflow succeeds, convert each archive's SHA-256 hex digest to Nix SRI format:

   ```sh
   # Download the matching .sha256 release asset first.
   digest="$(awk '{print $1}' nixdeck-v0.1.0-x86_64-unknown-linux-musl.tar.gz.sha256)"
   nix hash convert --hash-algo sha256 --to sri "$digest"
   ```

5. Edit `release-hashes.nix` and replace each `lib.fakeHash` with the SRI hash converted from that architecture's matching archive checksum. For example, set `"x86_64-linux"` to the hash from the `x86_64-unknown-linux-musl` archive, and `"aarch64-linux"` to the hash from the `aarch64-unknown-linux-musl` archive:

   ```nix
   { lib }:
   {
     "x86_64-linux" = "sha256-...";
     "aarch64-linux" = "sha256-...";
   }
   ```

   These hashes identify the exact compressed release archives downloaded by the Nix derivation, so use the archive checksum for each target, not the checksum of the extracted executable. Then build the package for each supported system (or evaluate it on matching builders) to confirm the URLs and hashes work. Commit and push this hash update after the release tag; it makes the release installable through Nix.

Because the release assets are created before their hashes are known, the hash-update commit follows the release tag. Build from that commit (or a later branch revision) so the package contains the real hashes:

```sh
nix build github:kiranps/nixdeck/COMMIT#nixdeck
```

## Release asset names

The package selects an asset by Nix system:

| Nix system | Rust target | Release asset |
| --- | --- | --- |
| `x86_64-linux` | `x86_64-unknown-linux-musl` | `nixdeck-vVERSION-x86_64-unknown-linux-musl.tar.gz` |
| `aarch64-linux` | `aarch64-unknown-linux-musl` | `nixdeck-vVERSION-aarch64-unknown-linux-musl.tar.gz` |
