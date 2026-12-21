package com.antigravity.unihome.connectors

import com.antigravity.unihome.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class TuyaCloudConnector {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenExpireAt: Long = 0L

    private fun hostForRegion(region: String): String = when (region.lowercase()) {
        "us" -> "https://openapi.tuyaus.com"
        "cn" -> "https://openapi.tuyacn.com"
        "in" -> "https://openapi.tuyain.com"
        else -> "https://openapi.tuyaeu.com"
    }

    suspend fun fetchDevices(
        accessId: String,
        accessSecret: String,
        uid: String,
        region: String
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            require(accessId.isNotBlank() && accessSecret.isNotBlank() && uid.isNotBlank()) {
                "Укажите Access ID, Access Secret и UID Tuya IoT Platform"
            }
            val token = ensureToken(accessId, accessSecret, region)
            val path = "/v1.0/users/$uid/devices"
            val root = signedRequest("GET", hostForRegion(region), path, "", accessId, accessSecret, token)
            if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
                throw IllegalStateException("Tuya API: ${root["msg"]?.jsonPrimitive?.contentOrNull ?: "Ошибка загрузки"}")
            }

            val list = mutableListOf<UnifiedDevice>()
            root["result"]?.jsonArray?.forEach { el ->
                val obj = el.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Tuya устройство"
                val categoryCode = obj["category"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val productName = obj["product_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isOnline = obj["online"]?.jsonPrimitive?.booleanOrNull ?: false

                var switchCode: String? = null
                var isOn: Boolean? = null
                var temp: Double? = null
                var hum: Double? = null
                var powerW: Double? = null
                var voltageV: Double? = null
                var currentA: Double? = null
                var battery: Int? = null

                obj["status"]?.jsonArray?.forEach { stEl ->
                    val st = stEl.jsonObject
                    val code = st["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val v = st["value"] ?: return@forEach
                    when {
                        code == "switch" || code == "switch_1" || code == "switch_led" || code == "switch_power" -> {
                            if (switchCode == null) {
                                switchCode = code
                                isOn = v.jsonPrimitive.booleanOrNull
                            }
                        }
                        code == "va_temperature" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) temp = com.antigravity.unihome.data.TemperatureHistoryLogic.decodeTuyaVaTemperature(raw)
                        }
                        code == "temp_current" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) {
                                temp = if (raw > 80 || raw < -40) {
                                    com.antigravity.unihome.data.TemperatureHistoryLogic.decodeTuyaVaTemperature(raw)
                                } else raw
                            }
                        }
                        code == "va_humidity" || code == "humidity_value" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) hum = if (raw > 100) raw / 10.0 else raw
                        }
                        code == "cur_power" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) powerW = raw / 10.0
                        }
                        code == "power" || code == "active_power" || code == "total_power" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null && powerW == null) powerW = raw
                        }
                        code == "cur_voltage" || code == "voltage_current" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) voltageV = if (raw > 400.0) raw / 10.0 else raw
                        }
                        code == "cur_current" -> {
                            val raw = v.jsonPrimitive.doubleOrNull
                            if (raw != null) currentA = raw / 1000.0
                        }
                        code == "phase_a" -> {
                            val b64 = v.jsonPrimitive.contentOrNull
                            if (!b64.isNullOrBlank()) {
                                parseTuyaPhaseA(b64)?.let { p ->
                                    if (voltageV == null) voltageV = p.voltageVolts
                                    if (currentA == null) currentA = p.currentAmps
                                    if (powerW == null) powerW = p.powerWatts
                                }
                            }
                        }
                        code == "battery_percentage" -> {
                            battery = v.jsonPrimitive.intOrNull
                        }
                    }
                }
                if (powerW == null && voltageV != null && currentA != null) {
                    powerW = voltageV!! * currentA!!
                }
                if (!isOnline) {
                    powerW = null
                    voltageV = null
                    currentA = null
                } else if (switchCode != null && isOn == false) {
                    if (powerW != null) powerW = 0.0
                    if (currentA != null) currentA = 0.0
                }

                val category = mapTuyaCategory(categoryCode, name)
                val statusParts = mutableListOf<String>()
                if (!isOnline) {
                    statusParts.add("Не в сети")
                } else {
                    if (temp != null) statusParts.add("${"%.1f".format(temp)}°C")
                    if (hum != null) statusParts.add("${hum.toInt()}%")
                    if (powerW != null) {
                        if (category == DeviceCategory.BREAKER || powerW!! >= 1000.0) {
                            statusParts.add(String.format(Locale.US, "%.2f кВт", powerW!! / 1000.0))
                        } else if (powerW!! > 0) {
                            statusParts.add("${powerW!!.toInt()} Вт")
                        }
                    }
                    if (voltageV != null && category == DeviceCategory.BREAKER) {
                        statusParts.add("${voltageV!!.toInt()} В")
                    }
                    if (battery != null) statusParts.add("🔋$battery%")
                    if (statusParts.isEmpty()) {
                        statusParts.add(
                            when (isOn) {
                                true -> "Включено"
                                false -> "Выключено"
                                null -> "Онлайн"
                            }
                        )
                    }
                }

                val room = when {
                    name.contains("breaker", ignoreCase = true) -> "Коридор"
                    else -> "Главная спальня"
                }

                list.add(
                    UnifiedDevice(
                        uid = "tuya_$id",
                        name = name,
                        home = HomeLocation.DEFAULT,
                        room = room,
                        category = category,
                        primarySource = Ecosystem.TUYA,
                        linkedSources = listOf(
                            DeviceSourceBinding(
                                ecosystem = Ecosystem.TUYA,
                                externalId = id,
                                rawName = name,
                                model = productName.ifBlank { categoryCode },
                                extraParams = buildMap {
                                    switchCode?.let { put("switch_code", it) }
                                }
                            )
                        ),
                        isOnline = isOnline,
                        isOn = isOn,
                        temperature = temp,
                        humidity = hum,
                        battery = battery,
                        powerWatts = powerW,
                        voltageVolts = voltageV,
                        currentAmps = currentA,
                        statusText = statusParts.joinToString(" • "),
                        canToggle = switchCode != null
                    )
                )
            }
            list
        }
    }

    suspend fun sendSwitchCommand(
        accessId: String,
        accessSecret: String,
        region: String,
        deviceId: String,
        switchCode: String,
        turnOn: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = ensureToken(accessId, accessSecret, region)
            val body = buildJsonObject {
                putJsonArray("commands") {
                    addJsonObject {
                        put("code", switchCode.ifBlank { "switch_1" })
                        put("value", turnOn)
                    }
                }
            }.toString()
            val root = signedRequest(
                method = "POST",
                host = hostForRegion(region),
                pathWithQuery = "/v1.0/devices/$deviceId/commands",
                body = body,
                accessId = accessId,
                accessSecret = accessSecret,
                accessToken = token
            )
            if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
                throw IllegalStateException("Tuya команда: ${root["msg"]?.jsonPrimitive?.contentOrNull ?: "Ошибка"}")
            }
        }
    }

    private fun ensureToken(accessId: String, accessSecret: String, region: String): String {
        val now = System.currentTimeMillis()
        val existing = cachedToken
        if (!existing.isNullOrBlank() && now < tokenExpireAt - 60_000) {
            return existing
        }
        val root = signedRequest(
            method = "GET",
            host = hostForRegion(region),
            pathWithQuery = "/v1.0/token?grant_type=1",
            body = "",
            accessId = accessId,
            accessSecret = accessSecret,
            accessToken = ""
        )
        if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
            throw IllegalStateException("Tuya токен: ${root["msg"]?.jsonPrimitive?.contentOrNull ?: "Неверные ключи"}")
        }
        val res = root["result"]!!.jsonObject
        val token = res["access_token"]!!.jsonPrimitive.content
        val expireSec = res["expire_time"]?.jsonPrimitive?.longOrNull ?: 3600L
        cachedToken = token
        tokenExpireAt = now + expireSec * 1000L
        return token
    }

    private fun signedRequest(
        method: String,
        host: String,
        pathWithQuery: String,
        body: String,
        accessId: String,
        accessSecret: String,
        accessToken: String
    ): JsonObject {
        val t = System.currentTimeMillis().toString()
        val contentHash = sha256Hex(body)
        val stringToSign = "$method\n$contentHash\n\n$pathWithQuery"
        val signStr = accessId + accessToken + t + stringToSign
        val sign = hmacSha256Upper(signStr, accessSecret)

        val builder = Request.Builder()
            .url(host + pathWithQuery)
            .header("client_id", accessId)
            .header("sign", sign)
            .header("t", t)
            .header("sign_method", "HMAC-SHA256")
        if (accessToken.isNotBlank()) {
            builder.header("access_token", accessToken)
        }
        if (method == "POST") {
            builder.post(body.toRequestBody(mediaTypeJson))
        } else {
            builder.get()
        }

        client.newCall(builder.build()).execute().use { resp ->
            val respBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Tuya HTTP ${resp.code}: ${respBody.take(140)}")
            }
            return json.parseToJsonElement(respBody).jsonObject
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun hmacSha256Upper(data: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }
    }

    private fun mapTuyaCategory(code: String, name: String): DeviceCategory {
        val c = code.lowercase()
        val n = name.lowercase()
        return when {
            c == "dlq" || n.contains("breaker") || n.contains("автомат") -> DeviceCategory.BREAKER
            c == "cz" || c == "pc" || n.contains("розетк") || n.contains("обогрев") -> DeviceCategory.SOCKET
            c == "wsdcg" || c == "ckmkzq" || n.contains("датчик") -> DeviceCategory.SENSOR
            c == "sp" || n.contains("camera") || n.contains("камер") -> DeviceCategory.CAMERA
            c == "dj" || c == "dd" -> DeviceCategory.LIGHT
            c == "kg" -> DeviceCategory.SWITCH
            else -> DeviceCategory.OTHER
        }
    }

    data class TuyaPhaseMetrics(
        val voltageVolts: Double,
        val currentAmps: Double,
        val powerWatts: Double
    )

    companion object {
        /**
         * Decodes Tuya DIN-rail smart circuit breaker (dlq) Base64 `phase_a` telemetry:
         * bytes [0..1] = Voltage * 0.1 V (uint16 BE)
         * bytes [2..4] = Current * 0.001 A (uint24 BE)
         * bytes [5..7] = Active Power in Watts (uint24 BE)
         */
        fun parseTuyaPhaseA(base64Payload: String): TuyaPhaseMetrics? = runCatching {
            val b = Base64.getDecoder().decode(base64Payload.trim())
            if (b.size < 8) return null
            val vRaw = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
            val aRaw = ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 8) or (b[4].toInt() and 0xFF)
            val wRaw = ((b[5].toInt() and 0xFF) shl 16) or ((b[6].toInt() and 0xFF) shl 8) or (b[7].toInt() and 0xFF)
            TuyaPhaseMetrics(
                voltageVolts = vRaw / 10.0,
                currentAmps = aRaw / 1000.0,
                powerWatts = wRaw.toDouble()
            )
        }.getOrNull()
    }
}
