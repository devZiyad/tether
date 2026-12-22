// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SavePlace
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.SaveTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** One save set that can be synced: a registry game's save location on this device. */
public class SyncUnit(
    public val game: GameKey,
    /** The runner that writes these saves; used for "never sync while it is running". Null if unknown. */
    public val runner: String?,
    public val name: String,
    public val tree: SaveTree,
    /** Where [tree] is, noted while a sync replaces it so that an interrupted restore can be repaired. */
    public val place: SavePlace? = null,
)

/**
 * What starts a sync. [byUser] says whether the user asked for it, which is what allows a newer save to replace the
 * one on this device (ADR 0008).
 */
public enum class SyncTrigger(
    public val byUser: Boolean,
) {
    MANUAL(true),
    SESSION_END(false),
    PERIODIC(false),
    NETWORK(false),
    BEFORE_LAUNCH(true),

    /** [BEFORE_LAUNCH] again, after the user said that the game is closed. */
    LAUNCH_CONFIRMED(true),
}

public enum class JournalKind {
    PUSHED,
    PULLED,
    UP_TO_DATE,
    CONFLICT,
    RESOLVED,
    WAITING,
    SKIPPED,
    NEWER_AVAILABLE,
    ERROR,
}

/** A line for the sync log. [detail] never contains addresses or credentials. */
public class JournalEntry(
    public val at: Long,
    public val gameId: String?,
    public val kind: JournalKind,
    public val detail: String,
)

/** Where the coordinator finds what it needs. The app implements these over Room, the registry and the Keystore. */
@Suppress("TooManyFunctions") // one cohesive port; the remote-agnostic entry points have defaults
public interface SyncPorts {
    /** What this remote is called in messages ("your server", "Steam Cloud"), so a result says where it happened. */
    public val remoteName: String get() = DEFAULT_REMOTE_NAME

    /** The backend, or null if no server is set up. Remotes that are not a [Backend] (Steam Cloud) leave this null. */
    public suspend fun backend(): Backend? = null

    public fun engine(backend: Backend): SyncRunner = error("This remote has no backend")

    /**
     * What to sync with, or null if no remote is set up. Defaults to the engine of [backend]; a remote that is not a
     * [Backend] (the Steam Cloud engine, ADR 0007) overrides it, and the app runs one coordinator per remote.
     */
    public suspend fun runner(): SyncRunner? = backend()?.let { engine(it) }

    /** Called once after every batch that reached the remote. Defaults to [afterBatch] with the backend, if any. */
    public suspend fun afterBatch() {
        backend()?.let { afterBatch(it) }
    }

    /** Every syncable save set (registry games only). */
    public suspend fun units(): List<SyncUnit>

    public suspend fun base(game: GameKey): Base?

    public suspend fun saveBase(
        game: GameKey,
        base: Base?,
        at: Long,
        result: String,
    )

    public suspend fun journal(entry: JournalEntry)

    /** True while the runner's app is in the foreground. Nothing of that runner may be synced then. */
    public suspend fun isRunning(runnerId: String): Boolean

    /**
     * False only if the game is certainly closed, or the user just said so. Open, paused and "cannot tell" are all
     * true: its save on this device must not be replaced then.
     */
    public suspend fun mayBeOpen(unit: SyncUnit): Boolean

    /**
     * Repairs a restore of this game that was interrupted. Returns why the game cannot be synced if it could not be
     * repaired: its save may be a mix of two saves, which must never be uploaded.
     */
    public suspend fun repair(unit: SyncUnit): String? = null

    /**
     * Background sync found that [head] is newer than the save on this device and left the save alone. Tells the user,
     * once per head; returns false if they were told before.
     */
    public suspend fun newerSaveWaiting(
        unit: SyncUnit,
        head: Head,
    ): Boolean = true

    /** Called once after every batch that reached the server, e.g. to publish this device's play sessions. */
    public suspend fun afterBatch(backend: Backend) {}

    /** Called after a sync changed local or remote state, to index new snapshots and keep the base protected. */
    public suspend fun afterSync(
        unit: SyncUnit,
        outcome: SyncOutcome,
        base: Base?,
    )
}

