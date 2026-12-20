// SPDX-License-Identifier: GPL-3.0-or-later

// Temporary file, deleted after Stage 3: early returns keep the step-by-step report readable.
@file:Suppress("ReturnCount", "ComplexCondition", "MemberNameEqualsClassName")

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.backend.steam.CloudBatch
import io.github.devziyad.tether.backend.steam.CloudFile
import io.github.devziyad.tether.backend.steam.CloudUpload
import io.github.devziyad.tether.backend.steam.SteamDiagnostics
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.backend.steam.SteamUploadGate
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.core.storage.InMemorySaveTree
import io.github.devziyad.tether.core.storage.SnapshotStore
import io.github.devziyad.tether.core.sync.SyncUnit
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** What a trial step found, as lines for the screen and logcat (names, sizes, flags, short hashes; never contents). */
data class TrialReport(
    val lines: List<String>,
    /** The check passed, so the one upload may be offered. */
    val canUpload: Boolean = false,
)

/**
 * **TEMPORARY (Stage 2 of the real-Steam trial, ADR 0007 V3/V4). Delete this file, its gate ([SteamUploadGate]) and the
 * debug card in the game page once Stages 2 and 3 have passed**, when uploading is the ordinary, tested path.
 *
 * Step one, [check], is read-only towards Steam: it lists the cloud, downloads every file of the game's cloud folder
 * (each checked against Steam's SHA-1), keeps them as a snapshot in History, and compares the local `user1.dat` with
 * the cloud's (size and the first bytes). Step two, [upload], runs only after a passing check, only if neither side
 * changed since, and sends that one file through the real adapter with the gate armed for it alone.
 */
