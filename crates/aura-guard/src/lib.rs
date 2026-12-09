use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Key, Nonce,
};
use aura_db::{Database, DbError, GuardFindingRecord};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use rand::RngCore;
use rcgen::{
    BasicConstraints, CertificateParams, DnType, ExtendedKeyUsagePurpose, IsCa, KeyPair,
    KeyUsagePurpose, PublicKeyData, SanType, SerialNumber, SignatureAlgorithm,
    PKCS_ECDSA_P256_SHA256, PKCS_ED25519,
};
use ring::{
    agreement, digest, hkdf, hmac,
    rand::SystemRandom,
    signature::{self, KeyPair as RingKeyPair},
};
use rustls_pki_types::{CertificateDer, TrustAnchor, UnixTime};
use serde::{Deserialize, Serialize};
use std::fs;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use subtle::ConstantTimeEq;
use thiserror::Error;
use yasna::models::ObjectIdentifier;
use zeroize::Zeroize;

#[derive(Error, Debug)]
pub enum GuardError {
    #[error("Database error: {0}")]
    Db(#[from] DbError),
    #[error("Cryptographic operation failed: {0}")]
    Crypto(String),
    #[error("Certificate error: {0}")]
    Certificate(String),
    #[error("Device is revoked or unauthorized")]
    UnauthorizedDevice,
    #[error("Invalid proof of possession")]
    InvalidProofOfPossession,
    #[error("Secret storage error: {0}")]
    SecretVault(String),
}

// -----------------------------------------------------------------------------
// Local Secret Vault (Keychain / Protected File Master Key + HKDF + AES-256-GCM)
// -----------------------------------------------------------------------------
#[derive(Clone)]
pub struct LocalSecretVault {
    master_key: [u8; 32],
    backend_name: String,
    key_file_path: Option<PathBuf>,
}

impl Drop for LocalSecretVault {
    fn drop(&mut self) {
        self.master_key.zeroize();
    }
}

impl LocalSecretVault {
    pub fn load_or_init(key_dir: &Path) -> Result<Self, GuardError> {
        if let Ok(hex_env) = std::env::var("AURA_MASTER_KEY_HEX") {
            let trimmed = hex_env.trim();
            if let Ok(decoded) = hex::decode(trimmed) {
                if decoded.len() == 32 {
                    let mut key = [0u8; 32];
                    key.copy_from_slice(&decoded);
                    return Ok(Self {
                        master_key: key,
                        backend_name: "env:AURA_MASTER_KEY_HEX".to_string(),
                        key_file_path: None,
                    });
                }
            }
        }

        #[cfg(target_os = "macos")]
        if std::env::var("AURA_DISABLE_KEYCHAIN").is_err() {
            if let Some(key) = Self::try_macos_keychain() {
                return Ok(Self {
                    master_key: key,
                    backend_name: "macos-keychain".to_string(),
                    key_file_path: None,
                });
            }
        }

        fs::create_dir_all(key_dir)
            .map_err(|e| GuardError::SecretVault(format!("Failed to create key dir: {}", e)))?;

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = fs::metadata(key_dir) {
                let mut p = meta.permissions();
                p.set_mode(0o700);
                let _ = fs::set_permissions(key_dir, p);
            }
        }

        let key_file = key_dir.join("master.key");
        let mut key = [0u8; 32];
        if key_file.exists() {
            let content = fs::read_to_string(&key_file).map_err(|e| {
                GuardError::SecretVault(format!("Failed to read master.key: {}", e))
            })?;
            let decoded = hex::decode(content.trim())
                .map_err(|_| GuardError::SecretVault("Corrupted master.key hex".to_string()))?;
            if decoded.len() != 32 {
                return Err(GuardError::SecretVault(
                    "Invalid master.key length".to_string(),
                ));
            }
            key.copy_from_slice(&decoded);
        } else {
            rand::rngs::OsRng.fill_bytes(&mut key);
            let encoded = hex::encode(key);
            fs::write(&key_file, encoded).map_err(|e| {
                GuardError::SecretVault(format!("Failed to write master.key: {}", e))
            })?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                if let Ok(meta) = fs::metadata(&key_file) {
                    let mut p = meta.permissions();
                    p.set_mode(0o600);
                    let _ = fs::set_permissions(&key_file, p);
                }
            }
        }

        Ok(Self {
            master_key: key,
            backend_name: "protected-keyfile".to_string(),
            key_file_path: Some(key_file),
        })
    }

    pub fn ephemeral_for_tests() -> Self {
        let mut key = [0u8; 32];
        rand::rngs::OsRng.fill_bytes(&mut key);
        Self {
            master_key: key,
            backend_name: "ephemeral-test".to_string(),
            key_file_path: None,
        }
    }

    #[cfg(target_os = "macos")]
    fn try_macos_keychain() -> Option<[u8; 32]> {
        // Opt-in to interactive keychain only if AURA_USE_OS_KEYCHAIN=1 so headless runs never trigger GUI prompts
        if std::env::var("AURA_USE_OS_KEYCHAIN").ok().as_deref() != Some("1") {
            return None;
        }
        let find = std::process::Command::new("/usr/bin/security")
            .args([
                "find-generic-password",
                "-s",
                "no.aura.server.master-key",
                "-a",
                "auraserver",
                "-w",
            ])
            .output()
            .ok()?;
        if find.status.success() {
            let hex_str = String::from_utf8_lossy(&find.stdout);
            let bytes = hex::decode(hex_str.trim()).ok()?;
            if bytes.len() == 32 {
                let mut key = [0u8; 32];
                key.copy_from_slice(&bytes);
                return Some(key);
            }
        }
        let mut fresh = [0u8; 32];
        rand::rngs::OsRng.fill_bytes(&mut fresh);
        let hex_fresh = hex::encode(fresh);
        let add = std::process::Command::new("/usr/bin/security")
            .args([
                "add-generic-password",
                "-U",
                "-s",
                "no.aura.server.master-key",
                "-a",
                "auraserver",
                "-w",
                &hex_fresh,
            ])
            .output()
            .ok()?;
        if add.status.success() {
            Some(fresh)
        } else {
            None
        }
    }

    pub fn backend(&self) -> &str {
        &self.backend_name
    }

    pub fn key_file_path(&self) -> Option<&Path> {
        self.key_file_path.as_deref()
    }

    pub fn derive_subkey(&self, context: &str) -> Result<[u8; 32], GuardError> {
        hkdf_sha256(
            &self.master_key,
            b"auraserver-secret-vault-v1",
            context.as_bytes(),
        )
    }

    pub fn seal_secret(&self, context: &str, plaintext: &[u8]) -> Result<Vec<u8>, GuardError> {
        let mut subkey = self.derive_subkey(context)?;
        let out = aes_256_gcm_seal(&subkey, plaintext, context.as_bytes());
        subkey.zeroize();
        out
    }

    pub fn open_secret(&self, context: &str, sealed: &[u8]) -> Result<Vec<u8>, GuardError> {
        let mut subkey = self.derive_subkey(context)?;
        let out = aes_256_gcm_open(&subkey, sealed, context.as_bytes());
        subkey.zeroize();
        out
    }
}

// -----------------------------------------------------------------------------
// Core Cryptographic Primitives (P-256, ECDH, ECDSA, HKDF, HMAC, AES-256-GCM)
// -----------------------------------------------------------------------------
#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct P256KeyMaterial {
    pub public_key_spki_der: Vec<u8>,
    pub private_key_pkcs8_der: Vec<u8>,
}

struct HkdfLen32;
impl hkdf::KeyType for HkdfLen32 {
    fn len(&self) -> usize {
        32
    }
}

