// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.json.JSONObject

/**
 * Key layout file (F-INP-07): GooseyArc's own JSON format. Old third-party formats are not read (OPEN_QUESTIONS Q-F04).
 *
 * Version 2 (editor phase 3):
 * {"format":"gooseyarc-pad-layout","version":2,
 *  "family":"GBA",                       platform family the layout belongs to (GB = GB + GBC)
 *  "orientation":"landscape"|"portrait", the direction it was made for (may be missing in hand-written / old files)
 *  "preset":"PORTRAIT_BALANCED"|null,    NDS layout kind it was made for (null = the family layout)
 *  "layout":{…PadLayout.toJson()…},       keys (position, size, opacity), picture place, custom / turbo / combo keys
 *  "nds":{"kind":"STACKED","swapped":false,"screens":{"TOP":{"x":..,"y":..,"w":..},"BOTTOM":{…}},"pipAlpha":70}  optional,
 *  "variant":"LEFT"|"RIGHT"|"MIRROR"     optional (E3-F): a single-hand / mirrored layout; missing = the original}
 * Older readers ignore "variant" (unknown fields are skipped), so a file stays readable by every version-2 reader.
 *
 * Version 1 files (batch 6) are read too. The file is data only: known fields are read into typed values, everything
 * else is ignored, nothing in it is ever executed. Background images are never embedded (owner rule, editor phase 3);
 * a background is referred to only by the user's own choice on this device.
 */
object LayoutFile {
    const val FORMAT = "gooseyarc-pad-layout"
    const val VERSION = 2
    const val DEFAULT_NAME = "按键布局.json"
    /** A layout file is a few KB; anything far larger is not one. */
    const val MAX_BYTES = 256 * 1024

    /** NDS screen part of a file: positions as fractions of the view (same as the per-game NDS prefs). */
    /** [pipAlpha]: E4-E floating-screen opacity of a PIP layout (30–100; absent in older files and other layouts). */
    data class NdsPart(val kind: NdsLayoutKind?, val swapped: Boolean, val screens: Map<NdsScreen, NormScreen>, val pipAlpha: Int? = null)

    /** A background named by its local id only (the picture itself is never written into a layout file). */
    data class BgRef(val id: String, val name: String)

    fun encode(family: LayoutFamily, landscape: Boolean, layout: PadLayout, preset: NdsLayoutKind? = null, nds: NdsPart? = null, background: BgRef? = null, variant: LayoutVariant = LayoutVariant.STANDARD): String = JSONObject().apply {
        put("format", FORMAT); put("version", VERSION)
        put("family", family.name); put("orientation", if (landscape) "landscape" else "portrait")
        put("preset", preset?.name ?: JSONObject.NULL)
        if (variant != LayoutVariant.STANDARD) put("variant", variant.name)
        put("layout", JSONObject(layout.toJson()))
        if (background != null) put("background", JSONObject().put("id", background.id).put("name", background.name))
        if (nds != null) put("nds", JSONObject().apply {
            put("kind", nds.kind?.name ?: JSONObject.NULL); put("swapped", nds.swapped)
            if (nds.pipAlpha != null) put("pipAlpha", nds.pipAlpha)
            put("screens", JSONObject().apply {
                for ((s, n) in nds.screens) put(s.name, JSONObject().put("x", n.cx.toDouble()).put("y", n.cy.toDouble()).put("w", n.w.toDouble()))
            })
        })
    }.toString(2)

    sealed interface Result {
        /** [landscape] null = the file does not say which direction it is for (the player chooses, nothing is guessed). */
        data class Ok(val family: LayoutFamily, val landscape: Boolean?, val json: String, val preset: NdsLayoutKind?, val nds: NdsPart?, val version: Int, val background: BgRef? = null, val variant: LayoutVariant = LayoutVariant.STANDARD) : Result
        /** Not a GooseyArc layout file, damaged, or too large. */
        data object Unreadable : Result
        data class WrongFamily(val family: String) : Result
        /** Made by a newer GooseyArc ([version] > [VERSION]). */
        data class TooNew(val version: Int) : Result
    }

    /** Parses a file; the layout itself is applied with [PadLayout.fromJson] on the target orientation's defaults. */
    fun decode(text: String?, expected: LayoutFamily): Result = try {
        require(text != null && text.length <= MAX_BYTES)
        val o = JSONObject(text)
        require(o.optString("format") == FORMAT)
        val version = o.optInt("version", -1)
        when {
            version > VERSION -> Result.TooNew(version)
            version < 1 -> Result.Unreadable
            else -> {
                val fam = o.getString("family")
                val f = LayoutFamily.entries.firstOrNull { it.name == fam }
                val layout = o.getJSONObject("layout")
                require(layout.has("keys") || layout.length() > 0)
                // The layout must parse with the family's defaults; a malformed key list makes the file unreadable.
                PadLayout.fromJson(layout.toString(), PadLayout.default(f ?: expected, true))
                val orientation = when (o.optString("orientation")) { "landscape" -> true; "portrait" -> false; else -> null }
                val preset = o.optString("preset").takeIf { it.isNotEmpty() && it != "null" }?.let { p -> NdsLayoutKind.entries.firstOrNull { it.name == p } }
                val nds = o.optJSONObject("nds")?.let { n ->
                    val screens = n.optJSONObject("screens")?.let { sc ->
                        NdsScreen.entries.mapNotNull { s ->
                            sc.optJSONObject(s.name)?.let { j -> s to NdsScreens.clamp(NormScreen(j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.getDouble("w").toFloat())) }
                        }.toMap()
                    } ?: emptyMap()
                    val alpha = if (n.has("pipAlpha")) n.optInt("pipAlpha", NdsScreens.PIP_ALPHA_DEFAULT).coerceIn(NdsScreens.PIP_ALPHA_MIN, 100) else null
                    NdsPart(n.optString("kind").let { k -> NdsLayoutKind.entries.firstOrNull { it.name == k } }, n.optBoolean("swapped", false), screens, alpha)
                }
                val bg = o.optJSONObject("background")?.let { b -> b.optString("id").takeIf { it.matches(Regex("[a-z0-9]{1,24}")) }?.let { BgRef(it, b.optString("name").take(40)) } }
                when (f) {
                    null -> Result.Unreadable
                    expected -> Result.Ok(f, orientation, layout.toString(), preset, nds, version, bg, LayoutVariant.of(o.optString("variant").takeIf { it.isNotEmpty() }))
                    else -> Result.WrongFamily(fam)
                }
            }
        }
    } catch (e: Exception) {
        Result.Unreadable
    }
}

/**
 * Device tests only: when set, the editor's export / import buttons use these files instead of opening the
 * system file picker (the picker itself is the platform's DocumentsUI and is not part of this app).
 */
object LayoutFileTestHook {
    @Volatile var exportUri: android.net.Uri? = null
    @Volatile var importUri: android.net.Uri? = null
}
