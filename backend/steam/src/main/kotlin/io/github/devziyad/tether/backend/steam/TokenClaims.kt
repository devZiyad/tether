// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import java.util.Base64

/**
 * The non-secret timing and audience claims of a Steam token (a JWT), for debug notes only: when it was issued, when it
 * expires and who it is for. Never the account id (`sub`) and never the token text.
 */
internal object TokenClaims {
    fun describe(
        token: String,
        nowSeconds: Long = System.currentTimeMillis() / MILLIS,
    ): String {
        val json = payload(token) ?: return "not a JWT"
        val issued = number(json, "iat")
        val expires = number(json, "exp")
        val audience =
            Regex("\"aud\"\\s*:\\s*\\[([^\\]]*)]")
                .find(json)
                ?.groupValues
                ?.get(1)
                ?.replace("\"", "")
        val age = issued?.let { "${nowSeconds - it}s ago" } ?: "unknown"
        val left = expires?.let { "${it - nowSeconds}s left" } ?: "no expiry claim"
        return "issued $age, $left, audience [${audience ?: "none"}]"
    }

    /** True if the token's audience includes `renew`: Steam may then issue a fresh refresh token for it. */
    fun allowsRenewal(token: String): Boolean {
        val audience = payload(token)?.let { Regex("\"aud\"\\s*:\\s*\\[([^\\]]*)]").find(it)?.groupValues?.get(1) }
        return audience?.split(',')?.any { it.trim().trim('"') == "renew" } ?: false
    }

    /**
     * The token's own id, if its `jti` claim is a plain decimal number. Anything else gives null, and the one real
     * Steam token checked (2026-12-21) was such a case: its `jti` has three `_`-separated parts. So this is null in
     * practice and nothing is revoked (see [TokenRevoker]). A guess at how that form maps to Steam's token id could
     * name another sign-in, so none is made.
     */
    fun tokenId(token: String): Long? =
        payload(token)?.let {
            Regex("\"jti\"\\s*:\\s*\"(\\d{1,18})\"")
                .find(it)
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull()
        }

    /**
     * What the token's `jti` claim looks like, for the debug log only: never its value. Tells a missing claim, a plain
     * decimal number and any other form (with its length and how many `_`-separated parts it has) apart.
     */
    fun jtiShape(token: String): String {
        val value = payload(token)?.let { Regex("\"jti\"\\s*:\\s*\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        return when {
            value == null -> "no jti claim"
            value.matches(Regex("\\d{1,18}")) -> "decimal, ${value.length} digits"
            else -> "other, ${value.length} chars, ${value.split('_').size} part(s)"
        }
    }

    private fun number(
        json: String,
        name: String,
    ): Long? =
        Regex("\"$name\"\\s*:\\s*(\\d+)")
            .find(json)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()

    private fun payload(token: String): String? {
        val part = token.split('.').getOrNull(1) ?: return null
        return runCatching {
            String(Base64.getUrlDecoder().decode(part.padEnd((part.length + BLOCK - 1) / BLOCK * BLOCK, '=')))
        }.getOrNull()
    }

    private const val MILLIS = 1000L
    private const val BLOCK = 4
}
