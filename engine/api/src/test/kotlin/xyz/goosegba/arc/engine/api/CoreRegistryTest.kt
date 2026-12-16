// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform

class CoreRegistryTest {

    @Test fun fcRequiresAnIncludedCoreAndProductionRequiresAllThree() {
        val pair = setOf("mgba", "melonds")
        for (reg in listOf(CoreRegistry.default(), CoreRegistry.internal(), CoreRegistry.candidate(pair))) {
            assertTrue(!reg.fcEnabled && reg.select(Platform.FC, 16400) is CoreSelection.Blocked)
        }
        assertTrue(runCatching { CoreRegistry.candidate(setOf("fc")) }.isFailure)
        assertTrue(runCatching { CoreRegistry.production(pair, "enabled", false) }.isFailure)
        assertTrue(runCatching { CoreRegistry.production(pair, "pending", true) }.isFailure)
        val approved = CoreRegistry.production(pair + "fc", "enabled", false)
        assertTrue(approved.fcEnabled)
        assertEquals(CoreApproval.APPROVED, (approved.select(Platform.FC, Platform.FC_MAX_BYTES) as CoreSelection.Selected).core.approval)
        val pending = CoreRegistry.production(pair + "fc", "pending", true)
        assertTrue(pending.fcEnabled)
        assertEquals(CoreApproval.INTERNAL_DEV, (pending.select(Platform.FC, 16400) as CoreSelection.Selected).core.approval)
        val reg = CoreRegistry.internal(includeFc = true)
        assertTrue(reg.fcEnabled)
        val fc = (reg.select(Platform.FC, Platform.FC_MAX_BYTES) as CoreSelection.Selected).core
        assertEquals(CoreDescriptor("fc", "ga_fc", setOf(Platform.FC), "MIT", CoreApproval.INTERNAL_DEV), fc)
        assertEquals(BlockReason.ROM_TOO_LARGE, (reg.select(Platform.FC, Platform.FC_MAX_BYTES + 1) as CoreSelection.Blocked).reason)
        assertTrue(CoreRegistry(listOf(fc)).select(Platform.FC, 16400) is CoreSelection.Blocked)
    }

