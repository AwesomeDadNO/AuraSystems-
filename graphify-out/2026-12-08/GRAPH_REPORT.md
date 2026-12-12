# Graph Report - AuraSystems  (2026-12-08)

## Corpus Check
- Large corpus: 868 files · ~536,691 words. Semantic extraction will be expensive (many Claude tokens). Consider running on a subfolder.

## Summary
- 1216 nodes · 3237 edges · 55 communities (38 shown, 17 thin omitted)
- Extraction: 94% EXTRACTED · 6% INFERRED · 0% AMBIGUOUS · INFERRED: 209 edges (avg confidence: 0.79)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- AuraGuard Client Core
- AuraPlay & Media Envelopes
- Encrypted Channel Transport
- Aura Identity & Status
- Tailnet Device Transport
- AuraConnect Node Core
- Platform & State Flow Management
- Local Handoff & Crypto
- AuraGuard Device Registry & HTTP
- Node Discovery Provider
- Component 10
- Component 11
- Component 12
- Component 13
- Component 14
- Component 15
- Component 16
- Component 17
- Component 18
- Component 19
- Component 20
- Component 21
- Component 22
- Component 23
- Component 24
- Component 25
- Component 26
- Component 27
- Component 28
- Component 29
- Component 31
- Component 32
- Component 33
- Component 34
- Component 36
- Component 37
- Component 38
- Component 39
- Component 40
- Component 41
- Component 42
- Component 44
- Component 45
- Component 46
- Component 47
- Component 48
- Component 50
- Component 52
- Component 54

## God Nodes (most connected - your core abstractions)
1. `NodeEndpoint` - 52 edges
2. `AuraConnectNode` - 48 edges
3. `Envelope` - 48 edges
4. `AuraSnapshot` - 39 edges
5. `DeviceInfo` - 34 edges
6. `AuraModuleContext` - 31 edges
7. `AuraPlayModule` - 28 edges
8. `Platform` - 26 edges
9. `AuraSyncModule` - 24 edges
10. `NodeRole` - 23 edges

## Surprising Connections (you probably didn't know these)
- `Connected` --references--> `ConnectedPeer`  [EXTRACTED]
  AuraConnect/src/commonMain/kotlin/no/aura/connect/model/SessionState.kt → AuraConnect/src/commonMain/kotlin/no/aura/connect/model/DeviceInfo.kt
- `EnrollDeviceHTTP()` --calls--> `loopbackDialTarget()`  [INFERRED]
  AuraGuard/pairing_http.go → AuraGuard/loopback_dial.go
- `TestRecordTransportRotatesBetweenMessages()` --calls--> `OpenRecordTransport()`  [INFERRED]
  AuraGuard/record_transport_test.go → AuraGuard/record_transport.go
- `TestRecordTransportRotatesBetweenMessages()` --calls--> `ServeRecordTransport()`  [INFERRED]
  AuraGuard/record_transport_test.go → AuraGuard/record_transport.go
- `testTLSExportedEpoch()` --calls--> `epochSessionFromTLS()`  [INFERRED]
  AuraGuard/handshake_test.go → AuraGuard/epoch.go

## Import Cycles
- None detected.

## Communities (55 total, 17 thin omitted)

### Community 0 - "AuraGuard Client Core"
Cohesion: 0.05
Nodes (33): message, CodeAnswer, CodeChallenge, CodeConfirmation, AnswerCodePairing(), codeAAD(), codeCipher(), codeClient() (+25 more)

### Community 1 - "AuraPlay & Media Envelopes"
Cohesion: 0.05
Nodes (46): AuraPlayModule, CastRequest, IncomingCastEvent, IncomingPlayCommandEvent, PlayAction, NEXT, PAUSE, PLAY (+38 more)

### Community 2 - "Encrypted Channel Transport"
Cohesion: 0.06
Nodes (7): Envelope, EncryptedFrame, EnvelopeCipher, KtorWebSocketClientChannel, send(), KtorServerEncryptedChannel, send()

### Community 3 - "Aura Identity & Status"
Cohesion: 0.09
Nodes (13): AuraConnectionStatus, DIRECT_AURACORE, LOCAL_LAN, OFFLINE, AuraIdentityManager, LocalUserIdentity, RegisteredDevice, UniversalEndpointProfile (+5 more)

### Community 4 - "Tailnet Device Transport"
Cohesion: 0.09
Nodes (9): tailnetDeviceType(), TailnetDeviceType, Desktop, Mobile, Tablet, AppTailnet, Reply, Route (+1 more)

### Community 5 - "AuraConnect Node Core"
Cohesion: 0.13
Nodes (4): AuraConnectNode, EcKeyPairMaterial, EncryptedChannel, KtorWebSocketIntegrationTest

