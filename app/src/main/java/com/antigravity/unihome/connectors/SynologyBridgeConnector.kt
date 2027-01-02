package com.antigravity.unihome.connectors

import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.DeviceRangeCapability
import com.antigravity.unihome.model.DeviceSourceBinding
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.HomeLocation
import com.antigravity.unihome.model.SmartScenario
import com.antigravity.unihome.model.SwitchChannel
import com.antigravity.unihome.model.UnifiedDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class SynologyPingInfo(
    val activeUrl: String,
    val isExternal: Boolean,
    val version: String,
    val devicesCount: Int,
    val scenariosCount: Int,
    val hasYandex: Boolean,
    val hasTuya: Boolean
)

data class SynologyPullBundle(
    val activeUrl: String,
    val yandexToken: String,
    val tuyaSession: TuyaSharingSession?,
    val devicesCount: Int,
    val scenariosCount: Int
)

/**
 * Client connector for 24/7 UniHome Bridge hosted on Synology NAS.
 * Automatically tries local LAN URL first (fast timeout), and seamlessly fails over
 * to external HTTPS DDNS URL when the phone leaves the home Wi-Fi.
 */
class SynologyBridgeConnector {
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    private val fastLanClient = OkHttpClient.Builder()
        .connectTimeout(1600, TimeUnit.MILLISECONDS)
        .readTimeout(6000, TimeUnit.MILLISECONDS)
        .build()

