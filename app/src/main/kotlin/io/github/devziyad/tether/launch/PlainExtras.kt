// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Intent
import android.net.Uri
import android.os.BaseBundle

/**
 * Whether a forwarded intent carries only plain extras: text, numbers, true/false, addresses, and arrays, lists or
 * bundles of those. An intent inside the extras (alone, or within clip data or any other object) would travel in
 * Tether's name without Tether having checked it, so everything that is not known to be plain counts as not plain,
 * and so does everything Tether cannot read.
 */
internal object PlainExtras {
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Android's unpacking errors share no other type
    fun only(intent: Intent): Boolean =
        try {
            isPlain(intent.extras, MAX_DEPTH)
        } catch (e: RuntimeException) {
            false
        }

    private fun isPlain(
        value: Any?,
        depth: Int,
    ): Boolean =
        when (value) {
            null, is CharSequence, is Number, is Boolean, is Char, is Uri -> true
            is Array<*> -> depth > 0 && value.all { isPlain(it, depth - 1) }
            is List<*> -> depth > 0 && value.all { isPlain(it, depth - 1) }
            is BaseBundle -> depth > 0 && value.keySet().all { isPlain(valueOf(value, it), depth - 1) }
            else -> value.javaClass.componentType?.isPrimitive == true
        }

    @Suppress("DEPRECATION") // the typed getters need to know the type, which is the question here
    private fun valueOf(
        bundle: BaseBundle,
        key: String,
    ): Any? = bundle.get(key)

    private const val MAX_DEPTH = 8
}
