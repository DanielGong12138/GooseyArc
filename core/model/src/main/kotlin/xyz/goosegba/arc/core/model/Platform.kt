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
    /** Linear extensions can occupy all three 32 MiB Game Pak windows (08–0D). */
    GBA_EXTENDED("GBA"),
    NDS("NDS"),
    TEST("TEST"),
    FC("FC");

    /** Filter tab the platform belongs to. */
    val filterGroup: Platform
        get() = if (this == GBA_EXTENDED) GBA else this

    companion object {
        val libraryGroups = listOf(GB, GBC, GBA, NDS, FC)
        const val FC_MAX_BYTES: Long = 16L + 512 + 512 * 1024 + 256 * 1024 // header, optional trainer, PRG, CHR
        const val GBA_STANDARD_MAX_BYTES: Long = 32L * 1024 * 1024
        const val GBA_EXTENDED_MAX_BYTES: Long = 3 * GBA_STANDARD_MAX_BYTES
        const val NDS_MAX_BYTES: Long = 1024L * 1024 * 1024
    }
}