### Community 6 - "Platform & State Flow Management"
Cohesion: 0.08
Nodes (13): Platform, ANDROID, ANDROID_TV, DESKTOP_LINUX, DESKTOP_MACOS, DESKTOP_WINDOWS, IOS, LINUX_SPEAKER (+5 more)

### Community 7 - "Local Handoff & Crypto"
Cohesion: 0.14
Nodes (3): HandoffCrypto, HandoffSnapshotMerger, AuraSnapshot

### Community 8 - "AuraGuard Device Registry & HTTP"
Cohesion: 0.18
Nodes (26): NewDeviceHTTP(), OpenDeviceRegistry(), TestDeviceRegistryRejectsInvalidState(), TestDeviceRegistryRestarts(), TestStoreWriteFailure(), TestDeviceRevocationClosesLiveTLS(), testDeviceCA(), TestDeviceCertificate() (+18 more)

### Community 9 - "Node Discovery Provider"
Cohesion: 0.15
Nodes (7): createPlatformDiscoveryProvider(), DiscoveredNode, DiscoveryProvider, InMemoryDiscoveryBus, InMemoryDiscoveryProvider, createPlatformDiscoveryProvider(), IosDiscoveryProvider

### Community 10 - "Component 10"
Cohesion: 0.21
Nodes (20): HandoffImportOptions, AuraProfile, CoreBundle, GlobalPreferences, PairedCoreCredentials, ProfileCredentials, ProfileRole, ADMIN (+12 more)

### Community 11 - "Component 11"
Cohesion: 0.17
Nodes (21): addClass(), changeElementClass(), findChildElements(), findCodeBlocks(), findHeaders(), findTabs(), findTitles(), forAllCodeBlocks() (+13 more)

### Community 12 - "Component 12"
Cohesion: 0.10
Nodes (5): AndroidAuraGuardKey, Protection, HARDWARE, STRONGBOX, TRUSTED_ENVIRONMENT

### Community 13 - "Component 13"
Cohesion: 0.18
Nodes (10): NodeTransport, IncomingPairPrompt, PairingChallengeResponse, PairingCompleteResponse, PairingConfirmRequest, PairingInitRequest, PairingPromptRequest, PairingPromptResponse (+2 more)

### Community 14 - "Component 14"
Cohesion: 0.13
Nodes (5): InMemorySecureStorage, LocalSecureStorage, SecureStorage, LocalSecureStorage, LocalSecureStorage

### Community 15 - "Component 15"
Cohesion: 0.13
Nodes (9): sentinel_hybrid_rekey(), sentinel_hybrid_sign(), sentinel_hybrid_sign_v2(), sentinel_hybrid_verify(), sentinel_hybrid_verify_v2(), sentinel_revoke_device(), signPayload(), verifyPayload() (+1 more)

### Community 17 - "Component 17"
Cohesion: 0.18
Nodes (10): AndroidLocalHandoffProvider, createDefaultLocalHandoffProvider(), createDefaultLocalHandoffProvider(), EncryptedHandoffEnvelope, InMemoryHandoffDeviceBus, InMemoryLocalHandoffProvider, InstalledAuraApp, LocalHandoffProvider (+2 more)

### Community 18 - "Component 18"
Cohesion: 0.14
Nodes (5): AuraBackupModule, BackupRestoreResult, BackupSnapshot, EncryptedBackupBlob, generateMessageId()

### Community 19 - "Component 19"
Cohesion: 0.23
Nodes (14): AuraMediaModule, MediaKind, EPISODE, LIVE, MOVIE, MUSIC_VIDEO, MediaLibraryRequest, MediaLibraryResponse (+6 more)

### Community 20 - "Component 20"
Cohesion: 0.18
Nodes (6): AuraSecurityException, PairingEngine, ActiveHostSession, PendingHandover, PairingSession, currentTimeMillis()

### Community 21 - "Component 21"
Cohesion: 0.19
Nodes (4): epochSession, keyEpoch, RecordClient, recordTransport

### Community 23 - "Component 23"
Cohesion: 0.25
Nodes (8): ConnectedPeer, DeviceInfo, NodeEndpoint, NodeRole, CLIENT, CORE, SPEAKER, PairedPeer

### Community 24 - "Component 24"
Cohesion: 0.28
Nodes (8): AuraSyncModule, ProfileBundle, PullBundleRequest, PullBundleResponse, PushBundleAck, SyncedArtist, SyncedPlaylist, SyncedTrackRef

### Community 25 - "Component 25"
Cohesion: 0.12
Nodes (6): SystemHelloPayload, SessionState, Connected, Disconnected, Discovering, Pairing

### Community 26 - "Component 26"
Cohesion: 0.11
Nodes (16): AuraLanguage, DA, DE, EN, ES, FR, JA, KO (+8 more)

