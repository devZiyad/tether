// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FolderPolicyTest {
    private val android10 = FolderPolicy.API_ANDROID_10
    private val android11 = FolderPolicy.API_ANDROID_11
    private val android14 = 34

    private fun id(text: String) = requireNotNull(TreeDocumentId.parse(text)) { text }

    @Test
    fun parsesVolumeAndPath() {
        assertEquals(TreeDocumentId("primary", "Android/media/com.x/save"), id("primary:Android/media/com.x/save/"))
        assertEquals(TreeDocumentId("1A2B-3C4D", "Games"), id("1A2B-3C4D:Games"))
        assertEquals(TreeDocumentId("primary", "a/b"), id("primary://a///b//"))
        assertTrue(id("primary:").isVolumeRoot)
        assertNull(TreeDocumentId.parse("no-colon"))
        assertNull(TreeDocumentId.parse(":x"))
    }

    @Test
    fun androidDataAndObbAreAllowedOnApi29ButBlockedFromApi30() {
        for (path in listOf("primary:Android/data", "primary:Android/data/com.x/files", "primary:Android/obb/com.x")) {
            assertEquals(FolderLevel.OK, FolderPolicy.assess(android10, id(path)).level, path)
            assertEquals(FolderLevel.BLOCKED, FolderPolicy.assess(android11, id(path)).level, path)
            assertEquals(FolderLevel.BLOCKED, FolderPolicy.assess(android14, id(path)).level, path)
        }
    }

    @Test
    fun androidMediaIsAlwaysFine() {
        for (sdk in listOf(android10, android11, android14)) {
            assertEquals(FolderLevel.OK, FolderPolicy.assess(sdk, id("primary:Android/media/com.x/save")).level)
        }
    }

    @Test
    fun lookalikePrefixesAreNotRestricted() {
        assertEquals(FolderLevel.OK, FolderPolicy.assess(android14, id("primary:Android/database")).level)
        assertEquals(FolderLevel.OK, FolderPolicy.assess(android14, id("primary:Android/dataX/save")).level)
        assertEquals(FolderLevel.OK, FolderPolicy.assess(android14, id("primary:MyAndroid/data")).level)
    }

    @Test
    fun volumeRootIsAWarningOnApi29AndBlockedFromApi30() {
        assertEquals(FolderLevel.WARN, FolderPolicy.assess(android10, id("primary:")).level)
        assertEquals(FolderLevel.BLOCKED, FolderPolicy.assess(android11, id("primary:")).level)
        assertEquals(FolderLevel.WARN, FolderPolicy.assess(android10, id("1A2B-3C4D:")).level)
    }

    @Test
    fun downloadFolderIsBlockedFromApi30ButSubfoldersAreFine() {
        assertEquals(FolderLevel.OK, FolderPolicy.assess(android10, id("primary:Download")).level)
        assertEquals(FolderLevel.BLOCKED, FolderPolicy.assess(android11, id("primary:Download")).level)
        assertEquals(FolderLevel.OK, FolderPolicy.assess(android11, id("primary:Download/Saves")).level)
    }

    @Test
    fun blockedAndWarnResultsExplainThemselves() {
        assertNotNull(FolderPolicy.assess(android11, id("primary:Android/data")).message)
        assertNotNull(FolderPolicy.assess(android10, id("primary:")).message)
        assertNull(FolderPolicy.assess(android11, id("primary:Games")).message)
    }

    @Test
    fun persistedPermissionLimitDependsOnAndroidVersion() {
        assertEquals(128, FolderPolicy.persistedPermissionLimit(android10))
        assertEquals(512, FolderPolicy.persistedPermissionLimit(android11))
    }
}
