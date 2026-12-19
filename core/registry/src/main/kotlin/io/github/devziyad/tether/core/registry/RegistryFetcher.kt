// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Result of one HTTP fetch of the registry document. */
public sealed interface FetchResult {
    public data class Ok(
        val body: ByteArray,
        val etag: String?,
    ) : FetchResult

    public data object NotModified : FetchResult

    public data class Failed(
        val reason: String,
    ) : FetchResult
}

/** Abstraction over HTTP so the update logic is testable without a network. */
public fun interface RegistryFetcher {
    public fun fetch(
        url: String,
        etag: String?,
        maxBytes: Long,
    ): FetchResult
}

/** [RegistryFetcher] on OkHttp: conditional GET (ETag), size-capped, never throws. */
public class OkHttpRegistryFetcher private constructor(
    private val client: OkHttpClient,
) : RegistryFetcher {
    /** Uses a default OkHttp client (keeps OkHttp types out of callers' signatures). */
    public constructor() : this(OkHttpClient())

    override fun fetch(
        url: String,
        etag: String?,
        maxBytes: Long,
    ): FetchResult =
        try {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .apply { if (etag != null) header("If-None-Match", etag) }
                    .build()
            client.newCall(request).execute().use { response ->
                when {
                    response.code == HTTP_NOT_MODIFIED -> FetchResult.NotModified
                    !response.isSuccessful -> FetchResult.Failed("HTTP ${response.code}")
                    else -> readCapped(response, maxBytes)
                }
            }
        } catch (e: IOException) {
            FetchResult.Failed("Network error: ${e.message}")
        } catch (e: IllegalArgumentException) {
            FetchResult.Failed("Invalid URL: ${e.message}")
        }

    private fun readCapped(
        response: okhttp3.Response,
        maxBytes: Long,
    ): FetchResult {
        val body = response.body
        val source = body.source()
        val buffer = okio.Buffer()
        var total = 0L
        var n = if (body.contentLength() > maxBytes) -1L else source.read(buffer, READ_CHUNK)
        while (n >= 0 && total <= maxBytes) {
            total += n
            n = source.read(buffer, READ_CHUNK)
        }
        return if (total > maxBytes || body.contentLength() > maxBytes) {
            FetchResult.Failed("Registry is larger than $maxBytes bytes")
        } else {
            FetchResult.Ok(buffer.readByteArray(), response.header("ETag"))
        }
    }

    private companion object {
        const val HTTP_NOT_MODIFIED = 304
        const val READ_CHUNK = 8192L
    }
}
