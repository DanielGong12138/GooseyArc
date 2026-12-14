// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import xyz.goosegba.arc.feature.dex.DexSource

internal val developmentDex: DexSource? get() = null

@Suppress("UNUSED_PARAMETER")
internal fun loadDevelopmentOptions(filesDir: java.io.File) = Unit
