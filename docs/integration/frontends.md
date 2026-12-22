<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Using Tether from a frontend: sync, then launch

By default Tether notices when a game app is opened and closed (usage access, see ADR 0006) and uploads the save after it
closes. That works with any frontend and needs nothing from it, but it does not bring a newer save from another device:
in the background Tether only uploads and reports a newer save (ADR 0008).

A frontend that wants the newest save **before** the game starts can send Tether one intent instead of starting the
game itself. Tether pulls (with all the usual checks: nothing is overwritten without a snapshot, conflicts are never
resolved silently), then starts the game.

## The intent

| | |
|---|---|
| Action | `io.github.devziyad.tether.action.SYNC_THEN_LAUNCH` |
| Target | Activity `io.github.devziyad.tether/.launch.LaunchActivity` (exported, also matched by the action) |
| Extra `io.github.devziyad.tether.extra.GAME_ID` (String) | A registry game id (the slug, such as `hollow-knight`). Tether syncs that game and starts the runner whose saves it is. |
| Extra `io.github.devziyad.tether.extra.LAUNCH_INTENT` (Intent) | The intent the frontend would have used to start the game. Tether syncs the games of that runner, then sends this intent. |

Send **one** of the two extras. The package name of Tether is the application id `io.github.devziyad.tether`.
(A debug build is a separate app, `io.github.devziyad.tether.debug`, that answers the same action. Always set the package,
as in the examples below, so Android does not have to ask which one is meant.)

### What Tether does

1. Checks the request. It starts **only packages that the registry lists for a runner** (the runner profiles'
   `packages`). Anything else is refused with a message and nothing is started, so Tether cannot be used to open
   arbitrary apps. A forwarded intent must name its target (a component, or a package) and keep to that package.
2. Shows "Syncing saves for ..." and syncs (up to 20 seconds).
3. If everything is fine, or there is nothing to sync (no server, game not from the registry, runner already open),
   it starts the game and closes.
4. If the pull **failed, is not finished on the server, or conflicts**, the game is **not** started. The user
   chooses: *Start anyway* (plays the save on this device; nothing is overwritten), *Try again* / *Open Tether* (to
   resolve a conflict), or *Cancel*.

If a newer save would replace the one on this device and the game may still be open or paused, or Tether cannot tell, it asks
the user to close the game first (ADR 0008). It does not ask when nothing would be replaced.

For a forwarded intent Tether removes what it never held and must not pass on: URI grant flags, clip data and a
selector. Extras, data, the action and the explicit component are kept, and the intent is started in a new task.

Tether refuses a forwarded intent whose action shares a file or asks for a photo or video (`SEND`, `SEND_MULTIPLE`,
`CHOOSER` and the camera capture actions). Android turns the extras of those actions into file access by itself, and that
access would be given in Tether's name.

Extras must be plain: text, numbers, true/false, addresses (`Uri`), and arrays, lists or bundles of those. An intent with
another intent, clip data or any other object in its extras is refused, because Tether cannot check what it would pass on.

### Repeated requests

- A second request while Tether's screen is open replaces the first one. If it is for the same game or runner, the sync
  that is running goes on.
- For a game that also syncs with Steam Cloud, a clean Steam answer is used again for one minute as long as the save on
  this device has not changed, and after a failure the next Steam sync waits until 10 seconds have passed. Your own server
  is asked every time. The sync after a game closes is never skipped or held back by this.

### Failure and visibility

- If Tether is not installed, `startActivity` throws `ActivityNotFoundException`: start the game yourself.
- If Android refuses to start the game (a screen that is missing or not exported, a `file://` address), Tether says so and
  nothing is started.
- The call does not return a result. Tether starts the game itself, so the frontend can treat it as "launched".
- A frontend that targets Android 11+ should declare `<queries><package android:name="io.github.devziyad.tether"/></queries>`
  to see Tether.

## Examples

These are examples. Game ids, package names and activity names are placeholders; use your own.

**By game id** (Kotlin):

```kotlin
val intent = Intent("io.github.devziyad.tether.action.SYNC_THEN_LAUNCH")
    .setPackage("io.github.devziyad.tether")
    .putExtra("io.github.devziyad.tether.extra.GAME_ID", "example-game-id")
try {
    startActivity(intent)
} catch (e: ActivityNotFoundException) {
    startGameDirectly()
}
```

**Forwarding the launch intent** (what a frontend that already builds an intent per game does):

```kotlin
val launch = Intent("example.action.START_GAME")
    .setComponent(ComponentName("example.runner.package", "example.runner.package.MainActivity"))
    .putExtra("example-rom", "/storage/emulated/0/Roms/example.rom")

val viaTether = Intent("io.github.devziyad.tether.action.SYNC_THEN_LAUNCH")
    .setPackage("io.github.devziyad.tether")
    .putExtra("io.github.devziyad.tether.extra.LAUNCH_INTENT", launch)
startActivity(viaTether)
```

**From a shell** (for testing; `-e` sets a string extra):

```sh
adb shell am start -a io.github.devziyad.tether.action.SYNC_THEN_LAUNCH \
    -p io.github.devziyad.tether \
    -e io.github.devziyad.tether.extra.GAME_ID example-game-id
```

## Notes for runner authors

A runner is known to Tether through its registry profile (`packages`). A runner that is not in the registry is never
started through this intent; send a registry pull request to add it. Per-game launch details are not part of this
contract: a runner that can open a specific game takes that from the forwarded intent's extras.
