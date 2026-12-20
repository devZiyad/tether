// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/** Something to tell the user about a manual Steam Cloud link before it is saved. */
public sealed interface LinkIssue {
    public val text: String

    /** Saving is refused: the root or the patterns can never describe a cloud file. */
    public data class Error(
        override val text: String,
    ) : LinkIssue

    /** Saving is allowed, after the user has seen this. */
    public data class Warning(
        override val text: String,
    ) : LinkIssue
}

/**
 * What a root and patterns would do to the cloud files Steam lists for an app (ADR 0007: only files that match the
 * game's patterns under its exact root are ever touched).
 *
 * @property willSync the cloud files (relative to the root) that belong to the game.
 * @property neverTouched every other file Steam lists for the app, as `root + path`, so a file under another root
 * or one the patterns leave out is named in full.
 */
public data class LinkCheck(
    val willSync: List<String>,
    val neverTouched: List<String>,
    val issues: List<LinkIssue>,
) {
    /** False while there is an error: the link cannot be saved. */
    public val canSave: Boolean get() = issues.none { it is LinkIssue.Error }

    /**
     * [neverTouched] for display: names inside the link's [root] folder are shown relative to it (as in
     * [willSync]); anything outside it keeps its full cloud path, so it can still be told apart.
     */
    public fun neverTouchedRelativeTo(root: String): List<String> =
        neverTouched.map { if (root.isNotEmpty() && it.startsWith(root)) it.removePrefix(root) else it }
}

public object CloudLinkCheck {
    private val LEADING_TOKEN = Regex("^%[^%]*%")

    /**
     * Checks [root] and [patterns] against [listing]. Pure: the listing is read by the caller (a sign-in is needed
     * for that), so the check itself never touches Steam.
     */
    public fun check(
        root: String,
        patterns: List<String>,
        listing: CloudListing,
    ): LinkCheck {
        val mapping = CloudMapping(root, patterns)
        val selected = mapping.select(listing)
        val willSync = selected.keys.sorted()
        val chosen = selected.values.toSet()
        val never =
            listing.files
                .filter { it !in chosen }
                .map { it.root + it.path }
                .sorted()
        val issues = rootIssues(root) + patternIssues(patterns) + matchIssues(root, patterns, listing, willSync, never)
        return LinkCheck(willSync, never, issues)
    }

    private fun rootIssues(root: String): List<LinkIssue> =
        when {
            root.isBlank() ->
                listOf(LinkIssue.Error("Enter the cloud folder, as Steam lists it (for example %Root%Studio/Game/)."))
            root.contains('\\') -> listOf(LinkIssue.Error("The cloud folder uses / and never \\."))
            root.replaceFirst(LEADING_TOKEN, "").split('/').any { it == ".." || it == "." } ->
                listOf(LinkIssue.Error("The cloud folder cannot contain . or .. parts."))
            else -> rootWarnings(root)
        }

    private fun rootWarnings(root: String): List<LinkIssue> =
        buildList {
            if (!root.startsWith("%") || root.indexOf('%', 1) < 0) {
                add(
                    LinkIssue.Warning(
                        "The cloud folder does not start with a Steam root such as %WinAppDataLocalLow%.",
                    ),
                )
            }
            if (!root.endsWith("/")) {
                add(LinkIssue.Warning("The cloud folder does not end with /, so it will not match what Steam lists."))
            }
        }

    private fun patternIssues(patterns: List<String>): List<LinkIssue> =
        buildList {
            if (patterns.isEmpty()) add(LinkIssue.Error("Enter at least one file pattern, for example user?.dat."))
            for (p in patterns) {
                if (p.startsWith("/") || p.contains('\\') || p.split('/').any { it == ".." }) {
                    add(LinkIssue.Error("The pattern \"$p\" must be a relative path with / and no .. parts."))
                }
            }
        }

    private fun matchIssues(
        root: String,
        patterns: List<String>,
        listing: CloudListing,
        willSync: List<String>,
        never: List<String>,
    ): List<LinkIssue> =
        buildList {
            if (!listing.complete) {
                add(
                    LinkIssue.Warning("Steam's file list was not complete; the preview may miss files."),
                )
            }
            if (willSync.isEmpty()) {
                add(LinkIssue.Warning(noMatchText(root, patterns, listing)))
            } else if (never.isEmpty() && listing.files.size > 1) {
                add(
                    LinkIssue.Warning(
                        "The patterns match every file Steam lists for this game. Is that what you want?",
                    ),
                )
            }
        }

    private fun noMatchText(
        root: String,
        patterns: List<String>,
        listing: CloudListing,
    ): String {
        val elsewhere =
            listing.files
                .filter { it.root != root && CloudMapping(it.root, patterns).localPath(it) != null }
                .map { it.root }
                .distinct()
        return when {
            listing.files.isEmpty() -> "Steam Cloud holds no files for this game, so nothing would sync."
            elsewhere.isNotEmpty() ->
                "No file matches under this folder. Files matching the patterns are under: ${elsewhere.joinToString()}"
            else -> "No cloud file matches this folder and these patterns, so nothing would sync."
        }
    }
}
