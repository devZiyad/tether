# ADR 0007: Steam as an unofficial client; Steam Cloud as a single-state remote

Status: **Accepted** for the decisions in section 2 (approved by the maintainer on 2026-12-20). Section 4 lists what is
**not yet verified** (**[verify]**); each item says which task it blocks. Written during the offline spike (task 3.0):
nothing here comes from a connection to Steam. Facts marked "spike" were read from JavaSteam 1.8.0's source and jar.

## 1. Context

Phase 3 (SPEC section 5) adds Steam login, a "on Steam" badge, Steam Cloud as a sync target, and presence
("playing `<appId>`"). Steam has no public API for any of this. The only way from an Android app is the Steam
**client protocol**, through the third-party library JavaSteam. That is an unofficial client: Valve has not
documented, endorsed or promised to keep that protocol stable.

Two properties of Steam Cloud break the Phase 2 design (ADR 0005):

- A game's cloud is **one authoritative file set per app per account** with a change number. There is no place for
  `heads/<device>.json`, `objects/` or `sets/` (extra files would be downloaded to the PC and count against the app's
  quota).
- The PC client is a writer Tether does not control, and it records no parent information.

## 2. Decisions

1. **Separate `SteamSyncEngine`** (not an adapter behind `Backend`). Steam is modelled as a *single-state remote* and
   uses the base-hash table of SPEC section 2 (the one-head case): remote equals local means in sync; remote equals
   the base and local changed means push; local equals the base and remote changed means pull; both changed means
   conflict (same conflict prompt); never synced means pull if local is empty, push if the remote is empty,
   otherwise conflict. The coordinator drives both engines through a small `SyncRunner` interface. SPEC sections 2
   and 3 are reworded accordingly.
2. **Never lose a save, on both sides.** Before the Steam side is overwritten, its current files are downloaded into
   a local snapshot (new snapshot reason `PRE_OVERWRITE_REMOTE`, tolerated by older readers as `UNKNOWN` since 0.3.1).
   Before local files are overwritten, the existing snapshot rule applies. An upload cut mid-batch leaves the remote
   unchanged.
3. **Steam sync is per-game opt-in, off by default.** Writing to someone's Steam Cloud is a bigger step than writing
   to their own server. Presence is a second, separate per-game switch, also off by default.
4. **Login: QR first; credentials plus Steam Guard as the fallback.** Only the refresh token, the account name and the
   Steam Guard `guardData` are stored, through the existing Keystore-backed `SecretCipher`. The password is never
   stored and never logged. Access tokens stay in memory.
   *(Correction 2026-12-23: the code stores the refresh token, account name, Steam id and `clientId`; no `guardData`.)*
5. **Connection model: connect, log on, work, log off.** No permanent connection and no polling. The only exception
   is an active presence session. No periodic Steam sync by default.
   *(Changed by ADR 0008: a game switched on for Steam Cloud is part of the background sync, which only uploads.)*
6. **Presence attribution** (sessions are per runner, not per game, until the Phase 5 SDK): presence runs only when
   the session was started with Tether's Play button for that game, or the runner hosts exactly one
   presence-enabled game. Otherwise there is no presence.
7. **Honest identification.** Machine name and OS type are what JavaSteam reports for this device (spike: it
   detects Android and names the machine "`<device>`(JavaSteam)"). Tether never claims to be Windows, Linux, Steam
   Deck or a Steam client of another platform, and sends no invented hardware identifiers.
8. **Automated tests never use a real Steam account** (CLAUDE.md). The only real use is the manual acceptance
   (task 3.11) and the read-only checks in section 4, each only with the maintainer's approval, on the alt account.

## 3. What the spike established (JavaSteam 1.8.0)

All items were read from the jar or the sources jar, offline.

- **Licenses.** JavaSteam is MIT. Every transitive library is Apache-2.0, BSD-3-Clause or MIT
  (`docs/dependencies.md`). Nothing needs the maintainer's approval for its license.
- **Android.** Its bytecode is Java 11 (class version 55). `:app` dexes with it at minSdk 29, with no duplicate
  classes. On the API 29 emulator `SteamClient` and its handlers construct without connecting, the OS is detected as
  Android, and the protobuf runtime round-trips (`SteamSpikeSmokeTest`, 4 tests, no network). The library has explicit
  Android code (machine name from `ro.product.*`, a security-provider switch).
