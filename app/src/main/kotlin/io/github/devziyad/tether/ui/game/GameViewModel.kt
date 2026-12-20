// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.game

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameIdentityEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.GameAdmin
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.SnapshotService
import io.github.devziyad.tether.core.data.repo.SnapshotsOnRemove
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.storage.FilteredSaveTree
import io.github.devziyad.tether.core.storage.RestoreException
import io.github.devziyad.tether.core.storage.SaveTree
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.scan.FolderAccess
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Live file listing of one location; [error] is set when the folder could not be read. */
data class LocationFiles(
    val files: List<SaveFile>,
    val error: String?,
)

@Suppress("LongParameterList") // plain wiring of injected services; each one is used
@HiltViewModel
class GameViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val library: LibraryRepository,
        private val folders: FolderRepository,
        private val snapshots: SnapshotService,
        private val access: FolderAccess,
        private val scanner: ScanOrchestrator,
        private val admin: GameAdmin,
        private val coordinator: Syncer,
    ) : ViewModel() {
        val gameId: String = checkNotNull(savedState["gameId"])

        val game: StateFlow<GameEntity?> = library.observeGame(gameId).stateIn(viewModelScope, whileSubscribed(), null)
        val identities: StateFlow<List<GameIdentityEntity>> =
            library.observeIdentities(gameId).stateIn(viewModelScope, whileSubscribed(), emptyList())
        val locations: StateFlow<List<SaveLocationEntity>> =
            library.observeLocations(gameId).stateIn(viewModelScope, whileSubscribed(), emptyList())
        val history: StateFlow<List<SnapshotEntity>> =
            snapshots.observe(gameId).stateIn(viewModelScope, whileSubscribed(), emptyList())

        /** True for a game added by hand: only that kind can be edited or removed (a rescan brings back the rest). */
        val manual: StateFlow<Boolean> =
            combine(game, locations) { g, l ->
                g?.origin == GameOrigin.LOCAL && l.isNotEmpty() && l.all { it.origin == LocationOrigin.MANUAL }
            }.stateIn(viewModelScope, whileSubscribed(), false)

        private val _left = Channel<Unit>(Channel.CONFLATED)

        /** Emits once when the game is no longer in the library (hidden or removed), so the screen can close. */
        val left: Flow<Unit> = _left.receiveAsFlow()

        private val _files = MutableStateFlow<Map<Long, LocationFiles>>(emptyMap())
        val files: StateFlow<Map<Long, LocationFiles>> = _files.asStateFlow()

        private val _busy = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val messages: SharedFlow<String> = _messages

        // After the properties above: `Dispatchers.Main.immediate` may run this at once, and it reads `locations`.
        init {
            // A sync (any trigger) or a conflict resolution may have written the save files, and the locations did not
            // change, so nothing else would tell this screen: read the files again whenever one has finished.
            viewModelScope.launch { coordinator.finished.collect { refreshFiles() } }
        }

        /** Reads the files of every location again (cheap enough to do on open and after each action). */
        fun refreshFiles() {
            viewModelScope.launch {
                _files.value = locations.value.associate { it.id to readFiles(it) }
            }
        }

        @Suppress("TooGenericExceptionCaught") // any provider failure means "could not read"
        private suspend fun readFiles(location: SaveLocationEntity): LocationFiles =
            withContext(Dispatchers.IO) {
                try {
                    val tree =
                        treeFor(location)
                            ?: return@withContext LocationFiles(emptyList(), "Folder is no longer granted.")
                    LocationFiles(tree.list().sortedBy { it.path }, null)
                } catch (e: Exception) {
                    LocationFiles(emptyList(), "Could not read: ${e.message ?: e.javaClass.simpleName}")
                }
            }

        private suspend fun treeFor(location: SaveLocationEntity): SaveTree? {
            val folder = folders.get(location.folderId)?.takeIf { access.isAccessible(it) }
            return folder?.let { FilteredSaveTree(access.tree(it, location.rootPath), location.patterns) }
        }

        fun snapshotNow(location: SaveLocationEntity) =
            launchBusy {
                val tree = treeFor(location) ?: return@launchBusy say("This folder is no longer accessible.")
                val m = snapshots.snapshotNow(gameId, location.id, location.format, location.runner, tree)
                say("Snapshot saved: ${m.files.size} files.")
            }

        /**
         * Restores [snapshot]. The runner's lock signal is looked at again right now (a fresh scan), because it may
         * have appeared since the screen was drawn: a `block` lock refuses, a `warn` lock needs [lockConfirmed].
         */
        fun restore(
            snapshot: SnapshotEntity,
            lockConfirmed: Boolean,
        ) = launchBusy {
            scanner.scanAll()
            val location = snapshot.locationId?.let { library.getLocation(it) }
            val tree = location?.let { treeFor(it) }
            when {
                location == null || tree == null -> say("The location of this snapshot is not available.")
                location.lockPath != null && location.lockBlocks ->
                    say("Not restored: the runner marks this game as in use (${location.lockPath}).")
                location.lockPath != null && !lockConfirmed ->
                    say(
                        "Not restored: the runner may be using this game (${location.lockPath}). " +
                            "Try again and confirm.",
                    )
                else -> doRestore(snapshot, location, tree)
            }
        }

        private suspend fun doRestore(
            snapshot: SnapshotEntity,
            location: SaveLocationEntity,
            tree: SaveTree,
        ) {
            try {
                snapshots.restore(snapshot.snapshotId, location.id, location.runner, tree)
                say("Restored. The previous state was saved as a snapshot too.")
            } catch (e: RestoreException) {
                say(describe(e))
            }
        }

        private fun describe(e: RestoreException): String =
            when (e) {
                is RestoreException.SnapshotNotFound -> "That snapshot no longer exists."
                is RestoreException.CorruptSnapshot -> "The snapshot's data is damaged; nothing was changed."
                is RestoreException.Failed ->
                    if (e.rolledBack) {
                        "Restore failed and the previous files were put back: ${e.message}"
                    } else {
                        "Restore failed. Your previous state is saved as snapshot ${e.preRestoreSnapshotId}."
                    }
            }

        fun setPinned(
            snapshot: SnapshotEntity,
            pinned: Boolean,
        ) {
            viewModelScope.launch { snapshots.setPinned(snapshot.snapshotId, pinned) }
        }

        /** Takes the game out of the library list. Nothing is deleted; "Hidden and removed games" brings it back. */
        fun hide() {
            viewModelScope.launch {
                admin.setHidden(gameId, true)
                coordinator.forgetPending(gameId)
                _left.trySend(Unit)
            }
        }

        /** Pauses or resumes syncing this game with the server and Steam. Files and snapshots stay as they are. */
        fun setSyncPaused(paused: Boolean) {
            viewModelScope.launch {
                admin.setSyncPaused(gameId, paused)
                if (paused) coordinator.forgetPending(gameId)
                say(if (paused) "Syncing paused for this game." else "Syncing resumed for this game.")
            }
        }

        /** Removes a hand-added game from Tether. No save file is deleted, here or on a remote. */
        fun remove(snapshots: SnapshotsOnRemove) {
            viewModelScope.launch {
                val refusal = admin.removeManual(gameId, snapshots)
                if (refusal == null) {
                    coordinator.forgetPending(gameId)
                    _left.trySend(Unit)
                } else {
                    say(refusal.reason)
                }
            }
        }

        private fun say(text: String) {
            _messages.tryEmit(text)
        }

        private fun launchBusy(block: suspend () -> Unit) {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch {
                try {
                    block()
                    scanner.scanAll()
                } finally {
                    _busy.value = false
                    refreshFiles()
                }
            }
        }

        private fun whileSubscribed() = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS)

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
