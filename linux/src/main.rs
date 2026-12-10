mod battery;

use serde::Deserialize;
use serde::Serialize;
use std::{
    collections::{BTreeMap, HashSet},
    env,
    fs::{self, File},
    io::Read,
    net::SocketAddr,
    path::PathBuf,
    process::{Command, Stdio},
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream, UdpSocket},
    sync::Mutex,
    time,
};

const DISCOVERY_PORT: u16 = 5831;
const ANNOUNCE_INTERVAL: Duration = Duration::from_secs(3);
const DEFAULT_SERVICE_PORT: u16 = 5832;

#[derive(Deserialize)]
struct PairRequest {
    code: String,
}

#[derive(Deserialize, Serialize)]
struct PairResponse {
    token: String,
}

#[derive(Serialize)]
struct CommandsResponse {
    commands: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    battery: Option<battery::BatteryInfo>,
}

#[derive(Deserialize)]
struct RunRequest {
    name: String,
}

struct AppState {
    pair_code: String,
    tokens: Mutex<HashSet<String>>,
    tokens_path: PathBuf,
    commands_path: PathBuf,
    last_pair_notification: Mutex<Option<Instant>>,
}

#[derive(Serialize)]
struct Announcement<'a> {
    protocol: &'static str,
    name: &'a str,
    hostname: String,
    port: u16,
    mac_address: String,
    device_id: String,
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args().skip(1);
    match args.next().as_deref() {
        Some("serve" | "run") => run_service().await,
        Some("start") => systemctl_action("start"),
        Some("stop") => systemctl_action("stop"),
        Some("restart") => systemctl_action("restart"),
        Some("status") => show_service_status(),
        Some("logs") => {
            let follow = match args.next().as_deref() {
                None => false,
                Some("-f") => true,
                Some(_) => return Err("usage: nixdeck logs [-f]".into()),
            };
            show_service_logs(follow)
        }
        Some("notify-pairing") => {
            let body = local_get(configured_service_port()?, "/pairing-code").await?;
            let response: PairResponse = serde_json::from_str(&body)?;
            show_pair_notification(&response.token)?;
            Ok(())
        }
        Some("pair") => {
            let port = configured_service_port()?;
            let body = local_get(port, "/pairing-code").await?;
            let response: PairResponse = serde_json::from_str(&body)?;
            println!("Pairing code: {}", response.token);
            println!(
                "Open the Nixdeck Android app, select this computer, and enter this code to pair."
            );
            Ok(())
        }
        Some(_) => Err("usage: nixdeck <start|stop|restart|status|run|logs [-f]|pair>".into()),
        None => Err("usage: nixdeck <start|stop|restart|status|run|logs [-f]|pair>".into()),
    }
}

fn systemctl_action(action: &str) -> Result<(), Box<dyn std::error::Error>> {
    let status = Command::new("systemctl")
        .args([action, "nixdeck.service"])
        .status()?;
    if !status.success() {
        return Err(format!("systemctl {action} nixdeck.service failed; check systemd authorization and service status").into());
    }
    let result = match action {
        "start" => "started",
        "stop" => "stopped",
        "restart" => "restarted",
        _ => action,
    };
    println!("Nixdeck service {result}.");
    Ok(())
}

fn show_service_status() -> Result<(), Box<dyn std::error::Error>> {
    let output = Command::new("systemctl")
        .args([
            "show",
            "nixdeck.service",
            "--property=ActiveState",
            "--property=MainPID",
            "--value",
        ])
        .output()?;
    if !output.status.success() {
        return Err("could not read nixdeck.service status; is systemd available?".into());
    }
    let values = String::from_utf8(output.stdout)?;
    let mut lines = values.lines();
    let state = lines.next().unwrap_or("unknown");
    let pid = lines.next().unwrap_or("0");
    println!("Service: {state}\nPID: {pid}");
    Ok(())
}

fn show_service_logs(follow: bool) -> Result<(), Box<dyn std::error::Error>> {
    let mut command = Command::new("journalctl");
    command.args(["-u", "nixdeck.service", "-n", "100", "--no-pager"]);
    if follow {
        command.arg("-f").arg("--no-pager");
    }
    let status = command.status()?;
    if !status.success() {
        return Err("could not read nixdeck.service logs; check journal permissions".into());
    }
    Ok(())
}

