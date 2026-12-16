// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import java.security.SecureRandom
import java.util.Base64

internal object FeedbackPolicy {
    const val maxMedia = 6 * 1024 * 1024
    val platforms = listOf("unknown", "gb", "gbc", "gba", "nds", "fc")
    val statuses = listOf("submitted", "accepted", "processing", "needs_info", "resolved")
    val categories = listOf("launch", "save", "video", "audio", "input", "speed", "translation", "network", "purchase", "feature", "other")
    fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(32).also { SecureRandom().nextBytes(it) })
    val authorization = Regex("[A-Za-z0-9_-]{43}")
    val identifier = Regex("FB_[A-Za-z0-9_-]{22}")
    fun contact(value: String) = value.isEmpty() || (value.length <= 254 &&
        !value.contains("..") && Regex("""[a-z0-9_+.-]+@[a-z0-9.-]+\.[a-z]{2,}""", RegexOption.IGNORE_CASE).matches(value))

    // Redact before preview and persistence. Contact is a separate, optional field.
    private val patterns = listOf(
        Regex("""(?is)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|\z)"""),
        Regex("""(?i)(?:https?://|file:/|content:/|[a-z]:[\\/]|/(?:sdcard|data|storage)/)\S+"""),
        Regex("""(?i)(?:bearer|basic|token|password|secret|验证码|verification code|口令|密码|api[_ -]?key)[\s=:：]+\S+"""),
        Regex("""(?i)\b(?:PAY|ORD|FB|cs|sk|re)_[a-z0-9_-]+"""),
        Regex("""[\w.+-]+@[\w.-]+"""),
        Regex("""(?<![0-9])[0-9]{6,}(?![0-9])"""),
        Regex("""[A-Za-z0-9_+/=-]{32,}"""),
    )
    fun scrub(raw: String): String {
        var s = raw.trim().replace(Regex("[\\p{Cc}&&[^\\n\\t]]|[\u202a-\u202e\u2066-\u2069]"), "")
        for (p in patterns) s = p.replace(s, "[…]")
        return s
    }
}
