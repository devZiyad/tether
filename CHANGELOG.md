# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). Phase `N` is released as `v0.N.0`.

## [Unreleased]

### Changed

- **Background sync never replaces a save on this device any more**, for your server or Steam. It uploads, and shows one
  notification per game when a newer save exists. Newer saves arrive with Play, a frontend launch or "Sync now" (ADR 0008).
- **Tether asks you to close the game before it replaces its save** if the game may still be open or paused, or if Tether
  cannot tell. This covers Play, frontend launches, "Sync now", conflict choices and restores. It asks only when a save
  would really be replaced, and checks again right before writing.
- The switch "Show on Steam that I'm playing this game" says that this was never tested with Steam.

- The game page warns, next to the Steam Cloud switch, to let Steam on the PC finish uploading before you play here:
  Tether does not notice an unfinished upload.

- Debug builds are a separate app, "Tether Debug" (`io.github.devziyad.tether.debug`). They install next to Tether and no
  longer replace it.

### Fixed

- A restore that is cut off (Tether killed, battery empty) no longer leaves a half-written save that is uploaded later. It
  is found at the next start and finished or undone from the snapshot, and the game is not synced until then.
- A full disk or a folder that disappears no longer leaves an empty or partial save. New files are written beside the save
  and checked before they take its place.
- A power cut while a save is replaced can no longer leave it empty: new files are flushed to the storage before they take
  its place. Temporary files that a crash left behind are always removed, and never block a later restore.
- "Keep this one, and also keep mine" now really pins your copy, so clean-up never removes it.
- The snapshot that undoes a restore was deleted at once if the device's clock had been set back.
- Clean-up no longer deletes save data that a snapshot it could not read may still need.
- One game's error (no space, no access, an outdated conflict choice) no longer stops the sync of the others or closes the
  app. Every failure is in the Sync log, also after a game closes.
- Play right after closing a game no longer skips the sync without saying so.
- "Snapshot now" says what is wrong instead of closing the app when the save folder is gone.
- "Sync now" says why nothing was synced (paused, added by hand, no access to the folder, no server, not signed in)
  instead of always asking about a server.
- Screen readers read the "Add folder" button, and each switch together with its text.
- "Sync, then launch" requests from other apps:
  - a forwarded intent that shares a file or asks for a photo or video is refused. Android would have turned its extras
    into file access given in Tether's name. So is one with another intent, or anything but plain values, in its extras;
  - a request that Android refuses to start (a screen that is not exported, a `file://` address) or that cannot be read
    no longer crashes Tether. A game that did not start now says why;
  - a second request while the screen is open replaces the first one instead of being ignored. A double tap still syncs
    only once.
- Tether now stops using Steam for 30 minutes after Steam throttles it, and for 5 minutes after another client takes the
  session. This was documented but not done: every later sync logged on again. Restarting Tether does not end the pause,
  and the Steam screen shows why Steam is paused and until when.
- Repeated launch requests no longer cause a Steam logon each: a clean Steam answer is used again for one minute while the
  save on this device is unchanged, and after a failure the next Steam sync waits until 10 seconds have passed. The sync
  after a game closes always runs.
- "Remove files from Steam Cloud…" is disabled and says why. It was always refused, but only after you had chosen files
  and confirmed.
- The app reports its real version. Every build so far said 0.1.0 with version code 1. The version now comes from
  `version.txt`, the version code is made from it (0.4.2 is 402), and a release tag that does not match is refused.

## [0.4.1] - 2026-12-21

Bug-fix release after Phase 3. Checked on a real phone and PC with the test account (2026-12-21): a Tether logon
does **not** sign out a running PC Steam client (V5), and sign-out does **not** cancel the sign-in on Steam's side (V7,
below).

### Added

- The game page's Steam card warns about a save that the file picker saved under a new name such as `user1 (1).dat`.
  Its name does not match the game's patterns, so sync ignored it without a word (and said "Already in sync"). The
  warning names the file and says to delete or replace the old one. Only that one name form is recognised; nothing is
  renamed, moved or synced for you.

### Changed

- The Steam screen and the sign-out notice now say plainly that **sign-out only deletes the token on this device**: the
  sign-in stays valid on Steam's side until you remove the device in Steam's account security settings (authorized
  devices). Remove it there after you sign out.

