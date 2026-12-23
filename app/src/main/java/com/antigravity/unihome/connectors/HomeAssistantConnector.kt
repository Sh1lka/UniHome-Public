package com.antigravity.unihome.connectors

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.antigravity.unihome.model.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

data class DiscoveredHomeAssistantServer(
    val name: String,
    val baseUrl: String,
    val version: String = ""
)

/**
 * Home Assistant connector:
 * 1. Local LAN discovery via Android NsdManager (`_home-assistant._tcp.`).
 * 2. REST API (`GET /api/states`) using a Long-Lived Access Token (`Authorization: Bearer ...`).
 * 3. Direct control (`POST /api/services/{domain}/{service}`) for lights, switches, climate, locks, vacuums, media players.
 */
class HomeAssistantConnector {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun discoverLocalServers(
        context: Context,
        durationMs: Long = 3500L
    ): List<DiscoveredHomeAssistantServer> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, DiscoveredHomeAssistantServer>()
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
                            val port = if (info.port in 1..65535) info.port else 8123
                            val attrs = info.attributes
                            val attrBaseUrl = attrs["base_url"]?.decodeToString()?.trim().orEmpty()
                            val internalUrl = attrs["internal_url"]?.decodeToString()?.trim().orEmpty()
                            val locationName = attrs["location_name"]?.decodeToString()?.trim().orEmpty()
                            val version = attrs["version"]?.decodeToString()?.trim().orEmpty()

