package com.dashwise.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.dashwise.ObdApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Looks for an app update every few hours, also when DashWise is not open (Android's JobScheduler). */
class UpdateJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val container = (application as ObdApp).container
        job = container.scope.launch {
            try {
                container.updater.check(manual = false)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel() // a half-finished download is continued next time
        return true
    }

    companion object {
        private const val JOB_ID = 4720
        private const val EVERY_MS = 6 * 60 * 60 * 1000L

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            runCatching {
                js.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(EVERY_MS)
                        .setPersisted(true)
                        .build(),
                )
            }
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }
}
