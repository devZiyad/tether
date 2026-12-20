// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The outcome of checking a server address typed by the user. */
public sealed interface ServerUrlCheck {
    /** [url] is acceptable; it has no credentials, query or fragment. */
    public data class Ok(
        val url: HttpUrl,
    ) : ServerUrlCheck

    /** [reason] is a short sentence meant for the user. It never repeats the address. */
    public data class Rejected(
        val reason: String,
    ) : ServerUrlCheck
}

/**
 * Which server addresses Tether will talk to. `https://` is always allowed. Plain `http://` is allowed only for
 * private addresses, because credentials and saves would otherwise cross the internet in the clear:
 * IPv4 `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`; IPv6 `fc00::/7` and `fe80::/10`; and `*.local` names.
 */
public object ServerUrlPolicy {
    private const val HTTP = "http"
    private const val HTTPS = "https"
    private const val IPV4_PARTS = 4
    private const val OCTET_MAX = 255
    private const val HEX = 16
    private const val B10 = 10
    private const val B172 = 172
    private const val B172_LOW = 16
    private const val B172_HIGH = 31
    private const val B192 = 192
    private const val B168 = 168
    private const val ULA_MASK = 0xFE00
    private const val ULA_PREFIX = 0xFC00
    private const val LINK_LOCAL_MASK = 0xFFC0
    private const val LINK_LOCAL_PREFIX = 0xFE80

    public fun check(input: String): ServerUrlCheck {
        val url = input.trim().toHttpUrlOrNull()
        val problem =
            when {
                url == null -> "That is not a valid web address. Start it with https:// (or http:// at home)."
                url.username.isNotEmpty() || url.password.isNotEmpty() ->
                    "Do not put the user name or password in the address; enter them in the fields below."
                url.query != null || url.fragment != null -> "Leave out everything after the folder path (no ? or #)."
                url.scheme == HTTPS -> null
                url.scheme == HTTP && isPrivateHost(url.host) -> null
                else -> "Plain http:// is only allowed for devices on your own network. Use https:// for this server."
            }
        return if (problem == null &&
            url != null
        ) {
            ServerUrlCheck.Ok(url)
        } else {
            ServerUrlCheck.Rejected(problem.orEmpty())
        }
    }

    /** True for the private ranges listed on [ServerUrlPolicy]. [host] is as OkHttp canonicalises it. */
    public fun isPrivateHost(host: String): Boolean {
        val h = host.trimEnd('.').lowercase()
        return when {
            ':' in h -> isPrivateIpv6(h)
            h.isNotEmpty() && h.all { it.isDigit() || it == '.' } -> isPrivateIpv4(h)
            else -> h.endsWith(".local") && h.length > ".local".length
        }
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        val octets = parts.mapNotNull { p -> p.toIntOrNull()?.takeIf { it in 0..OCTET_MAX } }
        if (parts.size != IPV4_PARTS || octets.size != IPV4_PARTS) return false
        val (a, b) = octets
        return a == B10 || (a == B172 && b in B172_LOW..B172_HIGH) || (a == B192 && b == B168)
    }

    private fun isPrivateIpv6(host: String): Boolean {
        val first = host.substringBefore(':').toIntOrNull(HEX) ?: return false
        return (first and ULA_MASK) == ULA_PREFIX || (first and LINK_LOCAL_MASK) == LINK_LOCAL_PREFIX
    }
}
