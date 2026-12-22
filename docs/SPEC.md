# Tether — Specification (v0.1)

> The name "Tether" and the app id `io.github.devziyad.tether` are settled (maintainer, 2026-12-23).

## 1. What this is

**Set something up once, and every Android gaming app can use it.** Users come first: Tether must be useful even if no developer adopts the SDK.

An Android app that becomes the **single place that handles saves and playtime** (achievements later, through the SDK) for games played on Android handhelds, whatever runs them:

- **Emulators** (RetroArch, standalone emulators)
- **Native/recompiled ports** (e.g. Peanuts Native Switch ports, SM64 / N64 recomps, PC-game ports like FF7/FF9 recomps)
- **Games that also exist on Steam**, so progress can continue on PC

Today every port author re-implements Steam login and cloud saves, and players glue things together with Syncthing. Tether does it once, with a clean per-game UI, and offers ports a small SDK so they don't have to.

### Design principles

1. **The engine is ours; the game knowledge is the community's.** Game profiles, save locations and save transforms live in a separate Git registry that anyone can contribute to via PR. The app never hard-codes a game. A profile counts as verified only with evidence from a real device, which contributors can provide, and a maintainer's review. Unverified profiles are marked and stay off unless the user turns them on (planned, not built yet). No data is copied from other apps without a license that allows it.
2. **Never lose a save.** Every write is preceded by a versioned snapshot. Uncertain situations become a conflict prompt, never a silent overwrite.
3. **Session-aware sync, not continuous file sync.** Pull before a game runs when the launch goes through Tether, push after it exits, never touch saves mid-session. A game opened some other way is noticed only once it is running, so nothing is written then (section 5, Phase 2). **Background sync never replaces a save on the device**, and anything that does first makes sure that the game is closed (section 2, ADR 0008).
4. **Works without anyone's cooperation, better with it.** Shared folders + recipes work for any app today; the SDK upgrades the experience for ports that adopt it.
5. **Least privilege.** Storage Access Framework (SAF) grants, no root, no broad storage permission. Credentials stay in the app and are never exposed to other apps or transforms.

### Who Tether serves

Tether is infrastructure that makes the experience better for everyone, not a launcher.

