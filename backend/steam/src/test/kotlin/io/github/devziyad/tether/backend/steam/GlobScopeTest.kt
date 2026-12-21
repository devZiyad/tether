// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.DirectorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.Base
import io.github.devziyad.tether.core.sync.Decision
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncResult
import io.github.devziyad.tether.core.sync.SyncTarget
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Hard requirement (maintainer, 2026-12-20): Steam sync works only on the files the game profile's globs match. It
 * never uploads, overwrites or deletes cloud files outside them, never writes local files outside them, and decides
 * on the matched subset only.
 *
 * Modelled on the acceptance game: the cloud holds `shared.dat`, `user1.dat` and `user1_1.5.12620.dat` under one
 * prefix, and the profile matches the save slots only (`user?.dat`). The glob syntax has no character classes, so
 * `user[1-4].dat` is not available; `user*.dat` or `*.dat` would wrongly include the version file. Names are the real
 * ones from the read-only session, contents are synthetic.
 */
class GlobScopeTest {
    private val prefix = "%WinAppDataLocalLow%Team Cherry/Hollow Knight/"
    private val game = GameKey("example-hollow-knight", "example-fmt")
    private val dirs = ArrayList<Path>()
    private val cloud = FakeSteamCloud()

    private val home = Files.createTempDirectory("tether-glob-test").also { dirs.add(it) }
    private val saves = Files.createDirectories(home.resolve("saves"))
    private val store = SnapshotStore(home.resolve("snapshots"), "example-device")
    private val config = SteamGameConfig(1L, CloudMapping(prefix, listOf("user?.dat")))
    private val engine = SteamSyncEngine(cloud, store) { config }
    private var base: Base? = null

    @AfterEach
    fun cleanUp() {
        dirs.forEach { it.toFile().deleteRecursively() }
    }

    /** The cloud as the PC leaves it: slot 1, the shared file and the game's version backup. */
    private fun pcCloud() {
        cloud.otherMachineWrites(prefix, "shared.dat", "shared-v1")
        cloud.otherMachineWrites(prefix, "user1.dat", "slot1-pc")
        cloud.otherMachineWrites(prefix, "user1_1.5.12620.dat", "slot1-version-backup")
    }

    private fun write(
        name: String,
        text: String,
    ) = Files.write(saves.resolve(name), text.toByteArray())

    private fun read(name: String): String? =
        saves
            .resolve(name)
            .takeIf {
                Files.exists(it)
            }?.let { String(Files.readAllBytes(it)) }

    private fun target() = SyncTarget(game, DirectorySaveTree(saves), base, "runner-x", SnapshotReason.MANUAL_SYNC)

    private fun sync(): SyncResult = runBlocking { engine.sync(target()) }.also { base = it.base }

    private fun assertOutsideGlobUntouched() {
        assertEquals("shared-v1", cloud.text(prefix, "shared.dat"))
        assertEquals("slot1-version-backup", cloud.text(prefix, "user1_1.5.12620.dat"))
    }

    private fun touchedPaths(): Set<String> =
        cloud.appliedBatches.flatMap { b -> b.uploads.map { it.path } + b.removals.map { it.path } }.toSet()

    @Test
    fun `a push from the phone uploads the slot and leaves the other cloud files alone`() {
        cloud.otherMachineWrites(prefix, "shared.dat", "shared-v1")
        cloud.otherMachineWrites(prefix, "user1_1.5.12620.dat", "slot1-version-backup")
        write("user1.dat", "slot1-phone")
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertEquals("slot1-phone", cloud.text(prefix, "user1.dat"))
        assertOutsideGlobUntouched()
        assertEquals(setOf("user1.dat"), touchedPaths())
    }

    @Test
    fun `overwriting the slot never touches shared dat or the version file`() {
        pcCloud()
        write("user1.dat", "slot1-pc") // same as the cloud: in sync
        sync()
        write("user1.dat", "slot1-phone-2")
        assertIs<SyncOutcome.Pushed>(sync().outcome)
        assertOutsideGlobUntouched()
        assertEquals(setOf("user1.dat"), touchedPaths())
    }

    @Test
    fun `changes to files outside the globs are not a change at all`() {
        pcCloud()
        write("user1.dat", "slot1-pc")
        sync()
        cloud.otherMachineWrites(prefix, "shared.dat", "shared-v2")
        cloud.otherMachineWrites(prefix, "user1_1.5.12620.dat", "backup-v2")
        // Decisions use the matched subset only, so Steam moving on for other files is neither a pull nor a conflict.
        assertEquals(Decision.InSync::class, runBlocking { engine.preview(target()) }::class)
        assertIs<SyncOutcome.UpToDate>(sync().outcome)
        assertTrue(cloud.appliedBatches.isEmpty())
        assertEquals("shared-v2", cloud.text(prefix, "shared.dat"))
    }

