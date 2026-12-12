# AuraReleases

Sist oppdatert 10. desember 2026.

Her ligger ferdige, lokale installasjonsfiler per app. Byggnumrene under viser de nyeste pakkene som er funnet for hver plattform. Installert status viser hva som ble bekreftet ved siste installasjon i denne arbeidsøkten.

## AuraBox Smart Playback Preview

Bygg 106 er pakket og kontrollert lokalt. Installasjon og testing på fysiske enheter gjenstår.

| Plattform | Pakke | Signering |
| --- | --- | --- |
| Android TV / Google TV | [AuraOS TV bygg 110](AuraBox/Smart-Playback-TV-Preview/AuraOS-TV-build110.apk) | Signert preview. Bygg 110 er installert på Google TV Streamer. |
| Android mobil | [AuraBox-Mobile.apk](AuraBox/Smart-Playback-TV-Preview/AuraBox-Mobile.apk) | Samme sertifikat som mobil Preview bygg 105 |
| macOS Apple silicon | [AuraBox macOS ARM64 bygg 110](AuraBox/Smart-Playback-TV-Preview/AuraBox-macOS-ARM64-build110.dmg) | Lokal ad hoc-signering. |

[Kontrollsummer](AuraBox/Smart-Playback-TV-Preview/SHA256SUMS.txt) og [testrapport](AuraBox/Smart-Playback-TV-Preview/TEST_REPORT.md).

| App | Plattform og kanal | Siste pakke | Installert status |
| --- | --- | --- | --- |
| AuraAmp | Android release (P7 Recovery) | [1.3.9-alpha · bygg 10327](AuraAmp/P7-Recovery-Delivery/AuraAmp-v1.3.9-alpha-build10327.apk) | Bygget og signert release-APK. Klar for fysisk testing på Samsung Galaxy S26 Ultra. |
| AuraAmp | Mac, macOS ARM64 (P7 Recovery) | [Desktop 1.0.11](AuraAmp/P7-Recovery-Delivery/AuraAmp-1.0.11.dmg) | ARM64 DMG bygget med oppdatert UI, ingen demodata, 1:1 oppdagelseshylle og rettet sporvalg. |
| AuraAmp | Google TV / Android TV (P7 Recovery) | [1.0.4 · bygg 5](AuraAmp/P7-Recovery-Delivery/AuraAmp-TV-v1.0.4-build5.apk) | Installert og verifisert på Google TV Streamer over ADB (`192.168.10.239:5555`). |
| AuraBox | Mac, Apple silicon | [1.1.0 · bygg 104](AuraBox/build104/AuraBox-1.1.0-build104-mac-arm64.dmg) | ARM64-DMG verifisert. Eksisterende Tailscale-noder holdes tilkoblet når nye OAuth-nøkler ikke kan utstedes. |
| AuraBox | Google TV / Android TV Preview | [Bygg 85](AuraBox/AuraOS-TV-preview-build85.apk) | Bekreftet på Google TV Streamer (Popup-tastestyring + medietaster under film) |
| AuraBox | Android Tablet release | [Release build](AuraBox/AuraBox_v1.2.5_AndroidTablet_release.apk) | Verifisert release-bygg med LocalIdentity, UDP Broadcast, ScopeRegistry (CRDT/HLC) og LAN-first fallback. |
| AuraAmp | Android release | [1.3.0 release](AuraAmp/AuraAmp_v1.3.0_Android_release.apk) | Verifisert release-bygg med LocalIdentity, UDP Broadcast, ScopeRegistry (CRDT/HLC) og LAN-first fallback. |
| AuraBox | Windows | [1.1.0 · bygg 71](AuraBox/AuraBox-Setup-1.1.0-build71.exe) | Eldre arkivpakke |
| AuraBox | Linux, CachyOS / Arch, x86-64 | [1.1.0 · bygg 69](AuraBox/aurabox-1.1.0-69-x86_64.pkg.tar.xz) | Eldre arkivpakke |
| AuraAmp | Mac, macOS ARM64 (P6) | [Desktop 1.0.9 · P6](AuraAmp/AuraAmp-Desktop-1.0.9-macOS-ARM64-p6.dmg) | Verifisert ARM64 DMG med bundlet `libaura_sdk.dylib`, `libvlc`, `libauraamp-media-keys.dylib`, `auraguard-client`/`keychain`, `auraamp-tailscale` og alle 8 animated MP4 wallpapers; oppstart med isolert dataDir verifisert (`AuraSdkBridge: isNativeLoaded=true protocolVersion=1`). Samlet også i `AuraAmp/Overnight-Delivery/`. |
| AuraAmp | Windows x64 | [1.0.0 release ZIP](AuraAmp/AuraAmp-windows-x64-release-v1.0.0.zip) | Ferdig pakket (Uber-JAR + `Run-AuraAmp.bat`) |
| AuraAmp | Google TV / Android TV (P6) | [1.0.2 · bygg 3 (P6)](AuraAmp/AuraAmp-AndroidTV-1.0.2-build3-p6.apk) | Signert (`CN=Android Debug`) med bundlet `libaura_sdk.so` + `libjnidispatch.so` (`arm64-v8a`, `armeabi-v7a`) og `zipalign -c -P 16 -v 4` verifisert; fysisk TV-kjøring avventer enhet. Samlet også i `AuraAmp/Overnight-Delivery/`. |
| AuraAmp | Android (P6) | [1.3.7-alpha · bygg 10325 (P6)](AuraAmp/AuraAmp-Android-1.3.7-build10325-p6.apk) | Signert med `CN=AURA AMP` (`4c753e5b...`), bundlet `libaura_sdk.so` + `libjnidispatch.so` (`arm64-v8a`, `armeabi-v7a`) og `zipalign -c -P 16 -v 4` verifisert; venter på fysisk oppgradering fra bygg `10324`. Samlet også i `AuraAmp/Overnight-Delivery/`. |
| AuraCore | Mac, Apple silicon | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-macOS-AppleSilicon.dmg) | Ferdig pakket 4. desember (også som PKG og ZIP, ny AuraConnect + Matter) |
| AuraCore | Windows x64 | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-Windows-x64.zip) | Ferdig pakket 4. desember (`AuraCore.exe` + Matter `node.exe`) |
| AuraCore | Windows ARM64 | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-Windows-ARM64.zip) | Ferdig pakket 4. desember (`AuraCore.exe`) |
| AuraRemote | Android, fjernkontroll | [1.0.4 Sonos release](AuraRemote/AuraRemote-android-release-v1.0.4-sonos.apk) | Installert på Galaxy S26 Ultra via ADB 6. desember (AuraCore snapshot sonos:* enhetsvisning + AuraGuard signatur) |
| AuraConnect | Android, fjernkontroll (eldre) | [0.1.0](AuraConnect/AuraConnect-0.1.0-Android.apk) | Erstattet av AuraRemote 1.0.0 |

På Galaxy-en har AuraBox Preview og AuraAmp ulike signaturer, så den lokale AuraAmp-widgeten kan foreløpig ikke lese data mellom appene.

## Nye bygg

Lagre hver ferdige pakke under den aktuelle appen i denne mappen. Behold plattform, kanal og versjon eller byggnummer i filnavnet. Hvis samme versjon bygges på nytt, bruk et nytt byggnummer eller en dato i navnet, slik at tidligere pakker kan finnes igjen. Oppdater tabellen etter verifisering av pakken og eventuell installasjon. Preview- og alpha-pakker er lokale testbygg.
