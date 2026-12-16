{ config, lib, pkgs, ... }:
let
  cfg = config.services.nixdeck;
  powerActions = lib.concatMap (action: [
    "org.freedesktop.login1.${action}"
    "org.freedesktop.login1.${action}-multiple-sessions"
  ]) (lib.unique cfg.powerManagement.allowedActions);
  desktopEnabled = cfg.desktopControls.user != null;
  desktopActions = {
    volume_up = "${pkgs.wireplumber}/bin/wpctl set-volume --limit 1.0 @DEFAULT_AUDIO_SINK@ 5%+";
    volume_down = "${pkgs.wireplumber}/bin/wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%-";
    mute = "${pkgs.wireplumber}/bin/wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle";
    lock = "${pkgs.systemd}/bin/loginctl lock-session auto";
  };
  notificationUsers = lib.filterAttrs (_: user: user.isNormalUser) config.users.users;
  notificationUnits = map (name: "nixdeck-pair-${name}.service") (builtins.attrNames notificationUsers);
  notificationCommand = pkgs.writeShellScript "nixdeck-request-pairing" ''
    notified=0
    ${lib.concatMapStringsSep "\n" (name: ''
      if ${pkgs.systemd}/bin/systemctl --no-ask-password start nixdeck-pair-${name}.service; then
        notified=1
      fi
    '') (builtins.attrNames notificationUsers)}
    test "$notified" = 1
  '';
  desktopUnits = map (name: "nixdeck-desktop-${name}.service") (builtins.attrNames desktopActions);
  cli = pkgs.writeShellScriptBin "nixdeck" ''
    export PATH=${pkgs.systemd}/bin:$PATH
    export NIXDECK_PORT=${toString cfg.port}
    export NIXDECK_COMMANDS_FILE="''${NIXDECK_COMMANDS_FILE:-/etc/nixdeck/commands.json}"
    exec ${cfg.package}/bin/nixdeck "$@"
  '';
