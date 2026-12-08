import Foundation

public enum AuraSdk {
    public static func protocolVersion() -> UInt32 {
        aura_sdk_version()
    }

    public static func generateDeviceIdentityJson() -> String {
        guard let ptr = aura_sdk_generate_device_identity_json() else { return "{}" }
        defer { aura_sdk_free_string(ptr) }
        return String(cString: ptr)
    }

    public static func computeSpkiPin(spkiBase64: String) -> String {
        return spkiBase64.withCString { cStr in
            guard let ptr = aura_sdk_compute_spki_pin(cStr) else { return "" }
            defer { aura_sdk_free_string(ptr) }
            return String(cString: ptr)
        }
    }

    public static func buildClaimRequestJson(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String,
        publicKeySpkiBase64: String
    ) -> String {
        return baseUrl.withCString { u in
            code.withCString { c in
                deviceId.withCString { d in
                    name.withCString { n in
                        deviceType.withCString { t in
                            publicKeySpkiBase64.withCString { p in
                                guard let ptr = aura_sdk_build_claim_request_json(u, c, d, n, t, p) else { return "{}" }
                                defer { aura_sdk_free_string(ptr) }
                                return String(cString: ptr)
                            }
                        }
                    }
                }
            }
        }
    }
}
