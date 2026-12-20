// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import io.github.devziyad.tether.core.model.SaveFile
import io.github.devziyad.tether.core.registry.GameProfile
import io.github.devziyad.tether.core.registry.LockEffect
import io.github.devziyad.tether.core.registry.RegistryCatalog
import io.github.devziyad.tether.core.registry.RuleKind

/**
 * Finds the games of one runner in a granted folder, using nothing but the runner's [CompiledRunner] profile
 * and the registry's game profiles. There is no runner-specific code here.
 *
 * 1. Every file is run through the rules (first match wins). `save` and `lock` rules name the unit (game)
 *    the file belongs to through their regex groups; `ignore` rules, and files no rule matches, are dropped.
 * 2. Per unit, the save set is the union of the `include` globs (or exact files) of its `save` files.
 *    A unit without any save file is not a game, even if a lock file exists.
 * 3. Identities are derived from the unit's groups and looked up in the registry; a hit gives the game
 *    profile, otherwise the unit is reported as an unmatched local game.
 */
public object RunnerMatcher {
    public fun scan(
        runner: CompiledRunner,
        files: List<SaveFile>,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): List<DetectedGame> =
        collect(runner, files)
            .toSortedMap()
            .map { (key, unit) -> detect(runner, key, unit, roms, catalog) }

    private class GameUnit(
        val groups: Map<String, String>,
    ) {
        val patterns = LinkedHashSet<String>()
        var lock: DetectedLock? = null
    }

    private fun collect(
        runner: CompiledRunner,
        files: List<SaveFile>,
    ): Map<String, GameUnit> {
        val saves = HashMap<String, GameUnit>()
        val locks = HashMap<String, DetectedLock>()
        for (file in files.sortedBy { it.path }) {
            val (rule, groups) = firstMatch(runner, file.path) ?: continue
            val key = runner.key.render(groups)
            when (rule.rule.kind) {
                RuleKind.IGNORE -> Unit
                RuleKind.SAVE -> {
                    val unit = saves.getOrPut(key) { GameUnit(groups) }
                    unit.patterns +=
                        rule.include?.render(groups, Template::globEscape) ?: Template.globEscape(file.path)
                }
                RuleKind.LOCK -> locks.putIfAbsent(key, lockOf(runner, rule, file.path))
            }
        }
        locks.forEach { (key, lock) -> saves[key]?.lock = lock }
        return saves
    }

    private fun lockOf(
        runner: CompiledRunner,
        rule: CompiledRule,
        path: String,
    ) = DetectedLock(path, runner.lockEffect(rule.rule), rule.rule.meaning)

    private fun firstMatch(
        runner: CompiledRunner,
        path: String,
    ): Pair<CompiledRule, Map<String, String>>? {
        for (rule in runner.rules) {
            val m = rule.pattern.matcher(path)
            if (m.find()) {
                return rule to rule.groupNames.associateWith { m.group(it).orEmpty() }
            }
        }
        return null
    }

    private fun detect(
        runner: CompiledRunner,
        key: String,
        unit: GameUnit,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): DetectedGame {
        val found = identify(runner, unit.groups, roms, catalog)
        val profile = found.profile
        val gameLocation = profile?.locations?.firstOrNull { it.runner == runner.runnerId }
        val location =
            DetectedLocation(
                rootPath = "",
                patterns = unit.patterns.toList(),
                runner = runner.runnerId,
                core = gameLocation?.core,
                format = gameLocation?.format ?: runner.profile.format ?: UNKNOWN_FORMAT,
            )
        return DetectedGame(
            name = profile?.name ?: runner.name.render(unit.groups),
            profile = profile,
            stableKey = "${runner.runnerId}:$key",
            identities = found.identities,
            location = location,
            matchedBy = if (profile != null) found.matchedBy else MatchKind.UNMATCHED,
            notes = found.notes,
            lock = unit.lock,
        )
    }

    private class Identification(
        val identities: List<Identity>,
        val profile: GameProfile?,
        val matchedBy: MatchKind,
        val notes: List<String>,
    )

    /** Tries the runner's identity rules in order and stops at the first registry hit. */
    private fun identify(
        runner: CompiledRunner,
        groups: Map<String, String>,
        roms: RomIndex,
        catalog: RegistryCatalog,
    ): Identification {
        val identities = mutableListOf<Identity>()
        val notes = mutableListOf<String>()
        for (spec in runner.identities) {
            val identity =
                when (spec.type) {
                    "switchTitleId" -> titleId(spec, groups, notes)
                    else -> romSha1(spec, groups, roms, catalog, notes)
                } ?: continue
            identities += identity
            catalog.byIdentity(identity)?.let { return Identification(identities, it, kindOf(identity), notes) }
        }
        return Identification(identities, null, MatchKind.UNMATCHED, notes)
    }

    private fun kindOf(identity: Identity): MatchKind =
        if (identity.type == IdentityType.ROM_SHA1) MatchKind.ROM_HASH else MatchKind.TITLE_ID

    private fun titleId(
        spec: CompiledIdentity,
        groups: Map<String, String>,
        notes: MutableList<String>,
    ): Identity? {
        val value = spec.value?.render(groups).orEmpty()
        return runCatching { Identity.of(IdentityType.SWITCH_TITLE_ID, value) }
            .onFailure { notes += "'$value' is not a Switch title ID." }
            .getOrNull()
    }

    /** Hashes candidate ROMs until one is in the registry; remembers the first hash even if nothing matches. */
    private fun romSha1(
        spec: CompiledIdentity,
        groups: Map<String, String>,
        roms: RomIndex,
        catalog: RegistryCatalog,
        notes: MutableList<String>,
    ): Identity? {
        val candidates = roms.candidates(spec.romWithBasename?.render(groups).orEmpty())
        val (archives, plain) =
            candidates.partition {
                it.path.substringAfterLast('.', "").lowercase() in
                    RomIndex.ARCHIVE_EXTENSIONS
            }
        archives.forEach { notes += "ROM '${fileName(it.path)}' is an archive; archive ROMs are not matched yet." }
        var first: Identity? = null
        for (rom in plain) {
            val identity = roms.sha1(rom)?.let { Identity.of(IdentityType.ROM_SHA1, it) } ?: continue
            first = first ?: identity
            if (catalog.byIdentity(identity) != null) return identity
        }
        return first
    }
}

/** Convenience for callers: does this lock forbid touching the save set? */
public val DetectedLock.blocks: Boolean get() = effect == LockEffect.BLOCK
