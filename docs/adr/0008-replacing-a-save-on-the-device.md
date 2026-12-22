# ADR 0008: When Tether may replace a save on the device

- Status: accepted (decided by the maintainer, 2026-12-22)
- Date: 2026-12-22
- Phase: 3 (v0.4.2)
- Changes: ADR 0006 ("When syncs run": the periodic pull is gone) and ADR 0007 decision 5 (background sync of games
  switched on for Steam Cloud uploads only)

## Context

An audit of v0.4.1 found ways in which Tether could replace a save under a game that was still in memory:

- A session ends 20 s after the app leaves the foreground or the screen turns off. The background sync then counted the
  game as closed and could write a newer save. When the player came back, the game wrote its old progress over it, and
  that was uploaded as an ordinary change, without a conflict.
- Android reports when an app came to the front and left it, but not when it was closed. A runner without `packages`, a
  game added by hand and a device without usage access tell nothing at all. Without usage access Android even answers with
  an empty list instead of an error, which looks like "nothing was opened".
- The check ran before the download only, and a manual restore had none.
- A restore that was killed halfway left a half-written save, which the next sync uploaded.

## Decision

**1. Background sync never replaces a save on the device**, for WebDAV and Steam alike. Background sync is what runs
after a session, every 30 minutes, and when the network returns. It may upload. If a newer save exists, it shows one
notification per game, once per newer save, and changes nothing.

**2. A newer save arrives only when the user asks**: the Play button, a frontend launch (`SYNC_THEN_LAUNCH`) or "Sync
now" / "Sync all now".

**3. Whatever replaces a save makes sure that the game is closed**: Play, frontend launches, "Sync now", conflict
choices, manual restores and the repair of an interrupted restore. If the game may still be open or paused, or Tether
cannot tell, the user is asked to close it first. They are asked only when a save would really be replaced: not when the
save is already the newest, when something is only uploaded, or when a restored snapshot equals the current save.

**4. The check runs twice**: before the download, and again right before the first file is replaced. At that moment the
save must also still be the one the decision was made about.

**What counts as closed.** Only two things do: the runner's app was not opened since the device started, or the user said
that the game is closed and the app was not opened after that. The user's word counts for that one action. Everything
else is "may be open". `OpenCheck` in `:core:session` holds the rule.

**A running game is not uploaded either**, as before (ADR 0006): its save may be half written.

**5. A restore is prepared beside the save and swapped in by renaming.** The new files are written next to the save under
temporary names and read back. A full disk or a lost folder shows up there, while the save is untouched. A note in
Tether's own storage says what is being replaced and with which snapshots. The files are then swapped by renaming,
checked, and the note is removed. If a step fails, the save is put back.

**Power loss.** Each new file is flushed to the storage (`fsync`) before it gets the save's name, and again after the
renaming, before the note is removed. The note, the snapshots and the names in Tether's own storage are flushed too. So
after a power cut the save is the old one, the new one, or known to be unfinished and repaired at the next start.

**Temporary files.** They are called `<file>.tether-new` and `<file>.tether-old`. No listing of a save shows them, also
not for a pattern that matches the whole folder, so they are never in a snapshot, a hash, an upload or a scan. The note
names them before they exist, and the next start removes them. Any that are forgotten are removed by the next restore of
that game.

**6. An interrupted restore is found at the next start and before every sync.** It is finished if every file was already
replaced, otherwise undone from the snapshot. Until that has worked, the game is not synced, so a half-written save is
never uploaded, and a scan leaves its folder alone. If the game's app was opened since, or something wrote to the save,
Tether does not repair by itself: the game page explains it and offers the repair, which first keeps the current files
as a snapshot.

## Consequences

- Tether asks often after playing, because a paused app cannot be told from a closed one. That is the price of never
  guessing. The Phase 5 SDK can let a game say that it is closed.
- After the user confirmed, reopening is noticed only for apps Tether can see. For a runner without `packages`, or without
  usage access, their word is all there is.
- Between the last check and the end of the renaming there is a short moment in which a game could still open. Android
  has no way to lock it out.
- Usage events are read for the last three days. On a device that has been on for longer, Tether cannot tell, so it asks.
- What Android cannot guarantee after a power cut: an app can flush a file it got from a storage app, but not the folder,
  so whether a rename or a deletion lasts is up to the file system. ext4 and f2fs (internal storage) keep a rename when
  the file is flushed after it. An SD card (exFAT or FAT) has no journal and may lie about having written, and a cloud
  drive cannot be flushed at all. The deletion of a temporary file can be undone; that is harmless, see above.
- Other apps do see the temporary files for the moment they exist: a tool that syncs the same folder may copy them.
- If Tether's data is deleted while a restore is unfinished, nobody knows the note any more. The previous file may then
  still be there as `<file>.tether-old`, and has to be renamed by hand.
- A storage app that cannot rename files is refused: nothing is replaced there.
- A device that is never used through Play, a frontend or "Sync now" keeps its old save. The notification says so.
- An unfinished upload by a PC is still not detected (ADR 0007).
