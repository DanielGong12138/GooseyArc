// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class NdsEditorViewportTest {
    private val top = NdsScreen.TOP
    private val bottom = NdsScreen.BOTTOM
    private val wide = IntSize(2400, 1080)
    private val split = IntSize(1500, 1080)
    private val edited = ScreenRect(1320f, 270f, 720f, 540f)
    private fun target(size: IntSize, previous: NdsScreenEditTarget? = null): NdsScreenEditTarget {
        val defaults = NdsScreens.defaults(NdsLayoutKind.SIDE_BY_SIDE, false,
            size.width.toFloat(), size.height.toFloat(), 2f, true)
        return NdsScreenEditTarget(previous?.current ?: defaults, defaults, {}, viewport = size)
    }

    @Test fun resizeUsesOriginalFractionsEvenBeforeTheGameRefreshesItsRectangles() {
        val full = target(wide)
        val draft = NdsEditorDraft().edit(full, bottom, edited)
        val resized = target(split)
        for (view in listOf(target(split, full), resized, target(split, full))) {
            val delta = draft.pending(view)
            assertEquals(setOf(bottom), delta.keys)
            val rect = delta.getValue(bottom)!!
            assertEquals(ScreenRect(825f, 371.25f, 450f, 337.5f), rect)
            assertEquals(128 to 96, NdsScreens.toCore(rect.cx, rect.cy, rect))
            assertEquals(view.current[top], draft.preview(view)[top])
        }
        assertEquals(edited, draft.preview(full)[bottom])
    }

    @Test fun editsFromDifferentViewportsAreIndependentAndUndoDoesNotRewriteEitherDefault() {
        val full = target(wide)
        val resized = target(split)
        val first = NdsEditorDraft().edit(full, bottom, edited)
        val topEdit = ScreenRect(50f, 120f, 400f, 300f)
        val both = first.edit(resized, top, topEdit)
        assertEquals(topEdit, both.preview(resized)[top])
        assertEquals(edited, both.preview(full)[bottom])
        assertEquals(640f, both.preview(full)[top]!!.width, .001f)
        val reverted = both.edit(resized, top, resized.current[top]!!)
            .edit(resized, bottom, resized.current[bottom]!!)
        assertFalse(reverted.dirty)
        assertTrue(reverted.pending(full).isEmpty())
        assertEquals(resized.current, reverted.preview(resized))
    }

    @Test fun resetUsesTheNewDefaultAndDiscardRestoresTheLatestActualPosition() {
        val full = target(wide)
        val saved = NdsScreenEditTarget(full.current + (bottom to edited), full.defaults, {}, viewport = wide)
        val reset = NdsEditorDraft().edit(saved, bottom, saved.defaults[bottom]!!)
        val next = target(split, saved)
        assertEquals(mapOf(bottom to null), reset.pending(next))
        assertEquals(next.defaults[bottom], reset.preview(next)[bottom])
        assertEquals(edited, NdsEditorDraft().preview(next)[bottom])
    }

    @Test fun temporaryHeightConstraintDoesNotShrinkTheOriginalEditPermanently() {
        val full = target(wide)
        val draft = NdsEditorDraft().edit(full, bottom, edited)
        val short = target(IntSize(2400, 381))
        val fit = draft.pending(short)[bottom]!!
        assertTrue(fit.top >= 0 && fit.bottom <= 381)
        assertEquals(4f / 3, fit.width / fit.height, .00001f)
        assertEquals(edited, draft.pending(full)[bottom])
        val zero = NdsScreenEditTarget(full.current, full.defaults, {}, viewport = IntSize.Zero)
        assertTrue(draft.pending(zero).isEmpty())
        assertSame(draft, draft.edit(zero, top, edited))
    }

    @Test fun roundedSliderLimitFitsWithoutAnEmptyClampInterval() {
        val r = NdsEditorDraft.fitted(IntSize(2400, 960), 1200f, 480f, 1282f)
        assertEquals(ScreenRect(560f, 0f, 1280f, 960f), r)
    }
}