pub fn hkdf_sha256(ikm: &[u8], salt_bytes: &[u8], info: &[u8]) -> Result<[u8; 32], GuardError> {
    let salt = hkdf::Salt::new(hkdf::HKDF_SHA256, salt_bytes);
    let prk = salt.extract(ikm);
    let infos = [info];
    let okm = prk
        .expand(&infos, HkdfLen32)
        .map_err(|_| GuardError::Crypto("HKDF expand failed".to_string()))?;
    let mut out = [0u8; 32];
    okm.fill(&mut out)
        .map_err(|_| GuardError::Crypto("HKDF fill failed".to_string()))?;
    Ok(out)
}

pub fn hmac_sha256(key_bytes: &[u8], data: &[u8]) -> [u8; 32] {
    let key = hmac::Key::new(hmac::HMAC_SHA256, key_bytes);
    let tag = hmac::sign(&key, data);
    let mut out = [0u8; 32];
    out.copy_from_slice(tag.as_ref());
    out
}

pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let d = digest::digest(&digest::SHA256, data);
    let mut out = [0u8; 32];
    out.copy_from_slice(d.as_ref());
    out
}

/// Computes the 44-character standard Base64 SHA-256 pin of a DER-encoded SubjectPublicKeyInfo.
/// Matches `AuraGuard/guard.go:PublicKeyPin` and `AuraCoreClient.kt:validPin`.
pub fn spki_pin_base64(spki_der: &[u8]) -> String {
    let digest = sha256_bytes(spki_der);
    BASE64_STD.encode(digest)
}

pub fn aes_256_gcm_seal(
    key_bytes: &[u8; 32],
    plaintext: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, GuardError> {
    let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(key_bytes));
    let mut nonce_bytes = [0u8; 12];
    rand::rngs::OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);
    let ct = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| GuardError::Crypto("AES-256-GCM encryption failed".to_string()))?;
    let mut out = Vec::with_capacity(12 + ct.len());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn aes_256_gcm_open(
    key_bytes: &[u8; 32],
    sealed: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, GuardError> {
    if sealed.len() < 28 {
        return Err(GuardError::Crypto("Ciphertext too short".to_string()));
    }
    let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(key_bytes));
    let nonce = Nonce::from_slice(&sealed[..12]);
    cipher
        .decrypt(
            nonce,
            Payload {
                msg: &sealed[12..],
                aad,
            },
        )
        .map_err(|_| GuardError::Crypto("AES-256-GCM authentication failed".to_string()))
}

pub fn generate_p256_keypair() -> Result<P256KeyMaterial, GuardError> {
    let rng = SystemRandom::new();
    let pkcs8 =
        signature::EcdsaKeyPair::generate_pkcs8(&signature::ECDSA_P256_SHA256_ASN1_SIGNING, &rng)
            .map_err(|_| GuardError::Crypto("Failed to generate P-256 PKCS#8".to_string()))?;
    let kp = signature::EcdsaKeyPair::from_pkcs8(
        &signature::ECDSA_P256_SHA256_ASN1_SIGNING,
        pkcs8.as_ref(),
        &rng,
    )
    .map_err(|_| GuardError::Crypto("Failed to parse P-256 PKCS#8".to_string()))?;
    let raw_point = kp.public_key().as_ref();
    let spki_der = encode_p256_spki_der(raw_point);
    Ok(P256KeyMaterial {
        public_key_spki_der: spki_der,
        private_key_pkcs8_der: pkcs8.as_ref().to_vec(),
    })
}

pub fn encode_p256_spki_der(uncompressed_point: &[u8]) -> Vec<u8> {
    yasna::construct_der(|writer| {
        writer.write_sequence(|writer| {
            writer.next().write_sequence(|writer| {
                // id-ecPublicKey: 1.2.840.10045.2.1
                writer
                    .next()
                    .write_oid(&ObjectIdentifier::from_slice(&[1, 2, 840, 10045, 2, 1]));
                // secp256r1 / prime256v1: 1.2.840.10045.3.1.7
                writer
                    .next()
                    .write_oid(&ObjectIdentifier::from_slice(&[1, 2, 840, 10045, 3, 1, 7]));
            });
            writer
                .next()
                .write_bitvec_bytes(uncompressed_point, uncompressed_point.len() * 8);
        });
    })
}

#[derive(Clone, Debug)]
struct ParsedSpki {
    alg: &'static SignatureAlgorithm,
    raw_public_key: Vec<u8>,
}

impl PublicKeyData for ParsedSpki {
    fn der_bytes(&self) -> &[u8] {
        &self.raw_public_key
    }

    fn algorithm(&self) -> &SignatureAlgorithm {
        self.alg
    }
}

fn parse_supported_spki(spki_der: &[u8]) -> Result<ParsedSpki, GuardError> {
    if spki_der.is_empty() || spki_der.len() > 256 {
        return Err(GuardError::Crypto("Invalid SPKI size".to_string()));
    }
    let (alg_oid, curve_oid, bit_bytes) = yasna::parse_der(spki_der, |reader| {
        reader.read_sequence(|reader| {
            let (alg_oid, curve_oid) = reader.next().read_sequence(|reader| {
                let alg = reader.next().read_oid()?;
                let curve = reader.next().read_oid().ok();
                Ok((alg, curve))
            })?;
            let (bits, bit_len) = reader.next().read_bitvec_bytes()?;
            if bit_len != bits.len() * 8 {
                return Err(yasna::ASN1Error::new(yasna::ASN1ErrorKind::Invalid));
            }
            Ok((alg_oid, curve_oid, bits))
        })
    })
    .map_err(|_| GuardError::Crypto("Failed to parse SPKI DER".to_string()))?;

    let ec_oid = ObjectIdentifier::from_slice(&[1, 2, 840, 10045, 2, 1]);
    let p256_oid = ObjectIdentifier::from_slice(&[1, 2, 840, 10045, 3, 1, 7]);
    let ed25519_oid = ObjectIdentifier::from_slice(&[1, 3, 101, 112]);

    if alg_oid == ec_oid && curve_oid.as_ref() == Some(&p256_oid) {
        if bit_bytes.len() != 65 || bit_bytes[0] != 0x04 {
            return Err(GuardError::Crypto(
                "Invalid P-256 uncompressed point".to_string(),
            ));
        }
        Ok(ParsedSpki {
            alg: &PKCS_ECDSA_P256_SHA256,
            raw_public_key: bit_bytes,
        })
    } else if alg_oid == ed25519_oid && curve_oid.is_none() {
        if bit_bytes.len() != 32 {
            return Err(GuardError::Crypto(
                "Invalid Ed25519 public key length".to_string(),
            ));
        }
        Ok(ParsedSpki {
            alg: &PKCS_ED25519,
            raw_public_key: bit_bytes,
        })
    } else {
        Err(GuardError::Crypto(
            "Unsupported SPKI algorithm (only P-256 and Ed25519 supported)".to_string(),
        ))
    }
}

/// Performs ephemeral P-256 ECDH with a peer's SubjectPublicKeyInfo DER, returning `(ephemeral_spki_der, shared_secret_32)`.
pub fn p256_ecdh_ephemeral(peer_spki_der: &[u8]) -> Result<(Vec<u8>, [u8; 32]), GuardError> {
    let parsed = parse_supported_spki(peer_spki_der)?;
    if parsed.alg != &PKCS_ECDSA_P256_SHA256 {
        return Err(GuardError::Crypto(
            "ECDH requires P-256 public key".to_string(),
        ));
    }
    let rng = SystemRandom::new();
    let my_priv = agreement::EphemeralPrivateKey::generate(&agreement::ECDH_P256, &rng)
        .map_err(|_| GuardError::Crypto("Failed to generate ephemeral P-256 key".to_string()))?;
    let my_pub = my_priv.compute_public_key().map_err(|_| {
        GuardError::Crypto("Failed to compute ephemeral P-256 public key".to_string())
    })?;
    let my_spki = encode_p256_spki_der(my_pub.as_ref());

    let peer_pub = agreement::UnparsedPublicKey::new(&agreement::ECDH_P256, &parsed.raw_public_key);
    let shared = agreement::agree_ephemeral(my_priv, &peer_pub, |secret_bytes| {
        let mut out = [0u8; 32];
        out.copy_from_slice(secret_bytes);
        out
    })
    .map_err(|_| GuardError::Crypto("Invalid peer P-256 point on curve".to_string()))?;

    Ok((my_spki, shared))
}

