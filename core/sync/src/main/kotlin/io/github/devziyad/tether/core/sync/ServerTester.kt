// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import java.io.IOException

/** One line of the "Test server" result. [detail] is safe to show: it never contains addresses or credentials. */
public data class TestStep(
    val title: String,
    val ok: Boolean,
    val detail: String,
)

/**
 * The result of "Test server". [devices] are the devices already registered on the server (including this one if the
 * test got that far), so the user can see that a second device is really sharing the same server.
 */
public data class ServerTestResult(
    val steps: List<TestStep>,
    val devices: List<DeviceRecord>,
) {
    val ok: Boolean get() = steps.isNotEmpty() && steps.all { it.ok }
}

/**
 * Checks, in order, that the server can be reached and the login works, that this device may write, and that what
 * it wrote can be read back. It stops at the first failed step. The only thing it writes is this device's own
 * record (`devices/<id>.json`), which the app would write on the first sync anyway.
 */
public class ServerTester(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    public suspend fun test(
        backend: Backend,
        deviceName: String,
    ): ServerTestResult {
        val steps = ArrayList<TestStep>()
        val me = DeviceRecord(backend.deviceId, deviceName, clock())

        val reached =
            attempt(
                steps,
                "Sign in",
            ) { backend.listGames().size.let { "Connected. $it synced game(s) on the server." } }
        val wrote =
            reached && attempt(steps, "Write access") { backend.putOwnDevice(me).let { "This device was registered." } }
        var devices = emptyList<DeviceRecord>()
        if (wrote) {
            attempt(steps, "Read back") {
                devices = backend.listDevices()
                check(
                    devices.any { it.deviceId == me.deviceId },
                ) { "This device's record was not found after writing it." }
                "${devices.size} device(s) registered."
            }
        }
        return ServerTestResult(steps, devices)
    }

    /** Runs one step; records it and returns whether it succeeded. */
    private suspend fun attempt(
        steps: MutableList<TestStep>,
        title: String,
        block: suspend () -> String,
    ): Boolean {
        val step =
            try {
                TestStep(title, true, block())
            } catch (
                @Suppress("SwallowedException") e: BackendAuthException, // the fixed text below is all the user needs
            ) {
                TestStep(title, false, "The server refused the user name or password.")
            } catch (e: IOException) {
                TestStep(title, false, e.message ?: "Could not reach the server.")
            } catch (e: IllegalStateException) {
                TestStep(title, false, e.message.orEmpty())
            }
        steps += step
        return step.ok
    }
}
