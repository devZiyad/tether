// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A made-up cloud that has the same shape as a real one: one root, a save slot, a version-stamped copy, a shared file.
class CloudLinkCheckTest {
    private val root = "%ExampleRoot%Example Studio/Example Game/"

    private fun file(
        path: String,
        r: String = root,
    ) = CloudFile(r, path, "00", 1, 1, -1)

    private val listing =
        CloudListing(
            2,
            listOf(file("shared.dat"), file("user1.dat"), file("user1_1.5.1.dat")),
        )

    @Test
    fun theSaveSlotIsSyncedAndTheOtherFilesAreNamedAsNeverTouched() {
        val check = CloudLinkCheck.check(root, listOf("user?.dat"), listing)
        assertEquals(listOf("user1.dat"), check.willSync)
        assertEquals(listOf(root + "shared.dat", root + "user1_1.5.1.dat"), check.neverTouched)
        assertTrue(check.canSave)
        assertTrue(check.issues.isEmpty(), "${check.issues}")
    }

    @Test
    fun neverTouchedFilesAreShownRelativeToTheFolderWhenTheyShareIt() {
        val elsewhere = "%ExampleRoot%Other Studio/"
        val cloud = CloudListing(2, listOf(file("user1.dat"), file("shared.dat"), file("x.dat", elsewhere)))
        val check = CloudLinkCheck.check(root, listOf("user?.dat"), cloud)
        assertEquals(listOf("shared.dat", elsewhere + "x.dat"), check.neverTouchedRelativeTo(root))
        // The check's own list keeps full cloud paths, which are what the sync decides on.
        assertEquals(listOf(root + "shared.dat", elsewhere + "x.dat"), check.neverTouched)
    }

    @Test
    fun aBroadPatternIsWarnedAboutWhenItTakesEveryFile() {
        val check = CloudLinkCheck.check(root, listOf("**"), listing)
        assertEquals(3, check.willSync.size)
        assertTrue(check.issues.any { it is LinkIssue.Warning && "every file" in it.text })
    }

    @Test
    fun zeroMatchesCanBeSavedButAreWarnedAbout() {
        val check = CloudLinkCheck.check(root, listOf("slot?.sav"), listing)
        assertTrue(check.willSync.isEmpty())
        assertTrue(check.canSave, "a warning, not an error")
        assertTrue(check.issues.any { it is LinkIssue.Warning && "nothing would sync" in it.text })
        assertEquals(3, check.neverTouched.size)
    }

    @Test
    fun aRootThatIsAlmostRightSaysWhereTheMatchingFilesAre() {
        val other = "%ExampleRoot%Example Studio/Other/"
        val check = CloudLinkCheck.check(other, listOf("user?.dat"), listing)
        assertTrue(check.willSync.isEmpty())
        assertTrue(check.issues.any { it.text.contains(root) }, "${check.issues}")
    }

    @Test
    fun aMalformedRootIsWarnedAboutNotSilentlyAccepted() {
        val noSlash = CloudLinkCheck.check("%ExampleRoot%Example Studio/Example Game", listOf("user?.dat"), listing)
        assertTrue(noSlash.issues.any { it is LinkIssue.Warning && "end with /" in it.text })
        val noToken = CloudLinkCheck.check("Example Studio/Example Game/", listOf("user?.dat"), listing)
        assertTrue(noToken.issues.any { it is LinkIssue.Warning && "Steam root" in it.text })
    }

    @Test
    fun anImpossibleRootOrPatternBlocksSaving() {
        assertFalse(CloudLinkCheck.check("", listOf("user?.dat"), listing).canSave)
        assertFalse(CloudLinkCheck.check("%R%a\\b/", listOf("user?.dat"), listing).canSave)
        assertFalse(CloudLinkCheck.check("%R%../x/", listOf("user?.dat"), listing).canSave)
        assertFalse(CloudLinkCheck.check(root, emptyList(), listing).canSave)
        assertFalse(CloudLinkCheck.check(root, listOf("../user1.dat"), listing).canSave)
        assertFalse(CloudLinkCheck.check(root, listOf("/user1.dat"), listing).canSave)
    }

    @Test
    fun filesUnderAnotherRootAreNeverTouchedAndNamedInFull() {
        val withOther = CloudListing(2, listing.files + file("user2.dat", "%Other%Elsewhere/"))
        val check = CloudLinkCheck.check(root, listOf("user?.dat"), withOther)
        assertEquals(listOf("user1.dat"), check.willSync)
        assertTrue("%Other%Elsewhere/user2.dat" in check.neverTouched)
    }

    @Test
    fun anIncompleteListingIsSaidSo() {
        val check = CloudLinkCheck.check(root, listOf("user?.dat"), listing.copy(complete = false))
        assertTrue(check.issues.any { it is LinkIssue.Warning && "not complete" in it.text })
    }
}
