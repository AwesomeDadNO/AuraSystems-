# Status

## AuraBox Smart Playback and TV preview

- Feature branch based on `main` at `69c77deb`. The AuraAmp integration checkout is separate.
- TV layout checkpoint build 104 and the three build 106 installers were packaged and verified. The TV and mobile build 106 certificates match their previous preview channels. The macOS image verifies and contains an ARM64 app with local ad hoc signing.
- Eight focused Smart Playback tests passed against compiled shared code. The shared Gradle test suite is blocked by the syntax error in the base revision's `TailnetHelperTest.kt`. The TV suite exposes a baseline mismatch between the AuraCore profile-state route and the test's snapshot assertion.
- Android mobile debug lint, both Android preview vital lint checks, and iPad ARM64 compilation completed. Full TV debug lint is blocked by an undeclared dependency on the generated TV unit-test sources.
- Physical TV verification remains pending, including overflow with live plugin changes, menu and content focus restoration, HDR playback, and 720p, 1080p, and 2160p checks. The build host has no configured Android emulator.
- Follow-up feature status is recorded in [the AuraBox roadmap](AuraBox/docs/SMART_PLAYBACK_ROADMAP.md).
