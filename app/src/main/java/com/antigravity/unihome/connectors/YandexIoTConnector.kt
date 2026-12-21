package com.antigravity.unihome.connectors

import android.util.Log
import com.antigravity.unihome.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class YandexSyncResult(
    val devices: List<UnifiedDevice>,
    val scenarios: List<SmartScenario>
)

data class ParsedYandexCapabilities(
    val canToggle: Boolean = false,
    val isOn: Boolean? = null,
    val onOffRetrievable: Boolean = true,
    val onOffSplit: Boolean = false,
    val canPause: Boolean = false,
    val canSetTemp: Boolean = false,
    val targetTemp: Double? = null,
    val minTemp: Double = 16.0,
    val maxTemp: Double = 75.0,
    val brightness: Int? = null,
    val modes: List<DeviceModeCapability> = emptyList(),
    val ranges: List<DeviceRangeCapability> = emptyList(),
    val toggles: List<DeviceToggleCapability> = emptyList(),
    val customButtons: List<DeviceCustomButton> = emptyList()
)

object YandexCapabilityParser {
    fun parseCapabilities(capsArray: JsonArray?): ParsedYandexCapabilities {
        if (capsArray == null) return ParsedYandexCapabilities()
        var isOn: Boolean? = null
        var canToggle = false
        var onOffRetrievable = true
        var onOffSplit = false
        var canPause = false
        var canSetTemp = false
        var targetTemp: Double? = null
        var minTemp = 16.0
        var maxTemp = 75.0
        var brightness: Int? = null
        val modes = mutableListOf<DeviceModeCapability>()
        val ranges = mutableListOf<DeviceRangeCapability>()
        val toggles = mutableListOf<DeviceToggleCapability>()
        val customButtons = mutableListOf<DeviceCustomButton>()

        capsArray.forEach { capEl ->
            val cap = capEl.jsonObject
            val capType = cap["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val retrievable = cap["retrievable"]?.jsonPrimitive?.booleanOrNull ?: true
            val state = cap["state"]?.takeIf { it !is JsonNull }?.jsonObject
            val params = cap["parameters"]?.takeIf { it !is JsonNull }?.jsonObject
            val instance = state?.get("instance")?.jsonPrimitive?.contentOrNull
                ?: params?.get("instance")?.jsonPrimitive?.contentOrNull.orEmpty()

            when {
                capType == "devices.capabilities.on_off" -> {
                    canToggle = true
                    isOn = state?.get("value")?.jsonPrimitive?.booleanOrNull
                    onOffRetrievable = retrievable
                    onOffSplit = params?.get("split")?.jsonPrimitive?.booleanOrNull ?: false
                }
                capType == "devices.capabilities.toggle" -> {
                    if (instance == "pause") canPause = true
                    if (instance.isNotBlank()) {
                        toggles.add(
                            DeviceToggleCapability(
                                instance = instance,
                                currentValue = state?.get("value")?.jsonPrimitive?.booleanOrNull,
                                retrievable = retrievable
                            )
                        )
                    }
                }
                capType == "devices.capabilities.range" -> {
                    val range = params?.get("range")?.takeIf { it !is JsonNull }?.jsonObject
                    val minVal = range?.get("min")?.jsonPrimitive?.doubleOrNull
                    val maxVal = range?.get("max")?.jsonPrimitive?.doubleOrNull
                    val precVal = range?.get("precision")?.jsonPrimitive?.doubleOrNull ?: 1.0
                    val randAccess = params?.get("random_access")?.jsonPrimitive?.booleanOrNull
                        ?: (minVal != null && maxVal != null)
                    val curVal = state?.get("value")?.jsonPrimitive?.doubleOrNull
                    if (instance == "temperature") {
                        canSetTemp = true
                        targetTemp = curVal
                        minTemp = minVal ?: 16.0
                        maxTemp = maxVal ?: 75.0
                    } else if (instance == "brightness") {
                        brightness = curVal?.toInt()
                    }
                    if (instance.isNotBlank()) {
                        ranges.add(
                            DeviceRangeCapability(
                                instance = instance,
                                min = minVal,
                                max = maxVal,
                                precision = precVal,
                                currentValue = curVal,
                                randomAccess = randAccess,
                                retrievable = retrievable
                            )
                        )
                    }
                }
                capType == "devices.capabilities.mode" -> {
                    val modeValues = mutableListOf<String>()
                    val modeNamesMap = mutableMapOf<String, String>()
                    params?.get("modes")?.takeIf { it !is JsonNull }?.jsonArray?.forEach { mEl ->
                        val mObj = mEl.jsonObject
                        val v = mObj["value"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        modeValues.add(v)
                        mObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { n ->
                            modeNamesMap[v] = n
                        }
                    }
                    val curVal = state?.get("value")?.jsonPrimitive?.contentOrNull
                    if (instance.isNotBlank() && modeValues.isNotEmpty()) {
                        modes.add(
                            DeviceModeCapability(
                                instance = instance,
                                modes = modeValues,
                                currentValue = curVal,
                                modeNames = modeNamesMap
                            )
                        )
                    }
                }
                capType.contains("custom_button") || capType == "devices.capabilities.quasar.custom_button" -> {
                    val btnId = params?.get("instance")?.jsonPrimitive?.contentOrNull
                        ?: instance
                    val btnName = params?.get("name")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                        ?: btnId
                    if (btnId.isNotBlank()) {
                        customButtons.add(DeviceCustomButton(instance = btnId, name = btnName))
                    }
                }
                capType == "devices.capabilities.ir_remote" -> {
                    // Some Quasar IR devices embed custom buttons inside ir_remote parameters
                    val btnArr = params?.get("buttons")?.takeIf { it !is JsonNull }?.jsonArray
                        ?: params?.get("custom_buttons")?.takeIf { it !is JsonNull }?.jsonArray
                    btnArr?.forEach { bEl ->
                        val bObj = bEl.jsonObject
                        val bId = bObj["id"]?.jsonPrimitive?.contentOrNull
                            ?: bObj["instance"]?.jsonPrimitive?.contentOrNull
                            ?: bObj["key"]?.jsonPrimitive?.contentOrNull
                            ?: return@forEach
                        val bName = bObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: bId
                        customButtons.add(DeviceCustomButton(instance = bId, name = bName))
                    }
                }
            }
        }

        return ParsedYandexCapabilities(
            canToggle = canToggle,
            isOn = isOn,
            onOffRetrievable = onOffRetrievable,
            onOffSplit = onOffSplit,
            canPause = canPause,
            canSetTemp = canSetTemp,
            targetTemp = targetTemp,
            minTemp = minTemp,
            maxTemp = maxTemp,
            brightness = brightness,
            modes = modes,
            ranges = ranges,
            toggles = toggles,
            customButtons = customButtons
        )
    }

    fun buildActionPayload(
        deviceId: String,
        type: String,
        instance: String,
        value: JsonElement,
        relative: Boolean = false
    ): JsonObject = buildJsonObject {
        putJsonArray("devices") {
            addJsonObject {
                put("id", deviceId)
                putJsonArray("actions") {
                    addJsonObject {
                        put("type", type)
                        putJsonObject("state") {
                            put("instance", instance)
                            put("value", value)
                            if (relative) put("relative", true)
                        }
                    }
                }
            }
        }
    }

    fun buildQuasarActionPayload(
        type: String,
        instance: String,
        value: JsonElement,
        relative: Boolean = false
    ): JsonObject = buildJsonObject {
        putJsonArray("actions") {
            addJsonObject {
                put("type", type)
                putJsonObject("state") {
                    put("instance", instance)
                    put("value", value)
                    if (relative) put("relative", true)
                }
            }
        }
    }

    fun labelForThermostatMode(mode: String): String = when (mode.lowercase()) {
        "auto" -> "Авто"
        "cool" -> "Охлаждение"
        "heat" -> "Обогрев"
        "dry" -> "Осушение"
        "fan_only", "wind" -> "Вентиляция"
        "eco" -> "Эко"
        "turbo" -> "Турбо"
        "quiet" -> "Тихий"
        else -> mode.replaceFirstChar { it.uppercase() }
    }

    fun labelForFanSpeed(speed: String): String = when (speed.lowercase()) {
        "auto" -> "Авто"
        "quiet", "min" -> "Тихий"
        "low" -> "Низкая"
        "medium", "normal" -> "Средняя"
        "high", "max" -> "Высокая"
        "turbo" -> "Турбо"
        else -> speed.replaceFirstChar { it.uppercase() }
    }

    fun labelForSwing(swing: String): String = when (swing.lowercase()) {
        "auto" -> "Авто"
        "horizontal" -> "Горизонт."
        "vertical" -> "Вертикальн."
        "stationary" -> "Стоп"
        "low" -> "Низкая"
        "medium" -> "Средняя"
        "high" -> "Высокая"
        else -> swing.replaceFirstChar { it.uppercase() }
    }

    fun labelForInputSource(src: String): String = when (src.lowercase()) {
        "one" -> "Вход 1"
        "two" -> "Вход 2"
        "three" -> "Вход 3"
        "four" -> "Вход 4"
        "five" -> "Вход 5"
        "six" -> "Вход 6"
        "seven" -> "Вход 7"
        "eight" -> "Вход 8"
        "nine" -> "Вход 9"
        "ten" -> "Вход 10"
        else -> src.uppercase()
    }

    fun labelForToggle(instance: String): String = when (instance.lowercase()) {
        "mute" -> "Без звука"
        "pause" -> "Пауза"
        "backlight" -> "Подсветка"
        "ionization" -> "Ионизация"
        "oscillation" -> "Вращение"
        "controls_locked" -> "Защита от детей"
        "keep_warm" -> "Подогрев"
        else -> instance.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

class YandexIoTConnector {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    companion object {
        const val BASE_URL = "https://api.iot.yandex.net/v1.0"
        const val DEFAULT_CLIENT_ID = "a7b57c3ac8ca4f04b87da5038ec2b2b3"
        const val OAUTH_GUIDE_URL =
            "https://oauth.yandex.ru/authorize?response_type=token&client_id=$DEFAULT_CLIENT_ID"
    }

    suspend fun fetchUserInfo(rawToken: String): Result<YandexSyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            val token = normalizeToken(rawToken)
            require(token.isNotBlank()) { "Токен Яндекса не указан" }

            val req = Request.Builder()
                .url("$BASE_URL/user/info")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Яндекс API HTTP ${resp.code}: ${body.take(180)}")
                }
                val root = json.parseToJsonElement(body).jsonObject
                if (root["status"]?.jsonPrimitive?.contentOrNull == "error") {
                    throw IllegalStateException(root["message"]?.jsonPrimitive?.contentOrNull ?: "Ошибка Яндекс API")
                }

                val householdNames = mutableMapOf<String, String>()
                root["households"]?.jsonArray?.forEach { hh ->
                    val obj = hh.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Мой дом"
                    householdNames[id] = name
                }

                val roomNames = mutableMapOf<String, String>()
                val roomHouseholds = mutableMapOf<String, String>()
                root["rooms"]?.jsonArray?.forEach { rm ->
                    val obj = rm.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    roomNames[id] = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Без комнаты"
                    obj["household_id"]?.jsonPrimitive?.contentOrNull?.let { roomHouseholds[id] = it }
                }

                val devices = mutableListOf<UnifiedDevice>()
                root["devices"]?.jsonArray?.forEach { devEl ->
                    val obj = devEl.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Устройство"
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val roomId = obj["room"]?.jsonPrimitive?.contentOrNull
                    val hhId = obj["household_id"]?.jsonPrimitive?.contentOrNull
                        ?: roomId?.let { roomHouseholds[it] }
                    val hhName = hhId?.let { householdNames[it] } ?: "Наш дом"
                    val roomName = roomId?.let { roomNames[it] } ?: "Без комнаты"
                    val home = HomeLocation.fromRawHomeName(hhName, Ecosystem.YANDEX)

                    var stateStr = obj["state"]?.jsonPrimitive?.contentOrNull
                    val extIdVal = obj["external_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val skillIdVal = obj["skill_id"]?.jsonPrimitive?.contentOrNull.orEmpty()

                    val isMeterDevice = type.contains("meter", ignoreCase = true) ||
                        name.contains("электр", ignoreCase = true) ||
                        name.contains("счетчик", ignoreCase = true) ||
                        name.contains("счётчик", ignoreCase = true) ||
                        extIdVal.matches(Regex("^m\\d+$", RegexOption.IGNORE_CASE))

                    // For smart meters / polling-only skills, GET /v1.0/devices/{id} forces Yandex Cloud
                    // to query the manufacturer skill LIVE and return up-to-date readings & online state!
                    val effectiveObj = if (isMeterDevice) {
                        val liveObj = fetchSingleDeviceLive(token, id)
                        if (liveObj != null) {
                            stateStr = liveObj["state"]?.jsonPrimitive?.contentOrNull ?: stateStr
                            safeLog("YandexMeter [$name] id=$id extId=$extIdVal liveJson=${liveObj.toString().take(900)}")
                            liveObj
                        } else {
                            safeLog("YandexMeter [$name] id=$id extId=$extIdVal cachedProps=${obj["properties"]?.toString()?.take(600)}")
                            obj
                        }
                    } else {
                        obj
                    }
                    val isOnline = stateStr != "offline" && stateStr != "unconfigured" && stateStr != "not_found"

                    val parsedCaps = YandexCapabilityParser.parseCapabilities(
                        effectiveObj["capabilities"]?.takeIf { it !is JsonNull }?.jsonArray
                    )
                    val isOn = parsedCaps.isOn
                    val canToggle = parsedCaps.canToggle
                    val canPause = parsedCaps.canPause
                    val canSetTemp = parsedCaps.canSetTemp
                    val targetTemp = parsedCaps.targetTemp
                    val minTemp = parsedCaps.minTemp
                    val maxTemp = parsedCaps.maxTemp
                    val brightness = parsedCaps.brightness

                    var temperature: Double? = null
                    var humidity: Double? = null
                    var battery: Int? = null
                    var lastUpdatedSec: Long? = null
                    var powerWatts: Double? = null
                    var voltageVolts: Double? = null
                    var currentAmps: Double? = null
                    val meterReadings = mutableListOf<String>()

                    effectiveObj["properties"]?.jsonArray?.forEach { propEl ->
                        val prop = propEl.jsonObject
                        prop["last_updated"]?.jsonPrimitive?.doubleOrNull?.toLong()?.takeIf { it > 0L }?.let { lu ->
                            if (lastUpdatedSec == null || lu > lastUpdatedSec!!) lastUpdatedSec = lu
                        }
                        val state = prop["state"]?.takeIf { it !is JsonNull }?.jsonObject ?: return@forEach
                        val params = prop["parameters"]?.takeIf { it !is JsonNull }?.jsonObject
                        val instance = state["instance"]?.jsonPrimitive?.contentOrNull
                            ?: params?.get("instance")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val unit = params?.get("unit")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val numVal = state["value"]?.jsonPrimitive?.doubleOrNull
                        val strVal = state["value"]?.jsonPrimitive?.contentOrNull
                        when (instance) {
                            "temperature" -> if (numVal != null) temperature = numVal
                            "humidity" -> if (numVal != null) humidity = numVal
                            "battery_level", "rcu_battery", "remote_battery", "battery" -> if (numVal != null) battery = numVal.toInt()
                            "power" -> if (numVal != null) powerWatts = numVal
                            "voltage" -> if (numVal != null) voltageVolts = numVal
                            "amperage" -> if (numVal != null) currentAmps = numVal
                            "electricity_meter", "meter" -> if (numVal != null) {
                                val u = when {
                                    unit.contains("kilowatt_hour") -> "кВт·ч"
                                    unit.contains("cubic_meter") -> "м³"
                                    else -> "кВт·ч"
                                }
                                meterReadings.add("${formatMeterValue(numVal)} $u")
                            }
                            "water_meter", "gas_meter" -> if (numVal != null) {
                                meterReadings.add("${formatMeterValue(numVal)} м³")
                            }
                            "heat_meter" -> if (numVal != null) {
                                meterReadings.add("${formatMeterValue(numVal)} Гкал")
                            }
                            else -> {
                                if (isMeterDevice && numVal != null) {
                                    val u = when {
                                        unit.contains("kilowatt_hour") -> "кВт·ч"
                                        unit.contains("watt") -> "Вт"
                                        unit.contains("volt") -> "В"
                                        unit.contains("ampere") -> "А"
                                        unit.contains("cubic_meter") -> "м³"
                                        else -> ""
                                    }
                                    meterReadings.add(if (u.isNotBlank()) "${formatMeterValue(numVal)} $u" else formatMeterValue(numVal))
                                } else if (isMeterDevice && !strVal.isNullOrBlank()) {
                                    meterReadings.add("$instance: $strVal")
                                }
                            }
                        }
                    }
                    if (lastUpdatedSec == null) {
                        obj["capabilities"]?.jsonArray?.forEach { capEl ->
                            capEl.jsonObject["last_updated"]?.jsonPrimitive?.doubleOrNull?.toLong()?.takeIf { it > 0L }?.let { lu ->
                                if (lastUpdatedSec == null || lu > lastUpdatedSec!!) lastUpdatedSec = lu
                            }
                        }
                    }
                    if (powerWatts == null && voltageVolts != null && currentAmps != null) {
                        powerWatts = voltageVolts!! * currentAmps!!
                    }

                    val category = mapYandexCategory(type, name)
                    if (category == DeviceCategory.IR_REMOTE || category == DeviceCategory.CLIMATE_AC || category == DeviceCategory.SENSOR || category == DeviceCategory.TV) {
                        val extId = obj["external_id"]?.jsonPrimitive?.contentOrNull
                        val skillId = obj["skill_id"]?.jsonPrimitive?.contentOrNull
                        safeLog(
                            "YandexDev [$name] home=$hhName room=$roomName type=$type extId=$extId skill=$skillId " +
                                "state=$stateStr online=$isOnline isOn=$isOn temp=$temperature hum=$humidity batt=$battery lastUpd=$lastUpdatedSec"
                        )
                    }
                    if (category == DeviceCategory.CLIMATE_AC || category == DeviceCategory.TV) {
                        val capsJson = effectiveObj["capabilities"]?.toString().orEmpty()
                        safeLog("YandexCaps [$name] id=$id type=$type caps=${capsJson.take(2400)}")
                    }
                    if (category == DeviceCategory.SPEAKER) {
                        val capSummary = obj["capabilities"]?.jsonArray?.joinToString(", ") { c ->
                            val co = c.jsonObject
                            val ct = co["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val ci = co["parameters"]?.takeIf { it !is JsonNull }?.jsonObject?.get("instance")?.jsonPrimitive?.contentOrNull.orEmpty()
                            "$ct($ci)"
                        }.orEmpty()
                        safeLog("Speaker [$name] id=$id type=$type room=$roomName caps=[$capSummary]")
                    }
                    val statusParts = mutableListOf<String>()
                    if (!isOnline) {
                        statusParts.add(if (stateStr == "unconfigured") "Нужна настройка" else "Не в сети")
                    } else {
                        if (category == DeviceCategory.CLIMATE_AC) {
                            val acMode = parsedCaps.modes.firstOrNull { it.instance == "thermostat" }?.currentValue
                            if (!acMode.isNullOrBlank()) {
                                statusParts.add(YandexCapabilityParser.labelForThermostatMode(acMode))
                            }
                        }
                        if (temperature != null) statusParts.add("${"%.1f".format(temperature)}°C")
                        if (humidity != null) statusParts.add("${humidity.toInt()}%")
                        if (targetTemp != null && canSetTemp) statusParts.add("Цель ${targetTemp.toInt()}°C")
                        if (powerWatts != null) {
                            if (category == DeviceCategory.BREAKER || powerWatts!! >= 1000.0) {
                                statusParts.add(String.format(java.util.Locale.US, "%.2f кВт", powerWatts!! / 1000.0))
                            } else if (powerWatts!! > 0) {
                                statusParts.add("${powerWatts!!.toInt()} Вт")
                            }
                        }
                        if (voltageVolts != null && category == DeviceCategory.BREAKER) {
                            statusParts.add("${voltageVolts!!.toInt()} В")
                        }
                        if (meterReadings.isNotEmpty()) {
                            statusParts.addAll(meterReadings)
                        }
                        if (battery != null) statusParts.add("🔋$battery%")
                        if (statusParts.isEmpty()) {
                            statusParts.add(
                                when (isOn) {
                                    true -> "Включено"
                                    false -> "Выключено"
                                    null -> if (category == DeviceCategory.TV) "ИК-пульт" else "Онлайн"
                                }
                            )
                        }
                    }

                    devices.add(
                        UnifiedDevice(
                            uid = "yandex_$id",
                            name = name,
                            home = home,
                            room = roomName,
                            category = category,
                            primarySource = Ecosystem.YANDEX,
                            linkedSources = listOf(
                                DeviceSourceBinding(
                                    ecosystem = Ecosystem.YANDEX,
                                    externalId = id,
                                    rawName = name,
                                    model = type,
                                    extraParams = buildMap {
                                        if (extIdVal.isNotBlank()) put("yandex_ext_id", extIdVal)
                                        if (skillIdVal.isNotBlank()) put("yandex_skill_id", skillIdVal)
                                    }
                                )
                            ),
                            isOnline = isOnline,
                            isOn = isOn,
                            temperature = temperature,
                            targetTemperature = targetTemp,
                            minTemp = minTemp,
                            maxTemp = maxTemp,
                            humidity = humidity,
                            battery = battery,
                            lastUpdatedSec = lastUpdatedSec,
                            powerWatts = powerWatts,
                            voltageVolts = voltageVolts,
                            currentAmps = currentAmps,
                            brightness = brightness,
                            statusText = statusParts.joinToString(" • "),
                            canToggle = canToggle,
                            canPause = canPause || category == DeviceCategory.SPEAKER,
                            canSetTemp = canSetTemp,
                            modeCapabilities = parsedCaps.modes,
                            rangeCapabilities = parsedCaps.ranges,
                            toggleCapabilities = parsedCaps.toggles,
                            customButtons = parsedCaps.customButtons,
                            onOffRetrievable = parsedCaps.onOffRetrievable,
                            onOffSplit = parsedCaps.onOffSplit
                        )
                    )
                }

                val scenarios = mutableListOf<SmartScenario>()
                root["scenarios"]?.jsonArray?.forEach { scEl ->
                    val obj = scEl.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Сценарий"
                    val isActive = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: true
                    if (isActive) {
                        scenarios.add(
                            SmartScenario(
                                id = "yandex_sc_$id",
                                name = name,
                                description = "Сценарий из Дома с Алисой",
                                source = Ecosystem.YANDEX,
                                home = HomeLocation.ALL
                            )
                        )
                    }
                }

                YandexSyncResult(devices = devices, scenarios = scenarios)
            }
        }
    }

    suspend fun setOnOff(rawToken: String, deviceId: String, turnOn: Boolean): Result<Unit> =
        sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.on_off",
            instance = "on",
            value = JsonPrimitive(turnOn)
        )

    suspend fun setTargetTemperature(rawToken: String, deviceId: String, temperature: Double): Result<Unit> =
        sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.range",
            instance = "temperature",
            value = JsonPrimitive(temperature.toInt())
        )

