{ config, lib, pkgs, ... }:
let
  cfg = config.services.nixdeck;
  powerActions = lib.concatMap (action: [
    "org.freedesktop.login1.${action}"
    "org.freedesktop.login1.${action}-multiple-sessions"
  ]) (lib.unique cfg.powerManagement.allowedActions);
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
      defaultText = lib.literalExpression "pkgs.callPackage ./linux/nix/package.nix { }";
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
        list_service_data = "ls -la /var/lib/nixdeck";
      };
      description = "Allowlisted shell commands that paired phones may run.";
    };

    openFirewall = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Open the Nixdeck TCP service and UDP discovery ports.";
    };

    powerManagement.allowedActions = lib.mkOption {
      type = lib.types.listOf (lib.types.enum [ "power-off" "suspend" ]);
      default = [ "power-off" "suspend" ];
      example = [ ];
      description = ''
        Power-management actions the nixdeck service user may perform without
        interactive authentication, including when other users are logged in.
        Inhibitor locks are still respected. This grants permissions only;
        configure the corresponding commands separately in services.nixdeck.commands.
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
    ];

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

    security.polkit = lib.mkIf (powerActions != [ ]) {
      enable = true;
      extraConfig = ''
        polkit.addRule(function(action, subject) {
          var allowedActions = ${builtins.toJSON powerActions};
          if (subject.user === "nixdeck" && allowedActions.indexOf(action.id) !== -1) {
            return polkit.Result.YES;
          }
        });
      '';
    };

    systemd.services.nixdeck = {
      description = "Nixdeck local network service";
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
        NIXDECK_NAME = cfg.name;
        NIXDECK_PORT = toString cfg.port;
        NIXDECK_COMMANDS_FILE = "/etc/nixdeck/commands.json";
        NIXDECK_TOKENS_FILE = "/var/lib/nixdeck/paired_devices.json";
        HOSTNAME = config.networking.hostName;
      };
    };
  };
}
