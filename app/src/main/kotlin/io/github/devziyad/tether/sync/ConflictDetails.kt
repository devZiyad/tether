// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.PendingConflict
import io.github.devziyad.tether.core.sync.PlaytimeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** One side of a conflict as the prompt shows it (SPEC section 2): device, time, size and session playtime. */
data class ConflictSide(
    val device: String,
    val time: Long?,
    val bytes: Long?,
    val playtimeMillis: Long?,
    /** The remote head this side stands for; null for this device's own save. */
    val head: Head?,
)

/** Collects what the conflict prompt shows. Anything the server does not (yet) tell us stays null ("unknown"). */
class ConflictDetails(
    private val ports: AppSyncPorts,
) {
    suspend fun sides(pending: PendingConflict): List<ConflictSide> = withContext(Dispatchers.IO) { load(pending) }

    private suspend fun load(pending: PendingConflict): List<ConflictSide> =
        if (pending.conflict.heads.any { it.device == STEAM_DEVICE }) steamSides(pending) else webdavSides(pending)

    /**
     * A Steam Cloud conflict: this device's files against Steam's single state. Steam has no device names, no
     * per-device playtime and no cheap size, so those stay unknown; the time is Steam's newest file time.
     */
    private fun steamSides(pending: PendingConflict): List<ConflictSide> {
        val files = pending.unit.tree.list()
        val local = ConflictSide("This device", files.maxOfOrNull { it.mtime }, files.sumOf { it.size }, null, null)
        val remote =
            pending.conflict.heads.map { head ->
                ConflictSide("Steam Cloud", head.updatedAt.takeIf { it > 0 }, null, null, head)
            }
        return listOf(local) + remote
    }

    private suspend fun webdavSides(pending: PendingConflict): List<ConflictSide> {
        val backend = ports.backend() ?: return emptyList()
        val gameId = pending.unit.game.gameId
        val (names, byDevice) =
            try {
                backend.listDevices().associate { it.deviceId to it.name } to
                    PlaytimeLog.summarize(PlaytimeLog.load(backend)).byDeviceGame
            } catch (
                @Suppress("SwallowedException") e: IOException, // details are a nicety; the choice still works
            ) {
                emptyMap<String, String>() to emptyMap()
            }
        val files = pending.unit.tree.list()
        val local =
            ConflictSide(
                device = "This device",
                time = files.maxOfOrNull { it.mtime },
                bytes = files.sumOf { it.size },
                playtimeMillis = byDevice[backend.deviceId]?.get(gameId),
                head = null,
            )
        val remote =
            pending.conflict.heads.sortedByDescending { it.updatedAt }.map { head ->
                ConflictSide(
                    device = names[head.device] ?: head.device,
                    time = head.updatedAt,
                    bytes = sizeOf(backend, pending, head),
                    playtimeMillis = byDevice[head.device]?.get(gameId),
                    head = head,
                )
            }
        return listOf(local) + remote
    }

    private companion object {
        /** The device id the Steam engine gives its single head (`RemoteSet.DEVICE`). */
        const val STEAM_DEVICE = "steam"
    }

    @Suppress("SwallowedException") // size is optional information
    private suspend fun sizeOf(
        backend: Backend,
        pending: PendingConflict,
        head: Head,
    ): Long? =
        try {
            backend.getSet(pending.unit.game, head.snapshotId)?.totalBytes
        } catch (e: IOException) {
            null
        }
}