async fn run_service() -> Result<(), Box<dyn std::error::Error>> {
    let service_port = configured_service_port()?;

    let name = env::var("NIXDECK_NAME").unwrap_or_else(|_| "Nixdeck computer".into());
    let hostname = env::var("HOSTNAME").unwrap_or_else(|_| "linux".into());
    let pair_code = pairing_code()?;
    let tokens_path = PathBuf::from(
        env::var("NIXDECK_TOKENS_FILE").unwrap_or_else(|_| "paired_devices.json".into()),
    );
    let commands_path =
        PathBuf::from(env::var("NIXDECK_COMMANDS_FILE").unwrap_or_else(|_| "commands.json".into()));
    let tokens = load_tokens(&tokens_path);
    let state = Arc::new(AppState {
        pair_code: pair_code.clone(),
        tokens: Mutex::new(tokens),
        tokens_path,
        commands_path,
        last_pair_notification: Mutex::new(None),
    });

    let listener = match TcpListener::bind(("0.0.0.0", service_port)).await {
        Ok(listener) => listener,
        Err(error) if error.kind() == std::io::ErrorKind::AddrInUse => {
            for _ in 0..10 {
                if service_is_running(service_port).await {
                    println!("Nixdeck service is already running.");
                    return Ok(());
                }
                time::sleep(Duration::from_millis(100)).await;
            }
            return Err(error.into());
        }
        Err(error) => return Err(error.into()),
    };
    let server_state = state.clone();
    tokio::spawn(async move {
        loop {
            match listener.accept().await {
                Ok((stream, _)) => {
                    let state = server_state.clone();
                    tokio::spawn(async move {
                        if let Err(error) = handle_client(stream, state).await {
                            eprintln!("Client request failed: {error}");
                        }
                    });
                }
                Err(error) => eprintln!("Could not accept client connection: {error}"),
            }
        }
    });

    let announcement = serde_json::to_vec(&Announcement {
        protocol: "nixdeck-discovery-v1",
        name: &name,
        hostname,
        port: service_port,
        mac_address: mac_address(),
        device_id: load_device_id(&state.tokens_path.with_extension("device-id"))?,
    })?;

    let socket = UdpSocket::bind(("0.0.0.0", 0)).await?;
    socket.set_broadcast(true)?;
    let destination = SocketAddr::from(([255, 255, 255, 255], DISCOVERY_PORT));

    println!("Announcing {name} on UDP port {DISCOVERY_PORT} (service port {service_port})");
    let mut interval = time::interval(ANNOUNCE_INTERVAL);
    loop {
        interval.tick().await;
        if let Err(error) = socket.send_to(&announcement, destination).await {
            eprintln!("Discovery announcement failed: {error}");
        }
    }
}

fn load_commands(
    path: &std::path::Path,
) -> Result<BTreeMap<String, String>, Box<dyn std::error::Error + Send + Sync>> {
    let mut commands: BTreeMap<String, String> = match fs::read_to_string(path) {
        Ok(config) => serde_json::from_str(&config)?,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => BTreeMap::new(),
        Err(error) => return Err(error.into()),
    };
    commands
        .entry("shutdown".into())
        .or_insert_with(|| "systemctl --no-ask-password poweroff".into());
    commands
        .entry("sleep".into())
        .or_insert_with(|| "systemctl --no-ask-password suspend".into());
    Ok(commands)
}

fn show_pair_notification(code: &str) -> Result<(), Box<dyn std::error::Error>> {
    let status = Command::new("notify-send")
        .args([
            "--app-name=Nixdeck",
            "--expire-time=60000",
            "Nixdeck pairing code",
            &format!("Enter {code} in the Nixdeck Android app to pair this computer."),
        ])
        .status()?;
    if !status.success() {
        return Err("notify-send failed; check the desktop notification service".into());
    }
    Ok(())
}

