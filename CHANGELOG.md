# Changelog

All notable changes to **Aura Systems** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

For service-specific release notes, see also [AuraServer/CHANGELOG.md](AuraServer/CHANGELOG.md).

## [Unreleased]

### Added

- **Phase 7 Recovery & Physical Acceptance Delivery (`AuraAmp Desktop`, `androidTv`, `android`):**
  - **Version Bumps**: Mobile `1.3.9-alpha` (`versionCode 10327`), Desktop `1.0.11`, Android TV `1.0.4` (`versionCode 5`).
  - **Exterminated Demo Content (AMP-BUG-016)**: Cleared all hardcoded The Weeknd and demo sample tracks from `AuraDesktopState` (`AuraModels.kt`), `PlaylistService.kt`, and `DesktopPlaylistStore.kt`. `newRelease` and catalog placeholders now strictly display genuine empty states or real provider tracks.
  - **Track Selection vs Playing Identity (AMP-BUG-015)**: Separated track selection highlighting (`activeTrackOverride`) from active audio engine playback indicator in `AuraAmpApp.kt` and `AuraScaffold.kt`. Orange accent and equalizer bars now strictly key on `engineTrack?.id` and playback state.
  - **Real Moods & Square Discover Shelves (AMP-FEATURE-031 / 040 / 041)**: Replaced duplicate genres with 10 real mood categories (☀️ Happy, 🌊 Chill, 🎧 Focus, ⚡ Energetic, 🌧️ Sad, ❤️ Romantic, ☁️ Relaxed, 🌙 Sleep, 🎯 Motivated, ✨ Party) in `CatalogService.kt` and Mobile `SearchScreen.kt`. Replaced vertical list shelves in `BrowseScreen.kt` with 142dp 1:1 square artwork horizontal scrolling rows.
  - **Direct Library Import (AMP-FEATURE-030)**: Added `+ Add Music` (`Add Files`, `Add Folder`) dropdown directly beside `Play All` in the AuraMusic Library header on Desktop (`PlaylistsScreen.kt`), and `+ Add files` document picker in the AuraCore/Local header on Mobile (`LibraryScreen.kt`).
  - **Local Audio Duration Parsing (AMP-BUG-017)**: Implemented Xing/CBR bitrate frame estimation for MP3 and RIFF/WAVE header chunk parsing in `AudioMetadataReader.kt`. Added safe fallback displaying `"--:--"` instead of `0:00`.
  - **AuraSync Feedback Loop Prevention (AMP-BUG-006)**: Deduplicated sync pocket playlists in `AuraSyncManager.kt` and enforced `LinkedHashMap` keyed merge in `PlaylistManager.kt` to prevent duplicate playlist generation on Mobile.
  - **Mobile Sonos Streaming Resilience (AMP-BUG-009)**: Resolved full cloud stream URLs asynchronously on IO dispatchers prior to invoking `AndroidSonosBridge.playOnSpeaker()`.
  - **Runtime & Delivery Verification**: Built, packaged, and verified Mobile APK (`AuraAmp-v1.3.9-alpha-build10327.apk`), Desktop DMG (`AuraAmp-1.0.11.dmg`), and Android TV APK (`AuraAmp-TV-v1.0.4-build5.apk`). Installed and verified TV APK on Google TV Streamer over ADB.

- **Phase 7 Physical Acceptance Fixes & Product Refinement (`AuraAmp Desktop`, `androidTv`, `android`):**
  - **DoD Policy**: Formally persisted the Definition of Done Mandatory Product Acceptance Policy into `AGENTS.md`.
  - **Version Bumps**: Mobile `1.3.8-alpha` (`versionCode 10326`), Desktop `1.0.10`, Android TV `1.0.3` (`versionCode 4`).
  - **Desktop Local Music Import**: Added `Add Files` and `Add Folder` via `LocalAudioLoader.pickLocalAudioFolder` with directory scanning to `ServerDeviceScreen.kt` and `AuraAmpApp.kt`.
  - **Browse Music Sections**: Added all four editorial discovery sections ("Play how you feel" with circular mood art, "Albums of the week", "This week's freshest", "Today's hits") in `BrowseScreen.kt` across Desktop and Android TV.
  - **Real Discovery Content**: Removed hardcoded fallback song/album/release lists from Mobile `HomeScreen.kt` and wired real Deezer chart and release APIs.
  - **Mobile Gestures & Navigation**: Added safe edge drag gestures (`detectHorizontalDragGestures`) in `MainScreen.kt` for swipe right to back without system gesture conflicts.
  - **Sonos LAN Routing & Volume (AMP-BUG-007/008/FEATURE-029)**: Implemented exclusive Sonos UPnP/SOAP audio routing, volume synchronization (`setSonosVolume`), and seek support (`seekSonos`) on Desktop (`SonosLanBridge.kt`, `DesktopAuraPlayGateway.kt`, `AuraAmpApp.kt`).
  - **Mobile Sonos Crash Protection (AMP-BUG-009)**: Secured stream URL resolution and HTTP server lifecycle in `AndroidSonosBridge.kt` and `AuraConnectRemoteSheet.kt`.
  - **Followed Artists Grid Fix (AMP-BUG-011)**: Fixed duplicate key collisions in `FollowedArtistsScreen.kt` `LazyVerticalGrid`.

### Changed

- **P6 Full Verification & Overnight Delivery Packaging (`AuraAmp`, `AuraServer`):**
  - Bumped release artifact versions: Mobile `1.3.7-alpha` (`versionCode 10325`), Android TV `1.0.2` (`versionCode 3`), and macOS Desktop `1.0.9`.
  - Executed complete quality gates with `--locked`: Rust workspace (`cargo fmt --all -- --check`, `cargo check`, `cargo clippy -D warnings`, `cargo test` 43/43 pass, release build), Mobile (`:app:testDebugUnitTest` 26/26 pass, `:app:assembleRelease`), and Desktop/TV (`:desktop:test` 48 ran: 47 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`, `:desktop:snapshot` 23 PNGs unchanged, `:desktop:vlcSmoke`, `:androidTv:assembleRelease`, `:desktop:packageDmg`).
  - Verified APK signing certificates (`4c753e5b...` Mobile / `Android Debug` TV), 16 KB ZIP alignment (`zipalign -c -P 16 -v 4`), bundled `libaura_sdk.so` + `libjnidispatch.so` (`arm64-v8a`, `armeabi-v7a`), and mounted macOS ARM64 DMG startup (`AuraSdkBridge: isNativeLoaded=true protocolVersion=1`) with all 8 animated 4K MP4 wallpapers, `libaura_sdk.dylib`, and `libvlc` bundled. Staged deliverables in `AuraReleases/AuraAmp/Overnight-Delivery/`.

- **P5 Legacy Cleanup (`AuraAmp Desktop`, `androidTv`, `android`):**
  - Removed obsolete unversioned `/api/link/claim` fallback and migrated unpair `DELETE` requests from legacy `/api/link/me` to authoritative `/api/v1/link/me` across `DesktopAuraCoreRepository.kt` and `AmcManager.kt`.
  - Preserved `AuraPlayCastService`, `AndroidVaultSecureStorage` migration shim, P3 pre-migration backup/rollback recovery paths, playback engines, Android Auto, Eclipse/Deezer, and local music unchanged.
  - Verified with `:desktop:test` (48 ran: 47 passed, 1 pre-existing skip), `:desktop:snapshot` (23 PNGs), `:androidTv:assembleDebug`, `:app:testDebugUnitTest` (26/26 pass), and `:app:assembleDebug`.

### Added

- **P4 AuraServer Optional Music Source Integration (`AuraAmp Desktop`, `androidTv`, `android`):**
  - Aligned Desktop, Android TV, and Mobile music source parsing with authoritative `AuraServer` (`crates/aura-web/src/media.rs`) wire responses (`tracks`/`items`, `albums`/`items`, `total`, `/api/media/overview` summary & genres fallback, and `MediaItemRecord` fields `file_name`, `album_artist`, `artwork_id`, `codec`, `bitrate_kbps`, `sample_rate_hz`, `duration_ms`).
  - Added paginated browsing (`fetchTracksPage`), artist/genre extraction (`artists`, `genres`, `fetchArtists`, `fetchGenres`), deterministic album ID synthesis, pinned-HTTPS artwork proxying (`AuraCoreTls.playerUrl` cover+stream routes on Mobile; `AuraStreamProxy` on Desktop), `HEAD` + `GET` error-stream forwarding, and HTTP `Range` `206` seeking with `401/403` revocation handling and non-fatal unavailable-server messages preserving local music and Eclipse/Deezer unchanged.
  - Verified with `P4AuraServerMusicSourceTest.kt` (1/1 pass), `P4MobileAuraServerMusicSourceTest.kt` (1/1 pass), `cargo test -p aura-web --test production_readiness_suite --locked` (3/3 pass against isolated real `AuraServer` endpoints), `:desktop:test` (48 ran: 47 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`), `:desktop:snapshot` (23 PNGs), `:androidTv:assembleDebug`, `:app:testDebugUnitTest` (26/26 pass), and `:app:assembleDebug`.

