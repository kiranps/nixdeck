{
  description = "Nixdeck Linux discovery service and NixOS module";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = nixpkgs.lib.genAttrs systems;
    in {
      packages = forAllSystems (system:
        let pkgs = import nixpkgs { inherit system; };
        in {
          default = pkgs.callPackage ./linux/nix/package.nix { };
          nixdeck = pkgs.callPackage ./linux/nix/package.nix { };
        });

      nixosModules.default = import ./linux/nix/nixos-module.nix;
      nixosModules.nixdeck = import ./linux/nix/nixos-module.nix;

      checks = forAllSystems (system:
        let pkgs = import nixpkgs { inherit system; };
        in {
          power-management = import ./linux/nix/tests/power-management.nix {
            inherit nixpkgs pkgs;
          };
        });
    };
}
