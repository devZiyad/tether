// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

/**
 * A file inside a save location.
 *
 * @property path path relative to the location root, always using `/` as the separator.
 * @property size size in bytes.
 * @property mtime last-modified time in epoch milliseconds (informational; never used for hashing).
 */
public data class SaveFile(
    val path: String,
    val size: Long,
    val mtime: Long,
)
