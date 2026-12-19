# Progress

Status key: `[ ]` todo · `[~]` in progress · `[x]` done

## Phase 0 — Repository & foundations (branch `phase-0-foundations`)

Acceptance (SPEC §5): clean clone → `./gradlew build` passes; CI green; empty app launches.

- [x] 0.1 Gradle wrapper, settings, version catalog (`gradle/libs.versions.toml`), root build config
- [x] 0.2 Module skeleton (all modules below, empty but compiling, SPDX headers)
- [x] 0.3 `ktlint` + `detekt` configured and clean across all modules
- [x] 0.4 `/app`: Hilt, Compose (Material 3), single activity, empty screen, Room wired (empty DB), min SDK 29
- [x] 0.5 Unit test setup (JUnit5/kotlin.test) with one smoke test in `core/model`; `./gradlew build` green
- [x] 0.6 Licensing: root `LICENSE` (GPL-3.0), `sdk/LICENSE` (MPL-2.0), SPDX header check (done in 0.1), `docs/dependencies.md`
- [x] 0.7 `README.md`, `CONTRIBUTING.md` (DCO, side-by-side clone with `tether-registry`)
- [x] 0.8 `docs/adr/0001-architecture.md`
- [x] 0.9 GitHub Actions CI (build, ktlint, detekt, tests on push/PR) — written; **unverified until it runs on GitHub (needs a push)**
- [x] 0.10 Verify: fresh clone builds; app installs/launches (emulator or device)
- [x] 0.11 `CHANGELOG.md` (Keep a Changelog) for Phase 0
- [x] 0.R Registry repo skeleton (`../tether-registry`, separate commits): README, `LICENSE` (CC-BY-SA-4.0, profiles), `LICENSE-transforms` (MPL-2.0), `games/` and `transforms/` placeholders, CONTRIBUTING pointer

Phase 0 complete: CI green on `phase-0-foundations`; merged to `main` and tagged `v0.1.0`.
