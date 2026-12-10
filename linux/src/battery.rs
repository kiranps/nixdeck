use serde::Serialize;
use std::{fs, path::Path};

#[derive(Debug, PartialEq, Serialize)]
pub struct BatteryInfo {
    pub percentage: u8,
    pub status: &'static str,
}

struct Reading {
    percentage: f64,
    energy: Option<(f64, f64)>,
    status: &'static str,
}

fn attribute(path: &Path, name: &str) -> Option<String> {
    fs::read_to_string(path.join(name))
        .ok()
        .map(|value| value.trim().to_owned())
}

fn amounts(path: &Path, prefix: &str) -> Option<(f64, f64)> {
    let now: f64 = attribute(path, &format!("{prefix}_now"))?.parse().ok()?;
    let full: f64 = attribute(path, &format!("{prefix}_full"))?.parse().ok()?;
    (now.is_finite() && full.is_finite() && now >= 0.0 && full > 0.0).then_some((now, full))
}

fn reading(path: &Path) -> Option<Reading> {
    if attribute(path, "type")?.as_str() != "Battery"
        || attribute(path, "scope").as_deref() == Some("Device")
        || attribute(path, "present").as_deref() == Some("0")
    {
        return None;
    }
    let energy = amounts(path, "energy");
    let percentage = attribute(path, "capacity")
        .and_then(|value| value.parse::<u8>().ok())
        .filter(|value| *value <= 100)
        .map(f64::from)
        .or_else(|| {
            energy
                .or_else(|| amounts(path, "charge"))
                .map(|(now, full)| now / full * 100.0)
        })?;
    let status = match attribute(path, "status").as_deref() {
        Some("Charging") => "charging",
        Some("Discharging") => "discharging",
        Some("Full") => "full",
        Some("Not charging") => "not_charging",
        _ => "unknown",
    };
    Some(Reading {
        percentage: percentage.clamp(0.0, 100.0),
        energy,
        status,
    })
}

/// Read system batteries only; peripherals such as Bluetooth mice are excluded.
pub fn read_battery(directory: &Path) -> Option<BatteryInfo> {
    let readings: Vec<_> = fs::read_dir(directory)
        .ok()?
        .flatten()
        .filter_map(|entry| reading(&entry.path()))
        .collect();
    if readings.is_empty() {
        return None;
    }
    // Weight multiple batteries by energy when all expose it. Never mix µWh and µAh.
    let percentage = if readings.len() > 1 && readings.iter().all(|value| value.energy.is_some()) {
        let (now, full) = readings
            .iter()
            .filter_map(|value| value.energy)
            .fold((0.0, 0.0), |(total_now, total_full), (now, full)| {
                (total_now + now, total_full + full)
            });
        now / full * 100.0
    } else {
        readings.iter().map(|value| value.percentage).sum::<f64>() / readings.len() as f64
    };
    let status = if readings.iter().any(|value| value.status == "charging") {
        "charging"
    } else if readings.iter().any(|value| value.status == "discharging") {
        "discharging"
    } else if readings.iter().all(|value| value.status == "full") {
        "full"
    } else if readings.iter().any(|value| value.status == "not_charging") {
        "not_charging"
    } else {
        "unknown"
    };
    Some(BatteryInfo {
        percentage: percentage.clamp(0.0, 100.0).round() as u8,
        status,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};
    static NEXT: AtomicU64 = AtomicU64::new(0);
    struct Supplies(std::path::PathBuf);
    impl Supplies {
        fn new() -> Self {
            let path = std::env::temp_dir().join(format!(
                "nixdeck-battery-{}-{}-{}",
                std::process::id(),
                std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .unwrap()
                    .as_nanos(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir(&path).unwrap();
            Self(path)
        }
        fn add(&self, name: &str, attributes: &[(&str, &str)]) {
            let path = self.0.join(name);
            fs::create_dir_all(&path).unwrap();
            for (key, value) in attributes {
                fs::write(path.join(key), value).unwrap();
            }
        }
    }
    impl Drop for Supplies {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn reports_system_battery_and_ignores_peripherals_and_ac() {
        let supplies = Supplies::new();
        supplies.add(
            "BAT1",
            &[
                ("type", "Battery\n"),
                ("scope", "System"),
                ("capacity", "73\n"),
                ("status", "Charging\n"),
            ],
        );
        supplies.add(
            "mouse",
            &[("type", "Battery"), ("scope", "Device"), ("capacity", "10")],
        );
        supplies.add("AC", &[("type", "Mains"), ("capacity", "100")]);
        assert_eq!(
            read_battery(&supplies.0),
            Some(BatteryInfo {
                percentage: 73,
                status: "charging"
            })
        );
        supplies.add("BAT1", &[("capacity", "61"), ("status", "Discharging")]);
        assert_eq!(
            read_battery(&supplies.0),
            Some(BatteryInfo {
                percentage: 61,
                status: "discharging"
            })
        );
    }

    #[test]
    fn no_battery_or_unreadable_data_omits_metric() {
        let supplies = Supplies::new();
        assert_eq!(read_battery(&supplies.0), None);
        supplies.add("BAT0", &[("type", "Battery"), ("capacity", "bad")]);
        supplies.add(
            "BAT1",
            &[("type", "Battery"), ("capacity", "99"), ("present", "0")],
        );
        assert_eq!(read_battery(&supplies.0), None);
        assert_eq!(read_battery(&supplies.0.join("missing")), None);
    }

    #[test]
    fn combines_energy_without_mixing_charge_units() {
        let supplies = Supplies::new();
        supplies.add(
            "BAT0",
            &[
                ("type", "Battery"),
                ("energy_now", "10"),
                ("energy_full", "20"),
                ("status", "Discharging"),
            ],
        );
        supplies.add(
            "BAT1",
            &[
                ("type", "Battery"),
                ("energy_now", "60"),
                ("energy_full", "80"),
                ("status", "Discharging"),
            ],
        );
        assert_eq!(read_battery(&supplies.0).unwrap().percentage, 70);
        supplies.add(
            "BAT1",
            &[
                ("energy_full", "0"),
                ("charge_now", "80"),
                ("charge_full", "100"),
            ],
        );
        assert_eq!(read_battery(&supplies.0).unwrap().percentage, 65);
    }
}
