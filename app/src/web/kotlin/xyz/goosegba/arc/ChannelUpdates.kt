// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import xyz.goosegba.arc.UpdateStage.*

internal class ChannelUpdates(app: Application) : UpdateController(app) {
    private val api = UpdateApi(app)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val id = 0x474155
    private val dir = File(app.filesDir,"updates")
    private val part = File(dir,"payload.partial.apk")
    private val ready = File(dir,"ready/GooseyArc.apk")
    private val files = Mutex()
    @Volatile private var run = prefs.getLong("run",0)
    private var failures = 0
    private val automatic get() = prefs.getBoolean("automatic",false)
    private val web get() = BuildConfig.BUILD_TYPE == "production" && BuildConfig.FLAVOR == "web"
    private val orders get() = WEBSITE + (if (app.resources.configuration.locales[0].language=="zh") "/zh/" else "/en/") + "orders/"

    init {
        val release = runCatching { JSONObject(prefs.getString("release","")!!).release() }.getOrNull()
        if (release != null && release.code > installed) {
            val scheduled = prefs.getBoolean("scheduled", false) &&
                (!automatic || current.options.download) && prefs.getInt("stopped", -1) != release.code
            val pending = scheduled && scheduler.getPendingJob(id)?.extras?.getLong("run") == run
            val stage = when {
                pending -> WAITING
                ready.isFile && ready.length() == release.size -> READY
                part.length() > 0 -> PAUSED
                else -> AVAILABLE
            }
            change { it.copy(latest = release,stage = stage,later = later(release.code),
                done = if (stage == READY) release.size else part.length()) }
            // Requeue interrupted work on the next process start, without a boot receiver.
            if (scheduled && !pending) {
                if (stage == READY) prefs.edit().remove("scheduled").apply()
                else schedule(automatic)
            }
        } else if (release != null) {
            prefs.edit().remove("scheduled").apply()
            change { it.copy(stage=CURRENT, latest=release) }
            if (part.exists() || ready.exists()) scope.launch(Dispatchers.IO) { files.withLock { removePayload() } }
        } else if (prefs.getLong("last",0L)>0L) {
            stage(if (prefs.getBoolean("failedCheck",false)) RETRY else UNAVAILABLE)
        }
    }

    private fun removePayload() {
        // Only the updater's own staging files. Never operate on a user-supplied path.
        part.delete()
        ready.delete()
    }
    private fun wifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    override fun query(automatic: Boolean) {
        if (!web) { stage(UNAVAILABLE); return }
        stage(CHECKING)
        scope.launch {
            try {
                val json = withContext(Dispatchers.IO) { api.manifest() }
                val release = json?.release()
                val changed = release?.sameBinary(current.latest) != true
                if (changed) withContext(Dispatchers.IO) { files.withLock { removePayload() } }
                prefs.edit().putString("release",json?.toString()).putBoolean("failedCheck",false).apply()
                val status = when {
                    release == null -> UNAVAILABLE
                    release.code <= installed -> CURRENT
                    !release.permits(app.installedIdentity()) -> DENIED
                    ready.length() == release.size -> READY
                    part.length() > 0L -> PAUSED
                    else -> AVAILABLE
                }
                change { it.copy(stage=status,latest=release,done=if(status==READY) ready.length() else part.length(),
                    later=later(release?.code ?: 0),binding="") }
                if (automatic && status==AVAILABLE && current.options.download && !current.later &&
                    prefs.getInt("stopped",-1)!=release?.code) schedule(true)
            } catch (e: Exception) {
                prefs.edit().putBoolean("failedCheck",true).apply()
                fail(e)
            }
        }
    }