    @Test
    fun `a PC change to the slot is pulled and no other cloud file lands in the folder`() {
        pcCloud()
        write("user1.dat", "slot1-pc")
        sync()
        cloud.otherMachineWrites(prefix, "user1.dat", "slot1-played-on-pc")
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("slot1-played-on-pc", read("user1.dat"))
        assertNull(read("shared.dat"))
        assertNull(read("user1_1.5.12620.dat"))
    }

    @Test
    fun `first sync into an empty folder pulls only the matched slot`() {
        pcCloud()
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals(
            setOf("user1.dat"),
            Files.list(saves).use { s ->
                s.map { it.fileName.toString() }.toList().toSet()
            },
        )
    }

    @Test
    fun `local files outside the globs are never uploaded or deleted`() {
        pcCloud()
        write("user1.dat", "slot1-pc")
        write("notes.txt", "local-only")
        write("user1.dat.bak", "local-only-backup")
        sync()
        write("user1.dat", "slot1-phone")
        sync()
        assertNull(cloud.text(prefix, "notes.txt"))
        assertNull(cloud.text(prefix, "user1.dat.bak"))
        cloud.otherMachineWrites(prefix, "user1.dat", "slot1-pc-again")
        sync()
        assertEquals("local-only", read("notes.txt"))
        assertEquals("local-only-backup", read("user1.dat.bak"))
    }

    @Test
    fun `a slot missing locally is pulled back and never removed from the cloud`() {
        pcCloud()
        cloud.otherMachineWrites(prefix, "user2.dat", "slot2-pc")
        write("user1.dat", "slot1-pc")
        write("user2.dat", "slot2-pc")
        sync()
        Files.delete(saves.resolve("user2.dat"))
        assertIs<SyncOutcome.Pulled>(sync().outcome)
        assertEquals("slot2-pc", cloud.text(prefix, "user2.dat"))
        assertEquals("slot2-pc", read("user2.dat"))
        assertEquals("slot1-pc", cloud.text(prefix, "user1.dat"))
        assertOutsideGlobUntouched()
        assertTrue(cloud.appliedBatches.all { it.removals.isEmpty() })
    }

    @Test
    fun `an explicit delete of one slot never touches files outside the globs`() {
        pcCloud()
        cloud.otherMachineWrites(prefix, "user2.dat", "slot2-pc")
        write("user1.dat", "slot1-pc")
        write("user2.dat", "slot2-pc")
        sync()
        val result = runBlocking { engine.deleteFromCloud(target(), setOf("user2.dat")) }
        assertEquals(listOf("user2.dat"), result.deleted)
        assertNull(cloud.text(prefix, "user2.dat"))
        assertEquals("slot1-pc", cloud.text(prefix, "user1.dat"))
        assertOutsideGlobUntouched()
        assertFailsWith<IllegalArgumentException> {
            runBlocking { engine.deleteFromCloud(target(), setOf("shared.dat")) }
        }
        assertEquals("shared-v1", cloud.text(prefix, "shared.dat"))
    }

    @Test
    fun `resolving a conflict either way keeps every file outside the globs`() {
        pcCloud()
        write("user1.dat", "slot1-pc")
        sync()
        write("user1.dat", "slot1-phone")
        cloud.otherMachineWrites(prefix, "user1.dat", "slot1-pc-2")
        val conflict = assertIs<SyncOutcome.NeedsResolution>(sync().outcome).conflict
        runBlocking { engine.resolve(target(), Resolution.KeepLocal) }.also { base = it.base }
        assertEquals("slot1-phone", cloud.text(prefix, "user1.dat"))
        assertOutsideGlobUntouched()

        write("user1.dat", "slot1-phone-3")
        cloud.otherMachineWrites(prefix, "user1.dat", "slot1-pc-3")
        val second = assertIs<SyncOutcome.NeedsResolution>(sync().outcome).conflict
        runBlocking { engine.resolve(target(), Resolution.KeepRemote(second.heads.single())) }.also { base = it.base }
        assertEquals("slot1-pc-3", read("user1.dat"))
        assertOutsideGlobUntouched()
        assertEquals(1, conflict.heads.size)
        assertTrue(touchedPaths().all { it == "user1.dat" })
    }
}
