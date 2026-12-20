// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Example addresses only (documentation ranges and private ranges); no real server.
class ServerUrlPolicyTest {
    private fun allowed(url: String) = ServerUrlPolicy.check(url) is ServerUrlCheck.Ok

    @Test
    fun httpsIsAlwaysAllowed() {
        assertTrue(allowed("https://cloud.example.org/remote.php/dav/files/me"))
        assertTrue(allowed("https://192.168.1.5:8443/"))
        assertTrue(allowed("  https://example.org/dav  "))
    }

    @Test
    fun plainHttpIsAllowedOnPrivateIpv4Only() {
        for (ok in listOf(
            "10.0.0.1",
            "10.255.255.255",
            "172.16.0.1",
            "172.31.255.1",
            "192.168.0.10",
            "192.168.100.21",
        )) {
            assertTrue(allowed("http://$ok:8090"), ok)
        }
        for (no in listOf(
            "172.15.0.1",
            "172.32.0.1",
            "11.0.0.1",
            "192.169.0.1",
            "8.8.8.8",
            "127.0.0.1",
            "169.254.1.1",
        )) {
            assertTrue(!allowed("http://$no:8090"), no)
        }
    }

    @Test
    fun plainHttpIsAllowedOnPrivateIpv6Only() {
        for (ok in listOf(
            "[fd00::1]",
            "[fc12:3456::7]",
            "[fe80::1]",
            "[febf::1]",
        )) {
            assertTrue(allowed("http://$ok:8090"), ok)
        }
        for (no in listOf("[::1]", "[2001:db8::1]", "[fe00::1]", "[fec0::1]", "[2a00:1450::1]")) {
            assertTrue(!allowed("http://$no:8090"), no)
        }
    }

    @Test
    fun plainHttpIsAllowedForDotLocalNamesOnly() {
        assertTrue(allowed("http://nas.local/dav"))
        assertTrue(allowed("http://My-NAS.LOCAL:8090/dav"))
        for (no in listOf(
            "http://local/dav",
            "http://.local/dav",
            "http://nas.local.example.org/dav",
            "http://example.org/dav",
        )) {
            assertTrue(!allowed(no), no)
        }
    }

    @Test
    fun tricksThatLookPrivateAreNotPrivate() {
        // The host here is evil.example, not the private address in the user-info part.
        assertTrue(!allowed("http://192.168.1.1@evil.example/"))
        assertTrue(!allowed("http://192.168.1.1.evil.example/"))
        assertTrue(!allowed("http://10.0.0.1.nip.example/"))
        assertTrue(!allowed("http://localhost/"))
    }

    @Test
    fun otherSchemesAndJunkAreRejected() {
        for (bad in listOf("ftp://192.168.1.5/", "file:///etc/passwd", "192.168.1.5:8090", "", "   ", "http://")) {
            assertTrue(!allowed(bad), bad)
        }
    }

    @Test
    fun credentialsInTheAddressAreRejectedWithoutEchoingThem() {
        val r = assertIs<ServerUrlCheck.Rejected>(ServerUrlPolicy.check("https://me:secret@example.org/"))
        assertTrue("secret" !in r.reason && "example.org" !in r.reason && "me:" !in r.reason)
    }

    @Test
    fun queryAndFragmentAreRejected() {
        assertTrue(!allowed("https://example.org/dav?x=1"))
        assertTrue(!allowed("https://example.org/dav#top"))
    }

    @Test
    fun theAcceptedUrlIsNormalised() {
        val ok = assertIs<ServerUrlCheck.Ok>(ServerUrlPolicy.check(" http://192.168.100.21:8090 "))
        assertEquals("http://192.168.100.21:8090/", ok.url.toString())
    }
}
