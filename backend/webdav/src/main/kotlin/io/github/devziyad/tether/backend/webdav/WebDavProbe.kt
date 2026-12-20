// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Result of one probe check. [detail] never contains URLs or credentials: only statuses and counts. */
public data class ProbeCheck(
    val id: String,
    val title: String,
    val outcome: Outcome,
    val detail: String,
) {
    public enum class Outcome { PASS, FAIL, INFO }
}

/** What the probe concluded about a server. */
public enum class ProbeVerdict {
    /** Conditional writes (If-Match / If-None-Match) are honoured atomically and ETags change on every write. */
    SUPPORTED,

    /** The server answered, but conditional writes are missing or unreliable: compareAndSetHead can't use it. */
    UNSUPPORTED,

    /** The server could not be reached or refused the credentials. Nothing was written. */
    UNREACHABLE,

    /** The probe did not run because its folder already exists (it never touches existing data). */
    ABORTED,
}

public data class ProbeReport(
    val verdict: ProbeVerdict,
    val checks: List<ProbeCheck>,
)

private object Http {
    const val CREATED = 201
    const val MULTI_STATUS = 207
    const val NOT_FOUND = 404
    const val PRECONDITION_FAILED = 412
    const val OK = 200
    const val NO_CONTENT = 204
    val SUCCESS = OK..NO_CONTENT
}

private const val WRITERS = 8
private const val ROUNDS = 5
private const val REWRITES = 30
private const val CALL_TIMEOUT_SECONDS = 20L
private const val RACE_TIMEOUT_SECONDS = 30L

/**
 * Verifies, against a real server, that WebDAV conditional writes behave the way `compareAndSetHead` needs
 * (ADR 0005): `PUT` with `If-None-Match: *` creates only if absent, `PUT` with `If-Match: <etag>` writes only if the
 * file still has that ETag, exactly one of several concurrent writers wins, and the ETag changes on every write
 * (including same-size rewrites).
 *
 * It only reads and writes inside one folder ([folder], default `tether-compat-test`) below the base URL, refuses to
 * run if that folder already exists, and deletes it afterwards. It never reports URLs or credentials.
 */