fn mac_address() -> String {
    let mut interfaces: Vec<_> = fs::read_dir("/sys/class/net")
        .into_iter()
        .flatten()
        .filter_map(Result::ok)
        .filter(|entry| entry.file_name() != "lo")
        .collect();
    interfaces.sort_by_key(|entry| {
        let is_up = fs::read_to_string(entry.path().join("operstate"))
            .map(|state| state.trim() == "up")
            .unwrap_or(false);
        let is_physical = entry.path().join("device").exists();
        (!is_up, !is_physical)
    });
    interfaces
        .into_iter()
        .find_map(|entry| {
            fs::read_to_string(entry.path().join("address"))
                .ok()
                .map(|address| address.trim().to_owned())
                .filter(|address| address.len() == 17 && address != "00:00:00:00:00:00")
        })
        .unwrap_or_else(|| "unknown".to_owned())
}

fn pairing_code() -> Result<String, std::io::Error> {
    let mut random = [0_u8; 4];
    File::open("/dev/urandom")?.read_exact(&mut random)?;
    let value = u32::from_ne_bytes(random) % 1_000_000;
    Ok(format!("{value:06}"))
}

fn configured_service_port() -> Result<u16, Box<dyn std::error::Error>> {
    let port = match env::var("NIXDECK_PORT") {
        Ok(value) => value.parse::<u16>()?,
        Err(_) => DEFAULT_SERVICE_PORT,
    };
    if !(5000..=9000).contains(&port) {
        return Err("NIXDECK_PORT must be between 5000 and 9000".into());
    }
    Ok(port)
}

async fn local_get(port: u16, path: &str) -> Result<String, Box<dyn std::error::Error>> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    stream
        .write_all(
            format!("GET {path} HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                .as_bytes(),
        )
        .await?;
    let mut response = Vec::new();
    stream.read_to_end(&mut response).await?;
    let response = String::from_utf8(response)?;
    let (headers, body) = response
        .split_once("\r\n\r\n")
        .ok_or("invalid response from Nixdeck service")?;
    let status = headers
        .lines()
        .next()
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|status| status.parse::<u16>().ok())
        .ok_or("invalid response from Nixdeck service")?;
    if !(200..300).contains(&status) {
        return Err("Nixdeck service did not return the requested information".into());
    }
    Ok(body.to_owned())
}

async fn service_is_running(port: u16) -> bool {
    local_get(port, "/status")
        .await
        .ok()
        .and_then(|body| serde_json::from_str::<serde_json::Value>(&body).ok())
        .and_then(|status| {
            status
                .get("service")
                .and_then(|name| name.as_str())
                .map(str::to_owned)
        })
        .is_some_and(|name| name == "nixdeck")
}

fn load_tokens(path: &PathBuf) -> HashSet<String> {
    fs::read_to_string(path)
        .ok()
        .and_then(|json| serde_json::from_str(&json).ok())
        .unwrap_or_default()
}

// Keep identity beside pairing state so it survives restarts and interface changes.
fn load_device_id(path: &std::path::Path) -> Result<String, std::io::Error> {
    match fs::read_to_string(path) {
        Ok(id) => {
            let id = id.trim();
            if id.len() != 64 || !id.bytes().all(|byte| byte.is_ascii_hexdigit()) {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::InvalidData,
                    "invalid saved Nixdeck device ID",
                ));
            }
            Ok(id.to_owned())
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            let id = random_token()?;
            fs::write(path, &id)?;
            Ok(id)
        }
        Err(error) => Err(error),
    }
}

