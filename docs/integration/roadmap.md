# Integration roadmap (future work)

Status: **design input, not scheduled work.** Nothing here changes Phases 3 and 4. The tiers below are designed
alongside the Phase 5 SDK (SPEC section 5), because they share its permission and per-app approval model. What is
implemented today is described in [`frontends.md`](frontends.md) (the `SYNC_THEN_LAUNCH` intent).

The projects named below were described by the maintainer. Their code has **not** been reviewed here, and facts about
them (licenses, catalogs, issue numbers) should be checked before anyone relies on them.

## 1. Integration tiers (best first; they stack)

Every tier is optional. No design may require a port, a launcher, a frontend or a user to change what they already do
(SPEC section 1).

### 1.1 The port author adds the Tether SDK (Phase 5)

The best result: exact per-game sessions (not "the runner app is open"), presence for the right game, achievements, and
the port **hands its saves to Tether itself**. That makes ports whose saves live in app-private storage syncable. Those
saves are unreachable through a folder grant on Android 11 and later, so no other tier can reach them.

Only the port's author can do this. **Launchers must never modify a port's APK**: that breaks its signature and
redistributes someone else's project.

### 1.2 Launcher integration, for ports without the SDK

| Level | What the launcher does | What Tether does | Needs |
|---|---|---|---|
| 0 | Nothing | The user grants the port's save folder in Tether and picks the runner or game | Works today |
| 1 | Starts the port through `SYNC_THEN_LAUNCH` when Tether is installed, a normal launch otherwise | Pulls before the port starts, pushes after it exits | Works today (`frontends.md`) |
| 2 | **Register port**: tells Tether the port's package, its Steam app id (launchers that copy files from Steam know it) and its save folder | Sets up the game and the runner, links the game to Steam Cloud, opens the folder picker **pre-pointed at the right folder**; the user only confirms the grant | New API (Phase 5) |
| 3 | Asks Tether for a game's sync status and shows it ("Synced 2 min ago", "Conflict") | Answers with a small read-only status | New API (Phase 5) |

Rules for levels 2 and 3, carried over from the SDK design:

- The API sits behind the same custom permission and per-app approval as the SDK's AIDL service (SPEC section 5,
  Phase 5). An unapproved launcher is refused.
- A launcher can read or change **only the games it registered**. It never sees other saves, and it never receives
  credentials (SPEC section 6).
- Registering a port **does not turn on Steam sync**. Steam Cloud sync stays per-game opt-in and off by default
  (ADR 0007): the registration only prepares the link, and the user still signs in to Steam and enables it.
- The folder grant always needs the user. Tether never writes outside a folder the user granted.

### 1.3 Manual setup in Tether

Always available, whatever the port or launcher does.

### 1.4 One small client library delivers the tiers

The SDK (`/sdk`, MPL-2.0 like the rest of the SDK, so GPL and MIT launchers can embed it) gets a thin client, so a
launcher integration is about 20 to 50 lines:

- `Tether.isInstalled()`
- `Tether.launch(...)` (level 1, falls back to a normal launch if Tether is missing)
- `Tether.registerPort(...)` (level 2)
- `Tether.status(...)` (level 3)

All calls are no-ops, or return "not installed", when Tether is not on the device, like the rest of the SDK.

## 2. Integration targets

All four are described as GPL-3.0 Android projects (to verify).

- **DroidDeck.** Its Recomps tab is built on the Recompa and Decomp Buddy catalogs. It installs ports and copies game
  files but does **not** sync port saves, which is the gap Tether fills. It already launches through `steam://`,
  `droiddeck://` links and Daijishō templates, so level 1 may need little more than a launch template. See its issue
  #4301 (as given by the maintainer).
- **Recompa** (`github.com/kalasyan/recompa`): a native-port launcher and installer; its catalog is an `index.json`.
- **Decomp Buddy** (`TanookiStudios/decomp-buddy`): a port catalog.
- **PORTAL** (`github.com/montotech/PORTAL`): a native-port launcher.
- **Frontends** (Cocoon, ES-DE, Daijishō and similar): `SYNC_THEN_LAUNCH`, as in `frontends.md`.

**First SDK-adoption candidate: HK: Dual Souls, the Hollow Knight PC port** (installed through DroidDeck; reported by the
maintainer, not reviewed in code here). It keeps its saves in `Android/data` (seen through adb on the maintainer's S23,
2026-12-21), which Android 11 and later do not let the user grant in the folder picker, and it offers only per-slot import
and export (slots 1 to 4). So no folder grant can reach them and syncing needs a manual export and import. It is also the Phase 3 acceptance
game (`docs/PROGRESS.md`, task 3.11), using `/sdcard/Tether-test/HollowKnight/` as the manual bridge. With the SDK
the port would hand its slot files to Tether itself and the manual step disappears.

**Approach.** Once Phase 3 works, open an issue with each project proposing levels 1 and 2, with a demo, ideally with a
ready pull request. Not before: a proposal that cannot be demonstrated is a request for work.

## 3. Presence providers (after Phase 5)

Tether already knows sessions, game identity and playtime. Presence becomes pluggable **providers**: Steam (Phase 3)
and later Discord Rich Presence, so frontends and ports (for example Cocoon, which built its own closed-source Discord
integration) get it through the Tether SDK instead of each reimplementing it.

- **Discord: the official Discord Social SDK only.** It supports Android; rich presence on mobile needs account linking
  through OAuth2. Never use a user's Discord token or a gateway self-bot: that breaks Discord's terms. To verify: how
  far `activity.name` can show the game's name instead of "Tether".
