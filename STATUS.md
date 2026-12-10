# Status

## AuraBox Smart Playback and TV preview

- Feature branch based on `main` at `69c77deb`. The AuraAmp integration checkout is separate.
- TV layout checkpoint build 104 assembled and verified against the previous TV preview signing certificate.
- Eight focused Smart Playback tests passed against compiled shared code. The shared Gradle test suite is blocked by the syntax error in the base revision's `TailnetHelperTest.kt`. The TV suite exposes a baseline mismatch between the AuraCore profile-state route and the test's snapshot assertion.
- Physical TV verification remains pending, including overflow with live plugin changes, menu and content focus restoration, HDR playback, and 720p, 1080p, and 2160p checks. The build host has no configured Android emulator.
- Follow-up feature status is recorded in [the AuraBox roadmap](AuraBox/docs/SMART_PLAYBACK_ROADMAP.md).
