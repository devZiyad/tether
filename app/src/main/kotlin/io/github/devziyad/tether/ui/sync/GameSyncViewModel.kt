// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SyncStateEntity
import io.github.devziyad.tether.core.sync.PendingConflict
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.sync.ConflictDetails
import io.github.devziyad.tether.sync.ConflictSide
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sync status and the conflict prompt of one game (SPEC section 2). */
@HiltViewModel
class GameSyncViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        db: TetherDatabase,
        private val coordinator: SyncCoordinator,
        private val details: ConflictDetails,
    ) : ViewModel() {
        private val gameId: String = checkNotNull(savedState["gameId"])

        val status: StateFlow<SyncStateEntity?> =
            db
                .syncStateDao()
                .observeAll()
                .map { all -> all.filter { it.gameId == gameId }.maxByOrNull { it.lastSyncAt ?: 0 } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        val conflict: StateFlow<PendingConflict?> =
            coordinator.conflicts
                .map { pending -> pending.values.firstOrNull { it.unit.game.gameId == gameId } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        private val _sides = MutableStateFlow<List<ConflictSide>?>(null)

        /** Non-null while the conflict prompt is open. */
        val sides: StateFlow<List<ConflictSide>?> = _sides.asStateFlow()

        private val _busy = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val messages: SharedFlow<String> = _messages

        fun syncNow() =
            launchBusy {
                val results = coordinator.syncGameId(gameId, SyncTrigger.MANUAL)
                _messages.tryEmit(if (results.isEmpty()) "Nothing to sync. Is a server set up?" else summary(results))
            }

        fun openConflict() {
            val pending = conflict.value ?: return
            launchBusy { _sides.value = details.sides(pending) }
        }

        fun closeConflict() {
            _sides.value = null
        }

        fun resolve(resolution: Resolution) {
            val pending = conflict.value ?: return
            _sides.value = null
            launchBusy {
                val result = coordinator.resolve(pending.unit.game, resolution)
                _messages.tryEmit(result?.let { summary(listOf(it)) } ?: "That conflict is no longer there.")
            }
        }

        private fun launchBusy(block: suspend () -> Unit) {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch {
                try {
                    block()
                } finally {
                    _busy.value = false
                }
            }
        }

        private fun summary(results: List<UnitResult>): String =
            results.joinToString(" ") {
                when (it) {
                    is UnitResult.Failed -> "Could not sync: ${it.message}"
                    is UnitResult.Skipped -> it.reason.replaceFirstChar { c -> c.uppercase() } + "."
                    is UnitResult.Done -> outcomeText(it.outcome)
                }
            }

        private fun outcomeText(outcome: SyncOutcome): String =
            when (outcome) {
                SyncOutcome.UpToDate -> "Already in sync."
                is SyncOutcome.Pushed -> "Saved to your server."
                is SyncOutcome.Pulled -> "Got the newer save from your server."
                is SyncOutcome.NeedsResolution -> "The saves differ: choose which to keep."
                is SyncOutcome.Waiting -> "Another device is still uploading; try again soon."
                is SyncOutcome.Merged -> "Conflict resolved."
            }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
