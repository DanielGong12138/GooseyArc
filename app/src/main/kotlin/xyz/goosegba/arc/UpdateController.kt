// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal fun Activity.openExternal(url: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: Exception) { false }

/** No activity, installer request, email, ticket or order id is retained here. */
internal abstract class UpdateController(protected val app: Application) {
    protected val prefs = app.getSharedPreferences("updates-" + BuildConfig.FLAVOR, Context.MODE_PRIVATE)
    protected val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    protected val installed = BuildConfig.VERSION_CODE
    private val mutable = MutableStateFlow(UpdateState(options = UpdateOptions(
        prefs.getBoolean("daily", true), prefs.getBoolean("wifi", true),
        prefs.getBoolean("download", false), prefs.getBoolean("remind", true),
    )))
    val state = mutable.asStateFlow()
    protected val current get() = mutable.value
    protected fun change(action: (UpdateState) -> UpdateState) = mutable.update(action)
    protected fun stage(stage: UpdateStage) = change { it.copy(stage = stage, rate = 0) }
    protected fun later(code: Int) = prefs.getInt("laterCode", 0) == code &&
        prefs.getLong("laterUntil", 0) > System.currentTimeMillis()

    fun setOptions(o: UpdateOptions) {
        val before = current.options
        prefs.edit().putBoolean("daily", o.daily).putBoolean("wifi", o.wifiOnly)
            .putBoolean("download", o.download).putBoolean("remind", o.remind).apply()
        change { it.copy(options = o) }
        if (before.wifiOnly != o.wifiOnly || before.download != o.download) optionsChanged(o)
    }

    fun check(automatic: Boolean) {
        if (storeOnly) { stage(UpdateStage.STORE); return }
        val now = System.currentTimeMillis()
        change { it.copy(later = later(it.latest?.code ?: 0)) }
        if (current.active || current.stage == UpdateStage.CHECKING) return
        if (automatic && !allowAutomaticCheck(current.options.daily, prefs.getLong("last", 0L), now)) return
        // Manual checks always run, but need not be followed by a redundant automatic check.
        prefs.edit().putLong("last", now).apply()
        query(automatic)
    }

    fun perform(activity: Activity, action: UpdateAction) {
        when (action) {
            UpdateAction.CHECK -> check(false)
            UpdateAction.LATER -> {
                val release = current.latest ?: return
                prefs.edit().putLong("laterUntil", System.currentTimeMillis() + 86_400_000L)
                    .putInt("laterCode", release.code).apply()
                change { it.copy(later = true) }
            }
            else -> act(activity, action)
        }
    }

    open val storeOnly = false
    var onUpdatePage = false
    open fun onResume() {}
    protected open fun optionsChanged(options: UpdateOptions) {}
    protected abstract fun query(automatic: Boolean)
    protected abstract fun act(activity: Activity, action: UpdateAction)
}
