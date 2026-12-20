// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import io.github.devziyad.tether.backend.webdav.ServerUrlCheck
import io.github.devziyad.tether.backend.webdav.ServerUrlPolicy
import io.github.devziyad.tether.backend.webdav.WebDavBackend
import io.github.devziyad.tether.core.sync.Backend
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The one place a [Backend] is built for the app. It re-checks the address against [ServerUrlPolicy] every time, so
 * no code path can reach a public server over plain http even if a bad value were somehow stored.
 */
class BackendFactory(
    client: OkHttpClient = OkHttpClient(),
) {
    // No overall call timeout: a large save can take a while to upload. Stalled connections still time out.
    private val http =
        client
            .newBuilder()
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(IDLE_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(IDLE_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()

    /** Throws [IllegalArgumentException] (with a message that is safe to show) if the address is not allowed. */
    fun create(config: SyncConfig): Backend =
        when (val check = ServerUrlPolicy.check(config.url)) {
            is ServerUrlCheck.Ok -> WebDavBackend(check.url, config.user, config.password, config.deviceId, http)
            is ServerUrlCheck.Rejected -> throw IllegalArgumentException(check.reason)
        }

    private companion object {
        const val CONNECT_SECONDS = 15L
        const val IDLE_SECONDS = 60L
    }
}
