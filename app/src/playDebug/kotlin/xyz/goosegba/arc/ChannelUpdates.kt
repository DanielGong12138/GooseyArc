// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import xyz.goosegba.arc.UpdateStage.*

private const val PENDING_CODE = "playFlexibleCode"

/** A hint to ask Play for status, never evidence of an available or downloaded update. */
internal class PendingPlayUpdate(private val installed: Int, stored: Int, private val persist: (Int) -> Unit) {
    var code = stored
        private set

    init { if (stored <= installed) clear() }

    fun remember(target: Int) {
        val next = if (target > installed) target else 0
        if (code == next) return
        code = next
        persist(next)
    }

    fun clear() = remember(0)

    fun observe(status: Int) {
        if (status == InstallStatus.INSTALLED || status == InstallStatus.CANCELED ||
            status == InstallStatus.FAILED) clear()
    }

    fun shouldResume(stage: UpdateStage, awaitingConsent: Boolean): Boolean =
        !awaitingConsent && stage != CHECKING &&
            (code > installed || stage == WAITING || stage == TRANSFER || stage == INSTALLING)
}

/** Play user confirmation and restart are strictly separate actions. Internal integration only. */
internal class ChannelUpdates(app: Application) : PlayChannel(app) {
    override val storeOnly = false
    private val manager by lazy { AppUpdateManagerFactory.create(app) }
    private var info: AppUpdateInfo? = null
    private var registered = false
    private var last = 0L
    private val pending = PendingPlayUpdate(installed, prefs.getInt(PENDING_CODE, 0)) { code ->
        val edit = prefs.edit()
        if (code == 0) edit.remove(PENDING_CODE) else edit.putInt(PENDING_CODE, code)
        edit.apply()
    }
    private var awaitingConsent = false
    private var queryId = 0L
    private val listener = InstallStateUpdatedListener { state ->
        progress(state.installStatus(),state.bytesDownloaded(),state.totalBytesToDownload())
    }

    init {
        // The application owns this controller. A restored transfer may be waiting
        // before the user opens Settings, even with daily discovery switched off.
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity && !onUpdatePage && current.stage != STORE) onResume()
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        onResume()
    }

    private fun stopListening() {
        if (!registered) return
        manager.unregisterListener(listener)
        registered = false
    }

    private fun progress(status: Int, done: Long, size: Long) {
        // A listener callback supersedes any older status query still in flight.
        queryId++
        val time=SystemClock.elapsedRealtime()
        val speed=if (time>last && last!=0L) maxOf(0L,done-current.done)*1000/(time-last) else 0L
        last=time
        val step=when(status) {
            InstallStatus.PENDING -> WAITING
            InstallStatus.DOWNLOADING -> TRANSFER
            InstallStatus.DOWNLOADED -> READY
            InstallStatus.INSTALLING -> INSTALLING
            InstallStatus.INSTALLED -> CURRENT
            InstallStatus.CANCELED -> CANCELLED
            else -> STORE
        }
        change { it.copy(stage=step,done=done,rate=if(step==TRANSFER) speed else 0,
            latest=it.latest?.copy(size=size)) }
        pending.observe(status)
        if (step != WAITING && step != TRANSFER && step != INSTALLING) stopListening()
    }

    private fun listen() {
        if (!registered) { manager.registerListener(listener); registered=true }
    }

    override fun query(automatic: Boolean) {
        val ticket = ++queryId
        stage(CHECKING)
        manager.appUpdateInfo.addOnFailureListener {
            // A temporary failure must not discard the pending download.
            if (ticket == queryId) stage(STORE)
        }.addOnSuccessListener { found ->
            if (ticket != queryId) return@addOnSuccessListener
            val code=found.availableVersionCode()
            val status=found.installStatus()
            pending.observe(status)
            info=null
            if (code>installed) change { it.copy(latest=ReleaseInfo(code,size=found.totalBytesToDownload()),later=later(code)) }
            when {
                status in listOf(InstallStatus.DOWNLOADED,InstallStatus.DOWNLOADING,InstallStatus.PENDING,InstallStatus.INSTALLING) -> {
                    if (status!=InstallStatus.DOWNLOADED) listen()
                    progress(status,found.bytesDownloaded(),found.totalBytesToDownload())
                }
                found.updateAvailability()==UpdateAvailability.UPDATE_NOT_AVAILABLE -> {
                    pending.clear()
                    stopListening()
                    change { it.copy(stage=CURRENT,latest=null,done=0,rate=0) }
                }
                found.updateAvailability()==UpdateAvailability.UPDATE_AVAILABLE && code>installed -> {
                    pending.clear()
                    stopListening()
                    if (found.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                        info=found
                        stage(AVAILABLE)
                    } else stage(STORE)
                }
                else -> stage(STORE)
            }
        }
    }

    override fun act(activity: Activity,action: UpdateAction) {
        when(action) {
            UpdateAction.DOWNLOAD -> {
                val request=info
                if (request==null || !onUpdatePage || !activity.hasWindowFocus()) { query(false); return }
                info=null
                listen()
                stage(WAITING)
                pending.remember(request.availableVersionCode())
                awaitingConsent = true
                manager.startUpdateFlow(request,activity,AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build())
                    .addOnSuccessListener {
                        awaitingConsent = false
                        if (it!=Activity.RESULT_OK) progress(InstallStatus.CANCELED,0,0)
                    }
                    .addOnFailureListener {
                        awaitingConsent = false
                        progress(InstallStatus.FAILED,0,0)
                    }
            }
            UpdateAction.INSTALL -> if(current.stage==READY && onUpdatePage && activity.hasWindowFocus()) {
                stage(INSTALLING)
                manager.completeUpdate().addOnFailureListener { stage(STORE) }
            }
            else -> super.act(activity,action)
        }
    }

    override fun onResume() {
        if (pending.shouldResume(current.stage, awaitingConsent)) query(false)
    }
}
