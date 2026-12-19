// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

// Synthetic registry documents. Every hash, title ID and game below is fake and exists only for tests.
internal object Fixtures {
    const val SHA_A = "0123456789abcdef0123456789abcdef01234567"
    const val SHA_B = "fedcba9876543210fedcba9876543210fedcba98"
    const val TITLE_A = "0123456789abcdef"

    fun game(
        id: String,
        sha: String? = null,
        title: String? = null,
        runner: String = "com.example.$id",
    ): String {
        val ids =
            listOfNotNull(
                sha?.let { "\"romSha1\":[\"$it\"]" },
                title?.let { "\"switchTitleId\":\"$it\"" },
            ).joinToString(",")
        val location =
            """{"runner":"$runner","format":"fmt-$id","hint":"Android/media/$runner/save/","files":["*.sav"]}"""
        return """{"gameId":"$id","name":"Game $id (synthetic)","identities":{$ids},"locations":[$location]}"""
    }

    fun doc(
        vararg games: String,
        version: String = "test-1",
        schemaVersion: Int = 1,
    ) = """{"schemaVersion":$schemaVersion,"version":"$version","games":[${games.joinToString(",")}]}"""
}