pub fn sign_p256_asn1(pkcs8_der: &[u8], message: &[u8]) -> Result<Vec<u8>, GuardError> {
    let rng = SystemRandom::new();
    let kp = signature::EcdsaKeyPair::from_pkcs8(
        &signature::ECDSA_P256_SHA256_ASN1_SIGNING,
        pkcs8_der,
        &rng,
    )
    .map_err(|_| GuardError::Crypto("Invalid P-256 PKCS#8 private key".to_string()))?;
    let sig = kp
        .sign(&rng, message)
        .map_err(|_| GuardError::Crypto("ECDSA P-256 signing failed".to_string()))?;
    Ok(sig.as_ref().to_vec())
}

pub fn verify_spki_signature(
    spki_der: &[u8],
    message: &[u8],
    signature_bytes: &[u8],
) -> Result<(), GuardError> {
    let parsed = parse_supported_spki(spki_der)?;
    if parsed.alg == &PKCS_ECDSA_P256_SHA256 {
        let pub_key = signature::UnparsedPublicKey::new(
            &signature::ECDSA_P256_SHA256_ASN1,
            &parsed.raw_public_key,
        );
        pub_key
            .verify(message, signature_bytes)
            .map_err(|_| GuardError::InvalidProofOfPossession)
    } else {
        let pub_key =
            signature::UnparsedPublicKey::new(&signature::ED25519, &parsed.raw_public_key);
        pub_key
            .verify(message, signature_bytes)
            .map_err(|_| GuardError::InvalidProofOfPossession)
    }
}

/// Exact wire-compatible QR pairing message from `AuraGuard/pairing.go:158-174` & `pairing_p256.go:82-95`.
pub fn build_qr_pairing_p256_signed_input(
    server_pin: &[u8; 32],
    offer_token: &[u8; 32],
    spki_der: &[u8],
    tls_exporter_32: &[u8; 32],
) -> Vec<u8> {
    let spki_hash = sha256_bytes(spki_der);
    let mut pairing_msg = Vec::with_capacity(25 + 128);
    pairing_msg.extend_from_slice(b"AuraGuard QR pairing v1\x00");
    pairing_msg.extend_from_slice(server_pin);
    pairing_msg.extend_from_slice(offer_token);
    pairing_msg.extend_from_slice(&spki_hash);
    pairing_msg.extend_from_slice(tls_exporter_32);

    let mut p256_input = Vec::with_capacity(38 + pairing_msg.len());
    p256_input.extend_from_slice(b"AuraGuard QR pairing ECDSA P-256 v1\x00");
    p256_input.extend_from_slice(&pairing_msg);
    p256_input
}

/// Extracts the exact DER-encoded `SubjectPublicKeyInfo` from a DER-encoded X.509 certificate.
pub fn extract_cert_spki_der(cert_der: &[u8]) -> Result<Vec<u8>, GuardError> {
    yasna::parse_der(cert_der, |reader| {
        reader.read_sequence(|reader| {
            // tbsCertificate
            let spki = reader.next().read_sequence(|tbs| {
                // optional [0] EXPLICIT version (X.509 v3)
                let _ = tbs.read_optional(|r| {
                    r.read_tagged(yasna::Tag::context(0), |inner| inner.read_der())
                })?;
                // serialNumber
                let _ = tbs.next().read_der()?;
                // signature AlgorithmIdentifier
                let _ = tbs.next().read_der()?;
                // issuer Name
                let _ = tbs.next().read_der()?;
                // validity
                let _ = tbs.next().read_der()?;
                // subject Name
                let _ = tbs.next().read_der()?;
                // subjectPublicKeyInfo (exact raw DER!)
                let spki_raw = tbs.next().read_der()?;
                // skip remaining optional fields in tbsCertificate
                while tbs.next().read_der().is_ok() {}
                Ok(spki_raw)
            })?;
            // signatureAlgorithm
            let _ = reader.next().read_der()?;
            // signatureValue
            let _ = reader.next().read_der()?;
            Ok(spki)
        })
    })
    .map_err(|_| {
        GuardError::Certificate("Failed to extract SPKI DER from X.509 certificate".to_string())
    })
}

// -----------------------------------------------------------------------------
// Epoch Record Transport (compatible with AuraGuard/session.go & epoch.go)
// -----------------------------------------------------------------------------
pub struct EpochRecordSession {
    master_secret: [u8; 32],
    is_server: bool,
    current_epoch: u64,
    tx_seq: u64,
    rx_seq: u64,
    tx_key: [u8; 32],
    rx_key: [u8; 32],
}

impl Drop for EpochRecordSession {
    fn drop(&mut self) {
        self.master_secret.zeroize();
        self.tx_key.zeroize();
        self.rx_key.zeroize();
    }
}

impl EpochRecordSession {
    pub fn new(
        master_secret: [u8; 32],
        is_server: bool,
        initial_epoch: u64,
    ) -> Result<Self, GuardError> {
        let (tx_key, rx_key) =
            Self::derive_directional_keys(&master_secret, initial_epoch, is_server)?;
        Ok(Self {
            master_secret,
            is_server,
            current_epoch: initial_epoch,
            tx_seq: 0,
            rx_seq: 0,
            tx_key,
            rx_key,
        })
    }

    fn derive_directional_keys(
        master: &[u8; 32],
        epoch: u64,
        is_server: bool,
    ) -> Result<([u8; 32], [u8; 32]), GuardError> {
        let epoch_salt = epoch.to_be_bytes();
        let s2c = hkdf_sha256(master, &epoch_salt, b"auraguard-record-s2c-v1")?;
        let c2s = hkdf_sha256(master, &epoch_salt, b"auraguard-record-c2s-v1")?;
        if is_server {
            Ok((s2c, c2s))
        } else {
            Ok((c2s, s2c))
        }
    }

    pub fn epoch(&self) -> u64 {
        self.current_epoch
    }

    pub fn rotate(&mut self, next_epoch: u64) -> Result<(), GuardError> {
        if next_epoch <= self.current_epoch {
            return Err(GuardError::Crypto(
                "Epoch must increase monotonically".to_string(),
            ));
        }
        let (tx_key, rx_key) =
            Self::derive_directional_keys(&self.master_secret, next_epoch, self.is_server)?;
        self.tx_key.zeroize();
        self.rx_key.zeroize();
        self.tx_key = tx_key;
        self.rx_key = rx_key;
        self.current_epoch = next_epoch;
        self.tx_seq = 0;
        self.rx_seq = 0;
        Ok(())
    }

    fn seq_nonce(epoch: u64, seq: u64) -> [u8; 12] {
        let mut nonce = [0u8; 12];
        nonce[..4].copy_from_slice(&(epoch as u32).to_be_bytes());
        nonce[4..].copy_from_slice(&seq.to_be_bytes());
        nonce
    }

