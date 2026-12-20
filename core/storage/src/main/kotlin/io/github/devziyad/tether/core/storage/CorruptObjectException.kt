// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.storage

import java.io.IOException

/** An object or snapshot that came from elsewhere is missing parts or does not match its hash. Nothing was stored. */
public class CorruptObjectException(
    message: String,
) : IOException(message)