                            val url = when {
                                internalUrl.startsWith("http") -> internalUrl.trimEnd('/')
                                attrBaseUrl.startsWith("http") -> attrBaseUrl.trimEnd('/')
                                host.isNotBlank() && !host.contains(':') -> "http://$host:$port"
                                else -> return
                            }
                            val displayName = locationName.ifBlank { info.serviceName.orEmpty().ifBlank { "Home Assistant" } }
                            found[url] = DiscoveredHomeAssistantServer(
                                name = displayName,
                                baseUrl = url,
                                version = version
                            )
                        }
                    })
                }
            }
        }

        try {
            nsd.discoverServices("_home-assistant._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            delay(durationMs)
        } catch (_: Throwable) {
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }

        found.values.sortedBy { it.name.lowercase() }
    }

    suspend fun fetchDevices(
        baseUrl: String,
        accessToken: String,
        defaultHome: HomeLocation
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(baseUrl)
            val req = Request.Builder()
                .url("$cleanBase/api/states")
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .header("Content-Type", "application/json")
                .get()
                .build()

            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Home Assistant HTTP ${resp.code}: ${body.take(120)}")
                }
                val arr = JSONArray(body)
                val primaryRaw = mutableListOf<Pair<String, UnifiedDevice>>()
                val sensorRaw = mutableListOf<Pair<String, UnifiedDevice>>()

                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val entityId = obj.optString("entity_id", "").trim()
                    val device = parseEntity(obj, defaultHome) ?: continue
                    val domain = entityId.substringBefore('.').lowercase()
                    if (domain == "sensor" || domain == "binary_sensor") {
                        sensorRaw.add(entityId to device)
                    } else {
                        primaryRaw.add(entityId to device)
                    }
                }

                mergeAndDeduplicateEntities(primaryRaw, sensorRaw)
            }
        }
    }

    private fun mergeAndDeduplicateEntities(
        primaryRaw: List<Pair<String, UnifiedDevice>>,
        sensorRaw: List<Pair<String, UnifiedDevice>>
    ): List<UnifiedDevice> {
        // 1. Identify base names & object_ids of main controllable devices
        val mainBases = primaryRaw
            .filter { (eid, _) -> eid.substringBefore('.').lowercase() != "lock" }
            .map { (eid, dev) ->
                eid.substringAfter('.').lowercase() to dev.name.trim().lowercase()
            }

        val auxSuffixRegex = Regex(
            "(блокировк\\S*|child[_\\s]?lock|индикатор\\S*|indicator|подсветк\\S*|backlight|buzzer|зуммер|led[_\\s]?status|status[_\\s]?led)",
            RegexOption.IGNORE_CASE
        )

        // 2. Filter out auxiliary child-lock / indicator sub-entities that belong to a parent switch/light
        val filteredPrimary = primaryRaw.filter { (eid, dev) ->
            val domain = eid.substringBefore('.').lowercase()
            val objId = eid.substringAfter('.').lowercase()
            val nameLower = dev.name.trim().lowercase()
            val isAuxChild = mainBases.any { (parentObj, parentName) ->
                if (parentObj == objId && parentName == nameLower) return@any false
                val nameStartsWithParent = parentName.length >= 3 &&
                    nameLower.startsWith("$parentName ") &&
                    auxSuffixRegex.containsMatchIn(nameLower.removePrefix(parentName))
                val idStartsWithParent = parentObj.length >= 3 &&
                    objId.startsWith("${parentObj}_") &&
                    auxSuffixRegex.containsMatchIn(objId.removePrefix(parentObj))
                nameStartsWithParent || idStartsWithParent
            }
            !(isAuxChild && (domain == "lock" || domain == "switch" || domain == "light"))
        }

        // 3. Deduplicate primary devices with identical normalized names (prefer light/climate/vacuum over switch)
        fun domainPriority(eid: String): Int = when (eid.substringBefore('.').lowercase()) {
            "light" -> 6
            "climate" -> 5
            "vacuum" -> 4
            "media_player" -> 3
            "camera" -> 2
            "switch" -> 1
            else -> 0
        }

        val dedupPrimary = LinkedHashMap<String, Pair<String, UnifiedDevice>>()
        for (pair in filteredPrimary) {
            val key = pair.second.name.trim().lowercase().replace(Regex("\\s+"), " ")
            val existing = dedupPrimary[key]
            if (existing == null || domainPriority(pair.first) > domainPriority(existing.first)) {
                dedupPrimary[key] = pair
            }
        }

        // 4. Merge child telemetry sensors (power/voltage/current/temp/humidity/battery) into their parent device
        val mergedParents = dedupPrimary.values.map { it.first to it.second }.toMutableList()
        val standaloneSensors = mutableListOf<UnifiedDevice>()

        for ((sensorEid, sensorDev) in sensorRaw) {
            val sensorObj = sensorEid.substringAfter('.').lowercase()
            val sensorName = sensorDev.name.trim().lowercase()
            var matchedIdx = -1
            var bestLen = -1

            for (idx in mergedParents.indices) {
                val (parentEid, parentDev) = mergedParents[idx]
                val parentObj = parentEid.substringAfter('.').lowercase()
                val parentName = parentDev.name.trim().lowercase()
                val nameMatch = parentName.length >= 3 && sensorName.startsWith("$parentName ")
                val idMatch = parentObj.length >= 3 && sensorObj.startsWith("${parentObj}_")
                if (nameMatch || idMatch) {
                    val score = maxOf(if (nameMatch) parentName.length else 0, if (idMatch) parentObj.length else 0)
                    if (score > bestLen) {
                        bestLen = score
                        matchedIdx = idx
                    }
                }
            }

            if (matchedIdx >= 0) {
                val (parentEid, parentDev) = mergedParents[matchedIdx]
                val safeTemp = sensorDev.temperature?.takeIf { t ->
                    val isSwitchOrLight = parentDev.category in setOf(
                        DeviceCategory.SWITCH, DeviceCategory.SOCKET, DeviceCategory.LIGHT, DeviceCategory.BREAKER
                    )
                    !isSwitchOrLight || t in -40.0..50.0
                }
                mergedParents[matchedIdx] = parentEid to parentDev.copy(
                    powerWatts = parentDev.powerWatts ?: sensorDev.powerWatts,
                    voltageVolts = parentDev.voltageVolts ?: sensorDev.voltageVolts,
                    currentAmps = parentDev.currentAmps ?: sensorDev.currentAmps,
                    temperature = parentDev.temperature ?: safeTemp,
                    humidity = parentDev.humidity ?: sensorDev.humidity,
                    battery = parentDev.battery ?: sensorDev.battery
                )
            } else {
                standaloneSensors.add(sensorDev)
            }
        }

        return mergedParents.map { it.second } + standaloneSensors
    }

    suspend fun toggleEntity(
        baseUrl: String,
        accessToken: String,
        entityId: String,
        turnOn: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(baseUrl)
            val domain = entityId.substringBefore('.').lowercase()
            val (serviceDomain, serviceName) = when (domain) {
                "lock" -> "lock" to if (turnOn) "unlock" else "lock"
                "vacuum" -> "vacuum" to if (turnOn) "start" else "return_to_base"
                "cover" -> "cover" to if (turnOn) "open_cover" else "close_cover"
                else -> domain to if (turnOn) "turn_on" else "turn_off"
            }
            val payload = JSONObject().put("entity_id", entityId).toString()
            val req = Request.Builder()
                .url("$cleanBase/api/services/$serviceDomain/$serviceName")
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(120)
                    throw IllegalStateException("HA $serviceDomain.$serviceName HTTP ${resp.code}: $err")
                }
            }
        }
    }

    suspend fun setClimateTemperature(
        baseUrl: String,
        accessToken: String,
        entityId: String,
        temperature: Double
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(baseUrl)
            val payload = JSONObject()
                .put("entity_id", entityId)
                .put("temperature", temperature)
                .toString()
            val req = Request.Builder()
                .url("$cleanBase/api/services/climate/set_temperature")
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(120)
                    throw IllegalStateException("HA climate.set_temperature HTTP ${resp.code}: $err")
                }
            }
        }
    }

    /**
     * Requests a live HLS stream URL from Home Assistant via WebSocket (`camera/stream`).
     * Works for all HA cameras (Imou Ranger 2, Xiaomi Thingino, ONVIF, RTSP, Frigate, etc.).
     */
    suspend fun fetchCameraHlsStream(
        baseUrl: String,
        accessToken: String,
        entityId: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(baseUrl)
            val wsUrl = when {
                cleanBase.startsWith("https://") -> "wss://${cleanBase.removePrefix("https://")}/api/websocket"
                cleanBase.startsWith("http://") -> "ws://${cleanBase.removePrefix("http://")}/api/websocket"
                else -> "ws://$cleanBase/api/websocket"
            }

            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<Result<String>?>(null)

            val wsReq = Request.Builder().url(wsUrl).build()
            val ws = http.newWebSocket(wsReq, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        val msg = JSONObject(text)
                        when (msg.optString("type")) {
                            "auth_required" -> {
                                val authJson = JSONObject()
                                    .put("type", "auth")
                                    .put("access_token", accessToken.trim())
                                webSocket.send(authJson.toString())
                            }
                            "auth_ok" -> {
                                val streamCmd = JSONObject()
                                    .put("id", 1)
                                    .put("type", "camera/stream")
                                    .put("entity_id", entityId)
                                    .put("format", "hls")
                                webSocket.send(streamCmd.toString())
                            }
                            "auth_invalid" -> {
                                resultRef.set(Result.failure(IllegalStateException("HA WebSocket auth_invalid")))
                                latch.countDown()
                                webSocket.close(1000, "auth_invalid")
                            }
                            "result" -> {
                                if (msg.optInt("id") == 1) {
                                    if (msg.optBoolean("success", false)) {
                                        val relUrl = msg.optJSONObject("result")?.optString("url", "").orEmpty().trim()
                                        if (relUrl.isNotBlank()) {
                                            val fullUrl = if (relUrl.startsWith("http")) relUrl else "$cleanBase/${relUrl.trimStart('/')}"
                                            resultRef.set(Result.success(fullUrl))
                                        } else {
                                            resultRef.set(Result.failure(IllegalStateException("HA вернул пустой URL потока")))
                                        }
                                    } else {
                                        val errMsg = msg.optJSONObject("error")?.optString("message", "Ошибка camera/stream")
                                            ?: "Ошибка camera/stream"
                                        resultRef.set(Result.failure(IllegalStateException(errMsg)))
                                    }
                                    latch.countDown()
                                    webSocket.close(1000, "done")
                                }
                            }
                        }
                    }.onFailure { err ->
                        resultRef.compareAndSet(null, Result.failure(err))
                        latch.countDown()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    resultRef.compareAndSet(null, Result.failure(t))
                    latch.countDown()
                }
            })

            val completed = latch.await(8, TimeUnit.SECONDS)
            if (!completed) {
                ws.cancel()
                throw IllegalStateException("Таймаут получения HLS-потока от Home Assistant")
            }
            resultRef.get()?.getOrThrow() ?: throw IllegalStateException("Не удалось получить поток камеры HA")
        }
    }

    private fun parseEntity(obj: JSONObject, defaultHome: HomeLocation): UnifiedDevice? {
        val entityId = obj.optString("entity_id", "").trim()
        if (entityId.isBlank() || !entityId.contains('.')) return null

        val domain = entityId.substringBefore('.').lowercase()
        val stateStr = obj.optString("state", "").trim()
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()

        val supportedDomains = setOf(
            "light", "switch", "climate", "vacuum", "lock", "camera", "media_player", "sensor", "binary_sensor"
        )
        if (domain !in supportedDomains) return null

        // For sensors, only keep useful smart-home telemetry (skip noisy system/uptime/sun/chip-temp sensors)
        if (domain == "sensor" || domain == "binary_sensor") {
            val devClass = attrs.optString("device_class", "").lowercase()
            val allowedClasses = setOf(
                "temperature", "humidity", "power", "energy", "voltage", "current",
                "battery", "door", "window", "motion", "moisture", "smoke", "gas", "co2", "pm25"
            )
            if (devClass !in allowedClasses) return null
            if (devClass == "temperature") {
                val eidLower = entityId.lowercase()
                val fnLower = attrs.optString("friendly_name", "").lowercase()
                val isInternalChipTemp = eidLower.contains("device_temperature") ||
                    eidLower.contains("chip_temp") ||
                    eidLower.contains("cpu_temp") ||
                    eidLower.contains("processor_temp") ||
                    eidLower.contains("internal_temp") ||
                    eidLower.contains("board_temp") ||
                    fnLower.contains("температура устройства") ||
                    fnLower.contains("температура чипа")
                if (isInternalChipTemp) return null
            }
        }

        val friendlyName = attrs.optString("friendly_name", "").trim()
            .ifBlank { entityId.substringAfter('.').replace('_', ' ') }
        val isOnline = !stateStr.equals("unavailable", ignoreCase = true) &&
            !stateStr.equals("unknown", ignoreCase = true)

        val category = when (domain) {
            "light" -> DeviceCategory.LIGHT
            "switch" -> if (friendlyName.contains("розет", true) || friendlyName.contains("plug", true) || friendlyName.contains("socket", true)) {
                DeviceCategory.SOCKET
            } else {
                DeviceCategory.SWITCH
            }
            "climate" -> DeviceCategory.CLIMATE_AC
            "vacuum" -> DeviceCategory.VACUUM
            "lock" -> DeviceCategory.DOOR_LOCK
            "camera" -> DeviceCategory.CAMERA
            "media_player" -> if (friendlyName.contains("tv", true) || friendlyName.contains("тв", true)) {
                DeviceCategory.TV
            } else {
                DeviceCategory.SPEAKER
            }
            else -> DeviceCategory.SENSOR
        }

        val isOn: Boolean? = when (domain) {
            "light", "switch" -> stateStr.equals("on", ignoreCase = true)
            "climate" -> !stateStr.equals("off", ignoreCase = true) && isOnline
            "vacuum" -> stateStr.equals("cleaning", ignoreCase = true)
            "lock" -> stateStr.equals("unlocked", ignoreCase = true)
            "media_player" -> stateStr.equals("playing", ignoreCase = true) || stateStr.equals("on", ignoreCase = true)
            else -> null
        }

        val canToggle = domain in setOf("light", "switch", "climate", "vacuum", "lock", "media_player")
        val canSetTemp = domain == "climate"

        val devClass = attrs.optString("device_class", "").lowercase()
        val numericState = stateStr.toDoubleOrNull()
        val unit = attrs.optString("unit_of_measurement", "")

        val temp = when {
            domain == "climate" -> attrs.optDouble("current_temperature", Double.NaN).takeIf { !it.isNaN() }
            devClass == "temperature" -> numericState
            else -> null
        }
        val targetTemp = if (domain == "climate") {
            attrs.optDouble("temperature", Double.NaN).takeIf { !it.isNaN() }
        } else null
        val hum = if (devClass == "humidity") numericState else null
        val powerW = if (devClass == "power") {
            numericState?.let { if (unit.equals("kW", true)) it * 1000.0 else it }
        } else null
        val volts = if (devClass == "voltage") numericState else null
        val amps = if (devClass == "current") numericState else null
        val batt = when {
            devClass == "battery" -> numericState?.toInt()?.coerceIn(0, 100)
            attrs.has("battery_level") -> attrs.optInt("battery_level", -1).takeIf { it in 0..100 }
            else -> null
        }
        val brightness = if (domain == "light" && attrs.has("brightness")) {
            val raw = attrs.optInt("brightness", -1)
            if (raw in 0..255) ((raw * 100) / 255).coerceIn(1, 100) else null
        } else null

        val statusText = when {
            !isOnline -> "Не в сети (HA)"
            domain == "climate" && targetTemp != null -> "${stateStr.uppercase()} · Цель ${targetTemp.toInt()}°C"
            domain == "sensor" && numericState != null -> "$stateStr $unit".trim()
            else -> "HA · $stateStr"
        }

        return UnifiedDevice(
            uid = "ha_${entityId.replace('.', '_')}",
            name = friendlyName,
            home = defaultHome,
            room = "Home Assistant",
            category = category,
            primarySource = Ecosystem.HOME_ASSISTANT,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.HOME_ASSISTANT,
                    externalId = entityId,
                    rawName = friendlyName,
                    model = domain
                )
            ),
            isOnline = isOnline,
            isOn = isOn,
            temperature = temp,
            targetTemperature = targetTemp,
            minTemp = attrs.optDouble("min_temp", 16.0).takeIf { !it.isNaN() } ?: 16.0,
            maxTemp = attrs.optDouble("max_temp", 30.0).takeIf { !it.isNaN() } ?: 30.0,
            humidity = hum,
            battery = batt,
            powerWatts = powerW,
            voltageVolts = volts,
            currentAmps = amps,
            brightness = brightness,
            statusText = statusText,
            canToggle = canToggle,
            canSetTemp = canSetTemp
        )
    }

    companion object {
        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
