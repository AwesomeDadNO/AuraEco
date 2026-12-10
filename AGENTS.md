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