- **Size.** The debug APK grew from 43.0 MB to 66.1 MB (+23 MB). Release is not minified. Enabling R8 would need keep
  rules for JavaSteam's reflection use and is **not** part of Phase 3. Decide before the first release that ships
  Steam.
- **Dependency scope.** JavaSteam's POM gives protobuf-java runtime scope only, so the module declares it itself. The
  real `:backend:steam` keeps JavaSteam `implementation` behind our own `SteamClientPort`; nothing else in the app
  imports `in.dragonbra`.
- **Auth.** `SteamAuthentication.beginAuthSessionViaQR` returns a `QrAuthSession` with a `challengeUrl` (re-issued
  via `challengeUrlChanged`). `beginAuthSessionViaCredentials` takes the password, encrypted with the RSA key Steam
  sends. `IAuthenticator` has `getDeviceCode`, `getEmailCode` and `acceptDeviceConfirmation`. The poll result gives
  `accountName`, `refreshToken`, `accessToken` and `newGuardData` ("store per account" to avoid repeated email
  codes). `LogOnDetails.accessToken` takes the refresh token for password-less logon. `AuthSessionDetails` defaults
  to platform type `SteamClient` and website id `Client`.
- **Sign-out.** JavaSteam has no wrapper, but the raw `Authentication` service has `revokeRefreshToken` and
  `enumerateTokens`, reachable through `SteamUnifiedMessages`. (Using them needs the numeric token id, which Tether
  could not derive from its token; see "Results of V5 and V7" in section 4.)
- **Cloud.** A ready `SteamCloud` handler exists: `getAppFileListChange`, `clientFileDownload`, `beginAppUploadBatch`,
  `beginFileUpload` / `commitFileUpload`, `completeAppUploadBatch`, `signalAppLaunchIntent`, `signalAppExitSyncDone`.
  The change list has `currentChangeNumber`, `isOnlyDelta`, `pathPrefixes`, `machineNames` and `appBuildIDHwm`. Each
  file has a name, a **SHA-1**, a timestamp, a size, a persist state, `platformsToSync`, a path-prefix index and a
  machine-name index. Cloud names include the root prefix (for example `%GameInstall%`).
- **Licenses (ownership).** `LicenseListCallback` gives `License` objects with `licenseFlags`
  (including **`ELicenseFlags.Borrowed`**, `0x4000`), `ownerAccountID`, `packageID`. Package to app mapping needs PICS
  (`picsGetProductInfo`).
- **Presence.** `SteamApps.notifyGamesPlayed(gamesPlayed: List<GamePlayedInfo>, clientOsType)` sends the same message
  a real client sends; `GamePlayedInfo` has `ownerId` (the account that owns the license) and `gameBuildId`.
  `PlayingSessionStateCallback` reports `isPlayingBlocked` and `playingAppID`. Its documentation says: while blocked,
  sending games-played **logs this session off with `LoggedInElsewhere`**.
- **Throttling.** `EResult` has `RateLimitExceeded`, `AccountLoginDeniedThrottle`, `LoggedInElsewhere`. JavaSteam's
  source warns that Steam may report `InvalidPassword` when it means `RateLimitExceeded` after too many logons.
- **Same-IP sessions.** `LogOnDetails.loginID` exists because Steam does not allow two sessions with the same loginID
  from one public IP. The default is derived from the device's primary address. Tether sets its own fixed loginID so
  it never collides with another JavaSteam session behind the same router.

## 4. Platform handling for uploaded files: what is known, what must be verified

The maintainer asked which platform Tether should report, and how files are tagged, so that a Windows or Linux PC
actually downloads what Android uploads, and how root overrides affect path mapping.

**Known (from the API surface):**

- The decision "does this PC download this file" is made **per file**, from `platformsToSync`, a bitmask of
  `ERemoteStoragePlatform`: Windows `1`, OSX `2`, Linux `8`, Android `32`, iOS `64`, All `-1`. It is **not** made from
  the platform of the machine that uploaded. `beginFileUpload` defaults `platformsToSync` to all bits set.
- Where an OS or platform type is required (`notifyGamesPlayed`, `signalAppLaunchIntent`, `appCloudSyncStats`),
  JavaSteam's own Android values exist (`EOSType.AndroidUnknown`...`Android9`, `EPlatformType.Android64`).
- Every cloud name starts with a root prefix, and the prefix table (`pathPrefixes`) comes with the change list.

**Design (to be confirmed with real data):**