    pub fn seal(&mut self, payload: &[u8], aad: &[u8]) -> Result<Vec<u8>, GuardError> {
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&self.tx_key));
        let seq = self.tx_seq;
        self.tx_seq = self
            .tx_seq
            .checked_add(1)
            .ok_or_else(|| GuardError::Crypto("Record sequence overflow".to_string()))?;
        let nonce_bytes = Self::seq_nonce(self.current_epoch, seq);
        let ct = cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload { msg: payload, aad },
            )
            .map_err(|_| GuardError::Crypto("Epoch record seal failed".to_string()))?;
        let mut packet = Vec::with_capacity(16 + ct.len());
        packet.extend_from_slice(&self.current_epoch.to_be_bytes());
        packet.extend_from_slice(&seq.to_be_bytes());
        packet.extend_from_slice(&ct);
        Ok(packet)
    }

    pub fn open(&mut self, packet: &[u8], aad: &[u8]) -> Result<Vec<u8>, GuardError> {
        if packet.len() < 32 {
            return Err(GuardError::Crypto("Epoch packet truncated".to_string()));
        }
        let pkt_epoch = u64::from_be_bytes(packet[0..8].try_into().unwrap());
        let pkt_seq = u64::from_be_bytes(packet[8..16].try_into().unwrap());
        if pkt_epoch != self.current_epoch {
            return Err(GuardError::Crypto(format!(
                "Epoch mismatch: expected {}, got {}",
                self.current_epoch, pkt_epoch
            )));
        }
        if pkt_seq < self.rx_seq {
            return Err(GuardError::Crypto(
                "Replay detected in epoch record stream".to_string(),
            ));
        }
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&self.rx_key));
        let nonce_bytes = Self::seq_nonce(pkt_epoch, pkt_seq);
        let plain = cipher
            .decrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: &packet[16..],
                    aad,
                },
            )
            .map_err(|_| GuardError::Crypto("Epoch record open failed".to_string()))?;
        self.rx_seq = pkt_seq + 1;
        Ok(plain)
    }
}

// -----------------------------------------------------------------------------
// Persistent Server Identity & Device Certificate Authority
// -----------------------------------------------------------------------------
#[derive(Clone)]
pub struct PersistentServerIdentity {
    pub ca_cert_pem: String,
    pub ca_cert_der: Vec<u8>,
    ca_key_pem: String,
    ca_subject_name: String,
    pub tls_cert_pem: String,
    pub tls_cert_der: Vec<u8>,
    pub tls_key_pem: String,
    pub spki_pin: String,
    pub not_before: i64,
    pub not_after: i64,
}

impl PersistentServerIdentity {
    pub fn load_or_create(
        db: &Database,
        vault: &LocalSecretVault,
        server_name: &str,
        extra_sans: &[String],
    ) -> Result<Self, GuardError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();

        if let Some((ca_pem, ca_key_enc, tls_pem, tls_key_enc, spki_pin, not_before, not_after)) =
            db.load_server_identity()?
        {
            let ca_key_bytes = vault.open_secret("server-ca-key-v1", &ca_key_enc)?;
            let tls_key_bytes = vault.open_secret("server-tls-key-v1", &tls_key_enc)?;
            let ca_key_pem = String::from_utf8(ca_key_bytes)
                .map_err(|_| GuardError::Certificate("Invalid UTF-8 CA key PEM".to_string()))?;
            let tls_key_pem = String::from_utf8(tls_key_bytes)
                .map_err(|_| GuardError::Certificate("Invalid UTF-8 TLS key PEM".to_string()))?;

            // Auto-renew TLS leaf if less than 7 days remain, keeping the same TLS keypair so SPKI pin stays identical!
            if not_after - now > 7 * 86400 {
                let ca_cert_der = pem::parse(&ca_pem)
                    .map_err(|e| GuardError::Certificate(e.to_string()))?
                    .into_contents();
                let tls_cert_der = pem::parse(&tls_pem)
                    .map_err(|e| GuardError::Certificate(e.to_string()))?
                    .into_contents();
                return Ok(Self {
                    ca_cert_pem: ca_pem,
                    ca_cert_der,
                    ca_key_pem,
                    ca_subject_name: server_name.to_string(),
                    tls_cert_pem: tls_pem,
                    tls_cert_der,
                    tls_key_pem,
                    spki_pin,
                    not_before,
                    not_after,
                });
            }

            // Re-issue leaf TLS cert with the SAME TLS keypair and CA keypair (zero pin disruption!)
            let ca_key = KeyPair::from_pem(&ca_key_pem)
                .map_err(|e| GuardError::Certificate(e.to_string()))?;
            let tls_key = KeyPair::from_pem(&tls_key_pem)
                .map_err(|e| GuardError::Certificate(e.to_string()))?;
            return Self::issue_and_save(db, vault, server_name, extra_sans, ca_key, tls_key);
        }

