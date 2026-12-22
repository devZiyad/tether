// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.saf

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Test-only DocumentsProvider over a plain directory. It deliberately mimics two awkward real-world behaviours:
 * mode `"w"` does NOT truncate (as on Android 10+ providers), and names containing [RENAME_MARKER] are silently
 * renamed on creation. Document ids are `root` or `root/<relative path>`.
 */
class TestDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: ROOT_COLUMNS).apply {
            newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT_ID)
                .add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
                .add(Root.COLUMN_TITLE, "Tether test root")
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE)
        }

    override fun queryDocument(
        documentId: String,
        projection: Array<out String>?,
    ): Cursor = MatrixCursor(projection ?: DOC_COLUMNS).also { addRow(it, documentId) }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(projection ?: DOC_COLUMNS)
        fileOf(parentDocumentId).listFiles()?.sortedBy { it.name }?.forEach { addRow(cursor, idOf(it)) }
        return cursor
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (givesPipes) return ParcelFileDescriptor.createPipe()[0]
        val flags =
            when (mode) {
                "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                "w" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE // no truncation
                "wt" ->
                    ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE
                else -> throw IllegalArgumentException("Unsupported mode $mode")
            }
        return ParcelFileDescriptor.open(fileOf(documentId), flags)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val name = displayName.replace(RENAME_MARKER, "renamed")
        val file = File(fileOf(parentDocumentId), name)
        if (mimeType == Document.MIME_TYPE_DIR) check(file.mkdirs() || file.isDirectory) else file.createNewFile()
        return idOf(file)
    }

    override fun renameDocument(
        documentId: String,
        displayName: String,
    ): String {
        if (!canRename) throw UnsupportedOperationException("Rename not supported")
        val target = File(fileOf(documentId).parentFile, displayName)
        check(!target.exists()) { "Already exists $target" }
        check(fileOf(documentId).renameTo(target))
        return idOf(target)
    }

    override fun deleteDocument(documentId: String) {
        val file = fileOf(documentId)
        if (!file.deleteRecursively()) throw FileNotFoundException(documentId)
    }

    override fun isChildDocument(
        parentDocumentId: String,
        documentId: String,
    ): Boolean = documentId == parentDocumentId || documentId.startsWith("$parentDocumentId/")

    private fun addRow(
        cursor: MatrixCursor,
        documentId: String,
    ) {
        val file = fileOf(documentId)
        if (!file.exists()) throw FileNotFoundException(documentId)
        cursor
            .newRow()
            .add(Document.COLUMN_DOCUMENT_ID, documentId)
            .add(Document.COLUMN_DISPLAY_NAME, if (documentId == ROOT_ID) "root" else file.name)
            .add(
                Document.COLUMN_MIME_TYPE,
                if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream",
            ).add(Document.COLUMN_SIZE, if (file.isDirectory) null else file.length())
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(
                Document.COLUMN_FLAGS,
                Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_DIR_SUPPORTS_CREATE,
            )
    }

    private fun fileOf(documentId: String): File =
        if (documentId == ROOT_ID) rootDir else File(rootDir, documentId.removePrefix("$ROOT_ID/"))

    private fun idOf(file: File): String = if (file == rootDir) ROOT_ID else "$ROOT_ID/" + file.relativeTo(rootDir).path

    companion object {
        const val AUTHORITY = "io.github.devziyad.tether.core.saf.test.documents"
        const val ROOT_ID = "root"
        const val RENAME_MARKER = "RENAME_ME"

        /** Set by each test before use. */
        lateinit var rootDir: File

        /** Some storage apps cannot rename; set back by each test that changes it. */
        var canRename = true

        /** Cloud drives hand out a pipe instead of a real file; set back by each test that changes it. */
        var givesPipes = false

        private val ROOT_COLUMNS =
            arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
        private val DOC_COLUMNS =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS,
            )
    }
}
