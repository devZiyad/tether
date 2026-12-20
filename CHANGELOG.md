# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). Phase `N` is released as `v0.N.0`.

## [Unreleased]

## [0.2.0] - 2026-12-20

Phase 1 — Local save library.

### Added

- Granted-folder management through the Storage Access Framework, with separate guidance for Android 10 and 11+.
- Library of games found in granted folders. Runner layouts are **registry data** (runner profiles, ADR 0004):
  a generic matcher applies a profile's rules, so there is no runner-specific code. Peanuts Native and RetroArch
  are the first two profiles. Matching by ROM SHA-1, Switch title ID and registry path hints; unmatched content is
  kept as local games.
- Runner profile JSON Schema, semantic validation and `build-index` / `check-index` commands in `:registry-schema`;
  a registry built from a pinned tether-registry commit is bundled in the app, and CI fails if it drifts.
- Lock rules in runner profiles: a declared lock file is shown on the game and confirmed (or refused) before a
  restore. The Peanuts Native profile does not use one: its `.lock` files exist while the game is closed (ADR 0004).
- Game screen with save locations, file list, snapshot history, "Snapshot now", pin and byte-exact restore that
  always snapshots the current state first and rolls back on failure.
- Manual "add a game" and a Registry screen (offline-first, update on demand, configurable URL).
- `:core:saf`, `:registry-schema` (JSON Schema + validator CLI), registry client and Room schema v1.
- ADR 0002 (storage layering and SAF), ADR 0003 (registry schema ownership, pinned-tag CI) and ADR 0004
  (data-driven runner profiles; RE2/J for every registry regex).

### Changed

- `:core:storage` is now plain JVM; Android access moved to the new `:core:saf` adapter.
- Granted folders are bound to a runner profile, ROMs or Other (replaces the fixed folder roles).

### Security

- Every regular expression that comes from the registry (rules, templates, globs) runs on RE2/J (linear time), so a
  community profile cannot cause catastrophic backtracking. The validator rejects patterns RE2/J cannot compile.

## [0.1.0] - 2026-12-20

Phase 0 — Repository & foundations.

### Added

- Gradle multi-module skeleton following SPEC section 3, with a version catalog and `build-logic` convention
  plugins. Gradle 9.7.1, Kotlin 2.5, AGP 9.5, Gradle daemon pinned to JDK 17.
- Empty single-activity Jetpack Compose (Material 3) app shell with Hilt, min SDK 29.
- Room database baseline with a clearly marked placeholder entity (replaced in Phase 1) and schema export.
- ktlint, detekt, an SPDX header check and a JUnit 5 unit-test setup, all run by `./gradlew build`.
- GitHub Actions CI running build, lint and tests on every push and pull request.
- GPL-3.0-or-later `LICENSE`, MPL-2.0 `sdk/LICENSE` and `sdk-sample/LICENSE`, `docs/dependencies.md`, `README.md`,
  `CONTRIBUTING.md` (DCO sign-off, side-by-side clone with `tether-registry`) and
  `docs/adr/0001-architecture.md`.

[Unreleased]: https://github.com/devZiyad/tether/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/devZiyad/tether/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/devZiyad/tether/releases/tag/v0.1.0
