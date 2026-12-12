use crate::protocol::SdkError;
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use ring::{
    digest,
    rand::SystemRandom,
    signature::{self, EcdsaKeyPair, KeyPair, UnparsedPublicKey},
};
use serde::{Deserialize, Serialize};

/// ASN.1 DER SubjectPublicKeyInfo prefix for uncompressed EC P-256 public keys (65 bytes).
const P256_SPKI_PREFIX: &[u8] = &[
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a,
    0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceIdentityBundle {
    pub pkcs8_base64: String,
    pub public_key_spki_base64: String,
    pub spki_pin: String,
}

pub fn compute_spki_pin_base64(spki_der: &[u8]) -> String {
    let hash = digest::digest(&digest::SHA256, spki_der);
    BASE64_STD.encode(hash.as_ref())
}

pub fn verify_spki_pin(expected_pin: &str, presented_spki_der: &[u8]) -> Result<(), SdkError> {
    let actual = compute_spki_pin_base64(presented_spki_der);
    if actual != expected_pin.trim() {
        return Err(SdkError::PinMismatch {
            expected: expected_pin.to_string(),
            actual,
        });
    }
    Ok(())
}

pub fn generate_p256_device_identity() -> Result<DeviceIdentityBundle, SdkError> {
    let rng = SystemRandom::new();
    let pkcs8 = EcdsaKeyPair::generate_pkcs8(&signature::ECDSA_P256_SHA256_ASN1_SIGNING, &rng)
        .map_err(|e| SdkError::Crypto(format!("Key generation failed: {:?}", e)))?;
    let pair = EcdsaKeyPair::from_pkcs8(
        &signature::ECDSA_P256_SHA256_ASN1_SIGNING,
        pkcs8.as_ref(),
        &rng,
    )
    .map_err(|e| SdkError::Crypto(format!("PKCS8 parse failed: {:?}", e)))?;

    let raw_pub = pair.public_key().as_ref();
    let mut spki_der = Vec::with_capacity(P256_SPKI_PREFIX.len() + raw_pub.len());
    spki_der.extend_from_slice(P256_SPKI_PREFIX);
    spki_der.extend_from_slice(raw_pub);

    let spki_pin = compute_spki_pin_base64(&spki_der);
    Ok(DeviceIdentityBundle {
        pkcs8_base64: BASE64_STD.encode(pkcs8.as_ref()),
        public_key_spki_base64: BASE64_STD.encode(&spki_der),
        spki_pin,
    })
}

pub fn sign_p256_message(pkcs8_base64: &str, message: &[u8]) -> Result<String, SdkError> {
    let pkcs8 = BASE64_STD
        .decode(pkcs8_base64.trim())
        .map_err(|e| SdkError::Crypto(format!("Invalid pkcs8 base64: {}", e)))?;
    let rng = SystemRandom::new();
    let pair = EcdsaKeyPair::from_pkcs8(&signature::ECDSA_P256_SHA256_ASN1_SIGNING, &pkcs8, &rng)
        .map_err(|e| SdkError::Crypto(format!("Invalid PKCS8 key: {:?}", e)))?;
    let sig = pair
        .sign(&rng, message)
        .map_err(|e| SdkError::Crypto(format!("Signing failed: {:?}", e)))?;
    Ok(BASE64_STD.encode(sig.as_ref()))
}

pub fn verify_p256_spki_signature(
    spki_base64: &str,
    message: &[u8],
    sig_base64: &str,
) -> Result<bool, SdkError> {
    let spki = BASE64_STD
        .decode(spki_base64.trim())
        .map_err(|e| SdkError::Crypto(format!("Invalid spki base64: {}", e)))?;
    if spki.len() <= P256_SPKI_PREFIX.len() || !spki.starts_with(P256_SPKI_PREFIX) {
        return Err(SdkError::Crypto(
            "Unsupported P-256 SPKI header".to_string(),
        ));
    }
    let raw_pub = &spki[P256_SPKI_PREFIX.len()..];
    let sig = BASE64_STD
        .decode(sig_base64.trim())
        .map_err(|e| SdkError::Crypto(format!("Invalid signature base64: {}", e)))?;
    let peer_key = UnparsedPublicKey::new(&signature::ECDSA_P256_SHA256_ASN1, raw_pub);
    Ok(peer_key.verify(message, &sig).is_ok())
}
