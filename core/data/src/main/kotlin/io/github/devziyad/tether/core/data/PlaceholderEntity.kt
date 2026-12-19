// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * PLACEHOLDER — Phase 0 only. Room requires at least one entity to generate a database.
 * Phase 1 replaces this with the real schema (games, locations, snapshots, ...) and
 * introduces a proper migration baseline. Do not build on this type.
 */
@Entity(tableName = "placeholder")
public data class PlaceholderEntity(
    @PrimaryKey val id: Long = 0,
)
