// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Steam Cloud through JavaSteam, for the signed-in [session]. Every call connects, logs on, works and logs off.
 *
 * What is proven: listing the cloud (the read-only session of ADR 0007: names, one-string path prefixes, SHA-1s,
 * platform flags, change number). What is not, and so how it behaves:
 *
 * - **download** is written from the message layout, but the body's encoding is unverified. The bytes are accepted
 *   only if their SHA-1 equals the one Steam listed; anything else (compressed, encrypted, a wrong guess) fails with
 *   a clear message instead of ever reaching a save folder.
 * - **apply** (upload) is refused. It needs the platform flags of new files (V3) and the auth client id (V4) proven
 *   against Steam first, and Tether does not write to someone's Steam Cloud on a guess.
 * - **hasPendingRemoteOperations** answers "no": the call that would tell is not part of the verified set. It is only
 *   asked before a write, and writes are refused above.
 */
internal class JavaSteamCloud(
    private val session: SteamSession,
) : SteamCloudPort {
    override suspend fun list(appId: Long): CloudListing =
        withSteam { link ->
            val change = link.cloud.getAppFileListChange(appId.toInt(), 0).awaitFuture()
            val files =
                change.files
                    .filter { it.persistState != ECloudStoragePersistState.k_ECloudStoragePersistStateDeleted }
                    .map {
                        CloudFile(
                            root = change.pathPrefixes.getOrElse(it.pathPrefixIndex) { "" },
                            path = it.filename,
                            sha1 = it.shaFile.joinToString("") { b -> "%02x".format(b) },
                            size = it.rawFileSize.toLong(),
                            timestamp = it.timestamp.time / MILLIS_PER_SECOND,
                            platforms = it.platformsToSync,
                        )
                    }
            CloudListing(change.currentChangeNumber, files, complete = !change.isOnlyDelta)
        }

    override suspend fun download(
        appId: Long,
        file: CloudFile,
    ): ByteArray {
        val bytes =
            withSteam { link ->
                val info = link.cloud.clientFileDownload(appId.toInt(), file.root + file.path).awaitFuture()
                val scheme = if (info.useHttps) "https" else "http"
                fetch(
                    URL("$scheme://${info.urlHost}${info.urlPath}"),
                    info.requestHeaders.associate {
                        it.name to
                            it.value
                    },
                )
            }
        if (sha1Hex(bytes) != file.sha1) {
            throw SteamUnavailableException(
                "Steam sent ${file.path} in a form Tether cannot read yet (its checksum does not match); " +
                    "nothing was saved",
            )
        }
        return bytes
    }

    override suspend fun hasPendingRemoteOperations(appId: Long): Boolean = false

    override suspend fun apply(
        appId: Long,
        batch: CloudBatch,
    ): Long =
        throw SteamUnavailableException(
            "Uploading to Steam Cloud is not enabled yet: it is waiting for the checks in ADR 0007 (V3, V4)",
        )

    private suspend fun <T> withSteam(block: suspend (SteamLink) -> T): T {
        val link = SteamLink()
        try {
            link.connect()
            link.logOn(session)
            return block(link)
        } finally {
            link.finish()
        }
    }

    private suspend fun fetch(
        url: URL,
        headers: Map<String, String>,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = HTTP_TIMEOUT_MS
                connection.readTimeout = HTTP_TIMEOUT_MS
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IOException("Steam's file server answered ${connection.responseCode}")
                }
                connection.inputStream.use { it.readBytes() }
            } finally {
                connection.disconnect()
            }
        }

    private fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
        const val HTTP_TIMEOUT_MS = 20_000
    }
}