- **Users:** saves are uploaded silently in the background. A newer save from another device is announced, and arrives with Play, a frontend launch or "Sync now".
- **Frontends** (Cocoon, ES-DE, Daijishō, ...): one optional, documented "sync then launch" intent, so launching a game from any frontend is always safe. A small, read-only sync status query is planned next, before the SDK.
- **Port launchers** (apps that install and launch native ports, for example Recompa, PORTAL and DroidDeck's Recomps tab): integration tiers between "the port adopts the SDK" and "the user sets everything up by hand": launch through `SYNC_THEN_LAUNCH`, the status query (planned before the SDK), and a **register port** API, later delivered by one small SDK client library. Launchers never modify a port's APK. This is **design input, not scheduled work**, and changes nothing in Phases 3 and 4. See [`docs/integration/roadmap.md`](integration/roadmap.md).
- **Ports and emulators:** runner profiles in the registry today, and the SDK in Phase 5 (Steam sign-in state and game files first), so they never have to build Steam login or cloud saves themselves. Save sync doesn't need the SDK where Tether can reach the save folder.
- **Community:** game profiles, runner profiles and transforms are data that anyone can contribute.

Every design choice is checked against this list: no design may require a frontend, a port or a user to change what they already do.

### Explicit non-goals

- No RetroAchievements logic: rcheevos exists and must run inside the emulator. Only a shared sign-in is investigated, after asking RetroAchievements.
- No installing or configuring of emulators, no per-game settings, no GPU drivers.
- No providing of, or linking to, ROMs or BIOS files.
- No reading other apps' memory, no root features.
- No PC desktop client in this spec (PC side is covered by Steam Cloud or the remote backend; desktop client is future work).

---

## 2. Core concepts (domain model)

| Concept | Description |
|---|---|
| **Game** | One logical game, independent of platform. Has a stable `gameId` (slug, e.g. `monster-hunter-rise`) from the registry, or a local ID for user-created entries. |
| **Identity** | Ways to recognise a Game: Steam `appId`, Switch `titleId` (`0100…`), ROM hash (SHA-1/CRC32, No-Intro style), Android package name, port ID. A Game can have many. |
| **Runner** | Something that runs a game: an emulator core, a port app, Peanuts Native. Identified by a runner id (slug) or an Android package name. How a runner lays out its saves is **data**: a *runner profile* in the registry (§4). The app contains no runner-specific code. |
| **Runner profile** | Registry data describing one runner's save layout: which files form a game's save set, which are working copies to ignore, how the game's identity is derived from the layout, and which files signal "in use". Patterns are RE2 regular expressions (linear time; no backreferences or lookaround). |
| **Save Location** | Where a specific Runner on this device keeps saves for a Game: a SAF tree URI + relative path + file glob(s). |
| **Save Format** | A named format tag, e.g. `switch`, `steam-pc`, `n64-eep`, `sm64ex`. Two locations with different formats need a Transform to sync. |
| **Snapshot** | Immutable, content-addressed copy of a save set (all files for one Game in one format) + metadata (device, time, runner, format, playtime, hashes). |
| **Backend** | Where snapshots sync to: WebDAV (Phase 2), Steam Cloud (Phase 3), later rclone/Drive. |
| **Transform** | Sandboxed WASM module converting a save set from format A to format B. |
| **Session** | One play period: start/end time, runner, game. Drives playtime and sync timing. |

### Sync state (per Game × Location)

Synced snapshots form a graph: every synced snapshot lists its **parents** (the snapshot(s) it was made from). Each device publishes one **head** (a snapshot id). The **frontier** is the set of heads (retired devices excluded) that no other head descends from. The **base** is the snapshot this device last synced (its id and its `setHash`). **Ordering comes only from the parent graph**; clocks (`updatedAt`, `createdAt`) are for display and are never used to decide anything. On each sync:

- frontier is empty → push (if there is anything local)
- frontier is one head `h`:
  - `h` has the same `setHash` as local → in sync (record `h` as the base)
  - `h` is the base: local unchanged → nothing; local changed → **push** (parents = `[h]`)
  - `h` descends from the base: local unchanged → **pull**; local changed → **conflict**
  - `h` is older than, or unrelated to, the base: local changed → push if `h` is an ancestor of the base, **conflict** otherwise; local unchanged → pull
  - never synced (no base) and local differs → **conflict**; local empty → pull
- frontier has two or more heads → **conflict** (devices diverged), whatever the local state
- a head whose manifest (or an ancestor needed to decide) is not visible yet is *pending*: nothing is pushed, pulled or overwritten until it is visible

A conflict prompt shows device, time, size and session playtime for each side. **Every resolution creates a merge snapshot** whose parents include **every** frontier head, so the frontier collapses to one head and the conflict does not come back:

- **Keep local:** the local content is the merge snapshot's content.
- **Keep remote:** the chosen remote head's content is the merge's content; the local content is first kept as a snapshot.
- **Keep both:** like keep remote, and the local content is also uploaded as a pinned snapshot that is a parent of the merge, so it stays visible on every device.

In all cases the overwritten state is snapshotted first. Hashing is over the *canonical* save set (sorted relative paths + file SHA-256).

### Replacing a save on the device (all remotes, ADR 0008)

The rules above say what a sync *would* do. Before a **pull**, a conflict choice or a restore replaces a save on this
device:

- **Background sync never does it** (after a session, every 30 minutes, when the network returns), for WebDAV and Steam
  alike. It may push. A newer save is reported with one notification per game.
- A newer save arrives only through **Play, a frontend launch or "Sync now"**.
- Whoever asked, including for conflict choices and manual restores: if the game **may still be open or paused, or Tether
  cannot tell**, the user is asked to close it first. They are asked only when a save would really be replaced.
- This is checked **again right before writing**, not only before the download.
- An interrupted restore is detected at the next start, never uploaded, and finished or undone from the snapshot. A full
  disk never leaves an empty or partial save.

### Single-state remotes (Steam Cloud, ADR 0007)

Some remotes have **one authoritative state** instead of per-device heads: Steam Cloud keeps one file set per app per
account, with a change number, and other writers (the PC client) leave no parent information. For these Tether uses
the base-hash form of the rules above. The **base** is the remote state this device last synced (its change number and
the set hash of its files); there is no frontier and no merge graph:

- remote equals local (same set of files and hashes) → in sync (record it as the base)
- remote equals the base: local unchanged → nothing; local changed → **push**
- remote differs from the base: local unchanged → **pull**; local changed → **conflict**
- never synced (no base): local empty → pull; remote empty → push; both differ → **conflict**
- the remote cannot be read completely → *incomplete*: nothing is pushed, pulled or overwritten

**Limit:** an upload that another machine has not finished is **not detected**, and sync does not wait for it. Steam has a
call that reports such operations, but it was never verified, so Tether does not use it (ADR 0007).

Conflict resolution uses the same prompt (keep this device's / keep Steam's / keep both). **Whatever is overwritten is
snapshotted first, on either side:** the Steam side is downloaded into a local snapshot before it is replaced. A push
that is interrupted leaves the remote unchanged. Steam sync is **per-game opt-in, off by default**.

**Local deletions never propagate (all remotes).** A save file missing locally means "no local copy", not "delete it
remotely": sync pulls it back (Steam: when every remaining local file equals its cloud file; WebDAV: when every
remaining local file is an unchanged copy of the head or the base). A push after an edit keeps the remote's files that
are missing locally, and so does "keep this device's" on a conflict. Removing a file from a remote happens only through an explicit user action with a confirmation
dialog, after a snapshot of what is removed. For Steam the code exists (`SteamSyncEngine.deleteFromCloud` and its
dialogs) but it is **switched off**: it was never tried against Steam, so the button on the game page is disabled and the
adapter refuses a removal too.

