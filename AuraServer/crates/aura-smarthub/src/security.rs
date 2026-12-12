use crate::models::{SmartHubCommandRequest, SmartHubError};
use aura_db::{Database, Principal, SmartHubEntityRecord};

/// Maps a normalized SmartHub action to a Home Assistant `(domain, service)` pair
/// and enforces AuraGuard authorization policies.
pub fn authorize_and_resolve_service(
    db: &Database,
    principal: &Principal,
    entity: &SmartHubEntityRecord,
    req: &SmartHubCommandRequest,
) -> Result<(&'static str, &'static str), SmartHubError> {
    if !entity.available {
        return Err(SmartHubError::EntityNotFound(entity.entity_id.clone()));
    }

    // Hard prohibition: Jarvis can NEVER actuate physical security devices or locks
    if req
        .actor
        .as_deref()
        .map(|a| a.eq_ignore_ascii_case("jarvis"))
        .unwrap_or(false)
        && entity.is_security_sensitive
    {
        let _ = db.record_guard_event(
            "WARN",
            "jarvis_smarthub_blocked",
            &format!(
                "Blocked Jarvis attempt to actuate security-sensitive SmartHub entity '{}'.",
                entity.entity_id
            ),
        );
        return Err(SmartHubError::Forbidden(
            "Jarvis is prohibited from unlocking doors, opening entry covers, or disarming alarms"
                .to_string(),
        ));
    }

    let action = req.action.trim().to_ascii_lowercase();
    let (domain, service, is_sensitive_op) = match (entity.domain.as_str(), action.as_str()) {
        ("light", "turn_on") => ("light", "turn_on", false),
        ("light", "turn_off") => ("light", "turn_off", false),
        ("light", "toggle") => ("light", "toggle", false),
        ("light", "set_brightness") => ("light", "set_brightness", false),
        ("switch", "turn_on") => ("switch", "turn_on", false),
        ("switch", "turn_off") => ("switch", "turn_off", false),
        ("switch", "toggle") => ("switch", "toggle", false),
        ("fan", "turn_on") => ("fan", "turn_on", false),
        ("fan", "turn_off") => ("fan", "turn_off", false),
        ("fan", "set_percentage") => ("fan", "set_percentage", false),
        ("climate", "set_temperature") => ("climate", "set_temperature", false),
        ("climate", "set_hvac_mode") => ("climate", "set_hvac_mode", false),
        ("media_player", "media_play_pause") => ("media_player", "media_play_pause", false),
        ("media_player", "volume_set") => ("media_player", "volume_set", false),
        ("scene", "turn_on") | ("scene", "activate") => ("scene", "turn_on", false),
        ("automation", "trigger") => ("automation", "trigger", false),
        ("cover", "close_cover") | ("cover", "close") => ("cover", "close_cover", false),
        ("cover", "stop_cover") | ("cover", "stop") => ("cover", "stop_cover", false),
        ("cover", "open_cover") | ("cover", "open") => {
            ("cover", "open_cover", entity.is_security_sensitive)
        }
        ("lock", "lock") => ("lock", "lock", false),
        ("lock", "unlock") => ("lock", "unlock", true),
        ("alarm_control_panel", "alarm_arm_home") => {
            ("alarm_control_panel", "alarm_arm_home", false)
        }
        ("alarm_control_panel", "alarm_arm_away") => {
            ("alarm_control_panel", "alarm_arm_away", false)
        }
        ("alarm_control_panel", "alarm_disarm") => ("alarm_control_panel", "alarm_disarm", true),
        _ => {
            return Err(SmartHubError::ServiceRejected(format!(
                "Unsupported action '{}' for domain '{}'",
                req.action, entity.domain
            )));
        }
    };

    if is_sensitive_op {
        if !principal.is_admin() {
            let _ = db.record_guard_event(
                "WARN",
                "smarthub_sensitive_denied",
                &format!(
                    "Non-admin '{}' denied sensitive SmartHub action '{}.{}' on '{}'.",
                    principal.username, domain, service, entity.entity_id
                ),
            );
            return Err(SmartHubError::Forbidden(
                "Administrator authorization required for locks, alarms, and entry doors"
                    .to_string(),
            ));
        }
        if !req.confirm_sensitive {
            return Err(SmartHubError::ElevatedConfirmationRequired);
        }
        let _ = db.record_guard_event(
            "INFO",
            "smarthub_sensitive_actuation",
            &format!(
                "Admin '{}' executed '{}.{}' on '{}' with elevated confirmation.",
                principal.username, domain, service, entity.entity_id
            ),
        );
    }

    Ok((domain, service))
}
