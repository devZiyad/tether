// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.addgame

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGame
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.registry.scan.UNKNOWN_FORMAT
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/** Result of trying to add a game: a new game id, or a message for the form. */
sealed interface AddOutcome {
    data class Added(
        val gameId: String,
    ) : AddOutcome

    data class Invalid(
        val message: String,
    ) : AddOutcome
}

@HiltViewModel
class AddGameViewModel
    @Inject
    constructor(
        folders: FolderRepository,
        private val library: LibraryRepository,
        private val access: FolderAccess,
        private val scanner: ScanOrchestrator,
    ) : ViewModel() {
        val folders: StateFlow<List<GrantedFolderEntity>> =
            folders.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        private val _outcome = MutableStateFlow<AddOutcome?>(null)
        val outcome: StateFlow<AddOutcome?> = _outcome.asStateFlow()

        /** A manual game is a location the user defines: a folder, a sub-path and file patterns. */
        @Suppress("TooGenericExceptionCaught") // any provider failure means "could not read the folder"
        fun add(
            name: String,
            folder: GrantedFolderEntity?,
            rootPath: String,
            patternText: String,
        ) {
            viewModelScope.launch {
                _outcome.value =
                    when {
                        name.isBlank() -> AddOutcome.Invalid("Enter a name.")
                        folder == null -> AddOutcome.Invalid("Choose a folder first.")
                        else -> {
                            val patterns = patternText.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                            try {
                                create(
                                    name.trim(),
                                    folder,
                                    rootPath.trim().trim('/'),
                                    patterns.ifEmpty { listOf("**") },
                                )
                            } catch (e: Exception) {
                                AddOutcome.Invalid("Could not read the folder: ${e.message ?: e.javaClass.simpleName}")
                            }
                        }
                    }
            }
        }

        private suspend fun create(
            name: String,
            folder: GrantedFolderEntity,
            rootPath: String,
            patterns: List<String>,
        ): AddOutcome {
            val files = withContext(Dispatchers.IO) { access.list(folder) }
            val stats = LocationStats.of(files, rootPath, patterns)
            return if (stats.fileCount == 0) {
                AddOutcome.Invalid("No files match in that folder. Check the sub-folder and the patterns.")
            } else {
                val game = ManualGame(name, rootPath, patterns, UNKNOWN_FORMAT, MANUAL_RUNNER, stats)
                val id = library.addManualGame(folder.id, game, UUID.randomUUID().toString())
                scanner.scanAll()
                AddOutcome.Added(id)
            }
        }

        fun clearOutcome() {
            _outcome.value = null
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val MANUAL_RUNNER = "manual"
        }
    }
