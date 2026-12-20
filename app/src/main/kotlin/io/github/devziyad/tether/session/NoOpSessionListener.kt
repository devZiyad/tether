// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import io.github.devziyad.tether.core.session.ActiveSession
import io.github.devziyad.tether.core.session.SessionListener

/**
 * Stand-in until the sync coordinator (task 2.11) takes over: sessions are detected and recorded in `play_session`,
 * but nothing is synced yet.
 */
object NoOpSessionListener : SessionListener {
    override suspend fun onStarted(session: ActiveSession) = Unit

    override suspend fun onEnded(
        session: ActiveSession,
        endedAt: Long,
        rowId: Long,
    ) = Unit
}
