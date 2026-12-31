package com.antigravity.unihome.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.antigravity.unihome.UniHomeApplication

class UniHomeBridgeService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UniHome::BridgeWakeLock").apply {
                acquire()
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "UniHome::BridgeWifiLock").apply {
                acquire()
            }
        } catch (_: Exception) {}
        val app = applicationContext as UniHomeApplication
        if (app.prefs.auraBridgeEnabled) {
            app.bridgeServer.start()
        }
    }

    private fun startForegroundNotification() {
        val channelId = "unihome_bridge_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(channelId, "Мост Gemini / AuraDesk", NotificationManager.IMPORTANCE_MIN)
        nm.createNotificationChannel(ch)
        val ip = UniHomeBridgeServer.getLocalIpv4() ?: "127.0.0.1"
        val notif = Notification.Builder(this, channelId)
            .setContentTitle("UniHome • Мост активен")
            .setContentText("Голосовое управление Gemini: http://$ip:8788")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .build()
        startForeground(202, notif)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun ensureStarted(context: Context) {
            try {
                val app = context.applicationContext as UniHomeApplication
                if (!app.prefs.auraBridgeEnabled) return
                val i = Intent(context, UniHomeBridgeService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, UniHomeBridgeService::class.java))
            } catch (_: Exception) {}
        }
    }
}