### Community 27 - "Component 27"
Cohesion: 0.11
Nodes (18): RemoteKey, BACK, DOWN, FORWARD, HOME, LEFT, MENU, MUTE (+10 more)

### Community 28 - "Component 28"
Cohesion: 0.24
Nodes (4): DeviceRegistry, deviceState, issueDeviceCertificate(), supportedDevicePublicKey()

### Community 29 - "Component 29"
Cohesion: 0.13
Nodes (10): GuardKeyError, invalidRequest, unavailable, privateKey(), run(), hex(), record(), CryptoKit (+2 more)

### Community 31 - "Component 31"
Cohesion: 0.12
Nodes (7): command, CodePairedIdentity, VerifyPairingCode(), DeviceHTTP, loopbackDialTarget(), TestLoopbackDialKeepsPinnedTLSIdentity(), TestLoopbackDialRejectsRemoteAndInvalidTargets()

### Community 32 - "Component 32"
Cohesion: 0.33
Nodes (10): P256PairingProof, BeginQRPairing(), newQRPairing(), p256PairingDigest(), signP256Pairing(), pairingMessage(), SignPairing(), PairingOffer (+2 more)

### Community 33 - "Component 33"
Cohesion: 0.23
Nodes (7): AuraRemoteModule, RemoteInputEvent, Key, Text, RemoteKeyCommand, RemoteTextCommand, AuraModule

### Community 36 - "Component 36"
Cohesion: 0.28
Nodes (3): DesktopCoreBroker, Endpoint, Request

### Community 38 - "Component 38"
Cohesion: 0.29
Nodes (5): AuraApp, Amp, Box, SharedCoreProfileStore, SharedCoreProfileTest

### Community 39 - "Component 39"
Cohesion: 0.19
Nodes (4): AuraGuardProcess, parseObject(), toJson(), toValue()

### Community 42 - "Component 42"
Cohesion: 0.42
Nodes (7): AuraMusicModule, MusicAlbum, MusicLibraryRequest, MusicLibraryResponse, MusicStreamDescriptor, MusicStreamRequest, MusicTrack

### Community 44 - "Component 44"
Cohesion: 0.29
Nodes (3): createDefaultLocalHandoffProvider(), JvmLocalHandoffProvider, JvmLocalHandoffTest

### Community 45 - "Component 45"
Cohesion: 0.24
Nodes (4): signingChannel, main(), readLine(), run()

### Community 46 - "Component 46"
Cohesion: 0.33
Nodes (8): epochSessionFromTLS(), newEpochSession(), TestEpochHandoff(), TestEpochRejectsUnauthenticatedTransport(), OpenRecordTransport(), ServeRecordTransport(), ServeRecordTransportForDevice(), startRecordTransport()

## Knowledge Gaps
- **93 isolated node(s):** `Amp`, `Box`, `LOCAL_LAN`, `DIRECT_AURACORE`, `OFFLINE` (+88 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 240 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **17 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `AuraSnapshot` connect `Local Handoff & Crypto` to `Component 10`, `Component 43`, `Component 44`, `Component 17`, `Component 22`, `Component 23`, `Component 24`, `Component 25`?**
  _High betweenness centrality (0.066) - this node is a cross-community bridge._
- **Are the 5 inferred relationships involving `AuraConnectNode` (e.g. with `.pushTriggeredPairingPromptLinksDesktopAndPhoneDirectly()` and `.runFullMeshScenario()`) actually correct?**
  _`AuraConnectNode` has 5 INFERRED edges - model-reasoned connections that need verification._
- **What connects `Amp`, `Box`, `LOCAL_LAN` to the rest of the system?**
  _93 weakly-connected nodes found - possible missing edges._
- **Should `AuraGuard Client Core` be split into smaller, more focused modules?**
  _Cohesion score 0.052608311229000886 - nodes in this community are weakly interconnected._
- **Why does `NodeEndpoint` connect `Component 23` to `AuraPlay & Media Envelopes`, `Encrypted Channel Transport`, `Aura Identity & Status`, `AuraConnect Node Core`, `Platform & State Flow Management`, `Node Discovery Provider`, `Component 13`, `Component 19`, `Component 20`, `Component 25`?**
  _High betweenness centrality (0.065) - this node is a cross-community bridge._
- **Should `AuraPlay & Media Envelopes` be split into smaller, more focused modules?**
  _Cohesion score 0.05070028011204482 - nodes in this community are weakly interconnected._
- **Why does `Envelope` connect `Encrypted Channel Transport` to `AuraPlay & Media Envelopes`, `Component 33`, `Component 34`, `AuraConnect Node Core`, `Local Handoff & Crypto`, `Component 42`, `Component 18`, `Component 19`, `Component 24`, `Component 25`?**
  _High betweenness centrality (0.056) - this node is a cross-community bridge._