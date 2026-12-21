// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.GameEntity
import io.github.devziyad.tether.core.data.entity.GameOrigin
import io.github.devziyad.tether.core.data.entity.LocationOrigin
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.repo.FolderRepository
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.data.RegistryManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Uses the registry that ships in the app. Package names other than the registry's are made up.
@RunWith(AndroidJUnit4::class)
class LaunchPlannerTest {
    private lateinit var db: TetherDatabase
    private lateinit var cacheDir: File
    private lateinit var planner: LaunchPlanner
    private val peanuts = "dev.nxnative.android.peanuts"

    private fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context(), TetherDatabase::class.java).allowMainThreadQueries().build()
        cacheDir = File(context().cacheDir, "launch-test").also { it.deleteRecursively() }
        val registry =
            RegistryManager(
                RegistryRepository(
                    cacheDir.toPath(),
                    { context().assets.open("registry.json") },
                    { _, _, _ -> FetchResult.Failed("offline") },
                ),
            )
        planner = LaunchPlanner(context(), db, registry)
    }

    @After
    fun tearDown() {
        db.close()
        cacheDir.deleteRecursively()
    }

    private fun request(configure: Intent.() -> Unit) = Intent(SyncThenLaunch.ACTION).apply(configure)

    private fun refused(result: PlanResult): String = assertIs<PlanResult.Refused>(result).reason

    @Test
    fun aForwardedIntentForARegistryRunnerIsAcceptedAndMadeSafe() =
        runBlocking<Unit> {
            val original =
                Intent("example.action.VIEW").apply {
                    component = ComponentName(peanuts, "$peanuts.ExampleActivity")
                    putExtra("example-extra", "kept")
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    clipData = ClipData.newRawUri("rom", Uri.parse("content://example.invalid/rom"))
                    selector = Intent("example.selector").setPackage("example.other")
                }
            val ready =
                assertIs<PlanResult.Ready>(
                    planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }),
                )

            assertEquals("peanuts-native", ready.plan.runnerId)
            assertNull(ready.plan.gameId)
            val out = ready.plan.intent
            assertEquals(peanuts, out.component?.packageName)
            assertEquals("kept", out.getStringExtra("example-extra"))
            assertEquals(0, out.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertEquals(0, out.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertTrue(out.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertNull(out.clipData)
            assertNull(out.selector)
        }

    @Test
    fun aForwardedIntentThatWouldPassOnFileAccessIsRefused() =
        runBlocking<Unit> {
            // Android turns these extras into a file grant when the activity is started, whatever flags were removed.
            val file = Uri.parse("content://example.invalid/save")
            val requests =
                mapOf(
                    "send" to Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, file),
                    "send several" to
                        Intent(Intent.ACTION_SEND_MULTIPLE)
                            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(file)),
                    "capture" to
                        Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, file),
                    "chooser" to
                        Intent(Intent.ACTION_CHOOSER).putExtra(
                            Intent.EXTRA_INTENT,
                            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, file),
                        ),
                )
            for ((name, original) in requests) {
                original.component = ComponentName(peanuts, "$peanuts.ExampleActivity")
                val result = planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) })
                assertIs<PlanResult.Refused>(result, name)
            }
        }

    private suspend fun planFor(configure: Intent.() -> Unit): PlanResult {
        val original = Intent("example.action.VIEW").setPackage(peanuts).apply(configure)
        val request = request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }
        return planner.plan(asReceivedFromAnotherApp(request, javaClass.classLoader))
    }

    @Test
    fun anIntentHiddenInTheExtrasIsRefusedWhereverItIs() =
        runBlocking<Unit> {
            val file = Uri.parse("content://example.invalid/save")
            val hidden =
                Intent("example.action.OTHER", file)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val places =
                mapOf<String, Intent.() -> Unit>(
                    "an extra" to { putExtra("example", hidden) },
                    "a bundle" to { putExtra("example", Bundle().apply { putParcelable("inner", hidden) }) },
                    "a list" to { putParcelableArrayListExtra("example", arrayListOf(hidden)) },
                    "an array" to { putExtra("example", arrayOf<Parcelable>(hidden)) },
                    "clip data" to { putExtra("example", ClipData.newIntent("example", hidden)) },
                )
            for ((name, place) in places) assertIs<PlanResult.Refused>(planFor(place), name)
        }

    @Test
    fun extrasThatCannotBeCheckedAreRefused() =
        runBlocking<Unit> {
            val original = Intent("example.action.VIEW").setPackage(peanuts).putExtra("example", OnlyInTheOtherApp())
            val request = request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }
            refused(planner.plan(asReceivedFromAnotherApp(request)))
        }

    @Test
    fun plainExtrasArePassedOnUnchanged() =
        runBlocking<Unit> {
            val result =
                planFor {
                    putExtra("text", "example.rom")
                    putExtra("texts", arrayOf("a", "b"))
                    putExtra("flag", true)
                    putExtra("numbers", intArrayOf(1, 2))
                    putExtra("address", Uri.parse("content://example.invalid/rom"))
                    putExtra("bundle", Bundle().apply { putLong("inner", 7L) })
                    putStringArrayListExtra("list", arrayListOf("c"))
                }
            val out = assertIs<PlanResult.Ready>(result).plan.intent
            assertEquals("example.rom", out.getStringExtra("text"))
            assertEquals(listOf("a", "b"), out.getStringArrayExtra("texts")?.toList())
            assertEquals(listOf(1, 2), out.getIntArrayExtra("numbers")?.toList())
            assertEquals(7L, out.getBundleExtra("bundle")?.getLong("inner"))
            assertEquals(7, out.extras?.size())
        }

    @Test
    fun everyFilePermissionFlagAndTheClipDataAreRemovedFromEveryForwardedIntent() =
        runBlocking<Unit> {
            val all =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            for (action in listOf(null, Intent.ACTION_VIEW, Intent.ACTION_MAIN, "example.action.PLAY")) {
                val result =
                    planFor {
                        this.action = action
                        data = Uri.parse("content://example.invalid/rom")
                        addFlags(all)
                        clipData = ClipData.newRawUri("rom", data)
                    }
                val out = assertIs<PlanResult.Ready>(result).plan.intent
                assertEquals(0, out.flags and all, "$action")
                assertNull(out.clipData, "$action")
            }
        }

    /** What another app can send: an extra of a class that only exists in that app. */
    private class OnlyInTheOtherApp : Parcelable {
        override fun describeContents() = 0

        override fun writeToParcel(
            dest: Parcel,
            flags: Int,
        ) = dest.writeInt(1)
    }

    private fun asReceivedFromAnotherApp(
        sent: Intent,
        known: ClassLoader? = ClassLoader.getSystemClassLoader(),
    ): Intent {
        val parcel = Parcel.obtain()
        try {
            sent.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR
                .createFromParcel(parcel)
                .apply { setExtrasClassLoader(known) }
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun aRequestWithUnreadableExtrasIsRefusedInsteadOfCrashing() =
        runBlocking<Unit> {
            val sent = request { putExtra("example-extra", OnlyInTheOtherApp()) }
            refused(planner.plan(asReceivedFromAnotherApp(sent)))
        }

    @Test
    fun aComponentInARegistryPackageIsKept() =
        runBlocking<Unit> {
            val original = Intent().setComponent(ComponentName(peanuts, "$peanuts.ExampleActivity"))
            val ready =
                assertIs<PlanResult.Ready>(
                    planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }),
                )
            assertEquals(
                "$peanuts.ExampleActivity",
                ready.plan.intent.component
                    ?.className,
            )
        }

    @Test
    fun aPackageThatIsNotAListedRunnerIsRefused() =
        runBlocking<Unit> {
            val original = Intent("example.action.VIEW").setPackage("example.notarunner")
            val reason = refused(planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }))
            assertTrue("registry" in reason)
        }

    @Test
    fun anExplicitComponentOutsideTheRegistryIsRefusedEvenIfThePackageFieldIsListed() =
        runBlocking<Unit> {
            val original =
                Intent()
                    .setComponent(
                        ComponentName("example.notarunner", "example.notarunner.Main"),
                    ).setPackage(peanuts)
            refused(planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }))
        }

    @Test
    fun anIntentWithoutAnyTargetIsRefused() =
        runBlocking<Unit> {
            val original = Intent("example.action.VIEW")
            refused(planner.plan(request { putExtra(SyncThenLaunch.EXTRA_LAUNCH_INTENT, original) }))
        }

    @Test
    fun aRequestWithNeitherGameNorIntentIsRefused() =
        runBlocking<Unit> {
            refused(planner.plan(request { }))
        }

    @Test
    fun anUnknownGameIsRefused() =
        runBlocking<Unit> {
            refused(planner.plan(request { putExtra(SyncThenLaunch.EXTRA_GAME_ID, "example-unknown") }))
        }

    @Test
    fun aGameWhoseRunnerIsNotInstalledIsRefusedWithoutStartingAnything() =
        runBlocking<Unit> {
            val folder =
                FolderRepository(
                    db,
                ).add("content://tree/example", "Saves", FolderBinding.Runner("peanuts-native"))
            db.gameDao().insertGame(GameEntity("example-game", "Example Game", GameOrigin.REGISTRY, 0))
            db.locationDao().insertLocation(
                SaveLocationEntity(
                    gameId = "example-game",
                    folderId = folder,
                    locationKey = "k",
                    rootPath = "",
                    runner = "peanuts-native",
                    core = null,
                    format = "peanuts-native",
                    patterns = listOf("**"),
                    origin = LocationOrigin.REGISTRY_MATCH,
                ),
            )
            val reason = refused(planner.plan(request { putExtra(SyncThenLaunch.EXTRA_GAME_ID, "example-game") }))
            assertTrue("not installed" in reason)
        }
}
