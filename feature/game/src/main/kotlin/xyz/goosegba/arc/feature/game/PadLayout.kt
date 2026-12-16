// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.Buttons

/*
 * Virtual-pad layout model (INPUT_SPEC §1, §2, §5). Positions are fractions of the whole screen
 * (0–1, key centre); sizes are dp at scale 1.0. Defaults follow INPUT_SPEC §2 where the 1.6-rc5
 * screenshots agree, and the measured screenshots where they differ (S04-01 / S04-02 / S04-07):
 * SELECT / START sit at 0.33 / 0.67 (landscape) and 0.30 / 0.70 with the menu key between them (portrait).
 */

/** Keys of the default layout. The D-pad moves and scales as one unit (INPUT_SPEC §5). */
enum class PadKey(val bits: Int, val label: String) {
    DPAD(0, ""),
    A(Buttons.A, "A"),
    B(Buttons.B, "B"),
    X(Buttons.X, "X"),
    Y(Buttons.Y, "Y"),
    L(Buttons.L, "L"),
    R(Buttons.R, "R"),
    SELECT(Buttons.SELECT, "SELECT"),
    START(Buttons.START, "START"),
    MENU(0, "☰"),
    REWIND(0, "⟲"),
    FF(0, ""),
    /** NDS ⇅ key: exchange positions / switch main screen / show other screen (NDS_SPEC §3); label follows the layout. */
    SWAP(0, "⇅"),
}

/** Layout families saved separately (INPUT_SPEC §5 "NDS 单独保存"; GB / GBC have no L / R). */
enum class LayoutFamily(val platform: Platform, val label: String) {
    GB(Platform.GB, "GB / GBC"), GBA(Platform.GBA, "GBA"), NDS(Platform.NDS, "NDS"), FC(Platform.FC, "FC");
    val twoButton get() = this == GB || this == FC

    companion object {
        val settingsOrder = listOf(GBA, GB, NDS, FC)
        fun of(p: Platform): LayoutFamily = when (p.filterGroup) {
            Platform.GB, Platform.GBC -> GB
            Platform.FC -> FC
            Platform.NDS -> NDS
            else -> GBA
        }
    }
}

/** User-added keys (INPUT_SPEC §5 "加按键 / 加连点 / 加组合键"). */
enum class CustomKind { BUTTON, TURBO, COMBO }

/**
 * [vertical] (editor phase 3, owner): the fast-forward dial stands upright (1× at the bottom, 8× at the top); other keys
 * ignore it. Saved per layout like position and size.
 */
data class Placement(val cx: Float, val cy: Float, val scale: Float = 1f, val alpha: Float? = null, val vertical: Boolean = false)

/**
 * A key the player added. [kind] and [bits] are what it does; [label] is the automatic name ("A", "连A", "A+B").
 * [name] is the player's own display name (owner 2026-12-02): display only, it never changes the mapping, the combo or
 * the turbo; several keys may share a name (they stay apart by [id]). null = the automatic name.
 */
data class CustomKey(val id: String, val kind: CustomKind, val bits: Int, val label: String, val place: Placement, val name: String? = null) {
    /** What the key shows. */
    val shown: String get() = name ?: label
}

/** Display names of added keys: Chinese, English, digits and common symbols, at most [MAX] visible characters. */
object CustomKeyNames {
    const val MAX = 8
    /** Visible characters (grapheme clusters), so "组合1" is 3 and an accented letter is 1. */
    fun count(s: String): Int {
        val it = java.text.BreakIterator.getCharacterInstance(); it.setText(s)
        var n = 0; while (it.next() != java.text.BreakIterator.DONE) n++
        return n
    }
    /** Drops line breaks, control and invisible format characters, trims, and keeps the first [MAX] visible characters. */
    fun clean(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val t = Character.getType(cp)
            val drop = Character.isISOControl(cp) || t == Character.FORMAT.toInt() || t == Character.LINE_SEPARATOR.toInt() ||
                t == Character.PARAGRAPH_SEPARATOR.toInt() || t == Character.PRIVATE_USE.toInt() || t == Character.UNASSIGNED.toInt()
            if (!drop) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        val s = sb.toString().trim()
        val it = java.text.BreakIterator.getCharacterInstance(); it.setText(s)
        var end = 0; var n = 0
        while (n < MAX) { val e = it.next(); if (e == java.text.BreakIterator.DONE) break; end = e; n++ }
        return s.substring(0, end).trim()
    }
    /** The value to store: a cleaned name, or null (= the automatic name) when nothing visible is left. */
    fun stored(raw: String?): String? = raw?.let { clean(it) }?.takeIf { it.isNotEmpty() }
}

