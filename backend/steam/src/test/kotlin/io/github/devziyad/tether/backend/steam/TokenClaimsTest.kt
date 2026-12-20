// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse

// A synthetic token: the claims are made up, nothing here is a real token or account.
class TokenClaimsTest {
    private fun token(payload: String) =
        "x." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray()) + ".y"

    @Test
    fun describesTimingAndAudienceButNeverTheSubject() {
        val text =
            TokenClaims.describe(
                token("""{"sub":"76561190000000000","aud":["client","web"],"iat":1000,"exp":1600}"""),
                nowSeconds = 1100,
            )
        assertEquals("issued 100s ago, 500s left, audience [client,web]", text)
        assertFalse("7656" in text)
    }

    @Test
    fun aTokenWithoutClaimsIsDescribedAsSuch() {
        assertEquals("not a JWT", TokenClaims.describe("plain"))
        assertEquals("issued unknown, no expiry claim, audience [none]", TokenClaims.describe(token("{}"), 5))
    }
}
