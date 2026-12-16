// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.api

import xyz.goosegba.arc.core.model.Platform

/**
 * Approval state of a core. Only [APPROVED] cores may be selected for real games.
 * [TEST_ONLY] cores (MockCore) are never selected for library games.
 */
enum class CoreApproval {
    APPROVED, TEST_ONLY,
    /**
     * Real core approved by the owner for internal development and local testing only (2026-12-01, on counsel's
     * advice). Selectable only where the registry allows internal cores (debug builds); never public release.
     */
    INTERNAL_DEV,
}

data class CoreDescriptor(
    val id: String,
    /** Native library name without "lib" prefix / ".so" suffix. */
    val libraryName: String,
    val platforms: Set<Platform>,
    val licenseSpdx: String,
    val approval: CoreApproval,
)

sealed interface CoreSelection {
    data class Selected(val core: CoreDescriptor) : CoreSelection
    data class Blocked(val reason: BlockReason) : CoreSelection
}

enum class BlockReason {
    /** No approved core is registered for this platform yet (Phase 5 pending owner/legal approval). */
    NO_APPROVED_CORE,
    /** A complete image does not fit the supported cartridge mapping. */
    ROM_TOO_LARGE,
}

/**
 * Core registry (FUNCTIONAL_SPEC §22.3 "core selection rules", adapted per DECISIONS D-010):
 * the user never picks a core manually; selection is by platform + ROM size among APPROVED cores.
 */
class CoreRegistry(private val cores: List<CoreDescriptor>, private val allowInternal: Boolean = false) {

    fun all(): List<CoreDescriptor> = cores

    val fcEnabled: Boolean get() = select(Platform.FC, 16400) is CoreSelection.Selected

    fun testCore(): CoreDescriptor? = cores.firstOrNull { it.approval == CoreApproval.TEST_ONLY }

    fun select(platform: Platform, romSizeBytes: Long): CoreSelection {
        if (platform == Platform.FC && romSizeBytes > Platform.FC_MAX_BYTES) return CoreSelection.Blocked(BlockReason.ROM_TOO_LARGE)
        if (platform == Platform.NDS && romSizeBytes > Platform.NDS_MAX_BYTES) return CoreSelection.Blocked(BlockReason.ROM_TOO_LARGE)
        if (platform.filterGroup == Platform.GBA && romSizeBytes > Platform.GBA_EXTENDED_MAX_BYTES) {
            return CoreSelection.Blocked(BlockReason.ROM_TOO_LARGE)
        }
        // F-EMU-03 / F-IMP-06: GBA > 32 MiB goes to an extended-capable core automatically.
        val effective = if ((platform == Platform.GBA || platform == Platform.GBA_EXTENDED) &&
            romSizeBytes > Platform.GBA_STANDARD_MAX_BYTES
        ) Platform.GBA_EXTENDED else platform
        val match = cores.firstOrNull { (it.approval == CoreApproval.APPROVED || (allowInternal && it.approval == CoreApproval.INTERNAL_DEV)) && effective in it.platforms }
        return if (match != null) CoreSelection.Selected(match) else CoreSelection.Blocked(BlockReason.NO_APPROVED_CORE)
    }

    companion object {
        /** MockCore: development test core. Produces a test pattern only; runs no games. */
        val MOCK = CoreDescriptor(
            id = "mock",
            libraryName = "ga_mockcore",
            platforms = setOf(Platform.TEST),
            licenseSpdx = "GPL-3.0-only",
            approval = CoreApproval.TEST_ONLY,
        )

        /**
         * mGBA 0.10.5 (MPL-2.0), GB / GBC / GBA. Only registries with allowInternal can select it.
         */
        val MGBA = CoreDescriptor(
            id = "mgba",
            libraryName = "ga_mgba",
            platforms = setOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.GBA_EXTENDED),
            licenseSpdx = "MPL-2.0",
            approval = CoreApproval.INTERNAL_DEV,
        )

        /**
         * melonDS 1.1 (GPL-3.0-or-later), Nintendo DS mode, interpreter. Internal only, excluded from [default].
         */
        val MELONDS = CoreDescriptor(
            id = "melonds",
            libraryName = "ga_melonds",
            platforms = setOf(Platform.NDS),
            licenseSpdx = "GPL-3.0-or-later",
            approval = CoreApproval.INTERNAL_DEV,
        )

        /** binjnes. Production requires both the audited upstream core and the FC adapter. */
        val FC = CoreDescriptor(
            id = "fc",
            libraryName = "ga_fc",
            platforms = setOf(Platform.FC),
            licenseSpdx = "MIT",
            approval = CoreApproval.INTERNAL_DEV,
        )

        /** Fallback for builds without a production or candidate registry. */
        fun default(): CoreRegistry = CoreRegistry(listOf(MOCK))

        /** Both distribution channels must carry the entire verified registry. */
        fun production(coreIds: Set<String>, status: String, localValidation: Boolean): CoreRegistry {
            val required = listOf(MGBA, MELONDS, FC)
            require(coreIds == required.map { it.id }.toSet()) { "Incomplete production registry" }
            if (localValidation) {
                require(status == "pending")
                return CoreRegistry(required, allowInternal = true)
            }
            require(status == "enabled")
            return CoreRegistry(required.map { it.copy(approval = CoreApproval.APPROVED) })
        }

        fun candidate(ids: Set<String>): CoreRegistry {
            val selected = listOf(MGBA, MELONDS).filter { it.id in ids }
            require(ids.isNotEmpty() && selected.size == ids.size)
            return CoreRegistry(selected, allowInternal = true)
        }

        /** Debug / internal-test registry: adds the internally approved real cores. */
        fun internal(includeFc: Boolean = false): CoreRegistry =
            CoreRegistry(listOfNotNull(MOCK, MGBA, MELONDS, FC.takeIf { includeFc }), allowInternal = true)
    }
}
