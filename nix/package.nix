{ lib
, stdenvNoCC
, fetchurl
, gnutar
, gzip
, version ? (builtins.fromTOML (builtins.readFile ../linux/Cargo.toml)).package.version
, hashes ? import ./release-hashes.nix { inherit lib; }
}:
let
  targets = {
    "x86_64-linux" = "x86_64-unknown-linux-musl";
    "aarch64-linux" = "aarch64-unknown-linux-musl";
  };
  system = stdenvNoCC.hostPlatform.system;
  target = targets.${system} or (throw "nixdeck does not support ${system}");
  hash = hashes.${system} or (throw "no release hash configured for ${system}");
  archive = "nixdeck-v${version}-${target}.tar.gz";
in
stdenvNoCC.mkDerivation {
  pname = "nixdeck";
  inherit version;

  src = fetchurl {
    url = "https://github.com/kiranps/nixdeck/releases/download/v${version}/${archive}";
    inherit hash;
  };

  nativeBuildInputs = [ gnutar gzip ];
  dontUnpack = true;
  dontConfigure = true;
  dontBuild = true;

  installPhase = ''
    runHook preInstall
    mkdir -p "$out/bin"
    tar -xzf "$src" -C "$TMPDIR"
    install -m 0755 "$TMPDIR/nixdeck" "$out/bin/nixdeck"
    runHook postInstall
  '';

  meta = {
    description = "Local network command and Wake-on-LAN companion for Nixdeck";
    homepage = "https://github.com/kiranps/nixdeck";
    mainProgram = "nixdeck";
    platforms = builtins.attrNames targets;
  };
}
