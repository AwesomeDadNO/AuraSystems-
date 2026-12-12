use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use std::sync::{
    atomic::{AtomicU64, Ordering},
    Arc, Mutex,
};
use tokio::sync::broadcast;

pub const EVENT_PROTOCOL_VERSION: u32 = 1;
const REPLAY_RING_CAPACITY: usize = 512;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum EventKind {
    DeviceConnected,
    DeviceDisconnected,
    DeviceUpdated,
    PlaybackStarted,
    PlaybackPaused,
    PlaybackResumed,
    PlaybackStopped,
    TrackChanged,
    QueueUpdated,
    PlaybackProgress,
    VolumeChanged,
    ProfileUpdated,
    LibraryUpdated,
    SynchronizationCompleted,
    SecurityEvent,
    BackupCompleted,
    ServiceStatusChanged,
    EnvelopeDispatched,
    SmartHubStateChanged,
    JarvisAlert,
}

impl EventKind {
    pub fn as_wire_str(&self) -> &'static str {
        match self {
            EventKind::DeviceConnected => "device.connected",
            EventKind::DeviceDisconnected => "device.disconnected",
            EventKind::DeviceUpdated => "device.updated",
            EventKind::PlaybackStarted => "playback.started",
            EventKind::PlaybackPaused => "playback.paused",
            EventKind::PlaybackResumed => "playback.resumed",
            EventKind::PlaybackStopped => "playback.stopped",
            EventKind::TrackChanged => "track.changed",
            EventKind::QueueUpdated => "queue.updated",
            EventKind::PlaybackProgress => "playback.progress",
            EventKind::VolumeChanged => "volume.changed",
            EventKind::ProfileUpdated => "profile.updated",
            EventKind::LibraryUpdated => "library.updated",
            EventKind::SynchronizationCompleted => "sync.completed",
            EventKind::SecurityEvent => "security.event",
            EventKind::BackupCompleted => "backup.completed",
            EventKind::ServiceStatusChanged => "service.status_changed",
            EventKind::EnvelopeDispatched => "envelope",
            EventKind::SmartHubStateChanged => "smarthub.state_changed",
            EventKind::JarvisAlert => "jarvis.alert",
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct EventEnvelope {
    pub event_id: String,
    pub sequence: u64,
    pub event_type: String,
    pub protocol_version: u32,
    pub timestamp_ms: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub source_device: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target_device: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub profile_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub revision: Option<i64>,
    pub payload: serde_json::Value,
}

impl EventEnvelope {
    /// Checks whether a subscriber with `(device_id, profile_id, is_admin)` is authorized to receive this event.
    pub fn matches_subscriber(
        &self,
        subscriber_device_id: Option<&str>,
        subscriber_profile_id: &str,
        is_admin: bool,
    ) -> bool {
        // Profile isolation: non-admin subscribers only receive global events or events for their profile
        if !is_admin {
            if let Some(ref evt_prof) = self.profile_id {
                if evt_prof != subscriber_profile_id {
                    return false;
                }
            }
        }
        // Target filtering: if addressed to a specific device, deliver only to that device (or broadcast/core)
        if let Some(ref target) = self.target_device {
            if target != "broadcast" && target != "all" {
                if let Some(sub_dev) = subscriber_device_id {
                    if target != sub_dev {
                        return false;
                    }
                }
            }
        }
        true
    }
}

#[derive(Clone)]
pub struct EventBus {
    tx: broadcast::Sender<EventEnvelope>,
    seq: Arc<AtomicU64>,
    recent: Arc<Mutex<VecDeque<EventEnvelope>>>,
}

impl Default for EventBus {
    fn default() -> Self {
        Self::new(256)
    }
}

impl EventBus {
    pub fn new(channel_capacity: usize) -> Self {
        let (tx, _) = broadcast::channel(channel_capacity.max(32));
        Self {
            tx,
            seq: Arc::new(AtomicU64::new(1)),
            recent: Arc::new(Mutex::new(VecDeque::with_capacity(REPLAY_RING_CAPACITY))),
        }
    }

    pub fn publish(
        &self,
        kind: EventKind,
        source_device: Option<String>,
        target_device: Option<String>,
        profile_id: Option<String>,
        revision: Option<i64>,
        payload: serde_json::Value,
    ) -> EventEnvelope {
        let seq = self.seq.fetch_add(1, Ordering::SeqCst);
        let ts = (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64;
        let env = EventEnvelope {
            event_id: seq.to_string(),
            sequence: seq,
            event_type: kind.as_wire_str().to_string(),
            protocol_version: EVENT_PROTOCOL_VERSION,
            timestamp_ms: ts,
            source_device,
            target_device,
            profile_id,
            revision,
            payload,
        };

        if let Ok(mut guard) = self.recent.lock() {
            if guard.len() >= REPLAY_RING_CAPACITY {
                guard.pop_front();
            }
            guard.push_back(env.clone());
        }

        let _ = self.tx.send(env.clone());
        env
    }

    pub fn subscribe(&self) -> broadcast::Receiver<EventEnvelope> {
        self.tx.subscribe()
    }

    /// Returns buffered events strictly after `last_event_seq` for SSE `Last-Event-ID` catch-up.
    pub fn replay_since(&self, last_event_seq: u64) -> Vec<EventEnvelope> {
        if let Ok(guard) = self.recent.lock() {
            guard
                .iter()
                .filter(|e| e.sequence > last_event_seq)
                .cloned()
                .collect()
        } else {
            Vec::new()
        }
    }

    pub fn latest_sequence(&self) -> u64 {
        self.seq.load(Ordering::SeqCst).saturating_sub(1)
    }
}
