# Nix packaging and releases

The repository flake is at the project root. It exports the `nixdeck` package and the `nixosModules.default` module; the package, module, and per-platform release hashes are maintained in this directory.

## Build locally

To build the Rust service for the current machine from source, run this from `server/`:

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

After the tagged GitHub release has finished publishing its archives and `.sha256` files, run this from `server/` on a branch whose `HEAD` is the tagged commit to fetch both checksums, regenerate `nix/release-hashes.nix`, commit it, and push the commit:

```sh
make update-release-hashes
```

The target requires `HEAD` to have an exact `v*` tag matching the version in `Cargo.toml`, an attached branch with a configured upstream, Git commit identity, push credentials, and `make`, `curl`, `git`, `nix`, and standard POSIX utilities on `PATH`. A detached tag checkout is rejected before changing the hash file.

It only replaces the hash file after it has fetched and converted both architecture checksums successfully. It commits only `nix/release-hashes.nix`, preserving unrelated staged changes, then pushes `HEAD` to that branch's configured upstream without forcing or pushing tags. If the hashes already match `HEAD`, it skips the commit and push. If pushing fails, the target reports the failure, keeps the local commit, and prints the push command to retry; retry that command rather than rerunning the target, since the new commit is no longer at the release tag.

Test the automation from the repository root with `python3 -B -m unittest discover -s server/tests -v`. The tests use temporary repositories, a local remote, and mocked downloads and hash conversion; they do not push to GitHub or change this checkout's release hashes.

## Install the NixOS module

Add the root flake as an input and import `nixdeck.nixosModules.default` in the NixOS configuration. Configure the service, commands, and firewall as needed:

```nix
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
```

Each key in `commands` is the name shown in the app. Each value is a script run by `/bin/sh`. Use Nix `''…''` strings for multi-line scripts.

The module installs the CLI, enables `nixdeck.service`, stores pairing state in `/var/lib/nixdeck`, and generates `/etc/nixdeck/commands.json`. `openFirewall` defaults to `false`; when enabled, it opens UDP discovery port `5831` and TCP port `services.nixdeck.port` (default `5832`). The CLI provides `start`, `stop`, `restart`, `status`, `run`, `logs`, `logs -f`, and `pair`; see [the Linux README](../README.md) for details.

### Allow power-management commands

Shutdown and Sleep commands and their permissions are available by default when
Nixdeck is enabled, even with an empty `services.nixdeck.commands`. Android shows
them as two equal-width buttons with power and moon icons. Add `commands.shutdown`
or `commands.sleep` to override the corresponding built-in shell command.

The allowed-actions list defaults to `[ "power-off" "suspend" ]`; each entry is
either `"power-off"` or `"suspend"`. Set
`services.nixdeck.powerManagement.allowedActions = [];` to disable the grants,
or specify a single entry to restrict them. Buttons remain visible even when
their action lacks permission. The module enables polkit and appends a rule
authorizing only the selected actions for the `nixdeck` user, including their
multiple-session variants. Existing host rules are preserved. Inhibitor overrides
and unrelated actions receive no grant from this rule. The system service keeps
its unprivileged user and existing hardening.

Selecting **Pair device** in Android requests a code notification on Linux. The
module installs fixed notification helper units for normal users and grants
Nixdeck permission to start only those units. Notifications require a logged-in
user session with a notification daemon. If none is available, use `nixdeck pair`
in a terminal to obtain the code. Network notification responses contain no code,
and requests are limited to one every 30 seconds.

Update the host flake's Nixdeck input (`nix flake update nixdeck` when that is the input name), then apply the configuration with `sudo nixos-rebuild switch --flake .#YOUR_HOST`. Run those commands from your host configuration directory.

### Check module permissions

Run `nix flake check` from the repository root, or build `.#checks.x86_64-linux.power-management` (use `aarch64-linux` on ARM64). The check evaluates the module's disabled, default, explicit opt-out, individual-action, combined-action, and invalid-action configurations. It also executes the generated JavaScript against a mocked polkit API to verify authorization boundaries and existing-rule composition. It never issues a power command or changes host policy.

## Publish a release

The GitHub Actions workflow at `.github/workflows/release.yml` runs when a `v*` tag is pushed. The tag version must match `version` in `server/Cargo.toml`, because the Nix package derives its release URL from that value.

1. Set the Cargo package version, commit the source, and push the commit.
2. Tag that commit with the matching version, for example `v0.1.0`, and push the tag:

   ```sh
   git tag v0.1.0
   git push origin v0.1.0
   ```

3. The workflow cross-builds `x86_64-unknown-linux-musl` and `aarch64-unknown-linux-musl`, then publishes `nixdeck-vVERSION-TARGET.tar.gz` archives and `.sha256` checksum files to the GitHub release.
4. After the release workflow succeeds, run `make update-release-hashes` from `server/` on the branch still at the release tag, with its upstream configured. The target fetches the archive checksums for both architectures, converts them to SRI hashes, commits the updated hash file, and pushes it to the upstream branch.
5. Build the package for each supported system (or evaluate it on matching builders) to confirm the URLs and hashes work. These hashes identify the compressed release archives, rather than the extracted executables.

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
