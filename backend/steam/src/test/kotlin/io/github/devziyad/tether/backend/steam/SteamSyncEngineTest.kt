// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.ConflictKind
import io.github.devziyad.tether.core.sync.Decision
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncResult
import io.github.devziyad.tether.core.sync.SyncTarget
import io.github.devziyad.tether.core.sync.WaitReason
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// All data is synthetic: a made-up game, made-up file names and bytes. No Steam connection is ever made.
class SteamSyncEngineTest {
    private val root = "%GameInstall%"
    private val slot = "example_saves/slot1.sav"
    private val other = "example_saves/slot2.sav"
    private val game = GameKey("example-game", "example-fmt")
    private val dirs = ArrayList<Path>()
    private val cloud = FakeSteamCloud()

    private val home = Files.createTempDirectory("tether-steam-test").also { dirs.add(it) }
    private val saves = Files.createDirectories(home.resolve("saves"))
    private val store = SnapshotStore(home.resolve("snapshots"), "example-device")
    private val config = SteamGameConfig(1L, CloudMapping(root, listOf("example_saves/*")))
    private val engine = SteamSyncEngine(cloud, store) { config }

    private var base: Base? = null

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    private fun write(
        path: String,
        text: String,
    ) {
        val file = saves.resolve(path)
        Files.createDirectories(file.parent)
        Files.write(file, text.toByteArray())
    }

    private fun read(path: String): String? =
        saves
            .resolve(path)
            .takeIf {
                Files.exists(it)
            }?.let { String(Files.readAllBytes(it)) }

    private fun target() = SyncTarget(game, DirectorySaveTree(saves), base, "runner-x", SnapshotReason.MANUAL_SYNC)

    private fun sync(): SyncResult = runBlocking { engine.sync(target()) }.also { base = it.base }

    private fun reasons() = store.list(game.gameId).map { it.reason }

    // --- the decision table ------------------------------------------------------------------------------------

    @Test
    fun `nothing on either side is up to date and writes nothing`() {
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
    }

    @Test
    fun `first sync with local saves and an empty cloud pushes them`() {
        write(slot, "progress-1")
        val result = sync()
        assertIs<SyncOutcome.Pushed>(result.outcome)
        assertEquals("progress-1", cloud.text(root, slot))
        assertEquals(cloud.change().toString(), result.base?.snapshotId)
    }

    @Test
    fun `first sync with an empty folder and cloud saves pulls them`() {
        cloud.otherMachineWrites(root, slot, "pc-progress")
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("pc-progress", read(slot))
    }

    @Test
    fun `first sync where both sides differ is a conflict and changes nothing`() {
        write(slot, "phone-progress")
        cloud.otherMachineWrites(root, slot, "pc-progress")
        val outcome = sync().outcome
        assertIs<SyncOutcome.NeedsResolution>(outcome)
        assertEquals(ConflictKind.NO_COMMON_ANCESTOR, outcome.conflict.kind)
        assertEquals("phone-progress", read(slot))
        assertEquals("pc-progress", cloud.text(root, slot))
        assertTrue(cloud.appliedBatches.isEmpty())
    }

    @Test
    fun `first sync where both sides already hold the same files is in sync`() {
        write(slot, "same")
        cloud.otherMachineWrites(root, slot, "same")
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
        assertTrue(base != null) // the agreement is recorded as the base
        assertTrue(cloud.appliedBatches.isEmpty())
    }

    @Test
    fun `a second sync with no changes is up to date`() {
        write(slot, "progress-1")
        sync()
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
        assertEquals(1, cloud.appliedBatches.size)
    }

    @Test
    fun `a local change after a sync is pushed`() {
        write(slot, "progress-1")
        sync()
        write(slot, "progress-2")
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertEquals("progress-2", cloud.text(root, slot))
    }

