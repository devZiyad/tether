// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Date

/**
 * Steam Cloud through JavaSteam, for the signed-in [session]. Every call connects, logs on, works and logs off.
 *
 * What is proven: listing the cloud (the read-only session of ADR 0007: names, one-string path prefixes, SHA-1s,
 * platform flags, change number). What is not, and so how it behaves:
 *
 * - **download**: a file arrives as is or, when larger, as a one-entry zip ([CloudBody], observed on a real account).
 *   The bytes are accepted only if their SHA-1 equals the one Steam listed; anything else fails with a clear message
 *   instead of ever reaching a save folder.
 * - **apply** uploads: one batch, each file begun, sent and committed, the batch always closed. Verified on a real
 *   account (Stage 2, ADR 0007: the client id, the build id from Steam's app info, platform flags kept from the file
 *   being replaced). Removals are refused: they have never been tried against Steam.
 * - **hasPendingRemoteOperations** answers "no": the call that would tell is not part of the verified set.
 */
internal class JavaSteamCloud(
    session: SteamSession,
    private val renewer: SessionRenewer,
    private val backoff: SteamBackoff,
) : SteamCloudPort {
    /** The session in use: replaced when a logon needed a renewed token, so later calls use the new one. */
    @Volatile private var session: SteamSession = session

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
                val body =
                    fetch(
                        URL("$scheme://${info.urlHost}${info.urlPath}"),
                        info.requestHeaders.associate {
                            it.name to
                                it.value
                        },
                    )
                // Shape only, never contents: what Steam says it sent against what arrived.
                val zip = body.size > 1 && body[0] == 'P'.code.toByte() && body[1] == 'K'.code.toByte()
                SteamDiagnostics.note(
                    "download shape: listed ${file.size} bytes, response fileSize=${info.fileSize} " +
                        "rawFileSize=${info.rawFileSize} encrypted=${info.encrypted}, received ${body.size}, " +
                        "starts with the zip signature: $zip",
                )
                body
            }
        return CloudBody.decode(bytes, file.sha1, file.size)
            ?: throw SteamUnavailableException(
                "Steam sent ${file.path} in a form Tether cannot read (its checksum does not match); " +
                    "nothing was saved",
            )
    }

    override suspend fun hasPendingRemoteOperations(appId: Long): Boolean = false

    override suspend fun apply(
        appId: Long,
        batch: CloudBatch,
    ): Long {
        if (batch.removals.isNotEmpty()) {
            // Never tried against Steam, so never sent: removing files from Steam Cloud stays unavailable.
            throw SteamUnavailableException("Removing files from Steam Cloud is not verified yet, so Tether refuses")
        }
        return withSteam { link ->
            val build = buildIdOf(link, appId)
            SteamDiagnostics.note("upload: batch for ${batch.uploads.size} file(s), build $build")
            val begin =
                link.cloud
                    .beginAppUploadBatch(
                        appId = appId.toInt(),
                        machineName = UPLOAD_MACHINE_NAME,
                        filesToUpload = batch.uploads.map { it.root + it.path },
                        filesToDelete = emptyList(),
                        clientId = session.clientId,
                        appBuildId = build,
                    ).awaitFuture()
            var committed = false
            try {
                for (upload in batch.uploads) {
                    val sha = MessageDigest.getInstance("SHA-1").digest(upload.bytes)
                    sendFile(link, appId, begin.batchID, upload.root + upload.path, upload, sha)
                }
                committed = true
            } finally {
                // Always close the batch, as failed if the file was not committed: an open batch would show on the
                // PC as an unfinished upload from this device.
                val result = if (committed) EResult.OK else EResult.Fail
                runCatching { link.cloud.completeAppUploadBatch(appId.toInt(), begin.batchID, result).awaitFuture() }
                    .onFailure { SteamDiagnostics.note("upload: closing the batch failed: ${it.message}") }
            }
            val after =
                link.cloud
                    .getAppFileListChange(appId.toInt(), 0)
                    .awaitFuture()
                    .currentChangeNumber
            SteamDiagnostics.note("upload: committed, change number $after")
            after
        }
    }

    /** The data part of one file upload: begin, send each block, commit. Throws unless Steam committed the file. */
    @Suppress("LongParameterList") // one cohesive step; a holder class would only rename the same six values
    private suspend fun sendFile(
        link: SteamLink,
        appId: Long,
        batchId: Long,
        name: String,
        upload: CloudUpload,
        sha: ByteArray,
    ) {
        val size = upload.bytes.size
        val info =
            link.cloud
                .beginFileUpload(
                    appId = appId.toInt(),
                    fileSize = size,
                    rawFileSize = size,
                    fileSha = sha,
                    timestamp = Date(),
                    filename = name,
                    platformsToSync = upload.platforms ?: ALL_PLATFORMS,
                    cellId = link.client.cellID ?: 0,
                    canEncrypt = false,
                    isSharedFile = false,
                    deprecatedRealm = null,
                    uploadBatchId = batchId,
                ).awaitFuture()
        if (info.encryptFile) {
            throw SteamUnavailableException("Steam asked for an encrypted upload, which Tether does not do")
        }
        SteamDiagnostics.note("upload: Steam asked for ${info.blockRequests.size} block(s)")
        for (block in info.blockRequests) {
            val body =
                block.explicitBodyData?.takeIf { it.isNotEmpty() }
                    ?: upload.bytes.copyOfRange(
                        block.blockOffset.toInt(),
                        block.blockOffset.toInt() + block.blockLength,
                    )
            val scheme = if (block.useHttps) "https" else "http"
            send(
                URL("$scheme://${block.urlHost}${block.urlPath}"),
                block.httpMethod,
                block.requestHeaders.associate { it.name to it.value },
                body,
            )
        }
        val done = link.cloud.commitFileUpload(true, appId.toInt(), sha, name).awaitFuture()
        if (!done) throw SteamUnavailableException("Steam did not commit the uploaded file")
    }

    /** The app's current public build id, from Steam's app info. Never guessed: without it nothing is uploaded. */
    private suspend fun buildIdOf(
        link: SteamLink,
        appId: Long,
    ): Long {
        val token =
            link.apps
                .picsGetAccessTokens(listOf(appId.toInt()), emptyList())
                .await()
                .appTokens[appId.toInt()]
        val info =
            link.apps
                .picsGetProductInfo(listOf(PICSRequest(appId.toInt(), token ?: 0L)), emptyList())
                .await()
                .results
                .firstNotNullOfOrNull { it.apps[appId.toInt()] }
        val build =
            info
                ?.keyValues
                ?.get("depots")
                ?.get("branches")
                ?.get("public")
                ?.get("buildid")
                ?.asLong(0L) ?: 0L
        if (build <=
            0L
        ) {
            throw SteamUnavailableException("Steam did not tell Tether the app's build id; nothing was uploaded")
        }
        return build
    }

    private suspend fun send(
        url: URL,
        method: Int,
        headers: Map<String, String>,
        body: ByteArray,
    ) = withContext(Dispatchers.IO) {
        val verb =
            when (method) {
                HTTP_POST -> "POST"
                HTTP_PUT -> "PUT"
                else -> throw SteamUnavailableException(
                    "Steam asked for an upload method Tether does not know ($method)",
                )
            }
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            connection.requestMethod = verb
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode / HTTP_CLASS !in HTTP_SUCCESS) {
                throw IOException("Steam's file server answered ${connection.responseCode} to the upload")
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun <T> withSteam(block: suspend (SteamLink) -> T): T {
        val link = SteamLink()
        try {
            backoff.guard {
                link.connect()
                session = link.logOn(session, renewer)
            }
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

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
        const val HTTP_TIMEOUT_MS = 20_000
        const val UPLOAD_MACHINE_NAME = "Tether"
        const val ALL_PLATFORMS = -1 // every platform: what PC-written files carry (ADR 0007, V1)
        const val HTTP_POST = 3
        const val HTTP_PUT = 4
        const val HTTP_CLASS = 100
        val HTTP_SUCCESS = 2..2
    }
}