    suspend fun setPause(rawToken: String, deviceId: String, pause: Boolean): Result<Unit> =
        sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.toggle",
            instance = "pause",
            value = JsonPrimitive(pause)
        )

    suspend fun setMode(
        rawToken: String,
        deviceId: String,
        instance: String,
        value: String
    ): Result<Unit> =
        sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.mode",
            instance = instance,
            value = JsonPrimitive(value)
        )

    suspend fun setRange(
        rawToken: String,
        deviceId: String,
        instance: String,
        value: Double,
        relative: Boolean = false
    ): Result<Unit> {
        val numJson = if (value % 1.0 == 0.0) JsonPrimitive(value.toInt()) else JsonPrimitive(value)
        return sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.range",
            instance = instance,
            value = numJson,
            relative = relative
        )
    }

    suspend fun setToggle(
        rawToken: String,
        deviceId: String,
        instance: String,
        value: Boolean
    ): Result<Unit> =
        sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.toggle",
            instance = instance,
            value = JsonPrimitive(value)
        )

    suspend fun pressCustomButton(
        rawToken: String,
        deviceId: String,
        buttonInstance: String,
        webCookies: String? = null
    ): Result<Unit> {
        val official = sendCapability(
            rawToken = rawToken,
            deviceId = deviceId,
            type = "devices.capabilities.custom_button",
            instance = buttonInstance,
            value = JsonPrimitive(true)
        )
        if (official.isSuccess || webCookies.isNullOrBlank()) return official
        return sendQuasarDeviceAction(
            deviceId = deviceId,
            type = "devices.capabilities.custom_button",
            instance = buttonInstance,
            value = JsonPrimitive(true),
            relative = false,
            cookieHeader = webCookies
        )
    }

    suspend fun fetchQuasarDeviceCapabilities(
        deviceId: String,
        webCookies: String?,
        rawToken: String? = null
    ): Result<ParsedYandexCapabilities> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanId = deviceId.removePrefix("yandex_")
            var merged: ParsedYandexCapabilities? = null

            // 1. Check Quasar internal device endpoints (returns full IR remote custom buttons & Russian mode names!)
            if (!webCookies.isNullOrBlank()) {
                val quasarUrls = listOf(
                    "https://iot.quasar.yandex.ru/m/user/devices/$cleanId",
                    "https://iot.quasar.yandex.ru/m/v2/user/devices/$cleanId"
                )
                for (qUrl in quasarUrls) {
                    val req = Request.Builder()
                        .url(qUrl)
                        .header("Cookie", webCookies)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                        .get()
                        .build()
                    val parsedFromQuasar = runCatching {
                        client.newCall(req).execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            if (!resp.isSuccessful) return@use null
                            val root = json.parseToJsonElement(body).jsonObject
                            val parsed = YandexCapabilityParser.parseCapabilities(
                                root["capabilities"]?.takeIf { it !is JsonNull }?.jsonArray
                            )
                            safeLog(
                                "QuasarDeviceDetail ($cleanId) OK: modes=${parsed.modes.size} " +
                                    "ranges=${parsed.ranges.size} toggles=${parsed.toggles.size} custom=${parsed.customButtons.size}"
                            )
                            parsed
                        }
                    }.getOrNull()
                    if (parsedFromQuasar != null) {
                        merged = parsedFromQuasar
                        break
                    }
                }
            }

            // 2. Fallback / supplement via official OAuth GET /v1.0/devices/{id}
            if (merged == null && !rawToken.isNullOrBlank()) {
                val token = normalizeToken(rawToken)
                val liveObj = fetchSingleDeviceLive(token, cleanId)
                if (liveObj != null) {
                    val capsStr = liveObj["capabilities"]?.toString().orEmpty()
                    safeLog("YandexLiveDevice ($cleanId) caps=${capsStr.take(2000)}")
                    merged = YandexCapabilityParser.parseCapabilities(
                        liveObj["capabilities"]?.takeIf { it !is JsonNull }?.jsonArray
                    )
                }
            }

            merged ?: throw IllegalStateException("Не удалось загрузить возможности устройства")
        }
    }

    suspend fun sendQuasarDeviceAction(
        deviceId: String,
        type: String,
        instance: String,
        value: JsonElement,
        relative: Boolean = false,
        cookieHeader: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanId = deviceId.removePrefix("yandex_")
            val csrfReq = Request.Builder()
                .url("https://yandex.ru/iot")
                .header("Cookie", cookieHeader)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .get()
                .build()
            val iotHtml = client.newCall(csrfReq).execute().use { it.body?.string().orEmpty() }
            val csrf = Regex(""""csrfToken2"\s*:\s*"([^"]+)"""").find(iotHtml)?.groupValues?.get(1)
                ?: throw IllegalStateException("CSRF-токен Яндекса не найден")

            val payload = YandexCapabilityParser.buildQuasarActionPayload(type, instance, value, relative).toString()
            val req = Request.Builder()
                .url("https://iot.quasar.yandex.ru/m/user/devices/$cleanId/actions")
                .header("Cookie", cookieHeader)
                .header("x-csrf-token", csrf)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
            client.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Quasar action HTTP ${resp.code}: ${txt.take(120)}")
                }
                val obj = runCatching { json.parseToJsonElement(txt).jsonObject }.getOrNull()
                if (obj?.get("status")?.jsonPrimitive?.contentOrNull == "error") {
                    throw IllegalStateException(obj["message"]?.jsonPrimitive?.contentOrNull ?: "Ошибка Quasar")
                }
            }
        }
    }

    /**
     * Stops playback on a Yandex Station / Mini 2 speaker:
     * 1. Tries official Yandex IoT API (`devices.capabilities.toggle` pause=true).
     * 2. Falls back to Quasar text_action ("пауза") via UniHome's own Yandex WebView cookies
     *    (exact mechanism used by AlexxIT/YandexStation), which works on ALL Yandex Mini 2 / Station models.
     */
    suspend fun stopSpeakerPlayback(
        rawToken: String,
        deviceId: String,
        speakerName: String,
        webCookies: String?,
        existingScenarios: List<SmartScenario> = emptyList()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Official IoT API toggle pause=true
            val officialPause = setPause(rawToken, deviceId, true)
            if (officialPause.isSuccess) {
                safeLog("Stopped speaker [$speakerName] via official IoT pause capability")
                return@runCatching "Воспроизведение на «$speakerName» остановлено"
            }
            safeLog("Official pause failed for [$speakerName]: ${officialPause.exceptionOrNull()?.message}")

            // 2. Quasar text_action ("пауза") using UniHome's own Yandex WebView session cookies
            if (!webCookies.isNullOrBlank()) {
                val quasarRes = sendQuasarTextCommand(deviceId, "пауза", webCookies)
                if (quasarRes.isSuccess) {
                    safeLog("Stopped speaker [$speakerName] via Quasar text_action")
                    return@runCatching "Команда «пауза» отправлена на «$speakerName»"
                }
                safeLog("Quasar text_action failed: ${quasarRes.exceptionOrNull()?.message}")
            }

            // 3. Fallback: trigger a matching Yandex scenario if user has one (e.g. "Стоп детская" / "Пауза Мини")
            val matchScenario = existingScenarios.firstOrNull { sc ->
                sc.source == Ecosystem.YANDEX &&
                    (sc.name.contains("стоп", true) || sc.name.contains("пауз", true) || sc.name.contains("выключ", true)) &&
                    (sc.name.contains("мини", true) || sc.name.contains("детск", true) || sc.name.contains("колонк", true))
            }
            if (matchScenario != null) {
                val scRes = runScenario(rawToken, matchScenario.id)
                if (scRes.isSuccess) {
                    return@runCatching "Запущен сценарий «${matchScenario.name}»"
                }
            }

            throw IllegalStateException(
                "Яндекс не разрешил прямую паузу по OAuth — войдите заново через «Яндекс ID» во вкладке «Связи» (чтобы обновилась сессия Quasar) или создайте сценарий «Стоп детская»"
            )
        }
    }

    /**
     * Attempts to set (or cancel if minutes <= 0) a native sleep timer directly on the Yandex Station
     * via Quasar text_action ("выключи музыку через N минут" / "отмени таймер сна").
     */
    suspend fun sendSpeakerSleepTimerCommand(
        deviceId: String,
        minutes: Int,
        webCookies: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(!webCookies.isNullOrBlank()) { "Нет веб-сессии Quasar" }
            val phrase = if (minutes > 0) {
                "выключи музыку через $minutes минут"
            } else {
                "отмени таймер сна"
            }
            sendQuasarTextCommand(deviceId, phrase, webCookies).getOrThrow()
        }
    }

    suspend fun sendSpeakerTextCommand(
        deviceId: String,
        phrase: String,
        webCookies: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(!webCookies.isNullOrBlank()) { "Нет веб-сессии Quasar" }
            sendQuasarTextCommand(deviceId, phrase, webCookies).getOrThrow()
        }
    }

    private fun sendQuasarTextCommand(
        deviceId: String,
        textAction: String,
        cookieHeader: String
    ): Result<Unit> = runCatching {
        // 1. Fetch CSRF token from https://yandex.ru/iot using UniHome's own WebView cookies
        val csrfReq = Request.Builder()
            .url("https://yandex.ru/iot")
            .header("Cookie", cookieHeader)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .get()
            .build()
        val iotHtml = client.newCall(csrfReq).execute().use { it.body?.string().orEmpty() }
        val csrf = Regex(""""csrfToken2"\s*:\s*"([^"]+)"""").find(iotHtml)?.groupValues?.get(1)
            ?: throw IllegalStateException("CSRF-токен Яндекса не найден (нужен вход через WebView)")

        // 2. Find or create reusable UniHome helper scenario for this speaker
        val listReq = Request.Builder()
            .url("https://iot.quasar.yandex.ru/m/v3/user/scenarios")
            .header("Cookie", cookieHeader)
            .header("x-csrf-token", csrf)
            .get()
            .build()
        val listJson = client.newCall(listReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Quasar scenarios HTTP ${resp.code}")
            json.parseToJsonElement(body).jsonObject
        }

        val scenarioName = "UniHome ${deviceId.take(8)}"
        var scenarioId = listJson["scenarios"]?.jsonArray?.firstOrNull { el ->
            el.jsonObject["name"]?.jsonPrimitive?.contentOrNull == scenarioName
        }?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull

        val scenarioPayload = buildJsonObject {
            put("name", scenarioName)
            put("icon", "home")
            putJsonArray("triggers") {
                addJsonObject {
                    put("type", "scenario.trigger.voice")
                    put("value", "юнихом команда ${deviceId.take(6)}")
                }
            }
            putJsonArray("steps") {
                addJsonObject {
                    put("type", "scenarios.steps.actions.v2")
                    putJsonObject("parameters") {
                        putJsonArray("items") {
                            addJsonObject {
                                put("id", deviceId)
                                put("type", "step.action.item.device")
                                putJsonObject("value") {
                                    put("id", deviceId)
                                    put("item_type", "device")
                                    putJsonArray("capabilities") {
                                        addJsonObject {
                                            put("type", "devices.capabilities.quasar.server_action")
                                            putJsonObject("state") {
                                                put("instance", "text_action")
                                                put("value", textAction)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }.toString()

        if (scenarioId.isNullOrBlank()) {
            val createReq = Request.Builder()
                .url("https://iot.quasar.yandex.ru/m/v4/user/scenarios")
                .header("Cookie", cookieHeader)
                .header("x-csrf-token", csrf)
                .post(scenarioPayload.toRequestBody(mediaTypeJson))
                .build()
            client.newCall(createReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Quasar create HTTP ${resp.code}: ${txt.take(100)}")
                val obj = json.parseToJsonElement(txt).jsonObject
                scenarioId = obj["scenario_id"]?.jsonPrimitive?.contentOrNull
                    ?: throw IllegalStateException("Quasar: не вернул scenario_id ($txt)")
            }
        } else {
            val updateReq = Request.Builder()
                .url("https://iot.quasar.yandex.ru/m/v4/user/scenarios/$scenarioId")
                .header("Cookie", cookieHeader)
                .header("x-csrf-token", csrf)
                .put(scenarioPayload.toRequestBody(mediaTypeJson))
                .build()
            client.newCall(updateReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Quasar update HTTP ${resp.code}: ${txt.take(100)}")
            }
        }

        // 3. Execute the scenario immediately!
        val runReq = Request.Builder()
            .url("https://iot.quasar.yandex.ru/m/user/scenarios/$scenarioId/actions")
            .header("Cookie", cookieHeader)
            .header("x-csrf-token", csrf)
            .post("{}".toRequestBody(mediaTypeJson))
            .build()
        client.newCall(runReq).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Quasar run HTTP ${resp.code}: ${txt.take(100)}")
            val obj = json.parseToJsonElement(txt).jsonObject
            if (obj["status"]?.jsonPrimitive?.contentOrNull != "ok") {
                throw IllegalStateException("Quasar run: ${obj["message"]?.jsonPrimitive?.contentOrNull ?: txt.take(80)}")
            }
        }
        Unit
    }

    suspend fun fetchTemperatureHistoryToday(
        deviceId: String,
        startTimeSec: Long,
        endTimeSec: Long,
        webCookies: String?
    ): Result<List<com.antigravity.unihome.data.TemperaturePoint>> = withContext(Dispatchers.IO) {
        runCatching {
            require(!webCookies.isNullOrBlank()) { "Нет веб-сессии Яндекса" }
            val cleanId = deviceId.removePrefix("yandex_")
            val grids = listOf("1h", "30m")
            for (grid in grids) {
                val url = "https://iot.quasar.yandex.ru/m/v3/user/devices/$cleanId/properties/temperature/history/graph" +
                    "?from=$startTimeSec&to=$endTimeSec&grid=$grid&aggregation=avg"
                val req = Request.Builder()
                    .url(url)
                    .header("Cookie", webCookies)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .get()
                    .build()
                val pts = runCatching {
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        safeLog("YandexHistory ($cleanId, grid=$grid) -> HTTP ${resp.code} body=${body.take(260)}")
                        if (!resp.isSuccessful) return@use emptyList()
                        com.antigravity.unihome.data.TemperatureHistoryLogic.parseYandexHistoryGraph(body)
                    }
                }.getOrDefault(emptyList())
                if (pts.isNotEmpty()) return@runCatching pts
            }
            emptyList()
        }
    }

    suspend fun fetchPowerHistoryToday(
        deviceId: String,
        startTimeSec: Long,
        endTimeSec: Long,
        webCookies: String?
    ): Result<List<com.antigravity.unihome.data.PowerPoint>> = withContext(Dispatchers.IO) {
        runCatching {
            require(!webCookies.isNullOrBlank()) { "Нет веб-сессии Яндекса" }
            val cleanId = deviceId.removePrefix("yandex_")
            val grids = listOf("1h", "30m")
            for (grid in grids) {
                val url = "https://iot.quasar.yandex.ru/m/v3/user/devices/$cleanId/properties/power/history/graph" +
                    "?from=$startTimeSec&to=$endTimeSec&grid=$grid&aggregation=avg"
                val req = Request.Builder()
                    .url(url)
                    .header("Cookie", webCookies)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .get()
                    .build()
                val pts = runCatching {
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        safeLog("YandexPowerHistory ($cleanId, grid=$grid) -> HTTP ${resp.code} body=${body.take(260)}")
                        if (!resp.isSuccessful) return@use emptyList()
                        com.antigravity.unihome.data.PowerHistoryLogic.parseYandexPowerGraph(body)
                    }
                }.getOrDefault(emptyList())
                if (pts.isNotEmpty()) return@runCatching pts
            }
            emptyList()
        }
    }

    suspend fun runScenario(rawToken: String, scenarioId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = normalizeToken(rawToken)
            val cleanId = scenarioId.removePrefix("yandex_sc_")
            val req = Request.Builder()
                .url("$BASE_URL/scenarios/$cleanId/actions")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(mediaTypeJson))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Ошибка запуска сценария: HTTP ${resp.code}")
                }
            }
        }
    }

    private suspend fun sendCapability(
        rawToken: String,
        deviceId: String,
        type: String,
        instance: String,
        value: JsonElement,
        relative: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = normalizeToken(rawToken)
            val payload = YandexCapabilityParser.buildActionPayload(
                deviceId = deviceId,
                type = type,
                instance = instance,
                value = value,
                relative = relative
            )
            val req = Request.Builder()
                .url("$BASE_URL/devices/actions")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(mediaTypeJson))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Яндекс API HTTP ${resp.code}: ${body.take(120)}")
                }
                val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                if (root != null) {
                    if (root["status"]?.jsonPrimitive?.contentOrNull == "error") {
                        throw IllegalStateException(root["message"]?.jsonPrimitive?.contentOrNull ?: "Ошибка Яндекс API")
                    }
                    val capRes = root["devices"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("capabilities")?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("state")?.jsonObject?.get("action_result")?.jsonObject
                    val actStatus = capRes?.get("status")?.jsonPrimitive?.contentOrNull
                    if (actStatus == "ERROR") {
                        val errCode = capRes["error_code"]?.jsonPrimitive?.contentOrNull ?: "ERROR"
                        val errMsg = capRes["error_message"]?.jsonPrimitive?.contentOrNull ?: errCode
                        throw IllegalStateException("Яндекс ($errCode): $errMsg")
                    }
                }
            }
        }
    }

    private fun fetchSingleDeviceLive(token: String, deviceId: String): JsonObject? {
        return runCatching {
            val req = Request.Builder()
                .url("https://api.iot.yandex.net/v1.0/devices/$deviceId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    safeLog("YandexMeter GET /devices/$deviceId -> HTTP ${resp.code}")
                    return@use null
                }
                val txt = resp.body?.string().orEmpty()
                json.parseToJsonElement(txt).jsonObject
            }
        }.getOrNull()
    }

    private fun formatMeterValue(value: Double): String {
        return if (value % 1.0 == 0.0) {
            value.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", value)
        }
    }

    private fun safeLog(msg: String) {
        runCatching { Log.i("UniHomeSpeaker", msg) }
    }

    private fun normalizeToken(raw: String): String =
        com.antigravity.unihome.data.DeviceMerger.extractYandexToken(raw)

    private fun mapYandexCategory(type: String, name: String): DeviceCategory {
        val t = type.lowercase()
        val n = name.lowercase()
        return when {
            n.contains("breaker") || n.contains("автомат") || n.contains("рубильник") -> DeviceCategory.BREAKER
            t.contains("light") -> DeviceCategory.LIGHT
            t.contains("socket") -> DeviceCategory.SOCKET
            t.contains("switch") -> DeviceCategory.SWITCH
            t.contains("thermostat.ac") || n.contains("кондиционер") -> DeviceCategory.CLIMATE_AC
            t.contains("thermostat") || t.contains("kettle") || n.contains("водонагрев") || n.contains("бойлер") -> DeviceCategory.WATER_HEATER
            t.contains("vacuum_cleaner") || n.contains("пылесос") -> DeviceCategory.VACUUM
            t.contains("camera") || n.contains("камер") -> DeviceCategory.CAMERA
            t.contains("lock") || n.contains("замок") -> DeviceCategory.DOOR_LOCK
            t.contains("smart_speaker") || n.contains("станци") || n.contains("мини") -> DeviceCategory.SPEAKER
            t.contains("media_device.tv") || n.contains("телевиз") || n.contains("приставка") -> DeviceCategory.TV
            t.contains("hub") || n.contains("пульт") || n.contains("hub") || n.contains("шлюз") ->
                if (n.contains("пульт") || n.contains("ик")) DeviceCategory.IR_REMOTE else DeviceCategory.HUB
            t.contains("sensor") || n.contains("датчик") -> DeviceCategory.SENSOR
            else -> DeviceCategory.OTHER
        }
    }
}
