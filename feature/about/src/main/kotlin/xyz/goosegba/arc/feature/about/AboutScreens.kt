// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.about

import xyz.goosegba.arc.core.designsystem.ReleaseDot
import xyz.goosegba.arc.core.designsystem.LocalReleaseNotice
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
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.Divider
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GooseMark
import xyz.goosegba.arc.core.designsystem.brandBackground
import androidx.compose.ui.draw.drawBehind
import xyz.goosegba.arc.core.designsystem.PlatformBadge
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R

enum class AboutDoc { CHANGELOG, SOURCE, PRIVACY, CONTACT }

/** About page (F-ABT-01). All content is bundled and readable offline. */
@Composable
fun AboutScreen(versionName: String, channel: String, onBack: () -> Unit, onLicenses: () -> Unit, onDoc: (AboutDoc) -> Unit, onUpdate: (() -> Unit)? = null, onHistory: (() -> Unit)? = null, onFeedback: (() -> Unit)? = null) {
    PageScaffold(stringResource(R.string.page_about), onBack) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // App icon as on the launcher: brand background + goose head (D-036).
                Box(Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)).drawBehind { drawRect(brandBackground(size.width, size.height, size.width / 400f)) }, contentAlignment = Alignment.Center) { GooseMark(70.dp) }
                Spacer(Modifier.size(12.dp))
                Wordmark(150.dp)
                Text(stringResource(R.string.brand_cn_name), color = GaColors.Muted)
                Text(stringResource(R.string.about_version, versionName), color = GaColors.Ink, fontSize = 13.sp)
                // D-133 UI-D11: the build channel ("web" / "play") is build information, not shown to players any more
            }
        }
        item {
            TrayCard {
                if (onUpdate != null) {
                    ReleaseDot { SettingRow(stringResource(R.string.s_update), value = LocalReleaseNotice.current.status, onClick = onUpdate) }
                    Divider()
                }
                SettingRow(stringResource(R.string.about_changelog), onClick = onHistory ?: { onDoc(AboutDoc.CHANGELOG) })
                Divider()
                SettingRow(stringResource(R.string.about_source), onClick = { onDoc(AboutDoc.SOURCE) })
                Divider()
                SettingRow(stringResource(R.string.about_licenses), onClick = onLicenses)
                Divider()
                SettingRow(stringResource(R.string.about_privacy), onClick = { onDoc(AboutDoc.PRIVACY) })
                Divider()
                if (onFeedback != null) {
                    SettingRow(stringResource(R.string.s_feedback), onClick = onFeedback)
                    Divider()
                }
                SettingRow(stringResource(R.string.about_email), onClick = { onDoc(AboutDoc.CONTACT) })
            }
        }
        item { Text(stringResource(R.string.about_copyright), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(8.dp)) }
    }
}

@Composable
fun AboutDocScreen(doc: AboutDoc, versionName: String, sourceUrl: String = "", infoUrl: String = "", onBack: () -> Unit) {
    val (title, body) = when (doc) {
        AboutDoc.CHANGELOG -> R.string.about_changelog to R.string.about_changelog_body
        AboutDoc.SOURCE -> R.string.about_source to R.string.about_source_body
        AboutDoc.CONTACT -> R.string.about_email to R.string.about_contact_body
        AboutDoc.PRIVACY -> R.string.about_privacy to R.string.about_privacy_body
    }
    PageScaffold(stringResource(title), onBack) {
        item {
            TrayCard {
                SelectionContainer {
                    Text(if (doc == AboutDoc.CHANGELOG) stringResource(body, versionName) else stringResource(body), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
        // Only a version-bound release URL can represent complete corresponding source.
        val releaseSource = doc == AboutDoc.SOURCE && sourceUrl.startsWith("https://")
        val url = if (releaseSource) sourceUrl else infoUrl
        if (doc != AboutDoc.CHANGELOG && url.startsWith("https://")) {
            item {
                val label = if (doc == AboutDoc.SOURCE && !releaseSource) stringResource(R.string.about_source_info) else url
                val link = buildAnnotatedString { withLink(LinkAnnotation.Url(url)) { append(label) } }
                SelectionContainer {
                    Text(link, color = GaColors.Accent, fontSize = 14.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
        if (doc != AboutDoc.CHANGELOG) {
            item {
                SelectionContainer {
                    Text(stringResource(R.string.contact_address), color = GaColors.Ink,
                        fontSize = 16.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}

/** Third-party licences (F-ABT-02). */
@Composable
fun LicensesScreen(onBack: () -> Unit, onInventory: () -> Unit) {
    val ctx = LocalContext.current
    val components = remember { Notices.load(ctx) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var showText by remember { mutableStateOf<String?>(null) }
    PageScaffold(stringResource(R.string.lic_title), onBack) {
        item { SettingRow(stringResource(R.string.oss_title), onClick = onInventory) }
        item { Text(stringResource(R.string.lic_subtitle), color = GaColors.Muted, fontSize = 12.sp) }
        val list = components.getOrNull()
        if (list == null) {
            item { Text(stringResource(R.string.lic_load_failed), color = GaColors.Danger) }
        } else {
            items(list, key = { it.name }) { c ->
                val open = expanded == c.name
                TrayCard {
                    Row(Modifier.fillMaxWidth().clickable { expanded = if (open) null else c.name }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(GaColors.Surface2), contentAlignment = Alignment.Center) {
                            Text(c.name.take(2).uppercase(), fontWeight = FontWeight.Black, color = GaColors.Ink, fontSize = 12.sp)
                        }
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, color = GaColors.Ink, fontWeight = FontWeight.Bold)
                            Text(c.purpose, color = GaColors.Muted, fontSize = 12.sp)
                        }
                        val copyleft = c.category == "copyleft"
                        PlatformBadge(
                            c.licenseSpdx + " · " + stringResource(if (copyleft) R.string.lic_copyleft else R.string.lic_permissive),
                            if (copyleft) GaColors.Accent else androidx.compose.ui.graphics.Color(0xFF52B375),
                        )
                    }
                    if (open) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Kv(stringResource(R.string.lic_version), c.version)
                            Kv(stringResource(R.string.lic_holder), c.holder)
                            Kv(stringResource(R.string.lic_project), c.project)
                            Kv(stringResource(R.string.lic_source), c.source)
                            Kv(stringResource(R.string.lic_mods), c.modified ?: stringResource(R.string.lic_unmodified))
                            Text(
                                stringResource(R.string.lic_text) + " ›", color = GaColors.Accent,
                                modifier = Modifier.clickable { showText = if (showText == c.licenseFile) null else c.licenseFile }.padding(vertical = 8.dp),
                            )
                            if (showText == c.licenseFile) {
                                SelectionContainer {
                                    Text(
                                        runCatching { Notices.licenseText(ctx, c.licenseFile) }.getOrElse { ctx.getString(R.string.lic_load_failed) },
                                        fontFamily = FontFamily.Monospace, color = GaColors.Ink, style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Kv(k: String, v: String) {
    Row { Text("$k：", color = GaColors.Muted, fontSize = 12.sp); Text(v, color = GaColors.Ink, fontSize = 12.sp) }
}

@Composable
internal fun PageScaffold(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("pageList"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                    Text(title, style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                }
            }
            content()
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}
