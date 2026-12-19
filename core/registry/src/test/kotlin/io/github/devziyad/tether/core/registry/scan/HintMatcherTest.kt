// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.registry.scan.ScanFixtures.catalog
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.files
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.loc
import io.github.devziyad.tether.core.registry.scan.ScanFixtures.profile
import kotlin.test.Test
import kotlin.test.assertEquals

class HintMatcherTest {
    private val hint = "Android/media/com.example.port/save/"
    private val catalog =
        catalog(
            profile("port", "", loc("com.example.port", "fmt-port", hint = hint, files = "\"*.sav\"")),
            profile("ra", "", loc("retroarch", "fmt-ra", hint = "saves/<rom-basename>.srm", files = "\"*.srm\"")),
            profile("tpl", "", loc("com.example.tpl", "fmt-t", hint = "Android/media/<pkg>/x", files = "\"*\"")),
        )

    @Test
    fun folderEqualToTheHintMatches() {
        val r = HintMatcher.scan("Android/media/com.example.port/save", files("slot1.sav", "other.txt"), catalog)
        val g = r.single()
        assertEquals(MatchKind.PATH_HINT, g.matchedBy)
        assertEquals("", g.location.rootPath)
        assertEquals("fmt-port", g.location.format)
        assertEquals("com.example.port", g.location.runner)
        assertEquals(listOf("*.sav"), g.location.patterns)
    }

    @Test
    fun trailingAndDuplicateSlashesDoNotMatter() {
        assertEquals(1, HintMatcher.scan("/Android//media/com.example.port/save/", files("a.sav"), catalog).size)
    }

    @Test
    fun hintInsideTheGrantedFolderBecomesTheLocationRoot() {
        val r = HintMatcher.scan("Android/media", files("com.example.port/save/a.sav", "x/y"), catalog)
        assertEquals("com.example.port/save", r.single().location.rootPath)
    }

    @Test
    fun wholeVolumeGrantOnApi29StillWorks() {
        val r = HintMatcher.scan("", files("Android/media/com.example.port/save/a.sav"), catalog)
        assertEquals("Android/media/com.example.port/save", r.single().location.rootPath)
    }

    @Test
    fun noMatchingFilesMeansNoMatch() {
        assertEquals(emptyList(), HintMatcher.scan("Android/media/com.example.port/save", files("readme.txt"), catalog))
        assertEquals(emptyList(), HintMatcher.scan("Android/media", files("com.example.port/save/readme.txt"), catalog))
    }

    @Test
    fun unrelatedOrDeeperFoldersDoNotMatch() {
        assertEquals(emptyList(), HintMatcher.scan("Documents", files("a.sav"), catalog))
        assertEquals(emptyList(), HintMatcher.scan("Android/media/com.example.port/save/sub", files("a.sav"), catalog))
    }

    @Test
    fun retroArchAndPlaceholderHintsAreNeverMatchedByPath() {
        assertEquals(emptyList(), HintMatcher.scan("saves", files("x.srm"), catalog))
        assertEquals(emptyList(), HintMatcher.scan("Android/media/<pkg>/x", files("a"), catalog))
    }
}

class LocationStatsTest {
    @Test
    fun countsOnlyMatchingFilesUnderTheRoot() {
        val files =
            listOf(
                io.github.devziyad.tether.core.model
                    .SaveFile("sub/a.sav", 10, 5),
                io.github.devziyad.tether.core.model
                    .SaveFile("sub/b.sav", 20, 9),
                io.github.devziyad.tether.core.model
                    .SaveFile("sub/c.txt", 99, 99),
                io.github.devziyad.tether.core.model
                    .SaveFile("other/d.sav", 77, 77),
            )
        assertEquals(LocationStats(30, 2, 9), LocationStats.of(files, "sub", listOf("*.sav")))
        assertEquals(LocationStats(0, 0, null), LocationStats.of(files, "none", listOf("*")))
        assertEquals(LocationStats(206, 4, 99), LocationStats.of(files, "", listOf("**")))
    }
}