- Tether reports **Android honestly** wherever Steam asks for an OS or platform. It never reports Windows or Linux.
- Tether tags uploads so the PC downloads them: when it **overwrites an existing cloud file it keeps that file's
  `platformsToSync`** exactly. For a **new file** it uses the platforms the game's own Steam Cloud definition lists,
  falling back to `All (-1)`.
- Tether keeps **the cloud name exactly as the PC wrote it**: root prefix as stored, then the relative path. It never
  translates roots. Root overrides are the PC client's job (they say where the prefix lives on each OS); Tether maps a
  prefix to the folder the user granted. So overrides affect Tether only if the same game stores *different* prefixes
  per OS in the cloud, which the data below must show.
- The design was to call `signalAppLaunchIntent` before a push, only to read the **pending remote operations** (another
  machine mid-sync). **Correction (2026-12-22): Tether does not call it**, so an unfinished upload elsewhere is not
  detected and sync does not wait for it. The call was never verified, and it tells Steam that a game is about to be
  launched, so it may not be a plain read. Tether skips Valve's optional metrics notifications (`appCloudSyncStats`,
  `externalStorageTransferReport`).
- `appBuildId` for a batch comes from the change list's `appBuildIDHwm`; the batch `machineName` is Tether's honest
  machine name, which a PC client shows in its sync-conflict dialog.

**[verify] items. V1 to V4 must be resolved before task 3.5 (the cloud adapter).** V1 to V3 need one **read-only**
real session on the alt account (no writes; PICS app info and the cloud change list of the test game), so they need
the maintainer's approval first.