        let ca_key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;
        let tls_key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;
        Self::issue_and_save(db, vault, server_name, extra_sans, ca_key, tls_key)
    }

    fn build_ca_params(server_name: &str, now_dt: time::OffsetDateTime) -> CertificateParams {
        let mut ca_params = CertificateParams::default();
        ca_params.is_ca = IsCa::Ca(BasicConstraints::Constrained(0));
        ca_params.key_usages = vec![
            KeyUsagePurpose::KeyCertSign,
            KeyUsagePurpose::DigitalSignature,
            KeyUsagePurpose::CrlSign,
        ];
        ca_params
            .distinguished_name
            .push(DnType::OrganizationName, "Aura Systems Local Root");
        ca_params
            .distinguished_name
            .push(DnType::CommonName, format!("{} Authority", server_name));
        ca_params.not_before = now_dt - time::Duration::minutes(5);
        ca_params.not_after = now_dt + time::Duration::days(3650);
        ca_params
    }

    fn issue_and_save(
        db: &Database,
        vault: &LocalSecretVault,
        server_name: &str,
        extra_sans: &[String],
        ca_key: KeyPair,
        tls_key: KeyPair,
    ) -> Result<Self, GuardError> {
        let now_dt = time::OffsetDateTime::now_utc();
        let ca_params = Self::build_ca_params(server_name, now_dt);
        let ca_cert = ca_params
            .self_signed(&ca_key)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;

        let mut leaf_params = CertificateParams::default();
        leaf_params.is_ca = IsCa::NoCa;
        leaf_params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
        leaf_params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ServerAuth];
        leaf_params
            .distinguished_name
            .push(DnType::OrganizationName, "Aura Systems");
        leaf_params
            .distinguished_name
            .push(DnType::CommonName, server_name);

        let not_before_dt = now_dt - time::Duration::minutes(5);
        let not_after_dt = now_dt + time::Duration::days(395);
        leaf_params.not_before = not_before_dt;
        leaf_params.not_after = not_after_dt;

        let mut sans: Vec<SanType> = vec![
            SanType::DnsName(
                "localhost"
                    .try_into()
                    .map_err(|e: rcgen::Error| GuardError::Certificate(e.to_string()))?,
            ),
            SanType::IpAddress(IpAddr::V4(std::net::Ipv4Addr::LOCALHOST)),
            SanType::IpAddress(IpAddr::V6(std::net::Ipv6Addr::LOCALHOST)),
        ];

        for candidate in extra_sans {
            let trimmed = candidate.trim();
            if trimmed.is_empty() {
                continue;
            }
            if let Ok(ip) = trimmed.parse::<IpAddr>() {
                let san = SanType::IpAddress(ip);
                if !sans.contains(&san) {
                    sans.push(san);
                }
            } else if let Ok(dns) = trimmed.try_into() {
                let san = SanType::DnsName(dns);
                if !sans.contains(&san) {
                    sans.push(san);
                }
            }
        }
        leaf_params.subject_alt_names = sans;

        let tls_cert = leaf_params
            .signed_by(&tls_key, &ca_cert, &ca_key)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;

        let tls_cert_der = tls_cert.der().to_vec();
        let spki_der = extract_cert_spki_der(&tls_cert_der)?;
        let spki_pin = spki_pin_base64(&spki_der);

        let ca_cert_pem = ca_cert.pem();
        let ca_cert_der = ca_cert.der().to_vec();
        let ca_key_pem = ca_key.serialize_pem();
        let tls_cert_pem = tls_cert.pem();
        let tls_key_pem = tls_key.serialize_pem();

        let ca_key_enc = vault.seal_secret("server-ca-key-v1", ca_key_pem.as_bytes())?;
        let tls_key_enc = vault.seal_secret("server-tls-key-v1", tls_key_pem.as_bytes())?;

        let nb = not_before_dt.unix_timestamp();
        let na = not_after_dt.unix_timestamp();

        db.save_server_identity(
            &ca_cert_pem,
            &ca_key_enc,
            &tls_cert_pem,
            &tls_key_enc,
            &spki_pin,
            nb,
            na,
        )?;

        Ok(Self {
            ca_cert_pem,
            ca_cert_der,
            ca_key_pem,
            ca_subject_name: server_name.to_string(),
            tls_cert_pem,
            tls_cert_der,
            tls_key_pem,
            spki_pin,
            not_before: nb,
            not_after: na,
        })
    }

    /// Issues or renews an X.509 v3 client certificate (`application/pkix-cert` DER) for an authenticated, non-revoked device.
    pub fn issue_or_renew_device_certificate(
        &self,
        db: &Database,
        device_id: &str,
        supplied_spki_der: Option<&[u8]>,
        proof_challenge: Option<&[u8]>,
        proof_signature: Option<&[u8]>,
    ) -> Result<Vec<u8>, GuardError> {
        let device = db
            .get_trusted_device(device_id)
            .map_err(|_| GuardError::UnauthorizedDevice)?;
        if device.revoked {
            let _ = db.record_guard_event(
                "WARN",
                "revoked_device_renewal_blocked",
                &format!(
                    "Blocked certificate renewal attempt from revoked device '{}'.",
                    device_id
                ),
            );
            return Err(GuardError::UnauthorizedDevice);
        }

        // Determine target SPKI DER
        let target_spki: Vec<u8> = match (supplied_spki_der, device.public_key_spki.as_deref()) {
            (Some(new_spki), Some(existing_spki)) => {
                // Key must match enrolled identity unless proving possession of a newly rotated key
                let same: bool = new_spki.ct_eq(existing_spki).into();
                if !same {
                    match (proof_challenge, proof_signature) {
                        (Some(ch), Some(sig)) => verify_spki_signature(new_spki, ch, sig)?,
                        _ => return Err(GuardError::InvalidProofOfPossession),
                    }
                } else if let (Some(ch), Some(sig)) = (proof_challenge, proof_signature) {
                    verify_spki_signature(new_spki, ch, sig)?;
                }
                new_spki.to_vec()
            }
            (Some(new_spki), None) => {
                // First certificate enrollment with caller-supplied key: require proof-of-possession if challenge provided
                if let (Some(ch), Some(sig)) = (proof_challenge, proof_signature) {
                    verify_spki_signature(new_spki, ch, sig)?;
                }
                new_spki.to_vec()
            }
            (None, Some(existing_spki)) => existing_spki.to_vec(),
            (None, None) => {
                return Err(GuardError::Certificate(
                    "Device has no enrolled public key SPKI; submit SPKI DER with proof of possession".to_string(),
                ));
            }
        };

        let parsed_pub = parse_supported_spki(&target_spki)?;
        let pin = spki_pin_base64(&target_spki);

        let ca_key = KeyPair::from_pem(&self.ca_key_pem)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;
        let now_dt = time::OffsetDateTime::now_utc();
        let ca_params = Self::build_ca_params(&self.ca_subject_name, now_dt);
        let ca_cert = ca_params
            .self_signed(&ca_key)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;

        let mut client_params = CertificateParams::default();
        client_params.is_ca = IsCa::NoCa;
        client_params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
        client_params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ClientAuth];
        client_params
            .distinguished_name
            .push(DnType::OrganizationName, "Aura Systems Trusted Device");
        client_params
            .distinguished_name
            .push(DnType::CommonName, device_id);

        let mut serial_bytes = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut serial_bytes);
        serial_bytes[0] &= 0x7F;
        serial_bytes[0] |= 0x01; // Ensure positive non-zero ASN.1 serial matching AuraGuard/enrollment.go:42-47
        client_params.serial_number = Some(SerialNumber::from_slice(&serial_bytes));

        let not_before_dt = now_dt - time::Duration::minutes(1);
        let not_after_dt = now_dt + time::Duration::hours(24);
        client_params.not_before = not_before_dt;
        client_params.not_after = not_after_dt;

        let issued = client_params
            .signed_by(&parsed_pub, &ca_cert, &ca_key)
            .map_err(|e| GuardError::Certificate(e.to_string()))?;
        let cert_der = issued.der().to_vec();

        // Cryptographically verify the newly issued DER certificate against the CA before returning
        verify_client_certificate_der(&cert_der, ca_cert.der())?;
        let extracted_spki = extract_cert_spki_der(&cert_der)?;
        if extracted_spki != target_spki {
            return Err(GuardError::Certificate(
                "Issued certificate SPKI mismatch".to_string(),
            ));
        }

        db.update_device_cert(
            device_id,
            &target_spki,
            &pin,
            &cert_der,
            not_after_dt.unix_timestamp(),
        )?;

        let _ = db.record_guard_event(
            "INFO",
            "device_certificate_issued",
            &format!(
                "Issued X.509 client certificate for trusted device '{}'.",
                device_id
            ),
        );

        Ok(cert_der)
    }
}

