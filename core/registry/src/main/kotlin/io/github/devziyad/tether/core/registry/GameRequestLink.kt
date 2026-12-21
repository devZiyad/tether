// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import java.net.URLEncoder

/**
 * The link that opens a prefilled "new game request" form on the registry's GitHub page. Tether sends nothing: it only
 * builds the address, the user's browser opens it, and the user reads and sends the issue themselves (or not).
 *
 * The form is the issue form `game-request.yml` of the registry repository; the field ids below must match it.
 */
public object GameRequestLink {
    /** The official registry's page. A registry from another source has no request form, so none is offered. */
    public const val OFFICIAL_REPO: String = "https://github.com/devZiyad/tether-registry"

    private const val TEMPLATE = "game-request.yml"
    private const val LABEL = "game-request"
    private const val MAX_NAME = 120

    /**
     * A search of the registry's request issues (open and closed) for this game, so the user sees an existing request
     * before opening a new one. Searches the Steam app id when there is one (the form puts it in the issue), else the
     * name. Nothing about the user is in the address.
     */
    public fun existingRequests(
        name: String,
        steamAppId: Long?,
        repo: String = OFFICIAL_REPO,
    ): String {
        val term = if (steamAppId != null && steamAppId > 0) steamAppId.toString() else name.trim().take(MAX_NAME)
        return "$repo/issues?q=" + URLEncoder.encode("is:issue label:$LABEL $term", "UTF-8")
    }

    /** The new-issue address with the game's [name] and, if known, its [steamAppId] filled in. */
    public fun newRequest(
        name: String,
        steamAppId: Long?,
        repo: String = OFFICIAL_REPO,
    ): String {
        val clean = name.trim().take(MAX_NAME)
        val params =
            buildList {
                add("template" to TEMPLATE)
                add("labels" to LABEL)
                // The app id in the title is what a search for duplicates finds.
                val id = steamAppId?.takeIf { it > 0 }?.let { " ($it)" }.orEmpty()
                add("title" to "[Request] $clean$id")
                add("game_name" to clean)
                if (steamAppId != null && steamAppId > 0) add("steam_app_id" to steamAppId.toString())
            }
        return "$repo/issues/new?" + params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    }
}
