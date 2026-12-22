// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.PlaySessionEntity
import io.github.devziyad.tether.core.data.entity.SyncLogKind
import io.github.devziyad.tether.core.session.ActiveSession
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncEngine
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic ids and hashes only.
@RunWith(AndroidJUnit4::class)
class SessionSyncListenerTest {
    private lateinit var db: TetherDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = ActiveRunners()
    private val gameA = GameKey("example-a", "fmt")
    private val gameB = GameKey("example-b", "fmt")
    private val session = ActiveSession("runner-x", "example.pkg", 1_000)

    /** Ports with no server: the coordinator does nothing, but tells us when the session-end sync was attempted. */
    private class NoServer(
        val attempted: CompletableDeferred<Unit>,
    ) : SyncPorts {
        override suspend fun backend(): Backend? {
            attempted.complete(Unit)
            return null
        }

        override fun engine(backend: Backend): SyncEngine = error("not used")

        override suspend fun units(): List<SyncUnit> = emptyList()

        override suspend fun base(game: GameKey): Base? = null

        override suspend fun saveBase(
            game: GameKey,
            base: Base?,
            at: Long,
            result: String,
        ) = Unit

        override suspend fun journal(entry: JournalEntry) = Unit

        override suspend fun isRunning(runnerId: String) = false

        override suspend fun mayBeOpen(unit: SyncUnit) = false

        override suspend fun afterSync(
            unit: SyncUnit,
            outcome: SyncOutcome,
            base: Base?,
        ) = Unit
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun playSession(
        before: Map<GameKey, String>,
        after: Map<GameKey, String>,
    ): Pair<PlaySessionEntity, Boolean> {
        var calls = 0
        val attempted = CompletableDeferred<Unit>()
        val listener =
            SessionSyncListener(
                hashes = { if (calls++ == 0) before else after },
                coordinator = SyncCoordinator(NoServer(attempted)),
                active = active,
                db = db,
                scope = scope,
                effects = SessionEffects.None,
            )
        val row = db.playSessionDao().insert(PlaySessionEntity(0, "runner-x", "example.pkg", null, 1_000, null))
        listener.onStarted(session)
        assertTrue(active.contains("runner-x"), "the runner counts as running from the start")
        listener.onEnded(session, 2_000, row)
        // Wait for the listener's own queue (attribution, then the session-end sync), not for "a server look": the
        // preview that onStarted launches also asks the ports for a backend and used to end this wait too early,
        // before the attribution was written (the flaky failure of 2026-12-21).
        withTimeout(10_000) { listener.awaitIdle() }
        assertTrue(attempted.isCompleted, "the session-end sync asked for the server")
        assertFalse(active.contains("runner-x"), "the runner is free again once the session has ended")
        return db.playSessionDao().since(0).single() to true
    }

    @Test
    fun aFailureAroundASessionIsWrittenToTheSyncLog() =
        runBlocking {
            val listener =
                SessionSyncListener(
                    hashes = { error("example failure") },
                    coordinator = SyncCoordinator(NoServer(CompletableDeferred())),
                    active = active,
                    db = db,
                    scope = scope,
                    effects = SessionEffects.None,
                )
            listener.onStarted(session)
            withTimeout(10_000) { listener.awaitIdle() }
            val line =
                db
                    .syncLogDao()
                    .observeRecent(10)
                    .first()
                    .single()
            assertEquals(SyncLogKind.ERROR, line.kind)
            assertTrue("example failure" in line.detail)
        }

    @Test
    fun sessionIsCreditedToTheOneGameWhoseSaveChanged() =
        runBlocking {
            val (row, _) = playSession(mapOf(gameA to "h1", gameB to "k1"), mapOf(gameA to "h2", gameB to "k1"))
            assertEquals("example-a", row.gameId)
        }

    @Test
    fun sessionInWhichTwoGamesChangedStaysUnattributed() =
        runBlocking {
            val (row, _) = playSession(mapOf(gameA to "h1", gameB to "k1"), mapOf(gameA to "h2", gameB to "k2"))
            assertNull(row.gameId)
        }

    @Test
    fun sessionInWhichNothingChangedStaysUnattributed() =
        runBlocking {
            val (row, _) = playSession(mapOf(gameA to "h1"), mapOf(gameA to "h1"))
            assertNull(row.gameId)
        }

    @Test
    fun gameThatAppearedDuringTheSessionIsNotCredited() =
        runBlocking {
            // No "before" hash for it, so we cannot say it changed: unattributed rather than a guess.
            val (row, _) = playSession(emptyMap(), mapOf(gameA to "h1"))
            assertNull(row.gameId)
        }
}
