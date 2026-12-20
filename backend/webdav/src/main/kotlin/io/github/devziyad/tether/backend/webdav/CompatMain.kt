// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.webdav

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.system.exitProcess

private const val EXIT_UNSUPPORTED = 1
private const val EXIT_UNREACHABLE = 2

/**
 * Developer tool: runs [WebDavProbe] against the server in the environment (`TETHER_WEBDAV_URL`, `TETHER_WEBDAV_USER`,
 * `TETHER_WEBDAV_PASSWORD`; the Gradle task `webdavCompat` fills them from the gitignored `local.properties`).
 * Prints check names and statuses only: no URL, no user, no password.
 * Exit codes: 0 supported, 1 unsupported or unreliable, 2 unreachable or probe did not run.
 */
public fun main() {
    val url = System.getenv("TETHER_WEBDAV_URL")?.toHttpUrlOrNull()
    val user = System.getenv("TETHER_WEBDAV_USER")
    val password = System.getenv("TETHER_WEBDAV_PASSWORD")
    if (url == null || user == null || password == null) {
        System.err.println("Missing or invalid TETHER_WEBDAV_URL / TETHER_WEBDAV_USER / TETHER_WEBDAV_PASSWORD")
        exitProcess(EXIT_UNREACHABLE)
    }
    val report = WebDavProbe(url, user, password).run()
    report.checks.forEach { println("[${it.outcome}] ${it.id} ${it.title}: ${it.detail}") }
    println("VERDICT: ${report.verdict}")
    exitProcess(
        when (report.verdict) {
            ProbeVerdict.SUPPORTED -> 0
            ProbeVerdict.UNSUPPORTED -> EXIT_UNSUPPORTED
            else -> EXIT_UNREACHABLE
        },
    )
}
