package com.antigravity.unihome.data

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.antigravity.unihome.UniHomeApplication
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly silent WorkManager worker that samples live temperature (climate sensors)
 * and power consumption (metered plugs and circuit breakers) every 15 minutes even when
 * UniHome is minimized or closed, keeping the daily 00:00 charts populated automatically.
 */
class TelemetryBackgroundWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? UniHomeApplication ?: return Result.success()
        return runCatching {
            val (tempCount, powerCount) = app.repository.collectBackgroundTelemetrySnapshot()
            Log.i(TAG, "Background 15m sample complete: tempSensors=$tempCount powerDevices=$powerCount")
            Result.success()
        }.getOrElse { err ->
            Log.w(TAG, "Background 15m sample failed: ${err.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "UniHomeBgTelemetry"
        private const val WORK_NAME = "unihome_telemetry_15m"

        fun ensureScheduled(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = PeriodicWorkRequestBuilder<TelemetryBackgroundWorker>(
                    15L, TimeUnit.MINUTES
                )
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
                Log.i(TAG, "Scheduled periodic 15-minute background telemetry recorder ($WORK_NAME)")
            }.onFailure { e ->
                Log.w(TAG, "Failed to schedule WorkManager telemetry: ${e.message}")
            }
        }
    }
}
