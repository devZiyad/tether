// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.TypeConverter
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal class Converters {
    @TypeConverter
    fun fromList(value: List<String>): String = Json.encodeToString(ListSerializer(String.serializer()), value)

    @TypeConverter
    fun toList(value: String): List<String> = Json.decodeFromString(ListSerializer(String.serializer()), value)
}
