// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OkHttpRegistryFetcherTest {
    private lateinit var server: MockWebServer
    private val fetcher = OkHttpRegistryFetcher()

    @BeforeTest
    fun setUp() {
        server = MockWebServer().also { it.start() }
    }

    @AfterTest
    fun tearDown() {
        server.close()
    }

    private fun url() = server.url("/registry.json").toString()

    @Test
    fun okResponseCarriesBodyAndEtag() {
        server.enqueue(
            MockResponse
                .Builder()
                .body("hello")
                .addHeader("ETag", "\"abc\"")
                .build(),
        )
        val r = assertIs<FetchResult.Ok>(fetcher.fetch(url(), null, 1000))
        assertEquals("hello", String(r.body))
        assertEquals("\"abc\"", r.etag)
        assertEquals(null, server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun conditionalRequestGets304() {
        server.enqueue(MockResponse.Builder().code(304).build())
        assertEquals(FetchResult.NotModified, fetcher.fetch(url(), "\"abc\"", 1000))
        assertEquals("\"abc\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun serverErrorIsAFailureNotAnException() {
        server.enqueue(MockResponse.Builder().code(500).build())
        assertEquals(FetchResult.Failed("HTTP 500"), fetcher.fetch(url(), null, 1000))
    }

    @Test
    fun oversizedBodyIsRejected() {
        server.enqueue(MockResponse.Builder().body("x".repeat(5000)).build())
        val r = assertIs<FetchResult.Failed>(fetcher.fetch(url(), null, 1000))
        assertTrue("larger" in r.reason)
    }

    @Test
    fun connectionFailureAndBadUrlAreFailures() {
        val deadUrl = url()
        server.close()
        assertIs<FetchResult.Failed>(fetcher.fetch(deadUrl, null, 1000))
        assertIs<FetchResult.Failed>(fetcher.fetch("not a url", null, 1000))
    }
}
