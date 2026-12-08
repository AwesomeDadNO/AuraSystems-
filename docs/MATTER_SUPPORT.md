# Matter Support in AuraServer V1 (RC2)

AuraServer RC2 clearly distinguishes between Matter integration via Home Assistant and direct Matter controller/commissioning:

| Capability | V1 RC2 Status | Details |
|------------|---------------|---------|
| **Matter via Home Assistant** | **Supported** | When Home Assistant runs the `matter` integration, AuraSmartHub automatically detects Matter-backed entities (`protocol_source = "matter_via_ha"`), exposes them in `/api/v1/smarthub/devices`, controls them through HA services, and syncs live WebSocket state changes. |
| **Direct Matter Controller** | **Not implemented in V1** | AuraServer does not embed a standalone CHIP/Matter IPv6/CASE controller in RC2. |
| **Thread Border Router Commissioning** | **Delegated to Home Assistant** | Pairing/commissioning new Matter-over-Thread or Matter-over-Wi-Fi devices is performed in Home Assistant / Apple Home / Google Home, after which entities appear automatically in AuraSmartHub. |