private const val DEFAULT_REMOTE_NAME = "your server"

/** A conflict waiting for the user (SPEC section 2). [remote] is the name of the remote it is with. */
public class PendingConflict(
    public val unit: SyncUnit,
    public val conflict: Decision.Conflict,
    public val remote: String = DEFAULT_REMOTE_NAME,
)

public sealed interface UnitResult {
    public val unit: SyncUnit

    public data class Done(
        override val unit: SyncUnit,
        val outcome: SyncOutcome,
        /** The remote this happened with, in words for the user. */
        val remote: String = DEFAULT_REMOTE_NAME,
    ) : UnitResult

    public data class Skipped(
        override val unit: SyncUnit,
        val reason: String,
    ) : UnitResult

    public data class Failed(
        override val unit: SyncUnit,
        val message: String,
        /** True for network trouble that a retry when the network returns can fix. */
        val retryable: Boolean,
    ) : UnitResult
}

/**
 * Runs syncs for the app (ADR 0005, 0006).
 *
 * - One sync batch at a time. Coordinators and everything else that writes saves share one [lock].
 * - **Never while the runner is running**: a unit whose runner is in the foreground is skipped, whoever asked.
 * - **Background sync never replaces a save on this device** (ADR 0008): it uploads, and reports a newer save. A sync
 *   the user asked for replaces it only if the game is certainly closed; otherwise the outcome asks to close it.
 * - A failure of one game never stops the others, and never changes a head (the engine guarantees that).
 * - [preview] reads only, so it is safe at the start of a play session: it can tell the user a newer save exists,
 *   but nothing is written until the game is closed.
 * - Conflicts are never resolved here; they are collected in [conflicts] for the user.
 */