- **P3 AuraSync V1 Integration & Safe Data Migration (`aura-sdk`, `AuraAmp Desktop`, `androidTv`, `android`):**
  - Extended `AuraServer/crates/aura-sdk` (`protocol.rs`, `client.rs`, `ffi.rs`, `aura_sdk.h`, both `AuraSdkBridge.kt`) with deterministic `resolve_sync_conflict` (`SyncConflictWinner`) and pinned-HTTPS AuraSync/Music request builders (`build_sync_snapshot_get_request`, `build_sync_delta_request`, `build_sync_dispatch_request`, `build_profile_state_request`, `build_library_tracks_request`, `build_library_albums_request`, `build_library_stream_request`).
  - Implemented `DesktopAuraSyncEngine.kt` and `AuraSyncStore.kt` as single authoritative sync ledgers with SHA-256 pre-migration backup + rollback (`rollbackFromBackup` / `rollbackWithPrefs`), idempotent non-destructive migration quarantining corrupt items, per-profile cursor/tombstone isolation (`deletedPlaylists`, `unlikedTombstones`, `deletedPlaylistItems`, `unfollowedTombstones`), idempotent `/api/v1/sync` delta reconciliation, and offline mutation queueing.
  - Migrated Mobile Deezer/Eclipse ARL credentials into encrypted `AndroidSecureVault` (`UserPreferences.kt`) and wired `/api/auraconnect/dispatch`, `/api/v1/sync`, `/api/v1/sync/progress`, and `sync_state` + `amp_library` tombstone merges across `DesktopAuraCoreRepository.kt`, `DesktopPlaylistStore.kt`, `AuraAmpApp.kt`, `PlaylistManager.kt`, `FollowManager.kt`, and `AuraSyncManager.kt`.
  - Verified with `P3AuraSyncAndMigrationTest.kt` (4/4 pass), `P3MobileAuraSyncAndMigrationTest.kt` (3/3 pass), `:desktop:test` (47 ran: 46 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`), `:desktop:snapshot` (23 PNGs), `:androidTv:assembleDebug`, `:app:testDebugUnitTest` (25/25 pass), `:app:assembleDebug`, and Rust `aura-sdk`/`aura-sync` tests.

- **P2.2 Discovery, Pairing & Reconnection + P2.3 Remote Playback (`AuraAmp Desktop`, `androidTv`, `android`):**
  - Added authorized per-peer HTTP Range `206` local audio streaming in [DesktopLocalMediaStreamer.kt](AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopLocalMediaStreamer.kt) using 256-bit random tokens, peer host checks, TTL enforcement, and `404`/`416` guards.
  - Added canonical `deviceId` deduplication with LAN-first endpoint prioritization via `AuraSdkBridge.prioritizeEndpoints` and single-flight bounded reconnect recovery (`reconnectLock` + explicit disconnect guards) across `DesktopAuraPlayGateway.kt`, `DesktopAuraCoreRepository.kt`, `AuraConnectManager.kt`, and `AmcManager.kt`.
  - Replaced legacy plaintext Mobile `LocalSecureStorage` with `AndroidVaultSecureStorage` (`AndroidSecureVault` + automatic migration) in `AuraConnectManager.kt`.
  - Implemented `/api/v1/remote/*` session discovery, playback state publishing, authenticated command dispatch, stream observation, and queue `QUEUE_REMOVE` / `QUEUE_MOVE` (`moveInQueue` / `removeFromQueue`) across Desktop and Android receivers (`AuraPlayService.kt`, `AudioPlayerManager.kt`, `AuraPlayReceiver.kt`).
  - Added `P2ConnectAndRemotePlaybackTest.kt` (4/4 pass) and `P2RemotePlaybackAndMediaServerTest.kt` (2/2 pass); verified with `cargo test -p aura-connect`, `:desktop:test` (43 ran: 42 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`), `:desktop:snapshot` (23 PNGs), `:androidTv:assembleDebug`, `:app:testDebugUnitTest` (22/22 passed), and `:app:assembleDebug`.

### Fixed

- **Desktop Ambient Mode / Live Wallpaper Frame-1 Freeze & Lifecycle (`AuraAmp Desktop`):**
  - **What:** Fixed `DesktopLiveWallpaper.kt` by duplicating and clearing the reused vlcj `ByteBuffer` (`buf.duplicate().clear()`) before reading pixels, double-buffering frame bytes (`stagingBytes`/`drawBytes`) with atomic `framePending` EDT coalescing via `SwingUtilities.invokeLater`, calling `SkiaImage.use { ... }`, muting audio (`player.audio().isMute = true`, `:no-audio`), adding `MediaPlayerEventAdapter.finished` fallback loop restart alongside `:input-repeat=65535`, staging `.mp4` extraction atomically via `.tmp`, and offloading `player.controls().stop()` + `player.release()` onto a dedicated daemon executor (`auraamp-wallpaper-vlc`) on dispose. Added real libVLC multi-frame animation verification in `DesktopLiveWallpaperTest.kt`.
  - **Why:** Root cause of static Ambient Mode display: `vlcj`'s `CallbackVideoSurface` reuses a single `ByteBuffer` across frames without rewinding its position; calling `buf.get(frameBytes)` directly drained `buf.remaining()` to `0` after frame 1 so every subsequent frame early-returned permanently.
  - **Affected components:** `AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/DesktopLiveWallpaper.kt`, `AuraAmp/AuraAmp Desktop/desktop/src/test/kotlin/no/aura/amp/desktop/DesktopLiveWallpaperTest.kt`.
  - **Compatibility:** Preserves Screensaver / Ambient Mode layout, gradients, overlay controls, auto-hide, wallpaper preferences, and `VlcAudioEngine` audio playback 100% (Design Lock intact).
  - **Migration requirements:** None.
  - **Verification status:** Verified via `:desktop:test` (`39` ran: `38` passed, `1` pre-existing skip in `AuraGuardLibraryGateTest`, including `DesktopLiveWallpaperTest` confirming all 8 bundled 4K `.mp4` assets, graceful missing-asset handling, `>= 15` rendered frames with `>= 4` unique SHA-256 frame digests across `SUNSET_TRAIN`, `SNOWFALL_FOREST`, and `HYDRANGEAS_RAIN`, `ImageBitmap` EDT delivery, repeated disposal cycles, and concurrent `VlcAudioEngine` WAV playback advancing uninterrupted) and `:desktop:snapshot` (`23` PNGs).

### Added

- **AuraAmp V1 Phase 2.1 — Secure Connection Foundation (`aura-sdk`, `AuraAmp Desktop`, `androidTv`, `android`):**
  - **What:** Extended shared Rust `aura-sdk` (`protocol.rs`, `client.rs`, `ffi.rs`, `bindings/aura_sdk.h`) and Kotlin `AuraSdkBridge` (Desktop/TV + Mobile) with strict HTTPS enforcement (`new_secure`), P-256 ECDSA proof-of-possession signing/verification (`aura_sdk_sign_p256_base64`, `aura_sdk_verify_p256_signature`), SPKI pin matching (`aura_sdk_verify_spki_pin`), `/api/auraguard/certificate/renew` descriptor generation (`aura_sdk_build_cert_renew_request_json`), monotonic epoch/expiry/revocation validation (`aura_sdk_validate_epoch_json`), `/api/v1/link/me` + `/api/auraconnect/hello` + `/api/v1/remote/*` request builders, bounded reconnect backoff, and LAN-first endpoint prioritization (`aura_sdk_prioritize_endpoints_json`). Upgraded Desktop/TV (`DesktopStorage.kt`) and Mobile (`AndroidSecureVault.kt`, `UserPreferences.kt`) credential storage to AES-256-GCM encryption backed by macOS Keychain (`no.aura.amp.vault` with `0600` key fallback on headless/Linux/Windows/TV) and Android Keystore (`AES/GCM/NoPadding`, transparent plaintext migration). Integrated persistent P-256 device identity, `/api/v1/link/claim` PoP enrollment, `openPinned` strict SPKI validation (zero cleartext/unpinned fallback), X.509 DER certificate renewal & epoch checking (`AuraCoreTls.validateClientCertificate`), HTTP `401`/`403` revocation handling (`REVOKED` + credential clearing + re-pair required), and safe trusted-device migration in `DesktopAuraCoreRepository.kt`, `AmcManager.kt`, `MobileOnboardingOverlay.kt`, and `SettingsScreen.kt`.
  - **Why:** Establish verifiable device identity, hardware/platform-backed credential sealing, monotonic certificate epochs, and strict pinned TLS across Mobile, Desktop, and Android TV before P2.2/P2.3 transport and session migration.
  - **Affected components:** `AuraServer/crates/aura-sdk/*`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/sdk/AuraSdkBridge.kt`, `AuraAmp/AuraAmp Desktop/shared/src/commonMain/kotlin/no/aura/amp/desktop/core/AuraCoreService.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopStorage.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/AuraCoreTls.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopAuraCoreRepository.kt`, `AuraAmp/AuraAmp Desktop/desktop/src/test/kotlin/no/aura/amp/desktop/P2SecurityConnectionTest.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/no/aura/sdk/AuraSdkBridge.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/data/AndroidSecureVault.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/data/UserPreferences.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AuraCoreTls.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AmcManager.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/MainActivity.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/ui/components/MobileOnboardingOverlay.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/ui/screens/SettingsScreen.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/test/java/com/aura/amp/repository/P2SecurityConnectionTest.kt`.
  - **Compatibility:** Non-breaking for valid pinned HTTPS pairings (migrated transparently); incompatible legacy cleartext `http://` or unpinned entries safely clear credentials and flag `rePairRequired = true`. Design Lock preserved across all platforms.
  - **Migration requirements:** Automatic on startup/first access (`migrateSavedTrustState` / `migrateAuraCoreTrustState` + `AndroidSecureVault` / `ScopedFileSecureStorage` AES-256-GCM sealing); no database resets or destructive actions.
  - **Verification status:** `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test -p aura-sdk` (`4/4` unit tests + golden fixtures), `cargo test -p aura-web --test production_readiness_suite test_protocol_contracts_aurabox_auraamp_cert_renewal_bearer_streaming_and_revocation`, `:desktop:test` (`37` ran: `36` passed, `1` pre-existing skip in `AuraGuardLibraryGateTest`), `:desktop:snapshot` (`23` PNGs), `:androidTv:assembleDebug`, `:app:testDebugUnitTest` (`20/20` passed), and `:app:assembleDebug` all passed.

- **AuraAmp V1 Phase 1.1 Physical Build, Upgrade Installation & Runtime Verification (`AuraAmp`, `androidTv`, `desktop`):**
  - **What:** Bumped Mobile default `versionCode` in `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/build.gradle` from `10312` to `10324` (preserving `versionName '1.3.7-alpha'`) after confirming `10321`–`10323` were previously built via `AURA_RELEASE_VERSION_CODE` overrides on Dec 7 while source code remained complete (all `device-tags`, `shared-node`, and `AuraConnect` functionality intact), added zero-UI startup runtime logging for `AuraSdkBridge.isNativeLoaded` in Mobile (`MainActivity.kt`) and Desktop (`Main.kt`), built signed release/DMG artifacts for Mobile (`1.3.7-alpha` build `10324`), Android TV (`1.0.1` build `2`), and macOS ARM64 (`1.0.8`), verified upgrade installation and live native `aura-sdk` loading on physical hardware, and staged all three delivery packages in `AuraReleases/AuraAmp/P1.1-Delivery/`.
  - **Why:** Resolve `INSTALL_FAILED_VERSION_DOWNGRADE` (`10312` < installed `10323`) without uninstalling or losing Mobile app data, verify native `libaura_sdk` runtime loading on physical Samsung hardware and packaged macOS ARM64 DMG, and deliver unified P1.1 installers.
  - **Affected components:** `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/build.gradle`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/MainActivity.kt`, `AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt`, `AuraReleases/README.md`, `CHANGELOG.md`, `STATUS.md`.
  - **Compatibility:** Non-breaking; preserves Design Lock across Mobile, TV, and Desktop (zero UI/navigation/animation/playback changes), preserves Samsung release signing key (`CN=AURA AMP, O=AuraSystems, C=NO`, SHA-256 `4c753e5b...`) and app data across `adb install -r`, and leaves `AuraServer` RC2 and PR #2 unmerged.
  - **Migration requirements:** None; no OTA publication performed.
  - **Verification status:**
    - **Mobile (`1.3.7-alpha`, `versionCode=10324`, SHA-256 `dfb198938f9ee339f09844a45e1d8d20bd490d3c89e8dfa025c56043f7b9a5c2`):** `:app:testDebugUnitTest :app:assembleRelease` passed (`15/15` unit tests, 0 failures); `apksigner` matched release cert (`4c753e5b...`); `zipalign -c -P 16 -v 4` passed (`Verification successful`); `adb install -r` upgraded Samsung `SM_S948B` cleanly from `10323` to `10324` (`firstInstallTime` preserved); `adb logcat` confirmed `AuraSdkBridge runtime check: isNativeLoaded=true protocolVersion=1` with zero errors; Product Owner Physical Regression: **8/8 PASS** (no design regressions or data loss).
    - **macOS Desktop (`1.0.8`, ARM64 DMG, SHA-256 `baad16aa1735071c6a6ccb5853da2f9b91757b39fcb18b85fd968b540b139780`):** `:desktop:test` (32 tests ran: 31 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`) and `:desktop:packageDmg` passed; mounted DMG verified `libaura_sdk.dylib` (Mach-O arm64), `libvlc`, `libauraamp-media-keys.dylib`, `auraguard-client`, `auraguard-keychain`, and `auraamp-tailscale` bundled; launching the packaged `.app` binary directly from the mounted DMG logged `AuraSdkBridge: isNativeLoaded=true protocolVersion=1` with user data (`~/Library/Application Support/AuraAmp Desktop`) intact; Product Owner Physical Regression: **7/7 PASS** (no design regressions or data loss).
    - **Android TV (`1.0.1`, `versionCode=2`, SHA-256 `b53329023482ce32449bf5fa210c724c202b66eb1ccd0d850b35d5a4240e4bd1`):** `:androidTv:assembleRelease` passed (`versionCode=2` exceeds prior `1.0.0` build `1`); signed with `Android Debug` cert matching sideload convention; `unzip -l` confirmed `libaura_sdk.so` + `libjnidispatch.so` (`arm64-v8a`, `armeabi-v7a`); `zipalign -c -P 16 -v 4` passed (`Verification successful`). Physical Android TV testing deferred by Product Owner (pending), and `x86_64` emulator ABI support remains pending; P2 authorized.

- **AuraAmp V1 Phase 1.1 Native Android SDK Completion (`AuraAmp`, `androidTv`, `shared`, `aura-sdk`):**
  - **What:** Added shared Gradle NDK cross-compilation script `AuraAmp/gradle/aura-sdk-android.gradle.kts` compiling `AuraServer/crates/aura-sdk` (`libaura_sdk.so`) with `cargo build --release --locked` (`Cargo.lock` tracked as task input, NDK discovery via `ANDROID_NDK_HOME` -> `ANDROID_NDK_ROOT` -> `local.properties` `ndk.dir` -> `$ANDROID_HOME/ndk` / `$ANDROID_SDK_ROOT/ndk` numeric version sort -> Homebrew fallback) for Android ABIs `arm64-v8a` (`aarch64-linux-android`, 16 KB `0x4000` ELF page alignment) and `armeabi-v7a` (`armv7-linux-androideabi`), wired native `aura-sdk-jni` packaging into both Mobile (`AuraAmp/android/AURA_AMP_v1.3.0_Android/app/build.gradle`) and Android TV (`AuraAmp/AuraAmp Desktop/androidTv/build.gradle.kts`) `jniLibs`, and moved JNA in `AuraAmp/AuraAmp Desktop/shared/build.gradle.kts` from `jvmMain` `api(jna)` to `compileOnly` + `desktopMain` `api(jna)` + `androidMain` `api(jna@aar)` so `libjnidispatch.so` is packaged into `androidTv` APKs alongside `libaura_sdk.so`.
  - **Why:** Complete Phase 1.1 so both Mobile and Android TV APKs bundle reproducible native `libaura_sdk.so` + `libjnidispatch.so` for live JNA C-ABI execution on physical ARM devices instead of relying on JVM fallback.
  - **Affected components:** `AuraAmp/gradle/aura-sdk-android.gradle.kts`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/build.gradle`, `AuraAmp/AuraAmp Desktop/shared/build.gradle.kts`, `AuraAmp/AuraAmp Desktop/androidTv/build.gradle.kts`.
  - **Compatibility:** Non-breaking; preserves Design Lock across Mobile, TV, and Desktop (zero UI/theme/layout changes) and leaves `AuraServer` RC2 unchanged.
  - **Migration requirements:** Build host requires Android NDK (`ANDROID_NDK_HOME` / `ANDROID_NDK_ROOT` / `ANDROID_HOME/ndk` / `ndk.dir`, or `brew install --cask android-ndk` fallback) and Rust targets `aarch64-linux-android` + `armv7-linux-androideabi`.
  - **Verification status:** Verified via `--rerun-tasks` rebuilds with a non-Homebrew `ANDROID_NDK_HOME` path override for `:app:testDebugUnitTest :app:assembleDebug` (15/15 unit tests passed) and `:desktop:test :androidTv:assembleDebug` (32 tests ran: 31 passed, 1 pre-existing skip in `AuraGuardLibraryGateTest`, 0 failures), identical Mobile/TV `libaura_sdk.so` SHA-256 outputs (`6a392c6b...` for `arm64-v8a`, `4ccc3df3...` for `armeabi-v7a`), `unzip -l` confirming `libaura_sdk.so` + `libjnidispatch.so` for both ABIs inside both APKs, `llvm-readelf`/`llvm-nm` confirming `0x4000` ELF alignment (`0x10000` on `libjnidispatch.so`) and all 6 exported `aura_sdk_*` C-ABI symbols, and `zipalign -c -P 16 -v 4` returning `Verification successful` on both APKs. Pending: `x86_64` emulator ABI support and physical Android & Android TV native runtime verification.

- **Root Token Efficiency Policy (`AGENTS.md`):**
  - **What:** Added permanent `# Token Efficiency Policy` section to `/AGENTS.md` covering `agy-fast` tool routing (`batch_search`, `run_checks` compact mode, `quick_outline`, `read_slices`), bounded Graphify queries (`graphify-out/`), minimal progress chatter, and full Design Lock/security/testing/quality-gate preservation across all Aura Systems projects.
  - **Why:** Reduce redundant tool calls and token overhead across all Aura Systems applications without reducing quality, security, or verification rigor.
  - **Affected components:** `AGENTS.md`, `CHANGELOG.md`, `STATUS.md`.
  - **Compatibility:** Additive repository policy; preserves all existing Release, Changelog, and Git Workflow rules.
  - **Migration requirements:** None.
  - **Verification status:** Reviewed in `AGENTS.md` alongside full P1.1 quality gates.

- **AuraAmp V1 Phase 0 Baseline Lock & Phase 1 Shared Rust `aura-sdk` Integration (`AuraAmp Desktop`, `androidTv`, `android`):**
  - **What:** Established P0 baseline tags (`auraamp-v1-p0-baseline` at `0671dadfd0c5c7498248e80a9e4200f3613e4ce8` and `auraamp-v1-p0-head-baseline` at `cfeb2d95`) on dedicated branch `feat/auraamp-v1-core-integration`, resolved two pre-existing P0 baseline build failures (`:androidTv:assembleDebug` desktop-only `DesktopCoreBroker`/`SharedCoreProfileStore` coupling in `jvmMain` via `CoreSiblingProviders.kt` + `DesktopSiblingAdapters.kt`, and Android `:app:assembleDebug` missing `AuraCompanion/AuraCore` path in `gradle/tailscale.gradle` by falling back to `AuraServer/tsnet-helper` / `AuraServer/Aura/AuraCore-go`), wired Cargo compilation of `AuraServer/crates/aura-sdk` (`libaura_sdk.dylib`) into Desktop and Android Gradle builds (`buildAuraSdkDesktop` / `buildAuraSdkHost`), added JNA C-ABI `AuraSdkBridge` (`no.aura.sdk.AuraSdkBridge`) with explicit native memory release (`aura_sdk_free_string`) across Desktop/TV (`shared/src/jvmMain`) and Android (`app/src/main/java/no/aura/sdk`), delegated SPKI pin computation (`AuraCoreTls`), pairing claim request descriptor building (`DesktopAuraCoreRepository`), and SSE event frame parsing (`DesktopAuraCoreRepository`, `AuraSyncManager`) to `AuraSdkBridge`, and added `AuraSdkIntegrationTest` verifying native FFI loading, memory ownership, error handling, 64-worker thread safety, and all 8 golden V1 protocol fixtures (`01_link_info_response.json` through `08_smarthub_and_jarvis_v1.json`) without a running `AuraServer`.
  - **Why:** Complete Phase 0 (Baseline and Design Lock) and Phase 1 (Shared Rust SDK Integration) of the AuraAmp V1 core migration while preserving 100% of existing Mobile, TV, and Desktop UIs, playback engines, Eclipse/Deezer, local music, and 22 visual snapshot references.
  - **Affected components:** `AuraAmp/gradle/tailscale.gradle`, `AuraAmp/AuraAmp Desktop/shared/build.gradle.kts`, `AuraAmp/AuraAmp Desktop/desktop/build.gradle.kts`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/sdk/AuraSdkBridge.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/CoreSiblingProviders.kt`, `AuraAmp/AuraAmp Desktop/shared/src/desktopMain/kotlin/no/aura/amp/desktop/core/DesktopSiblingAdapters.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/AuraCoreTls.kt`, `AuraAmp/AuraAmp Desktop/shared/src/jvmMain/kotlin/no/aura/amp/desktop/core/DesktopAuraCoreRepository.kt`, `AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt`, `AuraAmp/AuraAmp Desktop/desktop/src/test/kotlin/no/aura/amp/desktop/AuraSdkIntegrationTest.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/build.gradle`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/no/aura/sdk/AuraSdkBridge.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AuraCoreTls.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AuraSyncManager.kt`, `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/test/java/com/aura/amp/repository/AuraSdkIntegrationTest.kt`.
  - **Compatibility:** Non-breaking; preserves existing coordination architecture (`AuraCoreService`, `DesktopAuraCoreRepository`, `AuraConnectManager`, `AuraSyncManager`), audio engines, and all 22 visual snapshot references; `AuraServer` remains optional and unmodified.
  - **Migration requirements:** None; `AuraSdkBridge` loads native `libaura_sdk` when available and provides deterministic pure-JVM fallback only for local SPKI pin/request/SSE helpers without falling back to legacy pairing or competing sync engines. Android APK packaging of `libaura_sdk.so` (`arm64-v8a`/`armeabi-v7a`) requires installing the Android NDK + Rust Android targets on the build host.
  - **Verification status:** Verified via `:desktop:test` (10/10 passed), `:desktop:snapshot` (22/22 snapshots rendered; 21/21 deterministic modes match P0 baseline SHA-256 bit-for-bit, mode `g` screensaver matches after excluding live system clock), `:androidTv:assembleDebug` (passed), and Android `:app:testDebugUnitTest` (14/14 passed) + `:app:assembleDebug` (passed).

- **Independent Mode B Managed Tailscale `tsnet` Node & Vault Credential Sealing (`tsnet-helper`, `aura-connect`, `aura-web`, `packaging`):**
  - **What:** Added an independent Go `tsnet` userspace node helper (`AuraServer/tsnet-helper`) and Rust process supervisor (`TsnetNodeSupervisor` in `aura-connect::discovery`) with isolated `0700` state persistence (`tailscale-tsnet/tailscaled.state`), stdin-only configuration delivery (zero CLI argument secret exposure), userspace TCP forwarding of AuraServer HTTPS (`:8443` and `:443`) without Funnel/exit-node/subnet-routing, automatic startup reconnect from persisted identity without re-entering an Auth Key, AES-256-GCM `LocalSecretVault` sealing (`vault_v1:`) for stored Tailscale keys, explicit `Connect Node` (`POST /api/v1/tailscale/connect`), `Disconnect` (`POST /api/v1/tailscale/disconnect`), `Remove Node` (`POST /api/v1/tailscale/remove`), and `Status` (`GET /api/v1/tailscale/status`) controls in AuraWeb Settings, and bundled `bin/aura-tsnet-helper` (with SHA-256 checksums) in `AuraServer/packaging/scripts/package-release.sh`.
  - **Why:** Complete P0 Tailscale Mode A & Mode B acceptance requirements so AuraServer registers and operates as a genuinely independent tailnet node without requiring or modifying a host Tailscale installation.
  - **Affected components:** `AuraServer/tsnet-helper/main.go`, `AuraServer/tsnet-helper/go.mod`, `AuraServer/crates/aura-connect/src/discovery.rs`, `AuraServer/crates/aura-web/src/settings.rs`, `AuraServer/crates/aura-web/src/lib.rs`, `AuraServer/crates/aura-web/src/health.rs`, `AuraServer/crates/aura-web/src/connect.rs`, `AuraServer/crates/aura-web/src/setup.rs`, `AuraServer/crates/aura-core/src/main.rs`, `AuraServer/crates/aura-web/src/static/index.html`, `AuraServer/packaging/scripts/package-release.sh`.
  - **Compatibility:** Additive `/api/v1/tailscale/*` endpoints and `ServerSettingsResponse` fields; preserves existing local LAN access when Tailscale is disabled or disconnected.
  - **Migration requirements:** Legacy plaintext `tailscale_api_key` values in SQLite are automatically sealed with `LocalSecretVault` (`vault_v1:`) on read/write.
  - **Verification status:** Physical Tailscale Mode B acceptance testing passed by product owner: independent managed node operates without host Tailscale, appears in Tailscale Admin (`auraserver-1.tail6f1818.ts.net` / `100.77.182.107`), serves remote access and remote media streaming to a second device, and automatically reconnects after AuraServer restart. Mode A accurately reports `"Not installed"` on host; Mode A connectivity and coexistence with an existing host installation remain unverified.

### Fixed

- **Linux CI `StdPath` Unused Import in `filesystem.rs` (`aura-web`):**
  - **What:** Gated `use std::path::Path as StdPath;` with `#[cfg(target_os = "macos")]` in `AuraServer/crates/aura-web/src/filesystem.rs`.
  - **Why:** Resolve `-D unused-imports` Clippy failure on Linux GitHub Actions runners where `pick_os_folder` compiles the non-macOS branch.
  - **Affected components:** `AuraServer/crates/aura-web/src/filesystem.rs`.
  - **Compatibility:** No runtime behavior change.
  - **Migration requirements:** None.
  - **Verification status:** Verified via `cargo clippy --workspace --all-targets -- -D warnings` and GitHub Actions CI.

### Changed

- **AuraServer RC2 Physical Acceptance Sign-Off & Baseline Lock (`STATUS.md`, `RC2_VERIFICATION_REPORT.md`):**
  - **What:** Recorded product owner physical acceptance sign-off (all 8 retest criteria passed) at baseline commit `e38212085a684a85d30f09902ca8af595cf75c79` and locked `AuraServer` RC2 as the development baseline for `AuraAmp` V1 integration. Documented outstanding post-baseline tasks: Tailscale, full-library Auto Discovery, TMDB verification, physical Matter testing, and advanced Jarvis security verification.
  - **Why:** Establish an audited, frozen `AuraServer` RC2 baseline prior to starting `AuraAmp` V1 client integration.
  - **Affected components:** `STATUS.md`, `CHANGELOG.md`, `AuraServer/CHANGELOG.md`, `AuraServer/docs/RC2_VERIFICATION_REPORT.md`.
  - **Compatibility:** Preserves all working `AuraServer` RC2 functionality and frozen V1 client contracts without code changes.
  - **Migration requirements:** None.
  - **Verification status:** Physical acceptance testing passed (8/8 criteria) at commit `e38212085a684a85d30f09902ca8af595cf75c79`.

### Added

- **TMDB Video Metadata Enrichment, Artwork Caching & Grouped Media Browsing (`aura-media`, `aura-db`, `aura-web`):**
  - **What:** Ported AuraCore TMDB title/year scoring (`search_tmdb_best_hit`), full movie/TV/episode details retrieval (`/movie/{id}`, `/tv/{id}`, `/tv/{id}/season/{s}/episode/{e}`), genre name extraction, and local SQLite `media_artwork` poster caching (`art_tmdb_*`) while enforcing strict privacy so `home_video` items are never queried against external providers. Added dynamic Genre and Year filter dropdowns, Sort controls (`Title A–Z`, `Recently Added`, `Release Year`), a `Recently Added` shelf, TV Series -> Season -> Episode grouping, Music Artist -> Album -> Track grouping, and interactive Detail/Metadata Override modals (`POST /api/media/:id/classify`).
  - **Why:** Complete Media Metadata and Media Browsing acceptance requirements with local poster caching and manual classification preservation across rescans.
  - **Affected components:** `AuraServer/crates/aura-media/src/lib.rs`, `AuraServer/crates/aura-db/src/lib.rs`, `AuraServer/crates/aura-web/src/media.rs`, `AuraServer/crates/aura-web/src/static/index.html`.
  - **Compatibility:** Additive query parameters (`genre`, `year`, `sort`) and response fields (`genres`, `years`, `recently_added`, `category_counts`) on `/api/media/overview`; preserves frozen V1 client endpoints.
  - **Migration requirements:** None.
  - **Verification status:** Verified via unit tests (`test_tmdb_enrichment_privacy_genres_and_manual_override_preservation`), 39 passing workspace tests, and live `/api/media/overview` verification.

- **Aura Design System & Radial Card Gradients (`aura-web`, `DESIGN_SYSTEM.md`):**
  - **What:** Updated AuraWeb visual identity with exact original Aura CSS tokens extracted from `Aura/internal/web/ui/app.css` (`--bg-left: #062922`, `--bg-mid: #072722`, `--bg-right: #082922`, `--canvas-bottom: #0d0d0f`, `--card: #322d2a`, `--card-hi: #3a3430`, `--circle: rgba(255,255,255,.04)`, `--accent: #ff7a1a`, `--brand: #ff8a33`, `--text-2: #b3aca6`), global body gradient overlays, and radial multi-spot gradient card, navigation, and header containers. Documented full palette tokens in `DESIGN_SYSTEM.md` and referenced from `AGENTS.md`.
  - **Why:** Establish mandatory original Aura visual identity across all AuraWeb panels (Overview, Media, SmartHub, Jarvis, Security, Backup, Settings).
  - **Affected components:** `AuraServer/crates/aura-web/src/static/index.html`, `DESIGN_SYSTEM.md`, `AGENTS.md`.
  - **Verification status:** Compiles cleanly and verified in release build.

- **Plex/Jellyfin-Style AuraMedia Grid & Browsing View (`aura-web`, `index.html`):**
  - **What:** Implemented responsive poster card grid (`.poster-grid`, `.poster-card`), category tab filtering (Movies, TV Shows, Music, Music Videos, Home Videos, Needs Review), layout view switcher (Grid vs Table view), search filtering, artwork fallbacks, and single-click inline authenticated video/audio streaming.
  - **Why:** Fulfill AuraWeb Media Library acceptance criteria for a rich local media browsing experience.
  - **Affected components:** `crates/aura-web/src/static/index.html`.
  - **Verification status:** Format check, clippy, workspace tests (37 passed), and release build verified.

- **Mixed-Content Media Auto-Discovery & "Needs Review" Category (`aura-media`, `index.html`):**
  - **What:** Refined auto-classification in `aura-media` (`parse_video_filename_and_context`) so videos with low confidence or missing season/year patterns default to `"unknown"` ("Needs Review") instead of misclassifying as home videos or movies. Added "Needs Review" category filter options in the UI.
  - **Why:** Allow single mixed media directories while keeping unmatched content organized for manual review without mislabelling.
  - **Affected components:** `crates/aura-media/src/lib.rs`, `crates/aura-web/src/static/index.html`.
  - **Verification status:** Release build compiled and workspace tests passing.

- **Tailscale Managed Node Connection Helper (`aura-connect`):**
  - **What:** Added `connect_tailscale_managed_node` in `aura-connect::discovery` supporting `tailscale up --authkey <KEY> --hostname <NAME>` execution when Tailscale CLI is installed.
  - **Why:** Enable active Tailscale Mode B node registration beyond status-key saving.
  - **Affected components:** `crates/aura-connect/src/discovery.rs`.
  - **Verification status:** Compiles cleanly and unit/integration tests pass.

- **AuraServer Rust Production Foundation (RC1 & RC2):** Implemented modular local-first Rust workspace (`aura-core`, `aura-db`, `aura-guard`, `aura-connect`, `aura-sync`, `aura-media`, `aura-backup`, `aura-jarvis`, `aura-smarthub`, `aura-sdk`, `aura-web`).
  - **Why:** Replace legacy Go prototypes and demo/stub endpoints with a cohesive, memory-safe, zero-telemetry local-first backend.
  - **Affected components:** `AuraServer/Cargo.toml`, `AuraServer/crates/*`.
  - **Compatibility:** Preserves frozen `AuraAmp` and `AuraBox` V1 HTTP/TLS/pairing/streaming contracts (verified by `AuraServer/docs/fixtures/auraamp_v1/01..08_*.json` and `crates/aura-sdk/tests/auraamp_golden_fixtures.rs`).
  - **Migration requirements:** Automatic transactional SQLite migrations `V1`–`V6` on startup (`crates/aura-db/src/migrations.rs`).
  - **Verification status:** `cargo fmt --check`, `cargo check`, `cargo clippy -- -D warnings`, `cargo test --workspace` (37 workspace tests across 24 suites), and `cargo build --release` verified locally. Physical `AuraAmp` / `AuraBox` device run pending.

- **AuraJarvis Local AI Wizard, Apple Metal Runtime & SSE Streaming (`aura-jarvis`, `aura-web`):**
  - **What:** Added hardware-aware GGUF model catalog (`1.5B`–`32B`), CPU/RAM/Apple Silicon Metal detection (`qwen2.5-7b-q4_k_m` recommended for 16 GB macOS ARM64), admin-approved `llama.cpp` install & resumable SHA-256-verified GGUF download (`POST /api/v1/jarvis/runtime/install`, `POST /api/v1/jarvis/models/:id/download`), isolated `llama-server` process supervisor (`-ngl 99`), strict 5-state runtime reporting (`disabled`, `not_configured`, `loading`, `ready`, `failed`), real SSE token streaming (`POST /api/v1/jarvis/chat/stream`), per-request cancellation (`POST /api/v1/jarvis/chat/cancel`), explicit `ai_generated` / `response_mode` (`local_ai_inference` vs `deterministic_fallback`) attribution, and default `Monitor` autonomy mode.
  - **Why:** Resolve RC2 acceptance feedback where Jarvis reported `not_configured` and returned structured summaries instead of real local LLM inference.
  - **Affected components:** `AuraServer/crates/aura-jarvis/src/*`, `AuraServer/crates/aura-web/src/jarvis.rs`, `AuraServer/crates/aura-web/src/static/index.html`, `AuraServer/crates/aura-db/src/jarvis_store.rs`.
  - **Compatibility:** Additive V1 Jarvis APIs (`AuraServer/docs/fixtures/auraamp_v1/08_smarthub_and_jarvis_v1.json`); AuraGuard enforcement remains independent when Jarvis is disabled or unavailable.
  - **Migration requirements:** SQLite migration `V5` + `V6` (`jarvis_models` `download_url`/`recommended` columns); optional `llama-server` binary + GGUF model download authorized by admin.
  - **Verification status:** Automated unit/integration tests and live isolated HTTPS E2E test verified concurrent HTTP `Range` media streaming during SSE token generation, remediation approval/rollback, and honest `not_configured` status without model. Real 7B GGUF download/inference benchmark on target hardware not bundled in CI.

- **Independent Direct Matter Controller (`aura-smarthub`, `AuraServer/matter`):**
  - **What:** Added standalone Matter 1.x controller sidecar (`AuraServer/matter/aura-matter-controller.mjs` powered by `@project-chip/matter.js` `0.18.1`) supervised over `127.0.0.1` with a per-run 256-bit Bearer token and `0700` fabric persistence, supporting `MT:...` QR and 11/21-digit manual setup codes, mDNS/DNS-SD discovery (`_matter._tcp`, `_matterc._udp`, `_meshcop._udp` Thread Border Routers), live attribute SSE updates, Multi-Admin commissioning windows (`openEnhancedCommissioningWindow`), and separate **Direct Matter** vs **Home Assistant (Optional)** UI cards.
  - **Why:** Meet V1 requirement that SmartHub control Matter devices directly without requiring Home Assistant.
  - **Affected components:** `AuraServer/matter/*`, `AuraServer/crates/aura-smarthub/src/matter_controller.rs`, `AuraServer/crates/aura-smarthub/src/lib.rs`, `AuraServer/crates/aura-web/src/smarthub.rs`, `AuraServer/crates/aura-db/src/smarthub_store.rs`.
  - **Compatibility:** Normalized SmartHub entity schema (`direct_matter` vs `home_assistant` `protocol_source`); Home Assistant integration remains intact and optional.
  - **Migration requirements:** SQLite migration `V6` (`matter_nodes`, `matter_discovered_peers`, `smarthub_config` extensions); requires Node.js `>= 20` and `npm install` in `AuraServer/matter` for Direct Matter.
  - **Verification status:** Verified live against `AuraServer/matter/test/virtual-matter-device.mjs` (`matter.js` `ServerNode` virtual light commissioning with `34970112332`, `turn_on` `brightness: 75`, Multi-Admin `180s` code, restart persistence, and node removal) plus local mDNS discovery scan. Physical Thread/Wi-Fi Matter hardware commissioning pending.

- **Shared `aura-sdk`, Native Packaging & Governance Workflow:**
  - **What:** Added `crates/aura-sdk` (C-ABI + Swift wrapper + Kotlin JNA wrapper), native `launchd`/`systemd`/Windows service templates (`AuraServer/packaging/`), Ed25519 signed update verifier (`crates/aura-db/src/updates_store.rs`), and repository-wide `CHANGELOG.md`, `STATUS.md`, `ROADMAP.md`, `AGENTS.md`, `scripts/verify-changelog.sh`, and `.github/workflows/changelog-and-ci.yml`.
  - **Why:** Provide shared client protocol foundations, non-Docker deployment, and automated changelog/CI enforcement across all Aura Systems contributions.
  - **Affected components:** `AuraServer/crates/aura-sdk/*`, `AuraServer/packaging/*`, `CHANGELOG.md`, `AuraServer/CHANGELOG.md`, `STATUS.md`, `ROADMAP.md`, `AGENTS.md`, `scripts/verify-changelog.sh`, `.github/workflows/changelog-and-ci.yml`.
  - **Compatibility:** Non-breaking for existing Go `AuraCompanion` release workflow (`.github/workflows/release.yml`).
  - **Migration requirements:** Feature branches modifying production code must update `CHANGELOG.md` (`## [Unreleased]`) unless docs-only or labeled `skip-changelog`.
  - **Verification status:** Swift C-ABI wrapper compiled/tested with `/usr/bin/swiftc`; Kotlin JNA compilation pending Android SDK/NDK; `scripts/verify-changelog.sh` and Rust CI gates verified locally.

### Changed

- **Unified Authenticated Streaming, Onboarding & Native Folder Selection (`aura-web`, `aura-media`):**
  - **What:** Replaced cookie-only streaming bugs and browser file uploads with unified `Principal` authentication (HTTP-only session cookie + Bearer device tokens), atomic single-use onboarding (`setup_completed`), `Cache-Control: no-store` on HTML, macOS `osascript` folder picker (`POST /api/fs/pick-folder`), bounded HTTP `Range` (`206`/`416`) streaming, MusicBrainz audio enrichment, and TMDB video classification.
  - **Why:** Fix broken mobile/TV Bearer streaming, eliminate hardcoded demo credentials/data, and prevent stale cached onboarding UI.
  - **Affected components:** `AuraServer/crates/aura-web/src/*`, `AuraServer/crates/aura-media/src/lib.rs`, `AuraServer/crates/aura-web/src/static/index.html`.
  - **Compatibility:** Preserves `AuraAmp` & `AuraBox` endpoints (`/api/v1/link/*`, `/api/music/search`, `/api/v1/media/:kind`, `/api/library/stream/:id`).
  - **Migration requirements:** Fresh databases require first-run Onboarding before login.
  - **Verification status:** Verified via `production_readiness_suite.rs`, `rc2_jarvis_smarthub_updates_suite.rs`, and live HTTPS `curl` E2E run.

### Fixed

- **Media Library Empty Query String `year=` Deserialization Regression (`aura-web`):**
  - **What:** Changed `MediaQuery.year` from `Option<i32>` to `Option<String>` with a `parsed_year() -> Option<i32>` parser that trims and treats empty strings as `None`, and updated `openMediaItemDetail(id)` in `index.html` to look up items across both `mediaCurrentItems` and `mediaRecentItems`.
  - **Why:** In commit `e7fba766`, `fetchMedia()` sent `/api/media/overview?...&year=&...` whenever the Year dropdown was at its default `"All Years"` (`value=""`), which caused Axum's `serde_urlencoded` `Query<MediaQuery>` extractor to fail with `HTTP 400 Bad Request: Failed to deserialize query string: cannot parse integer from empty string` and prevented existing indexed media from rendering.
  - **Affected components:** `AuraServer/crates/aura-web/src/media.rs`, `AuraServer/crates/aura-web/src/static/index.html`.
  - **Compatibility:** Non-breaking; both omitted `year` and empty `year=` query strings deserialize cleanly while integer `year=2024` filters work as expected.
  - **Migration requirements:** None; existing SQLite database records remain untouched without requiring a reset or rescan.
  - **Verification status:** Verified via `test_media_query_deserializes_empty_year_and_filters` unit test, 40 passing workspace tests, and live `/api/media/overview` verification against the existing 12-item SQLite database (`All`, `Movies`, `Music Videos`, `Music`, and `Needs Review`).

- **Authoritative Jarvis Runtime Status Across AuraGuard, Overview, Health & Settings (`aura-jarvis`, `aura-guard`, `aura-web`):**
  - **What:** Replaced hardcoded `"Not installed"` strings in `collect_guard_status` (`crates/aura-guard/src/lib.rs`) and `get_settings` (`crates/aura-web/src/settings.rs`) with a single authoritative runtime status (`JarvisService::authoritative_runtime_status()`) distinguishing `ready`, `loading`, `installed`, `stopped`, `disabled`, `failed`, and `not_installed`. Synchronized `server_config.jarvis_enabled` with `jarvis_config.enabled`, added startup GGUF auto-discovery in `ensure_catalog_seeded_with_dir` so existing verified models in `models_dir` automatically restore and launch `llama-server` on server restart without re-downloading, and removed the invalid `-y` option from `brew install llama.cpp` (`NONINTERACTIVE=1` with null stdin).
  - **Why:** Resolve P0 physical testing inconsistency where Jarvis was actively running `Qwen 2.5 1.5B` with Apple Metal while AuraGuard, Overview, and Settings displayed `"Not installed"`.
  - **Affected components:** `AuraServer/crates/aura-jarvis/src/lib.rs`, `AuraServer/crates/aura-jarvis/src/catalog.rs`, `AuraServer/crates/aura-jarvis/src/installer.rs`, `AuraServer/crates/aura-jarvis/src/models.rs`, `AuraServer/crates/aura-guard/src/lib.rs`, `AuraServer/crates/aura-web/src/guard.rs`, `AuraServer/crates/aura-web/src/health.rs`, `AuraServer/crates/aura-web/src/settings.rs`, `AuraServer/crates/aura-web/src/jarvis.rs`.
  - **Compatibility:** Backward-compatible JSON fields; unifies `jarvis_state`, `jarvis_status`, and `jarvis_runtime_state` across all endpoints.
  - **Migration requirements:** None; preserves existing `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf` and `/opt/homebrew/bin/llama-server` installation.
  - **Verification status:** Verified via unit tests (`test_authoritative_runtime_status_states_and_config_sync`) and live physical server restart (`./target/release/aura-core` + `llama-server -ngl 99`) confirming `/api/guard/status`, `/api/health`, `/api/settings`, `/api/v1/jarvis/status`, and live `/api/v1/jarvis/chat` inference all report `"Ready (Apple Metal)"`.

- **Jarvis Loading State Polish & Model Switcher (`aura-jarvis`, `installer.rs`):**
  - **What:** Transitioned progress phase to `"ready"` upon completion of model verification, hiding progress bar and cancellation controls when runtime is Ready.
  - **Why:** Prevent stale `"loading_model"` status reporting in wizard UI after model loading finishes.
  - **Verification status:** Compiles cleanly and tests pass.

- **Tailscale Mode B Managed Node Isolation (`aura-connect`):**
  - **What:** Enhanced `connect_tailscale_managed_node` with isolated `--state=<PATH>` storage support to prevent corrupting host daemon configurations.
  - **Why:** Ensure Mode B managed node registration remains isolated from host daemon settings.
  - **Verification status:** Tests pass.

- **Jarvis Runtime Installation Supervisor & Homebrew Process Execution (`aura-jarvis`, `index.html`):**
  - **What:** Replaced stalling `brew install` process execution with a robust non-interactive supervisor (`NONINTERACTIVE=1`, `HOMEBREW_NO_AUTO_UPDATE=1`, explicit PATH containing `/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin`), 10-minute timeout, cancellation, non-blocking stdout/stderr log streaming, live elapsed time tracking, and explicit 10-stage state machine rendering with expandable log details in the web UI.
  - **Why:** Resolve P0 physical acceptance blocker where `brew install` stalled due to interactive terminal prompts or missing environment PATH, leaving the runtime in `not_configured` / `installing_runtime`.
  - **Affected components:** `crates/aura-jarvis/src/installer.rs`, `crates/aura-web/src/static/index.html`.
  - **Compatibility:** Additive progress snapshot fields (`elapsed_secs`, `logs`); backward compatible with existing UI polling.
  - **Verification status:** `cargo check`, `cargo clippy`, `cargo test` passing.

- **Tailscale Dual-Mode Architecture & Connection State Transparency (`aura-connect`, `aura-web`, `index.html`):**
  - **What:** Added explicit Mode A (Existing Host Daemon) vs Mode B (Managed Node) detection, exposing `mode`, `node_name`, and `magic_dns_name` in status APIs and settings UI, eliminating false "Connected" indicators when only configuration is saved.
  - **Why:** Resolve P0 physical acceptance blocker where Tailscale connection state was unclear and user node identity was not accurately reflected.
  - **Affected components:** `crates/aura-connect/src/discovery.rs`, `crates/aura-web/src/settings.rs`, `crates/aura-web/src/static/index.html`.
  - **Compatibility:** Non-breaking schema extension (`tailscale_mode`, `tailscale_node_name`, `tailscale_magic_dns`).
  - **Verification status:** Verified via workspace unit/integration tests and CLI status probing.
  - **What:** Bounded `discover_commissionable()` with a 5s `tokio::time::timeout` in parallel `tokio::join!` with local mDNS scanning, added a 200ms subscription settle wait after cluster commands in `aura-matter-controller.mjs`, and sanitized `aura-smarthub` unit test mDNS fixture strings to generic lab identifiers.
  - **Why:** Prevent `POST /api/v1/smarthub/matter/discover` from stalling requests and ensure `describeNode` reflects updated state immediately after `turn_on`/`brightness` commands while keeping repository test fixtures free of household LAN names.
  - **Affected components:** `AuraServer/crates/aura-web/src/smarthub.rs`, `AuraServer/matter/aura-matter-controller.mjs`, `AuraServer/crates/aura-smarthub/src/lib.rs`.
  - **Compatibility:** Transparent bug fixes; no wire schema changes.
  - **Migration requirements:** None.
  - **Verification status:** Verified via live virtual Matter commissioning/control test and `cargo test --workspace`.

### Security

- **Cryptographic Identity, Pairing Hardening & Encrypted Backups (`aura-guard`, `aura-db`, `aura-backup`):**
  - **What:** Enforced Argon2id password hashing, CSPRNG 256-bit tokens stored as SHA-256 hashes, atomic single-use 6-digit pairing codes with strict 600s TTL, automatic `.aurabak` (`AURABAK1`: Gzip + AES-256-GCM with manifest AAD) backup on pairing, persistent server CA/TLS + SPKI pinning, X.509 device cert issuance/renewal (`application/pkix-cert`), P-256 ECDH/ECDSA challenge verification, `LocalSecretVault`, device revocation, and fail-closed admin onboarding.
  - **Why:** Eliminate predictable timestamp credentials, fake DER responses, unauthenticated setup overwrites, and plaintext secret exposure.
  - **Affected components:** `AuraServer/crates/aura-guard/src/lib.rs`, `AuraServer/crates/aura-db/src/*`, `AuraServer/crates/aura-backup/src/lib.rs`, `AuraServer/crates/aura-web/src/*`.
  - **Compatibility:** Previously issued insecure/legacy tokens are rejected and require re-pairing.
  - **Migration requirements:** Automatic via `V1`–`V6` SQLite migrations.
  - **Verification status:** Verified via `aura-guard`, `aura-backup`, and `production_readiness_suite` integration tests.