in
{
  options.services.nixdeck = {
    enable = lib.mkEnableOption "the Nixdeck local network service";

    package = lib.mkOption {
      type = lib.types.package;
      default = pkgs.callPackage ./package.nix { };
      defaultText = lib.literalExpression "pkgs.callPackage ./server/nix/package.nix { }";
      description = "The Nixdeck release package to install and run.";
    };

    port = lib.mkOption {
      type = lib.types.port;
      default = 5832;
      description = "TCP port used by the Nixdeck service.";
    };

    name = lib.mkOption {
      type = lib.types.str;
      default = "Nixdeck computer";
      description = "Display name announced to Android devices.";
    };

    commands = lib.mkOption {
      type = lib.types.attrsOf lib.types.str;
      default = { };
      example = {
        show_date = "date";
        list_service_data = ''
          set -e
          cd /var/lib/nixdeck
          ls -la
        '';
      };
      description = ''
        Command names mapped to shell scripts that paired phones may run.
        Each value is passed to /bin/sh and can span multiple lines.
      '';
    };

    openFirewall = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Open the Nixdeck TCP service and UDP discovery ports.";
    };

    desktopControls.user = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      example = "alice";
      description = ''
        Desktop user whose PipeWire output and graphical session paired phones
        may control. Adds volume_up, volume_down, mute, and lock commands.
        The user must be logged in; the desktop must support logind locking.
        Null disables desktop controls.
      '';
    };

    powerManagement.allowedActions = lib.mkOption {
      type = lib.types.listOf (lib.types.enum [ "power-off" "suspend" ]);
      default = [ "power-off" "suspend" ];
      example = [ ];
      description = ''
        Power-management actions the nixdeck service user may perform without
        interactive authentication, including when other users are logged in.
        Inhibitor locks are still respected. Shutdown and sleep commands are built in.
        Set to an empty list to disable these permissions.
      '';
    };
  };

  config = lib.mkIf cfg.enable {
    assertions = [
      {
        assertion = cfg.port >= 5000 && cfg.port <= 9000;
        message = "services.nixdeck.port must be between 5000 and 9000.";
      }
      {
        assertion = !desktopEnabled || (cfg.desktopControls.user != "root"
          && cfg.desktopControls.user != "nixdeck"
          && builtins.hasAttr cfg.desktopControls.user config.users.users
          && config.users.users.${cfg.desktopControls.user}.isNormalUser);
        message = "services.nixdeck.desktopControls.user must name a configured normal desktop user.";
      }
    ];

    services.nixdeck.commands = lib.mkIf desktopEnabled (lib.mapAttrs (name: _: lib.mkDefault
      "${pkgs.systemd}/bin/systemctl --no-ask-password start nixdeck-desktop-${name}.service"
    ) desktopActions);

    environment.systemPackages = [ cli ];
    environment.etc."nixdeck/commands.json".text = builtins.toJSON cfg.commands;

    users.groups.nixdeck = { };
    users.users.nixdeck = {
      isSystemUser = true;
      group = "nixdeck";
      description = "Nixdeck system service";
      home = "/var/lib/nixdeck";
      createHome = false;
    };

    networking.firewall.allowedTCPPorts = lib.optionals cfg.openFirewall [ cfg.port ];
    networking.firewall.allowedUDPPorts = lib.optionals cfg.openFirewall [ 5831 ];

    security.polkit = {
      enable = true;
      extraConfig = lib.optionalString (powerActions != [ ]) ''
        polkit.addRule(function(action, subject) {
          var allowedActions = ${builtins.toJSON powerActions};
          if (subject.user === "nixdeck" && allowedActions.indexOf(action.id) !== -1) {
            return polkit.Result.YES;
          }
        });
      '' + lib.optionalString (notificationUnits != [ ]) ''
        polkit.addRule(function(action, subject) {
          var units = ${builtins.toJSON notificationUnits};
          if (subject.user === "nixdeck"
              && action.id === "org.freedesktop.systemd1.manage-units"
              && action.lookup("verb") === "start"
              && units.indexOf(action.lookup("unit")) !== -1) {
            return polkit.Result.YES;
          }
        });
      '' + lib.optionalString desktopEnabled ''
        polkit.addRule(function(action, subject) {
          var units = ${builtins.toJSON desktopUnits};
          if (subject.user === "nixdeck"
              && action.id === "org.freedesktop.systemd1.manage-units"
              && action.lookup("verb") === "start"
              && units.indexOf(action.lookup("unit")) !== -1) {
            return polkit.Result.YES;
          }
        });
      '';
    };

    systemd.services = (lib.mapAttrs' (name: _: lib.nameValuePair "nixdeck-pair-${name}" {
      description = "Nixdeck pairing notification for ${name}";
      path = [ pkgs.libnotify ];
      environment.NIXDECK_PORT = toString cfg.port;
      serviceConfig = {
        Type = "oneshot";
        User = name;
        NoNewPrivileges = true;
        PrivateTmp = true;
        ProtectSystem = "strict";
        ProtectHome = true;
        TimeoutStartSec = 10;
      };
      script = ''
        export XDG_RUNTIME_DIR="/run/user/$(${pkgs.coreutils}/bin/id -u)"
        export DBUS_SESSION_BUS_ADDRESS="unix:path=$XDG_RUNTIME_DIR/bus"
        test -S "$XDG_RUNTIME_DIR/bus"
        exec ${cfg.package}/bin/nixdeck notify-pairing
      '';
    }) notificationUsers) // (lib.optionalAttrs desktopEnabled (lib.mapAttrs' (name: command:
      lib.nameValuePair "nixdeck-desktop-${name}" {
        description = "Nixdeck desktop action: ${name}";
        serviceConfig = {
          Type = "oneshot";
          User = cfg.desktopControls.user;
          NoNewPrivileges = true;
          PrivateTmp = true;
          ProtectSystem = "strict";
          ProtectHome = true;
          TimeoutStartSec = 10;
        };
        script = ''
          export XDG_RUNTIME_DIR="/run/user/$(${pkgs.coreutils}/bin/id -u)"
          export DBUS_SESSION_BUS_ADDRESS="unix:path=$XDG_RUNTIME_DIR/bus"
          exec ${command}
        '';
      }
    ) desktopActions)) // { nixdeck = {
      description = "Nixdeck local network service";
      path = [ pkgs.systemd ];
      wantedBy = [ "multi-user.target" ];
      wants = [ "network-online.target" ];
      after = [ "network-online.target" ];
      serviceConfig = {
        ExecStart = "${cfg.package}/bin/nixdeck serve";
        User = "nixdeck";
        Group = "nixdeck";
        WorkingDirectory = "/var/lib/nixdeck";
        StateDirectory = "nixdeck";
        StateDirectoryMode = "0700";
        Restart = "on-failure";
        RestartSec = 5;
        UMask = "0077";
        NoNewPrivileges = true;
        PrivateTmp = true;
        ProtectSystem = "strict";
        ProtectHome = true;
        ReadWritePaths = [ "/var/lib/nixdeck" ];
      };
      environment = {
        NIXDECK_PAIR_NOTIFY_COMMAND = toString notificationCommand;
        NIXDECK_NAME = cfg.name;
        NIXDECK_PORT = toString cfg.port;
        NIXDECK_COMMANDS_FILE = "/etc/nixdeck/commands.json";
        NIXDECK_TOKENS_FILE = "/var/lib/nixdeck/paired_devices.json";
        HOSTNAME = config.networking.hostName;
      };
    }; };
  };
}
