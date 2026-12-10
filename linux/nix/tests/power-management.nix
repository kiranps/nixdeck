{ nixpkgs, pkgs }:
let
  inherit (pkgs) lib;
  evaluateWith = extraModules: settings: (nixpkgs.lib.nixosSystem {
    system = pkgs.stdenv.hostPlatform.system;
    modules = [
      ../nixos-module.nix
      {
        system.stateVersion = "26.11";
        services.nixdeck = { package = pkgs.hello; } // settings;
      }
    ] ++ extraModules;
  }).config;
  evaluate = evaluateWith [ ];

  disabled = evaluate { };
  disabledWithActions = evaluate {
    powerManagement.allowedActions = [ "power-off" "suspend" ];
  };
  defaults = evaluate { enable = true; };
  optedOut = evaluate {
    enable = true;
    powerManagement.allowedActions = [ ];
  };
  powerOff = evaluate {
    enable = true;
    powerManagement.allowedActions = [ "power-off" ];
  };
  suspend = evaluate {
    enable = true;
    powerManagement.allowedActions = [ "suspend" ];
  };
  both = evaluate {
    enable = true;
    powerManagement.allowedActions = [ "power-off" "suspend" ];
  };
  invalid = evaluate {
    enable = true;
    powerManagement.allowedActions = [ "reboot" ];
  };
  invalidResult = builtins.tryEval (builtins.deepSeq invalid.services.nixdeck.powerManagement.allowedActions true);
  merged = evaluateWith [ {
    security.polkit.extraConfig = lib.mkBefore ''
      polkit.addRule(function(action, subject) {
        if (action.id === "example.host-action" && subject.user === "desktop-user") {
          return polkit.Result.YES;
        }
      });
    '';
  } ] {
    enable = true;
    powerManagement.allowedActions = [ "power-off" "suspend" ];
  };
  service = both.systemd.services.nixdeck.serviceConfig;
  desktop = evaluateWith [ {
    users.users.alice.isNormalUser = true;
  } ] {
    enable = true;
    powerManagement.allowedActions = [ ];
    desktopControls.user = "alice";
  };
  desktopOverride = evaluateWith [ {
    users.users.alice.isNormalUser = true;
  } ] {
    enable = true;
    desktopControls.user = "alice";
    commands.mute = "custom-mute";
  };
  invalidDesktopUsers = map (user: evaluate {
    enable = true;
    desktopControls.user = user;
  }) [ "root" "nixdeck" "missing-user" ];
  fixtures = pkgs.writeText "nixdeck-power-management-policies.json" (builtins.toJSON {
    baseline = disabled.security.polkit.extraConfig;
    powerOff = powerOff.security.polkit.extraConfig;
    suspend = suspend.security.polkit.extraConfig;
    both = defaults.security.polkit.extraConfig;
    merged = merged.security.polkit.extraConfig;
    desktop = desktop.security.polkit.extraConfig;
  });
in
assert !(lib.hasInfix ''subject.user === "nixdeck"'' disabled.security.polkit.extraConfig);
assert disabledWithActions.security.polkit.extraConfig == disabled.security.polkit.extraConfig;
assert !disabledWithActions.security.polkit.enable;
assert defaults.services.nixdeck.powerManagement.allowedActions == [ "power-off" "suspend" ];
assert defaults.security.polkit.extraConfig == both.security.polkit.extraConfig;
assert defaults.security.polkit.enable;
assert !(lib.hasInfix ''subject.user === "nixdeck"'' optedOut.security.polkit.extraConfig);
assert optedOut.security.polkit.enable;
assert powerOff.security.polkit.enable && suspend.security.polkit.enable && both.security.polkit.enable;
assert !invalidResult.success;
assert service.User == "nixdeck" && service.Group == "nixdeck";
assert service.NoNewPrivileges && service.PrivateTmp && service.ProtectHome;
assert service.ProtectSystem == "strict";
assert service.ReadWritePaths == [ "/var/lib/nixdeck" ];
assert both.services.nixdeck.commands == { };
assert !builtins.hasAttr "nixdeck-desktop-mute" defaults.systemd.services;
assert desktop.security.polkit.enable;
assert desktop.systemd.services.nixdeck-pair-alice.serviceConfig.User == "alice";
assert desktop.systemd.services.nixdeck-pair-alice.serviceConfig.NoNewPrivileges;
assert desktop.systemd.services.nixdeck-pair-alice.wantedBy == [ ];
assert lib.hasInfix "notify-pairing" desktop.systemd.services.nixdeck-pair-alice.script;
assert lib.hasInfix "NIXDECK_PAIR_NOTIFY_COMMAND" (builtins.toJSON desktop.systemd.services.nixdeck.environment);
assert desktop.systemd.services.nixdeck.serviceConfig.User == "nixdeck";
assert desktopOverride.services.nixdeck.commands.mute == "custom-mute";
assert builtins.all (host: builtins.any (check:
  !check.assertion && lib.hasPrefix "services.nixdeck.desktopControls.user" check.message
) host.assertions) invalidDesktopUsers;
assert builtins.attrNames desktop.services.nixdeck.commands == [ "lock" "mute" "volume_down" "volume_up" ];
assert builtins.all (name:
  let unit = desktop.systemd.services."nixdeck-desktop-${name}";
  in unit.serviceConfig.User == "alice"
    && unit.serviceConfig.Type == "oneshot"
    && unit.serviceConfig.NoNewPrivileges
    && unit.serviceConfig.ProtectHome
    && unit.wantedBy == [ ]
) [ "lock" "mute" "volume_down" "volume_up" ];
pkgs.runCommand "nixdeck-power-management-check" {
  nativeBuildInputs = [ pkgs.nodejs ];
} ''
  node ${./power-management.test.cjs} ${fixtures}
  touch "$out"
''