    private fun history() {
        if (!web) { change { it.copy(offlineHistory = true) }; return }
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { api.history() }
                change { it.copy(history=list,offlineHistory=false) }
            } catch (_: Exception) { change { it.copy(offlineHistory=true) } }
        }
    }

    override fun act(activity: Activity, action: UpdateAction) {
        when (action) {
            UpdateAction.DOWNLOAD -> if (!current.active && current.stage != CHECKING) schedule(false)
            UpdateAction.PAUSE -> stop(false)
            UpdateAction.CANCEL -> stop(true)
            UpdateAction.VERIFY -> if (current.stage==APPROVAL) enroll(activity)
            UpdateAction.INSTALL -> if (current.stage==READY) install(activity)
            UpdateAction.ORDERS -> if (!activity.openExternal(orders)) stage(RETRY)
            UpdateAction.HISTORY -> history()
            else -> Unit
        }
    }
    override fun optionsChanged(options: UpdateOptions) {
        if (automatic && current.stage in listOf(WAITING,TRANSFER)) {
            stop(false)
            if (options.download) schedule(true)
        }
    }

    private fun enroll(activity: Activity) {
        stage(CHECKING)
        scope.launch {
            try {
                val (reference,request) = withContext(Dispatchers.IO) { api.reference() to api.authorize(null) }
                change { it.copy(stage=APPROVAL,binding=reference) }
                if (onUpdatePage && !activity.isDestroyed && !activity.isFinishing && activity.hasWindowFocus() && !activity.openExternal(orders+"#update="+request))
                    stage(RETRY)
            } catch (e: Exception) { fail(e) }
        }
    }

    private fun schedule(auto: Boolean) {
        val release = current.latest ?: return
        if (ready.isFile && ready.length()==release.size) { stage(READY); return }
        if (!web || !release.permits(app.installedIdentity())) { stage(DENIED); return }
        val wifiOnly = auto && current.options.wifiOnly
        failures = 0
        run++
        prefs.edit().putLong("run",run).putBoolean("automatic",auto)
            .putBoolean("scheduled",true).remove("stopped").apply()
        val job = JobInfo.Builder(id,ComponentName(app,WebsiteUpdateJob::class.java))
            .setRequiredNetworkType(if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setExtras(PersistableBundle().apply { putLong("run",run) })
            .setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        if (wifiOnly && android.os.Build.VERSION.SDK_INT>=28) {
            job.setRequiredNetwork(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
        }
        stage(WAITING)
        try {
            check(scheduler.schedule(job.build()) == JobScheduler.RESULT_SUCCESS)
        } catch (_: RuntimeException) {
            prefs.edit().putBoolean("scheduled",false).apply()
            stage(RETRY)
        }
    }

    private fun stop(cancel: Boolean) {
        run++
        prefs.edit().putLong("run",run).putBoolean("scheduled",false)
            .putInt("stopped", current.latest?.code ?: 0).apply()
        scheduler.cancel(id)
        if (!cancel) { stage(PAUSED); return }
        stage(CHECKING)
        scope.launch {
            withContext(Dispatchers.IO) { files.withLock { removePayload() } }
            change { it.copy(stage=CANCELLED,done=0,rate=0) }
        }
    }

    fun interrupted(token: Long): Boolean {
        if (token != run || current.stage !in listOf(TRANSFER,WAITING,CHECKSUM)) return false
        stage(WAITING)
        return true
    }
    private fun fail(e: Exception) {
        if (e is CancellationException) throw e
        stage(when {
            e is InvalidUpdate || e is org.json.JSONException -> INVALID
            e is UpdateHttp && e.status==428 -> APPROVAL
            e is UpdateHttp && e.status in listOf(401,403) -> DENIED
            e is UpdateHttp && e.status in listOf(404,409,410,416) -> UNAVAILABLE
            else -> RETRY
        })
    }

    suspend fun transfer(token: Long): Boolean {
        val release = current.latest ?: return false
        if (token != run || !web || !prefs.getBoolean("scheduled",false)) return false
        if (automatic && current.options.wifiOnly && !wifi()) return true
        try {
            stage(TRANSFER)
            withContext(Dispatchers.IO) {
                files.withLock {
                    try {
                        if (!release.permits(app.installedIdentity())) throw InvalidUpdate()
                        if (part.length()>release.size) removePayload()
                        receive(release,token)
                        currentCoroutineContext().ensureActive()
                        if (run!=token) throw CancellationException()
                        withContext(Dispatchers.Main.immediate) {
                            if (run!=token || current.stage!=TRANSFER) throw CancellationException()
                            stage(CHECKSUM)
                        }
                        validateUpdate(app,part,release,app.installedIdentity())
                        currentCoroutineContext().ensureActive()
                        ready.parentFile!!.mkdirs()
                        if (run!=token || !part.renameTo(ready)) throw IOException()
                    } catch (e: InvalidUpdate) { removePayload(); throw e }
                }
            }
            if (run==token) change { it.copy(stage=READY,done=release.size,rate=0) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (run!=token) return false
            if (e is IOException && e !is InvalidUpdate && (e !is UpdateHttp || e.status>=500) && ++failures<=3) {
                stage(WAITING)
                return true
            }
            fail(e)
            if(current.stage==APPROVAL) change { it.copy(binding=api.reference()) }
        }
        if (run==token) prefs.edit().putBoolean("scheduled",false).apply()
        return false
    }

    private suspend fun receive(release: ReleaseInfo, token: Long) {
        val context = currentCoroutineContext()
        val auto = automatic
        val clock = SystemClock.elapsedRealtime()
        var last = clock
        var networkChecked = 0L
        dir.mkdirs()
        var ticket = api.authorize(release)
        var renewals = 0
        val start = part.length()
        val buffer = ByteArray(64*1024)
        RandomAccessFile(part,"rw").use { out ->
            out.seek(start)
            while (out.filePointer < release.size) {
                context.ensureActive()
                val offset = out.filePointer
                val end = release.chunkEnd(offset)
                if (run!=token) throw CancellationException()
                try {
                    api.read(release,offset,ticket) { input ->
                        while (out.filePointer <= end) {
                            val count = input.read(buffer,0,minOf(buffer.size.toLong(),end+1-out.filePointer).toInt())
                            if (count < 0) throw IOException()
                            context.ensureActive()
                            if (run!=token) throw CancellationException()
                            if (auto && current.options.wifiOnly && SystemClock.elapsedRealtime()-networkChecked >= 300) {
                                if (!wifi()) throw IOException()
                                networkChecked=SystemClock.elapsedRealtime()
                            }
                            out.write(buffer,0,count)
                            val now = SystemClock.elapsedRealtime()
                            if (now-last >= 300 || out.filePointer == release.size) {
                                val bytes = out.filePointer
                                withContext(Dispatchers.Main.immediate) {
                                    if (run!=token || current.stage!=TRANSFER) throw CancellationException()
                                    change { it.copy(done=bytes,rate=(bytes-start)*1000/maxOf(1L,now-clock)) }
                                }
                                last=now
                            }
                        }
                    }
                } catch (e: UpdateHttp) {
                    if (e.status!=401 || ++renewals>2) throw e
                    ticket=api.authorize(release)
                }
            }
            out.fd.sync()
        }
    }

    private fun install(activity: Activity) {
        if (!web || !onUpdatePage) return
        val release=current.latest ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:"+app.packageName)))
            } catch (_: Exception) { stage(RETRY) }
            return
        }
        stage(CHECKSUM)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    files.withLock {
                        try { validateUpdate(app,ready,release,app.installedIdentity()) }
                        catch (e: InvalidUpdate) { removePayload(); throw e }
                    }
                    // Honour a withdrawal, replacement or revocation even after the transfer.
                    val live = api.manifest()?.release()
                    if (!release.sameBinary(live) || live==null || !live.permits(app.installedIdentity()))
                        throw UpdateHttp(409)
                    api.authorize(live)
                }
                if (!onUpdatePage || !activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed) {
                    stage(READY)
                    return@launch
                }
                val uri = FileProvider.getUriForFile(activity,app.packageName+".updates",ready)
                stage(INSTALLING)
                activity.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: Exception) { fail(e) }
        }
    }

    override fun onResume() { if (current.stage==INSTALLING) stage(READY) }
}
