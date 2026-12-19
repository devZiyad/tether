// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Where the active catalog came from. */
public enum class RegistrySource { BUNDLED, CACHED }

/** The catalog currently in effect, with provenance for the settings screen. */
public data class RegistryState(
    val catalog: RegistryCatalog,
    val source: RegistrySource,
    val fetchedAtMillis: Long?,
    val warnings: List<String>,
)

public sealed interface UpdateResult {
    public data class Updated(
        val version: String,
        val warnings: List<String>,
    ) : UpdateResult

    public data object AlreadyUpToDate : UpdateResult

    /** The previous registry stays in effect. */
    public data class Failed(
        val reason: String,
    ) : UpdateResult
}

@Serializable
private data class CacheMeta(
    val etag: String? = null,
    val fetchedAtMillis: Long,
    val url: String,
)

/**
 * Offline-first registry access (SPEC section 5, Phase 1): the app ships a bundled registry and can update a
 * cached copy from a remote `registry.json`. A downloaded document replaces the cache only if it parses and
 * passes the same checks as the bundled one; on any failure the previous registry stays in effect.
 *
 * @param bundled opens the bundled registry (an app asset).
 * @param requireHttps reject non-HTTPS update URLs (only tests turn this off).
 */
public class RegistryRepository(
    private val cacheDir: Path,
    private val bundled: () -> InputStream,
    private val fetcher: RegistryFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val requireHttps: Boolean = true,
) {
    private val docFile = cacheDir.resolve("registry.json")
    private val metaFile = cacheDir.resolve("registry.meta.json")
    private val json = Json { ignoreUnknownKeys = true }

    /** Loads the cached registry if present and valid, otherwise the bundled one. Never throws for bad cache. */
    public fun load(): RegistryState {
        val cached = readCache()
        if (cached != null) return cached
        val parsed = RegistryCatalog.parse(bundled().use { String(it.readBytes(), Charsets.UTF_8) })
        return RegistryState(parsed.catalog, RegistrySource.BUNDLED, null, parsed.warnings)
    }

    /** Downloads [url] and, if valid and new, makes it the cached registry. */
    public fun update(url: String): UpdateResult {
        if (requireHttps && !url.startsWith("https://")) return UpdateResult.Failed("Registry URL must use HTTPS")
        val etag = readMeta()?.takeIf { it.url == url && Files.exists(docFile) }?.etag
        return when (val r = fetcher.fetch(url, etag, MAX_BYTES)) {
            is FetchResult.Failed -> UpdateResult.Failed(r.reason)
            FetchResult.NotModified -> UpdateResult.AlreadyUpToDate
            is FetchResult.Ok -> store(url, r)
        }
    }

    private fun store(
        url: String,
        r: FetchResult.Ok,
    ): UpdateResult {
        val parsed =
            try {
                RegistryCatalog.parse(String(r.body, Charsets.UTF_8))
            } catch (e: RegistryFormatException) {
                return UpdateResult.Failed(e.message ?: "Invalid registry")
            }
        Files.createDirectories(cacheDir)
        writeAtomically(docFile, r.body)
        writeAtomically(metaFile, json.encodeToString(CacheMeta(r.etag, clock(), url)).toByteArray())
        return UpdateResult.Updated(parsed.catalog.version, parsed.warnings)
    }

    // Files.readString is Java 11 and missing on Android 10 (API 29); read bytes and decode instead.
    private fun readText(file: Path): String = String(Files.readAllBytes(file), Charsets.UTF_8)

    /** Any problem with the cache (missing, unreadable, corrupt) means: use the bundled registry. */
    private fun readCache(): RegistryState? =
        try {
            val parsed = RegistryCatalog.parse(readText(docFile))
            RegistryState(parsed.catalog, RegistrySource.CACHED, readMeta()?.fetchedAtMillis, parsed.warnings)
        } catch (ignored: IOException) {
            null
        } catch (ignored: RegistryFormatException) {
            null
        }

    private fun readMeta(): CacheMeta? =
        try {
            json.decodeFromString<CacheMeta>(readText(metaFile))
        } catch (ignored: IOException) {
            null
        } catch (ignored: SerializationException) {
            null
        }

    private fun writeAtomically(
        target: Path,
        bytes: ByteArray,
    ) {
        val tmp = Files.createTempFile(cacheDir, "registry", ".part")
        try {
            Files.write(tmp, bytes)
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    public companion object {
        /** Upper bound for a downloaded registry document. */
        public const val MAX_BYTES: Long = 10L * 1024 * 1024
    }
}
