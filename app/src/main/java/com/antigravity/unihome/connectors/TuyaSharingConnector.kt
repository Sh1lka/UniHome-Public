package com.antigravity.unihome.connectors

import android.util.Log
import com.antigravity.unihome.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class TuyaSharingSession(
    val userCode: String,
    val endpoint: String,
    val terminalId: String,
    val uid: String,
    val accessToken: String,
    val refreshToken: String,
    val expireAtMs: Long,
    val username: String = ""
) {
    val isValid: Boolean
        get() = endpoint.isNotBlank() && accessToken.isNotBlank() && refreshToken.isNotBlank()
}

data class TuyaQrChallenge(
    val userCode: String,
    val qrToken: String,
    val qrContent: String
)

/**
 * Pure JVM implementation of the official Tuya Device Sharing SDK crypto
 * (`tuya/tuya-device-sharing-sdk` used by Home Assistant Core — zero developer portal needed).
 */
object TuyaSharingCrypto {
    const val LOGIN_BASE_URL = "https://apigw.iotbing.com"
    const val CLIENT_ID = "HA_3y9q4ak7g4ephrvke"
    const val SCHEMA = "haauthorize"
    const val QR_PREFIX = "tuyaSmart--qrLogin?token="

    private const val NONCE_CHARS = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"
    private val secureRandom = SecureRandom()

    fun randomNonce(length: Int = 12): String =
        (1..length).map { NONCE_CHARS[secureRandom.nextInt(NONCE_CHARS.length)] }.joinToString("")

    fun hashKey(rid: String, refreshToken: String): String =
        md5Hex(rid + refreshToken)

    fun deriveSecret(rid: String, sid: String, hashKey: String): String {
        var message = hashKey
        if (sid.isNotEmpty()) {
            val mod = 16
            val len = minOf(sid.length, mod)
            val sb = StringBuilder()
            for (i in 0 until len) {
                val idx = sid[i].code % mod
                sb.append(sid[idx])
            }
            message = "${message}_$sb"
        }
        return hmacSha256Hex(key = rid, message = message).take(16)
    }

