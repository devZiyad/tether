// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.storage.CanonicalHash
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * The shared "server" behind several [InMemoryBackend]s (one per simulated device). Synthetic data only.
 * Besides plain storage it can simulate what eventually consistent stores do: files that are not visible yet
 * ([hideSet], [hideObject], [hideHead]) and files that exist but are not usable ([addJunkHead]).
 */
public class InMemoryRemote {
    private val lock = Any()
    private val heads = HashMap<GameKey, MutableMap<String, Head>>()
    private val junk = HashMap<GameKey, MutableList<String>>()
    private val sets = HashMap<Pair<GameKey, String>, String>()
    private val objects = HashMap<String, ByteArray>()
    private val devices = HashMap<String, DeviceRecord>()
    private val retired = HashSet<String>()
    private val hiddenSets = HashSet<Pair<GameKey, String>>()
    private val hiddenObjects = HashSet<String>()
    private val hiddenHeads = HashSet<Pair<GameKey, String>>()

    /** Number of writes of each kind, so tests can assert what an operation did (or did not) touch. */
    public val writes: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    public fun hideSet(
        game: GameKey,
        snapshotId: String,
    ) {
        synchronized(lock) { hiddenSets += game to snapshotId }
    }

    public fun revealSet(
        game: GameKey,
        snapshotId: String,
    ) {
        synchronized(lock) { hiddenSets -= game to snapshotId }
    }

    public fun hideObject(sha256: String) {
        synchronized(lock) { hiddenObjects += sha256 }
    }

    public fun hideHead(
        game: GameKey,
        deviceId: String,
    ) {
        synchronized(lock) { hiddenHeads += game to deviceId }
    }

    public fun addJunkHead(
        game: GameKey,
        fileName: String,
    ) {
        synchronized(lock) { junk.getOrPut(game) { ArrayList() } += fileName }
    }

    /** Removes the stored object entirely (a corrupt/partial download is simulated by [corruptObject]). */
    public fun corruptObject(sha256: String) {
        synchronized(lock) { objects[sha256] = "corrupt".toByteArray() }
    }

    public fun headsOf(game: GameKey): Map<String, Head> = synchronized(lock) { heads[game]?.toMap().orEmpty() }

    internal fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    internal fun headsMap(game: GameKey) = heads.getOrPut(game) { HashMap() }

    internal fun junkFor(game: GameKey) = junk[game].orEmpty()

    internal val setStore get() = sets
    internal val objectStore get() = objects
    private val sessionLogs = HashMap<SessionLogRef, String>()
    internal val sessionLogStore get() = sessionLogs
    internal val deviceStore get() = devices
    internal val retiredStore get() = retired
    internal val hiddenSetStore get() = hiddenSets
    internal val hiddenObjectStore get() = hiddenObjects
    internal val hiddenHeadStore get() = hiddenHeads
    internal val headStore get() = heads
}

