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

#ifdef __cplusplus
}
#endif

#endif
