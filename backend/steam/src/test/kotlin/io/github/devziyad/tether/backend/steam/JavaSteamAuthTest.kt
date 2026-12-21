// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.test.assertEquals

// Made-up tokens: the header and signature are filler, and the id is not a real account.
class JavaSteamAuthTest {
    private val auth = JavaSteamAuth()

    private fun token(payloadJson: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val payload = encoder.encodeToString(payloadJson.toByteArray())
        return "eyJhbGciOiJub25lIn0.$payload.c2ln"
    }

    @Test
    fun everySignInAsksForAPersistentSession() {
        // JavaSteam's default is a temporary session that Steam stops accepting after minutes (real phone, 2026-12-20).
        assertEquals(true, auth.newDetails().persistentSession)
    }

    @Test
    fun theSteamIdIsTheSubClaimOfTheToken() {
        assertEquals(
            76561190000000001L,
            auth.steamIdOf(token("""{"iss":"x","sub":"76561190000000001","aud":["client"]}""")),
        )
    }

    @Test
    fun aTokenWithoutASubClaimGivesZeroNotAnError() {
        assertEquals(0L, auth.steamIdOf(token("""{"iss":"x"}""")))
    }

    @Test
    fun somethingThatIsNotATokenGivesZero() {
        assertEquals(0L, auth.steamIdOf("not-a-token"))
    }

    @Test
    fun payloadsOfEveryPaddingLengthAreRead() {
        for (extra in 0..3) {
            val json = """{"sub":"76561190000000002","pad":"${"x".repeat(extra)}"}"""
            assertEquals(76561190000000002L, auth.steamIdOf(token(json)), "padding case $extra")
        }
    }
}
