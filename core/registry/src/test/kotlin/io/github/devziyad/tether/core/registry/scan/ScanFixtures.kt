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

    /** Runner profile in the shape the registry ships (a synthetic copy used as the contract in tests). */
    const val PEANUTS_RUNNER =
        """{"runnerId":"peanuts-native","name":"Peanuts Native","format":"peanuts-native",
        "unit":{"key":"{id|lower}","name":"Switch title {id|lower}",
          "identity":[{"type":"switchTitleId","value":"{id}"}]},
        "rules":[
          {"match":"^(?<id>[0-9A-Fa-f]{16})(\\.work|_device\\.work)/","as":"ignore"},
          {"match":"^(?<id>[0-9A-Fa-f]{16})\\.lock$","as":"lock","effect":"warn","meaning":"example meaning"},
          {"match":"^(?<id>[0-9A-Fa-f]{16})_device/","as":"save","include":"{id}_device/**"},
          {"match":"^(?<id>[0-9A-Fa-f]{16})/","as":"save","include":"{id}/**"}]}"""

    const val RETROARCH_RUNNER =
        """{"runnerId":"retroarch","name":"RetroArch","needs":["roms"],
        "unit":{"key":"{dir}{base}","name":"{base}",
          "identity":[{"type":"romSha1","romWithBasename":"{base}"}]},
        "rules":[
          {"match":"(^|/)\\.","as":"ignore"},
          {"match":"(?i)\\.state\\d*(\\.auto)?(\\.png)?$","as":"ignore"},
          {"match":"^(?<dir>[^/]+/)?(?<base>[^/]+?)(\\.[^./]*)?$","as":"save"}]}"""

    fun catalogWith(
        runners: List<String>,
        vararg profiles: String,
    ): RegistryCatalog =
        RegistryCatalog
            .parse(
                """{"schemaVersion":1,"version":"t","runners":[${runners.joinToString(",")}],""" +
                    """"games":[${profiles.joinToString(",")}]}""",
            ).catalog

    fun runner(json: String): CompiledRunner = catalogWith(listOf(json)).runners.single()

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
