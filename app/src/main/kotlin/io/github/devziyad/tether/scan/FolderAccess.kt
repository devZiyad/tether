// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.scan

import android.content.ContentResolver
import android.net.Uri
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.saf.SafSaveTree
import io.github.devziyad.tether.core.storage.SaveTree
import java.io.InputStream

/** Everything the scanner needs from storage; an interface so scans can be tested without real SAF grants. */
interface FolderAccess {
    /** True if the app still holds its grant for [folder]. */
    fun isAccessible(folder: GrantedFolderEntity): Boolean

    /** Path of the folder on its volume (`Android/media/com.x/save`), or null if unknown. */
    fun volumePath(folder: GrantedFolderEntity): String?

    /** Every file below the folder, recursively. Throws on I/O or permission problems. */
    fun list(folder: GrantedFolderEntity): List<SaveFile>

    fun openRead(
        folder: GrantedFolderEntity,
        path: String,
    ): InputStream

    /** A tree over [rootPath] inside the folder, for snapshots and restores. */
    fun tree(
        folder: GrantedFolderEntity,
        rootPath: String,
    ): SaveTree
}

class SafFolderAccess(
    private val resolver: ContentResolver,
    private val folders: SafFolders,
) : FolderAccess {
    override fun isAccessible(folder: GrantedFolderEntity): Boolean = folders.hasAccess(Uri.parse(folder.treeUri))

    override fun volumePath(folder: GrantedFolderEntity): String? = folders.describe(Uri.parse(folder.treeUri))?.path

    override fun list(folder: GrantedFolderEntity): List<SaveFile> =
        SafSaveTree(resolver, Uri.parse(folder.treeUri)).list()

    override fun openRead(
        folder: GrantedFolderEntity,
        path: String,
    ): InputStream = SafSaveTree(resolver, Uri.parse(folder.treeUri)).openRead(path)

    override fun tree(
        folder: GrantedFolderEntity,
        rootPath: String,
    ): SaveTree = SafSaveTree(resolver, Uri.parse(folder.treeUri), rootPath)
}