async fn handle_client(
    mut stream: TcpStream,
    state: Arc<AppState>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let mut request = Vec::with_capacity(4096);
    let mut chunk = [0_u8; 2048];
    let body_start;
    loop {
        let count = stream.read(&mut chunk).await?;
        if count == 0 {
            return Ok(());
        }
        request.extend_from_slice(&chunk[..count]);
        if request.len() > 32_768 {
            respond(&mut stream, 413, "Request too large", "{}").await?;
            return Ok(());
        }
        if let Some(index) = request.windows(4).position(|window| window == b"\r\n\r\n") {
            body_start = index + 4;
            let headers = String::from_utf8_lossy(&request[..index]);
            let content_length = headers
                .lines()
                .filter_map(|line| line.split_once(':'))
                .find(|(name, _)| name.eq_ignore_ascii_case("content-length"))
                .and_then(|(_, value)| value.trim().parse::<usize>().ok())
                .unwrap_or(0);
            while request.len() < body_start + content_length {
                let count = stream.read(&mut chunk).await?;
                if count == 0 {
                    break;
                }
                request.extend_from_slice(&chunk[..count]);
            }
            break;
        }
    }

    let header_end = body_start - 4;
    let headers = String::from_utf8_lossy(&request[..header_end]);
    let mut lines = headers.lines();
    let request_line = lines.next().unwrap_or_default();
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or_default();
    let path = parts.next().unwrap_or_default();
    let authorization = lines
        .filter_map(|line| line.split_once(':'))
        .find(|(name, _)| name.eq_ignore_ascii_case("authorization"))
        .map(|(_, value)| value.trim().to_owned());
    let body = &request[body_start..];
    let is_loopback = stream
        .peer_addr()
        .map(|address| address.ip().is_loopback())
        .unwrap_or(false);

    match (method, path) {
        ("GET", "/status") if is_loopback => {
            respond(&mut stream, 200, "OK", "{\"service\":\"nixdeck\"}").await?;
        }
        ("GET", "/pairing-code") if is_loopback => {
            respond(
                &mut stream,
                200,
                "OK",
                &serde_json::to_string(&PairResponse {
                    token: state.pair_code.clone(),
                })?,
            )
            .await?;
        }
        ("GET", "/status" | "/pairing-code") => {
            respond(
                &mut stream,
                403,
                "Forbidden",
                "{\"error\":\"local access only\"}",
            )
            .await?;
        }
        ("POST", "/pairing-request") => {
            let mut last = state.last_pair_notification.lock().await;
            if last.is_some_and(|last| last.elapsed() < Duration::from_secs(30)) {
                respond(&mut stream, 429, "Too Many Requests",
                    "{\"error\":\"Pairing was already requested. Check the computer notification or wait 30 seconds.\"}").await?;
                return Ok(());
            }
            *last = Some(Instant::now());
            drop(last);
            let code = state.pair_code.clone();
            let result = tokio::task::spawn_blocking(move || {
                if let Ok(command) = env::var("NIXDECK_PAIR_NOTIFY_COMMAND") {
                    run_command_blocking(&command)
                        .map_err(|_| "notification helper failed".to_string())
                } else {
                    show_pair_notification(&code).map_err(|error| error.to_string())
                }
            })
            .await?;
            if let Err(error) = result {
                eprintln!("Pairing notification failed: {error}");
                respond(&mut stream, 503, "Service Unavailable",
                    "{\"error\":\"Could not show a desktop notification. Run nixdeck pair on the computer to get the code.\"}").await?;
            } else {
                respond(&mut stream, 204, "No Content", "").await?;
            }
        }
        ("POST", "/pair") => {
            let pair: PairRequest = match serde_json::from_slice(body) {
                Ok(pair) => pair,
                Err(_) => {
                    respond(
                        &mut stream,
                        400,
                        "Bad Request",
                        "{\"error\":\"invalid JSON\"}",
                    )
                    .await?;
                    return Ok(());
                }
            };
            if pair.code != state.pair_code {
                respond(
                    &mut stream,
                    403,
                    "Forbidden",
                    "{\"error\":\"invalid pairing code\"}",
                )
                .await?;
                return Ok(());
            }
            let token = random_token()?;
            let mut tokens = state.tokens.lock().await;
            tokens.insert(token.clone());
            fs::write(&state.tokens_path, serde_json::to_vec_pretty(&*tokens)?)?;
            respond(
                &mut stream,
                200,
                "OK",
                &serde_json::to_string(&PairResponse { token })?,
            )
            .await?;
        }
        ("GET", "/commands") => {
            let token = authorization
                .as_deref()
                .and_then(|value| value.strip_prefix("Bearer "));
            let authorized = match token {
                Some(token) => state.tokens.lock().await.contains(token),
                None => false,
            };
            if !authorized {
                respond(
                    &mut stream,
                    401,
                    "Unauthorized",
                    "{\"error\":\"pairing required\"}",
                )
                .await?;
                return Ok(());
            }
            let commands = match load_commands(&state.commands_path) {
                Ok(commands) => commands,
                Err(_) => {
                    respond(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        "{\"error\":\"invalid commands.json\"}",
                    )
                    .await?;
                    return Ok(());
                }
            };
            let body = serde_json::to_string(&CommandsResponse {
                commands: commands.into_keys().collect(),
                battery: battery::read_battery(std::path::Path::new("/sys/class/power_supply")),
            })?;
            respond(&mut stream, 200, "OK", &body).await?;
        }
        ("DELETE", "/pairing") => {
            let token = authorization
                .as_deref()
                .and_then(|value| value.strip_prefix("Bearer "));
            let Some(token) = token else {
                respond(
                    &mut stream,
                    401,
                    "Unauthorized",
                    "{\"error\":\"pairing required\"}",
                )
                .await?;
                return Ok(());
            };
            let mut tokens = state.tokens.lock().await;
            if !tokens.remove(token) {
                respond(
                    &mut stream,
                    401,
                    "Unauthorized",
                    "{\"error\":\"pairing required\"}",
                )
                .await?;
                return Ok(());
            }
            fs::write(&state.tokens_path, serde_json::to_vec_pretty(&*tokens)?)?;
            respond(&mut stream, 204, "No Content", "").await?;
        }
        ("POST", "/run") => {
            let token = authorization
                .as_deref()
                .and_then(|value| value.strip_prefix("Bearer "));
            let authorized = match token {
                Some(token) => state.tokens.lock().await.contains(token),
                None => false,
            };
            if !authorized {
                respond(
                    &mut stream,
                    401,
                    "Unauthorized",
                    "{\"error\":\"pairing required\"}",
                )
                .await?;
                return Ok(());
            }
            let run: RunRequest = match serde_json::from_slice(body) {
                Ok(run) => run,
                Err(_) => {
                    respond(
                        &mut stream,
                        400,
                        "Bad Request",
                        "{\"error\":\"invalid JSON\"}",
                    )
                    .await?;
                    return Ok(());
                }
            };
            let commands = match load_commands(&state.commands_path) {
                Ok(commands) => commands,
                Err(_) => {
                    respond(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        "{\"error\":\"invalid commands.json\"}",
                    )
                    .await?;
                    return Ok(());
                }
            };
            let Some(command) = commands.get(&run.name) else {
                respond(
                    &mut stream,
                    404,
                    "Not Found",
                    "{\"error\":\"unknown command name\"}",
                )
                .await?;
                return Ok(());
            };
            match run_command(command).await {
                Ok(()) => {}
                Err(CommandError::Start(error)) => {
                    respond(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        &serde_json::json!({ "error": format!("could not run command: {error}") })
                            .to_string(),
                    )
                    .await?;
                    return Ok(());
                }
                Err(CommandError::Timeout) => {
                    respond(
                        &mut stream,
                        504,
                        "Gateway Timeout",
                        "{\"error\":\"command timed out after 30 seconds\"}",
                    )
                    .await?;
                    return Ok(());
                }
                Err(CommandError::Exit(status)) => {
                    respond(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        &serde_json::json!({ "error": format!("command failed: {status}") })
                            .to_string(),
                    )
                    .await?;
                    return Ok(());
                }
            }
            respond(&mut stream, 204, "No Content", "").await?;
        }
        _ => respond(&mut stream, 404, "Not Found", "{\"error\":\"not found\"}").await?,
    }
    Ok(())
}

