# ADR 0005: Sync with per-device heads and a parent graph; no server atomics

- Status: accepted
- Date: 2026-12-20
- Phase: 2

## Context

SPEC section 3 first described one shared `head.json` per game, replaced with compare-and-set (`If-Match`) so two
devices cannot overwrite each other. Task 2.1 checked that assumption instead of trusting it: a probe against the
maintainer's `rclone serve webdav` showed that the server **ignores `If-Match` and `If-None-Match` on PUT** (a stale
`If-Match` overwrote the file; with 8 concurrent writers presenting the same ETag, 4 "won" and none was refused). ETags
themselves are present and change on every write, but the atomic "write only if unchanged" step does not exist.

Other planned stores have the same limitation or worse: a plain folder synced with Syncthing or Nextcloud (planned
folder backend), Google Drive through rclone. Whatever we choose must also fit Tether's purpose (SPEC section 1): sync
that just works, for any frontend or runner, on whatever storage the user already has.

## Decision

**Every mutable remote file has exactly one writer. Everything else is immutable and content- or id-addressed.
Conflicts are detected by reading, never prevented by locking.**

1. **Per-device heads.** Each device publishes `games/<gameId>/<format>/heads/<deviceId>.json`
   (`{schema, snapshotId, setHash, device, updatedAt}`) and only ever writes its own. `Backend` instances are bound to
   their own device id and cannot write another device's head.
2. **Snapshots carry parents.** A synced snapshot's manifest has `parents: [snapshotId...]` (a list). A normal push has
   `parents = [base]` (or `[]` for a first push). Sets and objects are written once and never changed.
3. **Ordering comes only from the parent graph.** `updatedAt` and `createdAt` are display-only; no decision reads a
   device clock.
4. **Frontier.** Take every device's head except retired devices'. Drop every head that is a (proper) ancestor of
   another head. What is left is the *frontier*.
5. **Decision** (SPEC section 2): empty frontier → push; one head → in sync / push / pull / conflict by comparing it
   with the local base (the snapshot id and `setHash` of the last sync) and the local hash; two or more heads →
   conflict. Never-synced and local differs → conflict. An empty local save set is never pushed.
6. **Resolving a conflict always creates a merge snapshot** whose `parents` include **every** frontier head (plus the
   base if it is not already an ancestor of one). After it is pushed, it descends from all of them, so the frontier is
   exactly one head and the conflict does not reappear on the next sync (tested for 2 and 3 diverged devices and for
   all three resolutions). Keep local: the merge has the local content. Keep remote: the merge has the chosen remote
   head's content and the local content is snapshotted first. Keep both: as keep remote, and the local content is also
   uploaded as a pinned snapshot that is a parent of the merge, so it stays visible on every device.
7. **Push order is objects → set manifest → own head**. If a push is interrupted at any point before the head write,
   no head changed. Orphaned objects are harmless; there is no remote garbage collection in Phase 2.
8. **Pending, never loss.** A head whose manifest cannot be read (not uploaded yet, or not synced yet by Syncthing) is
   *pending* and ignored for this round; the sync log says so. If an ancestor needed to decide is unreadable the result
   is *incomplete*: nothing is pushed, pulled or overwritten, and the device retries later. A missing or corrupt object
   (checked by SHA-256 on download) also makes the head pending. A head file that does not parse, or a file that is not
   `<deviceId>.json` (for example `.sync-conflict-*`), is ignored and reported.
9. **Retiring a device** writes `retired/<deviceId>.json`. Its head leaves the frontier computation; its snapshots stay
   in the graph. If its head was not an ancestor of the frontier, the UI says that unmerged saves exist and offers to
   keep them as local snapshots, so retiring never silently drops data.
10. **Snapshot before overwrite.** Every path that overwrites local files (pull, keep-remote) snapshots the current
    local state first through the existing restore engine, which verifies and rolls back. Every path that publishes a
    head has uploaded its set and objects first. Remote history is never deleted by Tether in Phase 2.

### Backend interface (shaped for a folder backend)

(Listing updated 2026-12-22 to match the code; the decision is unchanged. `hasObject` also takes the size, so a partial
upload counts as absent, and the play-session logs were added.)

```kotlin
interface Backend : DeviceDirectory, SessionLogStore {
    val deviceId: String                                               // the only device it may write for
    suspend fun listGames(): List<GameKey>                             // (gameId, format) pairs that have any head
    suspend fun listHeads(game: GameKey): HeadListing                  // readable heads + names of ignored files
    suspend fun putOwnHead(game: GameKey, head: Head)                  // single writer: this device only
    suspend fun hasObject(sha256: String, size: Long): Boolean         // false if the size differs
    suspend fun putObject(sha256: String, size: Long, open: () -> InputStream)   // idempotent
    suspend fun getObject(sha256: String): InputStream                 // throws if missing
    suspend fun putSet(game: GameKey, manifest: SnapshotManifest)      // idempotent
    suspend fun getSet(game: GameKey, snapshotId: String): SnapshotManifest?  // null = not (yet) visible
}

interface DeviceDirectory {
    suspend fun listDevices(): List<DeviceRecord>
    suspend fun putOwnDevice(record: DeviceRecord)
    suspend fun listRetired(): Set<String>
    suspend fun retire(deviceId: String)
}

interface SessionLogStore {                                            // sessions/<yyyy-mm>/<deviceId>.jsonl
    suspend fun listSessionLogs(): List<SessionLogRef>
    suspend fun putOwnSessionLog(month: String, content: String)       // single writer: this device only
    suspend fun getSessionLog(month: String, deviceId: String): String?  // null = not (yet) visible
}
```

It needs only put, get, list and delete-free storage semantics. There is no compare-and-set and no lock, so a folder
backend can be added later (Syncthing, Nextcloud sync folders) without changing the sync engine; its only extra
work is mapping "file not there yet" to `null` / not-yet-visible and reporting conflict copies.

## Alternatives considered

- **Compare-and-set on a shared `head.json`** (original design): rejected by the probe on the target server, and not
  available on folder-style backends at all.
- **WebDAV `LOCK` around read-compare-write:** mutual exclusion only between cooperating clients, stuck locks after a
  crash until the timeout, not available on folder backends. Not tested on the target server.
- **`MKCOL` as an atomic claim of the next head number:** relies on 405-on-existing semantics that were not verified, a
  crashed push can leave a stuck claim, not available on folder backends. Not tested.
- **Last-writer-wins by timestamp:** rejected outright; device clocks are not trustworthy and it loses saves.

## Consequences

- Two devices that push from the same base at the same moment both succeed. The next sync on either one sees two
  frontier heads and shows the conflict prompt. Both sets exist on the server, so nothing is lost; the prompt may come
  one sync later than it would with compare-and-set. Acceptance: "simultaneous edits produce a conflict prompt,
  never data loss".
- Reading costs more: a sync lists the heads of a game and may walk parents (a few small manifests). Manifests are
  small, and the walk stops as soon as the base or a covered head is found.
- Remote storage only grows in Phase 2 (no remote retention). Garbage collection needs the graph and will be a
  separate, careful task.
- Per-game attribution of playtime is unrelated to this protocol (ADR 0006).
- The Phase 1 `SnapshotManifest` gains `parents` (default empty), and new snapshot reasons for session-end and merge
  snapshots; old manifests still parse.
