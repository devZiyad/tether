// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.folders

import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.model.FolderRole
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.storage.FolderAssessment
import io.github.devziyad.tether.core.storage.FolderLevel
import io.github.devziyad.tether.core.storage.FolderPolicy
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FolderItem(
    val id: Long,
    val name: String,
    val role: FolderRole,
    val path: String,
    val accessible: Boolean,
    val assessment: FolderAssessment,
)

@HiltViewModel
class FoldersViewModel
    @Inject
    constructor(
        private val folders: FolderRepository,
        private val safFolders: SafFolders,
        private val scanner: ScanOrchestrator,
    ) : ViewModel() {
        private val sdk = Build.VERSION.SDK_INT

        val items: StateFlow<List<FolderItem>> =
            folders
                .observeAll()
                .map { list ->
                    list.map { f ->
                        val uri = Uri.parse(f.treeUri)
                        val doc = safFolders.describe(uri)
                        FolderItem(
                            id = f.id,
                            name = f.displayName,
                            role = f.role,
                            path = doc?.let { "${it.volume}:/${it.path}" } ?: f.treeUri,
                            accessible = safFolders.hasAccess(uri),
                            assessment =
                                doc?.let { FolderPolicy.assess(sdk, it) } ?: FolderAssessment(FolderLevel.OK, null),
                        )
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val messages: SharedFlow<String> = _messages

        /** Platform-specific hint shown on the screen (scoped storage differs between Android 10 and 11+). */
        val platformNote: String =
            if (sdk >= FolderPolicy.API_ANDROID_11) {
                "On Android 11 and newer you cannot grant a whole storage volume, the Download folder, or " +
                    "Android/data and Android/obb. Use a folder in Android/media or a shared folder."
            } else {
                "Android 10 lets you grant any folder, including Android/data. Prefer a specific folder over " +
                    "the whole storage."
            }

        fun add(
            uri: Uri,
            role: FolderRole,
        ) {
            viewModelScope.launch {
                val doc = safFolders.describe(uri)
                val assessment = doc?.let { FolderPolicy.assess(sdk, it) }
                when {
                    assessment?.level == FolderLevel.BLOCKED -> _messages.tryEmit(assessment.message.orEmpty())
                    safFolders.atPermissionLimit() ->
                        _messages.tryEmit("Android's limit for granted folders is reached. Remove a folder first.")
                    else -> persistAndAdd(uri, role)
                }
            }
        }

        private suspend fun persistAndAdd(
            uri: Uri,
            role: FolderRole,
        ) {
            try {
                safFolders.persist(uri)
            } catch (e: SecurityException) {
                _messages.tryEmit("Android would not keep access to this folder (${e.message}).")
                return
            }
            folders.add(uri.toString(), safFolders.displayName(uri), role)
            scanner.scanAll()
        }

        fun remove(item: FolderItem) {
            viewModelScope.launch {
                val folder = folders.get(item.id) ?: return@launch
                folders.remove(item.id)
                safFolders.release(Uri.parse(folder.treeUri))
                scanner.scanAll()
            }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