- **Licensing.** The Discord Social SDK is proprietary, so it cannot be linked into the GPL app or shipped through
  F-Droid. Plan a separate, optional companion app ("Tether Discord bridge") that talks to Tether over IPC. Tether
  itself stays fully open source.

## 4. Easy-win features (after Phase 5, unprioritized)

Each needs a short design before anyone builds it.

1. **Quick Settings tile**: "Sync now" and the sync status.
2. **Home-screen widget**: last played, sync status, and "Continue" through `SYNC_THEN_LAUNCH`.
3. **Named and pinned restore points** on top of the existing snapshots.
4. **Save export and share as a zip**, to a friend or another device.
5. **Playtime dashboard** across all runners and ports, weekly stats, and an optional yearly recap.
6. **Automation hooks** (Tasker and similar): broadcast events (sync finished, conflict) and accept "sync now"
   commands, guarded by a permission.
7. **Scheduled local backups** of all saves to an SD card or USB drive.

## 5. Game art (after Phase 3, not part of it)

A per-game card with the game's hero image as the background and the name in front.

- **Sources:** SteamGridDB and ScreenScraper, using the **user's own API keys**, entered in settings and stored
  encrypted.
- **Art is fetched per user and cached on the device only.** Tether never redistributes art, and nothing is fetched
  until the user adds a key (opt-in network use).
- To settle in the design: the cache size and how it is cleared, and each source's terms for personal use.


## 6. Catalog idea: suggest game profiles from launcher catalogs

These catalogs map ports to store games (Decomp Buddy's title-matching rules are in `src/stores.js`). Tether could read
them **at runtime** to suggest a game profile (port package to Steam app id), or a launcher catalog could carry an
optional `tether` field that references a registry runner profile, so a catalog entry and a runner profile describe the
same port once.

**License rule:** do not copy GPL catalog data into the CC-BY-SA registry (SPEC section 9). Read it at runtime, or get
the authors' permission first. A suggestion is never applied without the user confirming it, and Tether never invents
save formats, hashes or app ids (CLAUDE.md).

## 7. Open design questions

- What may a launcher register without the user's approval (nothing beyond an approved launcher, probably)?
- How is a registered port that has no registry profile shown, and how does it reach the registry (the local-profile
  export, SPEC section 4)?
- How does this relate to the "auto-detect the runner" follow-up in `docs/PROGRESS.md` (Phase 1)? Registration is the
  launcher telling Tether what auto-detection would otherwise have to guess.
- How does a port that moves from level 2 to the SDK (level 1.1) keep its history and its Steam link?

## 8. Parked (only if a real need appears)

**Game-file acquisition as an SDK service.** Many ports and launchers each implement their own Steam login, game-file
download and per-port save sync, and none of these is stable. Evidence (reported by the maintainer, not reviewed in
code here): on 2026-12-20 Recompa's Steam file download failed to fetch the maintainer's game files, and its recent
commits show file downloading is still being reworked. A shared service in Tether's SDK (one login, one download path,
saves handled by the save sync) could replace those per-launcher copies. It is **not scheduled and does not change
Phase 3 or Phase 5 scope**; save sync stays first. It would reuse Tether's Steam session, so the account risks and
disclosure in ADR 0007 apply to it too, and it needs its own decision before any design work: downloading game
content is a larger step than syncing saves, and it must never bypass ownership or DRM.

**A second source for the same service: the user's own RomM server.** This is item 2 of
[section 9](#9-romm-two-separate-items-neither-approved-to-build). It is for console recomps and decomps that need a ROM
the user already owns. The flow:

1. The port asks Tether for a ROM by the **hash(es) it requires** (for example one specific region and revision of a
   game), not by name.
2. Tether looks for it on the user's RomM server, using **the user's own API credentials**, kept encrypted on the
   device like the Steam token.
3. Tether **verifies the hash** of what it found and hands the port the file's location.
4. A ROM with the wrong hash (another region or revision) gets a **clear message** naming what is required and what
   was found. Never a silent mismatch, never a "close enough" file.

This is cleaner than Steam depots: it is the user's own server and files, with no third-party download and no account
risk of the kind ADR 0007 describes. Before any planning, **verify RomM's API** (how to authenticate, which endpoints
list and download a ROM, whether files carry a hash that can be checked without downloading, and what a version change
does to the API). Like the rest of this section it is not scheduled, and it needs its own decision before design work.

A `steam_api` compatibility shim for ports that already call Steamworks (for example through steamworks4j): the port
would call Steamworks as usual and the shim would forward cloud, achievements and presence to Tether's own Steam
session. It must **never bypass ownership or DRM**: a game the account does not own gets nothing. It would share all the
account risks in ADR 0007, so it needs its own decision first.

## 9. RomM: two separate items, neither approved to build

[RomM](https://github.com/rommapp/romm) is a server that users run for their own game library. Nothing about its API has
been checked here yet.

**1. RomM as a save backend (planned after Phase 4; its order relative to Phase 5 is undecided).** An investigation and an
ADR come first. They must answer:

- What RomM's save, snapshot, branch and device API can do today, checked against its official docs **and a test
  server**, with the minimum RomM version written down.
- How its history maps to our per-device heads and parent graph (ADR 0005), and **which side decides conflicts**. This
  also settles whether it fits the `Backend` interface or needs its own engine, as Steam did (ADR 0007).
- Saves must stay in **the emulator's normal format**, so other RomM clients can read them.
- How to represent ports that have no ROM file.
- A clear rule so that **WebDAV and RomM never both sync the same game**.

**2. RomM as a source of the user's own game files (planned with the Files service of Phase 5, not scheduled).** Every file
is checked by hash, and a wrong hash is refused with a clear message, never "close enough". The flow and what to verify
first are in section 8.
