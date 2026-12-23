package com.antigravity.unihome.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.antigravity.unihome.UniHomeApplication
import com.antigravity.unihome.connectors.EircSpbParser
import java.util.Calendar
import java.util.concurrent.TimeUnit

class EircAutoSubmitWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? UniHomeApplication ?: return Result.success()
        val prefs = app.prefs
        val nowCal = Calendar.getInstance()
        val due = EircSpbParser.isDueForMonthlySubmit(
            enabled = prefs.eircAutoSubmitEnabled,
            submitDay = prefs.eircSubmitDay,
            lastSubmitMonth = prefs.eircLastSubmitMonth,
            calendar = nowCal
        )
        if (!due) return Result.success()

        Log.i(TAG, "Monthly ЕИРЦ СПб auto-submit is due for ${EircSpbParser.currentYearMonth(nowCal)}")
        val res = app.repository.submitSauresToEircNow()
        return res.fold(
            onSuccess = { msg ->
                postNotification(applicationContext, "Показания переданы в ЕИРЦ СПб", msg)
                Result.success()
            },
            onFailure = { err ->
                Log.w(TAG, "Auto-submit failed: ${err.message}")
                postNotification(
                    applicationContext,
                    "Не удалось передать показания в ЕИРЦ СПб",
                    err.message ?: "Откройте «Связи → ЕИРЦ СПб» и проверьте вход"
                )
                Result.retry()
            }
        )
    }

    private fun postNotification(context: Context, title: String, text: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Передача показаний ЕИРЦ СПб", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_ID, notif)
        }
    }

    companion object {
        private const val TAG = "UniHomeEirc"
        private const val WORK_NAME = "unihome_eirc_monthly_submit"
        private const val CHANNEL_ID = "eirc_auto_submit"
        private const val NOTIF_ID = 71501

        fun schedule(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<EircAutoSubmitWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req
                )
            }
        }
    }
}
