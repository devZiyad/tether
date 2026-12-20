// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import io.github.devziyad.tether.core.model.Glob
import io.github.devziyad.tether.core.registry.IdentitySpec
import io.github.devziyad.tether.core.registry.LockEffect
import io.github.devziyad.tether.core.registry.Rule
import io.github.devziyad.tether.core.registry.RuleKind
import io.github.devziyad.tether.core.registry.RunnerProfile

/** A [RunnerProfile] that cannot be used; [message] says which part is wrong. */
public class RunnerProfileException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** An identity rule with its templates parsed. */
internal class CompiledIdentity(
    val type: String,
    val value: Template?,
    val romWithBasename: Template?,
)

internal class CompiledRule(
    val rule: Rule,
    val pattern: Pattern,
    val include: Template?,
) {
    val groupNames: Set<String> = pattern.namedGroups().keys
}

/**
 * A [RunnerProfile] whose regexes and templates have been compiled and cross-checked. All regexes use RE2/J,
 * which matches in linear time and has no backreferences or lookaround, so a community-supplied pattern cannot
 * hang the app (ReDoS). The same code validates profiles in the registry's CI ([compile] is the one entry point).
 */
public class CompiledRunner internal constructor(
    public val profile: RunnerProfile,
    internal val rules: List<CompiledRule>,
    internal val key: Template,
    internal val name: Template,
    internal val identities: List<CompiledIdentity>,
) {
    public val runnerId: String get() = profile.runnerId

    /** True if the runner wants a ROM folder to identify games. */
    public val needsRoms: Boolean get() = "roms" in profile.needs

    public companion object {
        /** Longest accepted `match` pattern, so a profile cannot be used to waste memory. */
        public const val MAX_PATTERN_LENGTH: Int = 400

        /** Identity types a runner profile can derive. */
        public val IDENTITY_TYPES: Set<String> = setOf("switchTitleId", "romSha1")

        /** Compiles and checks [profile]. Throws [RunnerProfileException] describing the first problem. */
        public fun compile(profile: RunnerProfile): CompiledRunner {
            val key = Template.parse(profile.unit.key)
            val name = Template.parse(profile.unit.name)
            val identities = profile.unit.identity.map(::compileIdentity)
            val rules = profile.rules.mapIndexed { i, r -> compileRule(i, r) }
            val needed = key.variables + name.variables + identities.flatMap { it.variables() }
            checkRules(profile, rules, needed)
            checkNeeds(profile, identities)
            return CompiledRunner(profile, rules, key, name, identities)
        }

        private fun CompiledIdentity.variables(): Set<String> =
            (value?.variables ?: emptySet()) + (romWithBasename?.variables ?: emptySet())

        private fun compileIdentity(spec: IdentitySpec): CompiledIdentity {
            fail(spec.type !in IDENTITY_TYPES) { "unknown identity type '${spec.type}'" }
            fail((spec.value == null) == (spec.romWithBasename == null)) {
                "identity '${spec.type}' needs exactly one of value and romWithBasename"
            }
            fail(spec.type == "switchTitleId" && spec.value == null) { "switchTitleId needs a value template" }
            fail(spec.type == "romSha1" && spec.romWithBasename == null) { "romSha1 needs romWithBasename" }
            return CompiledIdentity(
                spec.type,
                spec.value?.let(Template::parse),
                spec.romWithBasename?.let(Template::parse),
            )
        }

        private fun compileRule(
            index: Int,
            rule: Rule,
        ): CompiledRule {
            val where = "rule ${index + 1}"
            fail(
                rule.match.length > MAX_PATTERN_LENGTH,
            ) { "$where: pattern longer than $MAX_PATTERN_LENGTH characters" }
            val pattern =
                try {
                    Pattern.compile(rule.match)
                } catch (e: PatternSyntaxException) {
                    throw RunnerProfileException("$where: pattern not supported (${e.description})", e)
                }
            fail(rule.include != null && rule.kind != RuleKind.SAVE) { "$where: include is only for save rules" }
            fail((rule.effect != null || rule.meaning != null) && rule.kind != RuleKind.LOCK) {
                "$where: effect and meaning are only for lock rules"
            }
            val include = rule.include?.let(Template::parse)
            include?.let { checkGlob(where, it) }
            return CompiledRule(rule, pattern, include)
        }

        private fun checkGlob(
            where: String,
            include: Template,
        ) {
            val sample = include.render(include.variables.associateWith { "x" }, Template::globEscape)
            fail(sample.startsWith("/") || ".." in sample.split('/')) { "$where: include must stay inside the folder" }
            try {
                Glob.compile(sample)
            } catch (e: IllegalArgumentException) {
                throw RunnerProfileException("$where: include is not a valid glob (${e.message})", e)
            }
        }

        private fun checkRules(
            profile: RunnerProfile,
            rules: List<CompiledRule>,
            needed: Set<String>,
        ) {
            fail(rules.none { it.rule.kind == RuleKind.SAVE }) { "at least one save rule is required" }
            rules.forEachIndexed { i, r ->
                if (r.rule.kind != RuleKind.IGNORE) {
                    val missing = needed - r.groupNames
                    fail(
                        missing.isNotEmpty(),
                    ) { "rule ${i + 1}: unit templates use groups it does not define: $missing" }
                }
                val unknown = (r.include?.variables ?: emptySet()) - r.groupNames
                fail(unknown.isNotEmpty()) { "rule ${i + 1}: include uses unknown groups: $unknown" }
            }
            fail(profile.unit.key.isBlank()) { "unit.key must not be empty" }
        }

        private fun checkNeeds(
            profile: RunnerProfile,
            identities: List<CompiledIdentity>,
        ) {
            val unknown = profile.needs.filter { it != "roms" }
            fail(unknown.isNotEmpty()) { "unknown needs: $unknown" }
            fail(identities.any { it.romWithBasename != null } && "roms" !in profile.needs) {
                "romWithBasename identities require needs: [\"roms\"]"
            }
        }

        private inline fun fail(
            condition: Boolean,
            message: () -> String,
        ) {
            if (condition) throw RunnerProfileException(message())
        }
    }

    internal fun lockEffect(rule: Rule): LockEffect = rule.effect ?: LockEffect.WARN
}
