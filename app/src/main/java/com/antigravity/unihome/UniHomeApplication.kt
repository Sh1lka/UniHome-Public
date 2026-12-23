package com.antigravity.unihome

import android.app.Application
import com.antigravity.unihome.connectors.*
import com.antigravity.unihome.data.EircAutoSubmitWorker
import com.antigravity.unihome.data.SecurePrefs
import com.antigravity.unihome.data.TelemetryBackgroundWorker
import com.antigravity.unihome.data.UnifiedHomeRepository

class UniHomeApplication : Application() {
    lateinit var prefs: SecurePrefs
        private set
    lateinit var repository: UnifiedHomeRepository
        private set
    lateinit var bleConnector: XiaomiBleConnector
        private set
    lateinit var go2rtcEngine: LocalGo2RtcEngine
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = SecurePrefs(this)
        bleConnector = XiaomiBleConnector(this)
        go2rtcEngine = LocalGo2RtcEngine(this)
        repository = UnifiedHomeRepository(
            prefs = prefs,
            yandex = YandexIoTConnector(),
            tuya = TuyaCloudConnector(),
            xiaomi = XiaomiCloudConnector(),
            midea = MideaCloudConnector(),
            onvif = OnvifPtzClient(),
            glagol = YandexGlagolClient(this)
        )
        TelemetryBackgroundWorker.ensureScheduled(this)
        EircAutoSubmitWorker.schedule(this)
    }
}
