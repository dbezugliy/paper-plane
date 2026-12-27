package com.paperplane.app

import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The automatic check. Android picks the exact moment, so it costs almost no battery. */
class AutoCheckJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = app.scope.launch {
            val ok = try {
                val st = app.store.state.value
                if (params.jobId == RESUME) st.resume.isEmpty() || app.runner.run(st.resume, manual = false)
                else app.runner.run(st.settings.destinations.map { it.code }, manual = false, routine = true)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.e("AutoCheckJob", "Check failed", e); true }
            jobFinished(params, !ok)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }

    companion object {
        private const val ID = 1
        private const val RESUME = 2

        /** Finishes what a pause cut short, at [at] or soon after. */
        fun resume(app: App, at: Long) {
            val wait = (at - System.currentTimeMillis()).coerceAtLeast(0) + 1000
            app.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(RESUME, ComponentName(app, AutoCheckJob::class.java))
                .setMinimumLatency(wait)
                .setOverrideDeadline(wait + 5 * 60_000L)   // without it Android may hold the job back for half an hour
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).build())
        }

        /** Safe to call any time: an unchanged schedule is left alone, so opening the app never restarts the clock. */
        fun schedule(app: App) {
            val jobs = app.getSystemService(JobScheduler::class.java)
            val period = app.store.state.value.settings.everyHours * 3_600_000L
            if (period == 0L) return jobs.cancel(ID)
            if (jobs.getPendingJob(ID)?.intervalMillis == period) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(app, AutoCheckJob::class.java))
                // Only in the second half of each period, so changing the setting never sets off a check by itself.
                .setPeriodic(period, period / 2)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30 * 60_000L, JobInfo.BACKOFF_POLICY_LINEAR)
                .setPersisted(true).build())
        }
    }
}

/** A manual check. Keeps going when you switch to another app. */
class CheckService : Service() {
    private var work: Job? = null
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = NotificationCompat.Builder(this, CHANNEL_WORK).setSmallIcon(R.drawable.ic_notify).setContentTitle("Checking fares").build()
        ServiceCompat.startForeground(this, 99, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val codes = intent?.getStringArrayExtra(CODES)?.toList()
        if (codes == null) { stopSelf(startId); return START_NOT_STICKY }
        if (work?.isActive == true) return START_NOT_STICKY
        work = app.scope.launch {
            try { app.runner.run(codes, manual = true) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Log.e("CheckService", "Check failed", e)
                app.runner.message.value = "CHECK FAILED: ${e.message}"
            } finally { stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { work?.cancel() }

    companion object {
        private const val CODES = "codes"
        fun start(context: Context, codes: List<String>) {
            context.startForegroundService(Intent(context, CheckService::class.java).putExtra(CODES, codes.toTypedArray()))
        }
    }
}
