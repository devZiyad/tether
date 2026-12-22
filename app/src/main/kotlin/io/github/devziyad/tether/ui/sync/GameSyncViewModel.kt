// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.SteamSyncStateEntity
import io.github.devziyad.tether.core.data.entity.SyncStateEntity
import io.github.devziyad.tether.core.sync.PendingConflict
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.sync.ConflictDetails
import io.github.devziyad.tether.sync.ConflictSide
import io.github.devziyad.tether.sync.NothingSynced
import io.github.devziyad.tether.sync.SaveGuard
import io.github.devziyad.tether.sync.toCloseFirst
import io.github.devziyad.tether.ui.common.CloseFirst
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
        private val coordinator: Syncer,
        private val details: ConflictDetails,
        guard: SaveGuard,
        private val nothing: NothingSynced,
    ) : ViewModel() {
        private val gameId: String = checkNotNull(savedState["gameId"])

        /** What the last sync with the server did for this game, or null if it never ran. */
        val status: StateFlow<SyncStateEntity?> =
            db
                .syncStateDao()
                .observeAll()
                .map { all -> all.filter { it.gameId == gameId }.maxByOrNull { it.lastSyncAt ?: 0 } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        /** What the last sync with Steam Cloud did for this game, or null if it never ran. */
        val steamStatus: StateFlow<SteamSyncStateEntity?> =
            db
                .steamDao()
                .observeSyncState(gameId)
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

        private val closeFirst = CloseFirst(guard)

        /** Non-null while the user is asked whether the game is closed. */
        val toClose: StateFlow<List<String>?> = closeFirst.names

        fun syncNow() = launchBusy { sync() }

        private suspend fun sync() {
            val results = coordinator.syncGameId(gameId, SyncTrigger.MANUAL)
            if (results.isEmpty()) {
                _messages.tryEmit(nothing.reasonFor(gameId))
            } else {
                report(results) { sync() }
            }
        }

        /** Says what happened, or asks to close the game and then does [again]. */
        private fun report(
            results: List<UnitResult>,
            again: suspend () -> Unit,
        ) {
            val open = results.toCloseFirst()
            if (open.isEmpty()) {
                _messages.tryEmit(summary(results))
            } else {
                closeFirst.ask(open.associate { it.game.gameId to it.name }, again)
            }
        }

        fun gameIsClosed() = launchBusy { closeFirst.confirm() }

        fun cancelClose() {
            closeFirst.cancel()
            _messages.tryEmit("Nothing was replaced.")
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
            launchBusy { apply(pending, resolution) }
        }

        private suspend fun apply(
            pending: PendingConflict,
            resolution: Resolution,
        ) {
            val result = coordinator.resolve(pending.unit.game, resolution)
            if (result == null) {
                _messages.tryEmit("That conflict is no longer there.")
            } else {
                report(listOf(result)) { apply(pending, resolution) }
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
                    is UnitResult.Done -> SyncText.outcome(it.outcome, it.remote)
                }
            }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
