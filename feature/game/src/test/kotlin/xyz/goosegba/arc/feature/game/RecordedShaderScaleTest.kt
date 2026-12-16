// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.model.NdsRecLayout
import xyz.goosegba.arc.core.model.RecLayout

class RecordedShaderScaleTest {
    @Test fun pipShaderUsesBothDimensionsOfTheEncodedInset() {
        val pass = ShaderPass(null, "", false, scale = 3f)
        for (scale in RecLayout.SCALES) {
            val factor = lowerRecordingFactor(256, 384, 2, scale, NdsRecLayout.PIP)
            // FilteredFrameSource already enlarged the source before the encoder lays it out.
            val inset = RecLayout.plan(256 * scale, 384 * scale, 2, NdsRecLayout.PIP, 1).regions[1]
            assertEquals(inset.dw, (256 * factor).toInt())
            assertEquals(inset.dh, (192 * factor).toInt())
            // Live shaders never render below native resolution, even for a small inset.
            assertEquals(maxOf(256, inset.dw), (256 * pass.zoom(factor)).toInt())
            assertEquals(maxOf(192, inset.dh), (192 * pass.zoom(factor)).toInt())
        }
    }

    @Test fun singleScreenAndFullWidthLowerScreenKeepTheRequestedScale() {
        for (scale in RecLayout.SCALES) {
            assertEquals(scale.toFloat(), lowerRecordingFactor(240, 160, 1, scale, NdsRecLayout.PIP), 0f)
            for (layout in listOf(NdsRecLayout.STACKED, NdsRecLayout.SIDE)) {
                assertEquals(scale.toFloat(), lowerRecordingFactor(256, 384, 2, scale, layout), 0f)
            }
        }
    }
}
