// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry.scan

import com.google.re2j.Pattern

/**
 * A string with `{name}` and `{name|lower}` placeholders, filled from a rule's named regex groups.
 * That is all it can do: templates are data, they never run code.
 */
public class Template private constructor(
    private val parts: List<Part>,
) {
    private sealed interface Part {
        data class Text(
            val text: String,
        ) : Part

        data class Var(
            val name: String,
            val lower: Boolean,
        ) : Part
    }

    /** Names of all placeholders. */
    public val variables: Set<String> = parts.filterIsInstance<Part.Var>().map { it.name }.toSet()

    /** Fills the placeholders; a group that did not take part in the match counts as empty. */
    public fun render(
        groups: Map<String, String>,
        escape: (String) -> String = { it },
    ): String =
        buildString {
            parts.forEach { p ->
                when (p) {
                    is Part.Text -> append(p.text)
                    is Part.Var -> append(escape(groups[p.name].orEmpty().let { if (p.lower) it.lowercase() else it }))
                }
            }
        }

    public companion object {
        // RE2/J like every regex that touches registry data; java.util.regex and Android's ICU engine differ.
        private val PLACEHOLDER = Pattern.compile("""\{([A-Za-z][A-Za-z0-9_]*)(\|lower)?\}""")

        /** Parses [text]. Any other use of braces is plain text. */
        public fun parse(text: String): Template {
            val parts = mutableListOf<Part>()
            var last = 0
            val m = PLACEHOLDER.matcher(text)
            while (m.find()) {
                if (m.start() > last) parts += Part.Text(text.substring(last, m.start()))
                parts += Part.Var(m.group(1), m.group(2) != null)
                last = m.end()
            }
            if (last < text.length) parts += Part.Text(text.substring(last))
            return Template(parts)
        }

        /** Makes a value safe to put into a glob: wildcards become `?` (one arbitrary character). */
        public fun globEscape(value: String): String = value.replace('*', '?')
    }
}
