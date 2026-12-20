// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Synthetic; no real server.
class ServerTesterTest {
    private val tester = ServerTester { 42L }

    private fun run(backend: Backend) = runBlocking { tester.test(backend, "Example handheld") }

    private fun fresh() = InMemoryBackend(InMemoryRemote(), "me")

    @Test
    fun aWorkingServerPassesAllThreeStepsAndListsTheDevices() {
        val remote = InMemoryRemote()
        runBlocking { InMemoryBackend(remote, "other").putOwnDevice(DeviceRecord("other", "Phone", 1)) }
        val result = run(InMemoryBackend(remote, "me"))
        assertTrue(result.ok, result.toString())
        assertEquals(listOf("Sign in", "Write access", "Read back"), result.steps.map { it.title })
        assertEquals(setOf("me", "other"), result.devices.map { it.deviceId }.toSet())
        assertEquals("Example handheld", result.devices.first { it.deviceId == "me" }.name)
    }

    @Test
    fun aRefusedLoginStopsAtTheFirstStepWithAPlainMessage() {
        val refusing =
            object : Backend by fresh() {
                override suspend fun listGames(): List<GameKey> = throw BackendAuthException("HTTP 401 for secret-host")
            }
        val result = run(refusing)
        assertFalse(result.ok)
        assertEquals(1, result.steps.size)
        val detail = result.steps.single().detail
        assertTrue("user name or password" in detail)
        assertTrue("401" !in detail && "secret-host" !in detail)
    }

    @Test
    fun aServerThatCannotBeReachedStopsAtTheFirstStep() {
        val down =
            object : Backend by fresh() {
                override suspend fun listGames(): List<GameKey> = throw IOException("Connection failed")
            }
        val result = run(down)
        assertEquals(listOf(false), result.steps.map { it.ok })
        assertEquals("Connection failed", result.steps.single().detail)
    }

    @Test
    fun aReadOnlyAccountFailsAtWriteAccessAfterSigningIn() {
        val readOnly =
            object : Backend by fresh() {
                override suspend fun putOwnDevice(record: DeviceRecord) = throw IOException("HTTP 403")
            }
        val result = run(readOnly)
        assertEquals(listOf(true, false), result.steps.map { it.ok })
        assertEquals("Write access", result.steps.last().title)
    }

    @Test
    fun aServerThatDoesNotShowWhatWasWrittenFailsTheReadBack() {
        val lossy =
            object : Backend by fresh() {
                override suspend fun listDevices(): List<DeviceRecord> = emptyList()
            }
        val result = run(lossy)
        assertEquals(listOf(true, true, false), result.steps.map { it.ok })
    }
}
