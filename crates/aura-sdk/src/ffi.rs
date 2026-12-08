use crate::client::AuraSdkClient;
use crate::crypto::{compute_spki_pin_base64, generate_p256_device_identity};
use crate::protocol::{LinkClaimRequest, SDK_PROTOCOL_VERSION};
use crate::session::parse_sse_frame;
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
