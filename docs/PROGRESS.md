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
- [x] 1.16 Device acceptance: instrumented byte-exact restore test on device + real-folder matching (needs maintainer's folders), API 29 coverage (see plan)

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

## Phase 2 — Session-aware sync (branch `phase-2-sync`)

Protocol decision (ADR 0005): **per-device heads, parent graph, no server atomics.** The compat probe (2.1) showed
that the maintainer's `rclone serve webdav` ignores `If-Match` / `If-None-Match`, so SPEC's single `head.json` with
compare-and-set cannot work there.

- [x] 2.1 WebDAV conditional-write compat probe + `webdavCompat` task. Result: conditional writes **not** honoured
      (ETags are fine) → fallback chosen
- [x] 2.1a Protocol decision recorded: SPEC section 1 ("Who Tether serves"), 2 (frontier rules), 3 (remote layout),
      Phase 2 Backend bullet; ADR 0005
- [x] 2.2 `:core:model` manifest `parents` (+ new snapshot reasons); `:core:sync` `Backend` interface and model,
      `InMemoryBackend`, fault-injecting backend, shared Backend contract tests
- [x] 2.3 Parent graph + frontier computation (retired devices, pending/incomplete handling); tests
- [x] 2.4 Sync decision function (SPEC section 2 table); table tests, incl. "resolving collapses the frontier"
      for 2 and 3 diverged devices
- [x] 2.5 `SyncEngine`: push, pull, conflict resolution via merge snapshot (frontier collapses, test); snapshot-before-
      overwrite invariant; interrupted-push tests (a mutation that publishes the head before the upload is caught by
      3 tests)
- [x] 2.6 `:backend:webdav`: client (PROPFIND/MKCOL/PUT/GET) implementing `Backend`; the shared `BackendContract` plus
      WebDAV-specific tests (partial upload, interrupted head write, junk heads, path safety, auth, no host in errors)
      against the in-process server. `hasObject` now takes the size so a half-uploaded blob counts as absent. Objects
      live in a shared `objects/<sha256>` (SPEC §3 corrected).
- [x] 2.7 Room v1→v2 migration: `sync_state` (base snapshot id + setHash), `sync_log`, `play_session`, `device`.
      `MIGRATION_1_2` is registered through `addTetherMigrations()` (never destructive). Migration tests (API 29
      emulator, 3 passing): v1 rows survive, the migrated schema equals `2.json`, deleting a game removes its
      `sync_state` but keeps its log lines, the new DAOs work through Room.
- [x] 2.8 Keystore credential vault, Settings screen (server, device name, "Test server", retire device); cleartext only
      for private addresses (IPv4 RFC1918, IPv6 fc00::/7 and fe80::/10, `.local`), https otherwise.
      `SecretCipher` (AES-256-GCM, field-bound), `ServerUrlPolicy`, `ServerTester`, `SyncSettingsStore`, `BackendFactory`
      (re-checks the policy on every use), Sync screen under Library → More → Sync. Cleartext is permitted at the
      platform level (Android cannot express CIDR ranges), so the policy is the enforcement; the registry downloader is
      now https-only so that change does not widen it. Vault tests on the API 29 emulator found and fixed a crash on a
      fresh install. Follow-up: retiring a device could offer to keep its unmerged snapshots as local ones.
- [x] 2.9 Registry: runner `packages` field (schema, validator, Peanuts Native package verified on the device);
      registry CI pinned to the exact tether commit SHA until `v0.3.0`.
      Schema, model, duplicate-package rule and tests are in tether (`a874948`). Peanuts Native package
      `dev.nxnative.android.peanuts` confirmed with a read-only `pm list packages` (filtered) on the S23. RetroArch's
      packages are deliberately not listed: not verified on a device. Registry repo (local branch `phase-2-sync`,
      not pushed): profile `ee0d6ab`, CI pinned to tether `a874948` in `6afcd92`; the bundled registry and
      `registry-pin.txt` here point at `6afcd92`. **Push order matters:** tether `phase-2-sync` first (the registry CI
      checks out that commit), then the registry branch. At release, switch the registry pin to `v0.3.0`.
- [x] 2.10 (done: `SessionTracker`/`SessionMonitor`/`PollPolicy` in `:core:session` with 18 JVM tests; UsageStats source,
      `specialUse` foreground service, boot restart, permission flow in the Sync screen; 3 emulator tests found and
      fixed a stop-after-start crash; ADR 0006. Not yet exercised on a real runner: that is acceptance, 2.16.)
      Original scope: `:core:session`: `SessionTracker`, UsageStats source, foreground service (Android 14+ type, Android 15 time
      limits, cheap polling), permission flow; ADR 0006 (incl. per-game attribution comes from the Phase 5 SDK)
- [x] 2.11 `SyncCoordinator`: session triggers, periodic pull, network trigger, "Sync now" per game and global; never
      mid-session. Done: `SyncCoordinator`/`SyncPorts` in `:core:sync` (7 JVM tests: push/pull, runner open is skipped,
      per-runner sync, read-only preview, conflicts held, one failure does not stop others, no server), `SyncEngine.preview`,
      Room-backed `AppSyncPorts` (registry games only; fills `sync_state`/`sync_log`; indexes new snapshots),
      `SessionSyncListener` (attribution only if exactly one game's save changed; 4 emulator tests), WorkManager
      `SyncWorker` (30 min, network constraint, retry when back online), `ForegroundProbe` safety net. **Not yet
      done here:** the "Sync now" buttons and sync status UI come with 2.13.
- [x] 2.12 "Sync then launch" intent (public, documented, guarded to registry packages), Game screen Play button,
      `docs/integration/frontends.md`. Done: `LaunchActivity` (exported, action
      `io.github.devziyad.tether.action.SYNC_THEN_LAUNCH`, extras `GAME_ID` or `LAUNCH_INTENT`), `LaunchPlanner`
      (only packages the registry lists for a runner; URI grants, clip data and selector stripped; 8 emulator tests),
      `LaunchViewModel` (20 s timeout; on failure, conflict or "still uploading" the game is not started until the
      user chooses Start anyway / Try again / Open Tether / Cancel), Play button on the Game screen using the same
      intent, `<queries>` for launcher apps. Not exercised against a real frontend yet (acceptance, 2.16).
- [x] 2.13 UI: sync badge, conflict dialog, sync log screen, playtime in the library. Done: Game screen "Sync"
      card (last result, "Sync now", conflict card), conflict prompt per SPEC §2 (device, time, size, playtime per side;
      Keep this device's / Keep this one / Keep this one and also keep mine), Library badge (Local only / Synced / Needs
      your decision) and local playtime, Sync log screen with "Sync all now" (Sync settings → log). The prompt reads
      remote sides on demand; the resolution logic itself is covered by the engine and coordinator tests. Compose UI
      itself is not covered by automated tests (checked by hand in 2.16).
- [x] 2.14 Playtime log sync (`sessions/<yyyy-mm>/<deviceId>.jsonl`). Done: `SessionLogStore` added to `Backend`
      (in-memory, WebDAV, contract tests on both), `PlaytimeLog` (JSON lines, UTC months, bad lines skipped, summary per
      game / device / unattributed runner), published after every sync batch by rewriting only this device's files
      (unchanged months skipped); a playtime failure is logged and never fails a sync.
- [x] 2.15 Docs: ADR 0005/0006, `docs/dependencies.md`, README, CHANGELOG. Done: ADRs 0005 and 0006 (with the Play
      policy note), WorkManager in `dependencies.md`, README status, CHANGELOG `[Unreleased]` (renamed `0.3.0` at
      release), `docs/sync.md` (user guide), `docs/integration/frontends.md`.
- [x] 2.16 Acceptance, adapted (the Odin 3 Portal is not available yet): device A = the S23 Ultra (real Peanuts
      Native + Hollow Knight), device B = the emulator with a copy of the Hollow Knight save layout. Snapshots were
      taken on both first. `TwoDeviceAcceptanceTest` also covers the scenarios in-process. Passed on the real setup:
      (a) play on A, exit, B pulls and the files match; (b) restore an older snapshot on B, push, Play via Tether on
      A pulls it and the game loads that version; (c) offline edits on both: conflict prompt, "keep both" and "keep
      this one" resolve to one head; (d) a network cut mid-push leaves the heads unchanged and the retry succeeds;
      (e) opening Peanuts directly: detected within ~4 s and a "Newer save on your server" notification, then the
      session-end sync pulls it. Repeat with a real second device: see the follow-ups.

### Handoff (end of Phase 2, for a fresh session)

**Where things stand.** Phase 2 is done and released as `v0.3.0`: `phase-2-sync` was merged to `main` (merge commit
`merge: phase 2 — session-aware sync`) and tagged `v0.3.0` in both repos (`tether`, `tether-registry`); the phase
branches were deleted. The registry's CI pin (`TETHER_REF`) now points at the tether tag `v0.3.0` instead of a commit
SHA. Tags: `v0.1.0`, `v0.2.0`, `v0.3.0`. All tasks 2.1–2.16 are done. 2.16 (acceptance) was run with the S23 Ultra
(device A, real Peanuts Native + Hollow Knight) and the emulator (device B, a copy of the Hollow Knight save layout);
the Odin 3 is a follow-up. Tests (a) to (e) all passed. **Next: Phase 3 (Steam), branch `phase-3-steam`** from `main`;
read `docs/SPEC.md` section 5 first and ask before starting, as for every phase.

**What acceptance found and fixed (all committed):** resolving a conflict from the UI crashed with
`NetworkOnMainThreadException` (sync now always runs on `Dispatchers.IO`); a newer save on the server was only logged,
so a notification was added; idle polling took ~15 s on average to notice a runner (ceiling now 5 s); a service restart
mid-session silently dropped the runner (`onResumed`). Passed on the real devices: (a) play on A, B pulls; (b) restore
on B, push, Play on A pulls the older save and the game loads it; (c) offline edits on both give a conflict prompt,
and both "keep this one" and "keep both" resolve to one head; (d) a network cut mid-push leaves the heads unchanged.

**Still open (needs the user):** nothing blocks Phase 3. Open follow-ups are listed below (the main ones: the status
indicator, a per-game sync switch, the launch template, the Odin 3 repeat, the flaky lint task). Never push `main` or
tags without asking; each release was approved explicitly.

**How to work here.**
- Commit only through `./gradlew build && git commit -s ...` (the `&&` matters: a `;` once committed past a failed
  build). Run `./gradlew ktlintFormat` first. Every commit ends with the `Co-Authored-By` line given by the session.
- `.githooks/pre-push` runs the full build before a push (so every push, including `main` and tags, takes about a
  minute). Enable it once per clone with `git config core.hooksPath .githooks` (done in the maintainer's clone).
- Edit files only with the Edit/Write tools (no python/sed). Instrumented tests wipe Tether's data: on the emulator
  only, unless the user agrees. Emulator: `~/Android/Sdk/emulator/emulator -avd tether-api29 -no-window -gpu
  swiftshader_indirect -memory 2048 -no-snapshot -no-audio`; with a window for UI walkthroughs; always
  `ANDROID_SERIAL=emulator-5554`; `adb -s emulator-5554 emu kill` right after; never alongside a full build.
- Test server: the user's `rclone serve webdav` (credentials only in the gitignored `local.properties` as
  `webdav.test.url/user/password`; never print or commit them). It ignores `If-Match`, hence ADR 0005. After a cut
  connection it may answer HTTP 423 until restarted (follow-up below). Automated tests never use it: they use the
  in-memory backend and the in-process JDK WebDAV server (`TwoDeviceAcceptanceTest`).
- Test phone: the S23. Real saves: only touch them with the user's approval, after Tether snapshots.

**Known quirks.** `lintAnalyzeDebugAndroidTest` occasionally fails once and passes on a re-run (seen twice; follow-up
below). After an app update the session service stays stopped until Tether is opened once (an update-restart receiver
may not be allowed to start a `specialUse` service; check). The acceptance left test data on the user's server
(including a Mario Kart 8 upload, because syncing is per runner) and a test edit in the S23's Hollow Knight save; the
user knows and chose to leave the save as it is. The emulator device was retired in the Sync screen; its old objects
stay on the server (harmless).

**Deferred on purpose (not Phase 2):** see the follow-ups below and in Phase 1: runner-native sync awareness, folder
backend (Syncthing), launch template for opening the game directly, status indicator, auto-detecting the runner,
real "in use" detection, zipped ROMs.

### Bug-fix release v0.3.1 (branch `fix/v0.3.1`)

Four follow-ups from Phase 2 acceptance, fixed before Phase 3 (no features):

- [x] Stale Game screen file list after a sync: `SyncCoordinator.finished` counts finished batches and resolutions; the
      Game screen reads its files on every increment. Tests: coordinator JVM test, `GameViewModelTest` on the emulator.
      (A counter, not the `running` flag: a flag that flips before a collector wakes is never seen. The first version
      used the flag and the emulator test showed it.)
- [x] Manual syncs labelled `SESSION_END`: pushes now record `SESSION_END`, `MANUAL_SYNC` or `AUTO_SYNC` by trigger; the
      history screen names every reason; unknown reasons from newer versions read as `UNKNOWN` (also through WebDAV).
- [x] HTTP 423: `DavClient` retries three times with back-off, then throws `BackendBusyException` (retryable, clear
      message). Tests: temporary lock, permanent lock (heads unchanged), locked download.
- [x] Flaky `lintAnalyzeDebugAndroidTest`: **worked around, 2026-12-20.** It could not be reproduced on demand (3
      forced lint runs, 2 full `build --rerun-tasks`, 2 overlapping builds). The next failure, caught by the pre-push
      hook's `--stacktrace`, showed the cause: lint's own Kotlin analysis (a FIR resolve error, "from RAW_FIR to
      COMPILER_REQUIRED_ANNOTATIONS") crashed while analysing the test source `SyncSettingsStoreTest.kt`. That is a bug
      in the lint tool (AGP 9.5.3, Kotlin 2.5.0), not in our code. Fix: `lint { ignoreTestSources = true }` in the
      `:app` module and in the Android library convention plugin, so lint no longer analyses test sources at all (the
      `lintAnalyzeDebugAndroidTest` and `lintAnalyzeDebugUnitTest` tasks are gone; app sources are still linted).
      Test sources stay covered by the tests, ktlint and detekt. Checked with 3 forced full lint runs and a full build,
      all passing; because the flake was never reproducible on demand, "it holds" is judged by construction (the
      failing task no longer exists), not by run counts. Not tried: a newer AGP, which was not needed. Reopen if a
      lint task fails with the same "Unexpected failure during lint analysis" on a main source.

### Phase 5 design input: port launchers (not scheduled; Phase 3 scope is unchanged)

Port launchers (Recompa, PORTAL, DroidDeck's Recomps tab, Decomp Buddy's catalog) are integration tiers between "the
port adopts the SDK" and "manual setup": `SYNC_THEN_LAUNCH`, a **register port** API, a status query, and a small SDK
client library that delivers them. The full design input, the integration targets, the catalog idea (read at runtime,
never copy GPL data into the CC0 registry), the open questions and the parked `steam_api` shim are in
[`docs/integration/roadmap.md`](integration/roadmap.md). Design it alongside the Phase 5 SDK; it changes nothing in
Phases 3 and 4.

### Follow-ups (not in Phase 2)

- **Per-game sync on/off switch.** Syncing is per runner today, so one game's save in a shared runner folder cannot be
  kept off the server (found in acceptance: Mario Kart 8 uploaded because Hollow Knight shares the Peanuts folder).
  Add a per-game "Sync this game" setting, off by default for games the user has not chosen, and make the sync log
  and the library badge show it.
- **Flaky `lintAnalyzeDebugAndroidTest`: closed** (lint no longer analyses test sources; see "Bug-fix release v0.3.1").

- **Repeat the acceptance with a real second device (Odin 3 Portal).** Phase 2 acceptance used the S23 Ultra as
  device A and the emulator as device B (a copy of the Hollow Knight save layout); the emulator cannot run the game.
- **Open the game directly after sync-then-launch.** Today Play starts the runner (Peanuts Native) and the user
  opens the game by hand. Lead: Peanuts Native supports home-screen shortcuts per game. Investigate (read-only,
  later) which intent a pinned shortcut uses, for example `adb shell dumpsys shortcut` after the user creates one,
  and prefer reusing it over a file `VIEW` intent (Peanuts' `Open` activity takes `VIEW` on a file or content URI,
  but Tether does not know where the game file is). Design it as an **optional runner-profile `launch` template**
  using placeholders such as `{titleId}` (this changes the runner-profile schema and SPEC, so it needs approval
  first). Also consider asking Peanuts Native upstream for a documented launch intent.
- **Always show what Tether is doing (design later).** Players should be able to see its state instead of guessing
  whether to wait, whether something failed, or whether all is fine: for example a short status notification or
  indicator with "checking for newer save…", "up to date", "newer save available", "uploading…" and "sync failed,
  tap for details". Decide where it lives (notification, Library header, quick-settings tile) and how it stays quiet
  when nothing is happening.
- **Runner-native sync awareness.** Optional runner-profile field (for example `"nativeSync": ["webdav", "steamcloud",
  "icloud"]`) and a per-runner setting: *Tether manages* / *runner manages* (Tether only displays and snapshots) /
  *off*, so Tether never fights a runner's own sync (RetroArch has built-in cloud sync).
- **Folder backend.** Tether writes its remote layout into a local folder that the user syncs with Syncthing,
  Nextcloud or similar; no server needed. It uses the same per-device-heads protocol: conflicts are detected from the
  frontier heads, never from single-head base hashes, and Syncthing `.sync-conflict-*` files are ignored and
  reported. The Phase 2 `Backend` interface is designed so this needs only a new implementation, no sync-engine
  changes.

## Phase 3 — Steam Cloud, presence, playtime (branch `phase-3-steam`)

Decisions (maintainer, 2026-12-20; ADR 0007): a separate `SteamSyncEngine` (Steam is not a `Backend`); Steam sync is
per-game opt-in, off by default; QR login first, credentials plus Steam Guard as the fallback; presence only when
started by Tether's Play button or when the runner hosts exactly one presence-enabled game; acceptance on an alt
account in the maintainer's Steam Family that owns Hollow Knight by family sharing. Real Steam logins only with the
maintainer's approval, each time. Automated tests never use a real account.

Acceptance (SPEC §5): a save pushed from Android appears in Steam Cloud and loads on PC (a game whose formats match
natively); presence is visible to a friend account during a session.

- [x] 3.0 Offline spike (no Steam connection): JavaSteam 1.8.0 resolves from Maven Central, all licenses permissive
      (`docs/dependencies.md`); dexes at minSdk 29; `SteamSpikeSmokeTest` passes on the API 29 emulator; API surface
      for auth, Cloud, licenses (incl. `Borrowed`), presence and revoke read from the sources. Cost: debug APK +23 MB.
      The spike tasks (`spikeLicenses`, `spikeInspect`, `spikeSource`, `spikeParentLicenses`) and the smoke test stay
      until 3.3 replaces them.
- [x] 3.1 ADR 0007 and the SPEC §2/§3/Phase 3 wording (single-state remotes, platform handling, family sharing)
- [x] 3.2 `SyncRunner` interface extracted from `SyncEngine` (the coordinator depends on it; `SyncRunnerSeamTest`);
      Room v3 adds `steam_account`, `steam_game` (per-game `cloudSync` and `presence`, both off when there is no
      row) and `steam_sync_state` (change number plus file-set hash) as new tables, so no existing table changes.
      Migration tests pass on the emulator (16 tests in `:core:data`)
- [x] 3.3 `:backend:steam` module setup; `SteamCloudPort` (the cloud half of the planned `SteamClientPort`; login and
      licenses join it in 3.6/3.7) plus a test fake; `CloudMapping` (root must match exactly, glob match, unsafe names
      such as `..` never map) and `SteamHashes` (SHA-1, and a pinned canonical set hash over SHA-1 values). The spike
      Gradle tasks are gone. JavaSteam leaves the module until the adapter (3.5); `SteamSpikeSmokeTest` stays and now
      gets JavaSteam through `androidTestImplementation`
- [x] 3.4 `SteamSyncEngine` (a `SyncRunner`) with the pure `SteamDecider` table. Tested against the fake cloud: every
      table row, snapshot before overwriting either side (new reasons `PRE_OVERWRITE_REMOTE` and `REMOTE_COPY`), an
      upload cut mid-batch leaves Steam and the base unchanged, a change-number move between the decision and the
      write (new wait reason `REMOTE_CHANGED`), a pending remote operation, an incomplete listing, a damaged
      download, files outside the game's mapping untouched, platform flags kept on overwrite, and the three conflict
      resolutions (a choice about an older Steam state is not applied). Preview writes nothing.
      Decisions worth knowing: an empty side never overwrites a non-empty one (an emptied cloud is refilled from the
      phone, an emptied folder is refilled from Steam); "keep both" keeps the local copy as a pinned local snapshot
      because Steam has no place for it. Not wired into the app yet (3.8)
- [x] 3.5 JavaSteam cloud adapter: change list, download, upload batch. **Update 2026-12-21: it has now run against
      Steam** (the alt account, real phone and PC): QR login, license list, cloud listing, **download** (with the
      unzip fix) and **upload** (V3, V4) all passed; the sentences below are the state before that and are kept as
      history. Still not run: removal (refused in code), revoke (V7), presence (V9), the password path, and the new
      token renewal. *History:* **written and compiled, not run against Steam** (`JavaSteamServices`, `JavaSteamAuth`, `JavaSteamCloud`, `JavaSteamLibrary`, `JavaSteamPresence`, over
      `SteamLink`, which connects, logs on, works and logs off; JavaSteam 1.8.0 and protobuf-java are `implementation`
      of `:backend:steam`; bound in `SyncModule.steamServices()`). What each part rests on: **QR login** (reconnects
      and polls the same session when Steam drops the connection), **cloud listing**, **license list** and **package to
      apps** follow what the read-only session exercised. **Unverified, so written defensively:** the password and
      Steam Guard path; extracting the SteamID64 from the refresh token's `sub` claim; **download**, which accepts the
      bytes only if their SHA-1 equals the one Steam listed (so an unknown encoding fails loudly instead of ever
      reaching a save folder); **presence** (games-played message, playing-session-state callback). **Deliberately
      not enabled:** **upload** (`apply` refuses, waiting for V3 and V4: a write to someone's Steam Cloud on a guess
      is not acceptable), **revoke** on sign-out (JavaSteam has no call, V7: the sign-out screen says to remove the
      device in Steam), and reading `quota`/`maxnumfiles` into `CloudLimits` (the app passes none yet). Only
      `steamIdOf` has a unit test; everything else needs the real session of 3.11. The read-only session on the alt account is
      done (2026-12-20): V1, V2 and V8 are resolved and V3 and V6 partly (ADR 0007, "Results of the read-only
      session"). **Still open: V4** (does an upload need the auth session's `clientID`) and the V3 write test, both of
      which need a write on the alt account and the maintainer's approval. Done against the fake: a push beyond the
      app's quota or file count is refused (`CloudLimits`, `WaitReason.CLOUD_FULL`; the test game's definition lists
      10,000,000 bytes and 16 files, counted over all of the app's cloud files), 3 tests. The adapter must read both
      numbers from the app info
- [x] 3.6 Login: QR, credentials plus Steam Guard, token vault, sign-out with revoke, disclosure screen.
      **Update 2026-12-21:** the JavaSteam `SteamAuthPort`, the Keystore vault and the login, disclosure and sign-out
      screens exist and the QR login works on a real phone (the "Left" list below is history). **Open:** the password
      and Steam Guard path (untested), revoke on sign-out (V7: tested last, with the alt account, because it ends the
      session) and the saved sign-in that lapsed (V6, renewal built, see ADR 0007). *History.* **Done against fakes:** `SteamAuthPort` (QR and password sign-in, Steam Guard prompts, revoke) and
      `SteamTokenVault`; `SteamLoginController`, the login state machine (QR with redraw on refresh, guard code
      prompts incl. a wrong code and a mobile-app approval, cancel, failures as reasons, sign-out that revokes and
      still forgets the token locally when the revoke fails, restore); `QrMatrix` (ZXing core 3.5.3, Apache-2.0,
      recorded in `docs/dependencies.md`; round-trip tested). 17 tests, nothing real.
      **Left:** the JavaSteam implementation of `SteamAuthPort`, which must show the QR within seconds, reconnect and
      keep polling the same QR session when Steam drops the connection (after ~60 s unauthenticated), and answer
      the revoke (written with the adapter, below); the Keystore-backed `SteamTokenVault`, the login, disclosure and
      sign-out screens and the Hilt wiring (they need the app to depend on `:backend:steam` again, so they come with
      3.8); and the real tests of V5 to V7, which need a real session (3.11)
- [x] 3.7 Ownership rules, including borrowed licenses (V8): `SteamOwnership` / `SteamAccess` (owned, borrowed,
      not owned) from licenses plus the apps each package grants, with the `RegionRestrictionExpired` decision (ADR 0007)
      and `presenceAllowed` (owned only, until V9). 9 tests on the flag sets seen in the real session. **The "On
      Steam" / "On Steam (family sharing)" badge itself is wired in 3.8**: it needs the license data, which exists
      only once login (3.6) and the adapter's read side (3.5) are in, so there is nothing to show before that.
- [x] Rule change (maintainer, 2026-12-20): **local deletions never propagate to a remote.** Steam: a push sends
      uploads only, a missing local file is pulled back, `SteamSyncEngine.deleteFromCloud` is the only way to remove a
      cloud file (snapshot first, only the game's own files). WebDAV: before this, a file deleted locally was
      published as a new snapshot without it and other devices then deleted it locally (the old snapshot stayed on
      the server, and a pre-restore snapshot kept the local copy); now a deletion-only change is pulled back and a
      push keeps the head's missing files (`SyncDecider`, `LocalState.files`, `SyncEngine.withRemoteOnlyFiles`).
      "Keep this device's" on a conflict keeps every local file and the remote's files that are missing locally (with
      several conflicting heads the first head in device order wins a path); tested in both engines. The explicit
      delete action and its confirmation dialog are part of 3.8
- [x] 3.8 Cloud sync wiring: per-game opt-in, coordinator, sync log, Steam side of the conflict prompt, and the
      explicit "delete from Steam Cloud" action (confirmation dialog, uses `deleteFromCloud`). Done against fakes:
      the app runs Steam beside WebDAV through `CompositeSyncer` and `SteamSyncPorts`; `SteamVault` keeps the
      session (account, id, auth client id, refresh token) AES-GCM encrypted under the Keystore key and records the
      disclosure acceptance (instrumented `SteamVaultTest`, emulator); the Steam screen (Sync, then "Steam account")
      shows the unofficial-client disclosure before any login, then QR login first, name and password as the
      fallback, Steam Guard prompt, and sign-out with a confirmation; the game page has the "On Steam" badge, the
      off-by-default switch and "Remove files from Steam Cloud…" (pick files, confirm, snapshot first). The real
      connection still returns "unavailable" until the JavaSteam adapter exists. The screens were compiled and the
      vault tested on the emulator, but **the new screens were not yet looked at on a screen**
- [x] 3.8b "Link to Steam Cloud" for manually added games (approved by the maintainer 2026-12-20, needed for 3.11
      because Hollow Knight has no registry `steamCloud` entry). `steam_game` gains nullable `cloudRoot` and
      `cloudFiles` (Room version 4, `MIGRATION_3_4`, `4.json`, two migration tests on the emulator); the pure
      `CloudLinkCheck` (8 tests) classifies a root and patterns against Steam's listing into errors (block saving) and
      warnings ("Save anyway"); the form previews "Will sync / Never touched" and only saves exactly what was
      previewed; `SteamSyncPorts` turns a linked manual game into a config and a unit (the SPEC says only registry
      games sync: this is the one deliberate exception, Steam only, by explicit link); `JavaSteamServices` caches the
      licenses for 10 minutes so game pages do not each cause a Steam logon. **Follow-up after acceptance (not
      blocking):** add `steamCloud` to the registry's hollow-knight profile using only values verified in the
      read-only session (app id, root, `user?.dat`) and mark the format as the PC format, distinct from
      peanuts-native
- [x] 3.9 Presence with the attribution rule; blocked/playing-elsewhere handling; disabled for borrowed games until V9.
      Done against fakes. `PresenceAttribution` (pure), `PresenceController` over a `SteamPresencePort`, and
      `SteamSessionPresence` in the app, hooked into `SessionSyncListener` (start, resume, end) and fed by the Play
      button through `PlayRequests` (2-minute window, used once). Rules as built: only OWNED apps (borrowed and not
      owned are refused); not started if Steam says the account is playing elsewhere; if that appears mid-session
      the controller yields and sends nothing more, not even the final "stopped" message (a games-played message
      while blocked logs the session off); the connection is closed at the end; every failure is swallowed so
      presence can never delay playing or syncing; one connection per session, no polling. The game page has a
      separate presence switch, off by default and disabled unless the account owns the game.
      **Interpretation to confirm:** the spec says presence runs "only when the session was started with Tether's
      Play button for that game, or the runner hosts exactly one presence-enabled game". I read it as: if the Play
      button named a game, that game alone decides (so Play on game A with presence off reports nothing, even if
      game B on the same runner has presence on); the one-enabled-game rule applies only when the runner was opened
      some other way. Tested both ways. The real `SteamPresencePort` is `JavaSteamPresence` (3.5), written but never
      sent to Steam; V9 is still untested. `SteamSessionPresence` also watches the port's blocked-state changes so a
      block that appears mid-session silences the controller
- [x] 3.10 Docs: `docs/steam.md`, README, CHANGELOG, handoff. All four are written and say what the adapter does and
      does not do; everything not proven against Steam is marked unverified. The CHANGELOG "Unreleased" entry is
      re-read once more when 3.11 is done, as for every phase
- [x] **Before the first release that ships Steam** (done 2026-12-21, including the real-Steam check of the minified
      build: 19.9 MB, a logon, a listing and a download worked; see the Handoff): enable R8 and resource shrinking for release, with keep rules for
      JavaSteam and protobuf (reflection), test the release build on the emulator (login screen, a fake-port sync, no
      `ClassNotFound` or `NoSuchMethod` from JavaSteam), and report the resulting APK size against the 66.1 MB
      unminified debug figure (maintainer request, 2026-12-20)
- [x] 3.11 Acceptance (manual, alt account, with approval). **Done 2026-12-21 for the save sync** (Stages 2 and 3
      below: download, upload and PC to Android, all passed on the real phone and PC). **Not done, and shipped as
      documented limits:** the presence check against a friend account and the borrowed-game presence test (V9);
      presence is written but was never sent to Steam. The text below is the plan as written.
      Original scope: manual, alt account, with approval, including the borrowed-game presence test (V9).
      **Game: Hollow Knight, PC port installed through DroidDeck.** Its saves are app-private (corrected 2026-12-22: they
      are in `Android/data`, see v0.4.2 task 7) and the port only has
      per-slot import/export (slots 1 to 4), so the test uses manual export/import through
      `/sdcard/Tether-test/HollowKnight/`. Slot 1 exports as `user1.dat` (64,454 B), which matches the cloud name
      (V1). The cloud also holds `shared.dat` and `user1_1.5.12620.dat`, which the export does not include and Tether
      must never touch.
      - Setup: a manually added game linked to Hollow Knight's Steam Cloud, root
        `%WinAppDataLocalLow%Team Cherry/Hollow Knight/`, file glob `user?.dat` (the glob syntax has no `[1-4]`; do not
        use `*.dat` or `user*.dat`, they match the version file). `GlobScopeTest` guards the scoping.
      - Before any write: compare the exported `user1.dat` with the cloud's current one (size and structure). If the
        format differs, stop and report.
      - Android to PC: push `user1.dat` to the alt's cloud; the alt loads slot 1 on the PC.
      - PC to Android: play on the PC, Tether pulls `user1.dat`, the maintainer imports it into the port, and it
        loads.
      - Every write on the alt needs the maintainer's approval first (this also covers the V3 write test and V4).

### Follow-ups after v0.4.0 (decided by the maintainer, 2026-12-21)

- [~] **Revoke the token on Steam's side at sign-out (V7).** v0.4.0 shipped without it. v0.4.1 has the code, written
      against fakes, and the real test on the alt (2026-12-21) showed it **does not work**: the token's `jti` is not a
      plain number, so nothing can be matched and nothing is revoked. Shipped as a documented limit ("remove the device
      by hand"); see the token revocation investigation below.
- [x] **Warn in the app when a near-match like `user1 (1).dat` is found** in a linked folder (it does not match
      `user?.dat`, so it is ignored silently today). Documented in `docs/steam.md`. Done in v0.4.1 step 1 to 3 below.

#### v0.4.1 plan (branch `fix/v0.4.1`, from `main` at v0.4.0; written 2026-12-21 while the maintainer was away)

Scope: only what can be built and tested against fakes and the emulator. Nothing is merged or tagged; the branch stays
unmerged until the maintainer decides.

- [x] 0. Branch `fix/v0.4.1` from `main`; this plan.
- [x] 1. `NearMatches` (pure, `:backend:steam`): from the local file names of a linked game's folder (unfiltered) and its
      `CloudMapping`, find files that do not match the patterns but would if Android's duplicate suffix (`name (1).ext`)
      were removed. Nothing is changed or synced; 8 JVM tests, including that a file that already matches is never
      reported and that an unsafe path never is.
- [x] 2. Wiring: `AppSyncPorts.allFileNames` lists a game's folder without the pattern filter;
      `SteamSyncPorts.nearMatches`; a warning on the game page's Steam card, read each time the page opens.
      The folder listing moved into `UnfilteredFileNames` (needs only the DB and `FolderAccess`) and has 4 emulator
      tests (API 29, in-memory Room, a fake folder): lists files the patterns hide, feeds `NearMatches`, a revoked
      folder and a location in another format give null. `SteamSyncPorts.nearMatches` itself has 3 emulator tests over
      the real `AppSyncPorts` and an in-memory database (only the folder and Steam are fakes): a linked manual game with
      `user1 (1).dat` is reported, one with proper names and an unlinked game are not. The card itself was checked on
      the maintainer's phone in step 5 (no automated Compose test).
- [x] 3. Docs: `docs/steam.md`, CHANGELOG `[Unreleased]`, this file.
- [x] 4. **V7 against fakes** (the maintainer allowed this while away; the real test in step 5 showed the matching
      rule cannot work): `TokenRevoker` (pure) revokes only the sign-in
      whose id the token's own `jti` claim gives, and only if exactly one listed sign-in has it; otherwise it revokes
      nothing and throws. `SteamTokenRegistry` builds the raw `EnumerateTokens` / `RevokeRefreshToken` requests;
      `JavaSteamAuth.revoke` logs on with the saved token and uses them. Sign-out already forgot the token locally
      and showed "remove the device in Steam" when the revoke fails (tests in `SteamLoginControllerTest`); 7 new JVM
      tests for the revoker. **Never sent to Steam.**
- [x] 5. **Real tests on the phone, PC and alt (2026-12-21, with the maintainer, step by step), then the docs.**
      - *Install:* the `fix/v0.4.1` debug build was installed over the app on the S23 (data kept).
      - *Near-match warning:* with a copy `user1 (1).dat` in `/sdcard/Tether-test/HollowKnight/` the Hollow Knight card
        showed the red "Not synced: "user1 (1).dat" (looks like "user1.dat")…" text; the copy was removed again.
      - *V5:* with the PC client online as the alt, a Tether logon and a full sync did **not** sign the PC client out
        (no "signed out", no "logged in elsewhere"). One observation on one account.
      - *V7:* sign-out logged on fine, but the token's `jti` is 19 characters in 3 `_`-separated parts, not a plain
        number, so the matcher refused: **no list was requested and no revoke was sent**. The fallback worked (token
        deleted locally, the screen said it was not cancelled) and the maintainer removed the device by hand. **This left
        the main app on the S23 signed out of Steam.** Nothing
        is known about Steam's answers to `EnumerateTokens` / `RevokeRefreshToken`.
      - *Changes:* the revoke checks the `jti` first and gives up before connecting (a test needs no network); the
        Steam screen's notice and sign-out card now say that sign-out only deletes the token here and the device must
        be removed in Steam's settings; CHANGELOG, `docs/steam.md` and ADR 0007 record V5 and V7 as above; revoke steps
        are logged to logcat (debug build only, no tokens, ids or names).
- [x] **V5:** does a Tether logon sign out a running PC Steam client. **Answered 2026-12-21: no** (one observation).
- [ ] V9 (presence on a family-shared game) and removing cloud files stay switched off and documented.

#### v0.4.2 plan (branch `fix/v0.4.2`, from `main` at v0.4.1; approved by the maintainer 2026-12-22)

Bug fixes, correct docs and the first signed release. Local commits only: every push, merge, tag, release, phone
change and Steam logon needs the maintainer's approval first.

- [x] 1. Branch `fix/v0.4.2` from `main`; this plan.
- [x] 2. `LaunchActivity` fixes, each with a test that failed before the fix: refuse forwarded intents that would pass on
      file access; survive a start that Android refuses; back off from Steam (throttling, and repeated launch
      requests); handle a second request while a prompt is open.
      - *File access:* `LaunchPlanner` refuses the share, chooser and camera actions, whatever their extras say. A request
        with extras Tether cannot read is refused too (it crashed; found while writing the tests).
      - *Refused start:* `startGame` turns every refusal into a message on the "Not started" screen.
      - *Steam:* `SteamBackoff` (30 min after throttling, 5 min after a taken session, shared by cloud,
        licenses and presence) and `LaunchCooldown` around the Steam coordinator only (a clean answer is used again for
        60 s; 10 s between tries otherwise). The times are our choice, Steam publishes none. Fakes only, no real logon.
      - *Second request:* the latest one wins; one for the same game or runner keeps the running sync.
      - *After the maintainer's review (2026-12-22), each with a test that failed first:* a launch reuses a Steam answer only
        while the local save has the same content, and a launch sync that ends after another sync is not reused (the sync
        after a game closes never used it); the pause is saved, so a restart does not end it, and it is shown on the Steam
        screen and in every refusal; a forwarded intent with anything but plain extras is refused.
      - Checked with the whole instrumented suite on the API 29 emulator (88 tests), not on a phone.
      - **Before the merge:** build and test every commit of this branch in a temporary worktree, and run all instrumented
        tests again on the finished code.
- [x] 3. Version: one source for `versionName`, derived `versionCode = major * 10000 + minor * 100 + patch` (0.4.2 is
      402), and a check that the tag matches in CI and in the pre-push hook. The source is `version.txt`;
      `scripts/check-version-tag.sh` does the check and `scripts/check-version-tag-test.sh` tests it and the hook.
      The CI job has not run yet (nothing is pushed).
- [ ] 3b. Token revocation investigation, listing step only (after 3 and **before 4**, because it must update the app
      already on the phone). Show the maintainer the design and the exact logged fields first. One logon, list only, no
      sign-out and no revoke; debug builds only; log whether a part of the `jti` matches a listed id, which part, and
      whether as decimal or hex, never the values.
      - Design approved 2026-12-22. The code lives only on a local throwaway branch (`throwaway/token-listing`), which is
        **never merged or pushed; this branch must never contain it**.
      - Nothing else may log on to Steam during the run. That build has Steam switched off everywhere else, and the
        diagnostic refuses to start, saying why, while a sync is running or due.
      - A run that fails before it reaches Steam does not use up the single run. Any other repeat needs the maintainer's
        approval.
      - **2026-12-22, S23: refused before contacting Steam, the single run is not used.** The diagnostic was installed over
        Tether (signer checked, data backed up first) and said "nobody is signed in to Steam". Reason: **the v0.4.1
        sign-out test (V7) had left the main app signed out** since 2026-12-21, and nobody checked that before the run.
        The normal build was put back and Tether's data is unchanged.
      - New plan (maintainer, 2026-12-22): do task 4 first, then run the diagnostic in the separate debug app, signed in to the
        alt there by QR, with no save folders, server or games. The main Tether stays signed out of Steam meanwhile. The
        diagnostic checks for a sign-in before anything else.
      - Waiting for the maintainer's approval of the new phone steps.
- [x] 4. Debug builds get the application id suffix `.debug` and their own name, "Tether Debug" (done 2026-12-22, before
      the token run after all: there was no sign-in left to preserve, see 3b). `DebugAppIdentityTest` checks both.
      - `releaseCheck` keeps the real id and the debug key, so it still installs **over** the Tether on the S23.
      - The Tether on the S23 is an older debug-signed build with the real id. Debug builds no longer update it; it
        stays as it is until the fresh install of task 10.
- [ ] 5. Release signing by hand, with a key kept outside the repos. The maintainer runs `keytool`; the password is
      never asked for, stored or logged here.
- [x] 6. (Done 2026-12-22, wording approved by the maintainer.) SPEC and ADRs: session start is a read-only preview with a 20 s grace period (as ADR 0006); `LaunchActivity`
      as an allowed exported component, with its limits; two deferred presence items (visible to a friend, testable with
      an owned game; V9, family sharing); the cloud-delete wording; ADR 0005's `Backend` listing; ADR 0007 V1's
      pattern (`user?.dat`, not `*.dat`; V2 stays, it records Steam's own definition).
- [x] 7. Other docs (done 2026-12-22; nothing here is approved to build):
      - README, `docs/steam.md` and stale entries in this file; "token revocation investigation" without a version;
      - HK: Dual Souls keeps its saves in `Android/data` (listed, and one file copied, through adb only; an ordinary
        app's access and any writing are untested); other ports stay unknown;
      - the Hollow Knight save format findings, as Phase 4 input: recorded under "Phase 4 plan input" below, with the
        **passed load test Switch to PC format** (Dual Souls 1.0.3 on the S23, 2026-12-22) and the three tests that are
        still required before the transform ships;
      - Peanuts cleanup and privileged access: recorded under "Follow-ups found during v0.4.2" below;
      - RomM as two items in `docs/integration/roadmap.md`, section 9.
- [ ] 8. Verify: CHANGELOG, full build, emulator tests, a signed APK installed on the emulator.
- [ ] 9. Release, with approval at each step: merge, tag, push, draft GitHub release, publish.
- [ ] 10. Move the phone to the release build by a fresh install. **Before starting, remind the maintainer to decide on
      the token investigation (3b):** the fresh install forces a new sign-in, so one cycle may cover both. Then sync
      everything, copy Tether's data off the phone, and check for each snapshot whether its manifest and all its files
      are on the server. The uninstall is approved separately. There is no import feature.
- [ ] 11. Merge `main` into `phase-4-transforms`, then fix the file-acquisition paragraph (SPEC) and "All four"
      (roadmap) there. That branch has one more roadmap section, so renumber the RomM section and the links to it.
      **This branch's roadmap wins** (maintainer, 2026-12-23): keep what does not conflict, and show the maintainer what is
      dropped before committing the merge. Expected, from reading the branch on 2026-12-23:
      - *Dropped or rewritten:* "the first SDK audience is open-source frontends and launchers" with its priority list
        (now Necesse, then Celeste; RetroAchievements for ports is out); the SPEC mission paragraph where it promises
        achievements and file acquisition as a present service (the approved vision replaces it); using a vendor's root
        service for privileged access (PServer is ruled out).
      - *Kept:* the modular SDK where Tether holds all credentials; Steam achievements for PC ports, as "later"; the Amber
        ideas for runner profiles and the shared save-location database (stage 2).

#### Follow-ups found during v0.4.2 (nothing here is approved to build)

- [ ] **Peanuts cleanup.** The live Hollow Knight `user1.dat` in Peanuts' folder ends with 29 bytes of our own Phase 2 test
      text, after the JSON. Later: snapshot first, then remove the text, with the maintainer's approval. Until then a
      transform would refuse that file, as it should.
- [ ] **Privileged access to `Android/data`.** Needs an ADR and a change to SPEC principle 5 ("no root, no broad storage
      permission") before any code. The sources were given by the maintainer and are not reviewed.
      - How Cocoon and Amber do it is **unconfirmed**. Likely all-files access on firmware that does not isolate
        `Android/data`. Source for the AYN Thor: <https://github.com/sargunv/handheld-launcher/pull/42>
      - RommDroid Saves uses Shizuku, and root only for `/data/data`: <https://github.com/abduznik/rommdroid-saves>
      - Proposed order: folder access, then all-files access **if a real read probe succeeds**, then Shizuku, then root.
      - On the Odin 3, probe `Android/data` from a normal app with all-files access, not from adb.
      - Decided by the maintainer 2026-12-22 (plan only, still nothing approved to build):
        - **Shizuku through its standard API.** Tether does not build its own ADB service. The access method sits behind
          an interface, so another one can replace it.
        - **Access is decided per game, by a real read test**, never per device or model.
        - **Shizuku is mentioned only when a game needs it**, and always with "keep exporting by hand" as a choice.
      - **PServer: Tether does not use it** (maintainer, 2026-12-23). PServer, on AYN and Retroid stock firmware, is
        reported to run commands as root for any app without checking the caller. Sources, given by the maintainer and not
        reviewed: <https://github.com/The412Banner/Odin3Portal-Tools>, <https://github.com/AurelioB/ClusterTune>
        - Reasons: an update may close it; LineageOS reportedly lacks it; root raises the damage of any path bug; files
          can end up with the wrong owner.
        - Revisit only if a wanted port is confirmed to save in `/data/data`, with its own ADR and the maintainer's
          approval.
        - The order above stays; "root" there means root that the user granted. On the Odin 3, all-files access is probed
          first.
      - **Threat model: firmware where any app can become root** (from the code, 2026-12-23; no attack was tried). There,
        any installed app may read Tether's private data, whether or not Tether uses PServer:
        - *Readable directly:* snapshots, the database (games, play sessions, folder addresses, Steam account name and id,
          sync log) and the server's address. None of these is encrypted by Tether.
        - *Encrypted, but not safe from root:* the Steam sign-in token and the server's user name and password. The
          Keystore key is created as not exportable, but it needs no screen unlock. Root can act as Tether and ask the
          Keystore to decrypt, or read the token from memory while Tether runs. So count both as readable.
        - *What the Steam token gives:* a sign-in without password or Steam Guard code, from another machine too as far as
          we know (not tested). The token in our tests (ADR 0007) had about 210 days left and the audience `client, web,
          renew, derive`, so it is not limited to Steam Cloud and probably also works for Steam's website. Which account
          actions Steam still asks to confirm is not checked.
        - *What it does not give:* the Steam password, which is never stored, or Steam Guard codes.
        - *Signing out in Tether does not cancel a stolen token.* The user has to remove the device in Steam's settings.
        - To weigh in the ADR: a key that needs the screen lock would stop background sync and still not stop root while
          Tether runs. Users are told in `docs/steam.md`, and in the app from v0.4.3 on (see the v0.4.3 list).
- [ ] **Welcome screen**, planned together with privileged access (maintainer, 2026-12-22). Steps: save folder, usage
      access, notifications, server or Steam. Every step can be skipped, and the screen can be opened again from the
      settings. It does not ask for Shizuku: that comes up per game, as above. Added 2026-12-23: an optional step for the
      ROMs folder.
- [ ] **Snapshot storage**, after v0.4.3 and together with the welcome screen (maintainer, 2026-12-22; plan only, not
      approved to build). **It starts with an ADR.**
      - An automatic limit by count **and** total size, with a setting per game. The default count stays 20, and a total
        size limit is added. The registry may suggest a value, the app enforces a safe minimum, and the user's choice
        wins.
      - An optional name and note on a snapshot.
      - Storage inside the app, or in a folder the user picks. Moving between them copies, verifies, then deletes. Logins
        and sync state always stay inside the app.
      - A reinstalled Tether can find and import the snapshots in that folder.
      - Hashes are checked before every restore (already so today: `RestoreEngine` verifies every file of the snapshot
        before it touches the save). A missing or unreadable folder never counts as "snapshots deleted". A folder inside
        a save folder is refused.
      - Pins, names and notes are saved in the snapshot folder too, so an import keeps them (decided 2026-12-22; today
        pins are only in the database).
      - For the ADR: snapshots in a shared folder can be read by other apps.
- [x] **"Remove files from Steam Cloud…" could be pressed although removal is switched off** (it was refused only after
      choosing files and confirming). Done 2026-12-22: the button is disabled and says why (`CloudRemovalButtonTest`).
- [ ] **An unfinished upload by another machine is not detected, and sync does not wait for it.** The engine can wait, but
      `JavaSteamCloud.hasPendingRemoteOperations` always answers "no", because that call was never verified against
      Steam. The documents that claimed otherwise are corrected (2026-12-22). Decided by the maintainer 2026-12-22:
      v0.4.2 only warns next to the Steam Cloud switch (`UnfinishedUploadWarningTest`); the **real fix is planned for
      v0.4.3**, with an approved test on the alt and the maintainer's PC. **Phase 4 waits for it.**
- **Direction (maintainer, 2026-12-22):** no new features until what exists is verified.
- [ ] **Verify the RetroArch profile on the S23**, as an extra part of the v0.4.2 hand test (maintainer, 2026-12-23): a
      freely licensed homebrew game, then save, snapshot, sync, restore. Until it passes, the profile is marked unverified
      in its notes and the registry's README, but it is not switched off for existing users. Found while planning: only
      games with a registry profile sync to a server, so the sync part needs a test profile for that game.
- [ ] After the registry's CC0 change (2026-12-23, branch `docs/cc0-license`) is merged there, move `registry-pin.txt` to it.
      The profiles are the same; until then the app's bundled copy comes from a commit under CC-BY-SA-4.0.
- **New direction (maintainer, 2026-12-23; planned, not approved to build):** vision, stages, order, SDK, library service,
  game files, art and identification are in [`docs/integration/roadmap.md`](integration/roadmap.md), "Direction". The
  name "Tether" and the app id are settled.

#### Audit of v0.4.1/v0.4.2 and its fixes (2026-12-22)

A read-only audit found 21 issues. **Decisions of the maintainer (2026-12-22):** background sync never replaces a save on
the device ([ADR 0008](adr/0008-replacing-a-save-on-the-device.md)); #11 moves into v0.4.2; **all save-risk issues must be
fixed before Phase 4.** Issues marked S risk a save.

Fixed on `fix/v0.4.2` (local, not on a phone yet):

- [x] 1 S. A game left in the background counted as closed after 20 s, and a background sync could replace its save.
- [x] 2 S. Tether cannot tell when some games are open (no `packages`, added by hand, no usage access).
- [x] 3 S. A restore that was killed left a half-written save, which was uploaded.
- [x] 5 S. "Keep this one, and also keep mine" did not pin the copy.
- [x] 6 S. With the clock set back, the snapshot that undoes a restore was deleted at once.
- [x] 7 S. "Is the game open?" was checked only before the download, and never for a manual restore.
- [x] 8 S. A full disk, lost access or an outdated conflict choice stopped the batch, crashed, or left a file empty.
      Follow-up of the maintainer's review (2026-12-22): new files are flushed before and after the renaming, so a power
      cut cannot leave an empty save; a repair by hand that dies leaves no temporary file behind; a temporary file that
      a power cut brought back no longer blocks the next restore.
- [x] 10 S. Play within 20 s of closing the game skipped the sync silently.
- [x] 11 S. Clean-up deleted the data of a snapshot whose manifest it could not read.
- [x] 14. Some errors after a game closed left no line in the Sync log.
- [x] 9. "Snapshot now" crashed if the folder was gone.
- [x] 15. "Nothing to sync. Is a server set up?" was said for paused, hand-added and inaccessible games too.
- [x] 16. "Add folder" had no name for screen readers, and switches were not tied to their text.
- [x] 19. "Show on Steam that I'm playing" did not say that it was never tested.

Planned for v0.4.3:

- [ ] 4 S. Unfinished Steam uploads from a PC are not detected (see above).
- [ ] 12 S. A save can be captured while the game writes it, **or after the game crashed while saving** (added by the
      maintainer 2026-12-22). **Design approved by the maintainer for v0.4.3 (2026-12-22); nothing is built yet:**
      1. *Wait until the files are still.* Before a snapshot for an upload, list names, sizes and times twice, 10 s apart,
         and once more after the copy. Anything different: try again for up to 2 minutes, then leave it to the next
         background sync with a line in the Sync log. Never asks the user.
      2. *Keep a suspicious save back.* Compare with the snapshot that was last synced. Suspicious: a file that had
         content is now empty, or has less than half its size. Then nothing is uploaded, to the server or Steam. The last
         good snapshot is protected from clean-up, the new state is kept as a snapshot too, and the game page and one
         notification ask: "Upload anyway" or "Put the last good save back". The answer counts for exactly that content,
         so it is asked once.
      3. *Optional checks per format*, as data in the registry: first bytes, smallest size, fixed size. A failed check
         only leads to the question of step 2, it never blocks. "Does this Hollow Knight save decode?" needs code, so it
         waits for the Phase 4 transform, which decodes that format anyway.
      - *False warnings (estimates, not measured):* step 1 never warns. Step 2: none for fixed-size saves (cartridge
        saves, memory cards); about one per new game started over an old slot or per deleted slot where the size follows
        the progress; possibly often for a whole-folder save that also holds logs or caches, so such folders need
        patterns that leave those out, or the rule must look only at the total size.
      - *Required before the 50% limit is fixed:* count how often it would have warned on the snapshots a device already
        has (only counts, no content), and choose the limit from that.
      - *Not caught:* a damaged file that keeps its size, unless a check of step 3 knows the format.
- [ ] 13 S. Two folders with the same game and format.
- [ ] **"Snapshot now" pins the new snapshot**, and the app shows how much space pinned snapshots use (maintainer,
      2026-12-22; plan only, not approved to build). Today a snapshot made by hand is treated like any other: it is
      deleted once 20 newer ones of that game exist, unless it is pinned.
      Decided by the maintainer 2026-12-22, for v0.4.3:
      - **One rule:** pinned snapshots are never deleted automatically and do not count towards the 20. Everything else
        follows the limit. Today pinned ones do count: the newest 20 of any kind are kept, and pinned ones only survive
        in addition once they are older than that. Unpinning a snapshot made by hand makes it an ordinary one.
      - **Existing snapshots made by hand are pinned once, when the app updates**, before any clean-up runs. Tether can
        tell which they are: only "Snapshot now" ever wrote the reason `MANUAL`, in every version. It cannot tell if the
        user unpinned one on purpose before the update; that one is pinned again.
      - **A delete button with a confirmation** (today a single snapshot cannot be deleted):
        - it says how much space will really be freed, because snapshots share files;
        - it works on pinned snapshots too, without unpinning first; the confirmation says clearly that it is pinned;
        - it refuses the sync base and any snapshot that an unfinished restore needs;
        - it warns if this is the game's last snapshot;
        - it deletes only this phone's copy, and says so if the server has one too. (Tether does not record today which
          snapshots are on the server, so this needs a check there, and a wording for "could not check".)
      - **The sync base is protected from clean-up**, as SPEC section 3 already promises. Today only pinned snapshots and
        those of an unfinished restore are. Sync does not need it (the base's id and hash are in the database), but issue
        12 compares with it. For Steam the stored base is a change number, not a snapshot id, so the matching snapshot
        has to be recorded as well.
- [ ] **Root warning next to the Steam sign-in** (maintainer, 2026-12-23): short and plain. On a rooted device, or firmware
      that gives apps root, other apps could use the sign-in. It includes how to remove the device in Steam.
- [ ] 17. Play is shown for games that no installed app can open.
- [ ] 18. Rotating the screen clears half-filled forms.
- [ ] 20. The floating button covers the last card; "1 files".
- [ ] 21. The background job runs every 30 minutes even without a server or Steam.

#### Token revocation investigation: can Tether revoke its own sign-in? (planned 2026-12-21; an investigation, not a promise)

**Status (2026-12-22): open.** The listing diagnostic of task 3b is written and tested against fakes. Its first start on
the S23 refused before contacting Steam, because the sign-out test (V7) of v0.4.1 had left the main app signed out. The
first step is still listing only, without a sign-out, now in the separate debug app with one new QR sign-in to the alt
(see 3b). The text below is the original plan.

**Verify the jti to Steam token-id mapping.** One more sign-in and sign-out cycle on the alt, **with the maintainer's
approval each time**, that logs the account's sign-in list (count, connected flags and, for the sign-in just made, the
fields that could identify it) next to the token's `jti` shape, to learn how the three-part `jti` relates to the
numeric `token_id`. Never log tokens, account names or other devices' ids. Two acceptable outcomes:

- **(a) A verified mapping:** the rule is proven on the alt (exactly one sign-in matches, the revoke is accepted, the
  device leaves the authorized devices list, and the PC client's and any other sign-in are untouched). Then ship a
  working revoke and update the docs and the in-app text.
- **(b) Not possible through JavaSteam** (no safe way to tell which sign-in is Tether's): **remove the revoke code**
  (`TokenRevoker`, `SteamTokenRegistry`, the `Authentication` service use in `SteamLink`) and keep "remove the device by
  hand" as the documented, permanent way, in the app text, `docs/steam.md` and ADR 0007.

Until then v0.4.1's behaviour stands: sign-out deletes the token here, never revokes, and says so.

### Phase 3 follow-ups to do before shipping (raised by the maintainer, 2026-12-20, during the Stage 1 trial)

- [x] **Registry-provided Steam mapping, so users do not type it** (done: the Hollow Knight `steamCloud` entry is on
      the registry branch, the app uses it, a manual link overrides it; the `steam-pc` format is distinct from
      `peanuts-native` and the validator and catalog enforce the `steam-` prefix). Each game's registry profile should carry the Steam
      `appId`, cloud `root` and file `patterns` (the `steamCloud` entry already in the schema) and Tether should pull
      it automatically. The manual "Link to Steam Cloud" form stays as an override: the user may edit or replace the
      registry's values. Needs a distinct PC format next to `peanuts-native` for Hollow Knight (see 3.8b follow-up).
- [ ] **Consider a public community registry as a source for those mappings** (a public place that already lists
      where each game keeps its Steam Cloud files), to seed or cross-check our own profiles. Evaluate before use:
      licence (only CC0 or public domain may be copied into the CC0 registry), accuracy, and update rate. Values
      from it are never trusted blindly: the read-only preview ("Will sync / Never touched") still checks them against
      what Steam lists for the signed-in account.
- [x] **Find a game by name, not by app id** (done, with the decision of 2026-12-21: **no requests index and no CI
      automation**. "Request this game" first opens a GitHub search of the existing requests for the app id, then a
      second button opens the prefilled `game-request.yml` form; a volunteer writes the profile PR by hand, see the
      registry's CONTRIBUTING.md). The original design follows as history. The link form should search the registry's games by name and fill the
      Steam app id, folder and patterns from the chosen profile (no typing). If the game is not in the registry, a
      simple button opens a prefilled GitHub issue in a fixed template (game name, Steam app id, cloud folder, file
      patterns, format, evidence) so anyone can answer it with a registry PR. Open questions: how the button reaches
      GitHub without Tether sending anything itself (an `ACTION_VIEW` link to the new-issue page, so the user sees
      and sends it), the issue template and label, and a CI check that turns a filled issue into a profile PR.
      **No duplicate requests:** the app should say whether a request already exists. Cleanest design: the registry's
      CI publishes a small static index of open requests (game name, Steam app id, issue link, state such as
      "requested" or "being worked on") together with the registry data Tether already fetches, so checking costs no
      extra network call and sends nothing about the user. The form then shows "Already requested: being worked on"
      with a link to the issue (so the user can add a thumbs-up or evidence) and offers "Request this game" only
      when there is none. The match is by Steam app id, not by name.
- [ ] **Game art.** Show cover art for games in the library and on game pages. Open questions, to decide before any
      code: where it comes from (Steam's public art for a known app id, the registry, or the user's own picture),
      licensing and attribution, storage and cache size, and the privacy rule that no request is made without the user
      opting in. Not part of Phase 3's tested scope; schedule it after testing and before the release.
- [x] Stage 1 findings to fix: the ownership read failed silently and left the badge empty (the reason is shown now);
      one Steam logon after another was refused (`AccessDenied`; each logon now waits for the previous log-off; fixed
      and verified on the phone, commit `42b8d3e`); "Never touched" lists full cloud paths (now relative to the folder
      where they share it); edit, remove, hide and pause for games and edit for folders (`6864c4c`, `e97c82a`); the
      Sync card names the remote in its status line and in conflicts (`58f93ec`).

### Release checklist for v0.4.0 (decided by the maintainer, 2026-12-21)

No intermediate tag. The registry branch `phase-3-steam` (Hollow Knight `steamCloud`, the `game-request.yml` form, the
volunteer guide) stays unmerged and its CI keeps the validator pin `v0.3.0` until step 3. Order:

1. [x] **On tether `phase-3-steam`:** re-bundle the registry from the registry branch's content commit (update
      `registry-pin.txt` and regenerate `app/src/main/assets/registry.json` with `build-index`), then R8 with keep rules
      (item above) and the CHANGELOG `0.4.0` entry. All of it passes the full build, including the drift check.
2. [x] **Merge tether to `main`** (`git merge --no-ff --signoff`) **and tag `v0.4.0` on `main`.** (Merge commit
      `d4aa60f`, tag `v0.4.0`.)
3. [x] **Registry:** (done: `chore(ci): pin tether validator to v0.4.0` is `077da4e`, merged as `2c2915f`, registry tag
      `v0.4.0`; `TETHER_REF` is `v0.4.0`.) Bump `TETHER_REF` to `v0.4.0` in the registry branch as its own commit
      (`chore(ci): pin tether validator to v0.4.0`), then merge the registry branch and tag the registry. The bump
      changes only the workflow file, so the profile content and the app's bundled copy stay identical and the drift
      check still passes. (The new `steam-` format rule is enforced by the registry's CI only after this bump; the app's
      catalog already enforces it.) The registry commit that `registry-pin.txt` names must stay reachable: merge it
      with a merge commit, never squash, and do not delete the commit.

**Stage 1 observations (alt, 2026-12-20, real phone).** QR sign-in worked; the connection takes about a second. Hollow
Knight shows "available through family sharing"; the cloud listing matches V1. A refresh-token logon was accepted once,
then a second logon two seconds later was refused (`AccessDenied`) while the first was still logging off, and the saved
sign-in kept being refused after a 15-minute wait until the user signed in again by QR. Since each logon now waits for
the previous one to finish, two logons in a row both succeeded (keep that: never run two at once). **V6 finding
(Stage 2 attempt, same day):** a saved sign-in was accepted for the first minutes and refused (`AccessDenied`) after
about 15 to 25 minutes, every time: not caused by overlap, a reinstall, or the network (the same on mobile data and on
Wi-Fi). The token's own claims (logged at each logon: issued, expiry, audience, never the account id) said about 210
days and audience `client, web, renew, derive`. **Likely cause, fixed in code, not yet verified:** the adapter never set
`AuthSessionDetails.persistentSession`, whose JavaSteam default is `false` (a temporary session). Every sign-in now asks
for a persistent one (`JavaSteamAuth.newDetails`, with a test). To verify: sign in again, then log on again 25 minutes
later. Stage 2 stays blocked until a saved sign-in has survived that wait. **(Resolved 2026-12-21: with
`shouldRememberPassword` as well, a saved sign-in lasted at least 14 hours; Stage 2 was done, see below and ADR 0007, V6.)**

**Stage 2 and 3 results (alt, 2026-12-21, real phone and PC).** All passed.
- *Download:* a small file (`shared.dat`, 88 bytes) arrives as is; a larger one (`user1.dat`, 64,454 bytes) arrives as a
  one-entry zip (46,148 bytes on the wire; the response's `fileSize` is the zip, `rawFileSize` the file). Steam decides
  per file, so nothing per game is needed in the registry. `CloudBody` unzips (capped at the listed size) and the listed
  SHA-1 must still match.
- *Check (read-only):* three files, all platform flags -1, change number 2; all downloaded and SHA-verified; snapshot
  kept in History; format check passed (same size and first bytes as the PC file).
- *Upload (V3, V4):* one batch, one file, accepted; change number 2 to 3; only `user1.dat` changed, flags stayed -1;
  `clientId` from the auth session and the build id from Steam's app info (never guessed) were enough. The PC client then
  launched with no cloud conflict and loaded the uploaded save.
- *Stage 3 (PC to Android):* after playing on the PC, the real sync path (Steam Cloud switch on, Sync now) asked which
  copy to keep on the first run (no common starting point yet), pulled the PC's version into the bridge folder after
  snapshotting the local file, touched only `user1.dat`, and the port loaded it.
- *Session lapse (open at the time; answered for 14 hours since, ADR 0007, V6):* with `persistentSession` a saved sign-in survived 29 minutes, then was refused after 2 h 18 min
  and once after 288 s following an app reinstall. Logons now also set `shouldRememberPassword` (as the real client
  does); through 28+ minutes and a Wi-Fi drop they were accepted. Still to verify over hours. **If it still lapses,
  renewing the token (audience `renew`) is the next step: this would annoy users.**
- The temporary upload gate and the debug trial card are deleted. `JavaSteamCloud.apply` uploads every file of a batch;
  removals are refused (never tried against Steam).
- Display gaps found: the Sync card's status line reads only the WebDAV record ("Not synced yet on this device" after a
  Steam sync) and the conflict prompt uses WebDAV wording ("your server"). Add a Steam status line and neutral wording. (Done, `58f93ec`.)

### Phase 4 plan input (maintainer, 2026-12-21; not part of v0.4.0)

Group versions under one game is the **first task of Phase 4** (SPEC section 5, Phase 4). Found while cleaning the
library: one real game can appear as a registry entry (Switch layout) and as a manual PC entry, with nothing tying them
together. Transforms need that tie.

#### Hollow Knight: Switch and PC save formats (checked 2026-12-22 on read-only copies)

Checked on three `user1.dat` copies, all of game version 1.5.12620: one from Dual Souls, one from the exported PC folder and
one from Peanuts (the Switch layout). No save content is recorded here.

**The formats.** Both hold the same thing, one JSON text.

- *Switch layout (Peanuts):* the plain JSON bytes, nothing around them.
- *PC layout (Steam, Dual Souls),* in this order:
  1. 17 bytes, the MS-NRBF header record: `00`, `01000000`, `ffffffff`, `01000000`, `00000000`;
  2. 5 bytes, a string record with object id 1: `06`, `01000000`;
  3. the length of the text that follows, as an MS-NRBF variable-length number (7 bits per byte, lowest first, the high
     bit means "more follows");
  4. the Base64 text (one line) of the JSON, encrypted with AES-256 in ECB mode with PKCS#7 padding. The key is fixed in
     the game, the same for everyone, and is published in the sources below;
  5. 1 byte, the end record: `0b`.

**What was found.** Unwrapping and wrapping the two PC files again gives identical bytes. All three JSON texts share the
same 1,930 key paths with the same types, and none has a path the others lack. So going between the two layouts looks like
a change of wrapping only.

**Rules for the transform.**

- **The JSON bytes stay exactly as they are.** Never parse and write the JSON again: that changed the bytes of a real save.
  Parsing is only for checking.
- Anything unexpected (another header, bytes after the end, bad padding, text after the JSON) is refused with a clear
  message, never dropped silently.
- The result is unwrapped again and compared with the input before it is used.

**Sources.** The layout was compared with these and then confirmed on the copies. No code was taken from them; check their
licences before using any.

- MS-NRBF, Microsoft's description of the record format:
  <https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-nrbf/75b9fe09-be15-475f-85b8-ae7b7558cfe5>
- <https://gist.github.com/jesux/d9b3c66e82a0086b6c16acede80faceb> (Python: header, length, key, padding, end byte)
- <https://github.com/KayDeeTee/Hollow-Knight-SaveManager> (`SaveLoader.java`: cipher, mode, padding, key)

**Load tests. All four must pass before the transform ships.**

- [x] 1. **Switch to PC format, loaded in Dual Souls: passed** (maintainer, 2026-12-22, Dual Souls 1.0.3 on the S23). A
      Peanuts save, wrapped by a throw-away script, was imported into slot 2. It showed the expected values; after some play
      and Save and Quit, the reloaded save had the new progress.
- [ ] 2. PC to Switch layout, loaded in Peanuts. Its folder is synced, so this needs a snapshot and its own plan first.
- [ ] 3. A converted save, loaded in the real PC game.
- [ ] 4. A save with real progress (charms, map, bosses). The tested one was from the very start of the game.

Also untested, not required for shipping: slots other than slot 2, and `shared.dat`.

### Phase 3 open verification items (ADR 0007 section 4)

V1 file names, prefixes and platform flags of PC-written files · V2 root overrides in the game's app info · V3 platform
flags for new files · V4 whether uploads need the original auth session's `clientId` · V5 does a Tether logon kick the
PC client (token platform type) · V6 refresh-token logon and lifetime · V7 revoke on sign-out · V8 borrowed licenses
and their cloud · V9 presence on a borrowed game and its effect on the lender. **Status after Stages 2 and 3
(2026-12-21): V1, V2, V3, V4, V8 resolved; V6 resolved for 14 h (a saved sign-in survived the night, real logons OK, see ADR 0007; renewal built as a safety net, its Steam call untested); engine push phone to PC checked 2026-12-21 (uploaded, no conflict on PC, save loaded); **V5 answered 2026-12-21: no sign-out of the PC client; V7: the revoke does not work, the token's `jti` cannot be matched (see ADR 0007 and the token revocation investigation);** open: V9 and presence seen by a friend account (both deferred, SPEC Phase 3), and removing
files from Steam Cloud (never tried).**

### Handoff (Phase 3 so far, for a fresh session)

**Update (later on 2026-12-21): Phase 3 is released.** Both repos were merged to `main` and tagged `v0.4.0`; the
paragraph below is the state before that and is kept as history.

**Where things stand (2026-12-21, before the release).** Branch `phase-3-steam` is pushed; nothing is merged or tagged.
The registry branch `phase-3-steam` in `../tether-registry` is pushed and unmerged. Steam Cloud sync works end to end on the alt account
(QR login, listing, download, upload, both directions with the PC client). Built on top of that this stretch: edit,
remove, hide and pause for games and edit for folders; per-remote status lines; the ownership failure reason; Steam
name search with a "Request this game" path (search the existing requests first, then the prefilled form); the
registry's Steam mapping for Hollow Knight (registry branch) with a manual link as an override; a `steam-` format rule
(validator and catalog); token renewal for a refused saved sign-in; R8 with keep rules.

**What is left before the release** (in this order, as decided by the maintainer):
1. The overnight session-lapse result (V6), then install the new build on the phone; the maintainer removes the wrong
   "Hollow Knight (PC port)" entry; the engine-initiated push check (phone to PC); the renewal test if the sign-in
   still lapses; **V7 sign-out last** (it ends the session).
2. The release steps in "Release checklist for v0.4.0" above (re-bundle the registry, CHANGELOG, merge, tag, then the
   registry pin and merge).
Not blocking: game art and the public-registry evaluation (see the follow-ups), the password path, V5.

**Shipped limits, documented in `docs/steam.md`:** presence on family-shared games stays disabled (V9); removing files
from Steam Cloud stays disabled; upload was verified on one game and one file only.

**Decisions made without the maintainer that deserve a look.** (a) Presence attribution: a Play press naming a game
decides alone, even over a runner's single enabled game (see 3.9). (b) `RegionRestrictionExpired` does not take a
license away (ADR 0007, unverified). (c) The Steam screen's wording (the notice follows ADR 0007 section 6 and should be
read by the maintainer). (d) `SteamSession` now carries the auth `clientId` (V4). (e) The registry `steamCloud.format`
must start with `steam-`. (f) Renewal is tried at most once per ten minutes.

**Flake fixed (2026-12-21).** `SessionSyncListenerTest.sessionIsCreditedToTheOneGameWhoseSaveChanged` failed once in
three emulator runs. Cause: `onStarted` also launches a server preview, and that preview asked the test's fake for a
backend, which ended the test's wait before the queued attribution had written its row. The listener now has
`awaitIdle()` (a marker job on its own sequential queue) and the test waits on that. Eight runs of the class in a row
passed on the emulator.

**R8 result.** Release APK with R8 and resource shrinking, signed with the debug key (`releaseCheck`): **19.9 MB**,
against 54.1 MB unminified release and 72.5 MB debug (the 66.1 MB figure was an older unminified size). It installs,
starts and shows the library on the API 29 emulator with no crash. **Real Steam from the minified build, verified
2026-12-21** (real phone, alt account, debug-signed `releaseCheck` installed over the debug build, data kept): a logon
with the saved sign-in, a cloud list and a checksum-checked download (a newer save the PC had uploaded) worked, then a
sign-out and a fresh QR sign-in worked, with no crash and no error. JavaSteam's own log is off in a non-debuggable
build, so the evidence is what the app showed and the new local file. Not covered by this test: an upload from the
minified build (that was verified on the debug build).

**Seen once.** CI failed once on `fba4c03` with "Could not find com.google.zxing:core:3.5.3" from both repositories
(the same dependency had passed on earlier pushes); a re-run of the failed job passed. It looks like a transient
fetch problem, not a repo problem. If it recurs, look at it.
