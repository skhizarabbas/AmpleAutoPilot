package com.example.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

interface MaintenanceScheduler {
    fun syncPeriodicMaintenance(enabled: Boolean)
    fun runImmediateMaintenance()
    fun observePeriodicState(): Flow<String>
}

class WorkManagerMaintenanceScheduler(context: Context) : MaintenanceScheduler {

    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun syncPeriodicMaintenance(enabled: Boolean) {
        if (enabled) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<MaintenanceWorker>(
                repeatInterval = 24,
                repeatIntervalTimeUnit = TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                MaintenanceWorker.PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        } else {
            workManager.cancelUniqueWork(MaintenanceWorker.PERIODIC_WORK_NAME)
        }
    }

    override fun runImmediateMaintenance() {
        val request = OneTimeWorkRequestBuilder<MaintenanceWorker>().build()
        workManager.enqueueUniqueWork(
            MaintenanceWorker.IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    override fun observePeriodicState(): Flow<String> {
        return workManager.getWorkInfosForUniqueWorkFlow(MaintenanceWorker.PERIODIC_WORK_NAME)
            .map { infos ->
                val active = infos.firstOrNull() ?: return@map "Not Scheduled"
                when (active.state) {
                    WorkInfo.State.ENQUEUED -> "Scheduled (24h · Battery-Safe)"
                    WorkInfo.State.RUNNING -> "Running Cleanup…"
                    WorkInfo.State.SUCCEEDED -> "Completed"
                    WorkInfo.State.CANCELLED -> "Paused"
                    WorkInfo.State.FAILED -> "Retry Pending"
                    WorkInfo.State.BLOCKED -> "Waiting for Constraints"
                }
            }
    }
}