enum CommandError {
    Start(std::io::Error),
    Timeout,
    Exit(std::process::ExitStatus),
}

async fn run_command(command: &str) -> Result<(), CommandError> {
    let command = command.to_owned();
    tokio::task::spawn_blocking(move || run_command_blocking(&command))
        .await
        .map_err(|error| CommandError::Start(std::io::Error::other(error)))?
}

fn run_command_blocking(command: &str) -> Result<(), CommandError> {
    use std::os::unix::process::CommandExt;

    let mut child = Command::new("/bin/sh")
        .arg("-c")
        .arg(command)
        .stdout(Stdio::inherit())
        .stderr(Stdio::inherit())
        .process_group(0)
        .spawn()
        .map_err(CommandError::Start)?;
    let process_group = child.id() as i32;
    let deadline = Instant::now() + Duration::from_secs(30);
    let status;

    loop {
        match child.try_wait().map_err(CommandError::Start)? {
            Some(exit_status) => {
                status = Some(exit_status);
                break;
            }
            None if Instant::now() >= deadline => {
                unsafe { libc::kill(-process_group, libc::SIGKILL) };
                let _ = child.kill();
                let _ = child.wait();
                status = None;
                break;
            }
            None => thread::sleep(Duration::from_millis(50)),
        }
    }
    // End background descendants left by a configured shell command.
    unsafe { libc::kill(-process_group, libc::SIGKILL) };
    match status {
        None => Err(CommandError::Timeout),
        Some(status) if !status.success() => Err(CommandError::Exit(status)),
        Some(_) => Ok(()),
    }
}

