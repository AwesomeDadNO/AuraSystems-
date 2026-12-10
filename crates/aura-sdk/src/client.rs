use crate::protocol::{
    AuraSnapshot, CertRenewRequest, JarvisChatRequest, LinkClaimRequest, RemoteCommandRequest,
    SdkError, SmartHubCommandRequest,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use url::Url;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HttpRequestDescriptor {
    pub method: String,
    pub url: String,
    pub headers: BTreeMap<String, String>,
    pub body_json: Option<String>,
}

#[derive(Debug, Clone)]
pub struct AuraSdkClient {
    base_url: String,
    bearer_token: Option<String>,
    profile_id: Option<String>,
}

impl AuraSdkClient {
    pub fn new(base_url: &str) -> Result<Self, SdkError> {
        let parsed = Url::parse(base_url.trim())
            .map_err(|e| SdkError::InvalidInput(format!("Invalid base_url: {}", e)))?;
        if parsed.scheme() != "https" && parsed.scheme() != "http" {
            return Err(SdkError::InvalidInput(
                "base_url must use https:// or http://".to_string(),
            ));
        }
        Ok(Self {
            base_url: base_url.trim().trim_end_matches('/').to_string(),
            bearer_token: None,
            profile_id: None,
        })
    }

    /// Creates a client strictly requiring HTTPS (for credential-bearing AuraGuard/AuraConnect endpoints).
    pub fn new_secure(base_url: &str) -> Result<Self, SdkError> {
        let parsed = Url::parse(base_url.trim())
            .map_err(|e| SdkError::InvalidInput(format!("Invalid base_url: {}", e)))?;
        if parsed.scheme() != "https" || parsed.host_str().is_none() {
            return Err(SdkError::InvalidInput(
                "Secure endpoints require https:// with a valid host".to_string(),
            ));
        }
        Ok(Self {
            base_url: base_url.trim().trim_end_matches('/').to_string(),
            bearer_token: None,
            profile_id: None,
        })
    }

    pub fn with_token(mut self, token: &str) -> Self {
        self.bearer_token = Some(token.trim().to_string());
        self
    }

    pub fn with_profile(mut self, profile_id: &str) -> Self {
        self.profile_id = Some(profile_id.trim().to_string());
        self
    }

    fn base_headers(&self) -> BTreeMap<String, String> {
        let mut h = BTreeMap::new();
        h.insert("Accept".to_string(), "application/json".to_string());
        if let Some(ref tok) = self.bearer_token {
            h.insert("Authorization".to_string(), format!("Bearer {}", tok));
        }
        if let Some(ref pid) = self.profile_id {
            h.insert("X-Profile-Id".to_string(), pid.clone());
        }
        h
    }

    pub fn build_link_info_request(&self) -> HttpRequestDescriptor {
        HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/link/info", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        }
    }

    pub fn build_claim_request(
        &self,
        req: &LinkClaimRequest,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/v1/link/claim", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(req)?),
        })
    }

    pub fn build_media_search_request(&self, query: &str) -> HttpRequestDescriptor {
        let encoded: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
        HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/music/search?q={}", self.base_url, encoded),
            headers: self.base_headers(),
            body_json: None,
        }
    }

    pub fn build_media_stream_request(
        &self,
        media_id: &str,
        range_start: u64,
        range_end: Option<u64>,
    ) -> HttpRequestDescriptor {
        let mut h = self.base_headers();
        let range = match range_end {
            Some(end) => format!("bytes={}-{}", range_start, end),
            None => format!("bytes={}-", range_start),
        };
        h.insert("Range".to_string(), range);
        HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/library/stream/{}", self.base_url, media_id),
            headers: h,
            body_json: None,
        }
    }

    pub fn build_sse_stream_request(
        &self,
        device_id: &str,
        last_event_id: Option<&str>,
    ) -> HttpRequestDescriptor {
        let mut h = self.base_headers();
        h.insert("Accept".to_string(), "text/event-stream".to_string());
        if let Some(eid) = last_event_id {
            h.insert("Last-Event-ID".to_string(), eid.to_string());
        }
        HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!(
                "{}/api/auraconnect/stream?deviceId={}",
                self.base_url, device_id
            ),
            headers: h,
            body_json: None,
        }
    }

    pub fn build_remote_command_request(
        &self,
        cmd: &RemoteCommandRequest,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/v1/remote/command", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(cmd)?),
        })
    }

    pub fn build_push_snapshot_request(
        &self,
        snapshot: &AuraSnapshot,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/auraconnect/snapshot", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(snapshot)?),
        })
    }

    pub fn build_smarthub_devices_request(&self) -> HttpRequestDescriptor {
        HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/smarthub/devices", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        }
    }

    pub fn build_smarthub_command_request(
        &self,
        entity_id: &str,
        cmd: &SmartHubCommandRequest,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!(
                "{}/api/v1/smarthub/devices/{}/command",
                self.base_url, entity_id
            ),
            headers: h,
            body_json: Some(serde_json::to_string(cmd)?),
        })
    }

    pub fn build_jarvis_chat_request(
        &self,
        req: &JarvisChatRequest,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/v1/jarvis/chat", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(req)?),
        })
    }

    fn require_secure_and_token(&self) -> Result<(), SdkError> {
        if !self.base_url.starts_with("https://") {
            return Err(SdkError::InvalidInput(
                "Credential-bearing request requires https://".to_string(),
            ));
        }
        if self
            .bearer_token
            .as_deref()
            .is_none_or(|t| t.trim().is_empty())
        {
            return Err(SdkError::InvalidInput(
                "Credential-bearing request requires bearer token".to_string(),
            ));
        }
        Ok(())
    }

    pub fn build_cert_renew_request(
        &self,
        req: &CertRenewRequest,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        h.insert(
            "Accept".to_string(),
            "application/pkix-cert, application/json".to_string(),
        );
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/auraguard/certificate/renew", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(req)?),
        })
    }

    pub fn build_link_me_request(&self) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        Ok(HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/link/me", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        })
    }

    pub fn build_link_devices_request(&self) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        Ok(HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/link/devices", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        })
    }

    pub fn build_hello_request(&self) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        Ok(HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/auraconnect/hello", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        })
    }

    pub fn build_remote_devices_request(&self) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        Ok(HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/remote/devices", self.base_url),
            headers: self.base_headers(),
            body_json: None,
        })
    }

    pub fn build_remote_state_request(
        &self,
        state_json: &str,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        let parsed: serde_json::Value = serde_json::from_str(state_json)?;
        let mut h = self.base_headers();
        h.insert("Content-Type".to_string(), "application/json".to_string());
        Ok(HttpRequestDescriptor {
            method: "POST".to_string(),
            url: format!("{}/api/v1/remote/state", self.base_url),
            headers: h,
            body_json: Some(serde_json::to_string(&parsed)?),
        })
    }

    pub fn build_remote_stream_request(
        &self,
        last_event_id: Option<&str>,
    ) -> Result<HttpRequestDescriptor, SdkError> {
        self.require_secure_and_token()?;
        let mut h = self.base_headers();
        h.insert("Accept".to_string(), "text/event-stream".to_string());
        if let Some(eid) = last_event_id.filter(|s| !s.trim().is_empty()) {
            h.insert("Last-Event-ID".to_string(), eid.trim().to_string());
        }
        Ok(HttpRequestDescriptor {
            method: "GET".to_string(),
            url: format!("{}/api/v1/remote/stream", self.base_url),
            headers: h,
            body_json: None,
        })
    }
}