---

## 3. Architecture

### Tech stack

- **Kotlin**, **Jetpack Compose** (Material 3), single-activity
- **Gradle Kotlin DSL** with a version catalog (`gradle/libs.versions.toml`)
- **Room** for local DB, **DataStore** for settings
- **WorkManager** + a short-lived foreground service for sync jobs
- **Hilt** for DI
- **kotlinx.serialization** for JSON/YAML-ish registry parsing (use JSON in the registry to avoid a YAML dependency)
- **OkHttp** for networking
- **JavaSteam** for Steam login / cloud / presence (Phase 3)
- **Chicory** (pure-JVM WASM runtime) for transforms (Phase 4); verify Android compatibility in a spike first
- Min SDK 29 (Android 10), target latest stable

### Module layout

```
/app                 Compose UI, navigation, DI wiring
/core/model          Pure Kotlin domain types (no Android deps)
/core/data           Room DB, repositories, DataStore
/core/storage        Plain JVM: SaveTree interface, canonical save-set hashing, snapshot store, restore engine, folder policy
/core/saf            Android adapter: SaveTree over the Storage Access Framework, persisted folder grants
/core/sync           Sync engine, conflict detection, Backend interface
/core/registry       Registry fetch/cache/parse/validate
/core/session        Session detection (UsageStats), playtime
/backend/webdav      WebDAV backend
/backend/steam       Steam Cloud + presence (Phase 3)
/transform           WASM host, sandbox limits, round-trip verifier (Phase 4)
/sdk                 Client library apps embed (AIDL client) (Phase 5). Moves to its own repo once the Necesse port
                     uses it and the API is stable
/sdk-sample          Minimal sample "port" app using the SDK (Phase 5)
/registry-schema     JSON Schema files + validator CLI (Kotlin/JVM). The single home of the schema; the registry
                     repo's CI runs it from a pinned tag of this repo (see ADR 0003)
/docs                Architecture notes, ADRs, SDK guide
```

`/core/model`, `/core/storage`, `/core/sync`, `/core/registry` logic and `/registry-schema` must be plain JVM-testable
(no Android framework in the logic). Android access sits behind interfaces implemented in thin adapter modules such as
`/core/saf` (see ADR 0002).

### Local snapshot store

App-private storage, content-addressed:

```
snapshots/
  objects/<sha256>            raw file blobs (deduplicated)
  sets/<snapshotId>.json      manifest: gameId, format, device, createdAt, runner,
                              sessionId?, parents: [snapshotId...], files: [{path, sha256, size, mtime}]
```

Retention: keep last N snapshots per Game (default 20) + any snapshot pinned by the user. Never delete the snapshot referenced as a sync base.

### Remote layout (WebDAV and future generic backends)

```
/<root>/Tether/v1/
  objects/<sha256>              blobs, shared by all games (deduplicated)          (immutable, written once)
  games/<gameId>/<format>/
    heads/<deviceId>.json       {schema, snapshotId, setHash, device, updatedAt}   (written only by that device)
    sets/<snapshotId>.json      manifest incl. parents: [snapshotId...]            (immutable, written once)
  devices/<deviceId>.json       {deviceId, name, lastSeen}                         (written only by that device)
  retired/<deviceId>.json       {deviceId, retiredAt}   marker; may be written by any device (same content)
  sessions/<yyyy-mm>/<deviceId>.jsonl   playtime log; each device rewrites only its own file
```

