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

    private suspend fun load(pending: PendingConflict): List<ConflictSide> {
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
