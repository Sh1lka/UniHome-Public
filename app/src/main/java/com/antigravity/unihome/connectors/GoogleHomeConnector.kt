package com.antigravity.unihome.connectors

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.antigravity.unihome.model.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class DiscoveredGoogleHomeDevice(
    val ip: String,
    val port: Int = 8008,
    val name: String,
    val modelName: String,
    val category: DeviceCategory = DeviceCategory.SPEAKER,
    val sourceHint: String = "Google Cast (LAN)"
)

/**
 * Google Home connector:
 * 1. Local LAN discovery via Android NsdManager (`_googlecast._tcp.`) + Eureka Info HTTP probe on port 8008
 *    for Google Nest / Home speakers, Nest Hubs, Chromecast, and Google TV devices.
 * 2. Optional Google Smart Device Management (SDM) Cloud REST API for Nest thermostats, cameras, doorbells.
 */
class GoogleHomeConnector {
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    suspend fun discoverLocalDevices(
        context: Context,
        durationMs: Long = 3500L
    ): List<DiscoveredGoogleHomeDevice> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, DiscoveredGoogleHomeDevice>()
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return@withContext emptyList()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { nsd.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = info.host?.hostAddress?.trim().orEmpty()
                            if (host.isBlank() || host.contains(':')) return
                            val attrs = info.attributes
                            val friendlyName = attrs["fn"]?.decodeToString()?.trim()
                                ?.takeIf { it.isNotBlank() }
                                ?: info.serviceName.orEmpty().ifBlank { "Google Home ($host)" }
                            val model = attrs["md"]?.decodeToString()?.trim()
                                ?.takeIf { it.isNotBlank() }
                                ?: "Google Cast"
                            val port = if (info.port in 1..65535) info.port else 8008
                            found[host] = DiscoveredGoogleHomeDevice(
                                ip = host,
                                port = port,
                                name = friendlyName,
                                modelName = model,
                                category = inferCategory(model, friendlyName),
                                sourceHint = "mDNS _googlecast._tcp"
                            )
                        }
                    })
                }
            }
        }

        try {
            nsd.discoverServices("_googlecast._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            delay(durationMs)
        } catch (_: Throwable) {
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }

        // Enrich discovered devices via local :8008/setup/eureka_info
        found.values.map { dev ->
            probeCastDevice(dev.ip, 8008) ?: dev
        }.sortedBy { it.name.lowercase() }
    }

    suspend fun probeCastDevice(ip: String, port: Int = 8008): DiscoveredGoogleHomeDevice? =
        withContext(Dispatchers.IO) {
            val cleanIp = ip.trim()
            if (cleanIp.isBlank()) return@withContext null
            val url = "http://$cleanIp:$port/setup/eureka_info?params=name,device_info,build_info"
            runCatching {
                val req = Request.Builder().url(url).get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val name = json.optString("name", "").trim().ifBlank { "Google Home ($cleanIp)" }
                    val deviceInfo = json.optJSONObject("device_info")
                    val model = deviceInfo?.optString("model_name", "")?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Google Cast"
                    DiscoveredGoogleHomeDevice(
                        ip = cleanIp,
                        port = port,
                        name = name,
                        modelName = model,
                        category = inferCategory(model, name),
                        sourceHint = "Google Cast LAN (:8008)"
                    )
                }
            }.getOrNull()
        }

    suspend fun buildUnifiedDevices(
        savedConfigs: List<GoogleHomeDeviceConfig>,
        sdmProjectId: String = "",
        sdmAccessToken: String = ""
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        val result = mutableListOf<UnifiedDevice>()

        for (cfg in savedConfigs) {
            val probed = if (cfg.localIp.isNotBlank()) probeCastDevice(cfg.localIp, cfg.port) else null
            val online = probed != null
            val model = probed?.modelName?.ifBlank { cfg.modelName } ?: cfg.modelName
            val effectiveCategory = inferCategory(model, cfg.name).let { inferred ->
                if (inferred == DeviceCategory.TV && cfg.category == DeviceCategory.SPEAKER) DeviceCategory.TV else cfg.category
            }
            result.add(
                UnifiedDevice(
                    uid = "gh_${cfg.id}",
                    name = cfg.name,
                    home = cfg.home,
                    room = cfg.room.ifBlank { "Гостиная" },
                    category = effectiveCategory,
                    primarySource = Ecosystem.GOOGLE_HOME,
                    linkedSources = listOf(
                        DeviceSourceBinding(
                            ecosystem = Ecosystem.GOOGLE_HOME,
                            externalId = cfg.id,
                            rawName = cfg.name,
                            model = model,
                            extraParams = buildMap {
                                if (cfg.localIp.isNotBlank()) put("ip", cfg.localIp)
                                put("port", cfg.port.toString())
                            }
                        )
                    ),
                    isOnline = online,
                    statusText = if (online) "$model · Онлайн (${cfg.localIp})" else "$model · Локально",
                    canToggle = false
                )
            )
        }

        if (sdmProjectId.isNotBlank() && sdmAccessToken.isNotBlank()) {
            val sdmRes = fetchSdmCloudDevices(sdmProjectId, sdmAccessToken)
            sdmRes.onSuccess { cloudDevices ->
                val existingIds = result.map { it.uid }.toSet()
                cloudDevices.forEach { if (it.uid !in existingIds) result.add(it) }
            }.onFailure { err ->
                if (result.isEmpty()) return@withContext Result.failure(err)
            }
        }

        Result.success(result)
    }

    suspend fun fetchSdmCloudDevices(
        projectId: String,
        accessToken: String
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://smartdevicemanagement.googleapis.com/v1/enterprises/${projectId.trim()}/devices"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Google SDM HTTP ${resp.code}: ${body.take(120)}")
                }
                val root = JSONObject(body)
                val arr = root.optJSONArray("devices") ?: return@use emptyList()
                val out = mutableListOf<UnifiedDevice>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sdmName = obj.optString("name", "")
                    val type = obj.optString("type", "")
                    val traits = obj.optJSONObject("traits")
                    val customName = traits?.optJSONObject("sdm.devices.traits.Info")
                        ?.optString("customName", "").orEmpty().trim()
                    val shortId = sdmName.substringAfterLast('/').ifBlank { "sdm_$i" }
                    val displayName = customName.ifBlank { type.substringAfterLast('.').ifBlank { "Google Device" } }
                    val temp = traits?.optJSONObject("sdm.devices.traits.Temperature")
                        ?.optDouble("ambientTemperatureCelsius", Double.NaN)
                        ?.takeIf { !it.isNaN() }
                    val hum = traits?.optJSONObject("sdm.devices.traits.Humidity")
                        ?.optDouble("ambientHumidityPercent", Double.NaN)
                        ?.takeIf { !it.isNaN() }
                    val cat = when {
                        type.contains("THERMOSTAT", true) -> DeviceCategory.CLIMATE_AC
                        type.contains("CAMERA", true) || type.contains("DOORBELL", true) -> DeviceCategory.CAMERA
                        type.contains("DISPLAY", true) -> DeviceCategory.SPEAKER
                        else -> DeviceCategory.OTHER
                    }
                    out.add(
                        UnifiedDevice(
                            uid = "gh_sdm_$shortId",
                            name = displayName,
                            home = HomeLocation.DEFAULT,
                            room = "Google Home",
                            category = cat,
                            primarySource = Ecosystem.GOOGLE_HOME,
                            linkedSources = listOf(
                                DeviceSourceBinding(Ecosystem.GOOGLE_HOME, sdmName, displayName, type)
                            ),
                            isOnline = true,
                            temperature = temp,
                            humidity = hum,
                            statusText = "Google Home Cloud"
                        )
                    )
                }
                out
            }
        }
    }

    companion object {
        fun inferCategory(model: String, name: String): DeviceCategory {
            val s = "$model $name".lowercase()
            return when {
                s.contains("chromecast") || s.contains("google tv") || s.contains("android tv") ||
                    s.contains("ugoos") || s.contains("x4") || s.contains("x5") ||
                    s.contains("am6") || s.contains("tox") || s.contains("box") ||
                    s.contains("пристав") || s.contains("shield") || s.contains("tv") ->
                    DeviceCategory.TV
                s.contains("thermostat") || s.contains("climate") -> DeviceCategory.CLIMATE_AC
                s.contains("cam") || s.contains("doorbell") -> DeviceCategory.CAMERA
                s.contains("light") || s.contains("lamp") || s.contains("bulb") -> DeviceCategory.LIGHT
                s.contains("plug") || s.contains("socket") -> DeviceCategory.SOCKET
                else -> DeviceCategory.SPEAKER
            }
        }
    }
}