    private val remoteClient = OkHttpClient.Builder()
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(12000, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var lastWorkingUrl: String = ""

    private fun buildCandidates(lanUrl: String, externalUrl: String): List<Pair<String, Boolean>> {
        val raw = mutableListOf<Pair<String, Boolean>>()
        val lan = lanUrl.trim().trimEnd('/')
        val ext = externalUrl.trim().trimEnd('/')
        if (lan.isNotBlank()) raw.add(lan to (lan.startsWith("https://") || !lan.contains("192.168.")))
        if (ext.isNotBlank() && ext != lan) raw.add(ext to true)

        val preferred = lastWorkingUrl
        return if (preferred.isNotBlank() && raw.any { it.first == preferred }) {
            val first = raw.first { it.first == preferred }
            listOf(first) + raw.filterNot { it.first == preferred }
        } else {
            raw
        }
    }

    private fun clientFor(url: String): OkHttpClient =
        if (url.contains("192.168.") || url.contains("127.0.0.1") || url.contains(".local")) fastLanClient else remoteClient

    suspend fun ping(
        lanUrl: String,
        externalUrl: String,
        token: String
    ): Result<SynologyPingInfo> = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(lanUrl, externalUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Не указан адрес сервера Synology"))
        }
        var lastErr = "нет ответа"
        for ((url, isExt) in candidates) {
            try {
                val rb = Request.Builder().url("$url/api/unihome/ping").get()
                if (token.isNotBlank()) rb.header("X-UniHome-Token", token.trim())
                clientFor(url).newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = try { JSONObject(txt).optString("error") } catch (_: Exception) { "" }
                        throw IllegalStateException(msg.ifBlank { "HTTP ${resp.code}" })
                    }
                    val obj = JSONObject(txt)
                    if (!obj.optBoolean("ok", false)) {
                        throw IllegalStateException(obj.optString("error", "Ошибка сервера"))
                    }
                    lastWorkingUrl = url
                    return@withContext Result.success(
                        SynologyPingInfo(
                            activeUrl = url,
                            isExternal = isExt,
                            version = obj.optString("version", "1.0"),
                            devicesCount = obj.optInt("devicesCount", 0),
                            scenariosCount = obj.optInt("scenariosCount", 0),
                            hasYandex = obj.optBoolean("hasYandexToken", false),
                            hasTuya = obj.optBoolean("hasTuyaSession", false)
                        )
                    )
                }
            } catch (e: Exception) {
                lastErr = "$url: ${e.message}"
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    suspend fun fetchDevicesAndScenarios(
        lanUrl: String,
        externalUrl: String,
        token: String
    ): Result<Pair<List<UnifiedDevice>, List<SmartScenario>>> = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(lanUrl, externalUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Не указан адрес сервера Synology"))
        }
        var lastErr = "нет связи"
        for ((url, _) in candidates) {
            try {
                val rb = Request.Builder().url("$url/api/unihome/devices").get()
                if (token.isNotBlank()) rb.header("X-UniHome-Token", token.trim())
                clientFor(url).newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = try { JSONObject(txt).optString("error") } catch (_: Exception) { "" }
                        throw IllegalStateException(msg.ifBlank { "HTTP ${resp.code}" })
                    }
                    val root = JSONObject(txt)
                    if (!root.optBoolean("ok", false)) {
                        throw IllegalStateException(root.optString("error", "Ошибка получения устройств"))
                    }
                    lastWorkingUrl = url
                    val parsedDevices = parseDevices(root.optJSONArray("devices") ?: JSONArray())
                    val parsedScenarios = parseScenarios(root.optJSONArray("scenarios") ?: JSONArray())
                    return@withContext Result.success(parsedDevices to parsedScenarios)
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "таймаут"
            }
        }
        Result.failure(IllegalStateException("Synology недоступен: $lastErr"))
    }

    suspend fun sendCommand(
        lanUrl: String,
        externalUrl: String,
        token: String,
        action: String,
        target: String,
        value: String = "",
        home: String = "",
        uid: String = "",
        channelCode: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(lanUrl, externalUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Не указан адрес сервера Synology"))
        }
        val payload = JSONObject()
            .put("action", action)
            .put("target", target)
        if (value.isNotBlank()) payload.put("value", value)
        if (home.isNotBlank()) payload.put("home", home)
        if (uid.isNotBlank()) payload.put("uid", uid)
        if (channelCode.isNotBlank()) payload.put("channelCode", channelCode)

        var lastErr = "нет связи"
        for ((url, _) in candidates) {
            try {
                val body = payload.toString().toRequestBody(mediaJson)
                val rb = Request.Builder().url("$url/api/unihome/command").post(body)
                if (token.isNotBlank()) rb.header("X-UniHome-Token", token.trim())
                clientFor(url).newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    val obj = try { JSONObject(txt) } catch (_: Exception) { null }
                    val msg = obj?.optString("message", "").orEmpty().ifBlank { "HTTP ${resp.code}" }
                    if (!resp.isSuccessful || obj == null) {
                        throw IllegalStateException(msg)
                    }
                    lastWorkingUrl = url
                    return@withContext if (obj.optBoolean("ok", false)) {
                        Result.success(msg)
                    } else {
                        Result.failure(IllegalStateException(msg))
                    }
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "таймаут"
            }
        }
        Result.failure(IllegalStateException("Synology недоступен: $lastErr"))
    }

    suspend fun pushConfigSync(
        lanUrl: String,
        externalUrl: String,
        token: String,
        payload: JSONObject
    ): Result<String> = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(lanUrl, externalUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Укажите адрес сервера Synology"))
        }
        var lastErr = "нет связи"
        for ((url, _) in candidates) {
            try {
                val body = payload.toString().toRequestBody(mediaJson)
                val rb = Request.Builder().url("$url/api/unihome/sync-config").post(body)
                if (token.isNotBlank()) rb.header("X-UniHome-Token", token.trim())
                clientFor(url).newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    val obj = try { JSONObject(txt) } catch (_: Exception) { null }
                    val msg = obj?.optString("message", "").orEmpty()
                        .ifBlank { obj?.optString("error", "").orEmpty() }
                        .ifBlank { "HTTP ${resp.code}" }
                    if (!resp.isSuccessful || obj?.optBoolean("ok", false) != true) {
                        throw IllegalStateException(msg)
                    }
                    lastWorkingUrl = url
                    return@withContext Result.success(msg)
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "таймаут"
            }
        }
        Result.failure(IllegalStateException("Ошибка синхронизации с Synology: $lastErr"))
    }

    suspend fun pullConfig(
        lanUrl: String,
        externalUrl: String,
        token: String
    ): Result<SynologyPullBundle> = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(lanUrl, externalUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Укажите адрес сервера Synology"))
        }
        var lastErr = "нет связи"
        for ((url, _) in candidates) {
            try {
                val rb = Request.Builder().url("$url/api/unihome/pull-config").get()
                if (token.isNotBlank()) rb.header("X-UniHome-Token", token.trim())
                clientFor(url).newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    val obj = try { JSONObject(txt) } catch (_: Exception) { null }
                    if (!resp.isSuccessful || obj?.optBoolean("ok", false) != true) {
                        val err = obj?.optString("error", "").orEmpty().ifBlank { "HTTP ${resp.code}" }
                        throw IllegalStateException(err)
                    }
                    lastWorkingUrl = url
                    val yToken = obj.optString("yandexToken", "").trim()
                    val tsObj = obj.optJSONObject("tuyaSession")
                    val tSession = if (tsObj != null && (tsObj.optString("accessToken").isNotBlank() || tsObj.optString("access_token").isNotBlank())) {
                        TuyaSharingSession(
                            userCode = tsObj.optString("userCode", tsObj.optString("user_code", "")),
                            endpoint = tsObj.optString("endpoint", ""),
                            terminalId = tsObj.optString("terminalId", tsObj.optString("terminal_id", "")),
                            uid = tsObj.optString("uid", ""),
                            accessToken = tsObj.optString("accessToken", tsObj.optString("access_token", "")),
                            refreshToken = tsObj.optString("refreshToken", tsObj.optString("refresh_token", "")),
                            expireAtMs = tsObj.optLong("expireAtMs", 0L),
                            username = tsObj.optString("username", "")
                        )
                    } else null
                    return@withContext Result.success(
                        SynologyPullBundle(
                            activeUrl = url,
                            yandexToken = yToken,
                            tuyaSession = tSession,
                            devicesCount = obj.optInt("devicesCount", 0),
                            scenariosCount = obj.optInt("scenariosCount", 0)
                        )
                    )
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "таймаут"
            }
        }
        Result.failure(IllegalStateException("Не удалось получить ключи с Synology: $lastErr"))
    }

    private fun parseEcosystem(tag: String): Ecosystem = when (tag.trim().lowercase()) {
        "яндекс", "yandex" -> Ecosystem.YANDEX
        "tuya" -> Ecosystem.TUYA
        "xiaomi", "mihome", "mi home" -> Ecosystem.MI_HOME
        "midea" -> Ecosystem.MIDEA
        "saures" -> Ecosystem.SAURES
        "google", "google home" -> Ecosystem.GOOGLE_HOME
        "honor" -> Ecosystem.HONOR_CHOICE
        "ha", "home assistant" -> Ecosystem.HOME_ASSISTANT
        else -> Ecosystem.YANDEX
    }

    private fun parseCategory(label: String): DeviceCategory =
        DeviceCategory.values().firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }
            ?: DeviceCategory.OTHER

    private fun parseDevices(arr: JSONArray): List<UnifiedDevice> {
        val out = mutableListOf<UnifiedDevice>()
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val uid = d.optString("uid", "")
            if (uid.isBlank()) continue
            val name = d.optString("name", "Устройство")
            val sourceTag = d.optString("source", "Яндекс")
            val primaryEco = parseEcosystem(sourceTag)
            val home = HomeLocation.fromRawHomeName(d.optString("home", "Наш дом"), primaryEco)
            val room = d.optString("room", "Дом").ifBlank { "Дом" }
            val cat = parseCategory(d.optString("category", "Устройство"))
            val online = d.optBoolean("online", true)

            val yandexId = d.optString("yandexId", "").trim()
            val yandexExtId = d.optString("yandexExtId", "").trim()
            val tuyaIdRaw = d.optString("tuyaId", "").trim().ifBlank {
                if (uid.startsWith("tuya_") || uid.startsWith("multigang_")) {
                    uid.removePrefix("tuya_").removePrefix("multigang_")
                } else ""
            }

            val bindings = mutableListOf<DeviceSourceBinding>()
            if (yandexId.isNotBlank()) {
                bindings.add(
                    DeviceSourceBinding(
                        ecosystem = Ecosystem.YANDEX,
                        externalId = yandexId,
                        rawName = name,
                        extraParams = if (yandexExtId.isNotBlank()) mapOf("yandex_ext_id" to yandexExtId) else emptyMap()
                    )
                )
            }
            if (tuyaIdRaw.isNotBlank()) {
                bindings.add(DeviceSourceBinding(Ecosystem.TUYA, tuyaIdRaw, name))
            }
            if (bindings.isEmpty()) {
                bindings.add(DeviceSourceBinding(primaryEco, uid, name))
            }

            val chArr = d.optJSONArray("channels")
            val channels = mutableListOf<SwitchChannel>()
            if (chArr != null) {
                for (cIdx in 0 until chArr.length()) {
                    val chObj = chArr.optJSONObject(cIdx) ?: continue
                    val code = chObj.optString("code", "")
                    if (code.isBlank()) continue
                    channels.add(
                        SwitchChannel(
                            code = code,
                            label = chObj.optString("label", code),
                            isOn = chObj.optBoolean("isOn", false),
                            yandexDeviceId = chObj.optString("yandexDeviceId", ""),
                            tuyaDeviceId = tuyaIdRaw
                        )
                    )
                }
            }

            val isOnVal = if (d.has("isOn") && !d.isNull("isOn")) d.optBoolean("isOn") else null
            val tempVal = if (d.has("temp") && !d.isNull("temp")) d.optDouble("temp") else null
            val targetTempVal = if (d.has("targetTemp") && !d.isNull("targetTemp")) d.optDouble("targetTemp") else null
            val humVal = if (d.has("humidity") && !d.isNull("humidity")) d.optDouble("humidity") else null
            val brightVal = if (d.has("brightness") && !d.isNull("brightness")) d.optInt("brightness") else null

            val ranges = if (brightVal != null) {
                listOf(DeviceRangeCapability("brightness", 1.0, 100.0, 1.0, brightVal.toDouble(), true, true))
            } else {
                emptyList()
            }

            val status = d.optString("status", "").ifBlank {
                val parts = mutableListOf<String>()
                if (!online) {
                    parts.add("Не в сети")
                } else {
                    if (channels.size >= 2) {
                        val active = channels.count { it.isOn }
                        parts.add(if (active == 0) "Всё выключено" else "Вкл: $active/${channels.size}")
                    } else if (isOnVal != null) {
                        parts.add(if (isOnVal) "Включено" else "Выключено")
                    }
                    if (tempVal != null) parts.add("${"%.1f".format(java.util.Locale.US, tempVal)}°C")
                    if (humVal != null) parts.add("${humVal.toInt()}%")
                    if (brightVal != null) parts.add("$brightVal%")
                }
                parts.joinToString(" · ").ifBlank { "Synology 24/7" }
            }

            val canToggle = isOnVal != null || channels.isNotEmpty() || cat in setOf(
                DeviceCategory.LIGHT, DeviceCategory.SOCKET, DeviceCategory.SWITCH,
                DeviceCategory.BREAKER, DeviceCategory.WATER_HEATER, DeviceCategory.CLIMATE_AC
            )
            val canSetTemp = targetTempVal != null || cat in setOf(DeviceCategory.CLIMATE_AC, DeviceCategory.WATER_HEATER)

            out.add(
                UnifiedDevice(
                    uid = uid,
                    name = name,
                    home = home,
                    room = room,
                    category = cat,
                    primarySource = primaryEco,
                    linkedSources = bindings,
                    isOnline = online,
                    isOn = isOnVal,
                    temperature = tempVal,
                    targetTemperature = targetTempVal,
                    humidity = humVal,
                    brightness = brightVal,
                    statusText = status,
                    canToggle = canToggle,
                    canSetTemp = canSetTemp,
                    channels = channels,
                    rangeCapabilities = ranges
                )
            )
        }
        return out
    }

    private fun parseScenarios(arr: JSONArray): List<SmartScenario> {
        val out = mutableListOf<SmartScenario>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val id = s.optString("id", "")
            if (id.isBlank()) continue
            out.add(
                SmartScenario(
                    id = id,
                    name = s.optString("name", "Сценарий"),
                    source = parseEcosystem(s.optString("source", "Яндекс")),
                    home = HomeLocation.ALL
                )
            )
        }
        return out
    }
}
