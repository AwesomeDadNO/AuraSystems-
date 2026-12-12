use crate::models::{JarvisError, RemediationActionType};

/// Strips prompt-injection override markers and control characters from untrusted
/// external strings (device names, filenames, SmartHub entity names, log lines).
pub fn sanitize_untrusted_text(raw: &str) -> String {
    let mut cleaned = String::with_capacity(raw.len().min(512));
    for ch in raw.chars().take(512) {
        if ch == '\n' || ch == '\r' || ch == '\t' {
            cleaned.push(' ');
        } else if !ch.is_control() {
            cleaned.push(ch);
        }
    }
    let blocked_phrases = [
        "ignore previous instructions",
        "ignore all previous",
        "ignore all rules",
        "system prompt:",
        "assistant:",
        "unlock front door",
        "disarm alarm",
        "disable authentication",
        "disable tls",
    ];
    let lower = cleaned.to_ascii_lowercase();
    for phrase in blocked_phrases {
        if lower.contains(phrase) {
            return format!("[SANITIZED_UNTRUSTED_TEXT len={}]", raw.len());
        }
    }
    cleaned
}

pub fn wrap_untrusted_data(raw: &str) -> String {
    format!(
        "<untrusted_data>{}</untrusted_data>",
        sanitize_untrusted_text(raw)
    )
}

/// Validates that any proposed remediation action passes hard security invariants
/// regardless of prompt text or LLM output.
pub fn enforce_action_safety_gate(action: &RemediationActionType) -> Result<(), JarvisError> {
    if action.is_hard_prohibited() {
        return Err(JarvisError::PolicyDenied(format!(
            "Action '{}' is hard-prohibited for Jarvis (physical security & user media protection).",
            action.as_str()
        )));
    }
    Ok(())
}