| # | Question | How | Blocks |
|---|---|---|---|
| V1 | What `pathPrefixes`, names and `platformsToSync` do PC-written files of the test game have? Do they match the registry's `steamCloud.root` and `files`? | Read-only change list on the alt account | 3.5 |
| V2 | Does the game's PICS app info list per-OS `rootoverrides`, and do cloud names use one prefix on every OS? | Read-only PICS product info (the `ufs` section) | 3.5 |
| V3 | Which `platformsToSync` do new files need so Windows and Linux PCs both download them (does Steam derive it from the game's save-file rules)? | V1 and V2 data, then one write test with approval | 3.5 |
| V4 | Does `beginAppUploadBatch` need `clientId` from the original auth session? `AuthPollResult` does not carry it. If yes, it must be stored with the refresh token | Read-only plus one batch test with approval; read `AuthSession` source first | 3.5 |
| V5 | Does a second logon from Tether disconnect the PC Steam client, and the reverse? Does the token's platform type (`SteamClient` vs `MobileApp`) matter? | One read-only logon while the PC client is open (the maintainer chooses when) | 3.6 |
| V6 | Does a refresh token logon work without the original QR session, and how long does it last? | Day-2 logon after V5 | 3.6 |
| V7 | Does `Authentication.revokeRefreshToken` work from a normal logon, and does the token disappear from Steam's device list? | Sign-out test with approval | 3.6 |
| V8 | Do borrowed (family-shared) licenses appear in `LicenseListCallback` with `Borrowed` and `ownerAccountID`, and is a borrowed game's cloud the borrower's own? | Read-only, see section 5 | 3.7 |
| V9 | Presence on a borrowed game: what does it do to the lender (the main account)? | Section 5, only with approval | 3.9 |

### Results of the read-only session (2026-12-20)

One real session on the maintainer's alt account (Hollow Knight, app 367520), approved beforehand: a QR logon, one
logon with the resulting refresh token, four reads (licenses, license-to-app packages, app info, cloud file list), one
clean logoff. Nothing was written, no presence was sent, nothing secret was printed or stored. Findings:

- **V1 resolved: names and flags of PC-written files.** The cloud holds 3 files, change number 2: `shared.dat` (88 B),
  `user1.dat` and `user1_1.5.12620.dat` (64,454 B each). All have `platformsToSync = -1` (all platforms), persist state
  "persisted". There is one path prefix, **`%WinAppDataLocalLow%Team Cherry/Hollow Knight/`**: the root token and the
  folder are **one string**, and the file names are relative to it. So `CloudFile.root` is that whole prefix, and the
  registry's `steamCloud.root` must be the whole prefix with `files` globs relative to it (`*.dat`). The
  `%GameInstall%` in the SPEC example is illustrative only. A file's local path is its name relative to the prefix, so
  the granted Android folder (which holds `user1.dat` directly) maps with no translation.
  **Correction (2026-12-22):** the pattern for our profile is **`user?.dat`**, not `*.dat`. `*.dat` would also match
  `shared.dat` and the version copy `user1_1.5.12620.dat`, which Tether must not touch. The registry has used `user?.dat`
  since its first Steam entry. (The `*.dat` in V2 below is Steam's own definition and is right.)
- **V2 resolved: root overrides.** The app's cloud definition lists `savefiles` as root `WinAppDataLocalLow`, path
  `Team Cherry/Hollow Knight`, pattern `*.dat`, plus `rootoverrides` for **MacOS** (`MacHome`, path rewritten to
  `/Library/Application Support/unity.Team Cherry.Hollow Knight`) and **Linux** (`LinuxHome`, path rewritten to
  `.config/unity3d/Team Cherry/Hollow Knight`). The cloud names stay in the Windows token form; each PC client applies
  its own override to find the folder locally. **Tether does not translate roots**: it uses the name as the PC wrote it
  and maps the prefix to the folder the user granted. Windows and Linux PCs therefore read the same cloud names.
  The definition also has a quota (10,000,000 bytes) and `maxnumfiles = 16`: the engine must refuse a push that would
  exceed either (follow-up in 3.5, with a test).
- **V3 resolved (Stage 2, 2026-12-21).** The game lists no platform restriction and its PC-written files carry -1, so
  the plan stood: keep an existing file's flags. An Android-made upload of `user1.dat` with the file's own flags (-1) was
  accepted, no other file or flag changed, and the PC client then launched with no cloud conflict and loaded the save.
  A brand-new file (no old flags) gets -1; that case was not exercised.
- **V4 resolved.** The upload needed the `clientId` of the auth session (stored with the refresh token) and the app's
  current public build id, read from Steam's app info (PICS `depots/branches/public/buildid`), and was accepted.
- **Engine push, phone to PC (2026-12-21, real phone, alt account, "Sync now").** The user changed slot 1 in the port
  and exported it over `user1.dat`. Tether snapshotted the local file, kept the old cloud copy as a
  `PRE_OVERWRITE_REMOTE` snapshot, uploaded the one file (Steam asked for 1 block, committed as change number 6, up
  from 5) and recorded "Uploaded 1 new file(s)". The PC Steam client then launched the game with no cloud conflict and
  the changed save loaded. First attempt for the record: the export landed as `user1 (1).dat`, which does not match
  `user?.dat`, so Tether correctly changed nothing ("Already in sync").
- **Downloads (found in Stage 2).** A cloud file arrives plain when small and as a one-entry zip when larger (the
  response's `fileSize` is the zip's size, `rawFileSize` the file's). Not per game: handled by the adapter, with the
  listed SHA-1 as the gate.
- **V5 not tested** (the PC client was closed on purpose). **V6 partly:** logging on with `LogOnDetails.accessToken`
  (the refresh token) worked, so a stored token can log on without the original QR session.
- **V6, the lapse of a saved sign-in (2026-12-20 to 21, real phone, alt account).** The token is a JWT valid for about
  210 days with audience `client, web, renew, derive`, yet Steam refused logons with it (`AccessDenied`) long before
  that. Cutoff times seen (time since the sign-in unless noted):

  | Setup | Last logon accepted | First logon refused |
  |---|---|---|
  | Default session (`persistentSession` false) | the first minutes | about 15 to 25 min, every time (Wi-Fi and mobile data alike) |
  | `persistentSession = true` | 29 min | 2 h 18 min |
  | `persistentSession = true`, app reinstalled between | not applicable | 288 s after the reinstall |
  | plus `shouldRememberPassword = true` (commit `fc3b99b`) | **about 14 h** (2026-12-21 morning, same process, no QR in between) | not refused so far |

  Two logons close together were also refused until each logon waited for the previous log-off (commit `42b8d3e`).
  The cause of the lapse is not established: a session flag, a process restart and elapsed time all correlated.
  **Response: renew the token** (`IAuthentication/GenerateAccessTokenForApp` with renewal allowed, which the `renew`
  audience permits). `SessionRenewer` does it once when a logon is refused (`AccessDenied`, `Expired`,
  `InvalidPassword`), saves the new token and logs on again; at most one attempt per ten minutes, never a loop; a
  reply with no new token counts as "not renewed" and the user signs in again. The policy is tested against fakes. **The
  call to Steam is not verified against a real account.**

  **Overnight result (2026-12-21, real phone, alt account, build with `persistentSession` and
  `shouldRememberPassword`, no renewal code):** a saved sign-in survived the night. The `TetherSteam` log (kept on the
  phone, process unchanged) shows real logons, each a fresh connection to a Steam server followed by
  `handleLogOnResponse ... OK`, not a cached answer:

  | Phone time | Token age at the logon | Result |
  |---|---|---|
  | 14:56:41 and 14:56:54 | 50,598 s and 50,611 s (14.1 h) | OK both (the first "Sync now", reported as already in sync) |
  | 15:00:59, 15:01:01 and 15:01:05 | 50,856 s to 50,862 s (14.1 h) | OK all three; the second one read `user1.dat` (a zipped 46,056-byte download for 64,454 bytes, SHA-1 checked) |

  The token had about 210 days left and the audience `client, web, renew, derive`. The maintainer's sync after playing
  on the PC pulled the new `user1.dat` and the port loaded it. No `AccessDenied`, no renewal attempt (the renewal build
  was not installed). **Conclusion:** `persistentSession` plus `shouldRememberPassword` removed the lapse for at least
  14 hours. The earlier lapses (15 to 25 min, 2 h 18 min, 288 s after a reinstall) are not explained by anything else we
  changed, and the log before 14:56 was not kept, so the hours in between are not shown. Renewal stays in as a safety
  net (one attempt, never a loop); it is not needed for the normal case, and its Steam call is still untested. It was
  not exercised, so there is no timing for it.
- **V8 resolved.** The alt has 433 licenses, 223 of them with `Borrowed`. Hollow Knight is granted by exactly one
  package, whose flags are `Borrowed` and whose owner is not the alt: it is a borrowed copy, and `Borrowed` plus the
  owner's account id are enough to show "borrowed". The alt's cloud for it has its own files (change number 2), so a
  borrowed game's cloud is the borrower's own. The flag combinations seen were `None`, `RegionRestrictionExpired`
  and `Borrowed`. **Decided in 3.7 (`SteamOwnership`):** a license counts unless it carries `Expired`, `CancelledByUser`,
  `CancelledByAdmin`, `CancelledByFriendlyFraudLock`, `NotActivated`, `PendingRefund` or `CancelledByPartner`.
  `RegionRestrictionExpired` does not take a license away (it appeared on the account's own licenses; the reading
  "the restriction has lapsed" is unverified, and ownership only drives a badge and the opt-ins). A license is
  borrowed if it has `Borrowed` or belongs to another account; owning beats borrowing; presence is allowed only for
  owned games, so borrowed ones stay off until V9.
- **The connection.** Steam closes a connection that has not authenticated within about 60 seconds (JavaSteam's own QR
  sample says so, and the real client reconnects and keeps polling). Four earlier attempts were dropped because the QR
  reached the person scanning too late; the successful run needed a scan inside that window. A reconnect-and-keep-
  polling path was written but **not exercised**. The login screen (3.6) must show the QR within seconds, redraw it
  when Steam refreshes it, and reconnect and continue polling the same session if the connection drops.

### Results of V5 and V7 (2026-12-21, alt account, real phone and PC)

- **V5: a Tether logon does not sign out a running PC Steam client.** The PC client was online as the alt account; the
  phone then logged on with the saved token and ran a full sync (about 20 seconds). The PC client stayed online and
  showed neither "signed out" nor "logged in elsewhere". One observation, on one account, with the default platform
  type (`SteamClient`); the reverse direction (PC logon while Tether is connected) and the other platform types were
  not tried. Tether holds a connection only for the duration of a job (decision 5), which limits the exposure.
- **V7: the revoke does not work, because Tether cannot identify its own sign-in.** The raw
  `Authentication.EnumerateTokens` / `RevokeRefreshToken` messages exist in JavaSteam 1.8.0, and revoking needs the
  numeric `token_id` of the sign-in. The design identified Tether's token by the token's own `jti` claim, assuming a
  plain number. The real token's `jti` has **three `_`-separated parts (19 characters)**, so the assumption was wrong
  and the matcher refused before asking Steam for anything. Observed: the logon with the saved token was accepted, no
  list was requested and no revoke was sent, so **nothing is known about Steam's answers** (whether `Logout` is the
  right revoke action, whether an empty `signature` is accepted, how the list shows the sign-in). The fallback worked
  as designed: sign-out deleted the token locally, said the sign-in was not cancelled, and the maintainer removed the
  device by hand on the account's authorized devices page. The main app on the test phone has been signed out since.
- **Decision.** Do not guess how the three-part `jti` maps to `token_id`: a wrong guess could cancel the PC client's or
  the phone app's sign-in. Sign-out checks the `jti` form first and gives up before connecting. The in-app text says
  that sign-out only deletes the token here and that the device must be removed in Steam's settings. The
  token revocation investigation (`docs/PROGRESS.md`) decides between a verified mapping and removing the revoke code
  for good. Its outcome is open.

## 5. Family sharing (the acceptance setup)

The acceptance account is an alt in the maintainer's Steam Family that owns Hollow Knight only through sharing.
Requirements and plan:

- **Ownership must recognise borrowed licenses.** JavaSteam exposes them (section 3). A game counts as "on Steam" when
  the account has a license, bought or borrowed, that is not expired or cancelled and whose package contains the
  app. The badge and the sync screen show **"borrowed from `<owner>`"** when the flag is set. Presence sends the
  lender as `GamePlayedInfo.ownerId`, never the borrower's own id, so Steam can attribute the play correctly.
  **[verify V8]** that real license lists carry `Borrowed` and the lender's id.
- **A borrowed game's cloud saves belong to the borrower** (the alt), separate from the lender's. **[verify V8]** by
  the change list of the alt.
- **Does presence on a borrowed game mark the lender's library "in use" (V9)?** My understanding (unverified) is that
  Steam lets only one person play from a shared library at a time and that the lender takes priority and can end the
  borrower's session. If so, presence on a borrowed game could interrupt your main account. The test, only with the
  maintainer's explicit go and a time of their choosing:
  1. the main account is idle and its Steam client is closed;
  2. the alt starts presence for the borrowed game for a short, measured time, logging `PlayingSessionStateCallback`
     and any logoff reason;
  3. the maintainer **optionally** opens Steam on the main account to see whether the library shows as in use, and
     then ends the test. Whether the alt is cut off is part of the result;
  4. presence stops, the result is written into this section.
  Until V9 is done, Tether treats presence on a **borrowed** game as **off and non-selectable** (the toggle is shown
  disabled with a reason), so no user can block a lender by accident.

## 6. Account risk and how the design limits it

This is a third-party program that logs on with real Steam credentials through an undocumented protocol. Valve has
published no policy that permits or forbids it, and the maintainer should read Steam's Subscriber Agreement
themselves. Possible outcomes, from mild to severe: logon throttling and Steam Guard re-prompts; revoked tokens; the
account flagged as possibly compromised and locked until a password reset; community, trade or market restrictions;
and in the worst case Valve restricting or terminating the account for breaking its terms, with the loss of the
library. VAC is not the risk (no game code runs). Presence is the greyest part (it resembles what idling tools do).

Mitigations in the design: rare, user-driven logons; no polling; immediate back-off on `RateLimitExceeded`,
`AccountLoginDeniedThrottle` and `LoggedInElsewhere` and no reconnect loop; honest identification (section 2.7); no
stored password and QR login first; everything opt-in per game with an in-app disclosure that the client is
unofficial; sign-out that deletes the token here and tells you to remove the device in Steam (a revoke on Steam's side
was designed but does not work yet, see the V7 result in section 4); presence off by default, owned or borrowed-and-verified games only, only
during real play. Real-account use is limited to the alt account and to steps the maintainer approves.

## 7. Consequences

- `SyncRunner` is extracted from `SyncEngine`, and Room moves to v3 with three new tables: `steam_account`,
  `steam_game` (per-game switches) and `steam_sync_state` (the Steam base). A separate base table instead of a column
  on `sync_state`, because a Steam base is a change number and a file-set hash with no snapshot id, and one game can
  have a base per remote. The Steam engine reports its remote state as a `Head` (the change number as the snapshot id)
  so the coordinator and the conflict prompt are shared. That is task 3.2 (done).
- The release APK grows by about 23 MB until R8 is enabled. **Maintainer decision (2026-12-20): enable R8 with keep
  rules before the first release that ships Steam, and report the resulting size** (PROGRESS, Phase 3).
- `SteamClientPort` is the only seam to JavaSteam. All logic is tested with a fake of it, and the adapter is tested
  offline on the emulator.
- If Valve changes the protocol, JavaSteam updates lag; Steam features may stop until a new JavaSteam release. Nothing
  else in Tether depends on Steam, so WebDAV sync and the library keep working.
