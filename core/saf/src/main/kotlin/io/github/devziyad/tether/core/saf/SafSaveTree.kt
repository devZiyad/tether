// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.saf

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.storage.SaveTree
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * [SaveTree] over a Storage Access Framework tree grant. Uses [DocumentsContract] directly (not `DocumentFile`)
 * because a listing is then one query per directory instead of one per file.
 *
 * @param treeUri the persisted tree URI the user granted.
 * @param rootPath directory inside the tree to treat as the root (`""` = the granted folder itself).
 *
 * Writes always use mode `"wt"`: since Android 10 mode `"w"` is not guaranteed to truncate, and a leftover tail
 * would silently corrupt a save. Not thread-safe; use one instance per operation.
 */
public class SafSaveTree(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    rootPath: String = "",
) : SaveTree {
    private val rootSegments = rootPath.split('/').filter { it.isNotEmpty() }
    private val treeRootId = DocumentsContract.getTreeDocumentId(treeUri)
    private val idCache = HashMap<String, String>() // relative file/dir path -> document id

    override fun list(): List<SaveFile> {
        val rootId = resolveDir(emptyList(), create = false) ?: return emptyList()
        val out = ArrayList<SaveFile>()
        walk(rootId, "", out, depth = 0)
        return out
    }

    override fun openRead(path: String): InputStream {
        val id = lookupFile(path) ?: throw FileNotFoundException(path)
        return resolver.openInputStream(docUri(id)) ?: throw IOException("Provider returned no stream for $path")
    }

    override fun openWrite(path: String): OutputStream {
        val existing = lookupFile(path)
        val id = existing ?: createFile(path)
        return resolver.openOutputStream(docUri(id), "wt") ?: throw IOException("Provider returned no stream for $path")
    }

    override fun delete(path: String) {
        val id = lookupFile(path) ?: return
        if (!DocumentsContract.deleteDocument(resolver, docUri(id))) throw IOException("Could not delete $path")
        idCache.remove(path)
    }

    private fun docUri(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

    private fun walk(
        dirId: String,
        prefix: String,
        out: MutableList<SaveFile>,
        depth: Int,
    ) {
        check(depth <= MAX_DEPTH) { "Folder nesting is deeper than $MAX_DEPTH levels" }
        for (child in children(dirId)) {
            val path = prefix + child.name
            if (child.isDirectory) {
                walk(child.id, "$path/", out, depth + 1)
            } else {
                idCache[path] = child.id
                out += SaveFile(path, child.size, child.mtime)
            }
        }
    }

    /** Finds the document id of a file, trying the cache from the last [list] first and falling back to a walk. */
    private fun lookupFile(path: String): String? = idCache[path] ?: walkToFile(path)?.also { idCache[path] = it }

    private fun walkToFile(path: String): String? {
        val segments = path.split('/').filter { it.isNotEmpty() }
        val dirId = if (segments.isEmpty()) null else resolveDir(segments.dropLast(1), create = false)
        return dirId?.let { dir -> children(dir).firstOrNull { !it.isDirectory && it.name == segments.last() }?.id }
    }

    private fun createFile(path: String): String {
        val segments = path.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "Empty path" }
        val parentId = checkNotNull(resolveDir(segments.dropLast(1), create = true))
        val name = segments.last()
        val created =
            DocumentsContract.createDocument(resolver, docUri(parentId), MIME_BINARY, name)
                ?: throw IOException("Could not create $path")
        val createdId = DocumentsContract.getDocumentId(created)
        // Some providers silently rename (e.g. to avoid a name clash or add an extension); that would break paths.
        val actual = children(parentId).firstOrNull { it.id == createdId }?.name
        if (actual != name) {
            DocumentsContract.deleteDocument(resolver, created)
            throw IOException("The storage provider renamed '$name' to '$actual'; cannot write this file")
        }
        idCache[path] = createdId
        return createdId
    }

    /** Resolves (and optionally creates) the directory at [segments] below the tree root. Null if missing. */
    private fun resolveDir(
        segments: List<String>,
        create: Boolean,
    ): String? {
        var id = treeRootId
        for (segment in rootSegments + segments) {
            val next = children(id).firstOrNull { it.isDirectory && it.name == segment }?.id
            id =
                next ?: if (create) {
                    val uri =
                        DocumentsContract.createDocument(
                            resolver,
                            docUri(id),
                            DocumentsContract.Document.MIME_TYPE_DIR,
                            segment,
                        )
                            ?: throw IOException("Could not create folder $segment")
                    DocumentsContract.getDocumentId(uri)
                } else {
                    return null
                }
        }
        return id
    }

    private class Child(
        val id: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val mtime: Long,
    )

    private fun children(dirId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
        val projection =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        val cursor = resolver.query(uri, projection, null, null, null) ?: throw IOException("Could not list $dirId")
        cursor.use {
            val out = ArrayList<Child>(it.count)
            while (it.moveToNext()) {
                out +=
                    Child(
                        id = it.getString(COL_ID),
                        name = it.getString(COL_NAME),
                        isDirectory = it.getString(COL_MIME) == DocumentsContract.Document.MIME_TYPE_DIR,
                        size = if (it.isNull(COL_SIZE)) 0 else it.getLong(COL_SIZE),
                        mtime = if (it.isNull(COL_MTIME)) 0 else it.getLong(COL_MTIME),
                    )
            }
            return out
        }
    }

    private companion object {
        const val MIME_BINARY = "application/octet-stream"
        const val MAX_DEPTH = 16

        // Column positions in the projection used by children().
        const val COL_ID = 0
        const val COL_NAME = 1
        const val COL_MIME = 2
        const val COL_SIZE = 3
        const val COL_MTIME = 4
    }
}