/** A [Backend] over an [InMemoryRemote], bound to one device id. */
public class InMemoryBackend(
    private val remote: InMemoryRemote,
    override val deviceId: String,
) : Backend {
    override suspend fun listGames(): List<GameKey> =
        remote.locked {
            remote.headStore
                .filterValues { it.isNotEmpty() }
                .keys
                .toList()
        }

    override suspend fun listHeads(game: GameKey): HeadListing =
        remote.locked {
            val visible =
                remote
                    .headsMap(game)
                    .filterKeys { (game to it) !in remote.hiddenHeadStore }
                    .values
                    .toList()
            HeadListing(visible.sortedBy { it.device }, remote.junkFor(game))
        }

    override suspend fun putOwnHead(
        game: GameKey,
        head: Head,
    ) {
        require(head.device == deviceId) { "A device may only write its own head" }
        remote.locked {
            remote.headsMap(game)[deviceId] = head
            remote.writes += "head:${game.gameId}:$deviceId"
        }
    }

    override suspend fun hasObject(
        sha256: String,
        size: Long,
    ): Boolean =
        remote.locked {
            sha256 !in remote.hiddenObjectStore && remote.objectStore[sha256]?.size?.toLong() == size
        }

    override suspend fun putObject(
        sha256: String,
        size: Long,
        open: () -> InputStream,
    ) {
        val bytes = open().use { it.readBytes() }
        if (bytes.size.toLong() != size || CanonicalHash.sha256(bytes) != sha256) {
            throw IOException("Object content does not match its name or size")
        }
        remote.locked {
            remote.objectStore[sha256] = bytes
            remote.writes += "object:$sha256"
        }
    }

    override suspend fun getObject(sha256: String): InputStream =
        remote.locked {
            val bytes = remote.objectStore[sha256]
            if (bytes == null || sha256 in remote.hiddenObjectStore) throw FileNotFoundException("object not visible")
            ByteArrayInputStream(bytes)
        }

    override suspend fun putSet(
        game: GameKey,
        manifest: SnapshotManifest,
    ) {
        remote.locked {
            remote.setStore[game to manifest.snapshotId] = manifest.toJson()
            remote.writes += "set:${manifest.snapshotId}"
        }
    }

    override suspend fun getSet(
        game: GameKey,
        snapshotId: String,
    ): SnapshotManifest? =
        remote.locked {
            val key = game to snapshotId
            if (key in remote.hiddenSetStore) null else remote.setStore[key]?.let(SnapshotManifest::fromJson)
        }

    override suspend fun listDevices(): List<DeviceRecord> =
        remote.locked {
            remote.deviceStore.values.sortedBy { it.deviceId }
        }

    override suspend fun putOwnDevice(record: DeviceRecord) {
        require(record.deviceId == deviceId) { "A device may only write its own record" }
        remote.locked { remote.deviceStore[deviceId] = record }
    }

    override suspend fun listRetired(): Set<String> = remote.locked { remote.retiredStore.toSet() }

    override suspend fun retire(deviceId: String) {
        remote.locked { remote.retiredStore += deviceId }
    }

    override suspend fun listSessionLogs(): List<SessionLogRef> =
        remote.locked { remote.sessionLogStore.keys.sortedWith(compareBy({ it.month }, { it.deviceId })) }

    override suspend fun putOwnSessionLog(
        month: String,
        content: String,
    ) {
        require(PlaytimeLog.isMonth(month)) { "Not a month: $month" }
        remote.locked {
            remote.sessionLogStore[SessionLogRef(month, deviceId)] = content
            remote.writes += "sessions:$month:$deviceId"
        }
    }

    override suspend fun getSessionLog(
        month: String,
        deviceId: String,
    ): String? = remote.locked { remote.sessionLogStore[SessionLogRef(month, deviceId)] }
}

/**
 * Wraps a [Backend] and throws [IOException] on chosen calls, to prove that a failure at any step of a push or a
 * pull leaves every head unchanged. [failOn] receives the 1-based call number and the operation name.
 */
public class FaultyBackend(
    private val delegate: Backend,
    private val failOn: (callNumber: Int, operation: String) -> Boolean,
) : Backend by delegate {
    private var calls = 0

    /** The names of the operations seen so far, in order. */
    public val log: MutableList<String> = ArrayList()

    private fun step(operation: String) {
        calls++
        log += operation
        if (failOn(calls, operation)) throw IOException("injected failure at call $calls ($operation)")
    }

    override suspend fun listHeads(game: GameKey): HeadListing = delegate.listHeads(game).also { step("listHeads") }

    override suspend fun putOwnHead(
        game: GameKey,
        head: Head,
    ) {
        step("putOwnHead")
        delegate.putOwnHead(game, head)
    }

    override suspend fun hasObject(
        sha256: String,
        size: Long,
    ): Boolean = delegate.hasObject(sha256, size).also { step("hasObject") }

    override suspend fun putObject(
        sha256: String,
        size: Long,
        open: () -> InputStream,
    ) {
        step("putObject")
        delegate.putObject(sha256, size, open)
    }

    override suspend fun getObject(sha256: String): InputStream = delegate.getObject(sha256).also { step("getObject") }

    override suspend fun putSet(
        game: GameKey,
        manifest: SnapshotManifest,
    ) {
        step("putSet")
        delegate.putSet(game, manifest)
    }

    override suspend fun getSet(
        game: GameKey,
        snapshotId: String,
    ): SnapshotManifest? = delegate.getSet(game, snapshotId).also { step("getSet") }
}
