// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The real guard and probe over made-up usage events.
@RunWith(AndroidJUnit4::class)
class SaveGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private lateinit var fake: FakeGuard

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "save-guard-test").also { it.deleteRecursively() }
        fake = FakeGuard(dir)
        context
            .getSharedPreferences("newer_saves", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        context
            .getSharedPreferences("newer_saves", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private suspend fun mayBeOpen(runner: String? = FakeGuard.RUNNER) = fake.guard.mayBeOpen("example-game", runner)

    @Test
    fun aGameLeftInTheBackgroundMayBeOpen() =
        runBlocking<Unit> {
            assertFalse(mayBeOpen(), "never opened since the device started")
            fake.opened()
            assertTrue(mayBeOpen())
        }

    @Test
    fun whatTetherCannotSeeMayBeOpen() =
        runBlocking<Unit> {
            assertTrue(mayBeOpen("manual"), "a hand-added game")
            assertTrue(mayBeOpen("runner-without-packages"))
            assertTrue(mayBeOpen(null))
            fake.usageAccess = false
            assertTrue(mayBeOpen(), "no usage access")
        }

    @Test
    fun theUsersWordCountsForOneActionAndUntilTheGameIsOpenedAgain() =
        runBlocking<Unit> {
            fake.opened()
            fake.guard.closed(setOf("example-game")) {
                assertFalse(mayBeOpen())
                assertFalse(mayBeOpen("manual"))
                assertTrue(fake.guard.mayBeOpen("another-game", FakeGuard.RUNNER))
                fake.opened()
                assertTrue(mayBeOpen())
            }
            assertTrue(mayBeOpen("manual"))
        }

    @Test
    fun eachNewerSaveIsToldOnceAndOneNotificationPerGameStaysUntilNothingWaits() {
        val said = ArrayList<String>()

        fun waiting() = WaitingSaves(context, { id, name -> said += "show $id $name" }, { said += "cancel $it" })
        val saves = waiting()
        assertTrue(saves.waiting("example-game", "Example", "your server", "head-1"))
        assertFalse(waiting().waiting("example-game", "Example", "your server", "head-1"), "not again after a restart")
        assertTrue(saves.waiting("example-game", "Example", "Steam Cloud", "7"))
        saves.settled("example-game", "your server")
        assertTrue(said.none { it.startsWith("cancel") }, "Steam Cloud's save still waits")
        saves.settled("example-game", "Steam Cloud")
        assertTrue(said.last() == "cancel example-game")
        assertTrue(saves.waiting("example-game", "Example", "your server", "head-2"))
        assertTrue(said.count { it == "show example-game Example" } == 3)
    }
}