    @Test
    fun `a change made on the PC is pulled and the local files are snapshotted first`() {
        write(slot, "progress-1")
        sync()
        cloud.otherMachineWrites(root, slot, "pc-progress-2")
        val outcome = sync().outcome
        assertIs<SyncOutcome.Pulled>(outcome)
        assertEquals("pc-progress-2", read(slot))
        assertEquals(
            "progress-1",
            String(
                store
                    .openBlob(
                        outcome.preRestore.files
                            .single()
                            .sha256,
                    ).use { it.readBytes() },
            ),
        )
        assertTrue(SnapshotReason.REMOTE_COPY in reasons())
    }

    @Test
    fun `changes on both sides are a conflict and neither side is touched`() {
        write(slot, "progress-1")
        sync()
        write(slot, "phone-2")
        cloud.otherMachineWrites(root, slot, "pc-2")
        val before = cloud.appliedBatches.size
        val outcome = sync().outcome
        assertIs<SyncOutcome.NeedsResolution>(outcome)
        assertEquals(ConflictKind.BOTH_CHANGED, outcome.conflict.kind)
        assertEquals("phone-2", read(slot))
        assertEquals("pc-2", cloud.text(root, slot))
        assertEquals(before, cloud.appliedBatches.size)
    }

    @Test
    fun `an empty folder never overwrites cloud saves, they are pulled`() {
        write(slot, "progress-1")
        sync()
        Files.delete(saves.resolve(slot))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("progress-1", read(slot))
        assertEquals("progress-1", cloud.text(root, slot))
    }

    @Test
    fun `an emptied cloud never deletes local saves, they are pushed back`() {
        write(slot, "progress-1")
        sync()
        cloud.otherMachineDeletes(root, slot)
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertEquals("progress-1", read(slot))
        assertEquals("progress-1", cloud.text(root, slot))
    }

    // --- never lose a save --------------------------------------------------------------------------------------

    @Test
    fun `a push snapshots what Steam held before replacing it`() {
        write(slot, "progress-1")
        sync()
        write(slot, "progress-2")
        sync()
        val kept =
            store
                .list(game.gameId)
                .single { it.reason == SnapshotReason.PRE_OVERWRITE_REMOTE }
        assertEquals("progress-1", String(store.openBlob(kept.files.single().sha256).use { it.readBytes() }))
    }

    @Test
    fun `an upload that fails leaves Steam and the base unchanged`() {
        write(slot, "progress-1")
        sync()
        val baseBefore = base
        val changeBefore = cloud.change()
        write(slot, "progress-2")
        cloud.failApply = IOException("connection cut mid-batch")
        assertFailsWith<IOException> { sync() }
        assertEquals(changeBefore, cloud.change())
        assertEquals("progress-1", cloud.text(root, slot))
        assertEquals(baseBefore, base)
        // Next time it works, the change is still pending and gets pushed.
        cloud.failApply = null
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertEquals("progress-2", cloud.text(root, slot))
    }

    @Test
    fun `Steam changing while the push runs writes nothing`() {
        write(slot, "progress-1")
        sync()
        write(slot, "phone-2")
        // The PC writes another save right after this sync's first list returned, so the re-check before the upload
        // (the second list) sees a new change number.
        cloud.afterList = (cloud.listCalls + 1) to { cloud.otherMachineWrites(root, other, "pc-new-slot") }
        val batches = cloud.appliedBatches.size
        val outcome = sync().outcome
        assertEquals(SyncOutcome.Waiting(WaitReason.REMOTE_CHANGED), outcome)
        assertEquals(batches, cloud.appliedBatches.size)
        assertEquals("progress-1", cloud.text(root, slot))
        assertEquals("pc-new-slot", cloud.text(root, other))
        assertEquals("phone-2", read(slot))
    }

    @Test
    fun `Steam changing while a pull downloads leaves the local files alone`() {
        write(slot, "progress-1")
        sync()
        cloud.otherMachineWrites(root, slot, "pc-2")
        cloud.afterList = (cloud.listCalls + 1) to { cloud.otherMachineWrites(root, other, "pc-new-slot") }
        val outcome = sync().outcome
        assertEquals(SyncOutcome.Waiting(WaitReason.REMOTE_CHANGED), outcome)
        assertEquals("progress-1", read(slot))
        assertNull(read(other))
    }

