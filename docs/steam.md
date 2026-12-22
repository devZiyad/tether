<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Steam: Steam Cloud sync and presence

> **Status (2026-12-22):** the sync, ownership, login and presence logic is tested against fakes, and the JavaSteam
> adapter was run against Steam with one account on a phone and a PC (Hollow Knight, family sharing; see
> [ADR 0007](adr/0007-steam-client-and-cloud.md)). Anything marked **unverified** has not been tried. Two things are
> not available: **removing files from Steam Cloud** (switched off) and **cancelling the sign-in on Steam's side** when you
> sign out (it does not work, see the table below). A downloaded file (Steam sends larger ones zipped) is saved only if its
> checksum matches Steam's; otherwise nothing is saved.

## What it does

For a game that also exists on Steam, Tether can

- show whether your account **owns** it or has it through **family sharing** ("On Steam");
- **sync its saves with Steam Cloud**, next to (not instead of) your WebDAV server, so a save made on the handheld can
  load on the PC and the other way round, when both use the same file format;
- **report "playing" to Steam** while you play it (presence), so friends see it and playtime accrues on Steam.

Everything is **off until you switch it on, per game**.

## Read this before you sign in

Tether is **not** Steam's own client. It talks to Steam the way other third-party tools do, through the open-source
JavaSteam library. Valve publishes no policy that permits or forbids this. Possible consequences, from mild to
severe: Steam asking you to confirm sign-ins again; sign-ins slowed or refused; the account locked until a password
reset; community, trade or market restrictions; in the worst case Valve restricting the account. No game code runs, so
VAC is not involved. **Use an account you can afford to risk** and read Steam's Subscriber Agreement yourself. The
app shows this text and asks you to accept it before the first sign-in.

How the design limits the risk: you sign in rarely and only when you ask; there is no polling and no permanent
connection (connect, work, log off); Tether backs off at once when Steam throttles it and never loops (it stops using
Steam for 30 minutes, or for 5 minutes when another client takes the session; restarting Tether does not end the pause, the
Steam screen shows why and until when, and signing in by hand is not held back); it says
honestly what it is (it never claims to be Windows, Linux, a Steam Deck or the Steam client); the password is never
stored; sign-out deletes the token here (it does not cancel it on Steam's side: **remove the device in Steam's account
security settings** after signing out, see below).

## Signing in

**Sync → Steam account.**

1. Accept the notice.
2. **QR code** (recommended): scan it with the Steam mobile app and approve. Your password never enters Tether.
3. Or **account name and password**: Steam may ask for a Steam Guard code (email or mobile app). The password is sent
   to Steam and not kept.
