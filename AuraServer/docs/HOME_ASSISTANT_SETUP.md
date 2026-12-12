# Home Assistant Setup for AuraSmartHub

## Prerequisites

- A local Home Assistant instance reachable over LAN or Tailscale (e.g., `http://homeassistant.local:8123` or `http://192.168.1.50:8123`).

## Creating a Long-Lived Access Token

1. Sign in to Home Assistant as an administrator.
2. Open your **Profile** (bottom-left user icon) -> **Security** tab.
3. Under **Long-lived access tokens**, click **Create token**, name it `AuraServer SmartHub`, and copy the token.

## Connecting in AuraServer

1. Open AuraServer Web UI -> **SmartHub** (or during Step 6 of Onboarding).
2. Enter your Home Assistant URL and paste the Long-Lived Access Token.
3. Click **Save SmartHub** -> **Test** -> **Sync Now**.
4. AuraServer encrypts the token in `LocalSecretVault`, syncs your entities/rooms, and starts the live WebSocket `state_changed` listener.
