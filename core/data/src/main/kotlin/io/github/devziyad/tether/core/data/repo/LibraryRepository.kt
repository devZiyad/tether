// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data.repo

import androidx.room.withTransaction
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.dao.LibraryRow
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameIdentityEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.registry.LockEffect
import io.github.devziyad.tether.core.registry.scan.DetectedGame
import io.github.devziyad.tether.core.registry.scan.LocationStats
import io.github.devziyad.tether.core.registry.scan.MatchKind
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest

/** One scanner result plus the stats of its files. */
public data class ScannedGame(
    val detected: DetectedGame,
    val stats: LocationStats,
)

/** A game the user defined by hand: a folder (or sub-folder), file patterns and a format label. */
public data class ManualGame(
    val name: String,
    val rootPath: String,
    val patterns: List<String>,
    val format: String,
    val runner: String,
    val stats: LocationStats,
)

/** What [LibraryRepository.applyScan] changed. */
public data class ApplyResult(
    val locationsAdded: Int,
    val locationsUpdated: Int,
    val locationsRemoved: Int,
    val gamesRemoved: Int,
)

/** Games, identities and save locations. Scan results are merged in one transaction. */
public class LibraryRepository(
    private val db: TetherDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val games = db.gameDao()
    private val locations = db.locationDao()

    public fun observeLibrary(): Flow<List<LibraryRow>> = games.observeLibrary()

    public fun observeGame(gameId: String): Flow<GameEntity?> = games.observeGame(gameId)

    public fun observeIdentities(gameId: String): Flow<List<GameIdentityEntity>> = games.observeIdentities(gameId)

    public fun observeLocations(gameId: String): Flow<List<SaveLocationEntity>> = locations.observeLocations(gameId)

    public suspend fun getLocation(id: Long): SaveLocationEntity? = locations.getLocation(id)

    public suspend fun manualLocationsIn(folderId: Long): List<SaveLocationEntity> =
        locations.locationsInFolder(folderId).filter { it.origin == LocationOrigin.MANUAL }

    public suspend fun updateStats(
        locationId: Long,
        stats: LocationStats,
    ) {
        locations.updateStats(locationId, stats.totalBytes, stats.fileCount, stats.newestMtime, clock())
    }

    /**
     * Merges a scan of [folderId] into the library:
     * - registry matches become/stay `REGISTRY` games; unmatched content becomes stable `LOCAL` games;
     * - a location that was unmatched earlier and now matches a registry profile is moved to that game together
     *   with its snapshots;
     * - locations that no longer exist on disk are removed (their snapshots stay); manual locations are kept;
     * - games left with neither a location nor a snapshot are deleted.
     */
    public suspend fun applyScan(
        folderId: Long,
        scanned: List<ScannedGame>,
    ): ApplyResult =
        db.withTransaction {
            val now = clock()
            val existing = locations.locationsInFolder(folderId).associateBy { it.locationKey }
            var added = 0
            var updated = 0
            for (s in scanned) {
                val gameId = ensureGame(folderId, s.detected, now)
                val old = existing[s.detected.stableKey]
                if (old == null) {
                    locations.insertLocation(newLocation(folderId, gameId, s, now))
                    added++
                } else {
                    if (old.gameId != gameId) {
                        locations.reassignLocation(old.id, gameId)
                        locations.reassignSnapshots(old.id, gameId)
                    }
                    locations.updateLocation(newLocation(folderId, gameId, s, now).copy(id = old.id))
                    updated++
                }
            }
            val seen = scanned.map { it.detected.stableKey }.toSet()
            val stale = existing.values.filter { it.locationKey !in seen && it.origin != LocationOrigin.MANUAL }
            stale.forEach { locations.deleteLocation(it.id) }
            val gamesRemoved = games.deleteEmptyGames()
            db.folderDao().setLastScan(folderId, now)
            ApplyResult(added, updated, stale.size, gamesRemoved)
        }

    private suspend fun ensureGame(
        folderId: Long,
        d: DetectedGame,
        now: Long,
    ): String {
        val profile = d.profile
        val gameId = profile?.gameId ?: localGameId(folderId, d.stableKey)
        val entity =
            GameEntity(gameId, d.name, if (profile != null) GameOrigin.REGISTRY else GameOrigin.LOCAL, now)
        val existing = games.getGame(gameId)
        when {
            existing == null -> games.insertGame(entity)
            profile != null && existing.name != d.name -> games.updateGame(existing.copy(name = d.name))
        }
        val all: List<Identity> = (d.identities + profile?.identityList().orEmpty()).distinct()
        games.insertIdentities(all.map { GameIdentityEntity(gameId = gameId, type = it.type, value = it.value) })
        return gameId
    }

    private fun newLocation(
        folderId: Long,
        gameId: String,
        s: ScannedGame,
        now: Long,
    ) = SaveLocationEntity(
        gameId = gameId,
        folderId = folderId,
        locationKey = s.detected.stableKey,
        rootPath = s.detected.location.rootPath,
        runner = s.detected.location.runner,
        core = s.detected.location.core,
        format = s.detected.location.format,
        patterns = s.detected.location.patterns,
        origin =
            if (s.detected.matchedBy ==
                MatchKind.UNMATCHED
            ) {
                LocationOrigin.AUTO_DETECTED
            } else {
                LocationOrigin.REGISTRY_MATCH
            },
        totalBytes = s.stats.totalBytes,
        fileCount = s.stats.fileCount,
        newestMtime = s.stats.newestMtime,
        lastScanAt = now,
        lockPath = s.detected.lock?.path,
        lockBlocks = s.detected.lock?.effect == LockEffect.BLOCK,
        lockMeaning = s.detected.lock?.meaning,
    )

    /** Adds a user-defined game with one manual location. Returns the new game id. */
    public suspend fun addManualGame(
        folderId: Long,
        game: ManualGame,
        newKey: String,
    ): String =
        db.withTransaction {
            val now = clock()
            val gameId = "local:$newKey"
            games.insertGame(GameEntity(gameId, game.name, GameOrigin.LOCAL, now))
            locations.insertLocation(
                SaveLocationEntity(
                    gameId = gameId,
                    folderId = folderId,
                    locationKey = "manual:$newKey",
                    rootPath = game.rootPath,
                    runner = game.runner,
                    core = null,
                    format = game.format,
                    patterns = game.patterns,
                    origin = LocationOrigin.MANUAL,
                    totalBytes = game.stats.totalBytes,
                    fileCount = game.stats.fileCount,
                    newestMtime = game.stats.newestMtime,
                    lastScanAt = now,
                ),
            )
            gameId
        }

    internal companion object {
        /** Stable id for an unmatched game: the same folder + scanner key always maps to the same id. */
        fun localGameId(
            folderId: Long,
            stableKey: String,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("$folderId|$stableKey".toByteArray())
            return "local:" + digest.take(LOCAL_ID_BYTES).joinToString("") { "%02x".format(it) }
        }

        private const val LOCAL_ID_BYTES = 12
    }
}
