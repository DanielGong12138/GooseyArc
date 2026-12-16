// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.about

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

/**
 * "Open-source licences" page: every component shipped in this package with its source, copyright
 * and full licence text. Data comes from `notices/inventory.json`, a build-time selection from
 * `compliance/components.json` (the same file the release gate `tools/check_licenses.py` checks), and
 * the texts from `notices/licenses/` (copy of `licenses/`), so page, audit record and package agree.
 */
data class OssComponent(
    val id: String,
    val name: String,
    val group: String,
    val purpose: String,
    val version: String,
    val license: String?,
    val licenseFiles: List<String>,
    val copyright: String,
    val source: String,
    val modifications: String,
    val status: String,
    val scope: String = "shipped",
)

object OssInventory {
    const val ROUTE = "oss-licenses"
    val groups = listOf("app", "core", "library", "brand", "data")

    /** Internal audit scopes in debug inventories. Never rendered as current dependencies. */
    val reviewScopes = setOf("candidate", "not-shipped")

    /**
     * Components packaged only in internal test builds (D-078, e.g. mGBA). They are listed as part of this package only
     * when their native library is really inside it (debug builds); a release package does not contain them.
     */
    val internalLibraries = mapOf(
        "core-binjnes" to "ga_fc", "fc-adapter" to "ga_fc",
        "core-mgba" to "ga_mgba", "mgba-blip-buf" to "ga_mgba", "mgba-inih" to "ga_mgba", "mgba-hash-crc32" to "ga_mgba", "mgba-adapter" to "ga_mgba",
        // D-133: melonDS (internal builds only) and the parts compiled into libga_melonds.so
        "core-melonds" to "ga_melonds", "melonds-freebios" to "ga_melonds", "melonds-fatfs" to "ga_melonds", "melonds-sha1" to "ga_melonds",
        "melonds-tiny-aes-c" to "ga_melonds", "melonds-xxhash" to "ga_melonds", "melonds-teakra" to "ga_melonds", "melonds-blip-buf" to "ga_melonds",
        "melonds-adapter" to "ga_melonds",
    )

    // Model notices follow the actual assets, including builds with no translation pack.
    val modelAssets = mapOf(
        "m2m100-418m" to setOf("weights.gam", "bpe.gam"),
        "braille-ml-v2" to setOf("braille.gam"),
    )

    fun packaged(context: Context, id: String): Boolean {
        if (id in setOf("ocr-paddle", "ocr-ort", "ocr-1ds", "ocr-eigen")) {
            return "inventory.json" in context.assets.list("ocr").orEmpty()
        }
        modelAssets[id]?.let { files ->
            // Show the licence even for a partial pack. Build verification rejects incomplete packs.
            return context.assets.list("translation").orEmpty().any { it in files }
        }
        val lib = internalLibraries[id] ?: return false
        val loader = context.classLoader as? dalvik.system.BaseDexClassLoader ?: return false
        return loader.findLibrary(lib) != null
    }

    /** True for a component inside this package: "shipped", or "internal-test" whose library or model is present. */
    fun inPackage(context: Context, c: OssComponent) = c.scope == "shipped" || (c.scope == "internal-test" && packaged(context, c.id))

    /** Components with scope "shipped", in the language given ("zh" uses the *_zh fields when present). */
    fun load(context: Context, lang: String): Result<List<OssComponent>> = loadAll(context, lang).map { l -> l.filter { inPackage(context, it) } }

    /** Shipped components plus the not-integrated candidates / data sources. */
    fun loadAll(context: Context, lang: String): Result<List<OssComponent>> = runCatching {
        val text = context.assets.open("notices/inventory.json").bufferedReader().use { it.readText() }
        val base = parse(text, lang)
        if ("inventory.json" !in context.assets.list("ocr").orEmpty()) return@runCatching base
        val extra = context.assets.open("ocr/inventory.json").bufferedReader().use { parse(it.readText(), lang) }
        base + extra
    }

    fun parse(json: String, lang: String): List<OssComponent> {
        val arr = JSONObject(json).getJSONArray("components")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("scope") == "shipped" || it.optString("scope") == "internal-test" || it.optString("scope") in reviewScopes }
            .map { o ->
                fun loc(key: String) = o.optString("${key}_$lang").takeIf { lang != "en" && it.isNotBlank() } ?: o.optString(key)
                OssComponent(
                    id = o.getString("id"), name = loc("name"), group = o.optString("group", "app"), purpose = loc("purpose"),
                    version = o.optString("version"), license = if (o.isNull("license")) null else o.optString("license"),
                    licenseFiles = o.optJSONArray("licenseFiles").strings(), copyright = o.optString("copyright"),
                    source = o.optString("source"), modifications = o.optString("modifications"),
                    status = o.optString("status", "UNKNOWN"),
                    scope = o.optString("scope"),
                )
            }
    }

    fun licenseText(context: Context, file: String): String {
        val path = if (file.startsWith("ocr/") || file.startsWith("notices/ocr-ort/")) file else "notices/licenses/$file"
        return context.assets.open(path).bufferedReader().use { it.readText() }
    }

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
}

