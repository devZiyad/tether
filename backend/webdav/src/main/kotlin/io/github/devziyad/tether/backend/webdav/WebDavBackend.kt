// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import io.github.devziyad.tether.core.model.SnapshotManifest
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.DeviceRecord
import io.github.devziyad.tether.core.sync.GameKey
import io.github.devziyad.tether.core.sync.Head
import io.github.devziyad.tether.core.sync.HeadListing
import io.github.devziyad.tether.core.sync.PlaytimeLog
import io.github.devziyad.tether.core.sync.SessionLogRef
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

@Suppress("MagicNumber") // the three waits are the whole point of this constant
private val DEFAULT_LOCKED_BACKOFF_MILLIS = listOf(1_000L, 2_000L, 4_000L)

private val SAFE_SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
private val FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.json")
private val LOG_NAME = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.jsonl")
private val JSON =
    Json {
        ignoreUnknownKeys = true
        coerceInputValues = true // a snapshot reason from a newer version reads as UNKNOWN, not as "not visible yet"
    }

/**
 * [Backend] over WebDAV (Nextcloud, `rclone serve webdav`, any home server), laid out as in SPEC section 3:
 * `<root>/Tether/v1/games/<gameId>/<format>/{heads,sets,objects}/...`, `devices/`, `retired/`.
 *
 * It uses plain PUT, GET, HEAD, PROPFIND and MKCOL and **no conditional headers**, because many servers (including
 * `rclone serve webdav`) ignore them (ADR 0005). Safety comes from the protocol: this device writes only its own
 * head, and writes it last.
 *
 * Failures are [IOException]s without URLs or credentials; a refused login is [WebDavAuthException]. Plain `http://`
 * is the caller's decision (see the app's cleartext policy).
 *
 * @param root URL of the folder under which `Tether/v1` is created.
 */
