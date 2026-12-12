use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ClientConnectionState {
    Disconnected,
    Discovering,
    Handshaking,
    Connected,
    Authenticated,
    Reconnecting,
    Revoked,
}

#[derive(Debug, Clone)]
pub struct ReconnectBackoff {
    attempt: u32,
    base_ms: u64,
    max_ms: u64,
}

impl ReconnectBackoff {
    pub fn new(base_ms: u64, max_ms: u64) -> Self {
        Self {
            attempt: 0,
            base_ms: base_ms.max(100),
            max_ms: max_ms.max(base_ms),
        }
    }

    pub fn next_delay_ms(&mut self) -> u64 {
        let shift = self.attempt.min(10);
        let delay = self.base_ms.saturating_mul(1u64 << shift).min(self.max_ms);
        self.attempt = self.attempt.saturating_add(1);
        delay
    }

    pub fn reset(&mut self) {
        self.attempt = 0;
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ParsedSseEvent {
    pub id: Option<String>,
    pub event: String,
    pub data: String,
}

/// Parses a single SSE block (`id:`, `event:`, `data:` lines) into a typed event.
pub fn parse_sse_frame(raw_block: &str) -> Option<ParsedSseEvent> {
    let mut id = None;
    let mut event = "message".to_string();
    let mut data_lines = Vec::new();

    for line in raw_block.lines() {
        let trimmed = line.trim_end_matches('\r');
        if trimmed.is_empty() || trimmed.starts_with(':') {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("id:") {
            id = Some(rest.trim().to_string());
        } else if let Some(rest) = trimmed.strip_prefix("event:") {
            event = rest.trim().to_string();
        } else if let Some(rest) = trimmed.strip_prefix("data:") {
            data_lines.push(rest.trim_start().to_string());
        }
    }

    if data_lines.is_empty() {
        return None;
    }

    Some(ParsedSseEvent {
        id,
        event,
        data: data_lines.join("\n"),
    })
}