/// Verifies a DER-encoded X.509 client certificate against an issuer CA DER certificate.
pub fn verify_client_certificate_der(cert_der: &[u8], ca_der: &[u8]) -> Result<(), GuardError> {
    let cert_pki = CertificateDer::from(cert_der);
    let end_entity = webpki::EndEntityCert::try_from(&cert_pki)
        .map_err(|e| GuardError::Certificate(format!("Invalid X.509 end-entity DER: {:?}", e)))?;

    let ca_pki = CertificateDer::from(ca_der);
    let anchor = webpki::anchor_from_trusted_cert(&ca_pki)
        .map_err(|e| GuardError::Certificate(format!("Invalid CA trust anchor: {:?}", e)))?;
    let anchors: [TrustAnchor<'_>; 1] = [anchor];

    let now_secs = time::OffsetDateTime::now_utc().unix_timestamp().max(0) as u64;
    let algs = webpki::ALL_VERIFICATION_ALGS;

    end_entity
        .verify_for_usage(
            algs,
            &anchors,
            &[],
            UnixTime::since_unix_epoch(std::time::Duration::from_secs(now_secs)),
            webpki::KeyUsage::client_auth(),
            None,
            None,
        )
        .map(|_| ())
        .map_err(|e| {
            GuardError::Certificate(format!("Client certificate verification failed: {:?}", e))
        })
}

// -----------------------------------------------------------------------------
// Local Deterministic Security Monitoring & Honest Jarvis Status
// -----------------------------------------------------------------------------
#[derive(Serialize, Debug, Clone)]
pub struct GuardStatus {
    pub active: bool,
    pub telemetry_mode: String,
    pub jarvis_status: String,
    pub jarvis_state: String,
    pub learning_mode: String,
    pub server_spki_pin: Option<String>,
    pub cert_expires_at: Option<i64>,
    pub failed_auth_last_hour: usize,
    pub last_security_scan: String,
    pub checks_performed: Vec<String>,
    pub checks_skipped: Vec<String>,
    pub vulnerabilities: Vec<VulnerabilityItem>,
    pub events: Vec<GuardEvent>,
}

#[derive(Serialize, Debug, Clone)]
pub struct VulnerabilityItem {
    pub id: String,
    pub severity: String,
    pub component: String,
    pub title: String,
    pub description: String,
    pub patch_guidance: String,
}

#[derive(Serialize, Debug, Clone)]
pub struct GuardEvent {
    pub id: String,
    pub timestamp: String,
    pub level: String,
    pub message: String,
    pub local_only: bool,
}

pub fn collect_guard_status(
    db: &Database,
    db_path: Option<&str>,
    key_file_path: Option<&Path>,
    https_port: u16,
    tls_operational: bool,
) -> GuardStatus {
    let mut vulns = Vec::new();
    let mut checks_performed = Vec::new();
    let mut checks_skipped = Vec::new();

    let now = time::OffsetDateTime::now_utc();
    let now_unix = now.unix_timestamp();
    let now_str = now
        .format(&time::format_description::well_known::Rfc3339)
        .unwrap_or_else(|_| "Now".to_string());

    // 1. SQLite Database Integrity Check
    checks_performed.push("sqlite_integrity_quick_check".to_string());
    match db.integrity_check() {
        Ok(true) => {}
        Ok(false) => {
            vulns.push(VulnerabilityItem {
                id: "vuln-db-integrity".to_string(),
                severity: "CRITICAL".to_string(),
                component: "AuraDB SQLite".to_string(),
                title: "Database Integrity Check Failed".to_string(),
                description: "SQLite PRAGMA quick_check reported page or index corruption."
                    .to_string(),
                patch_guidance: "Restore from the latest verified encrypted backup snapshot."
                    .to_string(),
            });
        }
        Err(e) => {
            vulns.push(VulnerabilityItem {
                id: "vuln-db-query-err".to_string(),
                severity: "HIGH".to_string(),
                component: "AuraDB SQLite".to_string(),
                title: "Database Health Query Failed".to_string(),
                description: format!("Unable to verify SQLite integrity: {}", e),
                patch_guidance: "Inspect storage availability and filesystem permissions."
                    .to_string(),
            });
        }
    }

    // 2. Cross-Platform Database & Master Key File Permissions Check
    if let Some(path_str) = db_path {
        let p = Path::new(path_str);
        if p.exists() {
            check_sensitive_file_permissions(
                p,
                "AuraDB Local File",
                "vuln-db-perm",
                &mut vulns,
                &mut checks_performed,
                &mut checks_skipped,
            );
        } else {
            checks_skipped.push("db_file_permissions (in-memory or non-existent path)".to_string());
        }
    } else {
        checks_skipped.push("db_file_permissions (in-memory database)".to_string());
    }

    if let Some(kf) = key_file_path {
        if kf.exists() {
            check_sensitive_file_permissions(
                kf,
                "AuraGuard Master Key",
                "vuln-key-perm",
                &mut vulns,
                &mut checks_performed,
                &mut checks_skipped,
            );
        }
    }

    // 3. Persistent Server TLS Certificate & Expiration Monitoring
    let mut server_spki_pin = None;
    let mut cert_expires_at = None;
    checks_performed.push("tls_certificate_lifecycle".to_string());
    if let Ok(Some((_, _, _, _, pin, _, not_after))) = db.load_server_identity() {
        server_spki_pin = Some(pin);
        cert_expires_at = Some(not_after);
        let remaining_days = (not_after - now_unix) / 86400;
        if not_after <= now_unix {
            vulns.push(VulnerabilityItem {
                id: "vuln-tls-expired".to_string(),
                severity: "CRITICAL".to_string(),
                component: "AuraGuard TLS".to_string(),
                title: "Server TLS Certificate Expired".to_string(),
                description: "The local HTTPS server certificate is past its NotAfter timestamp."
                    .to_string(),
                patch_guidance:
                    "Restart AuraServer or trigger certificate rotation to renew automatically."
                        .to_string(),
            });
        } else if remaining_days < 14 {
            vulns.push(VulnerabilityItem {
                id: "vuln-tls-expiring".to_string(),
                severity: "MEDIUM".to_string(),
                component: "AuraGuard TLS".to_string(),
                title: "Server TLS Certificate Expiring Soon".to_string(),
                description: format!(
                    "Server TLS certificate expires in {} day(s).",
                    remaining_days
                ),
                patch_guidance: "Automatic renewal triggers within 7 days of expiration."
                    .to_string(),
            });
        }
    } else if !tls_operational {
        vulns.push(VulnerabilityItem {
            id: "vuln-tls-uninitialized".to_string(),
            severity: "MEDIUM".to_string(),
            component: "AuraGuard TLS".to_string(),
            title: "TLS Listener Not Active".to_string(),
            description: format!(
                "Configured HTTPS port {} does not yet have an active persistent TLS listener.",
                https_port
            ),
            patch_guidance: "Start the full HTTPS runtime to initialize persistent TLS identity."
                .to_string(),
        });
    }

    // 4. Failed Authentication & Failed Pairing Monitoring (last hour)
    checks_performed.push("auth_and_pairing_anomaly_window".to_string());
    let failed_auth = db
        .count_recent_guard_events_by_type("auth_failed", now_unix - 3600)
        .unwrap_or(0);
    let failed_pair = db
        .count_recent_guard_events_by_type("pairing_failed", now_unix - 3600)
        .unwrap_or(0);

    if failed_auth >= 10 {
        vulns.push(VulnerabilityItem {
            id: "vuln-auth-bruteforce".to_string(),
            severity: "HIGH".to_string(),
            component: "AuraGuard Authentication".to_string(),
            title: "Repeated Failed Login Attempts Detected".to_string(),
            description: format!("Recorded {} failed authentication attempts in the last 60 minutes.", failed_auth),
            patch_guidance: "Verify local network access and rotate user passwords if unauthorized.".to_string(),
        });
    }
    if failed_pair >= 5 {
        vulns.push(VulnerabilityItem {
            id: "vuln-pair-bruteforce".to_string(),
            severity: "MEDIUM".to_string(),
            component: "AuraConnect Pairing".to_string(),
            title: "Repeated Failed Pairing Code Attempts".to_string(),
            description: format!(
                "Recorded {} failed 6-digit pairing attempts in the last 60 minutes.",
                failed_pair
            ),
            patch_guidance: "Rate limiting is enforced; cancel open pairing codes if unexpected."
                .to_string(),
        });
    }

    // 5. Configured Media Directories & Backup Verification
    checks_performed.push("configured_library_availability".to_string());
    let cfg = db.get_server_config().ok();
    if let Some(ref c) = cfg {
        for (label, dir_opt) in [("Music", &c.music_dir), ("Video", &c.video_dir)] {
            if let Some(d) = dir_opt.as_deref().filter(|s| !s.trim().is_empty()) {
                if !Path::new(d).exists() {
                    vulns.push(VulnerabilityItem {
                        id: format!("vuln-dir-{}", label.to_lowercase()),
                        severity: "LOW".to_string(),
                        component: "AuraMedia Storage".to_string(),
                        title: format!("{} Library Path Unavailable", label),
                        description: format!(
                            "Configured {} directory is currently offline or missing.",
                            label
                        ),
                        patch_guidance:
                            "Reconnect removable storage or update the library folder in Settings."
                                .to_string(),
                    });
                }
            }
        }
    }

    // Persist deterministic findings snapshot
    let finding_records: Vec<GuardFindingRecord> = vulns
        .iter()
        .map(|v| GuardFindingRecord {
            id: v.id.clone(),
            severity: v.severity.clone(),
            component: v.component.clone(),
            title: v.title.clone(),
            description: v.description.clone(),
            remediation: v.patch_guidance.clone(),
            created_at: now_unix,
        })
        .collect();
    let _ = db.replace_guard_findings(&finding_records);

    // Honest Jarvis status (deterministic security monitor + persisted local AI state)
    let jcfg = db.get_jarvis_config().ok();
    let jarvis_enabled = jcfg
        .as_ref()
        .map(|c| c.enabled)
        .or_else(|| cfg.as_ref().map(|c| c.jarvis_enabled))
        .unwrap_or(false);
    let verified_model = db.list_jarvis_models().ok().and_then(|models| {
        let active_id = jcfg.as_ref().and_then(|c| c.active_model_id.as_deref());
        active_id
            .and_then(|id| models.iter().find(|m| m.id == id && m.verified).cloned())
            .or_else(|| models.into_iter().find(|m| m.verified))
    });
    let has_runtime_bin = jcfg
        .as_ref()
        .and_then(|c| c.runtime_binary_path.as_deref())
        .map(|p| Path::new(p).is_file())
        .unwrap_or(false)
        || Path::new("/opt/homebrew/bin/llama-server").is_file()
        || Path::new("/usr/local/bin/llama-server").is_file();

    let (jarvis_state, jarvis_status, learning_mode) = if !jarvis_enabled {
        (
            "Disabled".to_string(),
            "Deterministic AuraGuard Active (Jarvis AI Disabled)".to_string(),
            "Opt-in Local Behavioral Learning Disabled".to_string(),
        )
    } else if let Some(m) = verified_model {
        if has_runtime_bin {
            (
                "Ready".to_string(),
                format!("AuraGuard + Jarvis Local AI Active ({})", m.name),
                "Local Behavioral Baseline + Grounded AI Inference (Zero Telemetry)".to_string(),
            )
        } else {
            (
                "Not Installed".to_string(),
                format!(
                    "Deterministic AuraGuard Active (Model {} Verified, Runtime Binary Missing)",
                    m.name
                ),
                "Deterministic Security Rules Only (No External AI Calls)".to_string(),
            )
        }
    } else if has_runtime_bin {
        (
            "Installed (No Model Active)".to_string(),
            "Deterministic AuraGuard Active (Local AI Runtime Installed — No Verified Model Active)"
                .to_string(),
            "Local Behavioral Baseline Active (Deterministic Rules Only)".to_string(),
        )
    } else {
        (
            "Not Installed".to_string(),
            "Deterministic AuraGuard Active (Jarvis Local AI Runtime Not Installed)".to_string(),
            "Deterministic Security Rules Only (No External AI Calls)".to_string(),
        )
    };

    // Build persisted + current scan event feed
    let mut events: Vec<GuardEvent> = db
        .list_recent_guard_events(25)
        .unwrap_or_default()
        .into_iter()
        .map(|r| {
            let ts = time::OffsetDateTime::from_unix_timestamp(r.created_at)
                .ok()
                .and_then(|t| {
                    t.format(&time::format_description::well_known::Rfc3339)
                        .ok()
                })
                .unwrap_or_else(|| now_str.clone());
            GuardEvent {
                id: r.id,
                timestamp: ts,
                level: r.level,
                message: r.message,
                local_only: r.local_only,
            }
        })
        .collect();

    if events.is_empty() {
        events.push(GuardEvent {
            id: "evt-guard-scan".to_string(),
            timestamp: now_str.clone(),
            level: "INFO".to_string(),
            message: format!(
                "Completed {} deterministic local security check(s) with {} finding(s).",
                checks_performed.len(),
                vulns.len()
            ),
            local_only: true,
        });
    }

    GuardStatus {
        active: true,
        telemetry_mode: "Local-Only / Zero Telemetry".to_string(),
        jarvis_status,
        jarvis_state,
        learning_mode,
        server_spki_pin,
        cert_expires_at,
        failed_auth_last_hour: failed_auth,
        last_security_scan: now_str,
        checks_performed,
        checks_skipped,
        vulnerabilities: vulns,
        events,
    }
}

#[cfg(unix)]
fn check_sensitive_file_permissions(
    path: &Path,
    component: &str,
    vuln_id: &str,
    vulns: &mut Vec<VulnerabilityItem>,
    checks_performed: &mut Vec<String>,
    _checks_skipped: &mut Vec<String>,
) {
    use std::os::unix::fs::PermissionsExt;
    checks_performed.push(format!("unix_permissions:{}", component));
    if let Ok(metadata) = fs::metadata(path) {
        let mode = metadata.permissions().mode();
        if mode & 0o077 != 0 {
            vulns.push(VulnerabilityItem {
                id: vuln_id.to_string(),
                severity: "HIGH".to_string(),
                component: component.to_string(),
                title: "Permissive Sensitive File Mode".to_string(),
                description: format!(
                    "{} has group or world access bits set (mode {:o}).",
                    component,
                    mode & 0o777
                ),
                patch_guidance:
                    "Restrict file permissions to mode 0600 owned by the AuraServer service user."
                        .to_string(),
            });
        }
    }
}

#[cfg(not(unix))]
fn check_sensitive_file_permissions(
    path: &Path,
    component: &str,
    vuln_id: &str,
    vulns: &mut Vec<VulnerabilityItem>,
    checks_performed: &mut Vec<String>,
    checks_skipped: &mut Vec<String>,
) {
    checks_performed.push(format!("file_attributes:{}", component));
    checks_skipped.push(format!("posix_mode_bits:{} (non-Unix OS)", component));
    if let Ok(metadata) = fs::metadata(path) {
        if metadata.permissions().readonly() && component.contains("AuraDB") {
            vulns.push(VulnerabilityItem {
                id: vuln_id.to_string(),
                severity: "MEDIUM".to_string(),
                component: component.to_string(),
                title: "Database Marked Read-Only".to_string(),
                description: format!("{} is marked read-only on disk.", component),
                patch_guidance: "Grant read/write ACL strictly to the AuraServer service account."
                    .to_string(),
            });
        }
    }
}

pub const AURA_MANIFEST_CONTEXT: &[u8] = b"AuraStore manifest v1\x00";

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SignedUpdateManifest {
    pub version: String,
    pub channel: String,
    pub platform: String,
    pub arch: String,
    pub artifact_sha256: String,
    pub release_notes: String,
}

fn parse_semver_tuple(v: &str) -> Result<(u64, u64, u64), GuardError> {
    let clean = v
        .trim()
        .trim_start_matches('v')
        .split('-')
        .next()
        .unwrap_or("");
    let parts: Vec<&str> = clean.split('.').collect();
    if parts.len() != 3 {
        return Err(GuardError::Crypto(format!("Invalid semver '{}'", v)));
    }
    let maj = parts[0]
        .parse::<u64>()
        .map_err(|_| GuardError::Crypto(format!("Invalid semver '{}'", v)))?;
    let min = parts[1]
        .parse::<u64>()
        .map_err(|_| GuardError::Crypto(format!("Invalid semver '{}'", v)))?;
    let pat = parts[2]
        .parse::<u64>()
        .map_err(|_| GuardError::Crypto(format!("Invalid semver '{}'", v)))?;
    Ok((maj, min, pat))
}

/// Verifies an Ed25519 signed update manifest using the canonical Aura domain separator
/// (`"AuraStore manifest v1\x00"`), platform/arch match, and anti-downgrade version check.
pub fn verify_update_manifest_ed25519(
    manifest_payload: &[u8],
    signature_base64: &str,
    trusted_pubkey_base64: &str,
    current_version: &str,
) -> Result<SignedUpdateManifest, GuardError> {
    let pub_bytes = BASE64_STD
        .decode(trusted_pubkey_base64.trim())
        .map_err(|e| GuardError::Crypto(format!("Invalid release public key base64: {}", e)))?;
    let sig_bytes = BASE64_STD
        .decode(signature_base64.trim())
        .map_err(|e| GuardError::Crypto(format!("Invalid manifest signature base64: {}", e)))?;

    let mut signed_msg = Vec::with_capacity(AURA_MANIFEST_CONTEXT.len() + manifest_payload.len());
    signed_msg.extend_from_slice(AURA_MANIFEST_CONTEXT);
    signed_msg.extend_from_slice(manifest_payload);

    let key = signature::UnparsedPublicKey::new(&signature::ED25519, &pub_bytes);
    key.verify(&signed_msg, &sig_bytes)
        .map_err(|_| GuardError::InvalidProofOfPossession)?;

    let manifest: SignedUpdateManifest = serde_json::from_slice(manifest_payload)
        .map_err(|e| GuardError::Crypto(format!("Invalid manifest JSON: {}", e)))?;

    if manifest.platform != std::env::consts::OS || manifest.arch != std::env::consts::ARCH {
        return Err(GuardError::Crypto(format!(
            "Update manifest target {}/{} does not match host {}/{}",
            manifest.platform,
            manifest.arch,
            std::env::consts::OS,
            std::env::consts::ARCH
        )));
    }

    let next_ver = parse_semver_tuple(&manifest.version)?;
    let curr_ver = parse_semver_tuple(current_version)?;
    if next_ver < curr_ver {
        return Err(GuardError::Crypto(format!(
            "Silent version downgrade rejected ({} < {})",
            manifest.version, current_version
        )));
    }

    Ok(manifest)
}

pub fn verify_artifact_sha256(
    path: &Path,
    expected_sha256_hex: &str,
) -> Result<String, GuardError> {
    use std::io::Read;
    let mut file = fs::File::open(path)
        .map_err(|e| GuardError::Crypto(format!("Failed to open artifact: {}", e)))?;
    let mut ctx = digest::Context::new(&digest::SHA256);
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file
            .read(&mut buf)
            .map_err(|e| GuardError::Crypto(format!("Failed reading artifact: {}", e)))?;
        if n == 0 {
            break;
        }
        ctx.update(&buf[..n]);
    }
    let actual = hex::encode(ctx.finish().as_ref());
    if actual != expected_sha256_hex.trim().to_ascii_lowercase() {
        return Err(GuardError::Crypto(format!(
            "Artifact SHA-256 mismatch: expected {}, got {}",
            expected_sha256_hex, actual
        )));
    }
    Ok(actual)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_persistent_server_identity_and_real_device_cert_renewal() {
        let db = Database::memory().expect("db");
        let vault = LocalSecretVault::ephemeral_for_tests();

        let id1 = PersistentServerIdentity::load_or_create(&db, &vault, "AuraHome", &[])
            .expect("create identity");
        assert_eq!(id1.spki_pin.len(), 44);
        assert!(id1.spki_pin.ends_with('='));

        // Reloading from DB preserves exact server TLS SPKI pin across restarts!
        let id2 = PersistentServerIdentity::load_or_create(&db, &vault, "AuraHome", &[])
            .expect("reload identity");
        assert_eq!(id1.spki_pin, id2.spki_pin);
        assert_eq!(id1.tls_cert_der, id2.tls_cert_der);

        // Register a trusted device with a real P-256 keypair and issue a valid X.509 client cert
        let dev_keys = generate_p256_keypair().expect("p256");
        let dev_pin = spki_pin_base64(&dev_keys.public_key_spki_der);
        let (code, _) = db.issue_pairing_code(None, "p_admin", 300).expect("code");
        let (_, dev) = db
            .claim_pairing_code_atomic(
                &code,
                Some("aurabox-tv-1"),
                "Living Room TV",
                "ANDROID_TV",
                "TV",
                "192.168.1.50",
                Some(&dev_keys.public_key_spki_der),
                Some(&dev_pin),
                "[\"video\",\"remote\"]",
                "ip:192.168.1.50",
            )
            .expect("claim");

        let challenge = b"renew-challenge-nonce-1234";
        let sig = sign_p256_asn1(&dev_keys.private_key_pkcs8_der, challenge).expect("sign");

        let cert_der = id1
            .issue_or_renew_device_certificate(
                &db,
                &dev.id,
                Some(&dev_keys.public_key_spki_der),
                Some(challenge),
                Some(&sig),
            )
            .expect("issue real x509 client cert");

        assert!(cert_der.len() > 200);
        verify_client_certificate_der(&cert_der, &id1.ca_cert_der).expect("webpki verify passes");
        assert_eq!(
            extract_cert_spki_der(&cert_der).expect("spki"),
            dev_keys.public_key_spki_der
        );

        // Revoked device MUST be rejected on renewal
        db.revoke_paired_device(&dev.id).expect("revoke");
        let blocked = id1.issue_or_renew_device_certificate(&db, &dev.id, None, None, None);
        assert!(matches!(blocked, Err(GuardError::UnauthorizedDevice)));
    }

    #[test]
    fn test_p256_ecdh_qr_digest_and_epoch_transport() {
        let alice = generate_p256_keypair().expect("alice");
        let (eph_spki, shared) = p256_ecdh_ephemeral(&alice.public_key_spki_der).expect("ecdh");
        assert!(!eph_spki.is_empty());
        assert_ne!(shared, [0u8; 32]);

        let pin = [0x11u8; 32];
        let offer = [0x22u8; 32];
        let exporter = [0x33u8; 32];
        let signed_msg =
            build_qr_pairing_p256_signed_input(&pin, &offer, &alice.public_key_spki_der, &exporter);
        let sig = sign_p256_asn1(&alice.private_key_pkcs8_der, &signed_msg).expect("sign qr");
        verify_spki_signature(&alice.public_key_spki_der, &signed_msg, &sig).expect("verify qr");

        let mut server_sess = EpochRecordSession::new(shared, true, 1).expect("server epoch");
        let mut client_sess = EpochRecordSession::new(shared, false, 1).expect("client epoch");
        let pkt = server_sess.seal(b"hello aurabox", b"hdr").expect("seal");
        let opened = client_sess.open(&pkt, b"hdr").expect("open");
        assert_eq!(opened, b"hello aurabox");

        // Replay of the same packet fails
        assert!(client_sess.open(&pkt, b"hdr").is_err());

        // Epoch mismatch fails until both rotate
        server_sess.rotate(2).expect("rotate s");
        let pkt2 = server_sess.seal(b"epoch2", b"hdr").expect("seal2");
        assert!(client_sess.open(&pkt2, b"hdr").is_err());
        client_sess.rotate(2).expect("rotate c");
        assert_eq!(client_sess.open(&pkt2, b"hdr").expect("open2"), b"epoch2");
    }

    #[test]
    fn test_honest_jarvis_status_and_no_false_session_alarm() {
        let db = Database::memory().expect("db");
        let user = db.create_user("admin", "StrongPassword123!").expect("user");
        for _ in 0..8 {
            db.create_session(user.id, 3600).expect("sess");
        }
        let status = collect_guard_status(&db, None, None, 8443, true);
        // 8 active sessions must NOT trigger a false-positive attack vulnerability
        assert!(!status
            .vulnerabilities
            .iter()
            .any(|v| v.id == "vuln-high-sessions"));
        // Jarvis is disabled by default -> honest status
        assert_eq!(status.jarvis_state, "Disabled");
    }

    #[test]
    fn test_signed_update_manifest_ed25519_and_downgrade_protection() {
        let rng = SystemRandom::new();
        let pkcs8 = signature::Ed25519KeyPair::generate_pkcs8(&rng).expect("ed25519");
        let kp = signature::Ed25519KeyPair::from_pkcs8(pkcs8.as_ref()).expect("kp");
        let pub_b64 = BASE64_STD.encode(kp.public_key().as_ref());

        let artifact_bytes = b"aura-server-release-binary-bytes";
        let sha_hex = hex::encode(digest::digest(&digest::SHA256, artifact_bytes).as_ref());

        let manifest = SignedUpdateManifest {
            version: "0.2.0".to_string(),
            channel: "rc2".to_string(),
            platform: std::env::consts::OS.to_string(),
            arch: std::env::consts::ARCH.to_string(),
            artifact_sha256: sha_hex.clone(),
            release_notes: "RC2 security update".to_string(),
        };
        let payload_bytes = serde_json::to_vec(&manifest).expect("json");
        let mut msg = AURA_MANIFEST_CONTEXT.to_vec();
        msg.extend_from_slice(&payload_bytes);
        let sig_b64 = BASE64_STD.encode(kp.sign(&msg).as_ref());

        let verified = verify_update_manifest_ed25519(&payload_bytes, &sig_b64, &pub_b64, "0.1.0")
            .expect("valid manifest");
        assert_eq!(verified.version, "0.2.0");

        // Tampered payload must fail
        let mut tampered = payload_bytes.clone();
        tampered[0] ^= 0x01;
        assert!(verify_update_manifest_ed25519(&tampered, &sig_b64, &pub_b64, "0.1.0").is_err());

        // Downgrade must fail
        assert!(
            verify_update_manifest_ed25519(&payload_bytes, &sig_b64, &pub_b64, "0.3.0").is_err()
        );

        // Artifact SHA-256 verification
        let f = tempfile::NamedTempFile::new().expect("tmp");
        std::fs::write(f.path(), artifact_bytes).expect("write");
        assert!(verify_artifact_sha256(f.path(), &sha_hex).is_ok());
        assert!(verify_artifact_sha256(f.path(), "0000").is_err());
    }
}
