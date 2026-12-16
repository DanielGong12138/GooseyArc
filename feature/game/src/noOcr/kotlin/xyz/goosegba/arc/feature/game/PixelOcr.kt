// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import java.io.Closeable

/** Default and release variants never load an experimental model or its native runtime. */
@Suppress("UNUSED_PARAMETER")
internal class PixelOcr(context: Context) : Closeable {
    suspend fun prepare() = Unit
    suspend fun read(image: AssistImage, mask: BooleanArray): String? = null
    suspend fun recover(image: AssistImage, mask: BooleanArray): String? = null
    fun clearWorkspace() = Unit
    override fun close() = Unit
}
