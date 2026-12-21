// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.managed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.dao.ManagedRow
import io.github.devziyad.tether.core.data.repo.GameAdmin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The games the user hid, paused or removed (with their snapshots kept): the one place that undoes each. */
@HiltViewModel
class ManagedGamesViewModel
    @Inject
    constructor(
        private val admin: GameAdmin,
    ) : ViewModel() {
        val rows: StateFlow<List<ManagedRow>> =
            admin.observeManaged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val messages: SharedFlow<String> = _messages

        fun show(row: ManagedRow) {
            viewModelScope.launch { admin.setHidden(row.gameId, false) }
        }

        fun resume(row: ManagedRow) {
            viewModelScope.launch { admin.setSyncPaused(row.gameId, false) }
        }

        /** Deletes a removed game's kept snapshots (Tether's own copies) and its entry. */
        fun forget(row: ManagedRow) {
            viewModelScope.launch { admin.forget(row.gameId)?.let { _messages.tryEmit(it.reason) } }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
