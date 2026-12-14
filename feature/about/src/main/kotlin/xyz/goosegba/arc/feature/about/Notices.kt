// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.about

import android.content.Context
import org.json.JSONObject

/**
 * Third-party component notices bundled with the app (F-ABT-02). The asset `notices/components.json`
 * is generated at build time from `compliance/dependencies.json`, so the licence page and the audit
 * record cannot drift apart.
 */
data class Component(
    val name: String,
    val purpose: String,
    val version: String,
    val licenseSpdx: String,
    val category: String,
    val holder: String,
    val project: String,
    val source: String,
    val modified: String?,
    val licenseFile: String,
)

object Notices {
    fun load(context: Context): Result<List<Component>> = runCatching {
        val text = context.assets.open("notices/components.json").bufferedReader().use { it.readText() }
        val arr = JSONObject(text).getJSONArray("components")
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Component(
                name = o.getString("name"), purpose = o.optString("purpose"), version = o.getString("version"),
                licenseSpdx = o.getString("license"), category = o.optString("category", "permissive"),
                holder = o.optString("copyright"), project = o.optString("project"), source = o.optString("source"),
                modified = o.optString("modifications").takeIf { it.isNotBlank() && it != "none" },
                licenseFile = o.getString("licenseFile"),
            )
        }
    }

    fun licenseText(context: Context, file: String): String =
        context.assets.open("notices/licenses/$file").bufferedReader().use { it.readText() }
}
