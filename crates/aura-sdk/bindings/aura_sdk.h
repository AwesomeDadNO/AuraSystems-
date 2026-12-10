#ifndef AURA_SDK_H
#define AURA_SDK_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

uint32_t aura_sdk_version(void);
char *aura_sdk_generate_device_identity_json(void);
char *aura_sdk_compute_spki_pin(const char *spki_base64);
char *aura_sdk_build_claim_request_json(
    const char *base_url,
    const char *code,
    const char *device_id,
    const char *name,
    const char *device_type,
    const char *public_key_spki_base64
);
char *aura_sdk_parse_sse_frame_json(const char *raw_block);
void aura_sdk_free_string(char *ptr);

int32_t aura_sdk_verify_spki_pin(const char *expected_pin, const char *spki_base64);
char *aura_sdk_sign_p256_base64(const char *pkcs8_base64, const char *message_base64);
int32_t aura_sdk_verify_p256_signature(
    const char *spki_base64,
    const char *message_base64,
    const char *sig_base64
);
char *aura_sdk_build_cert_renew_request_json(
    const char *base_url,
    const char *token,
    const char *pkcs8_base64,
    const char *spki_base64,
    const char *challenge_base64
);
char *aura_sdk_validate_epoch_json(
    uint64_t last_epoch,
    uint64_t presented_epoch,
    int64_t not_after_unix,
    int64_t now_unix,
    int32_t revoked
);
char *aura_sdk_build_hello_request_json(const char *base_url, const char *token);
char *aura_sdk_build_link_me_request_json(const char *base_url, const char *token);
char *aura_sdk_build_remote_devices_request_json(const char *base_url, const char *token);
char *aura_sdk_build_remote_state_request_json(
    const char *base_url,
    const char *token,
    const char *state_json
);
char *aura_sdk_build_remote_command_request_json(
    const char *base_url,
    const char *token,
    const char *target_device_id,
    const char *action,
    const char *payload_json,
    const char *command_id,
    int64_t expected_queue_revision
);
char *aura_sdk_build_remote_stream_request_json(
    const char *base_url,
    const char *token,
    const char *last_event_id
);
uint64_t aura_sdk_next_reconnect_delay_ms(uint32_t attempt, uint64_t base_ms, uint64_t max_ms);
char *aura_sdk_prioritize_endpoints_json(const char *endpoints_json);

#ifdef __cplusplus
}
#endif

#endif
