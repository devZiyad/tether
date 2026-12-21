// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.util.log.LogListener
import `in`.dragonbra.javasteam.util.log.LogManager

/**
 * Forwards JavaSteam's own log lines (connection attempts, servers tried, why a connection dropped) and Tether's own
 * Steam notes to a sink. For debug builds only: the app never calls [forward] in a release build, so [note] then does
 * nothing.
 */
public object SteamDiagnostics {
    private var installed: LogListener? = null

    @Volatile private var sink: ((String) -> Unit)? = null

    @Synchronized
    public fun forward(sink: (String) -> Unit) {
        installed?.let(LogManager::removeListener)
        this.sink = sink
        val listener =
            object : LogListener {
                override fun onLog(
                    clazz: Class<*>,
                    message: String?,
                    throwable: Throwable?,
                ) = sink("${clazz.simpleName}: $message")

                override fun onError(
                    clazz: Class<*>,
                    message: String?,
                    throwable: Throwable?,
                ) = sink(
                    "${clazz.simpleName} ERROR: $message ${throwable?.javaClass?.simpleName}: ${throwable?.message}",
                )
            }
        LogManager.addListener(listener)
        installed = listener
    }

    /** One line about what Tether is doing with Steam (never a token or an account name). */
    public fun note(text: String) {
        sink?.invoke(text)
    }
}
