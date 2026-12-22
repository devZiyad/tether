// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.JournalEntry
import io.github.devziyad.tether.core.sync.JournalKind
import io.github.devziyad.tether.core.sync.ReplaceBlock
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncPorts
import io.github.devziyad.tether.core.sync.SyncRunner
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.SyncUnit
import io.github.devziyad.tether.core.sync.UnitResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app's Steam coordinator, minus Android: the real [SyncCoordinator] over [SteamSyncEngine] and the fake cloud,
 * with in-memory ports. Shows that Steam needs no [io.github.devziyad.tether.core.sync.Backend] (ADR 0007).
 */
class SteamCoordinatorTest {
    private val root = "%GameInstall%"
    private val file = "example_saves/slot1.sav"
    private val game = GameKey("example-game", "example-fmt")
    private val dirs = ArrayList<Path>()
    private val cloud = FakeSteamCloud()
    private val home = Files.createTempDirectory("tether-steam-coord").also { dirs.add(it) }
    private val saves = Files.createDirectories(home.resolve("saves"))
    private val store = SnapshotStore(home.resolve("snapshots"), "example-device")
    private val config = SteamGameConfig(1L, CloudMapping(root, listOf("example_saves/*")))

    private val bases = HashMap<GameKey, Base?>()
    private val journal = ArrayList<JournalEntry>()
    private var enabled = true
    private var running = false

    /** Answers to "may the game be open", one per question; the last one stays. */
    private val open = ArrayDeque(listOf(false))
    private var batches = 0

    private val ports =
        object : SyncPorts {
            override suspend fun runner(): SyncRunner? = if (enabled) SteamSyncEngine(cloud, store) { config } else null

            override suspend fun units() =
                listOf(SyncUnit(game, "example-runner", "Example Game", DirectorySaveTree(saves)))

            override suspend fun base(game: GameKey) = bases[game]

            override suspend fun saveBase(
                game: GameKey,
                base: Base?,
                at: Long,
                result: String,
            ) {
                bases[game] = base
            }

            override suspend fun journal(entry: JournalEntry) {
                journal += entry
            }

            override suspend fun isRunning(runnerId: String) = running

            override suspend fun mayBeOpen(unit: SyncUnit) = if (open.size > 1) open.removeFirst() else open.first()

            override suspend fun afterBatch() {
                batches++
            }

            override suspend fun afterSync(
                unit: SyncUnit,
                outcome: SyncOutcome,
                base: Base?,
            ) = Unit
        }

    private val coordinator = SyncCoordinator(ports)

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    private fun write(text: String) {
        Files.createDirectories(saves.resolve(file).parent)
        Files.write(saves.resolve(file), text.toByteArray())
    }

    private fun syncAll() = runBlocking { coordinator.syncAll(SyncTrigger.MANUAL) }

    @Test
    fun `the coordinator pushes to Steam without any backend and keeps the base`() {
        write("progress-1")
        val result = syncAll().single()
        assertIs<SyncOutcome.Pushed>((result as UnitResult.Done).outcome)
        assertEquals("progress-1", cloud.text(root, file))
        assertEquals(cloud.change().toString(), bases[game]?.snapshotId)
        assertEquals(1, batches)
        assertTrue(journal.any { it.kind == JournalKind.PUSHED })
    }

    @Test
    fun `a second sync is up to date and a PC change is pulled`() {
        write("progress-1")
        syncAll()
        assertIs<SyncOutcome.UpToDate>((syncAll().single() as UnitResult.Done).outcome)
        cloud.otherMachineWrites(root, file, "played-on-pc")
        assertIs<SyncOutcome.Pulled>((syncAll().single() as UnitResult.Done).outcome)
        assertEquals("played-on-pc", String(Files.readAllBytes(saves.resolve(file))))
    }

    @Test
    fun `background sync leaves the save alone when the PC has a newer one`() {
        write("progress-1")
        syncAll()
        cloud.otherMachineWrites(root, file, "played-on-pc")
        for (trigger in listOf(SyncTrigger.PERIODIC, SyncTrigger.NETWORK, SyncTrigger.SESSION_END)) {
            val result = runBlocking { coordinator.syncAll(trigger) }.single() as UnitResult.Done
            assertEquals(ReplaceBlock.BACKGROUND, assertIs<SyncOutcome.ReplaceBlocked>(result.outcome).reason)
        }
        assertEquals("progress-1", String(Files.readAllBytes(saves.resolve(file))))
    }

    @Test
    fun `a game that may be open keeps its save, also if it was opened during the download`() {
        write("progress-1")
        syncAll()
        cloud.otherMachineWrites(root, file, "played-on-pc")
        for (answers in listOf(listOf(true), listOf(false, true))) {
            open.clear()
            open.addAll(answers)
            val outcome = assertIs<SyncOutcome.ReplaceBlocked>((syncAll().single() as UnitResult.Done).outcome)
            assertEquals(ReplaceBlock.GAME_MAY_BE_OPEN, outcome.reason)
            assertEquals("progress-1", String(Files.readAllBytes(saves.resolve(file))), "$answers")
        }
        open.clear()
        open.add(false)
        assertIs<SyncOutcome.Pulled>((syncAll().single() as UnitResult.Done).outcome)
    }

    @Test
    fun `a conflict waits for the user and resolving it through the coordinator applies the choice`() {
        write("phone")
        cloud.otherMachineWrites(root, file, "pc")
        assertIs<SyncOutcome.NeedsResolution>((syncAll().single() as UnitResult.Done).outcome)
        assertTrue(game in coordinator.conflicts.value)
        assertEquals("pc", cloud.text(root, file))

        val resolved = runBlocking { coordinator.resolve(game, Resolution.KeepLocal) } as UnitResult.Done
        assertIs<SyncOutcome.Merged>(resolved.outcome)
        assertEquals("phone", cloud.text(root, file))
        assertTrue(game !in coordinator.conflicts.value)
    }

    @Test
    fun `a game whose runner is open is skipped and nothing is read from Steam`() {
        write("progress-1")
        running = true
        open[0] = true
        val background = runBlocking { coordinator.syncAll(SyncTrigger.PERIODIC) }
        assertIs<UnitResult.Skipped>(background.single())
        assertEquals(0, cloud.listCalls)
        // Asked by the user it looks for a newer save, but still uploads nothing.
        assertIs<UnitResult.Skipped>(syncAll().single())
        assertNull(cloud.text(root, file))
    }

    @Test
    fun `without a Steam login the coordinator does nothing`() {
        enabled = false
        write("progress-1")
        assertTrue(syncAll().isEmpty())
        assertNull(cloud.text(root, file))
        assertEquals(0, cloud.listCalls)
    }

    @Test
    fun `a Steam outage is a retryable failure and leaves everything unchanged`() {
        write("progress-1")
        cloud.failList = SteamUnavailableException("offline")
        val failed = syncAll().single() as UnitResult.Failed
        assertTrue(failed.retryable)
        assertNull(bases[game])
        assertTrue(cloud.appliedBatches.isEmpty())
    }
}