### Known limits

- **Cancelling the sign-in on Steam's side does not work (V7).** Sign-out tries it, using Steam's own `Authentication`
  messages, but the real test showed that the saved token's `jti` claim is not a plain number, so Tether cannot tell
  which of the account's sign-ins is its own and **revokes nothing** (it never guesses, because a wrong guess could
  cancel the PC client's or the phone app's sign-in). Sign-out checks this first and gives up before connecting to
  Steam. A verified way of matching is a follow-up (`docs/PROGRESS.md`, token revocation investigation); until then,
  remove the device by hand.

## [0.4.0] - 2026-12-21

Phase 3 — Steam Cloud, presence, playtime. Tether talks to Steam through the open-source JavaSteam library, which is
not Steam's own client; read [`docs/steam.md`](docs/steam.md) before signing in. Checked on a real phone and PC with
one test account and one game (Hollow Knight, family sharing): QR sign-in, a saved sign-in that survived at least 14
hours, a download and an upload of `user1.dat` in both directions with no conflict on the PC, and the same from the
minified release build (everything except an upload). **Not built or not verified:** cancelling the token on Steam's
side at sign-out (remove the device in Steam's security settings), removing files from Steam Cloud (switched off),
presence (written, never sent to Steam), presence on a family-shared game (disabled), password and Steam Guard sign-in,
and whether a Tether logon signs out a running PC Steam client.

### Added

- Steam Cloud as a second sync target beside WebDAV, per game and off by default (`SteamSyncEngine`, run by the same
  coordinator through `CompositeSyncer`). Only the files matching the game profile's patterns are ever touched.
- Conflict handling for Steam Cloud (both sides changed: nothing is overwritten and you choose), a local snapshot
  of Steam's files before they are replaced, and a refusal to upload past the game's cloud quota or file limit.
- Ownership: an "On Steam" badge that tells owned games from family-shared (borrowed) ones.
- Steam account screen with an in-app notice about the unofficial client, QR sign-in, name and password with Steam Guard,
  and sign-out; the session is kept encrypted with a key in the Android Keystore and the password is never stored.
- Presence ("playing" on Steam) per game, off by default, for owned games only, reported for the game you started
  with Play (or the only enabled game on the runner), never while Steam says the account plays elsewhere.
- "Link to Steam Cloud" for a game added by hand: app id, cloud folder and file patterns, with a read-only preview of
  what will sync and what will never be touched, warnings for a doubtful link, and unlink (database version 4, two
  new nullable columns, migrated without touching existing rows).
- Hollow Knight's registry profile carries its Steam Cloud mapping (app 367520, `user?.dat`, format `steam-pc`), so it
  is not typed by hand; a link you enter yourself overrides it. Registry profiles' `steamCloud.format` must start with
  `steam-` (checked by the validator and by the app's catalog).
- Game management: edit a game (name, folder, sub-folder, patterns), hide it, pause its syncing, or remove it (its
  snapshots stay until you delete them); a "Hidden and removed games" screen undoes each. Changing a game's files
  forgets what was last agreed with the remotes and switches Steam Cloud off for it until you turn it on again.
- Per-remote status lines on the Sync card ("your server" and "Steam Cloud", each with its own last result), and
  neutral wording in results and conflicts that names the remote.
- A saved Steam sign-in asks Steam to renew the token once if Steam refuses it, then tries again (not yet verified
  against Steam; a saved sign-in has otherwise held for at least 14 hours).
- Search the registry by game name in the Steam link form, and "Request this game": it opens a search of the
  registry's open game requests, then the prefilled request form (no GitHub call is made by the app).
- Release builds are minified with R8 and resource shrinking (APK about 19.9 MB, down from 54.1 MB).

### Changed

- A file deleted on this device is never deleted on the remote by a sync, on Steam Cloud or WebDAV; the sync brings it
  back. "Keep this device's" in a conflict also keeps the remote's files that are missing locally.
- The "Remove files from Steam Cloud…" button is disabled and the adapter refuses any removal: it was never tried
  against Steam.
- Lint no longer analyses test sources (the Android lint check that failed now and then on them is gone).

### Fixed

- A flaky test of play-session attribution (`SessionSyncListenerTest`) no longer races the server preview.

### Known limits

- Signing out deletes the token on the phone only; remove the device in Steam's account security settings (a real
  revocation is planned for 0.4.1).
- Exporting a save over an existing file can produce `user1 (1).dat`, which does not match the game's pattern and is
  ignored; delete or overwrite the old file first (a warning is planned).
- Upload is verified only on Hollow Knight's `user1.dat`. See [`docs/steam.md`](docs/steam.md) for the full list.

## [0.3.1] - 2026-12-20

Bug-fix release for Phase 2. No new features.

### Fixed

- The Game screen's file list is read again whenever a sync or a conflict resolution finishes; it used to show the old
  sizes and times until the screen was reopened.
- A snapshot pushed by "Sync now", the periodic sync, the network-back sync or the sync before a launch is no longer
  recorded as `SESSION_END` (new reasons `MANUAL_SYNC` and `AUTO_SYNC`). The snapshot history now names every reason
  (it showed everything except "before a restore" as "Manual").
- A WebDAV server that answers HTTP 423 (Locked), as `rclone serve webdav` can after a cut upload, is retried three
  times (1 s, 2 s, 4 s apart) and then reported as a busy server with advice to wait or check it. It is a retryable
  failure that WorkManager backs off from, and nothing is written, so heads stay unchanged.
- A snapshot reason that this version does not know now reads as `UNKNOWN` instead of making the whole manifest
  unreadable (which showed as "another device is still uploading").

### Compatibility

- Update every device together. A 0.3.0 device cannot read a snapshot that 0.3.1 pushed with one of the new reasons;
  it treats that save as "not visible yet" and does not pull it until it is updated. Nothing is lost or overwritten.
  From 0.3.1 on, unknown reasons are tolerated, so this does not recur.

### Changed

- The pre-push hook runs `./gradlew build --stacktrace`, so an occasional `lintAnalyzeDebugAndroidTest` failure
  leaves its real cause in the output (see `docs/PROGRESS.md`; the cause is not found yet).

## [0.3.0] - 2026-12-20

Phase 2 — Session-aware sync (WebDAV).

### Added

- Sync of registry games through a user-run WebDAV server, using the per-device-heads protocol (ADR 0005): no server
  atomics needed, one writer per remote file, parents as a list, ordering only from the parent graph, retire device,
  and safe handling of files that are not visible yet. An interrupted push leaves every head unchanged.
- Conflict prompt (device, time, size, playtime per side) with keep local / keep remote / keep both; every resolution
  publishes a merge snapshot that collapses the frontier, and the overwritten state is always snapshotted first.
- Play-session detection with UsageStats and a `specialUse` foreground service (ADR 0006): polling only while the
  screen is on, backing off when no runner is open, restart after boot if enabled. Sessions are credited to a game
  only if exactly one game's save changed.
- Playtime log sync (`sessions/<yyyy-mm>/<deviceId>.jsonl`), playtime in the library and the conflict prompt.
- `SyncCoordinator`: syncs after a session, every 30 minutes (WorkManager), when the network returns, and on demand;
  never while a runner is open.
- A "Newer save on your server" notification when a runner app opens while the server is ahead of this device (noticed
  within about 5 s; nothing is changed until you sync).
- "Sync then launch" intent for frontends and a Play button (`docs/integration/frontends.md`); only packages the
  registry lists for a runner are ever started.
- Sync settings screen (server, Keystore-encrypted credentials, test, devices, retire, sign out), sync log screen,
  sync badge in the library. Cleartext http is limited to private addresses.
- Runner profiles can list Android `packages`; the Peanuts Native profile lists its package.
- Room schema v2 with a non-destructive migration; `docs/sync.md`.

### Changed

- The remote layout shares `objects/` across games (SPEC section 3 corrected).
- The registry download is https-only.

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

[Unreleased]: https://github.com/devZiyad/tether/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/devZiyad/tether/compare/v0.3.1...v0.4.0
[0.3.1]: https://github.com/devZiyad/tether/compare/v0.3.0...v0.3.1
[0.3.0]: https://github.com/devZiyad/tether/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/devZiyad/tether/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/devZiyad/tether/releases/tag/v0.1.0
