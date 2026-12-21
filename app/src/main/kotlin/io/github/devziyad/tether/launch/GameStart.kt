// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent

/**
 * Starts [target]. Returns null if Android accepted it, or why nothing was started, in words for the user.
 *
 * Another app may have written [target], so every refusal is caught: a component that is missing, not exported or
 * behind a permission, a `file://` address, or extras that cannot be sent. None of them may crash Tether.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // see above; Android's refusals share no other type
internal fun startGame(
    context: Context,
    target: Intent,
): String? =
    try {
        context.startActivity(target)
        null
    } catch (e: ActivityNotFoundException) {
        "The game's app, or the screen that was asked for, is not on this device."
    } catch (e: SecurityException) {
        "Android does not let Tether open that screen of the game's app."
    } catch (e: RuntimeException) {
        "Android refused to start the game with this request."
    }
