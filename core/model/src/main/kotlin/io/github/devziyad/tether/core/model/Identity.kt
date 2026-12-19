// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

/** Ways to recognise a game (SPEC section 2). */
public enum class IdentityType {
    ROM_SHA1,
    STEAM_APP_ID,
    SWITCH_TITLE_ID,
    PACKAGE_NAME,
    PORT_ID,
}

/**
 * One identity of a game. Values are stored normalised (see [Identity.of]) so lookups can use plain equality:
 * SHA-1 hashes and Switch title IDs are lower-case hex.
 */
public data class Identity(
    val type: IdentityType,
    val value: String,
) {
    public companion object {
        private val SHA1 = Regex("^[0-9a-fA-F]{40}$")
        private val TITLE_ID = Regex("^[0-9a-fA-F]{16}$")

        /** Creates a normalised identity, or throws [IllegalArgumentException] if [value] is malformed. */
        public fun of(
            type: IdentityType,
            value: String,
        ): Identity {
            val v = value.trim()
            return when (type) {
                IdentityType.ROM_SHA1 -> {
                    require(SHA1.matches(v)) { "Malformed SHA-1: $value" }
                    Identity(type, v.lowercase())
                }
                IdentityType.SWITCH_TITLE_ID -> {
                    require(TITLE_ID.matches(v)) { "Malformed Switch title ID: $value" }
                    Identity(type, v.lowercase())
                }
                IdentityType.STEAM_APP_ID -> {
                    require(v.toLongOrNull()?.let { it > 0 } == true) { "Malformed Steam appId: $value" }
                    Identity(type, v)
                }
                IdentityType.PACKAGE_NAME,
                IdentityType.PORT_ID,
                -> {
                    require(v.isNotEmpty()) { "Empty ${type.name}" }
                    Identity(type, v)
                }
            }
        }

        /** True if [value] is a 16-digit hex string, i.e. looks like a Switch title ID. */
        public fun isSwitchTitleId(value: String): Boolean = TITLE_ID.matches(value)
    }
}