@Singleton
class Stage2Trial
    @Inject
    constructor(
        private val app: AppSyncPorts,
        private val db: TetherDatabase,
        private val services: SteamServices,
        private val store: SnapshotStore,
    ) {
        private class Checked(
            val appId: Long,
            val root: String,
            val changeNumber: Long,
            val localSha1: String,
            val platforms: Int,
            val before: Map<String, CloudFile>,
        )

        private var checked: Checked? = null

        suspend fun check(gameId: String): TrialReport {
            checked = null
            val out = Lines()
            val ok = runCatchingIo(out) { doCheck(gameId, out) }
            return TrialReport(out.lines, canUpload = ok == true && checked != null)
        }

        /** One attempt only: the check is spent whatever happens. */
        suspend fun upload(gameId: String): TrialReport {
            val prior = checked
            checked = null
            val out = Lines()
            if (prior == null) {
                out += "Run the check first (and it must pass)."
            } else {
                runCatchingIo(out) { doUpload(gameId, prior, out) }
            }
            return TrialReport(out.lines)
        }

        private class Lines {
            val lines = ArrayList<String>()

            operator fun plusAssign(line: String) {
                lines += line
                SteamDiagnostics.note("stage2: $line")
            }
        }

        private suspend fun <T> runCatchingIo(
            out: Lines,
            block: suspend () -> T,
        ): T? =
            try {
                block()
            } catch (e: IOException) {
                out += "STOPPED: ${e.javaClass.simpleName}: ${e.message}"
                null
            }

        private class Setup(
            val appId: Long,
            val root: String,
            val unit: SyncUnit,
            val local: ByteArray,
            val localName: String,
        )

        private suspend fun setup(
            gameId: String,
            out: Lines,
        ): Setup? {
            val row = db.steamDao().game(gameId)
            val appId = row?.appId
            val root = row?.cloudRoot
            val unit = app.unitsFor(listOf(gameId)).firstOrNull()
            val files = unit?.tree?.list().orEmpty()
            val problem =
                when {
                    appId == null || root == null -> "the game is not linked to Steam"
                    unit == null -> "the game has no save folder"
                    files.size != 1 -> "expected exactly one local save file, found ${files.size}"
                    else -> null
                }
            if (problem != null || appId == null || root == null || unit == null) {
                out += "STOPPED: $problem"
                return null
            }
            val name = files.single().path
            return Setup(appId, root, unit, unit.tree.openRead(name).use { it.readBytes() }, name)
        }

        private suspend fun doCheck(
            gameId: String,
            out: Lines,
        ): Boolean {
            val s = setup(gameId, out) ?: return false
            val cloud = services.cloud() ?: return stop(out, "not signed in to Steam")
            val listing = cloud.list(s.appId)
            if (!listing.complete) return stop(out, "Steam's file list is incomplete")
            val mine = listing.files.filter { it.root == s.root }
            out += "cloud change number ${listing.changeNumber}; ${mine.size} file(s) under the folder"
            mine.sortedBy { it.path }.forEach { out += describe(it) }
            val remote =
                mine.firstOrNull { it.path == s.localName } ?: return stop(out, "the cloud has no ${s.localName}")

            val downloaded = LinkedHashMap<String, ByteArray>()
            for (file in mine.sortedBy { it.path }) downloaded[file.path] = cloud.download(s.appId, file)
            out += "downloaded ${downloaded.size} file(s); every one matched Steam's SHA-1"
            val copy =
                store.create(
                    InMemorySaveTree(downloaded),
                    gameId,
                    s.unit.game.format,
                    SnapshotReason.PRE_OVERWRITE_REMOTE,
                    s.unit.runner,
                )
            out += "snapshot of the cloud's ${downloaded.size} file(s) kept in History: ${copy.snapshotId}"

            val cloudBytes = downloaded.getValue(s.localName)
            val sameHead = head(cloudBytes) == head(s.local)
            out += "${s.localName}: local ${s.local.size} bytes, first bytes ${head(s.local)}"
            out += "${s.localName}: cloud ${cloudBytes.size} bytes, first bytes ${head(cloudBytes)}"
            out += if (sameHead) "FORMAT CHECK PASSED: same first bytes" else "FORMAT CHECK FAILED: first bytes differ"
            if (!sameHead) return false
            checked =
                Checked(
                    s.appId,
                    s.root,
                    listing.changeNumber,
                    sha1(s.local),
                    remote.platforms,
                    mine.associateBy { it.path },
                )
            return true
        }

        private suspend fun doUpload(
            gameId: String,
            prior: Checked,
            out: Lines,
        ) {
            val s = setup(gameId, out) ?: return
            val cloud = services.cloud() ?: return stopLine(out, "not signed in to Steam")
            val now = cloud.list(prior.appId)
            val unchanged = sha1(s.local) == prior.localSha1 && now.changeNumber == prior.changeNumber && now.complete
            if (!unchanged) {
                return stopLine(
                    out,
                    "the local file or the cloud changed since the check; nothing was written",
                )
            }
            out += "writing ${s.localName} once, platform flags ${prior.platforms} (kept from the cloud's current file)"
            SteamUploadGate.armOnce(prior.appId, prior.root, s.localName)
            val change =
                cloud.apply(
                    prior.appId,
                    CloudBatch(listOf(CloudUpload(prior.root, s.localName, s.local, prior.platforms)), emptyList()),
                )
            out += "Steam accepted the batch; change number $change"
            val after = cloud.list(prior.appId)
            val mine = after.files.filter { it.root == prior.root }.associateBy { it.path }
            out += "cloud after: change number ${after.changeNumber}; ${mine.size} file(s)"
            mine.values.sortedBy { it.path }.forEach { out += describe(it) }
            val changed = (mine.keys + prior.before.keys).filter { mine[it]?.sha1 != prior.before[it]?.sha1 }
            out += "files that changed: ${changed.sorted()}"
            val flagsKept = mine.all { (path, file) -> prior.before[path]?.platforms == file.platforms }
            out += "platform flags unchanged on every file: $flagsKept"
            out += "uploaded file matches the local one: ${mine[s.localName]?.sha1 == sha1(s.local)}"
        }

        private fun stop(
            out: Lines,
            why: String,
        ): Boolean {
            out += "STOPPED: $why"
            return false
        }

        private fun stopLine(
            out: Lines,
            why: String,
        ) {
            out += "STOPPED: $why"
        }

        private fun describe(file: CloudFile): String =
            "${file.path}: ${file.size} bytes, platform flags ${file.platforms}, sha1 ${file.sha1.take(HASH_SHOWN)}, " +
                "time ${file.timestamp}"

        private fun head(bytes: ByteArray): String = bytes.take(HEAD_BYTES).joinToString("") { "%02x".format(it) }

        private fun sha1(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

        private companion object {
            const val HEAD_BYTES = 16
            const val HASH_SHOWN = 10
        }
    }