**No server atomics are required** (ADR 0005). Every mutable file has exactly one writer (the device named in its path); everything else is immutable and content- or id-addressed. That works on any WebDAV server, including ones that ignore `If-Match` (verified: `rclone serve webdav` does), and on a plain shared folder synced by Syncthing or Nextcloud, where one-writer-per-file means the sync tool never produces a conflict copy of a head.

- **Push order:** objects → set manifest → own head, last. A push interrupted before the head write leaves every head unchanged; unreferenced objects are harmless.
- **Frontier:** computed from the heads and the parent graph (section 2). `updatedAt` is display-only. A head whose manifest is not (yet) readable is *pending*, never an error and never data loss; an ancestor that cannot be read makes the decision *incomplete*, and an incomplete decision never writes anything.
- **Retiring a device** adds `retired/<deviceId>.json`. A retired device's head is ignored when computing the frontier (a head that is an ancestor of the frontier is ignored anyway). Its snapshots stay in the graph and in history.
- A file that is not `<deviceId>.json` where a head is expected (for example a Syncthing `.sync-conflict-*` copy) is ignored and reported in the sync log.
- Objects are verified by SHA-256 when downloaded; a missing or corrupt object makes the head pending.

**Steam Cloud does not use this layout and is not a `Backend`.** It cannot hold heads, manifests or objects (extra files
would sync to the PC and count against the app's quota), and its state can be changed by the PC client, which
publishes no parents. It is a separate single-state remote with its own engine (`SteamSyncEngine`, section 2 and
ADR 0007). The `Backend` interface and the WebDAV protocol are unchanged.

---

## 4. Community registry

A separate Git repo (`tether-registry`), fetched by the app as a release artifact (single `registry.json` + `transforms/*.wasm` with SHA-256 pins), cached offline. The app also bundles a copy of `registry.json` (built from a pinned registry commit; CI fails if the two drift apart, ADR 0004).

```
tether-registry/
  runners/<runnerId>.json   runner profiles (how a runner lays out saves)
  games/<gameId>.json       game profiles (how to recognise a game, where each runner keeps it)
  transforms/               WASM modules
```

`registry.json` = `{ "schemaVersion": 1, "version": "...", "runners": [...], "games": [...] }` (`runners` may be absent in older files).

### Runner profile (`runners/<runnerId>.json`)

Everything runner-specific is data. The scanner is generic: it applies a runner profile's rules to the files of a folder the user bound to that runner, builds one *unit* per game, then looks the unit's identity up in the game profiles. (Schema: `registry-schema/.../runner-profile.schema.json`; rationale: ADR 0004.)

```json
{
  "runnerId": "example-runner",
  "name": "Example Runner (synthetic example)",
  "suggestedFolder": "Example/Saves",
  "packages": ["com.example.runner"],
  "needs": [],
  "format": "example-format",
  "unit": {
    "key": "{id|lower}",
    "name": "Switch title {id|lower}",
    "identity": [{ "type": "switchTitleId", "value": "{id}" }]
  },
  "rules": [
    { "match": "^(?<id>[0-9A-Fa-f]{16})\\.work/", "as": "ignore" },
    { "match": "^(?<id>[0-9A-Fa-f]{16})\\.marker$", "as": "lock", "effect": "warn", "meaning": "..." },
    { "match": "^(?<id>[0-9A-Fa-f]{16})/", "as": "save", "include": "{id}/**" }
  ]
}
```

- `rules` are tried in order against each path relative to the granted folder; the **first** whose `match` is *found* in the path wins; a file matching no rule is ignored.
- `as`: `ignore`; `save` (the file belongs to the unit's save set; `include` is a glob template added to the set, e.g. `{id}/**`; without it the file itself); `lock` (the file is an "in use" signal; `effect` `warn` asks before restoring, `block` refuses; `meaning` records what it means once known, and is left out when unknown). A unit with only lock files is not a game.
- `unit.key` / `unit.name` / identity values are templates over the rules' named groups: `{name}` and `{name|lower}` only. Every `save`/`lock` rule must define the groups the templates use.
- Identities: `switchTitleId` (`value`: template giving the 16-hex ID) or `romSha1` (`romWithBasename`: template giving a ROM file name without extension; the SHA-1 of the ROM with that name in a ROM folder; requires `needs: ["roms"]`).
- `format` is the default save-format tag; a game profile's location format wins. Tags are opaque to the app.
- `packages` (optional): the Android package name(s) of the runner's app. Session detection watches exactly these packages, and the "sync then launch" intent forwards launches only to them. Only list packages you have seen on a device. A runner without `packages` is scanned and synced like any other, just not session-detected. One package may belong to one runner only (the validator rejects duplicates), so a detected session always maps to one runner.
- **Security:** `match` runs on users' devices from community data, so all registry regexes are RE2/J (linear time, no catastrophic backtracking, no backreferences or lookaround), at most 400 characters. The validator rejects anything RE2/J cannot compile. Flags go inline, e.g. `(?i)`. Named groups are `(?<name>...)`.
- Game profile locations refer to a runner by `runnerId`; a runner id without a dot must have a runner profile, otherwise it is an Android package name (hint-only matching).
- A game profile's `files` are diagnostic hints; the runner profile decides what is synced.

### Game profile (`games/<gameId>.json`)

```json
{
  "gameId": "super-mario-64",
  "name": "Super Mario 64",
  "identities": {
    "romSha1": ["9bef1128717f958171a4afac3ed78ee2bb4e86ce"],
    "steamAppId": null,
    "switchTitleId": null
  },
  "locations": [
    {
      "runner": "retroarch",
      "core": "mupen64plus_next",
      "format": "n64-eep",
      "hint": "RetroArch/saves/<rom-basename>.srm",
      "files": ["*.srm"]
    },
    {
      "runner": "com.example.sm64port",
      "format": "sm64ex",
      "hint": "Android/media/com.example.sm64port/save/",
      "files": ["sm64_save_file.bin"]
    }
  ],
  "transforms": [
    { "from": "sm64ex", "to": "n64-eep", "module": "sm64ex-eep@1.0.0" },
    { "from": "n64-eep", "to": "sm64ex", "module": "sm64ex-eep@1.0.0" }
  ],
  "steamCloud": null,
  "notes": "Example only — verify real formats before publishing."
}
```

`steamCloud` (Phase 3) example: `{ "appId": 1446780, "format": "steam-pc", "root": "%GameInstall%", "files": ["win64_save/*"] }`.

Rules:
- Every profile validated against JSON Schema in CI.
- Transforms referenced by `name@semver`, pinned by SHA-256 in the built index.
- Users can create **local profiles** in-app (manual folder pick) and export them as a ready-to-PR JSON file.

---

## 5. Phases

Each phase ends with a tagged release (`v0.N.0`) and must meet its acceptance criteria before the next starts.

### Stages and order (maintainer, 2026-12-23; planned, not approved to build)

1. **Works alone:** save sync, direct save access, emulator profiles, a shared art folder, playtime.
2. **Open data and small libraries that do not need Tether installed:** save locations, game identification, launch settings.
3. **SDK:** accounts, game files, sync status, library service (Phase 5).

Order now: v0.4.2, v0.4.3, direct save access with the welcome screen (it needs an ADR and a change to principle 5 first), emulator profiles, Phase 4, then the shared art folder and the rest. Details: [`docs/integration/roadmap.md`](integration/roadmap.md), "Direction".

### Phase 0 — Repository & foundations

- Gradle multi-module skeleton as above, version catalog, Hilt, Compose, Room wired.
- `ktlint` + `detekt` + unit test task; GitHub Actions CI running build, lint, tests on every push/PR.
- `README.md`, `LICENSE`, `CONTRIBUTING.md`, `docs/adr/0001-architecture.md`. Licensing is decided — see section 9; add SPDX headers to every source file.
- `.gitignore` covering build outputs, `local.properties`, keystores, `.idea` noise.

**Acceptance:** clean clone → `./gradlew build` passes; CI green; empty app launches.

### Phase 1 — Local save library (no network)

- Onboarding: grant SAF access to folders (RetroArch saves dir, Peanuts Native shared "Saves folder", port save folders, etc.). Persist URI permissions.
- Each granted folder is bound to a runner (a runner profile from the registry), a ROM folder, or "other".
- Scan granted folders and match to Games, **generically**: a runner folder is scanned with its runner profile's rules (§4) and the resulting identities are looked up in the registry. Peanuts Native and RetroArch are simply the first two runner profiles; there is no runner-specific code. "Other" folders use registry path hints + manual add.
- Lock signals (only for runners where a file's presence really means "in use"; Peanuts Native's `.lock` does not, ADR 0004) are surfaced on the game and confirmed before a restore. Real in-use detection is Phase 2 session detection.
- Per-game screen: identity, locations, file list with sizes and mtimes, total size, snapshot history, "snapshot now", "restore snapshot" (restore itself snapshots current state first).
- Library screen: grid/list of games, last played, total size, sync status badge.
- Bundled minimal registry for offline use + fetch/update from remote registry.

**Acceptance:** with a real saves folder of a runner profile (Peanuts Native on the maintainer's device; RetroArch is covered by synthetic tests only) granted, games appear correctly matched; snapshot → modify file → restore works and is byte-exact (verified by test).

### Phase 2 — Session-aware sync between devices (WebDAV)

- `Backend` interface (ADR 0005): `listGames`, `listHeads`, `putOwnHead`, `hasObject`, `putObject`, `getObject`, `putSet`, `getSet`, device/retire records, session logs. It needs **no atomic primitive** (no compare-and-set, no locks): every mutable remote file has a single writer, so any store that can put, get and list files can implement it, including a plain folder. The sync engine never depends on a specific backend.
- WebDAV implementation (works with Nextcloud, `rclone serve webdav`, a home server). Credentials in Android Keystore-backed encrypted storage.
- Session detection: `UsageStatsManager` (user grants usage access). Runner enters foreground → session start → **read-only preview**: a newer remote save is reported, nothing is written, because the game is already open. Runner leaves foreground (20 s grace period) → session end → snapshot → **push** (ADR 0006).
- **Pull before the game starts** happens when the launch goes through Tether: the Play button or the `SYNC_THEN_LAUNCH` intent ([`docs/integration/frontends.md`](integration/frontends.md)). The periodic sync only pushes; a newer save is reported (ADR 0008).
- Manual "sync now" per game and global.
- Conflict UI per section 2.
- Playtime: per game per runner, shown in the library; synced via session log.
- Sync log screen (what moved, when, bytes).

**Acceptance:** two Android devices + one WebDAV server: play on A, exit, launch on B → B has A's save before the game starts. Simultaneous edits produce a conflict prompt, never data loss. Interrupted network mid-push leaves remote `head` unchanged.

### Phase 3 — Steam Cloud, presence, playtime

- Steam login via JavaSteam with Steam Guard support: **QR login first** (the password never enters Tether), username and password plus Steam Guard as the fallback; store only the refresh token, the account name and Steam's session ids, never the password.
- Ownership check from account licenses; show "on Steam" badge for games whose registry `steamCloud.appId` the user owns.
- Steam Cloud as a **single-state remote** (not a `Backend`; see section 2 and ADR 0007) for games with `steamCloud` profiles: map cloud root tokens/paths to the local save set; base-hash conflict logic; per-game opt-in, off by default; per-file platform flags preserved or set so the PC downloads the files.
- Ownership includes **family-shared (borrowed) licenses**, shown as borrowed; presence on a borrowed game stays disabled until its effect on the lender is verified.
- Presence: report "playing <appId>" during sessions for owned games (toggle per game, off by default); playtime accrues on Steam as a side effect. Sessions are per runner until the Phase 5 SDK, so presence runs only when the session was started with Tether's Play button for that game, or the runner hosts exactly one presence-enabled game.
- Handle "game running on another device" gracefully (don't fight the PC client; end presence when the session ends; never send presence while Steam reports the account as blocked, which logs the session off).
- Clear in-app disclosure that this uses an unofficial client protocol.

**Acceptance:** a save pushed from Android appears in Steam Cloud and loads on PC for a game where formats match natively (pick a test game with identical formats); presence visible to a friend account during a session.

**Deferred, not passed** (maintainer, 2026-12-22). The save part passed on 2026-12-21. Two presence checks are still open, and presence was never sent to Steam:

1. *Presence visible to a friend account.* Can be tested with a game the account owns.
2. *Presence on a family-shared game* and what it does to the lender (V9, ADR 0007). Stays switched off until it is tested.

### Phase 4 — Transforms

- **First task: group versions under one game** (maintainer note, 2026-12-21; transforms connect versions of the same game, so the grouping comes first). The library shows one card per game; each runner or port is a labeled *version* of it, showing runner name, save format, sync targets and last synced. Manual add offers "Add as a version of an existing game" (for example attach a manually added "Hollow Knight PC" to the registry's "Hollow Knight"). Needs a design note before code: how versions are stored (a game with several save locations already exists in the data model), how sync state and Steam links stay per version, and how a version is detached again.
- WASM host using Chicory: no WASI filesystem/network/clock; memory cap (e.g. 64 MB) and instruction/time limit (e.g. 5 s).
- ABI: input is a save set serialized as a simple archive (JSON header + concatenated blobs, spec in `docs/transform-abi.md`); output same format. Export `transform(ptr, len) -> (ptr, len)` plus `abi_version()`.
- Sync pipeline: when source and target formats differ, look up a transform chain (max length 2), run it, then **round-trip check**: A→B→A must equal the original set hash; otherwise refuse, keep both, and surface an error.
- Always snapshot the target before writing transformed output.
- Transform authoring kit in the registry repo: Rust template crate + test harness that runs round-trip tests on sample saves in CI.
- First reference transform: a simple, well-understood pair (e.g. a byte-order/wrapper difference) to prove the pipeline.

**Acceptance:** reference transform syncs a save between two runners with different formats; a deliberately broken transform is rejected by the round-trip check with no files changed.

### Phase 5 — Developer SDK

Planned, not approved to build. An ADR comes first; what it must cover is in [`docs/integration/roadmap.md`](integration/roadmap.md), "Direction".

- **AIDL bound service** exported by the app, guarded by a signature-agnostic custom permission + per-app user approval that can be revoked.
- SDK (`/sdk`, published as an AAR), all no-ops if Tether isn't installed. `gameRef` = registry `gameId` or an identity (Steam appId / titleId / ROM hash).
- **v1: the Steam sign-in state and game files.** The user approves each app and each game. The app gets only the approved file, never a folder, a file list or credentials. First user: the maintainer's Necesse port.
- **Later, in this order where one is given:**
  - *First after v1:* save handover (`syncBeforeLaunch(gameRef, saveDirUri, timeoutMs)`, `syncAfterExit(...)`). It is the only way without root to reach truly private saves.
  - Sessions (`sessionStart(gameRef)`, `sessionEnd()`), the library service (folders per system and type for emulators), achievements, presence. Their order is undecided.
- `/sdk-sample`: a tiny fake "port" demonstrating v1.
- `docs/sdk-guide.md` for port developers.

**Acceptance (v1):** the sample app and the Necesse port each get one approved file; an unapproved app is refused; both still work without Tether.

### Future (not scheduled)

- **Folder backend:** Tether writes its remote layout (section 3) into a local folder that the user syncs with Syncthing, Nextcloud or similar. No server needed. It uses the same per-device-heads protocol as WebDAV: each device writes only its own head file, so the sync tool has nothing to conflict on, and divergence is detected from the frontier heads (several heads that do not descend from each other), never from a single-head base hash. Files that arrive late or half-synced are *pending* (ADR 0005); Syncthing `.sync-conflict-*` copies are ignored and reported. No change to the sync engine is needed, only a new `Backend` implementation.
- **Runner-native sync awareness:** an optional runner-profile field (for example `"nativeSync": ["webdav", "steamcloud", "icloud"]`) that says which sync a runner already has built in (RetroArch has cloud sync), and a per-runner setting: *Tether manages* / *runner manages* (Tether only displays and snapshots) / *off*, so Tether never fights a runner's own sync.
- rclone/Google Drive backend
- Desktop companion (or OpenSave/Ludusavi interop) for non-Steam PC sync
- Registry web viewer

---

## 6. Security & privacy requirements

- Steam, WebDAV and any later store credentials: encrypted at rest (Keystore), never logged, never given to another app in any form.
- **Limit: root.** On a rooted device, or firmware that lets any app run commands as root, other apps can read Tether's data and must be assumed able to use the stored credentials ([`docs/steam.md`](steam.md)).
- Other apps' access to game files (Phase 5) is approved by the user per app and can be revoked. ROMs and BIOS files are read-only.
- Transforms: sandboxed, no I/O, resource-limited, SHA-256 pinned.
- Exported components, only these:
  - the launcher screen (`MainActivity`), which takes no input from the caller;
  - `LaunchActivity`, for "sync, then launch" from frontends. Any app may call it, without a permission or approval, so it stays within these limits: it starts **only packages the registry lists for a runner**; it passes on no file access (no URI grants, clip data or selector, no share, chooser or camera action, only plain extras); it returns no save data or sync result to the caller; a sync it starts follows all normal rules (snapshot first, a conflict is never resolved silently); Steam logons from repeated calls are limited (a clean answer is reused for one minute, 10 seconds between tries after a failure). Details: [`docs/integration/frontends.md`](integration/frontends.md);
  - the AIDL service (Phase 5), permission-protected, with per-caller approval.
- No analytics by default. If added later: opt-in, documented.
- Logs redact tokens, account names and full URIs.

## 7. Testing

- Unit tests for: canonical hashing, sync state machine (all four cases + interrupted push), snapshot retention, registry validation, transform round-trip verifier.
- Fake `Backend` (in-memory) for sync engine tests.
- Instrumented tests for SAF snapshot/restore byte-exactness.
- CI must stay green; no merging with failing tests.

---

## 8. Instructions for Claude Code

Copy this section into `CLAUDE.md` at the repo root.

### Working rules

- Work **one phase at a time**, in order. Within a phase, break work into small tasks and finish each before starting the next.
- **Before running any command that installs software, touches files outside the repo, or deletes anything, say what it will do and wait for approval.** Routine `./gradlew` builds/tests inside the repo are fine.
- Don't add features beyond the current phase. If something seems missing from the spec, ask instead of guessing. Fix bugs you find even if the spec doesn't mention them.
- Don't invent game save formats or registry data. Mark examples clearly as examples.

### Git

- Initialise the repo in Phase 0; default branch `main`.
- One branch per phase: `phase-0-foundations`, `phase-1-save-library`, … Merge to `main` when the phase's acceptance criteria pass, then tag `v0.N.0`.
- **Conventional Commits**: `feat(sync): add base-hash conflict detection`, `fix(storage): …`, `test(…)`, `docs(…)`, `chore(build): …`, `refactor(…)`.
- Small, atomic commits: each one builds and passes tests. No "WIP" or "misc fixes" commits on `main`.
- Never commit secrets, keystores, `local.properties`, credentials or real user saves. Test fixtures must be synthetic.
- Update `CHANGELOG.md` (Keep a Changelog format) at the end of each phase.

### Code quality

- Kotlin official style; `ktlint` and `detekt` clean before each commit.
- Domain logic in pure Kotlin modules with unit tests; Android-specific code thin.
- Public APIs (`/sdk`, `Backend`, transform ABI) documented with KDoc and a doc in `/docs`.
- Record significant decisions as ADRs in `docs/adr/`.

### Definition of done (per task)

Builds, lints clean, tests added/passing, committed with a Conventional Commit message, and the relevant doc updated.

---

## 9. Licensing (decided)

Goal: the project is open source and stays open source. Anyone who distributes a modified version must publish their source under the same terms. The registry data is the exception: it is free for any use.

| Part | License | Why |
|---|---|---|
| App + all `/core`, `/backend`, `/transform` modules | **GPL-3.0-or-later** | Strong copyleft: forks and redistributed builds must stay open. |
| `/sdk` (the AAR ports embed) and `/sdk-sample` | **MPL-2.0** | File-level copyleft: changes to SDK files must stay open, but ports under MIT/GPL/etc. can embed it, so the SDK gets adopted. The sample app is MPL-2.0 too so port authors can copy from it freely. |
| Stage 2 libraries (save locations, game identification, launch settings; planned) | **MPL-2.0** | Same reasoning as the SDK. They cannot include GPL code, so the license of any reused reader is checked first. |
| Registry profiles (JSON data) | **CC0-1.0** | Any app can bundle the data. Credit is appreciated but not required. Changed from CC-BY-SA-4.0 on 2026-12-23; copies published before stay under that license. |
| Registry transform modules (source) | **MPL-2.0** | Same reasoning as the SDK. |

Rules:
- Use **DCO sign-off** (`git commit -s`), **not a CLA**. Contributors keep their copyright, so no single party (including the maintainer) can ever relicense the project as closed source.
- Every source file starts with an SPDX header, e.g. `// SPDX-License-Identifier: GPL-3.0-or-later`.
- Check every new dependency for license compatibility before adding it (Apache-2.0, MIT, BSD, MPL-2.0 are fine with GPL-3.0; reject anything GPL-incompatible or non-free) and record it in `docs/dependencies.md`.

## 10. Project defaults (decided)

- Name: **Tether**. Package / applicationId: `io.github.devziyad.tether`. Debug builds are a separate app, **Tether
  Debug**, with the id suffix `.debug`.
- Repos: `devZiyad/tether` (app + SDK) and `devZiyad/tether-registry`.
- Min SDK 29; distribution via GitHub Releases first, F-Droid later.
- Test devices: an Android handheld + a phone; WebDAV test server via `rclone serve webdav` in Docker on the owner's home server (ask before running anything there).
