// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import java.io.IOException

/**
 * An in-memory Steam Cloud for tests. All data is synthetic. It behaves like Steam where it matters to the engine:
 * the change number moves with every applied batch, a batch is atomic (a failure changes nothing), and another
 * machine can change the cloud at any moment ([otherMachineWrites]).
 */
class FakeSteamCloud : SteamCloudPort {
    private class Stored(
        var bytes: ByteArray,
        var platforms: Int,
        var timestamp: Long,
    )

    private val files = LinkedHashMap<Pair<String, String>, Stored>()
    private var changeNumber = 1L
    private var clock = 1_000L

    var incomplete = false

    /** Downloads return damaged bytes (their SHA-1 no longer matches the listing). */
    var corruptDownloads = false
    var pendingOperations = false
    var failApply: IOException? = null
    var failList: IOException? = null

    /** Runs after the n-th call of [list] (1-based) has returned, to model another machine writing meanwhile. */
    var afterList: Pair<Int, () -> Unit>? = null

    var listCalls = 0
        private set
    var downloads = 0
        private set
    var appliedBatches = ArrayList<CloudBatch>()
        private set

    /** What another machine (the PC client) does: set a file and move the change number. */
    fun otherMachineWrites(
        root: String,
        path: String,
        text: String,
        platforms: Int = ALL,
    ) {
        files[root to path] = Stored(text.toByteArray(), platforms, clock++)
        changeNumber++
    }

    fun otherMachineDeletes(
        root: String,
        path: String,
    ) {
        files.remove(root to path)
        changeNumber++
    }

    fun text(
        root: String,
        path: String,
    ): String? = files[root to path]?.bytes?.let { String(it) }

    fun platformsOf(
        root: String,
        path: String,
    ): Int? = files[root to path]?.platforms

    fun change() = changeNumber

    override suspend fun list(appId: Long): CloudListing {
        listCalls++
        failList?.let { throw it }
        val listing =
            CloudListing(
                changeNumber,
                files.map { (key, f) ->
                    CloudFile(
                        key.first,
                        key.second,
                        SteamHashes.sha1(f.bytes),
                        f.bytes.size.toLong(),
                        f.timestamp,
                        f.platforms,
                    )
                },
                complete = !incomplete,
            )
        afterList?.let { (n, action) -> if (listCalls == n) action() }
        return listing
    }

    override suspend fun download(
        appId: Long,
        file: CloudFile,
    ): ByteArray {
        downloads++
        val stored = files[file.root to file.path] ?: throw SteamUnavailableException("No such cloud file")
        return if (corruptDownloads) stored.bytes + byteArrayOf(0) else stored.bytes.copyOf()
    }

    override suspend fun hasPendingRemoteOperations(appId: Long) = pendingOperations

    override suspend fun apply(
        appId: Long,
        batch: CloudBatch,
    ): Long {
        failApply?.let { throw it } // atomic: nothing was changed
        appliedBatches += batch
        for (upload in batch.uploads) {
            val key = upload.root to upload.path
            files[key] = Stored(upload.bytes.copyOf(), upload.platforms ?: files[key]?.platforms ?: ALL, clock++)
        }
        batch.removals.forEach { files.remove(it.root to it.path) }
        return ++changeNumber
    }

    companion object {
        const val ALL = -1
        const val WINDOWS = 1
        const val LINUX = 8
    }
}
