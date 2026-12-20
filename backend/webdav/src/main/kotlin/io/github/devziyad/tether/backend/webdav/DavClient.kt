// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import io.github.devziyad.tether.core.sync.BackendAuthException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The server refused the credentials (HTTP 401/403). Never carries the URL or the user name. */
public class WebDavAuthException(
    message: String,
) : BackendAuthException(message)

internal object Http {
    const val OK = 200
    const val CREATED = 201
    const val NO_CONTENT = 204
    const val MULTI_STATUS = 207
    const val UNAUTHORIZED = 401
    const val FORBIDDEN = 403
    const val NOT_FOUND = 404
    const val METHOD_NOT_ALLOWED = 405
    const val PRECONDITION_FAILED = 412
    val SUCCESS = OK..NO_CONTENT
}

/** A buffered HTTP answer. [contentLength] is the `Content-Length` header, or -1 if the server sent none. */
internal class Reply(
    val code: Int,
    val bytes: ByteArray,
    val contentLength: Long,
) {
    val text: String get() = String(bytes, Charsets.UTF_8)
}

/** One child found by PROPFIND. [size] is -1 if the server did not report it. */
internal data class DavEntry(
    val name: String,
    val isCollection: Boolean,
    val size: Long,
)

/**
 * Minimal WebDAV client over OkHttp: PROPFIND, MKCOL, PUT, GET, HEAD. Requests are cancellable (cancelling the
 * coroutine cancels the call). Error messages never include the URL, the user name or the password.
 */
internal class DavClient(
    private val root: HttpUrl,
    private val user: String,
    private val password: String,
    client: OkHttpClient,
) {
    private val http = client.newBuilder().followRedirects(false).build()
    val base: HttpUrl =
        root
            .newBuilder()
            .apply { BASE_SEGMENTS.forEach { addPathSegment(it) } }
            .build()
    private val ensured = HashSet<String>()

    fun url(vararg segments: String): HttpUrl = url(segments.asList())

    fun url(segments: List<String>): HttpUrl =
        base.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private suspend fun execute(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        // Do not forward the original message: OkHttp puts the host name in it.
                        cont.resumeWithException(IOException("WebDAV connection failed (${e.javaClass.simpleName})"))
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) = cont.resume(response)
                },
            )
        }

    private fun build(
        method: String,
        url: HttpUrl,
        body: RequestBody?,
        headers: Map<String, String>,
    ): Request {
        val needsBody = method == "PUT" || method == "PROPFIND" || method == "POST"
        return Request
            .Builder()
            .url(url)
            .method(method, body ?: if (needsBody) ByteArray(0).toRequestBody() else null)
            .header("Authorization", Credentials.basic(user, password))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
    }

    /** Sends a request and reads the whole answer. */
    suspend fun send(
        method: String,
        url: HttpUrl,
        body: RequestBody? = null,
        headers: Map<String, String> = emptyMap(),
    ): Reply =
        execute(build(method, url, body, headers)).use { r ->
            val length = r.header("Content-Length")?.toLongOrNull() ?: -1L
            Reply(r.code, if (method == "HEAD") ByteArray(0) else r.body.bytes(), length)
        }

    /** Sends a GET and returns the open response; the caller must close it (closing its stream does). */
    suspend fun open(url: HttpUrl): Response = execute(build("GET", url, null, emptyMap()))

    /** Turns an unexpected status into an [IOException] without leaking the URL. */
    fun check(
        reply: Reply,
        what: String,
        ok: IntRange = Http.SUCCESS,
    ): Reply = reply.also { failIfBad(it.code, what, ok) }

    fun failIfBad(
        code: Int,
        what: String,
        ok: IntRange = Http.SUCCESS,
    ) {
        if (code in ok) return
        if (code == Http.UNAUTHORIZED ||
            code == Http.FORBIDDEN
        ) {
            throw WebDavAuthException("The server refused the credentials")
        }
        throw IOException("WebDAV $what failed: HTTP $code")
    }

    /** Creates each folder below [base] in [segments] if it does not exist yet (remembered per instance). */
    suspend fun ensureCollection(vararg segments: String) = ensureCollection(segments.asList())

    suspend fun ensureCollection(segments: List<String>) {
        val full = BASE_SEGMENTS + segments // `Tether` and `Tether/v1` are created on first use, too
        for (i in 1..full.size) makeFolder(full.take(i))
    }

    /** MKCOL one folder. 405 means it exists already, which is fine. Remembered so each folder is asked once. */
    private suspend fun makeFolder(path: List<String>) {
        val key = path.joinToString("/")
        if (!ensured.add(key)) return
        val folder = root.newBuilder().apply { path.forEach { addPathSegment(it) } }.build()
        val code = send("MKCOL", folder).code
        if (code != Http.METHOD_NOT_ALLOWED && code !in Http.SUCCESS) {
            ensured.remove(key)
            failIfBad(code, "creating a folder")
        }
    }

    /** Lists a collection (one level). Returns null if it does not exist. */
    suspend fun list(url: HttpUrl): List<DavEntry>? {
        val reply = send("PROPFIND", url, headers = mapOf("Depth" to "1", "Content-Type" to "application/xml"))
        if (reply.code == Http.NOT_FOUND) return null
        failIfBad(reply.code, "listing", Http.MULTI_STATUS..Http.MULTI_STATUS)
        return parseMultistatus(reply.text, url)
    }

    /** The size of one file as PROPFIND reports it, or -1 if unknown or absent. */
    suspend fun sizeOf(url: HttpUrl): Long {
        val reply = send("PROPFIND", url, headers = mapOf("Depth" to "0", "Content-Type" to "application/xml"))
        if (reply.code != Http.MULTI_STATUS) return -1
        return parseMultistatus(reply.text, url, includeSelf = true).firstOrNull()?.size ?: -1
    }
}

