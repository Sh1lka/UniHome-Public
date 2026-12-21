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
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JVM crypto helpers for Midea SmartHome (com.midea.ai.overseas, appId=1010).
 * Matches the current MSmartHome v5 MAS proxy protocol including regional account routing.
 */
object MideaSmartHomeCrypto {
    const val APP_ID = "1010"
    const val APP_KEY = "ac21b9f9cbfe4ca5a88562ef25e2b768"
    const val IOT_KEY = "meicloud"
    const val HMAC_KEY = "PROD_VnoClJI9aikS8dyy"
    const val DEFAULT_PROXY_URL = "https://mp-prod.appsmb.com/mas/v5/app/proxy"

    val basicAuthHeader: String by lazy {
        val raw = "$APP_KEY:$IOT_KEY".toByteArray(Charsets.US_ASCII)
        "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun deviceIdForAccount(account: String): String =
        sha256Hex("Hello, $account!").take(16)

    fun signPayload(payloadJson: String, random: String): String =
        hmacSha256Hex(IOT_KEY + payloadJson + random, HMAC_KEY)

    fun encryptPassword(loginId: String, password: String): String =
        sha256Hex(loginId + sha256Hex(password) + APP_KEY)

    fun encryptIamPassword(loginId: String, password: String): String {
        val md5Twice = md5Hex(md5Hex(password))
        return sha256Hex(loginId + md5Twice + APP_KEY)
    }

    fun encryptAccountForRouting(account: String): String {
        val keyDigest = sha256Hex(APP_KEY)
        val keyBytes = keyDigest.substring(0, 16).toByteArray(Charsets.US_ASCII)
        val ivBytes = keyDigest.substring(16, 32).toByteArray(Charsets.US_ASCII)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        return cipher.doFinal(account.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun buildProxyUrl(baseMasUrl: String, endpoint: String): String {
        val cleanBase = baseMasUrl.trim().substringBefore("?").trimEnd('/')
        val proxyPath = if (cleanBase.endsWith("/mas/v5/app/proxy")) {
            cleanBase
        } else {
            "$cleanBase/mas/v5/app/proxy"
        }
        val cleanEp = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        return "$proxyPath?alias=$cleanEp"
    }

    fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun hmacSha256Hex(data: String, key: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

data class MideaCachedSession(
    val accessToken: String,
    val uid: String,
    val proxyUrl: String
) {
    val isValid: Boolean
        get() = accessToken.isNotBlank() && proxyUrl.isNotBlank()
}

class MideaCloudConnector {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    @Volatile private var accessToken: String? = null
    @Volatile private var userId: String? = null
    @Volatile private var activeProxyUrl: String = MideaSmartHomeCrypto.DEFAULT_PROXY_URL
    @Volatile private var deviceId: String = ""

    companion object {
        private const val TAG = "UniHomeMidea"
    }

    fun clearInMemorySession() {
        accessToken = null
        userId = null
        activeProxyUrl = MideaSmartHomeCrypto.DEFAULT_PROXY_URL
    }

    suspend fun fetchDevices(
        email: String,
        password: String,
        cachedSession: MideaCachedSession? = null,
        onSessionUpdated: (MideaCachedSession) -> Unit = {}
    ): Result<List<UnifiedDevice>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanEmail = email.trim()
                require(cleanEmail.isNotBlank() && password.isNotBlank()) {
                    "Введите email и пароль Midea SmartHome"
                }
                deviceId = MideaSmartHomeCrypto.deviceIdForAccount(cleanEmail)

                // Restore persisted token if available so we NEVER re-login on every sync
                // (avoids triggering Midea "logged in on another device" push notifications!)
                if (accessToken.isNullOrBlank() && cachedSession != null && cachedSession.isValid) {
                    accessToken = cachedSession.accessToken
                    userId = cachedSession.uid.ifBlank { null }
                    activeProxyUrl = cachedSession.proxyUrl
                }

                if (!accessToken.isNullOrBlank()) {
                    val reused = runCatching { loadAppliancesNow() }
                    if (reused.isSuccess) {
                        val list = reused.getOrThrow()
                        safeLog("Reused cached Midea session without re-login (${list.size} device(s))")
                        return@runCatching list
                    }
                    safeLog("Cached Midea token rejected (${reused.exceptionOrNull()?.message}), re-authenticating once...")
                }

                // Fresh authentication (only when no valid cached token exists)
                accessToken = null
                userId = null
                activeProxyUrl = MideaSmartHomeCrypto.DEFAULT_PROXY_URL
                reRouteAccount(cleanEmail)
                login(cleanEmail, password)

                val newToken = accessToken.orEmpty()
                if (newToken.isNotBlank()) {
                    onSessionUpdated(
                        MideaCachedSession(
                            accessToken = newToken,
                            uid = userId.orEmpty(),
                            proxyUrl = activeProxyUrl
                        )
                    )
                }

                val devices = loadAppliancesNow()
                safeLog("Loaded ${devices.size} Midea SmartHome device(s) from $activeProxyUrl")
                devices
            }
        }

    private fun loadAppliancesNow(): List<UnifiedDevice> {
        val devices = fetchViaUserApplianceList().toMutableList()
        if (devices.isEmpty()) {
            devices.addAll(fetchViaHomeGroups())
        }
        return devices
    }

    private fun reRouteAccount(email: String) {
        // Newer SmartHome regional router (AES-encrypted account name)
        runCatching {
            val encrypted = MideaSmartHomeCrypto.encryptAccountForRouting(email)
            val resp = mideaPost(
                endpoint = "/v1/unitcenter/router/user/name",
                bodyObj = buildJsonObject {
                    putGeneralFields(includeUid = false)
                    put("clientType", 8)
                    put("clientSrc", 8)
                    put("userType", "0")
                    put("userName", encrypted)
                },
                withAuth = false
            )
            val masUrl = resp["data"]?.jsonObject?.get("masUrl")?.jsonPrimitive?.contentOrNull
            if (!masUrl.isNullOrBlank()) {
                activeProxyUrl = masUrl
                safeLog("Routed Midea account (unitcenter) -> $masUrl")
                return
            }
        }.onFailure { e ->
            safeLog("unitcenter router skipped: ${e.message}")
        }

        // Legacy multi-cloud regional router fallback
        runCatching {
            val resp = mideaPost(
                endpoint = "/v1/multicloud/platform/user/route",
                bodyObj = buildJsonObject {
                    putGeneralFields(includeUid = false)
                    put("userType", "0")
                    put("userName", email)
                },
                withAuth = false
            )
            val masUrl = resp["data"]?.jsonObject?.get("masUrl")?.jsonPrimitive?.contentOrNull
            if (!masUrl.isNullOrBlank()) {
                activeProxyUrl = masUrl
                safeLog("Routed Midea account (multicloud) -> $masUrl")
            }
        }.onFailure { e ->
            safeLog("multicloud router skipped: ${e.message}")
        }
    }

    private fun login(email: String, password: String) {
        val loginIdResp = mideaPost(
            endpoint = "/v1/user/login/id/get",
            bodyObj = buildJsonObject {
                putGeneralFields(includeUid = false)
                put("loginAccount", email)
            },
            withAuth = false
        )
        val loginIdCode = loginIdResp["code"]?.jsonPrimitive?.contentOrNull
        val loginId = loginIdResp["data"]?.jsonObject?.get("loginId")?.jsonPrimitive?.contentOrNull
        if (loginIdCode != "0" || loginId.isNullOrBlank()) {
            val msg = loginIdResp["msg"]?.jsonPrimitive?.contentOrNull ?: "код $loginIdCode"
            throw IllegalStateException("Midea loginId: $msg")
        }

        val stamp = timestampStr()
        val pwdHash = MideaSmartHomeCrypto.encryptPassword(loginId, password)
        val iamPwdHash = MideaSmartHomeCrypto.encryptIamPassword(loginId, password)

        val loginResp = mideaPost(
            endpoint = "/mj/user/login",
            bodyObj = buildJsonObject {
                putJsonObject("iotData") {
                    putGeneralFields(includeUid = false, stampOverride = stamp)
                    put("iampwd", iamPwdHash)
                    put("loginAccount", email)
                    put("password", pwdHash)
                }
                putJsonObject("data") {
                    put("appKey", MideaSmartHomeCrypto.APP_KEY)
                    put("deviceId", deviceId)
                    put("platform", "2")
                }
                put("stamp", stamp)
            },
            withAuth = false
        )

        val code = loginResp["code"]?.jsonPrimitive?.contentOrNull
        val data = loginResp["data"]?.jsonObject
        if (code != "0" || data == null) {
            val rawMsg = loginResp["msg"]?.jsonPrimitive?.contentOrNull ?: "ошибка авторизации"
            val humanMsg = when (code) {
                "1003", "1010", "3106" -> "Неверный email или пароль SmartHome ($code: $rawMsg)"
                "1017", "3176" -> "Слишком много попыток входа — подождите 5 мин ($code)"
                else -> "Midea вход ($code): $rawMsg"
            }
            throw IllegalStateException(humanMsg)
        }

        accessToken = data["mdata"]?.jsonObject?.get("accessToken")?.jsonPrimitive?.contentOrNull
            ?: data["accessToken"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Midea: accessToken не найден в ответе")
        userId = data["uid"]?.jsonPrimitive?.contentOrNull
        safeLog("Midea SmartHome login OK (uid=${userId?.take(4)}***, server=$activeProxyUrl)")
    }

    private fun fetchViaHomeGroups(): List<UnifiedDevice> {
        val devices = mutableListOf<UnifiedDevice>()
        val homeResp = runCatching {
            mideaPost("/v1/homegroup/list/get", buildJsonObject { putGeneralFields(includeUid = true) })
        }.getOrNull() ?: return emptyList()

        if (homeResp["code"]?.jsonPrimitive?.contentOrNull != "0") return emptyList()

        val homeIds = mutableListOf<Pair<String, String>>()
        homeResp["data"]?.jsonObject?.get("homeList")?.jsonArray?.forEach { hEl ->
            val obj = hEl.jsonObject
            val id = obj["homegroupId"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Мой дом" } ?: "Мой дом"
            homeIds.add(id to name)
        }

        for ((homeId, homeName) in homeIds) {
            val devResp = runCatching {
                mideaPost(
                    "/v1/appliance/home/list/get",
                    buildJsonObject {
                        putGeneralFields(includeUid = true)
                        put("homegroupId", homeId)
                    }
                )
            }.getOrNull() ?: continue

            if (devResp["code"]?.jsonPrimitive?.contentOrNull != "0") continue

            devResp["data"]?.jsonObject?.get("homeList")?.jsonArray?.forEach { hEl ->
                hEl.jsonObject["roomList"]?.jsonArray?.forEach { rEl ->
                    val rObj = rEl.jsonObject
                    val roomName = rObj["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Кухня" } ?: "Кухня"
                    rObj["applianceList"]?.jsonArray?.forEach { aEl ->
                        parseAppliance(aEl.jsonObject, homeName, roomName)?.let { devices.add(it) }
                    }
                }
            }
        }
        return devices
    }

    private fun fetchViaUserApplianceList(): List<UnifiedDevice> {
        val resp = mideaPost(
            "/v1/appliance/user/list/get",
            buildJsonObject { putGeneralFields(includeUid = true) }
        )
        if (resp["code"]?.jsonPrimitive?.contentOrNull != "0") {
            val msg = resp["msg"]?.jsonPrimitive?.contentOrNull ?: resp["code"]?.jsonPrimitive?.contentOrNull
            throw IllegalStateException("Midea список устройств: $msg")
        }
        val list = resp["data"]?.jsonObject?.get("list")?.jsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el.jsonObject
            val roomName = obj["roomName"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Кухня" } ?: "Кухня"
            parseAppliance(obj, "Мой дом", roomName)
        }
    }

    private fun parseAppliance(aObj: JsonObject, homeName: String, roomName: String): UnifiedDevice? {
        val id = aObj["applianceCode"]?.jsonPrimitive?.contentOrNull
            ?: aObj["id"]?.jsonPrimitive?.contentOrNull
            ?: return null
        val name = aObj["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Устройство Midea" }
            ?: "Водонагреватель Midea"
        val type = aObj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val onlineRaw = aObj["onlineStatus"]?.jsonPrimitive?.contentOrNull
        val online = onlineRaw == "1" || onlineRaw.equals("true", ignoreCase = true)

        val category = when {
            type.equals("0xE2", true) || type.equals("0xE3", true) || name.contains("водонагрев", true) ->
                DeviceCategory.WATER_HEATER
            type.equals("0xAC", true) || type.equals("0xFA", true) || type.equals("0xFD", true) || name.contains("кондиц", true) ->
                DeviceCategory.CLIMATE_AC
            else -> DeviceCategory.WATER_HEATER
        }

        return UnifiedDevice(
            uid = "midea_$id",
            name = name,
            home = HomeLocation.fromRawHomeName(homeName, Ecosystem.MIDEA),
            room = roomName,
            category = category,
            primarySource = Ecosystem.MIDEA,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.MIDEA,
                    externalId = id,
                    rawName = name,
                    model = type
                )
            ),
            isOnline = online,
            isOn = if (online) false else null,
            minTemp = if (category == DeviceCategory.WATER_HEATER) 30.0 else 16.0,
            maxTemp = if (category == DeviceCategory.WATER_HEATER) 75.0 else 30.0,
            statusText = if (online) "Онлайн (Midea SmartHome)" else "Офлайн (Midea)",
            canToggle = true,
            canSetTemp = true
        )
    }

    private fun JsonObjectBuilder.putGeneralFields(
        includeUid: Boolean,
        stampOverride: String? = null
    ) {
        put("src", MideaSmartHomeCrypto.APP_ID)
        put("format", "2")
        put("stamp", stampOverride ?: timestampStr())
        put("platformId", "1")
        put("deviceId", deviceId)
        put("reqId", randomHex32())
        if (includeUid && !userId.isNullOrBlank()) {
            put("uid", userId!!)
        }
        put("clientType", "1")
        put("appId", MideaSmartHomeCrypto.APP_ID)
        put("language", "en_US")
    }

    private fun mideaPost(
        endpoint: String,
        bodyObj: JsonObject,
        withAuth: Boolean = true
    ): JsonObject {
        val payload = buildJsonObject {
            bodyObj.forEach { (k, v) -> put(k, v) }
            if (!bodyObj.containsKey("reqId")) put("reqId", randomHex32())
            if (!bodyObj.containsKey("stamp")) put("stamp", timestampStr())
        }.toString()

        var lastResponse: JsonObject? = null
        // Retry once on transient Midea 9999 system error
        for (attempt in 0..1) {
            val random = (System.currentTimeMillis() / 1000L).toString()
            val sign = MideaSmartHomeCrypto.signPayload(payload, random)
            val fullUrl = MideaSmartHomeCrypto.buildProxyUrl(activeProxyUrl, endpoint)

            val builder = Request.Builder()
                .url(fullUrl)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("secretVersion", "1")
                .header("sign", sign)
                .header("random", random)
                .header("x-recipe-app", MideaSmartHomeCrypto.APP_ID)
                .header("authorization", MideaSmartHomeCrypto.basicAuthHeader)
                .post(payload.toRequestBody(mediaTypeJson))

            if (withAuth && !userId.isNullOrBlank()) {
                builder.header("uid", userId!!)
            }
            if (withAuth && !accessToken.isNullOrBlank()) {
                builder.header("accessToken", accessToken!!)
            }

            client.newCall(builder.build()).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Midea HTTP ${resp.code}: ${txt.take(120)}")
                }
                val parsed = json.parseToJsonElement(txt).jsonObject
                lastResponse = parsed
                val code = parsed["code"]?.jsonPrimitive?.contentOrNull
                safeLog("POST $endpoint -> code=$code msg=${parsed["msg"]?.jsonPrimitive?.contentOrNull}")
                if (code != "9999" || attempt == 1) {
                    return parsed
                }
                Thread.sleep(600L)
            }
        }
        return lastResponse ?: throw IllegalStateException("Пустой ответ от сервера Midea")
    }

    private fun randomHex32(): String =
        UUID.randomUUID().toString().replace("-", "")

    private fun timestampStr(): String =
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

    private fun safeLog(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
