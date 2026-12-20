// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.steam

import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.dragonbra.javasteam.enums.ERemoteStoragePlatform
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_GetAppFileChangelist_Request
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.SteamAuthentication
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.util.Utils
import org.junit.Test
import org.junit.runner.RunWith
import java.util.EnumSet
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * SPIKE 3.0 (offline): JavaSteam loads on Android and its protobuf runtime works. It never connects to Steam: nothing
 * here opens a socket, and no account or credential is involved.
 */
@RunWith(AndroidJUnit4::class)
class SteamSpikeSmokeTest {
    @Test
    fun theClientAndItsHandlersAreCreatedWithoutConnecting() {
        val client = SteamClient()
        assertFalse(client.isConnected)
        assertNotNull(client.getHandler(SteamUser::class.java))
        assertNotNull(client.getHandler(SteamCloud::class.java))
        assertNotNull(client.getHandler(SteamApps::class.java))
        assertNotNull(client.getHandler(SteamUnifiedMessages::class.java))
        SteamAuthentication(client)
        assertFalse(client.isConnected)
    }

    @Test
    fun theLibraryRecognisesAndroid() {
        val os = Utils.getOSType().name
        assertTrue(os.startsWith("Android"), "OS type was $os")
        val details = AuthSessionDetails()
        assertTrue(!details.deviceFriendlyName.isNullOrBlank())
    }

    @Test
    fun theProtobufRuntimeRoundTripsOnThisDevice() {
        val request =
            CCloud_GetAppFileChangelist_Request
                .newBuilder()
                .setAppid(1)
                .setSyncedChangeNumber(42)
                .build()
        val parsed = CCloud_GetAppFileChangelist_Request.parseFrom(request.toByteArray())
        assertEquals(1, parsed.appid)
        assertEquals(42L, parsed.syncedChangeNumber)
    }

    @Test
    fun platformFlagsCombineAsABitmask() {
        val flags = EnumSet.of(ERemoteStoragePlatform.Windows, ERemoteStoragePlatform.Linux)
        assertEquals(1 or 8, ERemoteStoragePlatform.code(flags))
        assertTrue(ERemoteStoragePlatform.from(-1).containsAll(ERemoteStoragePlatform.entries.filter { it.code() > 0 }))
    }
}
