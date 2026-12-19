// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.common

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import io.github.devziyad.tether.core.model.FolderRole

fun formatSize(
    context: Context,
    bytes: Long,
): String = Formatter.formatShortFileSize(context, bytes)

fun formatDateTime(
    context: Context,
    millis: Long,
): String =
    DateUtils.formatDateTime(
        context,
        millis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )

fun roleLabel(role: FolderRole): String =
    when (role) {
        FolderRole.RETROARCH_SAVES -> "RetroArch saves"
        FolderRole.RETROARCH_ROMS -> "RetroArch ROMs"
        FolderRole.PEANUTS_SAVES -> "Peanuts Native saves"
        FolderRole.OTHER -> "Other save folder"
    }

fun roleDescription(role: FolderRole): String =
    when (role) {
        FolderRole.RETROARCH_SAVES -> "RetroArch's save directory. Save states are ignored."
        FolderRole.RETROARCH_ROMS -> "Your ROM folder. Only read, to recognise the games your saves belong to."
        FolderRole.PEANUTS_SAVES -> "The shared \"Saves folder\" of Peanuts Native, with one sub-folder per title."
        FolderRole.OTHER -> "A port's or emulator's save folder. Matched against the registry or added by hand."
    }
