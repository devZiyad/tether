// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Runs the probe against an in-process server with synthetic data; never against a real server.
class WebDavProbeTest {
    private fun probe(
        server: TestWebDavServer,
        password: String = "p",
    ) = WebDavProbe(server.url, "u", password).run()

    private fun ProbeReport.failed() = checks.filter { it.outcome == ProbeCheck.Outcome.FAIL }.map { it.id }

    @Test
    fun aCorrectServerIsSupportedAndLeavesNothingBehind() {
        TestWebDavServer().use { server ->
            val report = probe(server)
            assertEquals(ProbeVerdict.SUPPORTED, report.verdict, report.checks.joinToString("\n"))
            assertEquals(emptyList(), report.failed())
            assertEquals(
                setOf("c0", "c1", "c2", "c3", "c4", "c5", "c6", "c8", "c9", "c10", "c11"),
                report.checks
                    .map {
                        it.id
                    }.toSet(),
            )
            assertFalse(server.exists("/tether-compat-test"), "probe folder must be deleted afterwards")
        }
    }

    @Test
    fun aServerThatIgnoresPreconditionsIsDetected() {
        TestWebDavServer(TestWebDavServer.Behaviour.IGNORES_PRECONDITIONS).use { server ->
            val report = probe(server)
            assertEquals(ProbeVerdict.UNSUPPORTED, report.verdict)
            assertTrue(setOf("c4", "c5", "c8").all { it in report.failed() }, "failed: ${report.failed()}")
            assertFalse(server.exists("/tether-compat-test"), "cleans up even when unsupported")
        }
    }

    @Test
    fun anEtagThatCollidesOnSameSizeRewritesIsDetected() {
        TestWebDavServer(TestWebDavServer.Behaviour.SIZE_ONLY_ETAG).use { server ->
            val report = probe(server)
            assertEquals(ProbeVerdict.UNSUPPORTED, report.verdict)
            assertTrue("c9" in report.failed(), "failed: ${report.failed()}")
        }
    }

    @Test
    fun wrongCredentialsAreUnreachableAndNothingIsWritten() {
        TestWebDavServer().use { server ->
            val report = probe(server, password = "wrong")
            assertEquals(ProbeVerdict.UNREACHABLE, report.verdict)
            assertEquals(listOf("PROPFIND /"), server.requests.toList())
        }
    }

    @Test
    fun anExistingProbeFolderIsNeverTouched() {
        TestWebDavServer().use { server ->
            server.put("/tether-compat-test") // pretend somebody's data lives there
            val report = probe(server)
            assertEquals(ProbeVerdict.ABORTED, report.verdict)
            assertTrue(server.exists("/tether-compat-test"))
            assertTrue(
                server.requests.none { it.startsWith("PUT") || it.startsWith("DELETE") || it.startsWith("MKCOL") },
            )
        }
    }

    @Test
    fun anUnreachableServerIsReportedWithoutLeakingTheAddress() {
        val port = TestWebDavServer().use { it.url.port } // closed afterwards: nothing listens any more
        val report =
            WebDavProbe(
                okhttp3.HttpUrl
                    .Builder()
                    .scheme("http")
                    .host("127.0.0.1")
                    .port(port)
                    .build(),
                "u",
                "secret-pw",
            ).run()
        assertEquals(ProbeVerdict.UNREACHABLE, report.verdict)
        val printed = report.checks.joinToString("\n") { "${it.title} ${it.detail}" }
        assertFalse("127.0.0.1" in printed || "secret-pw" in printed || port.toString() in printed, printed)
    }
}
