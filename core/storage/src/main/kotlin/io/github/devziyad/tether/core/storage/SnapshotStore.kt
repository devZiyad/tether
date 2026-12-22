// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import io.github.devziyad.tether.core.model.ManifestFile
import io.github.devziyad.tether.core.model.PendingRestore
import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.model.SnapshotReason
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Makes the names in [folder] survive a power cut: flushing a file writes its content, not always the name it was just
 * given. Not every system can open a folder for this; then the names are written a little later by themselves.
 */
internal fun flushFolder(folder: Path) {
    try {
        FileChannel.open(folder, StandardOpenOption.READ).use { it.force(true) }
    } catch (
        @Suppress("SwallowedException") e: IOException, // see above
    ) {
        return
    }
}

/**
 * Content-addressed local snapshot store (SPEC section 3):
 *
 * ```
 * <root>/objects/<sha256>          raw file blobs, deduplicated across snapshots
 * <root>/sets/<snapshotId>.json    immutable manifests
 * <root>/order                     snapshot ids in the order they were stored, one per line
 * <root>/restores/<id>.json        notes of restores that are running or were interrupted
 * <root>/tmp/                      in-flight writes
 * ```
 *
 * Writes are crash-safe: blobs and manifests are written to `tmp/`, flushed to the disk and atomically moved into
 * place, and a snapshot only exists once its manifest does. A crash can leave unreferenced blobs, which [gc] removes.
 * All mutating operations are serialised by one lock.
 *
 * "Newest" means stored last, never "with the latest [SnapshotManifest.createdAt]": a device's clock can be set back,
 * and the snapshot that undoes a restore must not become the oldest one because of that.
 *
 * Mutable per-snapshot state such as "pinned" is **not** stored here (manifests are immutable); callers pass
 * the protected snapshot IDs to [retain].
 */
