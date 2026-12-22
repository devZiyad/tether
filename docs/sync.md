<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Syncing saves between devices

Tether syncs the saves of games from the registry through a **WebDAV server you control** (Nextcloud, `rclone serve
webdav`, a NAS). Nothing goes to any other service. The protocol is in
[ADR 0005](adr/0005-per-device-heads-sync-protocol.md), session detection in
[ADR 0006](adr/0006-session-detection.md).

## Set up

1. **Sync** (Library → More → Sync): enter the server address, user name and password, give this device a name, then
   **Test server**. The test lists what worked (login, read, write) without writing any save.
2. The password is stored encrypted with a key in the Android Keystore. `https://` is always allowed; plain
   `http://` only for private addresses (`192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`, `*.local`).
3. Do the same on the other device, with the same server and folder.

## When it syncs

- **After you close a game** (needs *Detect play sessions*, below): the games of that runner are uploaded.
- **Before you open a game**, if your frontend uses the sync-then-launch intent or you press **Play** on the Game
  screen ([`integration/frontends.md`](integration/frontends.md)).
- **Sync now** on the Game screen, and **Sync all now** in the Sync log.
- **In the background**, about every 30 minutes and when the network returns: **uploads only**.
- **Never while the game is running**: a runner that Tether sees open is skipped.

## When a newer save comes to this device

Only when you ask for it: with **Play**, a frontend launch or **Sync now**. Background sync never replaces a save here. If
another device has a newer one, Tether shows one notification for that game (if you allow notifications).

**Close the game first.** Android tells Tether when an app was opened, but not whether it is closed or only paused, and a
paused game can write its old progress over the new save. So if the app was opened since the device started, or Tether
cannot tell (a game added by hand, an app the registry does not list, no usage access), it asks you to close the game
before it replaces the save. It asks only when a save would really be replaced. The same goes for conflict choices and for
restoring a snapshot. To close a game, use its own exit or swipe it away from the recent apps.

If replacing a save is interrupted (Tether is killed, the battery dies), Tether repairs it at the next start and does not
sync that game until then. If you opened the game in between, its page offers **Repair**. The reasons are in
[ADR 0008](adr/0008-replacing-a-save-on-the-device.md).

## Play sessions

*Detect play sessions* (Sync screen) needs the **usage access** permission, granted in Android settings. Tether only
looks at whether the runner apps listed in the registry are in the foreground, and when. A small notification stays
while it runs. Playtime is credited to a game only if exactly one game's save changed during the session; otherwise
it is counted for the runner as "unattributed". Per-game precision for every runner needs the SDK (Phase 5).

## Conflicts

If two devices changed the same save, Tether never picks one: the Game screen shows **Choose which to keep** with the
device, time, size and playtime of each side. Whatever you choose, your current save is snapshotted first and the other
side stays in the snapshot history.

## What is stored on the server

`<folder>/Tether/v1/` holds `objects/` (file contents by hash), `games/<id>/<format>/` (one small head file per
device, and immutable set manifests), `devices/`, `retired/` and `sessions/<yyyy-mm>/<device>.jsonl` (playtime).
Every mutable file is written by exactly one device, so no server locking is needed. To remove a device that is gone
for good, **Retire** it in the Sync screen.
