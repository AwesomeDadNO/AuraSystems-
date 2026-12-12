# projectmem - AuraSystems 

_Last updated: 2026-12-11_

## Project purpose
Replace this placeholder with a concise description of what this project does, who it serves, and the main technologies or runtime assumptions.

## Recent issues
- [DONE] #legacy_ba09 Legacy issue: AuraSecurity step 1: close the admin hole, guard logins and pairing; AuraSync on Windows; Windows builds (fixed)
- [DONE] #legacy_649c Legacy issue: AuraConnect: TV remote, photo backup, main profile; fix AuraCore crash at start (fixed)
- [DONE] #legacy_2054 Legacy issue: AuraBox: smart home as the official AuraHome plugin; media keys, My services, AuraCore link fixes (fixed)

## Decisions
- Refactor: refactor(auraamp): P5 legacy pairing and unpair endpoint cleanup [AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopAuraCoreRepository.kt]

## Notes
- New feature: feat(aura): windows acl/diff fixes, auto auraguard/tailscale, and release workflow [AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt]
- New feature: feat(auraserver): non-interactive Homebrew flags, Tailscale CLI up helper, and mixed media classification [AuraServer/crates/aura-connect/src/discovery.rs]
- New feature: feat(auraserver): implement Plex/Jellyfin poster grid and category navigation for AuraMedia [AuraServer/crates/aura-web/src/static/index.html]
- New feature: feat(auraamp,docs): complete P1.1 native Android SDK packaging and add root Token Efficiency Policy [AuraAmp/gradle/aura-sdk-android.gradle.kts]
- New feature: feat(auraamp,docs): record P1.1 physical verification, bump Mobile versionCode to 10324, and add native SDK startup diag [AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt]
- New feature: feat(auraamp,aura-sdk): complete P2.1 secure connection foundation, encrypted vaults, PoP cert renewal, and revocation h [AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraCoreService.kt]
- New feature: feat(auraamp): complete P2.2 discovery/reconnection and P2.3 remote playback & queue control [AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraPlayService.kt]
- New feature: feat(auraamp): complete P3 AuraSync V1 integration and safe data migration [AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraCoreService.kt]
- New feature: feat(auraamp): complete P4 AuraServer optional music source integration [AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraCoreService.kt]
- New feature: feat(auraamp): Phase 7 completion - remove photo backup, add Buy Me a Coffee and localization [AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/ui/components/BuyMeACoffeeCardDesktop.kt]

## Key files
- `AuraCompanion/AuraCore/internal/web/server.go`
- `AuraCompanion/AuraCore/internal/web/ui/app.js`
- `AuraCompanion/AuraCore/internal/web/ui/i18n.js`
- `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopAuraCoreRepository.kt`
- `CHANGELOG.md`
- `AuraCompanion/AuraCore/internal/config/config.go`
- `AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraCoreService.kt`
- `STATUS.md`
- `AuraCompanion/AuraCore/internal/web/ui/app.css`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AmcManager.kt`
- `AuraBox/shared/src/commonMain/kotlin/no/aura/box/jvm/JvmExtensions.kt`
- `AuraCompanion/AuraCore/cmd/auracore/main.go`
- `AuraCompanion/AuraCore/internal/web/core.go`
- `AuraCompanion/AuraCore/RESTRUCTURE-PLAN.md`
- `AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/ui/AuraAmpApp.kt`
- `AuraServer/CHANGELOG.md`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/AuraConnectManager.kt`
- `AuraCompanion/AuraCore/internal/web/backup.go`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/player/AudioPlayerManager.kt`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/ui/screens/MainScreen.kt`

## Open questions
- None logged yet.
