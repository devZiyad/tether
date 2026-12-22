// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.PendingConflict
import io.github.devziyad.tether.core.sync.ReplaceBlock
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.sync.FakeGuard
import io.github.devziyad.tether.sync.PlayRequests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// A fake syncer and the registry that ships in the app. No game is started: only the state is looked at.
@RunWith(AndroidJUnit4::class)
class LaunchViewModelTest {
    private class HeldSyncer : Syncer {
        val syncs = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        override val conflicts: StateFlow<Map<GameKey, PendingConflict>> = MutableStateFlow(emptyMap())
        override val running: StateFlow<Boolean> = MutableStateFlow(false)
        override val finished: StateFlow<Long> = MutableStateFlow(0L)

        /** What each trigger finds; nothing by default. */
        val outcomes = HashMap<SyncTrigger, SyncOutcome>()
        private val unit = SyncUnit(GameKey("example-game", "fmt"), "runner-x", "Example", InMemorySaveTree())

        private suspend fun sync(trigger: SyncTrigger): List<UnitResult> {
            syncs.incrementAndGet()
            release.await()
            return listOfNotNull(outcomes[trigger]?.let { UnitResult.Done(unit, it) })
        }

        override suspend fun syncAll(trigger: SyncTrigger) = sync(trigger)

        override suspend fun syncRunner(
            runnerId: String,
            trigger: SyncTrigger,
        ) = sync(trigger)

        override suspend fun syncGame(
            game: GameKey,
            trigger: SyncTrigger,
        ) = sync(trigger)

        override suspend fun syncGameId(
            gameId: String,
            trigger: SyncTrigger,
        ) = sync(trigger)

        override suspend fun preview(runnerId: String) = emptyList<SyncUnit>()

        override suspend fun resolve(
            game: GameKey,
            resolution: Resolution,
        ): UnitResult? = null

        override fun forgetPending(gameId: String) = Unit
    }

    private lateinit var db: TetherDatabase
    private lateinit var cacheDir: File
    private lateinit var viewModel: LaunchViewModel
    private val syncer = HeldSyncer()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        val context: Context = instrumentation.targetContext
        db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
        cacheDir = File(context.cacheDir, "launch-model-test").also { it.deleteRecursively() }
        val registry =
            RegistryManager(
                RegistryRepository(
                    cacheDir.toPath(),
                    { context.assets.open("registry.json") },
                    { _, _, _ -> FetchResult.Failed("offline") },
                ),
            )
        viewModel =
            LaunchViewModel(LaunchPlanner(context, db, registry), syncer, PlayRequests(), FakeGuard(cacheDir).guard)
    }

    @After
    fun tearDown() {
        syncer.release.complete(Unit)
        db.close()
        cacheDir.deleteRecursively()
    }

    private fun open(file: String): Intent =
        Intent(SyncThenLaunch.ACTION).putExtra(
            SyncThenLaunch.EXTRA_LAUNCH_INTENT,
            Intent(Intent.ACTION_VIEW, Uri.parse("content://example.invalid/$file"))
                .setPackage("dev.nxnative.android.peanuts"),
        )

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private suspend inline fun <reified T : LaunchUi> await(): T =
        withTimeout(TIMEOUT_MILLIS) { viewModel.ui.first { it is T } as T }

    @Test
    fun aDoubleTapSyncsOnceAndTheLatestFileIsOpened() =
        runBlocking<Unit> {
            onMain { viewModel.start(open("first")) }
            await<LaunchUi.Syncing>()
            onMain { viewModel.replace(open("second")) }
            delay(SETTLE_MILLIS) // time for a wrong second sync to begin
            syncer.release.complete(Unit)
            assertEquals("content://example.invalid/second", await<LaunchUi.Go>().intent.dataString)
            assertEquals(1, syncer.syncs.get())
        }

    @Test
    fun aRefusedSecondRequestStopsTheFirstOneFromStarting() =
        runBlocking<Unit> {
            onMain { viewModel.start(open("first")) }
            await<LaunchUi.Syncing>()
            onMain { viewModel.replace(Intent(SyncThenLaunch.ACTION)) }
            await<LaunchUi.Refused>()
            syncer.release.complete(Unit)
            val started = withTimeoutOrNull(SETTLE_MILLIS) { viewModel.ui.first { it is LaunchUi.Go } }
            assertNull(started)
        }

    @Test
    fun aRotationDoesNotAskAgain() =
        runBlocking<Unit> {
            onMain { viewModel.start(open("first")) }
            await<LaunchUi.Syncing>()
            onMain { viewModel.start(open("second")) }
            delay(SETTLE_MILLIS)
            syncer.release.complete(Unit)
            assertEquals("content://example.invalid/first", await<LaunchUi.Go>().intent.dataString)
        }

    @Test
    fun aNewerSaveOfAGameThatMayBeOpenIsAskedAboutBeforeAnythingStarts() =
        runBlocking<Unit> {
            val newer = Head("snap-2", "hash", "device-2", 1)
            syncer.outcomes[SyncTrigger.BEFORE_LAUNCH] =
                SyncOutcome.ReplaceBlocked(newer, ReplaceBlock.GAME_MAY_BE_OPEN)
            syncer.release.complete(Unit)
            onMain { viewModel.start(open("first")) }
            assertEquals(ProblemKind.CLOSE_GAME, await<LaunchUi.Problem>().kind)
            assertEquals(1, syncer.syncs.get())

            onMain { viewModel.gameIsClosed() } // the confirmed sync finds nothing left to do
            assertEquals("content://example.invalid/first", await<LaunchUi.Go>().intent.dataString)
            assertEquals(2, syncer.syncs.get())
        }

    @Test
    fun aGameSeenOpeningAfterTheUserSaidItIsClosedIsAskedAboutAgain() =
        runBlocking<Unit> {
            val blocked =
                SyncOutcome.ReplaceBlocked(Head("snap-2", "hash", "device-2", 1), ReplaceBlock.GAME_MAY_BE_OPEN)
            syncer.outcomes[SyncTrigger.BEFORE_LAUNCH] = blocked
            syncer.outcomes[SyncTrigger.LAUNCH_CONFIRMED] = blocked
            syncer.release.complete(Unit)
            onMain { viewModel.start(open("first")) }
            await<LaunchUi.Problem>()
            onMain { viewModel.gameIsClosed() }
            withTimeout(TIMEOUT_MILLIS) { while (syncer.syncs.get() < 2) delay(POLL_MILLIS) }
            assertEquals(ProblemKind.CLOSE_GAME, await<LaunchUi.Problem>().kind)
            val started = withTimeoutOrNull(SETTLE_MILLIS) { viewModel.ui.first { it is LaunchUi.Go } }
            assertNull(started)
        }

    @Test
    fun aGameThatDidNotStartSaysWhy() {
        onMain { viewModel.startFailed("example reason") }
        assertEquals("example reason", assertIs<LaunchUi.Refused>(viewModel.ui.value).reason)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val SETTLE_MILLIS = 500L
        const val POLL_MILLIS = 20L
    }
}