    @Test
    fun `another machine mid-operation blocks every write`() {
        write(slot, "progress-1")
        cloud.pendingOperations = true
        assertEquals(SyncOutcome.Waiting(WaitReason.PENDING_HEADS), sync().outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
        assertNull(cloud.text(root, slot))
    }

    @Test
    fun `an incomplete cloud listing decides nothing and writes nothing`() {
        write(slot, "progress-1")
        cloud.incomplete = true
        assertEquals(SyncOutcome.Waiting(WaitReason.INCOMPLETE_GRAPH), sync().outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
    }

    @Test
    fun `a damaged download is never applied`() {
        cloud.otherMachineWrites(root, slot, "pc-progress")
        cloud.corruptDownloads = true
        assertEquals(SyncOutcome.Waiting(WaitReason.OBJECTS_NOT_READY), sync().outcome)
        assertNull(read(slot))
    }

    @Test
    fun `a listing failure is thrown and nothing changes`() {
        write(slot, "progress-1")
        cloud.failList = IOException("offline")
        assertFailsWith<IOException> { sync() }
        assertTrue(cloud.appliedBatches.isEmpty())
    }

    // --- scope and platform flags -----------------------------------------------------------------------------------

    @Test
    fun `files of the app that are not this game's are never read, changed or deleted`() {
        cloud.otherMachineWrites(root, "example_config/settings.ini", "keep-me")
        cloud.otherMachineWrites("%WinAppDataLocal%", slot, "different-root")
        write(slot, "progress-1")
        sync()
        write(slot, "progress-2")
        sync()
        assertEquals("keep-me", cloud.text(root, "example_config/settings.ini"))
        assertEquals("different-root", cloud.text("%WinAppDataLocal%", slot))
    }

    @Test
    fun `local files outside the steam patterns are never uploaded or deleted by a pull`() {
        write("example_other/notes.txt", "local-only")
        write(slot, "progress-1")
        sync()
        assertNull(cloud.text(root, "example_other/notes.txt"))
        cloud.otherMachineWrites(root, slot, "pc-2")
        sync()
        assertEquals("local-only", read("example_other/notes.txt"))
    }

    @Test
    fun `overwriting a cloud file keeps its platform flags so the PC still downloads it`() {
        cloud.otherMachineWrites(root, slot, "pc-1", platforms = FakeSteamCloud.WINDOWS or FakeSteamCloud.LINUX)
        sync() // pulls
        write(slot, "phone-2")
        sync() // pushes over the PC's file
        assertEquals(FakeSteamCloud.WINDOWS or FakeSteamCloud.LINUX, cloud.platformsOf(root, slot))
    }

    @Test
    fun `a file deleted locally is pulled back and never removed from the cloud`() {
        write(slot, "a")
        write(other, "b")
        sync()
        val batches = cloud.appliedBatches.size
        Files.delete(saves.resolve(other))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("b", read(other))
        assertEquals("b", cloud.text(root, other))
        assertEquals(batches, cloud.appliedBatches.size)
    }

    private fun limited(
        maxBytes: Long,
        maxFiles: Int,
    ) = SteamSyncEngine(cloud, store) { SteamGameConfig(1L, config.mapping, CloudLimits(maxBytes, maxFiles)) }

    private fun syncWith(limited: SteamSyncEngine): SyncResult =
        runBlocking { limited.sync(target()) }.also { base = it.base }

    @Test
    fun `a push that would pass the file limit is refused and nothing is uploaded or snapshotted`() {
        cloud.otherMachineWrites(root, "unrelated.cfg", "x") // an app cloud file outside the game's mapping
        write(slot, "a")
        write(other, "b")
        val result = syncWith(limited(maxBytes = 1_000, maxFiles = 2)) // 2 saves + 1 other = 3 files
        assertEquals(SyncOutcome.Waiting(WaitReason.CLOUD_FULL), result.outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
        assertTrue(store.list(game.gameId).isEmpty())
        assertEquals("x", cloud.text(root, "unrelated.cfg"))
    }

    @Test
    fun `a push that would pass the byte quota is refused, and one exactly at the limits goes through`() {
        cloud.otherMachineWrites(root, "unrelated.cfg", "12345") // 5 bytes outside the mapping
        write(slot, "123456") // 6 bytes
        assertEquals(SyncOutcome.Waiting(WaitReason.CLOUD_FULL), syncWith(limited(maxBytes = 10, maxFiles = 5)).outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
        assertIs<SyncOutcome.Pushed>(syncWith(limited(maxBytes = 11, maxFiles = 2)).outcome)
        assertEquals("123456", cloud.text(root, slot))
    }

    @Test
    fun `an overwrite counts the replaced file once and a pull ignores the limits`() {
        write(slot, "123456")
        assertIs<SyncOutcome.Pushed>(syncWith(limited(maxBytes = 6, maxFiles = 1)).outcome)
        write(slot, "abcdef") // same size: fits exactly
        assertIs<SyncOutcome.Pushed>(syncWith(limited(maxBytes = 6, maxFiles = 1)).outcome)
        cloud.otherMachineWrites(root, other, "pc-save-bigger-than-the-limit")
        Files.delete(saves.resolve(slot))
        assertIs<SyncOutcome.Pulled>(syncWith(limited(maxBytes = 6, maxFiles = 1)).outcome)
    }

    @Test
    fun `keep this device's keeps every local file and the cloud files that are missing locally`() {
        write(slot, "a")
        write(other, "b")
        sync()
        write(slot, "a-phone")
        Files.delete(saves.resolve(other))
        cloud.otherMachineWrites(root, slot, "a-pc")
        assertIs<SyncOutcome.NeedsResolution>(sync().outcome)
        runBlocking { engine.resolve(target(), Resolution.KeepLocal) }.also { base = it.base }
        assertEquals("a-phone", cloud.text(root, slot))
        assertEquals("b", cloud.text(root, other))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("b", read(other))
        assertEquals("a-phone", read(slot))
    }

    @Test
    fun `emptying the local folder never deletes anything in the cloud`() {
        write(slot, "a")
        write(other, "b")
        sync()
        val batches = cloud.appliedBatches.size
        Files.delete(saves.resolve(slot))
        Files.delete(saves.resolve(other))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("a", cloud.text(root, slot))
        assertEquals("b", cloud.text(root, other))
        assertEquals("a", read(slot))
        assertEquals(batches, cloud.appliedBatches.size)
    }

    @Test
    fun `a push after a local deletion changes only the edited file and the deleted one returns on the next sync`() {
        write(slot, "a")
        write(other, "b")
        sync()
        Files.delete(saves.resolve(other))
        write(slot, "a2")
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertTrue(
            cloud.appliedBatches
                .last()
                .removals
                .isEmpty(),
        )
        assertEquals("b", cloud.text(root, other))
        assertEquals("a2", cloud.text(root, slot))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("b", read(other))
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
    }

    @Test
    fun `an explicit cloud delete snapshots Steam first, removes only the chosen file and returns the new base`() {
        write(slot, "a")
        write(other, "b")
        sync()
        val result = runBlocking { engine.deleteFromCloud(target(), setOf(other)) }
        assertEquals(listOf(other), result.deleted)
        assertNull(cloud.text(root, other))
        assertEquals("a", cloud.text(root, slot))
        assertEquals(1, reasons().count { it == SnapshotReason.PRE_OVERWRITE_REMOTE })
        base = result.base
        // The local copy still exists, so the next sync pushes it back unless the user removes it too.
        Files.delete(saves.resolve(other))
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
    }

    @Test
    fun `an explicit cloud delete refuses unknown files and waits when Steam moved or has pending operations`() {
        write(slot, "a")
        sync()
        assertFailsWith<IllegalArgumentException> { runBlocking { engine.deleteFromCloud(target(), setOf(other)) } }
        assertFailsWith<IllegalArgumentException> { runBlocking { engine.deleteFromCloud(target(), emptySet()) } }
        cloud.pendingOperations = true
        val pending = runBlocking { engine.deleteFromCloud(target(), setOf(slot)) }
        assertEquals(WaitReason.PENDING_HEADS, pending.blocked)
        assertEquals("a", cloud.text(root, slot))
        cloud.pendingOperations = false
        cloud.afterList = (cloud.listCalls + 1) to { cloud.otherMachineWrites(root, other, "pc") }
        val moved = runBlocking { engine.deleteFromCloud(target(), setOf(slot)) }
        assertEquals(WaitReason.REMOTE_CHANGED, moved.blocked)
        assertEquals("a", cloud.text(root, slot))
    }

    @Test
    fun `preview decides without writing anything`() {
        write(slot, "progress-1")
        val decision = runBlocking { engine.preview(target()) }
        assertIs<Decision.Push>(decision)
        assertTrue(cloud.appliedBatches.isEmpty())
        assertEquals(0, cloud.downloads)
        assertTrue(store.list(game.gameId).isEmpty())
    }

    // --- resolving conflicts ------------------------------------------------------------------------------------

    private fun conflict(): Decision.Conflict {
        write(slot, "progress-1")
        sync()
        write(slot, "phone-2")
        cloud.otherMachineWrites(root, slot, "pc-2")
        return assertIs<SyncOutcome.NeedsResolution>(sync().outcome).conflict
    }

    private fun resolve(resolution: Resolution): SyncResult =
        runBlocking { engine.resolve(target(), resolution) }.also { base = it.base }

    @Test
    fun `keep this device uploads the local files after snapshotting Steam's`() {
        conflict()
        val result = resolve(Resolution.KeepLocal)
        assertIs<SyncOutcome.Merged>(result.outcome)
        assertEquals("phone-2", cloud.text(root, slot))
        val kept = store.list(game.gameId).single { it.reason == SnapshotReason.PRE_OVERWRITE_REMOTE }
        assertEquals("pc-2", String(store.openBlob(kept.files.single().sha256).use { it.readBytes() }))
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
    }

    @Test
    fun `keep Steam's takes the cloud files and snapshots the local ones`() {
        val c = conflict()
        val result = resolve(Resolution.KeepRemote(c.heads.single()))
        val merged = assertIs<SyncOutcome.Merged>(result.outcome)
        assertEquals("pc-2", read(slot))
        assertEquals(
            "phone-2",
            String(
                store
                    .openBlob(
                        merged.preservedLocal!!
                            .files
                            .single()
                            .sha256,
                    ).use { it.readBytes() },
            ),
        )
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
    }

    @Test
    fun `keep both takes Steam's files and pins a copy of the local ones`() {
        val c = conflict()
        val merged = assertIs<SyncOutcome.Merged>(resolve(Resolution.KeepBoth(c.heads.single())).outcome)
        assertEquals("pc-2", read(slot))
        val copy = store.list(game.gameId).single { it.reason == SnapshotReason.CONFLICT_COPY }
        assertEquals(listOf(copy.snapshotId), merged.pinned)
        assertEquals("phone-2", String(store.openBlob(copy.files.single().sha256).use { it.readBytes() }))
    }

    @Test
    fun `a choice made about an older Steam state is not applied after Steam moved on`() {
        val c = conflict()
        cloud.otherMachineWrites(root, slot, "pc-3")
        val result = resolve(Resolution.KeepRemote(c.heads.single()))
        assertIs<SyncOutcome.NeedsResolution>(result.outcome)
        assertEquals("phone-2", read(slot))
    }

    @Test
    fun `a conflict that no longer exists is resolved by the usual sync, never by the stale choice`() {
        cloud.otherMachineWrites(root, slot, "pc-1")
        write(slot, "phone-1")
        assertIs<SyncOutcome.NeedsResolution>(sync().outcome)
        Files.delete(saves.resolve(slot))
        // With an empty folder the situation is a plain pull, so "keep this device" must not push nothing over Steam.
        assertIs<SyncOutcome.Pulled>(resolve(Resolution.KeepLocal).outcome)
        assertEquals("pc-1", cloud.text(root, slot))
        assertEquals("pc-1", read(slot))
    }
}