private const val DAV_NS = "DAV:"

/** Everything Tether writes lives under `<root>/Tether/v1/`. */
private val BASE_SEGMENTS = listOf("Tether", "v1")

/**
 * Parses a PROPFIND answer. A document with a DOCTYPE is rejected (no entity expansion on untrusted input).
 * The entry for the requested [self] URL is left out unless [includeSelf].
 */
internal fun parseMultistatus(
    xml: String,
    self: HttpUrl,
    includeSelf: Boolean = false,
): List<DavEntry> {
    if ("<!DOCTYPE" in xml || "<!ENTITY" in xml) throw IOException("Unexpected DOCTYPE in the server's answer")
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    val doc =
        try {
            factory.newDocumentBuilder().parse(xml.byteInputStream())
        } catch (e: org.xml.sax.SAXException) {
            throw IOException("The server's listing could not be read", e)
        }
    val selfSegments = self.pathSegments.filter { it.isNotEmpty() }
    val responses = doc.getElementsByTagNameNS(DAV_NS, "response")
    return (0 until responses.length)
        .mapNotNull { entryOf(responses.item(it) as org.w3c.dom.Element, self) }
        .filter { includeSelf || it.first != selfSegments }
        .map { it.second }
}

/** One `<response>`: its path segments and the entry they describe, or null if it has no usable href. */
private fun entryOf(
    node: org.w3c.dom.Element,
    self: HttpUrl,
): Pair<List<String>, DavEntry>? {
    fun text(tag: String) =
        node
            .getElementsByTagNameNS(DAV_NS, tag)
            .item(0)
            ?.textContent
            ?.trim()
    val segments = text("href")?.let { self.resolve(it) }?.pathSegments?.filter { it.isNotEmpty() }
    val size = text("getcontentlength")?.toLongOrNull() ?: -1L
    val collection = node.getElementsByTagNameNS(DAV_NS, "collection").length > 0
    return segments?.let { it to DavEntry(it.lastOrNull().orEmpty(), collection, size) }
}
