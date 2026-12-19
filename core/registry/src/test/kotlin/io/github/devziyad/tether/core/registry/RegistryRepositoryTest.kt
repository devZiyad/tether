// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class RegistryRepositoryTest {
    private lateinit var dir: Path
    private val bundledDoc = Fixtures.doc(Fixtures.game("bundled-game"), version = "bundled")
    private var response: FetchResult = FetchResult.Failed("unset")
    private val requestedEtags = mutableListOf<String?>()
    private var now = 5_000L

    private val fetcher =
        RegistryFetcher { _, etag, _ ->
            requestedEtags += etag
            response
        }

    private fun repo(requireHttps: Boolean = true) =
        RegistryRepository(dir, { bundledDoc.byteInputStream() }, fetcher, { now }, requireHttps)

    @BeforeTest
    fun setUp() {
        dir = createTempDirectory("tether-registry-test")
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun ok(
        text: String,
        etag: String? = null,
    ) = FetchResult.Ok(text.toByteArray(), etag)

    @Test
    fun withoutCacheTheBundledRegistryIsUsed() {
        val s = repo().load()
        assertEquals(RegistrySource.BUNDLED, s.source)
        assertEquals("bundled", s.catalog.version)
    }

    @Test
    fun updateReplacesBundledAndSurvivesRestart() {
        response = ok(Fixtures.doc(Fixtures.game("remote-game"), version = "remote-1"), etag = "\"e1\"")
        val r = repo().update("https://example.invalid/registry.json")
        assertEquals(UpdateResult.Updated("remote-1", emptyList()), r)

        val s = repo().load() // a fresh repository instance, as after an app restart
        assertEquals(RegistrySource.CACHED, s.source)
        assertEquals("remote-1", s.catalog.version)
        assertEquals(5_000L, s.fetchedAtMillis)
        assertEquals(listOf("remote-game"), s.catalog.games.map { it.gameId })
    }

    @Test
    fun secondUpdateSendsTheStoredEtag() {
        response = ok(Fixtures.doc(version = "v1"), etag = "\"e1\"")
        repo().update("https://example.invalid/r.json")
        response = FetchResult.NotModified
        assertEquals(UpdateResult.AlreadyUpToDate, repo().update("https://example.invalid/r.json"))
        assertEquals(listOf<String?>(null, "\"e1\""), requestedEtags)
    }

    @Test
    fun etagIsNotReusedForADifferentUrl() {
        response = ok(Fixtures.doc(version = "v1"), etag = "\"e1\"")
        repo().update("https://example.invalid/a.json")
        repo().update("https://example.invalid/b.json")
        assertEquals(listOf<String?>(null, null), requestedEtags)
    }

    @Test
    fun failedFetchKeepsThePreviousRegistry() {
        response = ok(Fixtures.doc(Fixtures.game("kept"), version = "v1"))
        repo().update("https://example.invalid/r.json")
        response = FetchResult.Failed("HTTP 500")
        assertEquals(UpdateResult.Failed("HTTP 500"), repo().update("https://example.invalid/r.json"))
        assertEquals("v1", repo().load().catalog.version)
    }

    @Test
    fun invalidDownloadIsRejectedAndNothingIsStored() {
        response = ok("<html>captive portal</html>")
        assertIs<UpdateResult.Failed>(repo().update("https://example.invalid/r.json"))
        assertEquals(RegistrySource.BUNDLED, repo().load().source)
        response = ok(Fixtures.doc(schemaVersion = 99))
        assertIs<UpdateResult.Failed>(repo().update("https://example.invalid/r.json"))
        assertEquals(RegistrySource.BUNDLED, repo().load().source)
    }

    @Test
    fun corruptCacheFallsBackToBundled() {
        response = ok(Fixtures.doc(version = "v1"))
        repo().update("https://example.invalid/r.json")
        Files.writeString(dir.resolve("registry.json"), "garbage")
        assertEquals(RegistrySource.BUNDLED, repo().load().source)
    }

    @Test
    fun plainHttpIsRefusedUnlessExplicitlyAllowed() {
        val r = repo().update("http://example.invalid/r.json")
        assertTrue(r is UpdateResult.Failed && "HTTPS" in r.reason)
        assertEquals(emptyList(), requestedEtags)
        response = ok(Fixtures.doc(version = "v1"))
        assertIs<UpdateResult.Updated>(repo(requireHttps = false).update("http://example.invalid/r.json"))
    }

    @Test
    fun warningsFromSkippedProfilesAreSurfaced() {
        val bad =
            """{"gameId":"bad","name":"B","identities":{"romSha1":["nope"]},
                "locations":[{"runner":"r","format":"f","files":["*"]}]}"""
        response = ok(Fixtures.doc(bad, Fixtures.game("good")))
        val r = repo().update("https://example.invalid/r.json") as UpdateResult.Updated
        assertEquals(1, r.warnings.size)
    }
}
