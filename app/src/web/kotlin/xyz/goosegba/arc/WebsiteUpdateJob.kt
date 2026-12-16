// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.job.JobParameters
import android.app.job.JobService
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class UpdateFiles : FileProvider()

/** The scheduler starts the process without opening any screen. No installer is launched here. */
class WebsiteUpdateJob : JobService() {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var active: Job? = null
    private val controller get() = (application as GooseyArcApp).updates as ChannelUpdates

    override fun onStartJob(params: JobParameters): Boolean {
        val run = params.extras.getLong("run")
        active = jobs.launch {
            val retry = try { controller.transfer(run) }
                catch (_: CancellationException) { return@launch }
            jobFinished(params, retry)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        active?.cancel()
        return controller.interrupted(params.extras.getLong("run"))
    }
    override fun onDestroy() {
        jobs.cancel()
        super.onDestroy()
    }
}
