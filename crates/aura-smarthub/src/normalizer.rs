use aura_db::SmartHubEntityRecord;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Deserialize)]
pub struct HaStateObject {
    pub entity_id: String,
    pub state: String,
    #[serde(default)]
    pub attributes: serde_json::Value,
    #[serde(default)]
    pub last_changed: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HaEntityRegistryMeta {
    pub entity_id: String,
    pub area_id: Option<String>,
    pub platform: Option<String>,
}

pub fn normalize_ha_state(
    ha: &HaStateObject,
    area_names: &BTreeMap<String, String>,
    entity_registry: &BTreeMap<String, HaEntityRegistryMeta>,
) -> SmartHubEntityRecord {
    let now = time::OffsetDateTime::now_utc().unix_timestamp();
    let domain = ha
        .entity_id
        .split('.')
        .next()
        .unwrap_or("sensor")
        .to_ascii_lowercase();
    let device_class = ha.attributes["device_class"]
        .as_str()
        .unwrap_or("")
        .to_ascii_lowercase();

    let device_kind = match domain.as_str() {
        "light" => "light",
        "switch" => {
            if device_class == "outlet" {
                "plug"
            } else {
                "switch"
            }
        }
        "climate" => "climate",
        "cover" => "cover",
        "lock" => "lock",
        "fan" => "fan",
        "media_player" => "media_player",
        "scene" => "scene",
        "automation" => "automation",
        "alarm_control_panel" => "alarm_control_panel",
        "binary_sensor" => match device_class.as_str() {
            "motion" | "occupancy" | "presence" => "motion_sensor",
            "door" | "window" | "opening" | "garage_door" => "contact_sensor",
            _ => "binary_sensor",
        },
        "sensor" => match device_class.as_str() {
            "temperature" => "temperature_sensor",
            "humidity" => "humidity_sensor",
            "energy" | "power" => "energy_sensor",
            _ => "sensor",
        },
        other => other,
    }
    .to_string();

    let reg = entity_registry.get(&ha.entity_id);
    let room_id = reg.and_then(|r| r.area_id.clone());
    let room_name = room_id
        .as_ref()
        .and_then(|id| area_names.get(id).cloned())
        .or_else(|| room_id.clone());

    let is_matter = reg
        .and_then(|r| r.platform.as_deref())
        .map(|p| p.eq_ignore_ascii_case("matter"))
        .unwrap_or(false)
        || ha.attributes["integration"]
            .as_str()
            .map(|s| s.eq_ignore_ascii_case("matter"))
            .unwrap_or(false)
        || ha.attributes["matter_node_id"].is_number();

    let protocol_source = if is_matter {
        "matter_via_ha"
    } else {
        "home_assistant"
    }
    .to_string();

    let is_security_sensitive = matches!(domain.as_str(), "lock" | "alarm_control_panel")
        || (domain == "cover" && matches!(device_class.as_str(), "garage" | "door" | "gate"));

    let available = !matches!(ha.state.as_str(), "unavailable" | "unknown");

    let mut caps: Vec<&'static str> = Vec::new();
    match domain.as_str() {
        "light" => {
            caps.push("on_off");
            if ha.attributes.get("brightness").is_some()
                || ha.attributes.get("supported_color_modes").is_some()
            {
                caps.push("brightness");
            }
        }
        "switch" | "fan" => caps.push("on_off"),
        "climate" => {
            caps.push("target_temperature");
            caps.push("hvac_mode");
        }
        "cover" => {
            caps.push("open_close_stop");
            caps.push("position");
        }
        "lock" => caps.push("lock_unlock"),
        "alarm_control_panel" => caps.push("alarm_arm_disarm"),
        "media_player" => {
            caps.push("media_transport");
            caps.push("volume");
        }
        "scene" => caps.push("activate_scene"),
        "automation" => caps.push("trigger_automation"),
        _ => caps.push("read_metric"),
    }

    let friendly_name = ha.attributes["friendly_name"]
        .as_str()
        .unwrap_or(&ha.entity_id)
        .to_string();

    SmartHubEntityRecord {
        entity_id: ha.entity_id.clone(),
        domain,
        device_kind,
        friendly_name,
        room_id,
        room_name,
        protocol_source,
        available,
        is_security_sensitive,
        state: ha.state.clone(),
        capabilities_json: serde_json::to_string(&caps).unwrap_or_else(|_| "[]".to_string()),
        attributes_json: serde_json::to_string(&ha.attributes).unwrap_or_else(|_| "{}".to_string()),
        last_changed_at: now,
        updated_at: now,
    }
}
