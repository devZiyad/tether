// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.RegistryCatalog

// Everything here is synthetic: fake hashes, fake title IDs, fake package names.
internal object ScanFixtures {
    const val SHA_ALPHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    const val SHA_GAMMA = "cccccccccccccccccccccccccccccccccccccccc"
    const val TITLE_KNOWN = "0123456789abcdef"
    const val TITLE_UNKNOWN = "fedcba9876543210"

    fun files(vararg paths: String) = paths.map { SaveFile(it, 10, 1) }

    fun catalog(vararg profiles: String): RegistryCatalog =
        RegistryCatalog
            .parse(
                """{"schemaVersion":1,"version":"t","games":[${profiles.joinToString(",")}]}""",
            ).catalog

    fun profile(
        id: String,
        identities: String = "",
        locations: String,
    ) = """{"gameId":"$id","name":"Profile $id (synthetic)","identities":{$identities},"locations":[$locations]}"""

    fun loc(
        runner: String,
        format: String,
        hint: String? = null,
        files: String = "\"*\"",
        core: String? = null,
    ) = buildString {
        append("""{"runner":"$runner","format":"$format","files":[$files]""")
        if (hint != null) append(""","hint":"$hint"""")
        if (core != null) append(""","core":"$core"""")
        append("}")
    }
}