@Composable
fun OpenSourceLicensesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lang = stringResource(R.string.oss_lang)
    val loaded = remember(lang) { OssInventory.loadAll(ctx, lang) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var openText by remember { mutableStateOf<Pair<String, String>?>(null) } // component id to licence file
    // Same page frame as About → third-party licences (accepted settings / about visual design).
    PageScaffold(stringResource(R.string.oss_title), onBack) {
        item { TrayCard { Text(stringResource(R.string.oss_intro), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(12.dp)) } }
        val all = loaded.getOrNull()
        if (all == null) {
            item { Text(stringResource(R.string.lic_load_failed), color = GaColors.Danger) }
        } else {
            val list = all.filter { OssInventory.inPackage(ctx, it) }
            item { Text(stringResource(R.string.oss_count, list.size), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.testTag("ossCount")) }
            for (g in OssInventory.groups) {
                val inGroup = list.filter { it.group == g }
                if (inGroup.isEmpty()) continue
                item(key = "h-$g") { GroupTitle(stringResource(groupTitle(g))) }
                items(inGroup, key = { it.id }) { c ->
                    ComponentCard(c, expanded == c.id, openText, onToggle = { expanded = if (expanded == c.id) null else c.id }) { file ->
                        openText = if (openText == c.id to file) null else c.id to file
                    }
                }
            }
        }
        item { Text(stringResource(R.string.oss_source_note), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp).testTag("ossSourceNote")) }
        item { Text(stringResource(R.string.oss_trademark_note), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
    }
}

@Composable
private fun GroupTitle(t: String) =
    Text(t, color = GaColors.Muted, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, start = 4.dp))

@Composable
private fun ComponentCard(c: OssComponent, open: Boolean, openText: Pair<String, String>?, onToggle: () -> Unit, onText: (String) -> Unit) {
    val ctx = LocalContext.current
    TrayCard {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(10.dp).testTag("oss-" + c.id), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(GaColors.Surface2), contentAlignment = Alignment.Center) {
                Text(c.name.filter { it.isLetterOrDigit() }.take(2).uppercase(), fontWeight = FontWeight.Black, color = GaColors.Ink, fontSize = 12.sp)
            }
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(breakAtDots(c.name), color = GaColors.Ink, fontWeight = FontWeight.Bold)
                Text(c.license ?: stringResource(R.string.oss_no_licence), color = GaColors.Muted, fontSize = 12.sp)
            }
        }
        if (open) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(c.purpose, color = GaColors.Muted, fontSize = 12.sp)
                Kv(stringResource(R.string.lic_version), c.version)
                Kv(stringResource(R.string.lic_holder), c.copyright)
                Kv(stringResource(R.string.lic_source), c.source)
                Kv(stringResource(R.string.lic_mods), c.modifications)
                c.licenseFiles.forEach { file ->
                    Text(
                        stringResource(R.string.lic_text) + " · " + file + " ›", color = GaColors.Accent,
                        modifier = Modifier.clickable { onText(file) }.padding(vertical = 8.dp),
                    )
                    if (openText == c.id to file) {
                        SelectionContainer {
                            Text(
                                runCatching { OssInventory.licenseText(ctx, file) }.getOrElse { ctx.getString(R.string.lic_load_failed) },
                                fontFamily = FontFamily.Monospace, color = GaColors.Ink, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Kv(k: String, v: String) {
    if (v.isBlank()) return
    Row { Text("$k：", color = GaColors.Muted, fontSize = 12.sp); Text(v, color = GaColors.Ink, fontSize = 12.sp) }
}

private fun groupTitle(g: String) = when (g) {
    "core" -> R.string.oss_group_core
    "library" -> R.string.oss_group_library
    "brand" -> R.string.oss_group_brand
    "data" -> R.string.oss_group_data
    else -> R.string.oss_group_app
}

/** D-133 UI-D24: a long package name may wrap only after a '.', ':' or '-' (a zero-width space), never inside a word. */
internal fun breakAtDots(name: String): String = name.replace(Regex("([.:-])(?=\\S)"), "$1\u200B")
