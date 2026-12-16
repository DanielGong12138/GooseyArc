// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterConsentTest {
    private val loaded = ImportedEffect.Loaded()
    private fun pending(id: String) = ImportedEffect(id).also(loaded::track)

    @Test fun sameDigestReimportCannotInheritPendingConfirmation() {
        val owner = Job()
        val old = pending("first")
        val other = pending("other")
        loaded.revoke(old.id)
        val fresh = pending(old.id)
        assertFalse(old.canCommitEnable(owner))
        assertFalse(old.canCommitEnable(null))
        assertTrue(other.canCommitEnable(owner))
        assertTrue(fresh.canCommitEnable(owner))
        owner.cancel()
    }

    @Test fun cancelledSheetCannotCommitOrRevokeAnotherRequest() {
        val cancelled = Job()
        val active = Job()
        val old = pending("same")
        val fresh = pending(old.id)
        assertTrue(old.canCommitEnable(cancelled))
        cancelled.cancel()
        assertFalse(old.canCommitEnable(cancelled))
        assertTrue(fresh.canCommitEnable(active))
        active.cancel()
    }
}