    fun aesGcmEncrypt(rawJson: String, secret: String, nonceOverride: String? = null): String {
        val nonceStr = nonceOverride ?: randomNonce(12)
        val nonceBytes = nonceStr.toByteArray(Charsets.UTF_8)
        val keyBytes = secret.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonceBytes))
        val ciphertext = cipher.doFinal(rawJson.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(nonceBytes) + encoder.encodeToString(ciphertext)
    }

    fun aesGcmDecrypt(cipherDataB64: String, secret: String): String {
        val raw = Base64.getDecoder().decode(cipherDataB64)
        require(raw.size > 12) { "Tuya encdata слишком короткий" }
        val nonce = raw.copyOfRange(0, 12)
        val cipherText = raw.copyOfRange(12, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "AES"),
            GCMParameterSpec(128, nonce)
        )
        val plain = cipher.doFinal(cipherText)
        return String(plain, Charsets.UTF_8)
    }

    fun restfulSign(
        hashKey: String,
        queryEncdata: String,
        bodyEncdata: String,
        headers: Map<String, String>
    ): String {
        val order = listOf("X-appKey", "X-requestId", "X-sid", "X-time", "X-token")
        val headerPart = order
            .mapNotNull { k -> headers[k]?.takeIf { it.isNotEmpty() }?.let { "$k=$it" } }
            .joinToString("||")
        val signStr = buildString {
            append(headerPart)
            if (queryEncdata.isNotEmpty()) append(queryEncdata)
            if (bodyEncdata.isNotEmpty()) append(bodyEncdata)
        }
        return hmacSha256Hex(key = hashKey, message = signStr)
    }

    fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun hmacSha256Hex(key: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

class TuyaSharingConnector {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    companion object {
        private const val TAG = "UniHomeTuya"
    }

    suspend fun requestQrCode(userCode: String): Result<TuyaQrChallenge> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanCode = userCode.trim()
            require(cleanCode.isNotBlank()) { "Введите Код пользователя (User Code) из приложения Tuya Smart" }
            val url = "${TuyaSharingCrypto.LOGIN_BASE_URL}/v1.0/m/life/home-assistant/qrcode/tokens" +
                "?clientid=${TuyaSharingCrypto.CLIENT_ID}&usercode=$cleanCode&schema=${TuyaSharingCrypto.SCHEMA}"
            val req = Request.Builder()
                .url(url)
                .post("".toRequestBody(mediaTypeJson))
                .build()

            client.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Tuya QR HTTP ${resp.code}: ${txt.take(120)}")
                }
                val root = json.parseToJsonElement(txt).jsonObject
                if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
                    val code = root["code"]?.jsonPrimitive?.contentOrNull
                    val msg = root["msg"]?.jsonPrimitive?.contentOrNull ?: "Неверный код пользователя"
                    throw IllegalStateException("Tuya QR ($code): $msg")
                }
                val qrToken = root["result"]?.jsonObject?.get("qrcode")?.jsonPrimitive?.contentOrNull
                    ?: throw IllegalStateException("Tuya не вернул qrcode")
                safeLog("Obtained Tuya QR token for userCode=${cleanCode.take(3)}***")
                TuyaQrChallenge(
                    userCode = cleanCode,
                    qrToken = qrToken,
                    qrContent = TuyaSharingCrypto.QR_PREFIX + qrToken
                )
            }
        }
    }

    /**
     * Polls whether the user has scanned & confirmed the QR code in Tuya Smart.
     * Returns Result.success(null) while still waiting; Result.success(session) once confirmed.
     */
    suspend fun pollLoginResult(userCode: String, qrToken: String): Result<TuyaSharingSession?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${TuyaSharingCrypto.LOGIN_BASE_URL}/v1.0/m/life/home-assistant/qrcode/tokens/$qrToken" +
                    "?clientid=${TuyaSharingCrypto.CLIENT_ID}&usercode=${userCode.trim()}"
                val req = Request.Builder().url(url).get().build()

                client.newCall(req).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Tuya poll HTTP ${resp.code}")
                    }
                    val root = json.parseToJsonElement(txt).jsonObject
                    if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
                        return@runCatching null
                    }
                    val res = root["result"]?.jsonObject ?: return@runCatching null
                    val serverT = root["t"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                    val expireSec = res["expire_time"]?.jsonPrimitive?.longOrNull ?: 7200L
                    val session = TuyaSharingSession(
                        userCode = userCode.trim(),
                        endpoint = res["endpoint"]?.jsonPrimitive?.contentOrNull.orEmpty().trimEnd('/'),
                        terminalId = res["terminal_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        uid = res["uid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        accessToken = res["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        refreshToken = res["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        expireAtMs = serverT + expireSec * 1000L,
                        username = res["username"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    require(session.isValid) { "Tuya вернул неполную сессию" }
                    safeLog("Tuya QR login confirmed! endpoint=${session.endpoint} user=${session.username}")
                    session
                }
            }
        }

    suspend fun fetchDevices(
        session: TuyaSharingSession,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            require(session.isValid) { "Сессия Tuya Smart не активна" }
            var active = ensureFreshSession(session, onTokenRefreshed)

            val homesResp = customerRequest(active, "GET", "/v1.0/m/life/users/homes", null, null)
            val homesArray = homesResp["result"]?.jsonArray ?: JsonArray(emptyList())

            val devices = mutableListOf<UnifiedDevice>()
            for (hEl in homesArray) {
                val hObj = hEl.jsonObject
                val ownerId = hObj["ownerId"]?.jsonPrimitive?.contentOrNull ?: continue
                val homeName = hObj["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Мой дом" } ?: "Мой дом"

                val devResp = customerRequest(
                    session = active,
                    method = "GET",
                    path = "/v1.0/m/life/ha/home/devices",
                    params = buildJsonObject { put("homeId", ownerId) },
                    body = null
                )
                val devArr = devResp["result"]?.jsonArray ?: continue
                for (dEl in devArr) {
                    parseSharingDevice(dEl.jsonObject, homeName)?.let { devices.add(it) }
                }
            }
            safeLog("Tuya Sharing loaded ${devices.size} device(s) across ${homesArray.size} home(s)")
            devices
        }
    }

    suspend fun fetchTemperatureHistoryToday(
        session: TuyaSharingSession,
        deviceId: String,
        startTimeMs: Long,
        endTimeMs: Long,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): Result<List<com.antigravity.unihome.data.TemperaturePoint>> = withContext(Dispatchers.IO) {
        runCatching {
            require(session.isValid) { "Сессия Tuya Smart не активна" }
            val active = ensureFreshSession(session, onTokenRefreshed)
            val candidates = listOf(
                "/v1.1/m/thing/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "va_temperature,temp_current")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v2.0/cloud/thing/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "va_temperature,temp_current")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v1.0/m/life/devices/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "va_temperature,temp_current")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v1.0/m/thing/$deviceId/logs" to buildJsonObject {
                    put("type", "7")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                }
            )
            var lastErr: String? = null
            for ((path, params) in candidates) {
                val res = runCatching {
                    val resp = customerRequest(active, "GET", path, params, null)
                    val raw = resp.toString()
                    val pts = com.antigravity.unihome.data.TemperatureHistoryLogic.parseTuyaReportLogs(raw, scaleTenths = true)
                    safeLog("TuyaHistory $path ($deviceId) -> pts=${pts.size} sample=${raw.take(260)}")
                    pts
                }
                if (res.isSuccess) {
                    val pts = res.getOrThrow()
                    if (pts.isNotEmpty()) return@runCatching pts
                } else {
                    lastErr = res.exceptionOrNull()?.message
                    safeLog("TuyaHistory $path ($deviceId) failed: $lastErr")
                }
            }
            emptyList()
        }
    }

    suspend fun fetchPowerHistoryToday(
        session: TuyaSharingSession,
        deviceId: String,
        startTimeMs: Long,
        endTimeMs: Long,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): Result<Pair<List<com.antigravity.unihome.data.PowerPoint>, Double?>> = withContext(Dispatchers.IO) {
        runCatching {
            require(session.isValid) { "Сессия Tuya Smart не активна" }
            val active = ensureFreshSession(session, onTokenRefreshed)
            val candidates = listOf(
                "/v1.1/m/thing/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "cur_power,add_ele,power,active_power")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v2.0/cloud/thing/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "cur_power,add_ele,power,active_power")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v1.0/m/life/devices/$deviceId/report-logs" to buildJsonObject {
                    put("codes", "cur_power,add_ele,power,active_power")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                },
                "/v1.0/m/thing/$deviceId/logs" to buildJsonObject {
                    put("type", "7")
                    put("start_time", startTimeMs.toString())
                    put("end_time", endTimeMs.toString())
                    put("size", "100")
                }
            )
            for ((path, params) in candidates) {
                val res = runCatching {
                    val resp = customerRequest(active, "GET", path, params, null)
                    val raw = resp.toString()
                    val parsed = com.antigravity.unihome.data.PowerHistoryLogic.parseTuyaPowerReportLogs(raw)
                    safeLog("TuyaPowerHistory $path ($deviceId) -> pts=${parsed.first.size} kwh=${parsed.second} sample=${raw.take(260)}")
                    parsed
                }
                if (res.isSuccess) {
                    val parsed = res.getOrThrow()
                    if (parsed.first.isNotEmpty() || parsed.second != null) return@runCatching parsed
                } else {
                    safeLog("TuyaPowerHistory $path ($deviceId) failed: ${res.exceptionOrNull()?.message}")
                }
            }
            emptyList<com.antigravity.unihome.data.PowerPoint>() to null
        }
    }

    suspend fun sendSwitchCommand(
        session: TuyaSharingSession,
        deviceId: String,
        switchCode: String,
        turnOn: Boolean,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(session.isValid) { "Сессия Tuya Smart не активна" }
            val active = ensureFreshSession(session, onTokenRefreshed)
            val body = buildJsonObject {
                putJsonArray("commands") {
                    addJsonObject {
                        put("code", switchCode.ifBlank { "switch_1" })
                        put("value", turnOn)
                    }
                }
            }
            customerRequest(
                session = active,
                method = "POST",
                path = "/v1.1/m/thing/$deviceId/commands",
                params = null,
                body = body
            )
            Unit
        }
    }

    suspend fun sendMultiSwitchCommand(
        session: TuyaSharingSession,
        deviceId: String,
        commands: List<Pair<String, Boolean>>,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(session.isValid) { "Сессия Tuya Smart не активна" }
            require(commands.isNotEmpty()) { "Список команд пуст" }
            val active = ensureFreshSession(session, onTokenRefreshed)
            val body = buildJsonObject {
                putJsonArray("commands") {
                    commands.forEach { (code, value) ->
                        addJsonObject {
                            put("code", code)
                            put("value", value)
                        }
                    }
                }
            }
            customerRequest(
                session = active,
                method = "POST",
                path = "/v1.1/m/thing/$deviceId/commands",
                params = null,
                body = body
            )
            Unit
        }
    }

    private fun ensureFreshSession(
        session: TuyaSharingSession,
        onTokenRefreshed: (TuyaSharingSession) -> Unit
    ): TuyaSharingSession {
        val now = System.currentTimeMillis()
        if (session.expireAtMs - 60_000L > now) {
            return session
        }
        safeLog("Refreshing expired Tuya Sharing accessToken...")
        val resp = customerRequest(
            session = session,
            method = "GET",
            path = "/v1.0/m/token/${session.refreshToken}",
            params = null,
            body = null
        )
        val res = resp["result"]?.jsonObject ?: return session
        val serverT = resp["t"]?.jsonPrimitive?.longOrNull ?: now
        val expireSec = res["expireTime"]?.jsonPrimitive?.longOrNull
            ?: res["expire_time"]?.jsonPrimitive?.longOrNull ?: 7200L
        val refreshed = session.copy(
            uid = res["uid"]?.jsonPrimitive?.contentOrNull ?: session.uid,
            accessToken = res["accessToken"]?.jsonPrimitive?.contentOrNull
                ?: res["access_token"]?.jsonPrimitive?.contentOrNull ?: session.accessToken,
            refreshToken = res["refreshToken"]?.jsonPrimitive?.contentOrNull
                ?: res["refresh_token"]?.jsonPrimitive?.contentOrNull ?: session.refreshToken,
            expireAtMs = serverT + expireSec * 1000L
        )
        onTokenRefreshed(refreshed)
        return refreshed
    }

    private fun customerRequest(
        session: TuyaSharingSession,
        method: String,
        path: String,
        params: JsonObject?,
        body: JsonObject?
    ): JsonObject {
        val rid = UUID.randomUUID().toString()
        val sid = ""
        val hashKey = TuyaSharingCrypto.hashKey(rid, session.refreshToken)
        val secret = TuyaSharingCrypto.deriveSecret(rid, sid, hashKey)

        var queryEncdata = ""
        val urlBuilder = (session.endpoint.trimEnd('/') + path).toHttpUrl().newBuilder()
        if (params != null && params.isNotEmpty()) {
            queryEncdata = TuyaSharingCrypto.aesGcmEncrypt(params.toString(), secret)
            urlBuilder.addQueryParameter("encdata", queryEncdata)
        }

        var bodyEncdata = ""
        var wrappedBodyJson = ""
        if (body != null && body.isNotEmpty()) {
            bodyEncdata = TuyaSharingCrypto.aesGcmEncrypt(body.toString(), secret)
            wrappedBodyJson = buildJsonObject { put("encdata", bodyEncdata) }.toString()
        }

        val t = System.currentTimeMillis().toString()
        val headerMap = linkedMapOf(
            "X-appKey" to TuyaSharingCrypto.CLIENT_ID,
            "X-requestId" to rid,
            "X-sid" to sid,
            "X-time" to t
        )
        if (session.accessToken.isNotBlank()) {
            headerMap["X-token"] = session.accessToken
        }
        val sign = TuyaSharingCrypto.restfulSign(hashKey, queryEncdata, bodyEncdata, headerMap)

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("X-sign", sign)
        headerMap.forEach { (k, v) -> reqBuilder.header(k, v) }

        when (method.uppercase()) {
            "POST" -> reqBuilder.post(wrappedBodyJson.toRequestBody(mediaTypeJson))
            "PUT" -> reqBuilder.put(wrappedBodyJson.toRequestBody(mediaTypeJson))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.get()
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Tuya Sharing HTTP ${resp.code}: ${txt.take(120)}")
            }
            val root = json.parseToJsonElement(txt).jsonObject
            if (root["success"]?.jsonPrimitive?.booleanOrNull != true) {
                val code = root["code"]?.jsonPrimitive?.contentOrNull
                val msg = root["msg"]?.jsonPrimitive?.contentOrNull ?: "Ошибка Tuya"
                throw IllegalStateException("Tuya ($code): $msg")
            }
            val encResult = root["result"]?.jsonPrimitive?.contentOrNull
            val decryptedElement: JsonElement = if (!encResult.isNullOrBlank()) {
                val plain = TuyaSharingCrypto.aesGcmDecrypt(encResult, secret)
                runCatching { json.parseToJsonElement(plain) }.getOrElse { JsonPrimitive(plain) }
            } else {
                root["result"] ?: JsonNull
            }
            return buildJsonObject {
                root.forEach { (k, v) -> if (k != "result") put(k, v) }
                put("result", decryptedElement)
            }
        }
    }

    private fun parseSharingDevice(obj: JsonObject, homeName: String): UnifiedDevice? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Tuya устройство"
        val categoryCode = obj["category"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val productName = obj["product_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isOnline = obj["online"]?.jsonPrimitive?.booleanOrNull ?: false

        var switchCode: String? = null
        var isOn: Boolean? = null
        val numberedSwitches = linkedMapOf<String, Boolean>()
        var temp: Double? = null
        var hum: Double? = null
        var powerW: Double? = null
        var voltageV: Double? = null
        var currentA: Double? = null
        var battery: Int? = null
        val debugCodes = mutableListOf<String>()

        obj["status"]?.jsonArray?.forEach { stEl ->
            val st = stEl.jsonObject
            val code = st["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val v = st["value"] ?: return@forEach
            debugCodes.add("$code=${v.jsonPrimitive.contentOrNull?.take(24)}")
            when {
                code.matches(Regex("^switch_\\d+$")) -> {
                    val bVal = v.jsonPrimitive.booleanOrNull
                    if (bVal != null) {
                        numberedSwitches[code] = bVal
                    }
                    if (switchCode == null) {
                        switchCode = code
                        isOn = bVal
                    }
                }
                code == "switch" || code == "switch_led" || code == "switch_power" -> {
                    if (switchCode == null) {
                        switchCode = code
                        isOn = v.jsonPrimitive.booleanOrNull
                    }
                }
                code == "va_temperature" -> {
                    val raw = v.jsonPrimitive.doubleOrNull
                    // Tuya TH06/wsdcg `va_temperature` has scale=1 (min:-200..max:600) and may wrap negative int16/int32 unsigned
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
                code == "power" || code == "active_power" || code == "total_power" || code == "power_a" -> {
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
                        TuyaCloudConnector.parseTuyaPhaseA(b64)?.let { p ->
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

        val category = when {
            categoryCode.equals("dlq", true) || name.contains("breaker", true) || name.contains("автомат", true) ->
                DeviceCategory.BREAKER
            categoryCode.equals("wnykq", true) || name.contains("smart ir", true) || name.contains("ик пульт", true) ->
                DeviceCategory.IR_REMOTE
            categoryCode.contains("ac", true) || categoryCode.equals("kt", true) || name.contains("кондиц", true) ->
                DeviceCategory.CLIMATE_AC
            categoryCode.contains("tv", true) || categoryCode.contains("stb", true) || name.contains("телевиз", true) || name.contains("приставк", true) ->
                DeviceCategory.TV
            categoryCode.equals("cz", true) || categoryCode.equals("pc", true) || name.contains("розетк", true) || name.contains("обогрев", true) ->
                DeviceCategory.SOCKET
            categoryCode.equals("wsdcg", true) || categoryCode.equals("ckmkzq", true) || name.contains("датчик", true) || (temp != null && switchCode == null) ->
                DeviceCategory.SENSOR
            categoryCode.equals("sp", true) || name.contains("camera", true) || name.contains("камер", true) ->
                DeviceCategory.CAMERA
            categoryCode.equals("dj", true) || categoryCode.equals("dd", true) -> DeviceCategory.LIGHT
            categoryCode.equals("kg", true) -> DeviceCategory.SWITCH
            else -> DeviceCategory.OTHER
        }

        // Tuya smart plugs freeze the last non-zero cur_power/cur_current DPS when turned off or offline!
        val anySwitchActive = if (numberedSwitches.isNotEmpty()) numberedSwitches.values.any { it } else (isOn == true)
        if (!isOnline) {
            powerW = null
            voltageV = null
            currentA = null
        } else if (switchCode != null && !anySwitchActive) {
            if (powerW != null) powerW = 0.0
            if (currentA != null) currentA = 0.0
        }

        safeLog(
            "TuyaDev [$name] id=$id home=$homeName cat=$categoryCode prod=$productName " +
                "online=$isOnline sub=${obj["sub"]?.jsonPrimitive?.booleanOrNull} " +
                "upd=${obj["update_time"]?.jsonPrimitive?.longOrNull} dps=${debugCodes.joinToString(",")}"
        )
        if (category == DeviceCategory.BREAKER) {
            safeLog("Breaker [$name] cat=$categoryCode powerW=$powerW V=$voltageV A=$currentA dps=${debugCodes.joinToString(",")}")
        }

        val statusParts = mutableListOf<String>()
        if (!isOnline) {
            statusParts.add("Не в сети")
        } else {
            if (temp != null) statusParts.add("${"%.1f".format(Locale.US, temp)}°C")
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
            category == DeviceCategory.BREAKER -> "Коридор"
            name.contains("кухн", ignoreCase = true) -> "Кухня"
            name.contains("детск", ignoreCase = true) -> "Детская"
            name.contains("гостин", ignoreCase = true) -> "Гостиная"
            else -> "Главная спальня"
        }

        val dpNamesObj = obj["dpName"]?.takeIf { it is JsonObject }?.jsonObject
            ?: obj["dp_name"]?.takeIf { it is JsonObject }?.jsonObject
        val parsedChannels = if (numberedSwitches.size >= 2) {
            val preferredLabelOrder = listOf("ванн", "туалет", "коридор", "кухн")
            numberedSwitches.entries
                .sortedBy { it.key.removePrefix("switch_").toIntOrNull() ?: 99 }
                .map { (swCode, swVal) ->
                    val num = swCode.removePrefix("switch_")
                    val customLabel = dpNamesObj?.get(swCode)?.takeIf { it is JsonPrimitive }
                        ?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    SwitchChannel(
                        code = swCode,
                        label = customLabel ?: if (category == DeviceCategory.SOCKET) "Розетка $num" else "Клавиша $num",
                        isOn = swVal,
                        tuyaDeviceId = id
                    )
                }
                .sortedWith(
                    compareBy<SwitchChannel>(
                        { ch ->
                            val lower = ch.label.lowercase()
                            val idx = preferredLabelOrder.indexOfFirst { lower.contains(it) }
                            if (idx >= 0) idx else 100
                        },
                        { it.code.removePrefix("switch_").toIntOrNull() ?: 99 }
                    )
                )
        } else {
            emptyList()
        }
        if (parsedChannels.isNotEmpty()) {
            isOn = parsedChannels.any { it.isOn }
        }

        return UnifiedDevice(
            uid = "tuya_$id",
            name = name,
            home = HomeLocation.fromRawHomeName(homeName, Ecosystem.TUYA),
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
            lastUpdatedSec = obj["update_time"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L },
            powerWatts = powerW,
            voltageVolts = voltageV,
            currentAmps = currentA,
            statusText = statusParts.joinToString(" • "),
            canToggle = switchCode != null,
            channels = parsedChannels
        )
    }

    private fun safeLog(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
