// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.dao.LibraryRow
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.scan.FolderScanResult
import io.github.devziyad.tether.scan.ScanOrchestrator
import io.github.devziyad.tether.scan.ScanStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SyncBadge { LOCAL_ONLY, SYNCED, CONFLICT }

/** What the library screen shows; [Loading] avoids flashing the empty state before the first database read. */
sealed interface LibraryUi {
    data object Loading : LibraryUi

    data object NoFolders : LibraryUi

    data class Games(
        val rows: List<LibraryRow>,
    ) : LibraryUi
}

@HiltViewModel
class LibraryViewModel
    @Inject
    constructor(
        library: LibraryRepository,
        folders: FolderRepository,
        private val scanner: ScanOrchestrator,
        private val settings: AppSettings,
        db: TetherDatabase,
        coordinator: SyncCoordinator,
    ) : ViewModel() {
        /** Per game: needs a decision, has been synced, or is local only. */
        val badges: StateFlow<Map<String, SyncBadge>> =
            combine(db.syncStateDao().observeAll(), coordinator.conflicts) { states, conflicts ->
                val synced = states.filter { it.baseSnapshotId != null }.associate { it.gameId to SyncBadge.SYNCED }
                synced + conflicts.keys.associate { it.gameId to SyncBadge.CONFLICT }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyMap())

        val ui: StateFlow<LibraryUi> =
            kotlinx.coroutines.flow
                .combine(library.observeLibrary(), folders.observeAll()) { rows, granted ->
                    when {
                        rows.isNotEmpty() -> LibraryUi.Games(rows)
                        granted.isEmpty() -> LibraryUi.NoFolders
                        else -> LibraryUi.Games(emptyList())
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryUi.Loading)

        val grid: StateFlow<Boolean> =
            settings.libraryGrid.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

        val scanStatus: StateFlow<ScanStatus> = scanner.status

        /** Problems from the last scan (unreadable or revoked folders), shown so a missing game is explainable. */
        val problems: StateFlow<List<FolderScanResult>> =
            scanner.status
                .map { s -> (s as? ScanStatus.Done)?.results.orEmpty().filter { it.error != null } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        fun rescan() {
            viewModelScope.launch { scanner.scanAll() }
        }

        fun toggleGrid() {
            viewModelScope.launch { settings.setLibraryGrid(!grid.value) }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
