// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.saf

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.RestoreEngine
import io.github.devziyad.tether.core.storage.RestoreException
import io.github.devziyad.tether.core.storage.SaveSetHasher
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.storage.StagedNames
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// All content is synthetic (seeded random bytes). The provider is test-only and backed by the app's cache dir.
@RunWith(AndroidJUnit4::class)
class SafSaveTreeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = context.contentResolver
    private lateinit var root: File
    private lateinit var storeDir: File
    private val treeUri: Uri =
        DocumentsContract.buildTreeDocumentUri(TestDocumentsProvider.AUTHORITY, TestDocumentsProvider.ROOT_ID)

    @Before
    fun setUp() {
        root =
            File(context.cacheDir, "saf-test-root").also {
                it.deleteRecursively()
                it.mkdirs()
            }
        storeDir =
            File(context.cacheDir, "saf-test-store").also {
                it.deleteRecursively()
                it.mkdirs()
            }
        TestDocumentsProvider.rootDir = root
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        storeDir.deleteRecursively()
    }

    private fun tree(rootPath: String = "") = SafSaveTree(resolver, treeUri, rootPath)

    private fun write(
        t: SafSaveTree,
        path: String,
        bytes: ByteArray,
    ) = t.openWrite(path).use { it.write(bytes) }

    private fun read(
        t: SafSaveTree,
        path: String,
    ) = t.openRead(path).use { it.readBytes() }

    @Test
    fun emptyTreeLists() {
        assertEquals(emptyList(), tree().list())
    }

    @Test
    fun writeCreatesNestedDirectoriesAndListsRelativePaths() {
        val t = tree()
        write(t, "a.bin", byteArrayOf(1, 2, 3))
        write(t, "dir/sub/b.bin", ByteArray(0))
        val listed = tree().list().associateBy { it.path }
        assertEquals(setOf("a.bin", "dir/sub/b.bin"), listed.keys)
        assertEquals(3, listed.getValue("a.bin").size)
        assertEquals(0, listed.getValue("dir/sub/b.bin").size)
        assertContentEquals(byteArrayOf(1, 2, 3), read(tree(), "a.bin"))
        assertTrue(File(root, "dir/sub/b.bin").isFile)
    }

    @Test
    fun overwritingWithShorterContentTruncates() {
        val t = tree()
        write(t, "save.bin", ByteArray(1000) { 7 })
        write(t, "save.bin", byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), File(root, "save.bin").readBytes())
    }

    @Test
    fun theTestProviderReallyDoesNotTruncateOnPlainWriteMode() {
        // Guards the guard: proves overwritingWithShorterContentTruncates would fail if SafSaveTree used "w".
        write(tree(), "save.bin", ByteArray(1000) { 7 })
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "root/save.bin")
        resolver.openOutputStream(uri, "w")!!.use { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(1000, File(root, "save.bin").length())
    }

    @Test
    fun unicodeAndSpacedNamesRoundTrip() {
        val t = tree()
        write(t, "ü ñ 日本.sav", byteArrayOf(9))
        write(t, "with space/a b.bin", byteArrayOf(8))
        assertEquals(setOf("ü ñ 日本.sav", "with space/a b.bin"), tree().list().map { it.path }.toSet())
        assertContentEquals(byteArrayOf(8), read(tree(), "with space/a b.bin"))
    }

    @Test
    fun deleteRemovesFilesAndIgnoresMissingOnes() {
        val t = tree()
        write(t, "x/y.bin", byteArrayOf(1))
        t.list() // populate the id cache like a real scan
        t.delete("x/y.bin")
        t.delete("x/y.bin")
        t.delete("never/existed")
        assertEquals(emptyList(), tree().list())
    }

    @Test
    fun rootPathScopesTheTree() {
        write(tree(), "outside.bin", byteArrayOf(1))
        write(tree("sub/dir"), "inside.bin", byteArrayOf(2))
        assertEquals(listOf("inside.bin"), tree("sub/dir").list().map { it.path })
        assertTrue(File(root, "sub/dir/inside.bin").isFile)
        assertEquals(emptyList(), tree("does/not/exist").list())
    }

    @Test
    fun readingAMissingFileThrows() {
        assertFailsWith<java.io.FileNotFoundException> { tree().openRead("nope.bin") }
    }

    @Test
    fun aProviderThatRenamesFilesIsDetectedAndNothingIsLeftBehind() {
        assertFailsWith<IOException> { write(tree(), "${TestDocumentsProvider.RENAME_MARKER}.sav", byteArrayOf(1)) }
        assertEquals(0, root.listFiles()?.size ?: 0)
    }

    @Test
    fun snapshotModifyRestoreIsByteExactThroughSaf() {
        val rnd = Random(42)
        val original =
            mapOf(
                "slot1.bin" to rnd.nextBytes(50_000),
                "empty.bin" to ByteArray(0),
                "ü/ñ 日本.sav" to rnd.nextBytes(777),
                "deep/er/x.dat" to rnd.nextBytes(4096),
                "big/save.img" to rnd.nextBytes(3 * 1024 * 1024 + 17),
            )
        val saf = tree()
        original.forEach { (p, b) -> write(saf, p, b) }
        write(saf, "unrelated.txt", byteArrayOf(5)) // outside the location's patterns

        val patterns = listOf("*.bin", "**/*.sav", "**/*.dat", "**/*.img")
        val view = FilteredSaveTree(tree(), patterns)
        val store = SnapshotStore(storeDir.toPath(), "test-device")
        val snap = store.create(view, "game", "fmt", SnapshotReason.MANUAL)

        // Modify, delete and add files through SAF.
        write(tree(), "slot1.bin", byteArrayOf(9, 9, 9))
        tree().delete("ü/ñ 日本.sav")
        write(tree(), "extra.bin", byteArrayOf(1))
        write(tree(), "big/save.img", ByteArray(10))

        val result = RestoreEngine(store).restore(snap.snapshotId, FilteredSaveTree(tree(), patterns))

        // Byte-exact: every file equals the original and the canonical hash is identical.
        val after = tree()
        original.forEach { (p, b) -> assertContentEquals(b, read(after, p), "bytes differ for $p") }
        assertFalse(File(root, "extra.bin").exists())
        assertContentEquals(byteArrayOf(5), read(after, "unrelated.txt"))
        assertEquals(snap.setHash, SaveSetHasher.hash(FilteredSaveTree(after, patterns)).setHash)
        assertEquals(snap.setHash, result.restoredSetHash)
        assertEquals(SnapshotReason.PRE_RESTORE, result.preRestore.reason)
    }

    @Test
    fun renameMovesContentAndNeverReplacesAFile() {
        val t = tree()
        write(t, "dir/a.sav", byteArrayOf(1))
        write(t, "dir/b.sav", byteArrayOf(2))
        assertFailsWith<IOException> { t.rename("dir/a.sav", "dir/b.sav") }
        assertContentEquals(byteArrayOf(2), read(tree(), "dir/b.sav"))
        t.rename("dir/a.sav", "dir/c.sav")
        assertFalse(t.exists("dir/a.sav"))
        assertContentEquals(byteArrayOf(1), read(t, "dir/c.sav"))
    }

    @Test
    fun temporaryFilesAreNotListedButCanBeFound() {
        val t = tree()
        write(t, StagedNames.new("a.sav"), byteArrayOf(1))
        assertEquals(emptyList(), tree().list())
        assertTrue(t.exists(StagedNames.new("a.sav")))
    }

    @Test
    fun aFileCanBeFlushedAlsoAfterARename() {
        val t = tree()
        write(t, "a.sav", byteArrayOf(1, 2))
        t.flush("a.sav")
        t.rename("a.sav", "b.sav")
        t.flush("b.sav")
        assertContentEquals(byteArrayOf(1, 2), read(tree(), "b.sav"))
        assertFailsWith<IOException> { t.flush("a.sav") }
    }

    @Test
    fun aStorageAppThatCannotFlushIsNotAnError() {
        val t = tree()
        write(t, "a.sav", byteArrayOf(1))
        TestDocumentsProvider.givesPipes = true
        try {
            t.flush("a.sav")
        } finally {
            TestDocumentsProvider.givesPipes = false
        }
    }

    /** What SnapshotStore relies on in Tether's own storage: Android lets an app flush the names in its own folders. */
    @Test
    fun anOwnFolderCanBeFlushed() {
        FileChannel.open(storeDir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    @Test
    fun aStorageAppThatCannotRenameLeavesTheSaveAlone() {
        val t = tree()
        write(t, "a.sav", byteArrayOf(1))
        val store = SnapshotStore(storeDir.toPath(), "test-device")
        val snap = store.create(t, "game", "fmt", SnapshotReason.MANUAL)
        write(t, "a.sav", byteArrayOf(2))
        TestDocumentsProvider.canRename = false
        try {
            val e = assertFailsWith<RestoreException.Failed> { RestoreEngine(store).restore(snap.snapshotId, tree()) }
            assertTrue(e.rolledBack)
        } finally {
            TestDocumentsProvider.canRename = true
        }
        assertEquals(listOf("a.sav"), root.list()?.toList())
        assertContentEquals(byteArrayOf(2), read(tree(), "a.sav"))
    }

    @Test
    fun folderHelpersParseTreeUris() {
        val folders = SafFolders(resolver)
        val picked =
            DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Android/media/com.x/save",
            )
        assertEquals("Android/media/com.x/save", folders.describe(picked)?.path)
        assertEquals("save", folders.displayName(picked))
        val rootGrant = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:")
        assertEquals("primary", folders.displayName(rootGrant))
        assertFalse(folders.hasAccess(picked)) // nothing was granted to this app
    }
}
