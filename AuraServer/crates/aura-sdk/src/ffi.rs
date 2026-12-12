use crate::client::AuraSdkClient;
use crate::crypto::{
    compute_spki_pin_base64, generate_p256_device_identity, sign_p256_message,
    verify_p256_spki_signature, verify_spki_pin,
};
use crate::protocol::{
    prioritize_endpoints, resolve_sync_conflict, validate_certificate_epoch, CertRenewRequest,
    LinkClaimRequest, RemoteCommandRequest, SDK_PROTOCOL_VERSION,
};
use crate::session::{parse_sse_frame, ReconnectBackoff};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use std::ffi::{CStr, CString};
use std::os::raw::c_char;

fn to_c_string(s: String) -> *mut c_char {
    CString::new(s)
        .unwrap_or_else(|_| CString::new("{}").expect("empty json"))
        .into_raw()
}

#[no_mangle]
pub extern "C" fn aura_sdk_version() -> u32 {
    SDK_PROTOCOL_VERSION
}

#[no_mangle]
pub extern "C" fn aura_sdk_generate_device_identity_json() -> *mut c_char {
    let res = std::panic::catch_unwind(|| match generate_p256_device_identity() {
        Ok(bundle) => serde_json::to_string(&bundle).unwrap_or_else(|_| "{}".to_string()),
        Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Computes the 44-char Base64 SHA-256 SPKI pin from Base64-encoded SPKI DER bytes.
///
/// # Safety
/// `spki_base64` must be a valid NUL-terminated UTF-8 C string.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_compute_spki_pin(spki_base64: *const c_char) -> *mut c_char {
    if spki_base64.is_null() {
        return std::ptr::null_mut();
    }
    let res = std::panic::catch_unwind(|| {
        let cstr = CStr::from_ptr(spki_base64);
        let Ok(s) = cstr.to_str() else {
            return String::new();
        };
        let Ok(der) = BASE64_STD.decode(s.trim()) else {
            return String::new();
        };
        compute_spki_pin_base64(&der)
    });
    match res {
        Ok(pin) => to_c_string(pin),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Builds a JSON HTTP request descriptor for `POST /api/v1/link/claim`.
///
/// # Safety
/// All pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_claim_request_json(
    base_url: *const c_char,
    code: *const c_char,
    device_id: *const c_char,
    name: *const c_char,
    device_type: *const c_char,
    public_key_spki_base64: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || code.is_null() || device_id.is_null() || name.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let code_s = CStr::from_ptr(code).to_string_lossy().into_owned();
        let dev_id_s = CStr::from_ptr(device_id).to_string_lossy().into_owned();
        let name_s = CStr::from_ptr(name).to_string_lossy().into_owned();
        let dtype_s = if device_type.is_null() {
            "PHONE".to_string()
        } else {
            CStr::from_ptr(device_type).to_string_lossy().into_owned()
        };
        let pub_s = if public_key_spki_base64.is_null() {
            None
        } else {
            let v = CStr::from_ptr(public_key_spki_base64)
                .to_string_lossy()
                .into_owned();
            if v.is_empty() {
                None
            } else {
                Some(v)
            }
        };

        let Ok(client) = AuraSdkClient::new(&base_s) else {
            return r#"{"error":"invalid_base_url"}"#.to_string();
        };
        let req = LinkClaimRequest {
            code: code_s,
            application: Some("aura-sdk".to_string()),
            device_id: Some(dev_id_s),
            name: Some(name_s),
            device_type: Some(dtype_s),
            public_key_base64: pub_s,
            capabilities: vec![
                "stream".to_string(),
                "remote".to_string(),
                "sync".to_string(),
                "smarthub".to_string(),
            ],
        };
        match client.build_claim_request(&req) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Parses a raw SSE frame block into JSON `{ "id": ..., "event": ..., "data": ... }`.
///
/// # Safety
/// `raw_block` must be a valid NUL-terminated UTF-8 C string.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_parse_sse_frame_json(raw_block: *const c_char) -> *mut c_char {
    if raw_block.is_null() {
        return std::ptr::null_mut();
    }
    let res = std::panic::catch_unwind(|| {
        let s = CStr::from_ptr(raw_block).to_string_lossy();
        match parse_sse_frame(&s) {
            Some(ev) => serde_json::to_string(&ev).unwrap_or_else(|_| "{}".to_string()),
            None => "{}".to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Frees a C string previously allocated by `aura_sdk_*`.
///
/// # Safety
/// `ptr` must have been returned by an `aura_sdk_*` function and not freed before.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        let _ = CString::from_raw(ptr);
    }
}

unsafe fn optional_c_str(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    let s = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    if s.trim().is_empty() {
        None
    } else {
        Some(s)
    }
}

/// Verifies an SPKI DER Base64 value against an expected 44-char SHA-256 Base64 pin (`1` match, `0` mismatch, `-1` invalid).
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_verify_spki_pin(
    expected_pin: *const c_char,
    spki_base64: *const c_char,
) -> i32 {
    if expected_pin.is_null() || spki_base64.is_null() {
        return -1;
    }
    std::panic::catch_unwind(|| {
        let Ok(exp) = CStr::from_ptr(expected_pin).to_str() else {
            return -1;
        };
        let Ok(spki_b64) = CStr::from_ptr(spki_base64).to_str() else {
            return -1;
        };
        let Ok(der) = BASE64_STD.decode(spki_b64.trim()) else {
            return -1;
        };
        if der.is_empty() || exp.trim().is_empty() {
            return -1;
        }
        if verify_spki_pin(exp, &der).is_ok() {
            1
        } else {
            0
        }
    })
    .unwrap_or(-1)
}

/// Signs raw Base64-encoded message bytes with a PKCS#8 P-256 private key, returning `{"signature_base64":"..."}`.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_sign_p256_base64(
    pkcs8_base64: *const c_char,
    message_base64: *const c_char,
) -> *mut c_char {
    if pkcs8_base64.is_null() || message_base64.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let pkcs8 = CStr::from_ptr(pkcs8_base64).to_string_lossy();
        let msg_b64 = CStr::from_ptr(message_base64).to_string_lossy();
        let Ok(msg) = BASE64_STD.decode(msg_b64.trim()) else {
            return r#"{"error":"invalid_message_base64"}"#.to_string();
        };
        match sign_p256_message(&pkcs8, &msg) {
            Ok(sig) => serde_json::json!({ "signature_base64": sig }).to_string(),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Verifies a P-256 ECDSA ASN.1 signature over Base64-encoded message bytes (`1` valid, `0` invalid, `-1` error).
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_verify_p256_signature(
    spki_base64: *const c_char,
    message_base64: *const c_char,
    sig_base64: *const c_char,
) -> i32 {
    if spki_base64.is_null() || message_base64.is_null() || sig_base64.is_null() {
        return -1;
    }
    std::panic::catch_unwind(|| {
        let spki = CStr::from_ptr(spki_base64).to_string_lossy();
        let msg_b64 = CStr::from_ptr(message_base64).to_string_lossy();
        let sig = CStr::from_ptr(sig_base64).to_string_lossy();
        let Ok(msg) = BASE64_STD.decode(msg_b64.trim()) else {
            return -1;
        };
        match verify_p256_spki_signature(&spki, &msg, &sig) {
            Ok(true) => 1,
            Ok(false) => 0,
            Err(_) => -1,
        }
    })
    .unwrap_or(-1)
}

/// Builds a PoP-signed JSON request descriptor for `POST /api/auraguard/certificate/renew`.
///
/// # Safety
/// All pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_cert_renew_request_json(
    base_url: *const c_char,
    token: *const c_char,
    pkcs8_base64: *const c_char,
    spki_base64: *const c_char,
    challenge_base64: *const c_char,
) -> *mut c_char {
    if base_url.is_null()
        || token.is_null()
        || pkcs8_base64.is_null()
        || spki_base64.is_null()
        || challenge_base64.is_null()
    {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let pkcs8_s = CStr::from_ptr(pkcs8_base64).to_string_lossy();
        let spki_s = CStr::from_ptr(spki_base64)
            .to_string_lossy()
            .trim()
            .to_string();
        let ch_b64 = CStr::from_ptr(challenge_base64)
            .to_string_lossy()
            .trim()
            .to_string();
        let Ok(ch_bytes) = BASE64_STD.decode(&ch_b64) else {
            return r#"{"error":"invalid_challenge_base64"}"#.to_string();
        };
        let sig_b64 = match sign_p256_message(&pkcs8_s, &ch_bytes) {
            Ok(s) => s,
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        let req = CertRenewRequest {
            spki_base64: spki_s,
            challenge_base64: ch_b64,
            signature_base64: sig_b64,
        };
        match client.build_cert_renew_request(&req) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Validates certificate epoch monotonicity, expiry, and revocation status, returning `EpochValidationResult` JSON.
#[no_mangle]
pub extern "C" fn aura_sdk_validate_epoch_json(
    last_epoch: u64,
    presented_epoch: u64,
    not_after_unix: i64,
    now_unix: i64,
    revoked: i32,
) -> *mut c_char {
    let res = std::panic::catch_unwind(|| {
        let out = validate_certificate_epoch(
            last_epoch,
            presented_epoch,
            not_after_unix,
            now_unix,
            revoked != 0,
        );
        serde_json::to_string(&out).unwrap_or_else(|_| "{}".to_string())
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"valid":false,"reason":"panic","next_epoch":0}"#.to_string()),
    }
}

unsafe fn build_secure_get_json(
    base_url: *const c_char,
    token: *const c_char,
    builder: fn(
        &AuraSdkClient,
    ) -> Result<crate::client::HttpRequestDescriptor, crate::protocol::SdkError>,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match builder(&client) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/auraconnect/hello` request descriptor.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_hello_request_json(
    base_url: *const c_char,
    token: *const c_char,
) -> *mut c_char {
    build_secure_get_json(base_url, token, AuraSdkClient::build_hello_request)
}

/// Builds a secure `GET /api/v1/link/me` request descriptor.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_link_me_request_json(
    base_url: *const c_char,
    token: *const c_char,
) -> *mut c_char {
    build_secure_get_json(base_url, token, AuraSdkClient::build_link_me_request)
}

/// Builds a secure `GET /api/v1/remote/devices` request descriptor.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_remote_devices_request_json(
    base_url: *const c_char,
    token: *const c_char,
) -> *mut c_char {
    build_secure_get_json(base_url, token, AuraSdkClient::build_remote_devices_request)
}

/// Builds a secure `POST /api/v1/remote/state` request descriptor.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_remote_state_request_json(
    base_url: *const c_char,
    token: *const c_char,
    state_json: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() || state_json.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let state_s = CStr::from_ptr(state_json).to_string_lossy();
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_remote_state_request(&state_s) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `POST /api/v1/remote/command` request descriptor. Pass `< 0` for `expected_queue_revision` to omit.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings (optional for `payload_json` / `command_id`).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_remote_command_request_json(
    base_url: *const c_char,
    token: *const c_char,
    target_device_id: *const c_char,
    action: *const c_char,
    payload_json: *const c_char,
    command_id: *const c_char,
    expected_queue_revision: i64,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() || target_device_id.is_null() || action.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let target_s = CStr::from_ptr(target_device_id)
            .to_string_lossy()
            .into_owned();
        let action_s = CStr::from_ptr(action).to_string_lossy().into_owned();
        let payload_val = match optional_c_str(payload_json) {
            Some(s) => match serde_json::from_str(&s) {
                Ok(v) => v,
                Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
            },
            None => serde_json::json!({}),
        };
        let cmd_id = optional_c_str(command_id);
        let exp_rev = if expected_queue_revision >= 0 {
            Some(expected_queue_revision)
        } else {
            None
        };
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        let req = RemoteCommandRequest {
            target_device_id: target_s,
            action: action_s,
            payload: payload_val,
            command_id: cmd_id,
            expected_queue_revision: exp_rev,
        };
        match client.build_remote_command_request(&req) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/v1/remote/stream` SSE request descriptor.
///
/// # Safety
/// `base_url` and `token` must be valid NUL-terminated UTF-8 C strings (`last_event_id` is optional).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_remote_stream_request_json(
    base_url: *const c_char,
    token: *const c_char,
    last_event_id: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let last_id = optional_c_str(last_event_id);
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_remote_stream_request(last_id.as_deref()) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Computes exponential reconnect backoff delay in milliseconds for attempt `attempt`.
#[no_mangle]
pub extern "C" fn aura_sdk_next_reconnect_delay_ms(attempt: u32, base_ms: u64, max_ms: u64) -> u64 {
    let mut backoff = ReconnectBackoff::new(base_ms, max_ms);
    let mut delay = base_ms.max(100);
    for _ in 0..=attempt.min(10) {
        delay = backoff.next_delay_ms();
    }
    delay
}

/// Prioritizes candidate endpoint URLs (JSON array string -> prioritized JSON array string), preferring LAN over Tailscale.
///
/// # Safety
/// `endpoints_json` must be a valid NUL-terminated UTF-8 C string.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_prioritize_endpoints_json(
    endpoints_json: *const c_char,
) -> *mut c_char {
    if endpoints_json.is_null() {
        return to_c_string("[]".to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let raw = CStr::from_ptr(endpoints_json).to_string_lossy();
        let list: Vec<String> = serde_json::from_str(&raw).unwrap_or_default();
        let prioritized = prioritize_endpoints(&list);
        serde_json::to_string(&prioritized).unwrap_or_else(|_| "[]".to_string())
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string("[]".to_string()),
    }
}

/// Deterministic AuraSync conflict resolver returning `{"winner":"local"|"remote","reason":"..."}`.
///
/// # Safety
/// `local_device_id` and `remote_device_id` may be null or valid NUL-terminated UTF-8 C strings.
#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_resolve_sync_conflict_json(
    local_rev: i64,
    local_ts_ms: i64,
    local_deleted: i32,
    local_device_id: *const c_char,
    remote_rev: i64,
    remote_ts_ms: i64,
    remote_deleted: i32,
    remote_device_id: *const c_char,
) -> *mut c_char {
    let res = std::panic::catch_unwind(|| {
        let l_dev = optional_c_str(local_device_id).unwrap_or_default();
        let r_dev = optional_c_str(remote_device_id).unwrap_or_default();
        let result = resolve_sync_conflict(
            local_rev,
            local_ts_ms,
            local_deleted != 0,
            &l_dev,
            remote_rev,
            remote_ts_ms,
            remote_deleted != 0,
            &r_dev,
        );
        serde_json::to_string(&result)
            .unwrap_or_else(|_| r#"{"winner":"local","reason":"fallback"}"#.to_string())
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"winner":"local","reason":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/auraconnect/snapshot` request descriptor with `X-Profile-ID`.
///
/// # Safety
/// `base_url`, `token`, and `profile_id` must be valid NUL-terminated UTF-8 C strings (`profile_id` may be null).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_sync_snapshot_get_request_json(
    base_url: *const c_char,
    token: *const c_char,
    profile_id: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let pid_s = optional_c_str(profile_id).unwrap_or_default();
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_sync_snapshot_get_request(&pid_s) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/v1/sync` incremental delta request descriptor.
///
/// # Safety
/// `base_url` and `token` must be valid NUL-terminated UTF-8 C strings (`profile_id` may be null).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_sync_delta_request_json(
    base_url: *const c_char,
    token: *const c_char,
    profile_id: *const c_char,
    since_revision: i64,
    limit: u32,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let pid_s = optional_c_str(profile_id).unwrap_or_default();
        let since = if since_revision >= 0 {
            Some(since_revision)
        } else {
            None
        };
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_sync_delta_request(&pid_s, since, limit as usize) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `POST /api/auraconnect/dispatch` envelope request descriptor.
///
/// # Safety
/// Pointer strings must be valid NUL-terminated UTF-8 C strings (`payload_json` defaults to `{}` if null).
#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_sync_dispatch_request_json(
    base_url: *const c_char,
    token: *const c_char,
    profile_id: *const c_char,
    device_id: *const c_char,
    module: *const c_char,
    action: *const c_char,
    payload_json: *const c_char,
    timestamp_ms: i64,
) -> *mut c_char {
    if base_url.is_null()
        || token.is_null()
        || device_id.is_null()
        || module.is_null()
        || action.is_null()
    {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let pid_s = optional_c_str(profile_id).unwrap_or_default();
        let dev_s = CStr::from_ptr(device_id).to_string_lossy();
        let mod_s = CStr::from_ptr(module).to_string_lossy();
        let act_s = CStr::from_ptr(action).to_string_lossy();
        let pay_s = optional_c_str(payload_json).unwrap_or_else(|| "{}".to_string());
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_sync_dispatch_request(
            &pid_s,
            &dev_s,
            &mod_s,
            &act_s,
            &pay_s,
            timestamp_ms,
        ) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/v1/profiles/{profile_id}/state` request descriptor.
///
/// # Safety
/// Pointer arguments must be valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_profile_state_request_json(
    base_url: *const c_char,
    token: *const c_char,
    profile_id: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() || profile_id.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let pid_s = CStr::from_ptr(profile_id).to_string_lossy();
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_profile_state_request(&pid_s) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/library/tracks` request descriptor.
///
/// # Safety
/// `base_url` and `token` must be valid NUL-terminated UTF-8 C strings (`query` and `genre` may be null).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_library_tracks_request_json(
    base_url: *const c_char,
    token: *const c_char,
    query: *const c_char,
    genre: *const c_char,
    limit: u32,
    offset: u32,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let q = optional_c_str(query);
        let g = optional_c_str(genre);
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_library_tracks_request(
            q.as_deref(),
            g.as_deref(),
            limit as usize,
            offset as usize,
        ) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/library/albums` request descriptor.
///
/// # Safety
/// `base_url` and `token` must be valid NUL-terminated UTF-8 C strings (`sort` may be null).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_library_albums_request_json(
    base_url: *const c_char,
    token: *const c_char,
    sort: *const c_char,
    limit: u32,
    offset: u32,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let s = optional_c_str(sort);
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_library_albums_request(s.as_deref(), limit as usize, offset as usize) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}

/// Builds a secure `GET /api/library/stream/{track_id}` request descriptor with optional `Range` header.
///
/// # Safety
/// `base_url`, `token`, and `track_id` must be valid NUL-terminated UTF-8 C strings (`range_header` may be null).
#[no_mangle]
pub unsafe extern "C" fn aura_sdk_build_library_stream_request_json(
    base_url: *const c_char,
    token: *const c_char,
    track_id: *const c_char,
    range_header: *const c_char,
) -> *mut c_char {
    if base_url.is_null() || token.is_null() || track_id.is_null() {
        return to_c_string(r#"{"error":"null_argument"}"#.to_string());
    }
    let res = std::panic::catch_unwind(|| {
        let base_s = CStr::from_ptr(base_url).to_string_lossy();
        let tok_s = CStr::from_ptr(token).to_string_lossy();
        let tid_s = CStr::from_ptr(track_id).to_string_lossy();
        let rng = optional_c_str(range_header);
        let client = match AuraSdkClient::new_secure(&base_s) {
            Ok(c) => c.with_token(&tok_s),
            Err(e) => return serde_json::json!({ "error": e.to_string() }).to_string(),
        };
        match client.build_library_stream_request(&tid_s, rng.as_deref()) {
            Ok(desc) => serde_json::to_string(&desc).unwrap_or_else(|_| "{}".to_string()),
            Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
        }
    });
    match res {
        Ok(s) => to_c_string(s),
        Err(_) => to_c_string(r#"{"error":"panic"}"#.to_string()),
    }
}
