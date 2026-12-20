// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.saf

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import io.github.devziyad.tether.core.storage.FolderPolicy
import io.github.devziyad.tether.core.storage.TreeDocumentId

/** Helpers around tree URIs and the persisted-permission list. */
public class SafFolders(
    private val resolver: ContentResolver,
    private val sdkInt: Int = android.os.Build.VERSION.SDK_INT,
) {
    /** Document id parts of the granted tree, or null if [treeUri] is not a tree URI of a storage provider. */
    public fun describe(treeUri: Uri): TreeDocumentId? =
        runCatching { TreeDocumentId.parse(DocumentsContract.getTreeDocumentId(treeUri)) }.getOrNull()

    /** Display name of the folder (last path segment, or the volume for a root grant). */
    public fun displayName(treeUri: Uri): String {
        val doc = describe(treeUri) ?: return treeUri.lastPathSegment ?: "Folder"
        return doc.path.substringAfterLast('/').ifEmpty { doc.volume }
    }

    /** Takes the persistable read+write grant for [treeUri] (call right after the picker returns it). */
    public fun persist(treeUri: Uri) {
        resolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }

    /** Gives the grant back to the OS (call when the user removes a folder). */
    public fun release(treeUri: Uri) {
        try {
            resolver.releasePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (
            @Suppress("SwallowedException") e: SecurityException,
        ) {
            // Releasing a grant we no longer hold throws; that is the state we want anyway.
        }
    }

    /** True if the app still holds a persisted read+write grant for [treeUri] (the user may revoke it in Settings). */
    public fun hasAccess(treeUri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission && it.isWritePermission }

    public fun persistedCount(): Int = resolver.persistedUriPermissions.size

    /** True if taking another grant would exceed the OS limit for this Android version. */
    public fun atPermissionLimit(): Boolean = persistedCount() >= FolderPolicy.persistedPermissionLimit(sdkInt)

    public companion object {
        /** `content://` URI of the primary volume's root, usable as `EXTRA_INITIAL_URI` for the folder picker. */
        public fun primaryRootInitialUri(): Uri = primaryInitialUri("")

        /**
         * Initial picker location for [path] on the primary volume (for example `Penuts/Saves`). It is only a hint
         * to the picker; the user can navigate anywhere, and nothing is granted until they confirm.
         */
        public fun primaryInitialUri(path: String): Uri =
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:" + path.trim('/'),
            )
    }
}
