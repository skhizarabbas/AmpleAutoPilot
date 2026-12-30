package com.example.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.datastore.UserPreferencesDataStore
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.repository.OfflineSettingsRepository
import com.example.data.repository.RoomActivityLogRepository
import com.example.domain.model.ActivitySeverity
import java.util.concurrent.TimeUnit

/**
 * Lightweight, offline-only WorkManager task optimized for mid-range devices.
 * Prunes expired local activity logs based on user retention settings and records
 * a timestamped local maintenance verification entry.
 */
class MaintenanceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val database = AmpleAutoPilotDatabase.getInstance(applicationContext)
            val dataStore = UserPreferencesDataStore(applicationContext)
            val activityLogRepository = RoomActivityLogRepository(database.activityLogDao())
            val settingsRepository = OfflineSettingsRepository(
                preferencesDataStore = dataStore,
                appSettingsDao = database.appSettingsDao(),
                activityLogRepository = activityLogRepository
            )

            val settings = settingsRepository.getSettingsSnapshot()
            val now = System.currentTimeMillis()
            val cutoffMillis = now - TimeUnit.DAYS.toMillis(settings.activityLogRetentionDays.toLong())
            val prunedCount = activityLogRepository.pruneOlderThan(cutoffMillis)

            settingsRepository.recordMaintenanceRun(now)
            activityLogRepository.log(
                category = "MAINTENANCE",
                message = "Local DB maintenance completed · pruned $prunedCount expired log(s) (retention ${settings.activityLogRetentionDays}d)",
                severity = ActivitySeverity.INFO
            )
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "ample_autopilot_periodic_maintenance"
        const val IMMEDIATE_WORK_NAME = "ample_autopilot_immediate_maintenance"
    }
}
