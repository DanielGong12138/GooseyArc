// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R

/** E3-F: the name of a layout variant (editor title, layout menu). */
@Composable
fun variantName(v: LayoutVariant): String = stringResource(
    when (v) {
        LayoutVariant.STANDARD -> R.string.ep_variant_std
        LayoutVariant.LEFT -> R.string.ep_variant_left
        LayoutVariant.RIGHT -> R.string.ep_variant_right
        LayoutVariant.MIRROR -> R.string.ep_variant_mirror
    },
)

/**
 * The layout menu's E3-F rows ("布局方案"): the layout in use for this family and direction (original / left hand /
 * right hand / the saved mirror), one-tap mirroring, and — after a mirror replaced the layout — going back to it.
 */
@Composable
fun variantActions(
    current: LayoutVariant, mirrorSaved: Boolean, oneHand: Boolean, canUndo: Boolean, inMirror: Boolean,
    onPick: (LayoutVariant) -> Unit, onMirror: () -> Unit, onUndo: () -> Unit,
): List<SheetAction> {
    val cur = stringResource(R.string.ep_variant_in_use)
    fun desc(v: LayoutVariant, d: String? = null) = if (v == current) cur else d
    val list = ArrayList<SheetAction>()
    list += SheetAction("▣", stringResource(R.string.ep_variant_std), desc(LayoutVariant.STANDARD), accent = current == LayoutVariant.STANDARD, divider = true, tag = "variantStd") { onPick(LayoutVariant.STANDARD) }
    list += SheetAction("◧", stringResource(R.string.ep_variant_left), desc(LayoutVariant.LEFT, if (oneHand) null else stringResource(R.string.ep_variant_unsupported)), enabled = oneHand, accent = current == LayoutVariant.LEFT, tag = "variantLeft") { onPick(LayoutVariant.LEFT) }
    list += SheetAction("◨", stringResource(R.string.ep_variant_right), desc(LayoutVariant.RIGHT, if (oneHand) null else stringResource(R.string.ep_variant_unsupported)), enabled = oneHand, accent = current == LayoutVariant.RIGHT, tag = "variantRight") { onPick(LayoutVariant.RIGHT) }
    if (mirrorSaved || current == LayoutVariant.MIRROR) list += SheetAction("⇋", stringResource(R.string.ep_variant_mirror), desc(LayoutVariant.MIRROR), accent = current == LayoutVariant.MIRROR, tag = "variantMirror") { onPick(LayoutVariant.MIRROR) }
    list += SheetAction("⇆", stringResource(R.string.ep_mirror), null, enabled = !inMirror, divider = true, tag = "schemeMirror") { onMirror() }
    if (canUndo) list += SheetAction("↺", stringResource(R.string.ep_mirror_undo), stringResource(R.string.ep_mirror_undo_desc), tag = "schemeMirrorUndo") { onUndo() }
    return list
}

/**
 * Mirror preview (E3-F): what moves (every control / only the chosen one), the picture's place (GB / GBC / GBA; off by
 * default), a before / after look, then cancel, replace the layout (asks first) or keep it as its own mirrored layout.
 */
@Composable
internal fun MirrorPreviewBar(
    m: MirrorDraftUi, pickName: String?, pictureOption: Boolean, canSaveNew: Boolean,
    onChange: (MirrorDraftUi) -> Unit, onCancel: () -> Unit, onReplace: () -> Unit, onSaveNew: () -> Unit, modifier: Modifier,
) {
    Column(
        modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(14.dp)).background(GaColors.Tray.copy(alpha = 0.95f))
            .border(1.dp, GaColors.Accent, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 10.dp).testTag("mirrorPreview"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.ep_mirror_preview), color = GaColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            Seg(stringResource(R.string.ep_mirror_view_new), !m.showOriginal, "mirrorViewNew") { onChange(m.copy(showOriginal = false)) }
            Seg(stringResource(R.string.ep_mirror_view_orig), m.showOriginal, "mirrorViewOrig") { onChange(m.copy(showOriginal = true)) }
            Box(Modifier.padding(horizontal = 4.dp))
            Seg(stringResource(R.string.ep_mirror_all), m.only == null, "mirrorAll") { onChange(m.copy(only = null)) }
            if (pickName != null) Seg(stringResource(R.string.ep_mirror_selected, pickName), m.only != null, "mirrorSelected") { onChange(m.copy(only = setOf("pick"))) }
            if (pictureOption) Seg(stringResource(R.string.ep_mirror_picture), m.picture, "mirrorPicture") { onChange(m.copy(picture = !m.picture)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Btn(stringResource(R.string.ep_mirror_cancel), "mirrorCancel", false, onCancel)
            Btn(stringResource(R.string.ep_mirror_replace), "mirrorReplaceBtn", !canSaveNew, onReplace)
            if (canSaveNew) Btn(stringResource(R.string.ep_mirror_save_new), "mirrorSaveNew", true, onSaveNew)
        }
    }
}

/** What the bar shows and changes (the editor keeps the layout itself). */
internal data class MirrorDraftUi(val only: Set<String>?, val picture: Boolean, val showOriginal: Boolean)

@Composable
private fun Seg(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(if (on) GaColors.Accent else Color(0xFF3A4350))
            .clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 12.sp, color = if (on) GaColors.OnAccent else GaColors.Ink, maxLines = 1) }
}

@Composable
private fun Btn(text: String, tag: String, primary: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
            .then(if (primary) Modifier.background(GaColors.Accent) else Modifier.background(Color(0xFF59606A).copy(alpha = 0.55f)))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 14.sp, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.testTag(tag)) }
}