4. Tether stores only a sign-in token, the account name and Steam's session ids, encrypted with a key in the Android
   Keystore. **Sign out deletes them here only. It does not cancel the sign-in on Steam's side**: that sign-in stays
   valid until you remove this device in Steam's account security settings (authorized devices), so do that after you
   sign out. The screen says so. (Tether tries to cancel it, but the real test showed it cannot tell which of the
   account's sign-ins is its own, and it never guesses; see the limits table below.)

### On a device where other apps can get root

Android keeps other apps out of Tether's data. That protection ends when an app has root. On a rooted device, such an app
can read your saves and snapshots, and can very probably get your Steam sign-in token and your server's password too: the
encryption does not stop root. Some handhelds (AYN and Retroid stock firmware, as reported; we have not checked it) let
**any** installed app run commands as root.

With the token, someone could be signed in as you without your password or a Steam Guard code, possibly for months and not
only for Steam Cloud. They would not have your password: Tether never stores it.

On such a device, install only apps you trust, or use Tether without Steam. If you think the token was taken, **remove the
device in Steam's account security settings**; signing out in Tether is not enough.

## Steam Cloud sync, per game

On the game's page, **Steam Cloud**:

- **Sync this game's saves with Steam Cloud** (off by default). Needs a registry profile with a `steamCloud` entry
  (app id, cloud folder, file patterns), **or, for a game you added by hand, a link you enter yourself** (below).
- Tether touches **only the files that match the profile's patterns**, under the profile's cloud folder. Other files
  Steam holds for the game are never read for sync, changed or deleted.
- A sync is **conflict-checked** like the WebDAV one: if this device and Steam Cloud both changed since they last
  agreed, nothing is overwritten and you choose which to keep. Before Steam's files are replaced, a snapshot of them
  is kept locally.
- If an upload would exceed the game's cloud quota or file limit, nothing is uploaded and the game says so.
- Sync runs with **Sync now**, before **Play** or a frontend launch, after a session, and in the background about every 30
  minutes. **The last two only upload.** A newer save in Steam Cloud is announced and comes here only when you ask, after
  the game is closed ([`sync.md`](sync.md), "When a newer save comes to this device").

### Exporting a save from a port into the bridge folder

Tether syncs only files whose names match the game's patterns (for example `user?.dat`). If you export a save over a
file that already exists, the Android file picker may save it under a new name such as **`user1 (1).dat`**. That name
does not match, so Tether ignores it and shows "Already in sync". **Delete or overwrite the old file first** (choose
Replace in the picker), so the only file with the right name is the new one. The game's Steam card now names such a
file ("Not synced: `user1 (1).dat` (looks like `user1.dat`)…"). Only a space and a number in parentheses before the
extension is recognised; Tether never renames or moves the file for you.

### Linking a game you added by hand

A game that is not in the registry has no `steamCloud` entry, so its page shows **Link to Steam Cloud**: the Steam app
id, the **cloud folder** exactly as Steam lists it (for example `%WinAppDataLocalLow%Team Cherry/Hollow Knight/`) and
the **file patterns** (one per line, for example `user?.dat`). Nothing is guessed or filled in for you.

1. Sign in to Steam first. **Preview** reads (and writes nothing to) Steam Cloud and shows **Will sync** (the files
   the folder and patterns match) and **Never touched** (every other file Steam lists for the app, with its full path).
2. A folder that cannot work (empty, a `\`, a `..` part) or a pattern that is empty or escapes the folder is an
   **error**: it cannot be saved. A folder that does not start with a `%Root%` token or end with `/`, a link that
   matches no file, patterns that match every file, or an incomplete list are **warnings**: the button then says
   **Save anyway**.
3. Changing any field clears the preview, so what is saved is always what you previewed.
4. Saving leaves Steam Cloud sync **off**; you switch it on separately. Changing or removing a link forgets what this
   device last agreed with Steam for the game. **Unlink** deletes nothing in Steam Cloud or on this device.

Use patterns as narrow as the game needs. `user?.dat` matches `user1.dat` but not `user1_1.5.12620.dat`, whereas
`*.dat` or `user*.dat` would match both. Only a manually added game linked this way is synced with Steam outside the
registry; the WebDAV sync still covers registry games only.

### Deleting never syncs

A file you delete on this device is **never** deleted in Steam Cloud (or on your WebDAV server) by a sync: the next
sync brings it back.

**Removing files from Steam Cloud is switched off for now.** It was never tried against Steam, so
**Remove files from Steam Cloud…** on the game's page is disabled.

## Presence

A second switch on the same page, **Show on Steam that I'm playing this game**, off by default.

- Only for games the account **owns**. For family-shared games the switch is off and cannot be turned on: what
  reporting does to the lender is **unverified** (ADR 0007, V9).
- Tether decides which game to report from how the session started. A session is a runner (an emulator or a port),
  not a game, until the SDK exists. If you press **Play** on a game's page, that game alone decides (reported if its
  switch is on, nothing otherwise). If the runner was opened some other way, Tether reports only when exactly one game
  on that runner has the switch on.
- It is **never sent while Steam says the account is playing somewhere else** (for example your PC). If that starts
  during your session, Tether goes quiet and sends nothing more, because Steam logs a session off if it is sent
  while blocked.
- The connection exists only during the session and is closed at the end. A failure is dropped silently: presence
  never delays playing or syncing.

## What is not verified yet

| Item | State |
| --- | --- |
| Sign-in through JavaSteam | **QR works** (real phone). Password and Steam Guard: untested |
| Staying signed in | A saved sign-in was once refused after hours (ADR 0007, V6). Tether now asks Steam to renew the token once and tries again; the renewal call is **not yet verified against Steam**. If it does not help you sign in again |
| Downloading cloud files | **verified**: plain or one-entry zip, accepted only if the checksum matches |
| Uploading cloud files | **verified** (V3, V4) on **one game and one file**: Hollow Knight's `user1.dat`, replacing an existing file. Checked in both directions (PC to phone, and a phone change that loaded on the PC with no conflict). New files keep the platform flags of the file they replace; a brand-new file gets `-1` and that case was never exercised. Other games and larger sets of files are untested |
| Removing cloud files | **switched off**: never tried against Steam. The button is disabled and says so, and the adapter refuses a removal too |
| An upload another machine has not finished | **not detected, and sync does not wait for it**: Tether does not ask Steam, because the call was never verified. Let Steam on the PC finish its upload before you sync here |
| Token revocation on sign-out | **does not work (V7, tested 2026-12-21)**: the saved token's `jti` claim is not a plain number (three `_`-separated parts), so Tether cannot tell which of the account's sign-ins is its own and **revokes nothing**; it never guesses, because a wrong guess could cancel the PC client's or the phone app's sign-in. Sign-out first checks this and gives up before connecting. Sign-out always deletes the token here, and the screen tells you to **remove the device in Steam's account security settings**, which is the way to do it. Whether a verified mapping exists is open: see the token revocation investigation in `docs/PROGRESS.md`. Until then do it by hand |
| Another Steam client running | **checked once (V5, 2026-12-21):** with the PC client online as the same account, a Tether logon and a full sync did **not** sign the PC client out or show "logged in elsewhere". One observation on one account; if Steam changes this, use a different account for Tether |
| Presence | written, never sent to Steam. **Presence is disabled for games you have through family sharing** (V9: the effect on the owner of the library is unknown). It can only be switched on for a game your account owns |
| Release build | minified with R8 (keep rules for JavaSteam and protobuf in `app/proguard-rules.pro`); see `docs/PROGRESS.md` for the size. **Verified** on a real phone: QR sign-in, saved-sign-in logon, cloud list and download work from the minified build. An upload was only tried on the debug build |

## For developers

The code is in `:backend:steam` (pure Kotlin: decider, engine, ownership, login state machine, presence, and the
JavaSteam adapter in `JavaSteam*.kt` and `SteamLink.kt`) and the app's `sync/Steam*.kt` and `ui/steam/`. The rest of the
app sees Steam only through `SteamServices`, which is bound to `JavaSteamServices` (`UnavailableSteamServices` is a
stand-in for tests). Steam is not a `Backend`: it is one state, not per-device heads,
so it has its own `SteamSyncEngine`, run by the same coordinator beside WebDAV (`CompositeSyncer`).

### Debugging a Steam failure

In a **debuggable build**, JavaSteam's own log (which Steam servers were tried, why a connection dropped) is forwarded
to logcat under the tag `TetherSteam` (`SteamDiagnostics`, wired in `TetherApp`). Release builds never do this.

```
adb logcat -s TetherSteam
```

The login screen also shows the exception text under its message (never a token or account name). Keep both: the
screen's one-line reason hides the cause. Lesson from the first real run: JavaSteam looks up the server list on the
thread that calls `connect()`, so every connect, log-off and disconnect must run on `Dispatchers.IO`
(`NetworkOnMainThreadException` on Android otherwise, shown only as "No CM servers available").
