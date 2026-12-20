// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.repo

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.model.FolderBinding
import kotlinx.coroutines.flow.Flow

/** The folders the user granted. Releasing the OS-level URI permission is the caller's job (`:core:saf`). */
public class FolderRepository(
    private val db: TetherDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.folderDao()

    public fun observeAll(): Flow<List<GrantedFolderEntity>> = dao.observeAll()

    public suspend fun getAll(): List<GrantedFolderEntity> = dao.getAll()

    public suspend fun get(id: Long): GrantedFolderEntity? = dao.get(id)

    /** Adds a folder, or updates the binding/name of an already granted one. Returns the folder id. */
    public suspend fun add(
        treeUri: String,
        displayName: String,
        binding: FolderBinding,
    ): Long {
        val existing = dao.getByUri(treeUri)
        if (existing != null) {
            dao.setBinding(existing.id, binding)
            return existing.id
        }
        return dao.insert(
            GrantedFolderEntity(treeUri = treeUri, displayName = displayName, binding = binding, addedAt = clock()),
        )
    }

    /** Renames a folder in Tether's list only. The folder on the device keeps its name. */
    public suspend fun rename(
        id: Long,
        displayName: String,
    ) {
        if (displayName.isNotBlank()) dao.setDisplayName(id, displayName.trim())
    }

    /**
     * Changes what a folder is for. Only the label changes: no file is read or written. The caller rescans so that
     * games are matched against the new role; locations the scan no longer finds there are dropped (their snapshots
     * stay), and a manual game's location is kept.
     */
    public suspend fun rebind(
        id: Long,
        binding: FolderBinding,
    ) {
        dao.setBinding(id, binding)
    }

    /**
     * Forgets a folder. Its locations and ROM-hash cache go with it; games and snapshots stay, so no saved data
     * is ever lost by removing access.
     */
    public suspend fun remove(id: Long) {
        dao.delete(id)
        db.gameDao().deleteEmptyGames()
    }
}
