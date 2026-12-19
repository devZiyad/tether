// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

/**
 * A SAF tree document ID split into storage volume and path, e.g. `primary:Android/media/com.x/save` becomes
 * volume `primary`, path `Android/media/com.x/save`. Pure string handling, so it is unit-testable on the JVM.
 */
public data class TreeDocumentId(
    val volume: String,
    /** Path on the volume without leading/trailing slashes; empty for the volume root. */
    val path: String,
) {
    public val isVolumeRoot: Boolean get() = path.isEmpty()

    public companion object {
        /** Parses the document ID of a tree (`DocumentsContract.getTreeDocumentId`). Returns null if malformed. */
        public fun parse(documentId: String): TreeDocumentId? {
            val colon = documentId.indexOf(':')
            if (colon <= 0) return null
            val path = documentId.substring(colon + 1).trim('/').replace(Regex("/+"), "/")
            return TreeDocumentId(documentId.substring(0, colon), path)
        }
    }
}

/** How usable a picked folder is. */
public enum class FolderLevel { OK, WARN, BLOCKED }

public data class FolderAssessment(
    val level: FolderLevel,
    /** Explanation for the user; null when [level] is [FolderLevel.OK]. */
    val message: String?,
)

/**
 * What the platform lets an app do with a picked folder, by Android version (scoped storage differs between
 * Android 10 and 11+):
 *
 * - **API 29 (Android 10):** the picker can select any folder, including a whole volume and `Android/data`.
 * - **API 30+ (Android 11+):** the picker refuses the volume root, `Download`, and everything inside
 *   `Android/data` and `Android/obb`. Apps cannot reach those through folder access at all (no root or
 *   special access is used, by design), so a save folder there cannot be synced; `Android/media/<package>`
 *   works.
 */
public object FolderPolicy {
    public const val API_ANDROID_10: Int = 29
    public const val API_ANDROID_11: Int = 30

    private const val LIMIT_ANDROID_10 = 128
    private const val LIMIT_ANDROID_11 = 512
    private val RESTRICTED_ROOTS = listOf("Android/data", "Android/obb")

    public fun assess(
        sdkInt: Int,
        folder: TreeDocumentId,
    ): FolderAssessment {
        val restricted = RESTRICTED_ROOTS.any { folder.path == it || folder.path.startsWith("$it/") }
        val modern = sdkInt >= API_ANDROID_11
        return when {
            restricted && modern ->
                FolderAssessment(
                    FolderLevel.BLOCKED,
                    "Android 11 and newer do not allow apps to access Android/data or Android/obb. " +
                        "If the game can store saves in Android/media or a shared folder, use that instead.",
                )
            folder.isVolumeRoot && modern ->
                FolderAssessment(
                    FolderLevel.BLOCKED,
                    "Android 11 and newer do not allow granting a whole storage volume. Pick a folder inside it.",
                )
            folder.path == "Download" && modern ->
                FolderAssessment(
                    FolderLevel.BLOCKED,
                    "Android 11 and newer do not allow granting the Download folder. Pick a sub-folder.",
                )
            folder.isVolumeRoot ->
                FolderAssessment(
                    FolderLevel.WARN,
                    "This grants the whole storage volume. Scanning it can be slow; a narrower folder is better.",
                )
            else -> FolderAssessment(FolderLevel.OK, null)
        }
    }

    /** Maximum number of persisted URI permissions an app may hold (128 before Android 11, 512 from Android 11). */
    public fun persistedPermissionLimit(sdkInt: Int): Int =
        if (sdkInt >=
            API_ANDROID_11
        ) {
            LIMIT_ANDROID_11
        } else {
            LIMIT_ANDROID_10
        }
}
