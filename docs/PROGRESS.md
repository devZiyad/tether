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

## Phase 1 — Local save library (branch `phase-1-save-library`, both repos)

Status: plan approved; in progress.

Acceptance (SPEC §5): with a real RetroArch saves folder and a Peanuts Native saves folder granted, games appear
correctly matched; snapshot → modify file → restore works and is byte-exact (verified by test).

- [x] 1.1 `:core:model`: domain types (Game, Identity, SaveLocation, SaveFile, SnapshotManifest), glob matcher, kotlinx.serialization manifest JSON; unit tests
- [x] 1.2 `:core:storage` (made plain JVM): `SaveTree` abstraction, canonical save-set hashing (sorted paths + SHA-256); unit tests
- [x] 1.3 `:core:storage`: content-addressed snapshot store (`objects/`, `sets/`), dedup, pinning, retention (last N=20, never drop pinned/sync-base), object GC; unit tests
- [x] 1.4 `:core:storage`: restore engine (pre-restore snapshot, write, verify hash, rollback on failure); byte-exactness + fault-injection unit tests
- [x] 1.5 `:registry-schema`: game-profile JSON Schema + validator CLI (`validate <dir>`), synthetic valid/invalid fixtures; unit tests
- [x] 1.6 `:core:registry`: profile/index models, strict parser, identity index, bundled (empty) registry, fetch/cache/update over OkHttp; tests with a fake HTTP server
- [x] 1.7 `:core:registry`: matcher/scanner (RetroArch basename + ROM SHA-1, Peanuts Native title-ID folders, registry `locations` hints for other runners); synthetic-fixture tests
- [x] 1.8 `:core:data`: Room schema (replaces placeholder), DAOs, repositories, schema export; instrumented DAO tests
- [x] 1.9 `:core:saf` (new Android module): `SafSaveTree`, fast tree listing via `DocumentsContract`, persisted-permission manager, API 29 vs 30+ folder policy; instrumented tests against a test `DocumentsProvider`
- [x] 1.10 `:app`: navigation + Folders/onboarding screen (grant, role, list, revoke)
- [x] 1.11 `:app`: scan orchestration + Library screen (grid/list, size, last modified, status badge, empty state)
- [x] 1.12 `:app`: Game screen (identities, locations, files, total size, snapshot history, Snapshot now, Restore, pin)
- [x] 1.13 `:app`: manual add game + Registry settings screen (version, update now)
- [x] 1.14 `tether-registry`: GitHub Actions workflow validating `games/` on every push/PR; README/CONTRIBUTING updates
- [x] 1.15 Docs: ADR 0002 (storage layering + SAF), ADR 0003 (registry schema ownership), `docs/dependencies.md`, README, CHANGELOG
- [x] 1.15a Design correction: data-driven runner profiles (matcher, folder bindings, lock UX, RE2/J everywhere), ADR 0004, SPEC section 2/4
- [x] 1.15b `:registry-schema`: runner schema + semantic validation, `build-index`/`check-index`, bundled registry + drift check (test + CI job)
- [x] 1.15c `tether-registry`: `runners/peanuts-native.json`, `runners/retroarch.json`, `games/mario-kart-8-deluxe.json`, `games/hollow-knight.json`
- [ ] 1.16 Device acceptance: instrumented byte-exact restore test on device + real-folder matching (needs maintainer's folders), API 29 coverage (see plan)

### Follow-ups (not in Phase 1)

- **Real "in use" detection** belongs to Phase 2 session detection (`UsageStatsManager` on the runner app), not to
  lock-file presence: Peanuts Native's `.lock` files exist while the game is closed (ADR 0004). Use it to warn
  before restoring or syncing while the runner app is in the foreground.

- **Auto-detect the runner when adding a folder.** After the user picks a folder, dry-run every runner profile's
  rules against its contents (using the generic `RunnerMatcher`, nothing persisted), rank the profiles by how many
  units/files they match, pre-select the best one in the runner dialog, and let the user confirm or change it.
  This also **reverses the Add folder flow**: 1) pick the folder in the system picker, 2) Tether dry-runs all
  runner profiles against its contents and pre-selects the best match, 3) the user confirms, picks another
  runner, or chooses "Other". The current runner-first order goes away (the picker can no longer open at a
  runner's `suggestedFolder`, so decide what that field is still used for). The current runner-first flow stays
  as is for the Phase 1 acceptance test.
  Must stay data-driven: no runner-specific code, only the registry's runner profiles. Decide how to handle ties
  and "no match" (fall back to the current manual choice), and cap the cost of the dry run on large folders.

- **Zipped ROMs in RetroArch setups.** Phase 1 only hashes plain ROM files; a save whose ROM is a `.zip`/`.7z`
  is shown as an unmatched game with a note (`RetroArchScanner`). A `.zip` central directory stores a CRC32 per
  entry, so zipped ROMs could be matched against registry `romCrc32` identities without extracting anything
  (the registry schema would need a CRC32 identity; SPEC section 2 already lists CRC32). Revisit after Phase 1.