@Suppress(
    "TooManyFunctions", // entry points (all/runner/game/preview/resolve) plus their small private helpers
    "TooGenericExceptionCaught", // storage apps, servers and the database fail in many ways; none may stop the batch
)
public class SyncCoordinator(
    private val ports: SyncPorts,
    private val lock: Mutex = Mutex(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Syncer {
    private val _conflicts = MutableStateFlow<Map<GameKey, PendingConflict>>(emptyMap())
    private val _running = MutableStateFlow(false)

    override val conflicts: StateFlow<Map<GameKey, PendingConflict>> = _conflicts.asStateFlow()

    private val _finished = MutableStateFlow(0L)

    /** True while a sync batch or a conflict resolution is running (for a "syncing" indicator). */
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    /**
     * How many sync batches and conflict resolutions have finished since the app started. Local save files may change
     * during one, so a screen that shows them re-reads them whenever this changes. It is a counter, not a flag like
     * [running]: a flag that goes true and false before a collector wakes up is never seen, a counter always is.
     */
    override val finished: StateFlow<Long> = _finished.asStateFlow()

    /** Syncs everything (periodic, network and manual "Sync all"). */
    override suspend fun syncAll(trigger: SyncTrigger): List<UnitResult> = syncWhere(trigger) { true }

    /** Syncs the games of one runner, for example after its session ended. */
    override suspend fun syncRunner(
        runnerId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncWhere(trigger) { it.runner == runnerId }

    override suspend fun syncGame(
        game: GameKey,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncWhere(trigger) { it.game == game }

    /** Every save set of one game (a game can have more than one format). */
    override suspend fun syncGameId(
        gameId: String,
        trigger: SyncTrigger,
    ): List<UnitResult> = syncWhere(trigger) { it.game.gameId == gameId }

    private suspend fun syncWhere(
        trigger: SyncTrigger,
        filter: (SyncUnit) -> Boolean,
    ): List<UnitResult> =
        exclusive {
            _running.value = true
            try {
                val engine = ports.runner() ?: return@exclusive emptyList()
                ports
                    .units()
                    .filter(filter)
                    .map { syncUnit(engine, it, trigger) }
                    .also { finishBatch() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not about one game: the games or the remote's settings could not be read, so nothing was synced.
                journal(null, JournalKind.ERROR, "Could not start syncing: ${wordsFor(e)}")
                emptyList()
            } finally {
                _running.value = false
                _finished.update { it + 1 }
            }
        }

    // Playtime is secondary: a failure here is logged and never turns a good sync into a failed one.

    /**
     * One batch at a time, always off the caller's thread: downloads read the network synchronously, which Android
     * forbids on the main thread (found in the real-device acceptance: resolving a conflict from the UI crashed).
     */
    private suspend fun <T> exclusive(block: suspend () -> T): T =
        lock.withLock { withContext(Dispatchers.IO) { block() } }

    private suspend fun finishBatch() {
        try {
            ports.afterBatch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            journal(null, JournalKind.ERROR, "Could not publish playtime: ${e.message ?: "network error"}")
        }
    }

    private suspend fun syncUnit(
        engine: SyncRunner,
        unit: SyncUnit,
        trigger: SyncTrigger,
    ): UnitResult =
        try {
            val broken = ports.repair(unit)
            when {
                broken != null -> unrepaired(unit, broken)
                !isOpen(unit, trigger) -> done(unit, engine.sync(targetOf(unit, trigger)), trigger)
                trigger.byUser -> whileOpen(engine, unit, trigger)
                else -> skipped(unit, "${unit.runner} is running; saves are synced after it closes")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(unit, e)
        }

    /** In the foreground, unless the user has just said (after the last sign of it) that it is closed. */
    private suspend fun isOpen(
        unit: SyncUnit,
        trigger: SyncTrigger,
    ): Boolean {
        val runner = unit.runner
        return runner != null && ports.isRunning(runner) && (!trigger.byUser || ports.mayBeOpen(unit))
    }

    private suspend fun targetOf(
        unit: SyncUnit,
        trigger: SyncTrigger,
    ): SyncTarget {
        val gate =
            ReplaceGate {
                when {
                    !trigger.byUser -> ReplaceBlock.BACKGROUND
                    ports.mayBeOpen(unit) -> ReplaceBlock.GAME_MAY_BE_OPEN
                    else -> null
                }
            }
        return with(unit) { SyncTarget(game, tree, ports.base(game), runner, trigger.pushReason, place, gate) }
    }

    /**
     * The user asked, but the game is open (or was a moment ago). Nothing is synced; but if a newer save or a conflict
     * is waiting, they must hear that instead of playing on from the older save.
     */
    private suspend fun whileOpen(
        engine: SyncRunner,
        unit: SyncUnit,
        trigger: SyncTrigger,
    ): UnitResult {
        val target = targetOf(unit, trigger)
        val outcome =
            when (val decision = engine.preview(target)) {
                is Decision.Pull -> SyncOutcome.ReplaceBlocked(decision.head, ReplaceBlock.GAME_MAY_BE_OPEN)
                is Decision.Conflict -> SyncOutcome.NeedsResolution(decision)
                else -> null
            }
        return if (outcome == null) {
            skipped(unit, "${unit.runner} is running; saves are synced after it closes")
        } else {
            done(unit, SyncResult(outcome, target.base), trigger)
        }
    }

    private suspend fun done(
        unit: SyncUnit,
        result: SyncResult,
        trigger: SyncTrigger,
        resolving: Boolean = false,
    ): UnitResult {
        record(unit, result, trigger, resolving)
        return UnitResult.Done(unit, result.outcome, ports.remoteName)
    }

    private suspend fun unrepaired(
        unit: SyncUnit,
        reason: String,
    ): UnitResult {
        journal(unit.game.gameId, JournalKind.ERROR, "${unit.name}: $reason")
        return UnitResult.Failed(unit, reason, retryable = false)
    }

    /** What went wrong, for the user. Folder access that was taken away has no useful message of its own. */
    private fun wordsFor(e: Exception): String =
        if (e is SecurityException) {
            "Tether has no access to the save folder any more; grant it again under Folders"
        } else {
            e.message ?: "Could not sync"
        }

    private suspend fun record(
        unit: SyncUnit,
        result: SyncResult,
        trigger: SyncTrigger,
        resolving: Boolean,
    ) {
        val outcome = result.outcome
        val (kind, detail) = describe(outcome, trigger)
        val inBackground = outcome is SyncOutcome.ReplaceBlocked && outcome.reason == ReplaceBlock.BACKGROUND
        val stopped = outcome is SyncOutcome.ReplaceBlocked || outcome is SyncOutcome.Waiting
        // The base only moves when something was synced; a newer save that waits is recorded so the game page says so.
        val stored = !stopped && outcome !is SyncOutcome.NeedsResolution
        if (stored || inBackground) ports.saveBase(unit.game, result.base, clock(), detail)
        if (outcome is SyncOutcome.NeedsResolution) {
            _conflicts.update { it + (unit.game to PendingConflict(unit, outcome.conflict, ports.remoteName)) }
        } else if (!(resolving && stopped)) { // a choice that could not be applied yet leaves the question open
            _conflicts.update { it - unit.game }
        }
        ports.afterSync(unit, outcome, result.base)
        val worthALine =
            when {
                kind == JournalKind.UP_TO_DATE -> false // not every 30 minutes
                outcome is SyncOutcome.ReplaceBlocked && inBackground -> ports.newerSaveWaiting(unit, outcome.head)
                else -> true
            }
        if (worthALine) journal(unit.game.gameId, kind, "${unit.name}: $detail")
    }

    private fun describe(
        outcome: SyncOutcome,
        trigger: SyncTrigger,
    ): Pair<JournalKind, String> =
        when (outcome) {
            SyncOutcome.UpToDate -> JournalKind.UP_TO_DATE to "Already in sync"
            is SyncOutcome.Pushed ->
                JournalKind.PUSHED to "Uploaded ${outcome.objectsUploaded} new file(s) (${trigger.label})"
            is SyncOutcome.Pulled ->
                JournalKind.PULLED to "Applied the newer save from ${ports.remoteName} (${trigger.label})"
            is SyncOutcome.ReplaceBlocked -> blockedText(outcome.reason)
            is SyncOutcome.NeedsResolution -> JournalKind.CONFLICT to conflictText(outcome.conflict)
            is SyncOutcome.Waiting -> JournalKind.WAITING to waitText(outcome.reason)
            is SyncOutcome.Merged -> JournalKind.RESOLVED to "Conflict resolved"
        }

    private fun blockedText(reason: ReplaceBlock): Pair<JournalKind, String> =
        when (reason) {
            ReplaceBlock.BACKGROUND ->
                JournalKind.NEWER_AVAILABLE to
                    "A newer save is waiting on ${ports.remoteName}; use Play or Sync now to get it"
            ReplaceBlock.GAME_MAY_BE_OPEN ->
                JournalKind.SKIPPED to "The save was not replaced because the game may still be open"
        }

    private fun conflictText(conflict: Decision.Conflict): String =
        when (conflict.kind) {
            ConflictKind.DIVERGED_REMOTE -> "Two other devices saved different progress; choose which to keep"
            ConflictKind.BOTH_CHANGED -> "This device and another both changed the save; choose which to keep"
            ConflictKind.NO_COMMON_ANCESTOR -> "This device has a save the server has not seen; choose which to keep"
            ConflictKind.UNRELATED_HISTORY -> "The server has a save with a different history; choose which to keep"
        }

    private fun waitText(reason: WaitReason): String =
        when (reason) {
            WaitReason.PENDING_HEADS -> "Another device is still uploading; will retry"
            WaitReason.INCOMPLETE_GRAPH -> "The server's history is not complete yet; will retry"
            WaitReason.OBJECTS_NOT_READY -> "The newer save has not finished uploading; will retry"
            WaitReason.REMOTE_CHANGED -> "The save changed on the server while syncing; will retry"
            WaitReason.LOCAL_CHANGED -> "The save on this device changed while syncing, so it was not replaced"
            WaitReason.CLOUD_FULL -> "Steam Cloud is full (quota or file limit); nothing was uploaded"
        }

    private suspend fun skipped(
        unit: SyncUnit,
        reason: String,
    ): UnitResult {
        journal(unit.game.gameId, JournalKind.SKIPPED, "${unit.name}: $reason")
        return UnitResult.Skipped(unit, reason)
    }

    private suspend fun failed(
        unit: SyncUnit,
        cause: Exception,
    ): UnitResult {
        val message = wordsFor(cause)
        journal(unit.game.gameId, JournalKind.ERROR, "${unit.name}: $message")
        return UnitResult.Failed(unit, message, retryable = cause is IOException)
    }

    private suspend fun journal(
        gameId: String?,
        kind: JournalKind,
        detail: String,
    ) = ports.journal(JournalEntry(clock(), gameId, kind, detail))

    /**
     * Read-only look at a runner's games: which ones have a newer save on the server. Used at the start of a play
     * session, when nothing may be written. Returns the games that would be pulled.
     */
    override suspend fun preview(runnerId: String): List<SyncUnit> =
        exclusive {
            val engine = ports.runner() ?: return@exclusive emptyList()
            ports.units().filter { it.runner == runnerId }.filter { unit -> newerOnServer(engine, unit, runnerId) }
        }

    private suspend fun newerOnServer(
        engine: SyncRunner,
        unit: SyncUnit,
        runnerId: String,
    ): Boolean {
        val decision =
            try {
                engine.preview(SyncTarget(unit.game, unit.tree, ports.base(unit.game), runnerId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                journal(unit.game.gameId, JournalKind.ERROR, "${unit.name}: ${wordsFor(e)}")
                null
            }
        val newer = decision is Decision.Pull
        if (newer) journal(unit.game.gameId, JournalKind.NEWER_AVAILABLE, "${unit.name}: newer save on the server")
        return newer
    }

    override fun forgetPending(gameId: String) {
        _conflicts.update { open -> open.filterKeys { it.gameId != gameId } }
    }

    /** Applies the user's choice for a conflict found earlier. Returns the result, or null if no server is set up. */
    override suspend fun resolve(
        game: GameKey,
        resolution: Resolution,
    ): UnitResult? =
        exclusive {
            val pending = _conflicts.value[game] ?: return@exclusive null
            val unit = pending.unit
            val engine = ports.runner() ?: return@exclusive null
            _running.value = true // like a sync batch: the save files may change, so screens re-read them after
            try {
                val broken = ports.repair(unit)
                val target = targetOf(unit, SyncTrigger.MANUAL)
                when {
                    broken != null -> unrepaired(unit, broken)
                    // For the other choices the engine's gate says "close the game first".
                    resolution is Resolution.KeepLocal && isOpen(unit, SyncTrigger.MANUAL) ->
                        skipped(unit, "${unit.runner} is running; resolve after it closes")
                    else -> done(unit, engine.resolve(target, resolution), SyncTrigger.MANUAL, resolving = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(unit, e)
            } finally {
                _running.value = false
                _finished.update { it + 1 }
            }
        }

    /** Why a snapshot made by a push is taken, so history says what really happened. */
    private val SyncTrigger.pushReason: SnapshotReason
        get() =
            when (this) {
                SyncTrigger.SESSION_END -> SnapshotReason.SESSION_END
                SyncTrigger.MANUAL -> SnapshotReason.MANUAL_SYNC
                SyncTrigger.PERIODIC, SyncTrigger.NETWORK -> SnapshotReason.AUTO_SYNC
                SyncTrigger.BEFORE_LAUNCH, SyncTrigger.LAUNCH_CONFIRMED -> SnapshotReason.AUTO_SYNC
            }

    private val SyncTrigger.label: String
        get() =
            when (this) {
                SyncTrigger.MANUAL -> "you asked"
                SyncTrigger.SESSION_END -> "after play"
                SyncTrigger.PERIODIC -> "background"
                SyncTrigger.NETWORK -> "network back"
                SyncTrigger.BEFORE_LAUNCH, SyncTrigger.LAUNCH_CONFIRMED -> "before launch"
            }
}
