// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.sync.NothingSynced
import io.github.devziyad.tether.sync.SaveGuard
import io.github.devziyad.tether.sync.toCloseFirst
import io.github.devziyad.tether.ui.common.CloseFirst
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SyncLogViewModel
    @Inject
    constructor(
        db: TetherDatabase,
        private val coordinator: Syncer,
        guard: SaveGuard,
        private val nothing: NothingSynced,
    ) : ViewModel() {
        val lines: StateFlow<List<SyncLogEntity>> =
            db
                .syncLogDao()
                .observeRecent(LIMIT)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        val running: StateFlow<Boolean> = coordinator.running

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
        val messages: SharedFlow<String> = _messages

        private val closeFirst = CloseFirst(guard)

        /** The games whose newer save waits for them to be closed, or null if nothing is asked. */
        val toClose: StateFlow<List<String>?> = closeFirst.names

        fun syncAll() {
            viewModelScope.launch {
                val results = coordinator.syncAll(SyncTrigger.MANUAL)
                report(results, "Checked ${results.size} game(s).")
            }
        }

        private suspend fun report(
            results: List<UnitResult>,
            done: String,
        ) {
            val open = results.toCloseFirst().associate { it.game.gameId to it.name }
            when {
                results.isEmpty() -> _messages.tryEmit(nothing.reasonForAll())
                open.isEmpty() -> _messages.tryEmit(done)
                // The other games are finished; only these are synced again.
                else ->
                    closeFirst.ask(open) {
                        report(open.keys.flatMap { coordinator.syncGameId(it, SyncTrigger.MANUAL) }, done)
                    }
            }
        }

        fun gamesAreClosed() {
            viewModelScope.launch { closeFirst.confirm() }
        }

        fun cancelClose() {
            closeFirst.cancel()
            _messages.tryEmit("The other games were synced. These were left as they are.")
        }

        private companion object {
            const val LIMIT = 200
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
