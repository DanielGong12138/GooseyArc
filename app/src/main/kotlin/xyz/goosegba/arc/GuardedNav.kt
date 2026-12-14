// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder

/**
 * Navigation as seen from one destination ([from]) — D-048, batch 4 lifecycle fix.
 *
 * Batches 3 and 4 hit "State must be at least 'CREATED' to be moved to 'DESTROYED'" in Navigation Compose:
 * a navigate / pop ran while the back stack was mid-change (from a coroutine continuation not on the main
 * thread, a page whose dispose blocked the main thread, or a second action from a page that was already
 * leaving). Every action now:
 *  - runs on the main thread;
 *  - runs only while [from] is still the top destination — a second tap, or a callback arriving after the
 *    page left, is dropped and logged (tag "GA-nav") instead of popping someone else's page;
 *  - waits for [from] to be RESUMED if it is still starting (e.g. tapped within the first frame), instead
 *    of acting on a destination whose lifecycle has not reached CREATED/RESUMED yet.
 */
class GuardedNav(private val nav: NavHostController, private val from: NavBackStackEntry) {
    private fun act(label: String, block: () -> Unit) {
        val run = Runnable {
            val top = nav.currentBackStackEntry
            when {
                top?.id != from.id -> Log.w(TAG, "dropped '$label' from ${from.destination.route}: no longer the top page")
                from.lifecycle.currentState == Lifecycle.State.RESUMED -> block()
                from.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) -> from.lifecycle.addObserver(object : LifecycleEventObserver {
                    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                source.lifecycle.removeObserver(this)
                                if (nav.currentBackStackEntry?.id == from.id) block() else Log.w(TAG, "dropped deferred '$label'")
                            }
                            Lifecycle.Event.ON_DESTROY -> source.lifecycle.removeObserver(this)
                            else -> Unit
                        }
                    }
                })
                else -> Log.w(TAG, "dropped '$label' from ${from.destination.route}: ${from.lifecycle.currentState}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else Handler(Looper.getMainLooper()).post(run)
    }

    fun navigate(route: String, builder: NavOptionsBuilder.() -> Unit = {}) = act("navigate $route") { nav.navigate(route, builder) }
    fun popBackStack() = act("back") { nav.popBackStack() }
    fun popBackStack(route: String, inclusive: Boolean) = act("back to $route") { nav.popBackStack(route, inclusive) }

    companion object {
        const val TAG = "GA-nav"
    }
}