data class PadLayout(
    val keys: Map<PadKey, Placement>,
    val custom: List<CustomKey> = emptyList(),
    /** Distance between the face buttons, 0.8–1.4 around their common centre ("按键间距"). */
    val faceSpacing: Float = 1f,
    /** Separate opacity for the fast-forward dial (INPUT_SPEC §5), null = global opacity. */
    val ffAlpha: Float? = null,
    /** D-pad drawn as a cross (true) or the disc (false); null = the layout's own default (portrait preset D: cross). */
    val cross: Boolean? = null,
    /**
     * Editor upgrade (X-EDIT-06): the GB / GBC / GBA picture moved or resized in the editor, as centre and width
     * fractions of the view (height follows the platform aspect); null = the machine's default place.
     */
    val screen: NormScreen? = null,
) {
    fun toJson(): String = JSONObject().apply {
        put("v", 1)
        put("spacing", faceSpacing.toDouble())
        ffAlpha?.let { put("ffAlpha", it.toDouble()) }
        cross?.let { put("cross", it) }
        screen?.let { put("screen", JSONObject().put("x", it.cx.toDouble()).put("y", it.cy.toDouble()).put("w", it.w.toDouble())) }
        put("keys", JSONObject().apply { keys.forEach { (k, p) -> put(k.name, p.json()) } })
        put("custom", JSONArray().apply {
            custom.forEach { c -> put(JSONObject().put("id", c.id).put("kind", c.kind.name).put("bits", c.bits).put("label", c.label).put("p", c.place.json()).apply { c.name?.let { put("name", it) } }) }
        })
    }.toString()

    companion object {
        private fun Placement.json() = JSONObject().put("x", cx.toDouble()).put("y", cy.toDouble()).put("s", scale.toDouble()).apply { alpha?.let { put("a", it.toDouble()) }; if (vertical) put("vert", true) }
        private fun JSONObject.placement() = Placement(getDouble("x").toFloat(), getDouble("y").toFloat(), optDouble("s", 1.0).toFloat(), if (has("a")) getDouble("a").toFloat() else null, optBoolean("vert", false))

        /** Parses a saved layout on top of [defaults] (unknown or missing keys fall back to the default). */
        fun fromJson(json: String?, defaults: PadLayout): PadLayout {
            if (json.isNullOrBlank()) return defaults
            return runCatching {
                val o = JSONObject(json)
                val saved = o.optJSONObject("keys")
                val keys = defaults.keys.mapValues { (k, d) -> saved?.optJSONObject(k.name)?.placement() ?: d }
                val arr = o.optJSONArray("custom") ?: JSONArray()
                val custom = (0 until arr.length()).map { i ->
                    val c = arr.getJSONObject(i)
                    // "name" is optional: layouts and files from before 2026-12-02 have none (= the automatic name)
                    CustomKey(c.getString("id"), CustomKind.valueOf(c.getString("kind")), c.getInt("bits"), c.getString("label"), c.getJSONObject("p").placement(),
                        name = if (c.has("name") && !c.isNull("name")) CustomKeyNames.stored(c.optString("name")) else null)
                }
                PadLayout(keys, custom, o.optDouble("spacing", 1.0).toFloat().coerceIn(MIN_SPACING, MAX_SPACING), if (o.has("ffAlpha")) o.getDouble("ffAlpha").toFloat() else null,
                    if (o.has("cross")) o.getBoolean("cross") else defaults.cross,
                    o.optJSONObject("screen")?.let { s -> NormScreen(s.getDouble("x").toFloat(), s.getDouble("y").toFloat(), s.getDouble("w").toFloat()) } ?: defaults.screen)
            }.getOrDefault(defaults)
        }

        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2.0f
        const val MIN_SPACING = 0.8f
        const val MAX_SPACING = 1.4f

        /** Default layouts (INPUT_SPEC §2 + measured baseline). */
        fun default(family: LayoutFamily, landscape: Boolean): PadLayout {
            if (family == LayoutFamily.FC) return FittedLayouts.fc(
                if (landscape) LayoutCanvas(800f, 360f, 1f) else LayoutCanvas(360f, 800f, 1f), landscape)
            val k = LinkedHashMap<PadKey, Placement>()
            when {
                family == LayoutFamily.NDS && landscape -> {
                    // Measured on S08-01…S08-04 (same in all four layouts): full-size keys over the screens,
                    // ⇅ pill + ☰ under the dial at the top right; the rewind key is hidden until rewind is on.
                    k[PadKey.DPAD] = Placement(0.0965f, 0.778f); k[PadKey.A] = Placement(0.96f, 0.778f); k[PadKey.B] = Placement(0.915f, 0.898f)
                    k[PadKey.X] = Placement(0.915f, 0.658f); k[PadKey.Y] = Placement(0.87f, 0.778f)
                    k[PadKey.L] = Placement(0.085f, 0.36f); k[PadKey.R] = Placement(0.915f, 0.36f)
                    k[PadKey.SELECT] = Placement(0.30f, 0.917f); k[PadKey.START] = Placement(0.70f, 0.917f)
                    k[PadKey.FF] = Placement(0.9135f, 0.069f); k[PadKey.SWAP] = Placement(0.884f, 0.20f); k[PadKey.MENU] = Placement(0.965f, 0.20f)
                    k[PadKey.REWIND] = Placement(0.79f, 0.069f)
                }
                family == LayoutFamily.NDS -> {
                    // Measured on S08-06…S08-09: keys below the screens, dial bottom-left, ☰ bottom-right.
                    k[PadKey.DPAD] = Placement(0.22f, 0.80f); k[PadKey.A] = Placement(0.90f, 0.80f); k[PadKey.B] = Placement(0.80f, 0.875f)
                    k[PadKey.X] = Placement(0.80f, 0.724f); k[PadKey.Y] = Placement(0.698f, 0.80f)
                    k[PadKey.L] = Placement(0.122f, 0.665f); k[PadKey.R] = Placement(0.88f, 0.665f)
                    k[PadKey.SELECT] = Placement(0.38f, 0.954f); k[PadKey.START] = Placement(0.62f, 0.954f); k[PadKey.MENU] = Placement(0.86f, 0.954f)
                    k[PadKey.FF] = Placement(0.163f, 0.954f, 0.68f); k[PadKey.SWAP] = Placement(0.50f, 0.80f)
                    k[PadKey.REWIND] = Placement(0.50f, 0.665f)
                }
                landscape -> {
                    k[PadKey.DPAD] = Placement(0.154f, 0.709f); k[PadKey.A] = Placement(0.91f, 0.80f); k[PadKey.B] = Placement(0.80f, 0.88f)
                    if (family == LayoutFamily.GBA) { k[PadKey.L] = Placement(0.085f, 0.10f); k[PadKey.R] = Placement(0.915f, 0.10f) }
                    k[PadKey.SELECT] = Placement(0.33f, 0.898f); k[PadKey.START] = Placement(0.67f, 0.898f)
                    k[PadKey.MENU] = Placement(0.94f, 0.50f); k[PadKey.FF] = Placement(0.5f, 0.06f); k[PadKey.REWIND] = Placement(0.3865f, 0.058f)
                }
                else -> {
                    k[PadKey.DPAD] = Placement(0.22f, 0.74f); k[PadKey.A] = Placement(0.86f, 0.70f); k[PadKey.B] = Placement(0.68f, 0.78f)
                    if (family == LayoutFamily.GBA) { k[PadKey.L] = Placement(0.12f, 0.53f); k[PadKey.R] = Placement(0.88f, 0.53f) }
                    k[PadKey.SELECT] = Placement(0.30f, 0.925f); k[PadKey.START] = Placement(0.70f, 0.925f); k[PadKey.MENU] = Placement(0.50f, 0.925f)
                    k[PadKey.FF] = Placement(0.5f, 0.53f); k[PadKey.REWIND] = Placement(0.295f, 0.53f)
                }
            }
            return PadLayout(k)
        }
    }
}

/** Base key sizes in dp at scale 1.0, measured on S04-01 (landscape) and S04-02 (portrait). */
object PadSizes {
    fun of(key: PadKey, landscape: Boolean): Pair<Float, Float> = when (key) {
        PadKey.DPAD -> if (landscape) 164f to 164f else 112f to 112f
        PadKey.A, PadKey.B, PadKey.X, PadKey.Y -> if (landscape) 73f to 73f else 56f to 56f
        PadKey.L, PadKey.R -> if (landscape) 130f to 55f else 89f to 41f
        PadKey.SELECT, PadKey.START -> if (landscape) 82f to 32f else 62f to 27f
        PadKey.MENU -> 46f to 46f
        PadKey.REWIND -> 33f to 33f
        PadKey.FF -> 130f to 40f
        PadKey.SWAP -> if (landscape) 98f to 37f else 67f to 25f // S08-01 / S08-06
    }

    /** Keys added in the editor are the same size as B in the current style (batch 4 follow-up). */
    fun custom(landscape: Boolean): Pair<Float, Float> = of(PadKey.B, landscape)
}