#[cfg(test)]
mod command_tests {
    use super::*;

    #[test]
    fn device_identity_survives_restarts_and_is_unique_per_installation() {
        let directory =
            env::temp_dir().join(format!("nixdeck-identity-{}", random_token().unwrap()));
        fs::create_dir(&directory).unwrap();
        let first = directory.join("first.device-id");
        let second = directory.join("second.device-id");
        let id = load_device_id(&first).unwrap();
        assert_eq!(id, load_device_id(&first).unwrap());
        assert_ne!(id, load_device_id(&second).unwrap());
        // Corrupt state must not silently assign a new identity and create duplicates.
        fs::write(&first, "invalid").unwrap();
        assert_eq!(
            load_device_id(&first).unwrap_err().kind(),
            std::io::ErrorKind::InvalidData
        );
        fs::remove_dir_all(directory).unwrap();
    }

    #[test]
    fn commands_include_defaults_and_preserve_custom_overrides() {
        let path = env::temp_dir().join(format!("nixdeck-commands-{}", random_token().unwrap()));
        let defaults = load_commands(&path).unwrap();
        assert_eq!(defaults.len(), 2);
        assert!(defaults["shutdown"].ends_with("poweroff"));
        assert!(defaults["sleep"].ends_with("suspend"));
        fs::write(&path, r#"{"sleep":"custom-sleep","date":"date"}"#).unwrap();
        let commands = load_commands(&path).unwrap();
        assert_eq!(commands["sleep"], "custom-sleep");
        assert_eq!(commands["date"], "date");
        assert!(commands.contains_key("shutdown"));
        fs::write(&path, "{}").unwrap();
        assert_eq!(load_commands(&path).unwrap(), defaults);
        fs::write(&path, "invalid JSON").unwrap();
        assert!(load_commands(&path).is_err());
        fs::remove_file(path).unwrap();
    }

    #[test]
    fn successful_command_succeeds() {
        assert!(run_command_blocking("exit 0").is_ok());
    }

    #[test]
    fn failed_command_preserves_exit_status() {
        assert!(matches!(run_command_blocking("exit 7"),
            Err(CommandError::Exit(status)) if status.code() == Some(7)));
    }

    #[test]
    fn terminated_command_fails() {
        use std::os::unix::process::ExitStatusExt;
        assert!(matches!(run_command_blocking("kill -TERM $$"),
            Err(CommandError::Exit(status)) if status.signal() == Some(libc::SIGTERM)));
    }
}

fn random_token() -> Result<String, std::io::Error> {
    let mut bytes = [0_u8; 32];
    File::open("/dev/urandom")?.read_exact(&mut bytes)?;
    Ok(bytes.iter().map(|byte| format!("{byte:02x}")).collect())
}

async fn respond(
    stream: &mut TcpStream,
    status: u16,
    reason: &str,
    body: &str,
) -> Result<(), std::io::Error> {
    let response = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len(),
    );
    stream.write_all(response.as_bytes()).await
}