@Suppress("TooManyFunctions") // implements the whole Backend contract
public class WebDavBackend(
    root: HttpUrl,
    user: String,
    password: String,
    override val deviceId: String,
    client: OkHttpClient = OkHttpClient(),
    /** Waits before each retry of a request answered with 423 Locked: 1 s, 2 s, 4 s by default (3 retries). */
    lockedBackoffMillis: List<Long> = DEFAULT_LOCKED_BACKOFF_MILLIS,
) : Backend {
    private val dav = DavClient(root, user, password, client, lockedBackoffMillis)

    init {
        require(FILE_NAME.matches("$deviceId.json")) { "Unsupported device id" }
    }

    private fun safe(vararg parts: String) = parts.forEach { require(SAFE_SEGMENT.matches(it)) { "Unsupported name" } }

    private fun gameDir(
        game: GameKey,
        vararg more: String,
    ): List<String> {
        safe(game.gameId, game.format)
        return listOf("games", game.gameId, game.format) + more
    }

    private fun octet(bytes: ByteArray): RequestBody = bytes.toRequestBody("application/json".toMediaType())

    private suspend fun putFile(
        dir: List<String>,
        name: String,
        body: RequestBody,
    ) {
        dav.ensureCollection(dir)
        dav.check(dav.send("PUT", dav.url(dir + name), body), "upload")
    }

    /** Reads a small JSON file; null if it is missing or cannot be read (not there yet, or half-synced). */
    private suspend fun <T> readJson(
        path: List<String>,
        parse: (String) -> T,
    ): T? {
        val reply = dav.send("GET", dav.url(path))
        if (reply.code == Http.NOT_FOUND) return null
        dav.check(reply, "download")
        return try {
            parse(reply.text)
        } catch (
            @Suppress("SwallowedException") e: IllegalArgumentException, // includes SerializationException
        ) {
            null // half-written or foreign content means "not visible yet", never an error (ADR 0005)
        }
    }

    override suspend fun listGames(): List<GameKey> {
        val games = dav.list(dav.url("games")).orEmpty().filter { it.isCollection && SAFE_SEGMENT.matches(it.name) }
        return games.flatMap { g ->
            dav
                .list(
                    dav.url("games", g.name),
                ).orEmpty()
                .filter { it.isCollection && SAFE_SEGMENT.matches(it.name) }
                .mapNotNull { f ->
                    val key = GameKey(g.name, f.name)
                    key.takeIf {
                        dav.list(dav.url(gameDir(key, "heads"))).orEmpty().any { e ->
                            !e.isCollection
                        }
                    }
                }
        }
    }

    override suspend fun listHeads(game: GameKey): HeadListing {
        val entries = dav.list(dav.url(gameDir(game, "heads"))) ?: return HeadListing(emptyList())
        val heads = ArrayList<Head>()
        val ignored = ArrayList<String>()
        for (entry in entries.filter { !it.isCollection }.sortedBy { it.name }) {
            val head =
                if (FILE_NAME.matches(entry.name)) {
                    readJson(gameDir(game, "heads", entry.name)) { JSON.decodeFromString(Head.serializer(), it) }
                } else {
                    null
                }
            // A head file may only describe its own device; anything else is not usable.
            if (head != null && "${head.device}.json" == entry.name) heads += head else ignored += entry.name
        }
        return HeadListing(heads, ignored)
    }

    override suspend fun putOwnHead(
        game: GameKey,
        head: Head,
    ) {
        require(head.device == deviceId) { "A device may only write its own head" }
        putFile(
            gameDir(game, "heads"),
            "$deviceId.json",
            octet(JSON.encodeToString(Head.serializer(), head).toByteArray()),
        )
    }

    override suspend fun hasObject(
        sha256: String,
        size: Long,
    ): Boolean {
        safe(sha256)
        return dav.sizeOf(dav.url("objects", sha256)) == size
    }

    override suspend fun putObject(
        sha256: String,
        size: Long,
        open: () -> InputStream,
    ) {
        safe(sha256)
        if (hasObject(sha256, size)) return
        dav.ensureCollection("objects")
        // Hash and size are verified while streaming. A mismatch aborts the upload before the request completes,
        // so a wrong file is never stored under this name.
        val body = VerifiedBody(sha256, size, open)
        val reply = dav.send("PUT", dav.url("objects", sha256), body)
        dav.check(reply, "upload")
    }

    override suspend fun getObject(sha256: String): InputStream {
        safe(sha256)
        val response = dav.open(dav.url("objects", sha256))
        if (response.code == Http.NOT_FOUND) {
            response.close()
            throw FileNotFoundException("Object not on the server")
        }
        try {
            dav.failIfBad(response.code, "download")
        } catch (e: IOException) {
            response.close()
            throw e
        }
        return response.body.byteStream()
    }

    override suspend fun putSet(
        game: GameKey,
        manifest: SnapshotManifest,
    ) {
        safe(manifest.snapshotId)
        val bytes = JSON.encodeToString(SnapshotManifest.serializer(), manifest).toByteArray()
        putFile(gameDir(game, "sets"), "${manifest.snapshotId}.json", octet(bytes))
    }

    override suspend fun getSet(
        game: GameKey,
        snapshotId: String,
    ): SnapshotManifest? {
        safe(snapshotId)
        val manifest =
            readJson(gameDir(game, "sets", "$snapshotId.json")) {
                JSON.decodeFromString(SnapshotManifest.serializer(), it)
            }
        // A manifest must describe the snapshot it is named after; anything else is not trusted.
        return manifest?.takeIf { it.snapshotId == snapshotId }
    }

    override suspend fun listDevices(): List<DeviceRecord> {
        val entries = dav.list(dav.url("devices")) ?: return emptyList()
        return entries.filter { !it.isCollection && FILE_NAME.matches(it.name) }.sortedBy { it.name }.mapNotNull { e ->
            readJson(listOf("devices", e.name)) { JSON.decodeFromString(DeviceRecord.serializer(), it) }
                ?.takeIf { "${it.deviceId}.json" == e.name }
        }
    }

    override suspend fun putOwnDevice(record: DeviceRecord) {
        require(record.deviceId == deviceId) { "A device may only write its own record" }
        putFile(
            listOf("devices"),
            "$deviceId.json",
            octet(JSON.encodeToString(DeviceRecord.serializer(), record).toByteArray()),
        )
    }

    override suspend fun listRetired(): Set<String> =
        dav
            .list(dav.url("retired"))
            .orEmpty()
            .filter { !it.isCollection && FILE_NAME.matches(it.name) }
            .map { it.name.removeSuffix(".json") }
            .toSet()

    override suspend fun retire(deviceId: String) {
        safe(deviceId)
        putFile(listOf("retired"), "$deviceId.json", octet("""{"deviceId":"$deviceId"}""".toByteArray()))
    }

    override suspend fun listSessionLogs(): List<SessionLogRef> {
        val months =
            dav
                .list(dav.url("sessions"))
                .orEmpty()
                .filter { it.isCollection && PlaytimeLog.isMonth(it.name) }
                .sortedBy { it.name }
        return months.flatMap { month ->
            dav
                .list(dav.url("sessions", month.name))
                .orEmpty()
                .filter { !it.isCollection && LOG_NAME.matches(it.name) }
                .sortedBy { it.name }
                .map { SessionLogRef(month.name, it.name.removeSuffix(".jsonl")) }
        }
    }

    override suspend fun putOwnSessionLog(
        month: String,
        content: String,
    ) {
        require(PlaytimeLog.isMonth(month)) { "Not a month" }
        putFile(listOf("sessions", month), "$deviceId.jsonl", content.toRequestBody("text/plain".toMediaType()))
    }

    override suspend fun getSessionLog(
        month: String,
        deviceId: String,
    ): String? {
        require(PlaytimeLog.isMonth(month)) { "Not a month" }
        safe(deviceId)
        val reply = dav.send("GET", dav.url(listOf("sessions", month, "$deviceId.jsonl")))
        if (reply.code == Http.NOT_FOUND) return null
        dav.check(reply, "download")
        return reply.text
    }
}

/**
 * Streams a blob to the server and checks its SHA-256 and size on the way. If the source does not match, the write
 * throws before the request body ends, so the server never receives a complete file with the wrong content.
 */
private class VerifiedBody(
    private val sha256: String,
    private val size: Long,
    private val open: () -> InputStream,
) : RequestBody() {
    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength() = size

    override fun writeTo(sink: BufferedSink) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var total = 0L
        open().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > size) throw IOException("Object is larger than announced")
                digest.update(buffer, 0, n)
                sink.write(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (total != size || actual != sha256) throw IOException("Object content does not match its hash")
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
