// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * Target platforms (FEATURE_MATRIX columns). [TEST] is used only by the development MockCore and
 * never appears in the game library.
 */
enum class Platform(val shortName: String) {
    GB("GB"),
    GBC("GBC"),
    GBA("GBA"),
    /** GBA cartridges larger than 32 MiB and up to 64 MiB (F-EMU-03). Shown as "GBA" in the UI. */
    GBA_EXTENDED("GBA"),
    NDS("NDS"),
    TEST("TEST");

    /** Filter tab the platform belongs to (F-LIB-06: GB / GBC / GBA / NDS). */
    val filterGroup: Platform
        get() = if (this == GBA_EXTENDED) GBA else this

    companion object {
        const val GBA_STANDARD_MAX_BYTES: Long = 32L * 1024 * 1024
        const val GBA_EXTENDED_MAX_BYTES: Long = 64L * 1024 * 1024
        const val NDS_MAX_BYTES: Long = 1024L * 1024 * 1024
    }
}
