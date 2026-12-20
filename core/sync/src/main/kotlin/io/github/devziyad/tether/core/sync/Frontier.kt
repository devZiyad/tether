// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import io.github.devziyad.tether.core.model.SnapshotManifest

/** Answer to "is A an ancestor of B?". [UNKNOWN] means a manifest on the way was not readable (yet). */
public enum class Ancestor { YES, NO, UNKNOWN }

private const val MAX_WALK = 5_000

/**
 * Reads the parent graph of one game through [loadSet] (null = the manifest is not readable yet) and answers
 * ancestry questions. Only `parents` are used: never a timestamp (ADR 0005). Manifests are cached per instance.
 */
public class SnapshotGraph(
    private val loadSet: suspend (snapshotId: String) -> SnapshotManifest?,
) {
    private val cache = HashMap<String, SnapshotManifest?>()

    /** The manifest, or null if it is not visible (yet). */
    public suspend fun manifest(snapshotId: String): SnapshotManifest? =
        if (cache.containsKey(snapshotId)) cache[snapshotId] else loadSet(snapshotId).also { cache[snapshotId] = it }

    /**
     * Is [candidate] a proper ancestor of [of]? Walks the parents of [of]; if the walk meets a manifest it cannot
     * read, or gets too long, and has not found [candidate], the answer is [Ancestor.UNKNOWN], never NO.
     */
    public suspend fun isAncestor(
        candidate: String,
        of: String,
    ): Ancestor {
        val seen = HashSet<String>()
        val queue = ArrayDeque<String>().apply { add(of) }
        var blind = false
        var found = false
        while (!found && queue.isNotEmpty() && seen.size < MAX_WALK) {
            val id = queue.removeFirst()
            if (seen.add(id)) {
                val parents = manifest(id)?.parents
                when {
                    parents == null -> blind = true
                    candidate in parents -> found = true
                    else -> queue.addAll(parents)
                }
            }
        }
        return when {
            candidate == of -> Ancestor.NO
            found -> Ancestor.YES
            blind || queue.isNotEmpty() -> Ancestor.UNKNOWN
            else -> Ancestor.NO
        }
    }
}

/** A head that cannot be used right now. It is *pending*: ignored this round, never an error, never data loss. */
public data class PendingHead(
    val head: Head,
    val reason: String,
)

/**
 * The state of one game on the remote, as seen by this device.
 *
 * @property frontier heads that no other usable head descends from, one per distinct snapshot, ordered by device id.
 * @property pending heads whose manifest is not readable (yet) or does not match the head.
 * @property incomplete true if the graph could not decide whether some heads descend from each other. While it is
 * true nothing may be pushed, pulled or overwritten.
 */
public data class FrontierState(
    val frontier: List<Head>,
    val pending: List<PendingHead>,
    val ignoredFiles: List<String>,
    val incomplete: Boolean,
    val graph: SnapshotGraph,
)

/** Computes the frontier from the heads in a [HeadListing] (ADR 0005). */
public object FrontierComputer {
    /**
     * @param retired ids of retired devices: their heads are not considered at all.
     * @param loadSet how to read a set manifest; null means not readable yet.
     */
    public suspend fun compute(
        listing: HeadListing,
        retired: Set<String>,
        loadSet: suspend (String) -> SnapshotManifest?,
    ): FrontierState {
        val graph = SnapshotGraph(loadSet)
        val pending = ArrayList<PendingHead>()
        val usable = ArrayList<Head>()
        for (head in listing.heads.filter { it.device !in retired }.sortedBy { it.device }) {
            val manifest = graph.manifest(head.snapshotId)
            when {
                manifest == null -> pending += PendingHead(head, "manifest not visible yet")
                manifest.setHash != head.setHash -> pending += PendingHead(head, "manifest does not match the head")
                else -> usable += head
            }
        }
        val distinct = usable.distinctBy { it.snapshotId } // two devices on the same snapshot are one head
        var incomplete = false
        val frontier =
            distinct.filter { h ->
                distinct.none { other ->
                    when (graph.isAncestor(h.snapshotId, other.snapshotId)) {
                        Ancestor.YES -> true
                        Ancestor.UNKNOWN -> false.also { incomplete = true }
                        Ancestor.NO -> false
                    }
                }
            }
        return FrontierState(frontier, pending, listing.ignored, incomplete, graph)
    }
}
