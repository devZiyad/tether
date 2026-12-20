# ADR 0002: Storage layering and the Storage Access Framework

- Status: accepted
- Date: 2026-12-20
- Phase: 1
- Amends: ADR 0001 (which listed `:core:storage` as an Android module)

## Context

Saves must never be lost, and "restore is byte-exact" is a promise that has to be proven by tests, including
the failure paths (a write that dies half way, a corrupt blob). That logic is hard to test if it needs a device.
At the same time, on Android 10+ the only way to touch another app's save folder is the Storage Access
Framework (SAF), and its behaviour differs between Android 10 (API 29) and 11+.

## Decision

1. **`:core:storage` is plain JVM.** It holds the `SaveTree` interface (`list`, `openRead`, `openWrite`,
   `delete`), canonical set hashing, the content-addressed snapshot store, the restore engine and the
   folder policy. Implementations for tests: `DirectorySaveTree`, `InMemorySaveTree`.
2. **`:core:saf` is a thin Android adapter** providing `SafSaveTree` (a `SaveTree` over a granted tree URI)
   and `SafFolders` (persisted grants, permission limits). It contains no policy.
3. **Restore never loses data.** The engine verifies every blob first, snapshots the current state as a
   pre-restore snapshot, writes, re-hashes against the snapshot's set hash and rolls back on any failure.
4. **Byte-exact, not mtime-exact.** SAF cannot set modification times, so restores are byte-exact but
   mtimes are not restored. Hashes and manifests do not depend on mtime.
5. **SAF details that are decided by tests, not assumptions:**
   - Always open for writing with mode `"wt"`. On Android 10+ mode `"w"` does not guarantee truncation, so a
     shorter file would keep stale trailing bytes. The instrumented tests use a provider that deliberately does
     not truncate on `"w"`, and fail if the mode is changed.
   - Providers may rename a document on create; the tree detects this instead of assuming the name.
   - `DocumentsContract` is used directly (not `DocumentFile`) to avoid a query per call.
6. **Android 10 vs 11+ rules live in `FolderPolicy`** (pure, unit-tested): from API 30 `Android/data`,
   `Android/obb`, a volume root and `Download` cannot be granted; on API 29 a volume-root grant gets a warning.
   Persisted-grant limits are 128 (API 29) and 512 (API 30+). The Folders screen shows the matching advice.
7. **Java API level guard.** The JVM modules also run on Android 10, whose runtime lacks newer JDK methods
   (`Files.readString` was caught this way). `checkAndroidApis` (part of `./gradlew check`) rejects the known
   offenders; the real safety net is running instrumented tests on API 29.

## Consequences

- Most storage logic is covered by fast JVM tests, including fault injection; SAF itself is covered by
  instrumented tests on API 29 (emulator) and a current device.
- Another backend for local files (for example a Shizuku or root route) can be added as one more `SaveTree`.
- ZIP-packed ROMs are not hashed in Phase 1 (logged as a follow-up in `docs/PROGRESS.md`).
