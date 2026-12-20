// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.Executors

/**
 * A throwaway in-process WebDAV server for tests (synthetic data only). It implements just what Tether uses:
 * PROPFIND (depth 0), MKCOL, PUT, GET, HEAD, DELETE, with Basic auth and a configurable [Behaviour].
 */
internal class TestWebDavServer(
    private val behaviour: Behaviour = Behaviour.CORRECT,
    private val user: String = "u",
    private val password: String = "p",
) : AutoCloseable {
    enum class Behaviour {
        /** Honours If-Match / If-None-Match atomically; strong ETag changes on every write. */
        CORRECT,

        /** Ignores preconditions entirely (every PUT succeeds). */
        IGNORES_PRECONDITIONS,

        /** Honours preconditions but derives the ETag from the size only (same-size rewrites collide). */
        SIZE_ONLY_ETAG,
    }

    private class Entry(
        val body: ByteArray?, // null = collection
        val etag: String,
    )

    private val lock = Any()
    private val entries = HashMap<String, Entry>().apply { put("/", Entry(null, "\"root\"")) }
    private var counter = 0
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val requests = java.util.concurrent.CopyOnWriteArrayList<String>()

    val url: HttpUrl get() = "http://127.0.0.1:${server.address.port}/".toHttpUrl()

    init {
        server.executor = Executors.newFixedThreadPool(16)
        server.createContext("/") { ex -> handle(ex) }
        server.start()
    }

    fun exists(path: String) = synchronized(lock) { entries.containsKey(path) }

    fun put(path: String) {
        synchronized(lock) { entries[path] = Entry(ByteArray(0), nextEtag(0)) }
    }

    fun body(path: String): String? = synchronized(lock) { entries[path]?.body?.toString(Charsets.UTF_8) }

    private fun nextEtag(size: Int): String =
        if (behaviour == Behaviour.SIZE_ONLY_ETAG) "\"size-$size\"" else "\"v${++counter}\""

    private fun reply(
        ex: HttpExchange,
        code: Int,
        body: ByteArray = ByteArray(0),
        etag: String? = null,
    ) {
        etag?.let { ex.responseHeaders.add("ETag", it) }
        val head = ex.requestMethod == "HEAD"
        ex.sendResponseHeaders(code, if (head || body.isEmpty()) -1 else body.size.toLong())
        if (!head && body.isNotEmpty()) ex.responseBody.use { it.write(body) }
        ex.close()
    }

    private fun authorised(ex: HttpExchange): Boolean {
        val want = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        return ex.requestHeaders.getFirst("Authorization") == want
    }

    private fun handle(ex: HttpExchange) {
        val method = ex.requestMethod
        val path = ex.requestURI.path.let { if (it.length > 1) it.trimEnd('/') else it }
        requests += "$method $path"
        if (!authorised(ex)) {
            ex.responseHeaders.add("WWW-Authenticate", "Basic realm=\"t\"")
            return reply(ex, 401)
        }
        val requestBody = ex.requestBody.readBytes()
        synchronized(lock) {
            val entry = entries[path]
            when (method) {
                "PROPFIND" -> propfind(ex, entry)
                "MKCOL" -> mkcol(ex, path, entry)
                "PUT" -> put(ex, path, entry, requestBody)
                "GET", "HEAD" -> if (entry?.body == null) reply(ex, 404) else reply(ex, 200, entry.body, entry.etag)
                "DELETE" -> delete(ex, path, entry)
                else -> reply(ex, 405)
            }
        }
    }

    private fun propfind(
        ex: HttpExchange,
        entry: Entry?,
    ) = if (entry == null) reply(ex, 404) else reply(ex, 207, "<multistatus xmlns=\"DAV:\"/>".toByteArray())

    private fun mkcol(
        ex: HttpExchange,
        path: String,
        entry: Entry?,
    ) = when {
        entry != null -> reply(ex, 405)
        !entries.containsKey(parent(path)) -> reply(ex, 409)
        else -> {
            entries[path] = Entry(null, "\"c${++counter}\"")
            reply(ex, 201)
        }
    }

    private fun delete(
        ex: HttpExchange,
        path: String,
        entry: Entry?,
    ) {
        if (entry == null) return reply(ex, 404)
        entries.keys.removeAll { it == path || it.startsWith("$path/") }
        reply(ex, 204)
    }

    private fun put(
        ex: HttpExchange,
        path: String,
        entry: Entry?,
        body: ByteArray,
    ) {
        if (!entries.containsKey(parent(path))) return reply(ex, 409)
        if (behaviour != Behaviour.IGNORES_PRECONDITIONS) {
            val ifMatch = ex.requestHeaders.getFirst("If-Match")
            val ifNoneMatch = ex.requestHeaders.getFirst("If-None-Match")
            val failed =
                (ifNoneMatch == "*" && entry != null) ||
                    (ifMatch != null && (entry == null || (ifMatch != "*" && ifMatch != entry.etag)))
            if (failed) return reply(ex, 412)
        }
        val etag = nextEtag(body.size)
        entries[path] = Entry(body, etag)
        reply(ex, if (entry == null) 201 else 204, etag = etag)
    }

    private fun parent(path: String) = path.substringBeforeLast('/').ifEmpty { "/" }

    override fun close() {
        server.stop(0)
        (server.executor as java.util.concurrent.ExecutorService).shutdownNow()
    }
}
