package com.antigravity.unihome.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.webkit.CookieManager
import com.antigravity.unihome.MainActivity
import com.antigravity.unihome.UniHomeApplication
import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.DeviceSourceBinding
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.HomeLocation
import com.antigravity.unihome.model.UnifiedDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data class SpeakerSleepTimerRecord(
    val deviceUid: String,
    val deviceName: String,
    val yandexDeviceId: String = "",
    val yandexExtId: String = "",
    val endAtMs: Long,
    val actionType: String = ACTION_TYPE_SPEAKER_STOP
) {
    companion object {
        const val ACTION_TYPE_SPEAKER_STOP = "SPEAKER_STOP"
        const val ACTION_TYPE_POWER_OFF = "POWER_OFF"
    }
}

object SpeakerSleepTimerLogic {
    fun pruneExpired(
        records: Map<String, SpeakerSleepTimerRecord>,
        nowMs: Long
    ): Map<String, SpeakerSleepTimerRecord> = records.filterValues { it.endAtMs > nowMs }

    fun toEndAtMap(records: Map<String, SpeakerSleepTimerRecord>): Map<String, Long> =
        records.mapValues { it.value.endAtMs }

    fun findTimerEndMs(
        device: UnifiedDevice,
        timersByUid: Map<String, Long>,
        records: Map<String, SpeakerSleepTimerRecord> = emptyMap()
    ): Long? {
        timersByUid[device.uid]?.let { return it }
        if (records.isEmpty()) return null
        val yandexBinding = device.bindingFor(Ecosystem.YANDEX)
        val yandexId = yandexBinding?.externalId.orEmpty()
        val extId = yandexBinding?.extraParams?.get("yandex_ext_id").orEmpty()
        return records.values.firstOrNull { rec ->
            (yandexId.isNotBlank() && rec.yandexDeviceId == yandexId) ||
                (extId.isNotBlank() && rec.yandexExtId.equals(extId, ignoreCase = true))
        }?.endAtMs
    }
}

object SpeakerSleepTimerScheduler {
    private const val TAG = "UniHomeSleepTimer"
    const val ACTION_SPEAKER_SLEEP_STOP = "com.antigravity.unihome.ACTION_SPEAKER_SLEEP_STOP"
    const val EXTRA_DEVICE_UID = "extra_device_uid"

    fun schedule(context: Context, record: SpeakerSleepTimerRecord) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, record.deviceUid)
        runCatching {
            val triggerAt = record.endAtMs.coerceAtLeast(System.currentTimeMillis() + 1_000L)
            val showIntent = PendingIntent.getActivity(
                context,
                90999,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // setAlarmClock is Android's official user-visible countdown/alarm API:
            // never deferred by Doze (even on Vivo/Xiaomi) and grants temporary network access when firing!
            val clockScheduled = runCatching {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent), pi)
                true
            }.getOrDefault(false)
            if (!clockScheduled) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (am.canScheduleExactAlarms()) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    } else {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    }
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
            Log.i(TAG, "Scheduled sleep timer alarm (alarmClock=$clockScheduled) for [${record.deviceName}] (${record.deviceUid}) at $triggerAt")
        }.onFailure { e ->
            Log.w(TAG, "Failed to schedule alarm: ${e.message}")
        }
    }

    fun cancel(context: Context, deviceUid: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, deviceUid)
        runCatching { am.cancel(pi) }
        Log.i(TAG, "Cancelled sleep timer alarm for $deviceUid")
    }

    private fun buildPendingIntent(context: Context, deviceUid: String): PendingIntent {
        val intent = Intent(context, SpeakerSleepTimerReceiver::class.java).apply {
            action = ACTION_SPEAKER_SLEEP_STOP
            putExtra(EXTRA_DEVICE_UID, deviceUid)
        }
        val reqCode = 91000 + (deviceUid.hashCode() and 0x3FFF)
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class SpeakerSleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != SpeakerSleepTimerScheduler.ACTION_SPEAKER_SLEEP_STOP) return
        val uid = intent.getStringExtra(SpeakerSleepTimerScheduler.EXTRA_DEVICE_UID) ?: return
        val app = context.applicationContext as? UniHomeApplication ?: return
        val record = app.prefs.getSpeakerSleepTimerRecords()[uid] ?: return
        val now = System.currentTimeMillis()
        // If timer was rescheduled further into the future, re-arm instead of firing early
        if (record.endAtMs > now + 2_000L) {
            SpeakerSleepTimerScheduler.schedule(context, record)
            return
        }

        val pendingResult = goAsync()
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UniHome:SleepTimerWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(20_000L)
            }
        }.getOrNull()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Remove expired timer from prefs first so UI won't re-trigger it
                val updated = app.prefs.getSpeakerSleepTimerRecords().toMutableMap()
                updated.remove(uid)
                app.prefs.saveSpeakerSleepTimerRecords(updated)

                val extra = buildMap {
                    if (record.yandexExtId.isNotBlank()) put("yandex_ext_id", record.yandexExtId)
                }
                val isPowerOff = record.actionType == SpeakerSleepTimerRecord.ACTION_TYPE_POWER_OFF
                val syntheticDevice = UnifiedDevice(
                    uid = record.deviceUid,
                    name = record.deviceName,
                    home = HomeLocation.DEFAULT,
                    room = "",
                    category = if (isPowerOff) DeviceCategory.TV else DeviceCategory.SPEAKER,
                    primarySource = Ecosystem.YANDEX,
                    linkedSources = listOf(
                        DeviceSourceBinding(
                            ecosystem = Ecosystem.YANDEX,
                            externalId = record.yandexDeviceId.ifBlank { record.deviceUid.removePrefix("yandex_") },
                            rawName = record.deviceName,
                            extraParams = extra
                        )
                    ),
                    isOnline = true,
                    canToggle = isPowerOff
                )
                val cookies = runCatching {
                    val cm = CookieManager.getInstance()
                    listOf("https://iot.quasar.yandex.ru", "https://yandex.ru", "https://passport.yandex.ru")
                        .mapNotNull { cm.getCookie(it) }
                        .flatMap { it.split(";") }
                        .map { it.trim() }
                        .filter { it.contains("=") }
                        .associateBy { it.substringBefore("=") }
                        .values
                        .joinToString("; ")
                        .takeIf { it.isNotBlank() }
                }.getOrNull()

                val res = if (isPowerOff) {
                    app.repository.setDevicePowerExplicit(syntheticDevice, turnOn = false, webCookies = cookies)
                } else {
                    app.repository.stopSpeaker(syntheticDevice, cookies, emptyList())
                }
                Log.i("UniHomeSleepTimer", "Background sleep timer (${record.actionType}) fired for [${record.deviceName}]: success=${res.isSuccess} msg=${res.getOrNull() ?: res.exceptionOrNull()?.message}")
            } catch (e: Throwable) {
                Log.w("UniHomeSleepTimer", "Background sleep timer error: ${e.message}")
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                pendingResult.finish()
            }
        }
    }
}
