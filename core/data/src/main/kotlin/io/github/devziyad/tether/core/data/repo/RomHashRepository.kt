// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.repo

import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.RomHashCacheEntity

/** Cache of ROM SHA-1 hashes, valid while the file's size and mtime are unchanged. */
public class RomHashRepository(
    db: TetherDatabase,
) {
    private val dao = db.romHashDao()

    public suspend fun cached(
        folderId: Long,
        path: String,
        size: Long,
        mtime: Long,
    ): String? = dao.get(folderId, path)?.takeIf { it.size == size && it.mtime == mtime }?.sha1

    public suspend fun store(
        folderId: Long,
        path: String,
        size: Long,
        mtime: Long,
        sha1: String,
    ) {
        dao.put(RomHashCacheEntity(folderId, path, size, mtime, sha1))
    }
}
