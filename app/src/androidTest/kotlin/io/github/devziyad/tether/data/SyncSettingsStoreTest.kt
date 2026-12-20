// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.devziyad.tether.core.sync.SecretCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.crypto.KeyGenerator
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Made-up credentials. This test uses the real Android Keystore and the app's own DataStore file, so it must only
// run on an emulator (it clears the sync settings when it finishes).
@RunWith(AndroidJUnit4::class)
class SyncSettingsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val secretUser = "example-user-7f3a"
    private val secretPassword = "example-password-9c1e-NOT-REAL"

    private fun store(cipher: SecretCipher = SecretCipher { KeystoreKey.get() }) =
        SyncSettingsStore(context, cipher) { "device-1" }

    @Before
    fun before() = runBlocking { store().clear() }

    @After
    fun after() = runBlocking { store().clear() }

    @Test
    fun savedSettingsRoundTripThroughTheKeystore() =
        runBlocking {
            val s = store()
            s.save("http://192.168.1.5:8090/", secretUser, secretPassword, "Example handheld")
            val config = assertNotNull(s.load())
            assertEquals("http://192.168.1.5:8090/", config.url)
            assertEquals(secretUser, config.user)
            assertEquals(secretPassword, config.password)
            assertEquals("device-1", config.deviceId)
            assertEquals("Example handheld", config.deviceName)
            val view = s.view.first()
            assertEquals(secretUser, view.user)
            assertTrue(view.hasPassword)
            assertFalse(view.credentialsUnreadable)
        }

    @Test
    fun neitherTheUserNorThePasswordIsWrittenInPlainText() =
        runBlocking {
            store().save("https://example.org/dav", secretUser, secretPassword, "Example handheld")
            val file = File(context.filesDir, "datastore/sync_settings.preferences_pb")
            assertTrue(file.exists())
            val raw = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse(secretUser in raw, "user name must not be stored in plain text")
            assertFalse(secretPassword in raw, "password must not be stored in plain text")
            assertTrue("https://example.org/dav" in raw, "the address is not secret")
        }

    @Test
    fun theToStringOfTheConfigNeverShowsTheCredentials() =
        runBlocking {
            store().save("https://example.org/dav", secretUser, secretPassword, "Example handheld")
            val text = assertNotNull(store().load()).toString()
            assertFalse(secretUser in text || secretPassword in text || "example.org" in text, text)
        }

    @Test
    fun savingWithoutAPasswordKeepsTheSavedOne() =
        runBlocking {
            val s = store()
            s.save("https://example.org/a", secretUser, secretPassword, "One")
            s.save("https://example.org/b", secretUser, null, "Two")
            val config = assertNotNull(s.load())
            assertEquals("https://example.org/b", config.url)
            assertEquals(secretPassword, config.password)
            assertEquals("Two", config.deviceName)
        }

    @Test
    fun aLostKeyIsReportedNotCrashedOn() =
        runBlocking {
            store().save("https://example.org/dav", secretUser, secretPassword, "Example handheld")
            val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val lost = store(SecretCipher { otherKey })
            assertNull(lost.load())
            val view = lost.view.first()
            assertTrue(view.credentialsUnreadable)
            assertEquals("", view.user)
            assertFalse(view.hasPassword)
        }

    @Test
    fun clearForgetsTheServerAndLogin() =
        runBlocking {
            val s = store()
            s.save("https://example.org/dav", secretUser, secretPassword, "Example handheld")
            s.clear()
            assertNull(s.load())
            assertEquals("", s.view.first().url)
        }
}
