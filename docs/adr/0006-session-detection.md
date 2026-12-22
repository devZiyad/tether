# ADR 0006: Play-session detection with UsageStats and a `specialUse` foreground service

- Status: accepted
- Date: 2026-12-20
- Phase: 2

## Context

Tether should sync around play: bring saves up to date before a game is used and upload them after it closes, and
never sync while a game is running (a runner may be writing its save). Android gives no "game started" broadcast. The
runners are third-party apps (emulators, Peanuts Native), and one runner hosts many games.

## Decision

**What is detected.** The foreground app, through `UsageStatsManager.queryEvents` (`ACTIVITY_RESUMED` /
`ACTIVITY_PAUSED`), for the packages listed in the registry's runner profiles (`packages`, SPEC section 4). The code is
generic: no runner is named anywhere. Events of any other package are dropped inside `UsageStatsSource`, so nothing
about other apps leaves that class. This needs the **usage access** special permission, which the user grants in
system settings (the app opens the right screen); it is off until the user turns the feature on.

**Sessions** (`:core:session`, pure Kotlin). `SessionTracker` turns events into sessions: a session ends when the app
has been in the background for a grace period (20 s), which absorbs an app's own activity changes and trips to the
notification shade; its end time is when the app actually left, not when we noticed. `SessionMonitor` runs it and
recovers a session left open by a dead process by replaying the events since it started. Because the screen turning off
pauses the foreground activity, **a session also ends after the screen has been off for the grace period**; that is
intended, since an idle handheld is not being played.

**Foreground service type: `specialUse`** (subtype text declared in the manifest). Android 14 requires a type.
`dataSync` is the obvious candidate but is limited to about six hours per day on Android 15 and would be stopped in
the middle of a long session; `specialUse` has no such timeout, and Android 15's restriction on starting foreground
services from `BOOT_COMPLETED` does not cover it, so detection can resume after a reboot (only if the user enabled
it). Uploads are not done by this service: the coordinator (task 2.11) runs them as separate, bounded work.

**Cheap polling.** The service polls only while the screen is on (a screen on/off receiver cancels the loop and the next
wake-up replays the missed events), every 5 s while a runner is in the foreground (so its end is noticed promptly) and
backing off from 2 s to 5 s while none is. (The first design backed off to 30 s; the two-device acceptance run showed
that meant about 15 s on average before a game opening was noticed, too late to warn about a newer save. Each poll is
one local `queryEvents` call and only runs with the screen on.) No wake locks, no alarms. `PollPolicy` and the screen
gating are unit tested with virtual time.

**Restarts.** If the service restarts while a session is open (update, process death), the session continues and the
listener is told through `onResumed`, so the runner still counts as open and the newer-save check still runs. The
"before" hashes are lost, so that session stays unattributed.

**Lifecycle.** A start only happens from the foreground (the settings switch, `MainActivity.onStart`, boot). A system
refusal is swallowed and retried the next time the app opens. A stop within two seconds of a start is delayed:
stopping before the service reached `startForeground` crashes the app, which an emulator test caught.

**Attribution.** The platform says which *app* was in the foreground, not which game. A session is credited to a game
only if **exactly one game's save changed** during it (`Attribution.gameFor`); otherwise the time is recorded for the
runner as "unattributed". Precise per-game attribution needs the runner to say what is being played, which is what the
Phase 5 SDK is for.

**When syncs run** (`SyncCoordinator`, one batch at a time). *Changed by [ADR 0008](0008-replacing-a-save-on-the-device.md)
in v0.4.2: the syncs that nobody asked for only upload, and nothing replaces a save while its game may be open or Tether
cannot tell.* After a session ends (the runner's games), every 30
minutes through WorkManager when the network is up, again when the network returns after a retryable failure, and on
demand ("Sync now"). At the start of a session only a **read-only preview** runs: it logs that a newer save exists but
writes nothing. **A runner that is open is never synced, whoever asked**: the coordinator asks the detection service
and, because the service may be off, also asks UsageStats directly (`ForegroundProbe`, last 12 hours replayed through
the same tracker, grace period counted as open). If usage access is missing, nothing can be known: uploads are not
blocked, and replacing a save needs the user's word that the game is closed (ADR 0008).

## Distribution and store policy

Tether is distributed through GitHub Releases and F-Droid. Neither restricts the two sensitive declarations below.
**Google Play does**, so a Play release would need a justification for each before it could be submitted:

- `FOREGROUND_SERVICE_SPECIAL_USE`: Play requires a declaration in Play Console describing the use case and why no
  other foreground service type fits (ours: watching which registry runner is in the foreground, with no timeout; see
  above for why `dataSync` does not fit). The manifest already carries the subtype text.
- `PACKAGE_USAGE_STATS`: a restricted permission on Play, allowed only for apps whose core function needs it, with a
  declared use case. Ours is detecting play sessions of registry runners; events of all other apps are discarded
  inside `UsageStatsSource`.
- The `<queries>` entry for launcher apps (used by sync-then-launch) is also reviewed on Play.

Until a Play release is planned, nothing needs to change.

## Consequences

- Detection is best-effort and **late**: a runner is noticed within one poll after it comes to the foreground, so a
  pull "before the game is used" cannot be guaranteed from detection alone. A newer save is reported, and comes to
  the device through Play, "Sync now" or the "sync then launch" intent (task 2.12), which lets frontends pull *before*
  launching (ADR 0008; until v0.4.2 the coordinator also pulled in the background).
- A persistent low-importance notification is required by Android while the service runs. Without notification
  permission the service still runs.
- If usage access is revoked, the monitor stops, the setting turns itself off, and the Sync screen asks for access
  again.
- Runner profiles without `packages` are scanned and synced like any other but are never session-detected.
