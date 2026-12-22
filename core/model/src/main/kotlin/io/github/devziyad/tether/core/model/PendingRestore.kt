// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Where a save set is on this device, so that an interrupted restore can be repaired without the library entry.
 *
 * @property within further patterns a file must also match (Steam Cloud syncs only some of a location's files); empty
 * if there are none.
 */
@Serializable
public data class SavePlace(
    val folderId: Long,
    val rootPath: String,
    val patterns: List<String>,
    val runner: String?,
    val within: List<String> = emptyList(),
)

/** A file that a restore changes: its content before and after (SHA-256), null where there is no such file. */
@Serializable
public data class PendingFile(
    val path: String,
    val before: String?,
    val after: String?,
)

/**
 * The note a restore leaves on disk while it runs. If it is still there when no restore is running, that restore was
 * interrupted: the save files may be a mix of two saves and must not be uploaded until they are repaired.
 *
 * @property swapping false while the new files are only being prepared next to the save (which is untouched), true
 * from the moment the save's own files may have been changed.
 * @property since when the restore started (device clock).
 */
@Serializable
public data class PendingRestore(
    val previousId: String,
    val targetId: String,
    val gameId: String,
    val format: String,
    val place: SavePlace?,
    val files: List<PendingFile>,
    val since: Long,
    val swapping: Boolean,
) {
    public fun toJson(): String = JSON.encodeToString(this)

    public companion object {
        private val JSON = Json { encodeDefaults = true }

        public fun fromJson(text: String): PendingRestore = JSON.decodeFromString(text)
    }
}
