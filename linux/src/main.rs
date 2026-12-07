use serde::Deserialize;
use serde::Serialize;
use std::{
    collections::HashSet,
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

#[derive(Serialize)]
struct PairResponse {
    token: String,
}

#[derive(Serialize)]
struct CommandsResponse {
    commands: Vec<String>,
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
}

#[derive(Serialize)]
struct Announcement<'a> {
    protocol: &'static str,
    name: &'a str,
    hostname: String,
    port: u16,
    mac_address: String,
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let name = env::var("NIXDECK_NAME").unwrap_or_else(|_| "Nixdeck computer".into());
    let service_port = match env::var("NIXDECK_PORT") {
        Ok(value) => {
            let port: u16 = value.parse()?;
            if !(5000..=9000).contains(&port) {
                return Err("NIXDECK_PORT must be between 5000 and 9000".into());
            }
            port
        }
        Err(_) => DEFAULT_SERVICE_PORT,
    };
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
    });

    let listener = TcpListener::bind(("0.0.0.0", service_port)).await?;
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
    })?;

    let socket = UdpSocket::bind(("0.0.0.0", 0)).await?;
    socket.set_broadcast(true)?;
    let destination = SocketAddr::from(([255, 255, 255, 255], DISCOVERY_PORT));

    println!("Announcing {name} on UDP port {DISCOVERY_PORT} (service port {service_port})");
    println!("Pairing code: {pair_code}");
    let mut interval = time::interval(ANNOUNCE_INTERVAL);
    loop {
        interval.tick().await;
        if let Err(error) = socket.send_to(&announcement, destination).await {
            eprintln!("Discovery announcement failed: {error}");
        }
    }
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

fn load_tokens(path: &PathBuf) -> HashSet<String> {
    fs::read_to_string(path)
        .ok()
        .and_then(|json| serde_json::from_str(&json).ok())
        .unwrap_or_default()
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

    match (method, path) {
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
            let config = fs::read_to_string(&state.commands_path).unwrap_or_else(|_| "{}".into());
            let commands: std::collections::BTreeMap<String, String> =
                match serde_json::from_str(&config) {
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
            let config = fs::read_to_string(&state.commands_path).unwrap_or_else(|_| "{}".into());
            let commands: std::collections::BTreeMap<String, String> =
                match serde_json::from_str(&config) {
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
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .process_group(0)
        .spawn()
        .map_err(CommandError::Start)?;
    let process_group = child.id() as i32;
    let deadline = Instant::now() + Duration::from_secs(30);
    let timed_out;

    loop {
        match child.try_wait().map_err(CommandError::Start)? {
            Some(_) => {
                timed_out = false;
                break;
            }
            None if Instant::now() >= deadline => {
                unsafe { libc::kill(-process_group, libc::SIGKILL) };
                let _ = child.kill();
                let _ = child.wait();
                timed_out = true;
                break;
            }
            None => thread::sleep(Duration::from_millis(50)),
        }
    }
    // End background descendants left by a configured shell command.
    unsafe { libc::kill(-process_group, libc::SIGKILL) };
    if timed_out {
        return Err(CommandError::Timeout);
    }
    Ok(())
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
