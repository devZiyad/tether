// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NearMatchesTest {
    // Synthetic example mapping, not a real game's.
    private val mapping = CloudMapping("%Example%Studio/Game/", listOf("user?.dat"))

    @Test
    fun aDuplicateNameThatWouldMatchIsReported() {
        val found = NearMatches.find(listOf("user1.dat", "user1 (1).dat"), mapping)
        assertEquals(listOf(NearMatch("user1 (1).dat", "user1.dat")), found)
    }

    @Test
    fun aFileThatAlreadyMatchesIsNeverReported() {
        assertTrue(NearMatches.find(listOf("user1.dat", "user2.dat"), mapping).isEmpty())
    }

    @Test
    fun aNameThatWouldNotMatchEvenWithoutTheSuffixIsLeftAlone() {
        // "other (1).dat" becomes "other.dat", which the pattern does not cover.
        assertTrue(NearMatches.find(listOf("other (1).dat", "notes.txt", "user12 (1).dat"), mapping).isEmpty())
    }

    @Test
    fun severalSuffixNumbersAreReportedInPathOrder() {
        val found = NearMatches.find(listOf("user2 (3).dat", "user1 (12).dat"), mapping)
        assertEquals(listOf("user1 (12).dat", "user2 (3).dat"), found.map { it.path })
        assertEquals(listOf("user1.dat", "user2.dat"), found.map { it.looksLike })
    }

    @Test
    fun aSubfolderIsKeptWhenThePatternReachesIt() {
        val nested = CloudMapping("%Example%Studio/Game/", listOf("saves/slot?.sav"))
        val found = NearMatches.find(listOf("saves/slot1 (1).sav", "slot1 (1).sav"), nested)
        assertEquals(listOf(NearMatch("saves/slot1 (1).sav", "saves/slot1.sav")), found)
    }

    @Test
    fun aNameThatIsOnlyTheSuffixIsIgnored() {
        assertTrue(NearMatches.find(listOf("(1).dat", " (2).dat"), CloudMapping("%X%", listOf("*.dat"))).isEmpty())
    }

    @Test
    fun theWarningNamesTheFileAndSaysWhatToDo() {
        assertEquals(null, NearMatches.warning(emptyList()))
        val text = NearMatches.warning(listOf(NearMatch("user1 (1).dat", "user1.dat")))
        assertTrue(text != null && "user1 (1).dat" in text && "user1.dat" in text && "Replace" in text)
    }

    @Test
    fun anUnsafePathIsNeverReported() {
        assertTrue(NearMatches.find(listOf("../user1 (1).dat", "/user1 (1).dat"), mapping).isEmpty())
    }
}
