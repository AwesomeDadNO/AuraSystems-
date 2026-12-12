import Foundation

@main
struct SmokeTest {
    static func main() {
        let ver = AuraSdk.protocolVersion()
        assert(ver == 1, "Expected SDK protocol version 1, got \(ver)")

        let idJson = AuraSdk.generateDeviceIdentityJson()
        let data = idJson.data(using: .utf8)!
        let parsed = try! JSONSerialization.jsonObject(with: data) as! [String: Any]
        let spki = parsed["public_key_spki_base64"] as! String
        let pin = parsed["spki_pin"] as! String
        let recomputedPin = AuraSdk.computeSpkiPin(spkiBase64: spki)
        assert(pin == recomputedPin && pin.count == 44, "SPKI pin mismatch")

        let claimJson = AuraSdk.buildClaimRequestJson(
            baseUrl: "https://127.0.0.1:8443",
            code: "482199",
            deviceId: "ios-iphone-1",
            name: "iPhone",
            deviceType: "PHONE",
            publicKeySpkiBase64: spki
        )
        assert(claimJson.contains("/api/v1/link/claim"), "Missing claim URL")
        print("SWIFT_AURA_SDK_FFI_OK version=\(ver) spki_pin=\(pin)")
    }
}
