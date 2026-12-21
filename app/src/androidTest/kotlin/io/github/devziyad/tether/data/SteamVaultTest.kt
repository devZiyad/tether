// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.backend.steam.SteamPause
import io.github.devziyad.tether.backend.steam.SteamPauseReason
import io.github.devziyad.tether.backend.steam.SteamSession
import io.github.devziyad.tether.core.data.TetherDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Made-up account and token. Uses the real Android Keystore and the app's own DataStore file, so run on the emulator
// only (it clears the Steam vault when it finishes).
@RunWith(AndroidJUnit4::class)
class SteamVaultTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: TetherDatabase
    private val session =
        SteamSession("example_account_7f3a", 76561190000000001L, "example-refresh-token-NOT-REAL", 4242L)

    private fun vault() =
        SteamVault(
            context,
            io.github.devziyad.tether.core.sync.SecretCipher {
                KeystoreKey.get()
            },
            db.steamDao(),
        )

    @Before
    fun before() {
        db = Room.inMemoryDatabaseBuilder(context, TetherDatabase::class.java).allowMainThreadQueries().build()
        runBlocking { vault().clear() }
    }

    @After
    fun after() {
        runBlocking { vault().clear() }
        db.close()
    }

    @Test
    fun aSavedSessionComesBackWithItsClientId() =
        runBlocking {
            vault().save(session)
            val back = assertNotNull(vault().load())
            assertEquals(session.accountName, back.accountName)
            assertEquals(session.steamId, back.steamId)
            assertEquals(session.refreshToken, back.refreshToken)
            assertEquals(session.clientId, back.clientId)
        }

    @Test
    fun nothingIsStoredInPlainText() =
        runBlocking {
            vault().save(session)
            val dir = File(context.filesDir, "datastore")
            val text =
                dir
                    .listFiles()
                    .orEmpty()
                    .filter {
                        it.name.startsWith("steam_vault")
                    }.joinToString { it.readText(Charsets.ISO_8859_1) }
            assertTrue(text.isNotEmpty())
            assertFalse(session.refreshToken in text)
            assertFalse(session.accountName in text)
        }

    @Test
    fun savingKeepsAnAccountRowWithoutSecrets() =
        runBlocking {
            vault().save(session)
            val row = assertNotNull(db.steamDao().account())
            assertEquals(session.steamId, row.steamId)
            assertEquals(session.accountName, row.accountName)
        }

    @Test
    fun clearForgetsTheSessionAndTheAccountRow() =
        runBlocking {
            vault().save(session)
            vault().clear()
            assertNull(vault().load())
            assertNull(db.steamDao().account())
        }

    @Test
    fun aPauseIsKeptOnDiskAndSigningOutDoesNotEndIt() =
        runBlocking {
            // Long over, so it never holds back an app that is used after the tests.
            val pause = SteamPause(SteamPauseReason.THROTTLED, 1_000L)
            vault().savePause(pause)
            vault().clear()
            assertEquals(pause, vault().pause.first())
            val file = File(context.filesDir, "datastore/steam_vault.preferences_pb")
            assertTrue(SteamPauseReason.THROTTLED.name in file.readText(Charsets.ISO_8859_1))
        }

    @Test
    fun theDisclosureIsRememberedUntilItIsAccepted() =
        runBlocking {
            assertFalse(vault().disclosureAccepted.first())
            vault().acceptDisclosure()
            assertTrue(vault().disclosureAccepted.first())
        }
}