    @Test fun productionRequiresAllGrantsAndNeverEnablesTestCores() {
        for (ids in listOf(emptySet(), setOf("mgba"), setOf("melonds"), setOf("mgba", "melonds", "mock"))) {
            assertTrue(runCatching { CoreRegistry.production(ids, "enabled", false) }.isFailure)
        }
        val reg = CoreRegistry.production(setOf("mgba", "melonds", "fc"), "enabled", false)
        assertEquals(null, reg.testCore())
        assertTrue(reg.select(Platform.TEST, 0) is CoreSelection.Blocked)
        for (p in listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS)) {
            val chosen = (reg.select(p, 1024) as CoreSelection.Selected).core
            assertEquals(if (p == Platform.NDS) "melonds" else "mgba", chosen.id)
            assertEquals(CoreApproval.APPROVED, chosen.approval)
        }
        assertEquals(CoreApproval.INTERNAL_DEV, CoreRegistry.MGBA.approval)
        assertEquals(CoreApproval.INTERNAL_DEV, CoreRegistry.MELONDS.approval)
        assertTrue(CoreRegistry.default().select(Platform.GBA, 1024) is CoreSelection.Blocked)
    }

    @Test fun localProductionRequiresPendingChannelAndKeepsInternalApprovals() {
        val both = setOf("mgba", "melonds", "fc")
        val local = CoreRegistry.production(both, "pending", true)
        assertEquals(null, local.testCore())
        for (p in listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS)) {
            val core = (local.select(p, 1024) as CoreSelection.Selected).core
            assertEquals(if (p == Platform.NDS) "melonds" else "mgba", core.id)
            assertEquals(CoreApproval.INTERNAL_DEV, core.approval)
        }
        for (ids in listOf(setOf("mgba"), both + "mock")) {
            assertTrue(runCatching { CoreRegistry.production(ids, "pending", true) }.isFailure)
        }
        for ((status, validation) in listOf("enabled" to true, "pending" to false, "other" to true, "other" to false)) {
            assertTrue(runCatching { CoreRegistry.production(both, status, validation) }.isFailure)
        }
    }

    @Test fun candidatesSelectOnlyPackagedCores() {
        for (ids in listOf(setOf("mgba"), setOf("melonds"), setOf("mgba", "melonds"))) {
            val reg = CoreRegistry.candidate(ids)
            assertEquals(null, reg.testCore())
            for (p in listOf(Platform.GBA, Platform.GBC, Platform.GB, Platform.NDS)) {
                val id = if (p == Platform.NDS) "melonds" else "mgba"
                assertEquals(id.takeIf { it in ids }, (reg.select(p, 1024) as? CoreSelection.Selected)?.core?.id)
            }
            // ASSERTION-CHANGE: always blocked → selectable with mGBA's extended windows.
            // The 33 MiB case must still fail when only melonDS is packaged.
            assertEquals("mgba".takeIf { it in ids }, (reg.select(Platform.GBA, 33L shl 20) as? CoreSelection.Selected)?.core?.id)
        }
        assertTrue(runCatching { CoreRegistry.candidate(setOf("mock")) }.isFailure)
        assertTrue(runCatching { CoreRegistry.candidate(emptySet()) }.isFailure)
    }

    @Test fun defaultRegistry_hasNoApprovedCore_andNeverSelectsMockForGames() {
        val reg = CoreRegistry.default()
        for (p in listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.GBA_EXTENDED, Platform.NDS)) {
            val s = reg.select(p, 1024)
            assertTrue("$p must be blocked", s is CoreSelection.Blocked)
            assertEquals(BlockReason.NO_APPROVED_CORE, (s as CoreSelection.Blocked).reason)
        }
        assertEquals("mock", reg.testCore()?.id)
    }

    @Test fun largeGba_isRoutedToExtendedCoreAutomatically() {
        val std = CoreDescriptor("std", "std", setOf(Platform.GBA, Platform.GB), "MIT", CoreApproval.APPROVED)
        val ext = CoreDescriptor("ext", "ext", setOf(Platform.GBA_EXTENDED), "MIT", CoreApproval.APPROVED)
        val reg = CoreRegistry(listOf(std, ext))
        assertEquals("std", (reg.select(Platform.GBA, 32L * 1024 * 1024) as CoreSelection.Selected).core.id)
        assertEquals("ext", (reg.select(Platform.GBA, 32L * 1024 * 1024 + 1) as CoreSelection.Selected).core.id)
    }

    @Test fun productionRoutesCompleteCartridgesIncludingOddSizes() {
        val reg = CoreRegistry.production(setOf("mgba", "melonds", "fc"), "enabled", false)
        for (platform in listOf(Platform.GBA, Platform.GBA_EXTENDED)) {
            for (n in listOf((32L shl 20) + 1, 64L shl 20, (64L shl 20) + 3, 96L shl 20)) {
                assertEquals("mgba", (reg.select(platform, n) as CoreSelection.Selected).core.id)
            }
            assertEquals(BlockReason.ROM_TOO_LARGE, (reg.select(platform, (96L shl 20) + 1) as CoreSelection.Blocked).reason)
        }
        for (n in listOf((512L shl 20) + 1, 1024L shl 20)) {
            assertEquals("melonds", (reg.select(Platform.NDS, n) as CoreSelection.Selected).core.id)
        }
    }

    @Test fun melonDs_isInternalOnly_forNdsOnly() {
        assertEquals(CoreApproval.INTERNAL_DEV, CoreRegistry.MELONDS.approval)
        assertEquals("GPL-3.0-or-later", CoreRegistry.MELONDS.licenseSpdx)
        assertEquals(setOf(Platform.NDS), CoreRegistry.MELONDS.platforms)
        // release registry: never melonDS (D-133: not in the user-facing release candidate)
        assertTrue(CoreRegistry.default().all().none { it.id == "melonds" })
        assertTrue(CoreRegistry.default().select(Platform.NDS, 1024) is CoreSelection.Blocked)
        // internal registry: NDS goes to melonDS, GB / GBC / GBA stay on mGBA
        val reg = CoreRegistry.internal()
        assertEquals("melonds", (reg.select(Platform.NDS, 1024) as CoreSelection.Selected).core.id)
        assertEquals("ga_melonds", (reg.select(Platform.NDS, 1024) as CoreSelection.Selected).core.libraryName)
        for (p in listOf(Platform.GB, Platform.GBC, Platform.GBA)) assertEquals("mgba", (reg.select(p, 1024) as CoreSelection.Selected).core.id)
        // an internal core is never selected by a registry that does not allow internal cores
        assertTrue(CoreRegistry(listOf(CoreRegistry.MOCK, CoreRegistry.MELONDS)).select(Platform.NDS, 1024) is CoreSelection.Blocked)
        // NDS files above the 1 GiB limit stay blocked
        assertEquals(BlockReason.ROM_TOO_LARGE, (reg.select(Platform.NDS, Platform.NDS_MAX_BYTES + 1) as CoreSelection.Blocked).reason)
    }

    @Test fun capabilityMask_roundTrip() {
        val mask = CoreCapability.SAVESTATE.bit or CoreCapability.SAVE_RAM.bit or CoreCapability.LID.bit
        assertEquals(setOf(CoreCapability.SAVESTATE, CoreCapability.SAVE_RAM, CoreCapability.LID), CoreCapability.fromMask(mask))
    }
}
