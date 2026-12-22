// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.scan

import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.data.repo.LibraryRepository
import io.github.devziyad.tether.core.data.repo.RomHashRepository
import io.github.devziyad.tether.core.data.repo.ScannedGame
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.RegistryCatalog
import io.github.devziyad.tether.core.registry.scan.DetectedGame
import io.github.devziyad.tether.core.registry.scan.HintMatcher
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.registry.scan.RomFile
import io.github.devziyad.tether.core.registry.scan.RomHash
import io.github.devziyad.tether.core.registry.scan.RomIndex
import io.github.devziyad.tether.core.registry.scan.RunnerMatcher
import io.github.devziyad.tether.data.RegistryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Outcome of scanning one folder. [error] is set if the folder could not be read (nothing was changed). */
data class FolderScanResult(
    val folderName: String,
    val games: Int,
    val matched: Int,
    val error: String?,
    val notes: List<String> = emptyList(),
)

sealed interface ScanStatus {
    data object Idle : ScanStatus

    data class Running(
        val message: String,
    ) : ScanStatus

    data class Done(
        val results: List<FolderScanResult>,
    ) : ScanStatus
}

/**
 * Reads granted folders, runs the matchers against the registry and merges the result into the library.
 *
 * An unreadable folder (permission revoked, volume missing) is reported and **left untouched**: its locations
 * are never removed just because they could not be listed. The same goes for a folder in which a restore is running or
 * was interrupted ([restoringIn]): its files may have other names for a moment.
 */
@Suppress("LongParameterList") // plain wiring of app services; each one is used
class ScanOrchestrator(
    private val folders: FolderRepository,
    private val library: LibraryRepository,
    private val romHashes: RomHashRepository,
    private val access: FolderAccess,
    private val registry: RegistryManager,
    private val restoringIn: () -> Set<Long> = { emptySet() },
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow<ScanStatus>(ScanStatus.Idle)
    val status: StateFlow<ScanStatus> = _status.asStateFlow()

    /** Scans every granted folder. Concurrent calls wait for the running scan instead of starting another. */
    suspend fun scanAll(): List<FolderScanResult> =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val catalog = registry.current().catalog
                val all = folders.getAll()
                val roms = RomSources(all.filter { it.binding == FolderBinding.Roms })
                val results = all.filter { it.binding != FolderBinding.Roms }.map { scanFolder(it, catalog, roms) }
                _status.value = ScanStatus.Done(results)
                results
            }
        }

    @Suppress("TooGenericExceptionCaught") // provider failures come in many types; all mean "could not read"
    private suspend fun scanFolder(
        folder: GrantedFolderEntity,
        catalog: RegistryCatalog,
        roms: RomSources,
    ): FolderScanResult {
        _status.value = ScanStatus.Running("Scanning ${folder.displayName}…")
        if (!access.isAccessible(folder)) {
            return FolderScanResult(folder.displayName, 0, 0, "Access to this folder was revoked.")
        }
        return try {
            val files = listSettled(folder)
            val detected = detect(folder, files, catalog, roms)
            val scanned =
                detected.map {
                    ScannedGame(
                        it,
                        LocationStats.of(files, it.location.rootPath, it.location.patterns),
                    )
                }
            library.applyScan(folder.id, scanned)
            refreshManualLocations(folder, files)
            FolderScanResult(
                folderName = folder.displayName,
                games = detected.size,
                matched = detected.count { it.profile != null },
                error = null,
                notes = detected.flatMap { it.notes }.distinct(),
            )
        } catch (e: Exception) {
            FolderScanResult(
                folder.displayName,
                0,
                0,
                "Could not read this folder: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    /** The folder's files. Asks before and after: a restore that starts or ends in between makes them unreliable. */
    private fun listSettled(folder: GrantedFolderEntity): List<SaveFile> {
        val before = folder.id in restoringIn()
        val files = access.list(folder)
        check(!before && folder.id !in restoringIn()) { "a save in it is being restored, or needs a repair" }
        return files
    }

    private suspend fun detect(
        folder: GrantedFolderEntity,
        files: List<SaveFile>,
        catalog: RegistryCatalog,
        roms: RomSources,
    ): List<DetectedGame> =
        when (val binding = folder.binding) {
            is FolderBinding.Runner -> {
                // A runner that is not in the registry (any more) is an error, never "no games": the folder's
                // locations must not be removed just because its runner profile is unavailable.
                val runner =
                    catalog.runner(binding.runnerId)
                        ?: error(
                            "Runner '${binding.runnerId}' is not in the registry. " +
                                "Update the registry or change the folder.",
                        )
                RunnerMatcher.scan(runner, files, if (runner.needsRoms) roms.index() else RomIndex.EMPTY, catalog)
            }
            FolderBinding.Other -> HintMatcher.scan(access.volumePath(folder).orEmpty(), files, catalog)
            FolderBinding.Roms -> emptyList()
        }

    private suspend fun refreshManualLocations(
        folder: GrantedFolderEntity,
        files: List<SaveFile>,
    ) {
        library.manualLocationsIn(folder.id).forEach { loc ->
            library.updateStats(loc.id, LocationStats.of(files, loc.rootPath, loc.patterns))
        }
    }

    /** The ROM folders, listed and indexed once per scan and only if a RetroArch saves folder needs them. */
    private inner class RomSources(
        private val romFolders: List<GrantedFolderEntity>,
    ) {
        private var cached: RomIndex? = null

        fun index(): RomIndex =
            cached ?: run {
                val listed =
                    romFolders.filter { access.isAccessible(it) }.mapNotNull { f ->
                        listOrNull(f)?.let {
                            f to
                                it
                        }
                    }
                val byFolder = listed.associate { (f, _) -> f.id to f }
                val all =
                    listed.flatMap { (f, files) ->
                        files.map { RomFile("${f.id}/${it.path}", it.size, it.mtime) }
                    }
                RomIndex(all) { rom -> sha1(rom, byFolder) }.also { cached = it }
            }

        // An unreadable ROM folder only means fewer matches; saves are still found.
        @Suppress("TooGenericExceptionCaught", "SwallowedException")
        private fun listOrNull(folder: GrantedFolderEntity): List<SaveFile>? =
            try {
                access.list(folder)
            } catch (e: Exception) {
                null
            }

        /** Called from the matcher's synchronous callback, on the scan's IO thread. */
        private fun sha1(
            rom: RomFile,
            byFolder: Map<Long, GrantedFolderEntity>,
        ): String? {
            val folderId = rom.path.substringBefore('/').toLong()
            val relative = rom.path.substringAfter('/')
            val folder = byFolder[folderId]
            return if (folder == null || rom.size > MAX_ROM_BYTES) {
                null
            } else {
                runBlocking { romHashes.cached(folderId, relative, rom.size, rom.mtime) }
                    ?: access.openRead(folder, relative).use(RomHash::sha1).also {
                        runBlocking { romHashes.store(folderId, relative, rom.size, rom.mtime, it) }
                    }
            }
        }
    }

    companion object {
        /** ROMs above this size are not hashed (keeps a scan from reading multi-GB images). */
        const val MAX_ROM_BYTES: Long = 1L shl 30
    }
}
