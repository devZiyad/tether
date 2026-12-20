// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SyncLogEntity
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncTrigger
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
        private val coordinator: SyncCoordinator,
    ) : ViewModel() {
        val lines: StateFlow<List<SyncLogEntity>> =
            db
                .syncLogDao()
                .observeRecent(LIMIT)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        val running: StateFlow<Boolean> = coordinator.running

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
        val messages: SharedFlow<String> = _messages

        fun syncAll() {
            viewModelScope.launch {
                val results = coordinator.syncAll(SyncTrigger.MANUAL)
                _messages.tryEmit(
                    if (results.isEmpty()) {
                        "Nothing to sync. Is a server set up?"
                    } else {
                        "Checked ${results.size} game(s)."
                    },
                )
            }
        }

        private companion object {
            const val LIMIT = 200
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