@Suppress("TooManyFunctions") // one cohesive store; its operations share a lock and the temp/blob layout
public class SnapshotStore(
    private val root: Path,
    private val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val objects = root.resolve("objects")
    private val sets = root.resolve("sets")
    private val order = root.resolve("order")
    private val restores = root.resolve("restores")
    private val tmp = root.resolve("tmp")
    private val lock = ReentrantLock()

    init {
        Files.createDirectories(restores)
        Files.createDirectories(objects)
        Files.createDirectories(sets)
        Files.createDirectories(tmp)
    }

    /**
     * Snapshots every file of [tree]. Each file is read exactly once, and the manifest records what was actually
     * read, so the stored set is internally consistent even if the source changes while copying.
     */
    public fun create(
        tree: SaveTree,
        gameId: String,
        format: String,
        reason: SnapshotReason,
        runner: String? = null,
        parents: List<String> = emptyList(),
    ): SnapshotManifest =
        lock.withLock {
            val files = tree.list().sortedBy { it.path }.map { f -> storeBlob(tree, f.path, f.mtime) }
            val manifest =
                SnapshotManifest(
                    snapshotId = newId(),
                    gameId = gameId,
                    format = format,
                    device = deviceId,
                    createdAt = clock(),
                    runner = runner,
                    reason = reason,
                    setHash = CanonicalHash.setHash(files.associate { it.path to it.sha256 }),
                    files = files,
                    parents = parents,
                )
            writeManifest(manifest)
            manifest
        }

    public fun get(snapshotId: String): SnapshotManifest? {
        val file = sets.resolve("$snapshotId.json")
        return if (Files.exists(file)) readManifest(file) else null
    }

    /** All snapshots, last stored first. If [gameId] is given only that game's snapshots are returned. */
    public fun list(gameId: String? = null): List<SnapshotManifest> {
        val place = storedOrder().withIndex().associate { (index, id) -> id to index }
        return manifests()
            .filterNotNull()
            .filter { gameId == null || it.gameId == gameId }
            // Snapshots from before the order was kept have no place in it: they are the oldest, by their own time.
            .sortedWith(
                compareByDescending<SnapshotManifest> { place[it.snapshotId] ?: -1 }
                    .thenByDescending { it.createdAt }
                    .thenByDescending { it.snapshotId },
            )
    }

    /** Every stored manifest; null for one that cannot be read. */
    private fun manifests(): List<SnapshotManifest?> =
        Files.newDirectoryStream(sets, "*.json").use { dir -> dir.map(::readManifestOrNull) }

    private fun storedOrder(): List<String> =
        if (Files.exists(order)) {
            String(Files.readAllBytes(order), Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        } else {
            emptyList()
        }

    /** The order first: an id without a manifest does no harm, a manifest without a place would count as old. */
    private fun writeManifest(manifest: SnapshotManifest) {
        val line = "\n${manifest.snapshotId}".toByteArray()
        FileChannel.open(order, StandardOpenOption.CREATE, StandardOpenOption.APPEND).use { channel ->
            val buffer = ByteBuffer.wrap(line)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        flushFolder(objects) // a manifest must never outlive the content it names
        writeAtomically(sets.resolve("${manifest.snapshotId}.json"), manifest.toJson().toByteArray())
    }

    // Files.readString is Java 11 and missing on Android 10 (API 29); read bytes and decode instead.
    private fun readManifest(file: Path): SnapshotManifest =
        SnapshotManifest.fromJson(String(Files.readAllBytes(file), Charsets.UTF_8))

    /** An unreadable or corrupt manifest is skipped, but real errors (e.g. missing APIs) are not hidden. */
    private fun readManifestOrNull(file: Path): SnapshotManifest? =
        try {
            readManifest(file)
        } catch (ignored: IOException) {
            null
        } catch (ignored: SerializationException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
        }

    /** Opens the stored blob with the given SHA-256. Throws [IOException] if it is missing. */
    public fun openBlob(sha256: String): InputStream = Files.newInputStream(blobPath(sha256))

    /**
     * Re-hashes every blob of [manifest]. Returns the paths of files whose blob is missing or corrupt
     * (empty list = the snapshot can be restored faithfully).
     */
    public fun verify(manifest: SnapshotManifest): List<String> =
        manifest.files
            .filter { f ->
                val p = blobPath(f.sha256)
                !Files.isRegularFile(p) ||
                    Files.size(p) != f.size ||
                    runCatching { Files.newInputStream(p).use(CanonicalHash::sha256) }.getOrNull() != f.sha256
            }.map { it.path }

    public fun hasBlob(sha256: String): Boolean = Files.isRegularFile(blobPath(sha256))

    /**
     * Stores a blob that came from elsewhere (a sync pull). The content is hashed while it is copied and only moved
     * into place if it has the expected [sha256] and [size]; otherwise [CorruptObjectException] is thrown and nothing
     * is stored.
     */
    public fun importBlob(
        sha256: String,
        size: Long,
        input: InputStream,
    ): Unit =
        lock.withLock {
            val target = blobPath(sha256)
            val temp = Files.createTempFile(tmp, "blob", ".part")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                input.use { src ->
                    Files.newOutputStream(temp).use { out ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var n = src.read(buffer)
                        while (n >= 0) {
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            count += n
                            n = src.read(buffer)
                        }
                    }
                }
                if (count != size || digest.digest().toHex() != sha256) {
                    throw CorruptObjectException("Downloaded object does not match its hash or size")
                }
                moveIntoPlace(temp, target)
            } finally {
                Files.deleteIfExists(temp)
            }
        }

    /**
     * Adds a manifest that came from elsewhere, keeping its snapshot id. All of its blobs must already be stored and
     * valid ([verify]); otherwise [CorruptObjectException] is thrown and nothing is added. Idempotent.
     */
    public fun importManifest(manifest: SnapshotManifest): Unit =
        lock.withLock {
            val bad = verify(manifest)
            if (bad.isNotEmpty()) throw CorruptObjectException("Missing or corrupt objects for: ${bad.joinToString()}")
            if (!Files.exists(sets.resolve("${manifest.snapshotId}.json"))) writeManifest(manifest)
        }

    /**
     * Restores that began and did not end. While no restore is running these are the interrupted ones: see
     * [RestoreEngine.recover].
     */
    public fun pendingRestores(): List<PendingRestore> =
        Files.newDirectoryStream(restores, "*.json").use { dir ->
            dir.map { PendingRestore.fromJson(String(Files.readAllBytes(it), Charsets.UTF_8)) }
        }

    internal fun putPending(note: PendingRestore): Unit =
        writeAtomically(restores.resolve("${note.previousId}.json"), note.toJson().toByteArray())

    internal fun removePending(note: PendingRestore) {
        Files.deleteIfExists(restores.resolve("${note.previousId}.json"))
    }

    /**
     * Deletes one snapshot's manifest (blobs are only removed by [gc]). Returns true if it was deleted. A snapshot that
     * an unfinished restore needs stays.
     */
    public fun delete(snapshotId: String): Boolean =
        lock.withLock {
            val needed = pendingRestores().any { snapshotId == it.previousId || snapshotId == it.targetId }
            !needed && Files.deleteIfExists(sets.resolve("$snapshotId.json"))
        }

    /**
     * Applies the retention policy to [gameId]: keeps the newest [keepLast] snapshots plus every snapshot in
     * [protectedIds] (user-pinned snapshots and the snapshot used as a sync base), deletes the rest and then
     * runs [gc]. Returns the deleted snapshot IDs.
     */
    public fun retain(
        gameId: String,
        keepLast: Int,
        protectedIds: Set<String>,
    ): List<String> =
        lock.withLock {
            require(keepLast >= 0) { "keepLast must be >= 0" }
            val doomed =
                list(gameId)
                    .drop(keepLast)
                    .filter { it.snapshotId !in protectedIds }
                    .map { it.snapshotId }
                    .filter(::delete)
            if (doomed.isNotEmpty()) {
                val left = storedOrder().filter { Files.exists(sets.resolve("$it.json")) }
                writeAtomically(order, left.joinToString("\n").toByteArray())
            }
            gc()
            doomed
        }

    /**
     * Removes blobs and temp files that no manifest references. Returns the number of blobs removed. While any
     * manifest cannot be read, nobody knows which blobs it needs, so none is removed.
     */
    public fun gc(): Int =
        lock.withLock {
            val known = manifests()
            if (null in known) return 0
            val live = known.filterNotNull().flatMap { m -> m.files.map(ManifestFile::sha256) }.toSet()
            var removed = 0
            Files.newDirectoryStream(objects).use { dir ->
                for (p in dir) {
                    if (p.fileName.toString() !in live) {
                        Files.deleteIfExists(p)
                        removed++
                    }
                }
            }
            Files.newDirectoryStream(tmp).use { dir -> dir.forEach { Files.deleteIfExists(it) } }
            removed
        }

    private fun storeBlob(
        tree: SaveTree,
        path: String,
        mtime: Long,
    ): ManifestFile {
        val temp = Files.createTempFile(tmp, "blob", ".part")
        try {
            val (sha, size) = copyHashing(tree, path, temp)
            moveIntoPlace(temp, blobPath(sha)) // also over an existing one: that copy may be damaged
            return ManifestFile(path, sha, size, mtime)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** Copies [path] from [tree] into [temp], returning the SHA-256 and byte count of what was read. */
    private fun copyHashing(
        tree: SaveTree,
        path: String,
        temp: Path,
    ): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        tree.openRead(path).use { input ->
            Files.newOutputStream(temp).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)
                var n = input.read(buffer)
                while (n >= 0) {
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                    size += n
                    n = input.read(buffer)
                }
            }
        }
        return digest.digest().toHex() to size
    }

    private fun blobPath(sha256: String): Path {
        require(sha256.length == SHA256_HEX_LENGTH && sha256.all { it in "0123456789abcdef" }) { "Bad blob id" }
        return objects.resolve(sha256)
    }

    private fun writeAtomically(
        target: Path,
        bytes: ByteArray,
    ) {
        val temp = Files.createTempFile(tmp, "set", ".part")
        try {
            Files.write(temp, bytes)
            moveIntoPlace(temp, target)
            flushFolder(target.parent)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** Flushed first, so that a power cut cannot leave an empty file under the final name. */
    private fun moveIntoPlace(
        temp: Path,
        target: Path,
    ) {
        FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val SHA256_HEX_LENGTH = 64
    }
}
