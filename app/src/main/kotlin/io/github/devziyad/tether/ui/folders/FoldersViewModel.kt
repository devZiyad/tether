// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.folders

import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.registry.RegistryCatalog
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.storage.FolderAssessment
import io.github.devziyad.tether.core.storage.FolderLevel
import io.github.devziyad.tether.core.storage.FolderPolicy
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FolderItem(
    val id: Long,
    val name: String,
    val binding: FolderBinding,
    /** What the folder is for, in words (a runner's name comes from its registry profile). */
    val label: String,
    val path: String,
    val accessible: Boolean,
    val assessment: FolderAssessment,
)

/** One thing a folder can be: a runner from the registry, ROMs, or other. */
data class FolderChoice(
    val binding: FolderBinding,
    val label: String,
    val description: String,
    /** Where the picker should open, if the runner profile suggests a folder. */
    val suggestedFolder: String?,
)

@HiltViewModel
class FoldersViewModel
    @Inject
    constructor(
        private val folders: FolderRepository,
        private val safFolders: SafFolders,
        private val scanner: ScanOrchestrator,
        private val registry: RegistryManager,
    ) : ViewModel() {
        private val sdk = Build.VERSION.SDK_INT

        init {
            viewModelScope.launch { registry.current() }
        }

        private val catalog: StateFlow<RegistryCatalog> =
            registry.state
                .map { it?.catalog ?: RegistryCatalog.EMPTY }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), RegistryCatalog.EMPTY)

        val items: StateFlow<List<FolderItem>> =
            combine(folders.observeAll(), catalog) { list, cat ->
                list.map { f ->
                    val uri = Uri.parse(f.treeUri)
                    val doc = safFolders.describe(uri)
                    FolderItem(
                        id = f.id,
                        name = f.displayName,
                        binding = f.binding,
                        label = labelOf(f.binding, cat),
                        path = doc?.let { "${it.volume}:/${it.path}" } ?: f.treeUri,
                        accessible = safFolders.hasAccess(uri),
                        assessment =
                            doc?.let {
                                FolderPolicy.assess(
                                    sdk,
                                    it,
                                )
                            } ?: FolderAssessment(FolderLevel.OK, null),
                    )
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        /** Everything a folder can be, built from the registry's runner profiles. */
        val choices: StateFlow<List<FolderChoice>> =
            catalog
                .map { cat ->
                    cat.runners.map { r ->
                        FolderChoice(
                            FolderBinding.Runner(r.runnerId),
                            "${r.profile.name} saves",
                            "The folder where ${r.profile.name} keeps its saves." +
                                if (r.needsRoms) " It also needs a ROM folder to recognise games." else "",
                            r.profile.suggestedFolder,
                        )
                    } +
                        FolderChoice(
                            FolderBinding.Roms,
                            "ROMs",
                            "Only read, to recognise the games whose saves you track.",
                            null,
                        ) +
                        FolderChoice(
                            FolderBinding.Other,
                            "Other",
                            "Matched against registry path hints, or used for games you add.",
                            null,
                        )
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

        private fun labelOf(
            binding: FolderBinding,
            catalog: RegistryCatalog,
        ): String =
            when (binding) {
                is FolderBinding.Runner ->
                    catalog
                        .runner(binding.runnerId)
                        ?.profile
                        ?.name
                        ?.let { "$it saves" }
                        ?: "Runner '${binding.runnerId}' (not in the registry)"
                FolderBinding.Roms -> "ROMs"
                FolderBinding.Other -> "Other"
            }

        fun add(
            uri: Uri,
            binding: FolderBinding,
        ) {
            viewModelScope.launch {
                val doc = safFolders.describe(uri)
                val assessment = doc?.let { FolderPolicy.assess(sdk, it) }
                when {
                    assessment?.level == FolderLevel.BLOCKED -> _messages.tryEmit(assessment.message.orEmpty())
                    safFolders.atPermissionLimit() ->
                        _messages.tryEmit("Android's limit for granted folders is reached. Remove a folder first.")
                    else -> persistAndAdd(uri, binding)
                }
            }
        }

        private suspend fun persistAndAdd(
            uri: Uri,
            binding: FolderBinding,
        ) {
            try {
                safFolders.persist(uri)
            } catch (e: SecurityException) {
                _messages.tryEmit("Android would not keep access to this folder (${e.message}).")
                return
            }
            folders.add(uri.toString(), safFolders.displayName(uri), binding)
            scanner.scanAll()
        }

        /**
         * Renames a folder in Tether's list and/or changes what it is for. No file is read or written; a change of role
         * is followed by a rescan so games are matched under the new role.
         */
        fun edit(
            item: FolderItem,
            name: String,
            binding: FolderBinding,
        ) {
            viewModelScope.launch {
                if (name.isNotBlank() && name.trim() != item.name) folders.rename(item.id, name)
                if (binding != item.binding) {
                    folders.rebind(item.id, binding)
                    scanner.scanAll()
                }
            }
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
