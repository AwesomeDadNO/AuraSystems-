use crate::events::{EventBus, EventKind};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use thiserror::Error;

const COMMAND_DEDUP_CAPACITY: usize = 512;

#[derive(Error, Debug, PartialEq, Eq)]
pub enum PlaybackError {
    #[error("Playback session or target device not found")]
    SessionNotFound,
    #[error("Forbidden: cross-profile remote control denied")]
    Forbidden,
    #[error("Queue revision conflict: expected {expected}, current is {actual}")]
    QueueRevisionConflict { expected: u64, actual: u64 },
    #[error("Receiver does not advertise capability '{0}'")]
    UnsupportedCapability(String),
    #[error("Target transfer receiver '{0}' is offline or does not support media")]
    TransferTargetUnavailable(String),
    #[error("Invalid remote command: {0}")]
    InvalidCommand(String),
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum PlaybackState {
    Idle,
    Playing,
    Paused,
    Buffering,
    Stopped,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RepeatMode {
    Off,
    All,
    One,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct QueueItem {
    pub queue_item_id: String,
    pub media_id: String,
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub media_type: String, // "audio" | "video"
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub stream_url: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ActivePlaybackSession {
    pub session_id: String,
    pub playback_device_id: String,
    pub controller_device_id: Option<String>,
    pub profile_id: String,
    pub current_media: Option<QueueItem>,
    pub playback_state: PlaybackState,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub queue: Vec<QueueItem>,
    pub queue_revision: u64,
    pub repeat_mode: RepeatMode,
    pub shuffle_mode: bool,
    pub capabilities: BTreeSet<String>,
    pub volume_percent: Option<u8>,
    pub last_update_ms: i64,
}

/// Remote playback command matching `AuraAmp/API.md:70-84` & `collected-api.md:156-165` + full Section 9.2 capabilities.
#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct RemoteCommandRequest {
    #[serde(default)]
    pub command_id: Option<String>,
    pub target_device_id: String,
    pub action: String,
    #[serde(default)]
    pub expected_queue_revision: Option<u64>,
    #[serde(default)]
    pub payload: serde_json::Value,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteCommandAck {
    pub command_id: String,
    pub duplicate_ignored: bool,
    pub target_device_id: String,
    pub action: String,
    pub queue_revision: u64,
    pub status: String,
}

/// Authoritative receiver state report (`POST /api/v1/remote/state`).
/// AuraServer never fabricates playback state; receivers publish their actual state here.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ReceiverStateReport {
    #[serde(alias = "device_id")]
    pub playback_device_id: Option<String>,
    #[serde(alias = "media_id")]
    pub media_id: Option<String>,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album: Option<String>,
    #[serde(alias = "media_type")]
    pub media_type: Option<String>,
    #[serde(default)]
    pub state: Option<PlaybackState>,
    #[serde(alias = "position_ms", default)]
    pub position_ms: u64,
    #[serde(alias = "duration_ms", default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub queue: Option<Vec<QueueItem>>,
    #[serde(default)]
    pub repeat_mode: Option<RepeatMode>,
    #[serde(default)]
    pub shuffle_mode: Option<bool>,
    #[serde(default)]
    pub volume_percent: Option<u8>,
    #[serde(default)]
    pub capabilities: Option<BTreeSet<String>>,
}

#[derive(Clone)]
pub struct PlaybackSessionManager {
    sessions_by_device: Arc<Mutex<HashMap<String, ActivePlaybackSession>>>,
    seen_commands: Arc<Mutex<VecDeque<(String, RemoteCommandAck)>>>,
    events: EventBus,
}

fn now_ms() -> i64 {
    (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64
}

fn gen_short_id(prefix: &str) -> String {
    let mut b = [0u8; 6];
    rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut b);
    format!("{}_{}", prefix, hex::encode(b))
}

impl PlaybackSessionManager {
    pub fn new(events: EventBus) -> Self {
        Self {
            sessions_by_device: Arc::new(Mutex::new(HashMap::new())),
            seen_commands: Arc::new(Mutex::new(VecDeque::with_capacity(COMMAND_DEDUP_CAPACITY))),
            events,
        }
    }

    /// Receiver reports its authoritative playback state (`POST /api/v1/remote/state`).
    pub fn report_receiver_state(
        &self,
        device_id: &str,
        profile_id: &str,
        report: ReceiverStateReport,
    ) -> ActivePlaybackSession {
        let ts = now_ms();
        let mut guard = self
            .sessions_by_device
            .lock()
            .expect("playback session mutex");
        let entry = guard
            .entry(device_id.to_string())
            .or_insert_with(|| ActivePlaybackSession {
                session_id: gen_short_id("sess"),
                playback_device_id: device_id.to_string(),
                controller_device_id: None,
                profile_id: profile_id.to_string(),
                current_media: None,
                playback_state: PlaybackState::Idle,
                position_ms: 0,
                duration_ms: 0,
                queue: Vec::new(),
                queue_revision: 1,
                repeat_mode: RepeatMode::Off,
                shuffle_mode: false,
                capabilities: BTreeSet::from([
                    "play".to_string(),
                    "pause".to_string(),
                    "seek".to_string(),
                    "queue".to_string(),
                    "transfer".to_string(),
                ]),
                volume_percent: None,
                last_update_ms: ts,
            });

        let prev_media_id = entry.current_media.as_ref().map(|m| m.media_id.clone());
        let prev_state = entry.playback_state;

        entry.profile_id = profile_id.to_string();
        entry.position_ms = report.position_ms;
        entry.duration_ms = report.duration_ms;
        if let Some(st) = report.state {
            entry.playback_state = st;
        }
        if let Some(rep) = report.repeat_mode {
            entry.repeat_mode = rep;
        }
        if let Some(shuf) = report.shuffle_mode {
            entry.shuffle_mode = shuf;
        }
        if let Some(vol) = report.volume_percent {
            entry.volume_percent = Some(vol.min(100));
        }
        if let Some(caps) = report.capabilities {
            entry.capabilities = caps;
        }
        if let Some(q) = report.queue {
            entry.queue = q;
            entry.queue_revision += 1;
        }
        if let Some(mid) = report.media_id {
            if mid.trim().is_empty() {
                entry.current_media = None;
            } else {
                entry.current_media = Some(QueueItem {
                    queue_item_id: gen_short_id("qi"),
                    media_id: mid,
                    title: report.title.unwrap_or_default(),
                    artist: report.artist.unwrap_or_default(),
                    album: report.album.unwrap_or_default(),
                    media_type: report.media_type.unwrap_or_else(|| "audio".to_string()),
                    duration_ms: report.duration_ms,
                    stream_url: None,
                });
            }
        }
        entry.last_update_ms = ts;
        let snapshot = entry.clone();
        drop(guard);

        let evt_kind = if snapshot.current_media.as_ref().map(|m| &m.media_id)
            != prev_media_id.as_ref()
            && snapshot.current_media.is_some()
        {
            EventKind::TrackChanged
        } else if snapshot.playback_state != prev_state {
            match snapshot.playback_state {
                PlaybackState::Playing if prev_state == PlaybackState::Paused => {
                    EventKind::PlaybackResumed
                }
                PlaybackState::Playing => EventKind::PlaybackStarted,
                PlaybackState::Paused => EventKind::PlaybackPaused,
                PlaybackState::Stopped | PlaybackState::Idle => EventKind::PlaybackStopped,
                PlaybackState::Buffering => EventKind::PlaybackProgress,
            }
        } else {
            EventKind::PlaybackProgress
        };

        self.events.publish(
            evt_kind,
            Some(device_id.to_string()),
            None,
            Some(profile_id.to_string()),
            Some(snapshot.queue_revision as i64),
            serde_json::to_value(&snapshot).unwrap_or(serde_json::Value::Null),
        );

        snapshot
    }

    pub fn list_sessions_for_profile(
        &self,
        profile_id: &str,
        is_admin: bool,
    ) -> Vec<ActivePlaybackSession> {
        let guard = match self.sessions_by_device.lock() {
            Ok(g) => g,
            Err(_) => return Vec::new(),
        };
        guard
            .values()
            .filter(|s| is_admin || s.profile_id == profile_id)
            .cloned()
            .collect()
    }

    pub fn get_device_session(&self, device_id: &str) -> Option<ActivePlaybackSession> {
        self.sessions_by_device
            .lock()
            .ok()
            .and_then(|g| g.get(device_id).cloned())
    }

    /// Validates, authorizes, deduplicates, applies queue/transfer coordination, and dispatches a remote command.
    pub fn dispatch_command(
        &self,
        caller_device_id: Option<&str>,
        caller_profile_id: &str,
        caller_is_admin: bool,
        cmd: RemoteCommandRequest,
    ) -> Result<RemoteCommandAck, PlaybackError> {
        let cmd_id = cmd
            .command_id
            .clone()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| gen_short_id("cmd"));

        // 1. Idempotency check: prevent duplicate command execution after reconnect
        if let Ok(seen) = self.seen_commands.lock() {
            if let Some((_, prev_ack)) = seen.iter().find(|(id, _)| id == &cmd_id) {
                let mut dup = prev_ack.clone();
                dup.duplicate_ignored = true;
                return Ok(dup);
            }
        }

        let action_upper = cmd.action.trim().to_uppercase();
        if action_upper.is_empty() {
            return Err(PlaybackError::InvalidCommand("Empty action".to_string()));
        }

        // Handle safe two-phase Playback Transfer (`HANDOFF` / `TRANSFER_PLAYBACK`)
        if action_upper == "HANDOFF" || action_upper == "TRANSFER_PLAYBACK" {
            let ack = self.handle_playback_transfer(
                caller_device_id,
                caller_profile_id,
                caller_is_admin,
                &cmd_id,
                &cmd,
            )?;
            self.remember_command(&cmd_id, &ack);
            return Ok(ack);
        }

        let mut guard = self
            .sessions_by_device
            .lock()
            .map_err(|_| PlaybackError::SessionNotFound)?;

        let session = guard
            .get_mut(&cmd.target_device_id)
            .ok_or(PlaybackError::SessionNotFound)?;

        if !caller_is_admin && session.profile_id != caller_profile_id {
            return Err(PlaybackError::Forbidden);
        }

        if let Some(expected_rev) = cmd.expected_queue_revision {
            if expected_rev != session.queue_revision {
                return Err(PlaybackError::QueueRevisionConflict {
                    expected: expected_rev,
                    actual: session.queue_revision,
                });
            }
        }

        // Volume capability enforcement (Section 9.2: volume is a capability, not mandatory)
        if action_upper == "SET_VOLUME" || action_upper == "VOLUME" {
            if !session.capabilities.contains("volume") {
                return Err(PlaybackError::UnsupportedCapability("volume".to_string()));
            }
            let vol = cmd
                .payload
                .get("volumePercent")
                .or_else(|| cmd.payload.get("volume"))
                .and_then(|v| v.as_u64())
                .ok_or_else(|| {
                    PlaybackError::InvalidCommand("Missing volumePercent".to_string())
                })?;
            session.volume_percent = Some((vol.min(100)) as u8);
        }

        // Incremental ordered queue operations (Section 9.3)
        let mut queue_mutated = false;
        match action_upper.as_str() {
            "ADD_TO_QUEUE" => {
                let item = Self::parse_queue_item(&cmd.payload)?;
                session.queue.push(item);
                session.queue_revision += 1;
                queue_mutated = true;
            }
            "PLAY_NEXT" => {
                let item = Self::parse_queue_item(&cmd.payload)?;
                session.queue.insert(0, item);
                session.queue_revision += 1;
                queue_mutated = true;
            }
            "REMOVE_FROM_QUEUE" => {
                let qid = cmd
                    .payload
                    .get("queueItemId")
                    .and_then(|v| v.as_str())
                    .ok_or_else(|| {
                        PlaybackError::InvalidCommand("Missing queueItemId".to_string())
                    })?;
                let before = session.queue.len();
                session.queue.retain(|i| i.queue_item_id != qid);
                if session.queue.len() != before {
                    session.queue_revision += 1;
                    queue_mutated = true;
                }
            }
            "REORDER_QUEUE" => {
                let from = cmd
                    .payload
                    .get("fromIndex")
                    .and_then(|v| v.as_u64())
                    .ok_or_else(|| PlaybackError::InvalidCommand("Missing fromIndex".to_string()))?
                    as usize;
                let to = cmd
                    .payload
                    .get("toIndex")
                    .and_then(|v| v.as_u64())
                    .ok_or_else(|| PlaybackError::InvalidCommand("Missing toIndex".to_string()))?
                    as usize;
                if from >= session.queue.len() || to >= session.queue.len() {
                    return Err(PlaybackError::InvalidCommand(
                        "Queue reorder index out of bounds".to_string(),
                    ));
                }
                let item = session.queue.remove(from);
                session.queue.insert(to, item);
                session.queue_revision += 1;
                queue_mutated = true;
            }
            "CLEAR_QUEUE" => {
                session.queue.clear();
                session.queue_revision += 1;
                queue_mutated = true;
            }
            "SHUFFLE" => {
                if let Some(shuf) = cmd.payload.get("enabled").and_then(|v| v.as_bool()) {
                    session.shuffle_mode = shuf;
                } else {
                    session.shuffle_mode = !session.shuffle_mode;
                }
            }
            "REPEAT" => {
                let mode_str = cmd
                    .payload
                    .get("mode")
                    .and_then(|v| v.as_str())
                    .unwrap_or("OFF")
                    .to_uppercase();
                session.repeat_mode = match mode_str.as_str() {
                    "ONE" => RepeatMode::One,
                    "ALL" => RepeatMode::All,
                    _ => RepeatMode::Off,
                };
            }
            "PLAY" | "RESUME" | "PAUSE" | "STOP" | "NEXT" | "PREVIOUS" | "SEEK" | "PLAY_TARGET"
            | "PLAY_SELECTED" | "PLAY_NEXT_EPISODE" | "CHANGE_TRACK" | "SET_VOLUME" | "VOLUME" => {}
            other => {
                return Err(PlaybackError::InvalidCommand(format!(
                    "Unsupported remote command '{}'",
                    other
                )));
            }
        }

        session.controller_device_id = caller_device_id.map(str::to_string);
        let q_rev = session.queue_revision;
        let prof_id = session.profile_id.clone();
        let queue_snapshot = if queue_mutated {
            Some(session.queue.clone())
        } else {
            None
        };
        drop(guard);

        // Deliver command envelope over real-time event bus strictly to `target_device_id`
        self.events.publish(
            EventKind::EnvelopeDispatched,
            caller_device_id.map(str::to_string),
            Some(cmd.target_device_id.clone()),
            Some(prof_id.clone()),
            Some(q_rev as i64),
            serde_json::json!({
                "commandId": cmd_id,
                "module": "remote",
                "action": action_upper,
                "queueRevision": q_rev,
                "payload": cmd.payload,
            }),
        );

        if let Some(updated_q) = queue_snapshot {
            self.events.publish(
                EventKind::QueueUpdated,
                caller_device_id.map(str::to_string),
                None,
                Some(prof_id),
                Some(q_rev as i64),
                serde_json::json!({
                    "deviceId": cmd.target_device_id,
                    "queueRevision": q_rev,
                    "queue": updated_q,
                }),
            );
        }

        let ack = RemoteCommandAck {
            command_id: cmd_id.clone(),
            duplicate_ignored: false,
            target_device_id: cmd.target_device_id,
            action: action_upper,
            queue_revision: q_rev,
            status: "dispatched".to_string(),
        };
        self.remember_command(&cmd_id, &ack);
        Ok(ack)
    }

    fn handle_playback_transfer(
        &self,
        caller_device_id: Option<&str>,
        caller_profile_id: &str,
        caller_is_admin: bool,
        cmd_id: &str,
        cmd: &RemoteCommandRequest,
    ) -> Result<RemoteCommandAck, PlaybackError> {
        let source_device_id = cmd
            .payload
            .get("sourceDeviceId")
            .or_else(|| cmd.payload.get("source_device_id"))
            .and_then(|v| v.as_str())
            .ok_or_else(|| {
                PlaybackError::InvalidCommand("Missing sourceDeviceId for transfer".to_string())
            })?;
        let target_id = cmd.target_device_id.trim();

        let mut guard = self
            .sessions_by_device
            .lock()
            .map_err(|_| PlaybackError::SessionNotFound)?;

        let source = guard
            .get(source_device_id)
            .cloned()
            .ok_or(PlaybackError::SessionNotFound)?;
        if !caller_is_admin && source.profile_id != caller_profile_id {
            return Err(PlaybackError::Forbidden);
        }

        let target = guard
            .get(target_id)
            .cloned()
            .ok_or_else(|| PlaybackError::TransferTargetUnavailable(target_id.to_string()))?;
        if !caller_is_admin && target.profile_id != caller_profile_id {
            return Err(PlaybackError::Forbidden);
        }

        // Verify media compatibility before committing transfer (e.g. audio-only speaker cannot accept video)
        if let Some(ref media) = source.current_media {
            if media.media_type == "video" && target.capabilities.contains("audio_only") {
                return Err(PlaybackError::TransferTargetUnavailable(format!(
                    "Receiver '{}' supports audio only",
                    target_id
                )));
            }
        }

        // Stage transferred state onto target receiver first, preserving media, position, queue, repeat & shuffle
        let next_rev = target.queue_revision + 1;
        if let Some(t_mut) = guard.get_mut(target_id) {
            t_mut.current_media = source.current_media.clone();
            t_mut.position_ms = source.position_ms;
            t_mut.duration_ms = source.duration_ms;
            t_mut.queue = source.queue.clone();
            t_mut.queue_revision = next_rev;
            t_mut.repeat_mode = source.repeat_mode;
            t_mut.shuffle_mode = source.shuffle_mode;
            t_mut.controller_device_id = caller_device_id.map(str::to_string);
            t_mut.playback_state = PlaybackState::Playing;
            t_mut.last_update_ms = now_ms();
        }
        // Only after target session has accepted the transfer state, pause/stop source session
        if let Some(s_mut) = guard.get_mut(source_device_id) {
            s_mut.playback_state = PlaybackState::Paused;
            s_mut.last_update_ms = now_ms();
        }
        drop(guard);

        self.events.publish(
            EventKind::EnvelopeDispatched,
            caller_device_id.map(str::to_string),
            Some(target_id.to_string()),
            Some(source.profile_id.clone()),
            Some(next_rev as i64),
            serde_json::json!({
                "commandId": cmd_id,
                "module": "remote",
                "action": "TRANSFER_ACCEPT",
                "fromDeviceId": source_device_id,
                "currentMedia": source.current_media,
                "positionMs": source.position_ms,
                "queue": source.queue,
                "repeatMode": source.repeat_mode,
                "shuffleMode": source.shuffle_mode,
            }),
        );
        self.events.publish(
            EventKind::EnvelopeDispatched,
            caller_device_id.map(str::to_string),
            Some(source_device_id.to_string()),
            Some(source.profile_id),
            None,
            serde_json::json!({
                "commandId": cmd_id,
                "module": "remote",
                "action": "PAUSE_AFTER_TRANSFER",
                "transferredTo": target_id,
            }),
        );

        Ok(RemoteCommandAck {
            command_id: cmd_id.to_string(),
            duplicate_ignored: false,
            target_device_id: target_id.to_string(),
            action: "TRANSFER_PLAYBACK".to_string(),
            queue_revision: next_rev,
            status: "transferred".to_string(),
        })
    }

    fn parse_queue_item(val: &serde_json::Value) -> Result<QueueItem, PlaybackError> {
        let item_obj = val.get("item").unwrap_or(val);
        let media_id = item_obj
            .get("mediaId")
            .or_else(|| item_obj.get("media_id"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        if media_id.is_empty() {
            return Err(PlaybackError::InvalidCommand(
                "Queue item missing mediaId".to_string(),
            ));
        }
        let qid = item_obj
            .get("queueItemId")
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| gen_short_id("qi"));
        Ok(QueueItem {
            queue_item_id: qid,
            media_id: media_id.to_string(),
            title: item_obj
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or(media_id)
                .to_string(),
            artist: item_obj
                .get("artist")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string(),
            album: item_obj
                .get("album")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string(),
            media_type: item_obj
                .get("mediaType")
                .and_then(|v| v.as_str())
                .unwrap_or("audio")
                .to_string(),
            duration_ms: item_obj
                .get("durationMs")
                .and_then(|v| v.as_u64())
                .unwrap_or(0),
            stream_url: item_obj
                .get("streamUrl")
                .and_then(|v| v.as_str())
                .map(str::to_string),
        })
    }

    fn remember_command(&self, cmd_id: &str, ack: &RemoteCommandAck) {
        if let Ok(mut seen) = self.seen_commands.lock() {
            if seen.len() >= COMMAND_DEDUP_CAPACITY {
                seen.pop_front();
            }
            seen.push_back((cmd_id.to_string(), ack.clone()));
        }
    }
}
