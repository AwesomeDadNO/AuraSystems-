# Definition of Done — Mandatory Product Acceptance Policy

A feature is not complete merely because its source code exists or the application builds successfully.

Completion requires:

1. Production implementation.
2. Integration into the actual application.
3. A reachable user-facing entry point where applicable.
4. Real functionality and real provider data.
5. Relevant regression tests.
6. Runtime verification.
7. A uniquely versioned delivery artifact.
8. Explicit documentation of remaining limitations.

For visual features, provide actual runtime screenshots.

For interactive features, verify the complete user interaction.

For external integrations, verify authorized provider access.

For synchronization, verify actual state convergence and idempotency.

Never silently omit requested features.

Never report an entire phase as complete when only a subset has been implemented.

Never substitute demo data for requested production functionality.

Never reuse a release version or build identifier for different delivered binaries.

Physical acceptance by the product owner is separate from automated verification.

The product, not the completion report, is the deliverable.

# Release artifacts

Save completed Aura app installers and release packages in `AuraReleases/<AppName>/` at the repository root. Include platform, channel, and version or build number in each filename. Preserve previous builds and update `AuraReleases/README.md` with the latest verified package and installation status for each platform. Return links to the files in `AuraReleases` when handing off a build.

# Mandatory Changelog and Git Workflow

These rules apply to all projects within Aura Systems, including current and future applications, services, libraries, and shared components.

## Project Continuity

Before modifying production code, every development session MUST review:

1. `AGENTS.md` (this file)
2. `STATUS.md`
3. `ROADMAP.md` (and `ROADMAP-V1.md` where applicable)
4. `CHANGELOG.md` (and component changelogs such as `AuraServer/CHANGELOG.md`)
5. `DESIGN_SYSTEM.md` (for AuraWeb frontend UI standards)

Project knowledge belongs to Aura Systems, not to an individual AI provider.

## Changelog Requirements

Before every Git push, the development agent MUST update the relevant `CHANGELOG.md`.

- Follow [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
- Maintain an `## [Unreleased]` section for changes not yet included in an official release.
- Categorize every relevant change under:
  - `### Added` — New functionality.
  - `### Changed` — Improvements and behavioral changes.
  - `### Fixed` — Bug fixes.
  - `### Security` — Security improvements and vulnerability fixes.
  - `### Deprecated` — Functionality scheduled for removal.
  - `### Removed` — Removed functionality.
- Every entry MUST describe:
  - What changed.
  - Why it changed.
  - Which components are affected.
  - Any compatibility implications.
  - Any migration requirements.
  - Relevant verification status (never invent changes, test results, or completed functionality).
- NEVER include credentials, tokens, private keys, or sensitive household information.

## Git Workflow (Pre-Push Checklist)

Before pushing any changes:

1. Review the Git diff.
2. Update `CHANGELOG.md`.
3. Update `STATUS.md`.
4. Update affected architecture and protocol documentation.
5. Run all relevant formatting, linting, build, and test checks.
6. Review changes for security and compatibility issues.
7. Commit source code and documentation together.
8. Push the dedicated feature branch.
9. Create or update the pull request.
10. Report the branch, commit hash, changelog summary, test results, and remaining blockers.

Do NOT merge directly into `main`.

## Release Management

When preparing an official release:

- Move relevant entries from `## [Unreleased]` into the new version section with the release date.
- Generate release notes from `CHANGELOG.md`.
- Document breaking changes and migration requirements.
- Create a corresponding Git version tag only when authorized.

## Automated Enforcement

CI validation (`scripts/verify-changelog.sh` and `.github/workflows/changelog-and-ci.yml`) enforces that pull requests and feature-branch pushes modifying production code include an appropriate `CHANGELOG.md` update. Documentation-only changes and explicitly labeled exceptions (`skip-changelog` PR label) are exempted. Development agents MUST NOT bypass this validation.

# Token Efficiency Policy

These rules apply across all Aura Systems applications, services, libraries, and shared components:

- Prefer `batch_search` over repeated shell searches.
- Batch independent tool calls whenever possible.
- Use `run_checks` compact mode by default; retrieve full build output only when diagnosing failures.
- Use `quick_outline` before reading large source files and `read_slices` for targeted code inspection.
- Avoid standalone progress and focus updates.
- Do not repeat approved implementation plans.
- Use Graphify (`graphify-out/`) with targeted queries and limited output (200–800 initial token budget; expand only when necessary), without regenerating the graph or scanning the entire repository.
- Preserve full Design Lock, security, testing, and release requirements; never reduce security, test coverage, or implementation quality to save tokens.
- Run complete quality gates before committing and pushing.
- Keep final delivery reports concise and evidence-based.
