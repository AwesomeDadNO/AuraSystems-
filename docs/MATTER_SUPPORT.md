# Matter Support in AuraServer (Independent Direct Matter + Optional Home Assistant)

AuraServer supports **two independent SmartHub integrations**, so Home Assistant is strictly optional:

| Capability | Direct Matter Controller | Matter via Home Assistant (Optional) |
|------------|--------------------------|--------------------------------------|
| **Requires Home Assistant** | **No** | Yes |
| **Controller Architecture** | Supervised local `matter.js` (`@project-chip/matter.js 0.18.1`, Apache-2.0) on `127.0.0.1` with 256-bit per-run Bearer token & `0700` `<data_dir>/matter-fabric` | Home Assistant REST + WebSocket |
| **QR & Manual Setup Codes** | Supported (`MT:...` QR payloads and 11/21-digit manual codes) | Handled in Home Assistant |
| **Local Discovery & Thread Border Router Discovery** | `_matter._tcp`, `_matterc._udp`, and `_meshcop._udp` mDNS/DNS-SD discovery | Handled in Home Assistant |
| **Multi-Admin** | Supported (`openEnhancedCommissioningWindow` returning temporary manual/QR codes) | Handled in Home Assistant |
| **Node Removal & Reconnect** | Supported (`DELETE /api/v1/smarthub/matter/nodes/:node_id`, automatic CASE reconnect) | Handled in Home Assistant |
| **Physical Hardware Requirements** | **Wi-Fi / Ethernet Matter devices:** Same LAN/mDNS subnet as AuraServer. **Thread Matter devices:** Requires an active Thread Border Router (`_meshcop._udp`, e.g., Google TV Streamer, Apple HomePod/TV, or OTBR) on the LAN. | Home Assistant + Thread Border Router if using Thread |

## Verification Honesty

- **Automated & Live Virtual Device Verification:** Tested against a real `matter.js` `ServerNode` virtual Matter dimmable light (`matter/test/virtual-matter-device.mjs`) over real PASE/CASE commissioning, attribute subscription, brightness/on/off control, Multi-Admin window generation, and node removal.
- **Physical Matter Hardware Verification:** Pending physical Matter bulb/plug/lock commissioning on the target household LAN.