@Suppress("TooManyFunctions") // a flat list of named checks; splitting it would only scatter them
public class WebDavProbe(
    private val root: HttpUrl,
    private val user: String,
    private val password: String,
    folder: String = "tether-compat-test",
    client: OkHttpClient = OkHttpClient(),
) {
    private val base = root.newBuilder().addPathSegment(folder).build()
    private val http =
        client
            .newBuilder()
            .retryOnConnectionFailure(false) // a silent retry would hide a failed or doubled write
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    private val checks = ArrayList<ProbeCheck>()
    private val text = "text/plain".toMediaType()

    private fun add(
        id: String,
        title: String,
        outcome: ProbeCheck.Outcome,
        detail: String,
    ) {
        checks += ProbeCheck(id, title, outcome, detail)
    }

    private fun check(
        id: String,
        title: String,
        ok: Boolean,
        passDetail: String,
        failDetail: String,
    ) = if (ok) {
        add(id, title, ProbeCheck.Outcome.PASS, passDetail)
    } else {
        add(id, title, ProbeCheck.Outcome.FAIL, failDetail)
    }

    private class Reply(
        val code: Int,
        val etag: String?,
        val body: String,
    )

    private fun call(
        method: String,
        url: HttpUrl,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Reply {
        val requestBody: RequestBody? =
            when {
                body != null -> body.toRequestBody(text)
                method == "PUT" || method == "PROPFIND" -> ByteArray(0).toRequestBody(text)
                else -> null
            }
        val request =
            Request
                .Builder()
                .url(url)
                .method(method, requestBody)
                .header("Authorization", Credentials.basic(user, password))
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
        http.newCall(request).execute().use { r ->
            return Reply(r.code, r.header("ETag"), if (method == "HEAD") "" else r.body.string())
        }
    }

    private fun file(name: String) = base.newBuilder().addPathSegment(name).build()

    private fun etagOf(
        reply: Reply,
        url: HttpUrl,
    ) = reply.etag ?: call("HEAD", url).etag

    /** Runs all checks. Never throws: failures become checks. */
    public fun run(): ProbeReport {
        val verdict =
            try {
                checkReachable() ?: claimFolder() ?: checkInsideFolder()
            } catch (e: IOException) {
                add("io", "Network error", ProbeCheck.Outcome.FAIL, e.javaClass.simpleName)
                ProbeVerdict.UNREACHABLE
            }
        return ProbeReport(verdict, checks.toList())
    }

    /** Returns a verdict to stop with, or null to go on. */
    private fun checkReachable(): ProbeVerdict? {
        val reply = call("PROPFIND", root, headers = mapOf("Depth" to "0"))
        val title = "Server reachable and credentials accepted"
        val ok = reply.code == Http.MULTI_STATUS
        check("c0", title, ok, "PROPFIND 207", "PROPFIND answered HTTP ${reply.code}")
        return if (ok) null else ProbeVerdict.UNREACHABLE
    }

    private fun claimFolder(): ProbeVerdict? {
        val existing = call("PROPFIND", base, headers = mapOf("Depth" to "0"))
        if (existing.code != Http.NOT_FOUND) {
            check(
                "c1",
                "Probe folder is free",
                false,
                "",
                "it already exists (HTTP ${existing.code}); nothing was touched",
            )
            return ProbeVerdict.ABORTED
        }
        val made = call("MKCOL", base)
        check("c1", "Create probe folder", made.code == Http.CREATED, "MKCOL 201", "MKCOL answered HTTP ${made.code}")
        return if (made.code == Http.CREATED) null else ProbeVerdict.UNREACHABLE
    }

    private fun checkInsideFolder(): ProbeVerdict {
        var interrupted = false
        try {
            conditionalChecks()
        } catch (e: IOException) {
            add("io", "Network error during the checks", ProbeCheck.Outcome.FAIL, e.javaClass.simpleName)
            interrupted = true
        }
        // The verdict depends on the conditional-write checks only; a failed cleanup is reported, not counted.
        val verdict =
            when {
                interrupted -> ProbeVerdict.UNREACHABLE
                checks.any { it.outcome == ProbeCheck.Outcome.FAIL } -> ProbeVerdict.UNSUPPORTED
                else -> ProbeVerdict.SUPPORTED
            }
        try {
            cleanUp()
        } catch (e: IOException) {
            add(
                "c11",
                "Probe folder deleted",
                ProbeCheck.Outcome.FAIL,
                "network error (${e.javaClass.simpleName}); remove it by hand",
            )
        }
        return verdict
    }

    private fun conditionalChecks() {
        val head = file("head.json")
        val firstEtag = createAndReadEtag(head) ?: return
        refusalChecks(head)
        updateCheck(head, firstEtag)
        raceCheck(head)
        etagUniquenessCheck(head)
        val missing =
            call(
                "PUT",
                base
                    .newBuilder()
                    .addPathSegment("no-such-dir")
                    .addPathSegment("x")
                    .build(),
                "x",
            )
        add(
            "c10",
            "PUT into a missing folder",
            ProbeCheck.Outcome.INFO,
            "HTTP ${missing.code} (the client creates folders first)",
        )
    }

    /** c2, c3: create-if-absent, and learn what the ETag looks like. Returns the ETag, or null if unusable. */
    private fun createAndReadEtag(head: HttpUrl): String? {
        val title = "Create-if-absent (If-None-Match: *) on a new file"
        val created = call("PUT", head, "v0", mapOf("If-None-Match" to "*"))
        check("c2", title, created.code == Http.CREATED, "HTTP 201", "HTTP ${created.code}, expected 201")
        if (created.code != Http.CREATED) return null
        val etag = etagOf(created, head)
        val form = if (etag?.startsWith("W/") == true) "weak" else "strong"
        check(
            "c3",
            "Server returns an ETag",
            etag != null,
            "present ($form form), on the PUT response: ${created.etag != null}",
            "no ETag on PUT or HEAD: compare-and-set is impossible",
        )
        return etag
    }

    /** c4, c5: a failed precondition must answer 412 and must not change the file. */
    private fun refusalChecks(head: HttpUrl) {
        val again = call("PUT", head, "intruder", mapOf("If-None-Match" to "*"))
        val afterAgain = call("GET", head).body
        check(
            "c4",
            "If-None-Match: * refused on an existing file",
            again.code == Http.PRECONDITION_FAILED && afterAgain == "v0",
            "HTTP 412, content unchanged",
            "HTTP ${again.code}, content ${if (afterAgain == "v0") "unchanged" else "OVERWRITTEN"}",
        )
        val stale = call("PUT", head, "stale-writer", mapOf("If-Match" to "\"no-such-etag\""))
        val afterStale = call("GET", head).body
        check(
            "c5",
            "Stale If-Match refused",
            stale.code == Http.PRECONDITION_FAILED && afterStale == "v0",
            "HTTP 412, content unchanged",
            "HTTP ${stale.code}, content ${if (afterStale == "v0") "unchanged" else "OVERWRITTEN"}",
        )
    }

    /** c6: a matching If-Match is accepted and yields a new ETag. */
    private fun updateCheck(
        head: HttpUrl,
        firstEtag: String,
    ) {
        val current = call("GET", head).etag ?: firstEtag
        val updated = call("PUT", head, "v1", mapOf("If-Match" to current))
        val newEtag = etagOf(updated, head)
        val accepted = updated.code in Http.SUCCESS && call("GET", head).body == "v1"
        val changed = newEtag != null && newEtag != current
        check(
            "c6",
            "Matching If-Match accepted, ETag changes",
            accepted && changed,
            "HTTP ${updated.code}, new ETag differs",
            "HTTP ${updated.code}, content updated: $accepted, ETag changed: $changed",
        )
    }

    /** c8: several writers present the same ETag at once; exactly one may win. */
    private fun raceCheck(head: HttpUrl) {
        val pool = Executors.newFixedThreadPool(WRITERS)
        try {
            val failure = (1..ROUNDS).firstNotNullOfOrNull { raceRound(pool, head, it) }
            check(
                "c8",
                "Concurrent writers with one ETag: exactly one wins",
                failure == null,
                "$ROUNDS rounds x $WRITERS writers, always exactly one winner",
                failure.orEmpty(),
            )
        } finally {
            pool.shutdownNow()
        }
    }

    /** One round of the race; returns a description of what went wrong, or null. */
    private fun raceRound(
        pool: java.util.concurrent.ExecutorService,
        head: HttpUrl,
        round: Int,
    ): String? {
        val etag = call("GET", head).etag ?: return "no ETag to race on"
        val gate = CountDownLatch(1)
        // Equal-length bodies: the size alone can't tell them apart.
        val bodies = (1..WRITERS).map { "r%02d-w%02d".format(round, it) }
        val results =
            bodies.map { body ->
                pool.submit<Int> {
                    gate.await()
                    call("PUT", head, body, mapOf("If-Match" to etag)).code
                }
            }
        gate.countDown()
        val codes = results.map { it.get(RACE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        val winners = codes.count { it in Http.SUCCESS }
        val refused = codes.count { it == Http.PRECONDITION_FAILED }
        val consistent = call("GET", head).body in bodies
        val ok = winners == 1 && refused == WRITERS - 1 && consistent
        return if (ok) null else "round $round: $winners winner(s), $refused refused (expected 1 and ${WRITERS - 1})"
    }

    /** c9: rewrites of the same size in quick succession must still produce different ETags. */
    private fun etagUniquenessCheck(head: HttpUrl) {
        var etag = call("GET", head).etag
        val seen = HashSet<String>().apply { etag?.let { add(it) } }
        var collisions = 0
        var badStatus: Int? = null
        for (i in 1..REWRITES) {
            val reply = call("PUT", head, "same-size-%04d".format(i), etag?.let { mapOf("If-Match" to it) }.orEmpty())
            etag = etagOf(reply, head)
            if (reply.code !in Http.SUCCESS) badStatus = reply.code
            if (etag == null || !seen.add(etag)) collisions++
        }
        check(
            "c9",
            "ETag differs after every rewrite",
            collisions == 0 && badStatus == null,
            "$REWRITES same-size rewrites, no repeated ETag",
            if (badStatus != null) {
                "a rewrite answered HTTP $badStatus"
            } else {
                "$collisions of $REWRITES same-size rewrites reused an ETag: a stale writer could pass If-Match"
            },
        )
    }

    private fun cleanUp() {
        val deleted = call("DELETE", base)
        val gone = call("PROPFIND", base, headers = mapOf("Depth" to "0")).code == Http.NOT_FOUND
        check(
            "c11",
            "Probe folder deleted",
            deleted.code in Http.SUCCESS && gone,
            "DELETE ${deleted.code}, folder gone",
            "DELETE answered HTTP ${deleted.code}; folder still present: ${!gone}. Remove it by hand.",
        )
    }
}
