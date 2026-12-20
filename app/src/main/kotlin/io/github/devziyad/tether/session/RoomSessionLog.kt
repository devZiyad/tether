// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import io.github.devziyad.tether.core.data.dao.PlaySessionDao
import io.github.devziyad.tether.core.data.entity.PlaySessionEntity
import io.github.devziyad.tether.core.session.ActiveSession
import io.github.devziyad.tether.core.session.SessionLog

/** [SessionLog] over the `play_session` table. */
class RoomSessionLog(
    private val dao: PlaySessionDao,
) : SessionLog {
    /**
     * The newest session still open. Older open rows can only come from a crash during a crash; they are closed with
     * zero length rather than left to look like running sessions forever.
     */
    override suspend fun openSession(): Pair<Long, ActiveSession>? {
        val open = dao.open().sortedByDescending { it.startedAt }
        open.drop(1).forEach { dao.finish(it.id, it.startedAt, it.gameId) }
        return open.firstOrNull()?.let { it.id to ActiveSession(it.runner, it.packageName, it.startedAt) }
    }

    override suspend fun started(session: ActiveSession): Long =
        dao.insert(
            PlaySessionEntity(
                runner = session.runnerId,
                packageName = session.packageName,
                gameId = null,
                startedAt = session.startedAt,
                endedAt = null,
            ),
        )

    /** Closes the row. The game stays unattributed here; the coordinator sets it when it can (task 2.11). */
    override suspend fun ended(
        rowId: Long,
        endedAt: Long,
    ) = dao.finish(rowId, endedAt, null)
}
