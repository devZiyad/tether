// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import com.google.re2j.Pattern

/**
 * Minimal, case-sensitive glob matcher for registry `files` patterns, applied to `/`-separated relative paths.
 *
 * - `*` matches any run of characters except `/`
 * - `**` matches any run of characters including `/`
 * - `?` matches exactly one character except `/`
 * - everything else matches literally
 *
 * A pattern must match the whole path. Patterns are compiled once; use [Glob.compile] and reuse the result.
 *
 * Patterns come from community registry data, so they are translated to an RE2/J regex (linear-time matching,
 * ADR 0004): a glob such as `**a**a**a**a**b` cannot make the app hang the way a backtracking engine could.
 */
public class Glob private constructor(
    public val pattern: String,
    private val regex: Pattern,
) {
    public fun matches(path: String): Boolean = regex.matcher(path).matches()

    public companion object {
        public fun compile(pattern: String): Glob {
            val sb = StringBuilder()
            var i = 0
            while (i < pattern.length) {
                val c = pattern[i]
                when {
                    c == '*' && pattern.getOrNull(i + 1) == '*' -> {
                        sb.append(".*")
                        i++
                    }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    else -> sb.append(Pattern.quote(c.toString()))
                }
                i++
            }
            return Glob(pattern, Pattern.compile(sb.toString(), Pattern.DOTALL))
        }

        /** True if [path] matches at least one of [patterns]. An empty list matches nothing. */
        public fun matchesAny(
            patterns: List<Glob>,
            path: String,
        ): Boolean = patterns.any { it.matches(path) }
    }
}
