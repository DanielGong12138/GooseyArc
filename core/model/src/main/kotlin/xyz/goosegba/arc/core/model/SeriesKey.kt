// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.util.Locale

/**
 * Version grouping (F-LIB-10): same platform + same title after removing bracket tags, a trailing
 * version number and suffixes such as 修复版 / 测试版 / beta / final.
 *
 * Written from the behaviour description in FUNCTIONAL_SPEC F-LIB-10 only.
 * A bare trailing integer ("Game 2") is NOT treated as a version, so sequels are not merged.
 */
object SeriesKey {
    private val bracketTag = Regex("""[\(（\[【][^\)）\]】]*[\)）\]】]""")
    private val suffix = Regex("""(?i)(?:[\s_\-]+(?:beta|final|fixed|fix|alpha)|\s*(?:修复版|测试版))$""")
    private val trailingVersion = Regex("""(?i)[\s_\-]*(?:v\d+(?:\.\d+)*[a-z]?|\d+\.\d+(?:\.\d+)*[a-z]?)$""")
    private val versionFinder = Regex("""(?i)(?<![\w.])(v\d+(?:\.\d+)*|\d+\.\d+(?:\.\d+)*)(?![\w.])""")

    fun of(platform: Platform, title: String): String =
        platform.filterGroup.name + "|" + baseTitle(title)

    fun baseTitle(title: String): String {
        var t = bracketTag.replace(title, " ").trim()
        while (true) {
            val next = trailingVersion.replace(suffix.replace(t, ""), "").trim()
            if (next == t || next.isEmpty()) break
            t = next
        }
        return t.replace(Regex("""\s+"""), " ").lowercase(Locale.ROOT)
    }

    /** Version label shown under a cartridge, e.g. "v1.2" (UI_SPEC §5.2). */
    fun versionLabel(title: String): String? {
        val stripped = bracketTag.replace(title, " ")
        val raw = versionFinder.findAll(stripped).lastOrNull()?.value ?: return null
        return if (raw.startsWith("v", ignoreCase = true)) raw.lowercase(Locale.ROOT) else "v$raw"
    }
}
