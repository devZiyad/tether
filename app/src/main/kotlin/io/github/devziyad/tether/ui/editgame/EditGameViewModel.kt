// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.editgame

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.GameAdmin
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.ManualGameEdit
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What the edit form starts with: the game's current values. */
data class EditStart(
    val name: String,
    val folderId: Long,
    val rootPath: String,
    val patterns: String,
)

/** The form's state after Save or Check: a message, or done. */
sealed interface EditOutcome {
    data object Saved : EditOutcome

    data class Message(
        val text: String,
        val error: Boolean,
    ) : EditOutcome
}

/**
 * Editing a hand-added game: its name, where it keeps its saves and which files count. A change of place or patterns
 * is checked against the real files first, and forgets the sync base and switches Steam Cloud off (see
 * [GameAdmin.editManual]); the Steam link itself is edited on the game page, where its preview lives.
 */
@Suppress("LongParameterList") // plain wiring of injected services; each one is used
@HiltViewModel
class EditGameViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val folderRepo: FolderRepository,
        library: LibraryRepository,
        private val admin: GameAdmin,
        private val access: FolderAccess,
        private val scanner: ScanOrchestrator,
        private val coordinator: Syncer,
    ) : ViewModel() {
        private val gameId: String = checkNotNull(savedState["gameId"])

        val folders: StateFlow<List<GrantedFolderEntity>> =
            folderRepo
                .observeAll()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        private val _start = MutableStateFlow<EditStart?>(null)
        val start: StateFlow<EditStart?> = _start.asStateFlow()

        private val _outcome = MutableStateFlow<EditOutcome?>(null)
        val outcome: StateFlow<EditOutcome?> = _outcome.asStateFlow()

        init {
            viewModelScope.launch {
                val game = library.observeGame(gameId).first()
                val location = library.observeLocations(gameId).first().singleOrNull()
                if (game != null && location != null) {
                    _start.value =
                        EditStart(game.name, location.folderId, location.rootPath, location.patterns.joinToString(", "))
                } else {
                    _outcome.value = EditOutcome.Message("This game cannot be edited.", error = true)
                }
            }
        }

        /** Counts the files the new place and patterns match, without saving anything. */
        fun check(form: EditForm) {
            viewModelScope.launch { _outcome.value = measure(form).let { it.second ?: matchText(it.first) } }
        }

        fun save(form: EditForm) {
            viewModelScope.launch {
                val (stats, problem) = measure(form)
                val refusal =
                    if (stats == null) {
                        problem
                    } else {
                        val edit = ManualGameEdit(form.name, form.folderId, form.rootPath, form.patternList(), stats)
                        admin.editManual(gameId, edit)?.let { EditOutcome.Message(it.reason, error = true) }
                    }
                if (refusal == null) {
                    coordinator.forgetPending(gameId)
                    scanner.scanAll()
                    _outcome.value = EditOutcome.Saved
                } else {
                    _outcome.value = refusal
                }
            }
        }

        fun clearOutcome() {
            _outcome.value = null
        }

        @Suppress("TooGenericExceptionCaught") // any provider failure means "could not read the folder"
        private suspend fun measure(form: EditForm): Pair<LocationStats?, EditOutcome.Message?> {
            val folder = folderRepo.get(form.folderId)
            return if (folder == null) {
                null to EditOutcome.Message("Choose a folder first.", error = true)
            } else {
                try {
                    val files = withContext(Dispatchers.IO) { access.list(folder) }
                    LocationStats.of(files, form.rootPath, form.patternList()) to null
                } catch (e: Exception) {
                    null to
                        EditOutcome.Message(
                            "Could not read the folder: ${e.message ?: e.javaClass.simpleName}",
                            error = true,
                        )
                }
            }
        }

        private fun matchText(stats: LocationStats?): EditOutcome =
            if (stats == null || stats.fileCount == 0) {
                EditOutcome.Message("No files match there. Check the sub-folder and the patterns.", error = true)
            } else {
                EditOutcome.Message("${stats.fileCount} file(s) match.", error = false)
            }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

/** The form's values as typed. */
data class EditForm(
    val name: String,
    val folderId: Long,
    val subFolder: String,
    val patternText: String,
) {
    val rootPath: String get() = subFolder.trim().trim('/')

    fun patternList(): List<String> = patternText.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
}
