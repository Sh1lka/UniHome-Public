package com.antigravity.unihome.connectors

import android.util.Base64
import android.util.Log
import com.antigravity.unihome.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class XiaomiAuthSession(
    val userId: String,
    val serviceToken: String,
    val ssecurity: String,
    val passToken: String = ""
)

sealed class XiaomiLoginOutcome {
    data class Success(val session: XiaomiAuthSession) : XiaomiLoginOutcome()
    data class NeedsVerification(val notificationUrl: String, val message: String) : XiaomiLoginOutcome()
    data class Failure(val message: String) : XiaomiLoginOutcome()
}

data class XiaomiMultiRegionResult(
    val devices: List<UnifiedDevice>,
    val countByRegion: Map<String, Int>,
    val errorsByRegion: Map<String, String>
)

data class XiaomiCameraSpecIds(
    val hlsSiid: Int? = 9,
    val hlsStartAiid: Int? = 1,
    val hlsStopAiid: Int? = 2,
    val rtspSiid: Int? = 10,
    val rtspStartAiid: Int? = 1,
    val rtspStopAiid: Int? = 2,
    val controlSiid: Int = 2,
    val onPiid: Int = 1,
    val nightShotPiid: Int = 3,
    val motionTrackingPiid: Int = 8,
    val calibrateAiid: Int? = 1
)

data class XiaomiCameraStreamResult(
    val streamUrl: String,
    val protocol: String,
    val stopSiid: Int,
    val stopAiid: Int
)

data class XiaomiCameraState(
    val isOn: Boolean = true,
    val nightShot: Int = 0,
    val motionTracking: Boolean = false
)

class XiaomiCloudConnector {
    private val cookieStore = mutableMapOf<String, MutableList<Cookie>>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val list = cookieStore.getOrPut(url.host) { mutableListOf() }
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                cookieStore[url.host]?.toList() ?: emptyList()
        })
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val cameraSpecCache = mutableMapOf<String, XiaomiCameraSpecIds>()
    @Volatile private var miotInstancesMap: Map<String, String>? = null

    companion object {
        const val USER_AGENT =
            "Android-7.1.1-1.0.0-ONEPLUS A3010-136-unihome APP/xiaomi.smarthome APPV/62830"
        const val WEB_LOGIN_URL =
            "https://account.xiaomi.com/fe/service/login/password?_locale=ru_RU"

        val ALL_REGIONS = listOf("ru", "cn", "de", "sg", "us", "i2")
        val DEFAULT_VEVS_REGIONS = listOf("ru", "cn", "de")

        fun regionLabel(code: String): String = when (code.lowercase()) {
            "ru" -> "RU (Россия)"
            "cn" -> "CN (Китай)"
            "de" -> "DE (Европа)"
            "sg" -> "SG (Сингапур)"
            "us" -> "US (США)"
            "i2" -> "I2 (Индия)"
            else -> code.uppercase()
        }

        fun buildXiaomiNonceBytes(epochMillis: Long = System.currentTimeMillis()): ByteArray {
            val randomPart = ByteArray(8).also { SecureRandom().nextBytes(it) }
            val minutes = (epochMillis / 60_000L).toInt()
            val timePart = ByteBuffer.allocate(4).putInt(minutes).array()
            return randomPart + timePart
        }

        fun rc4Drop1024(key: ByteArray, data: ByteArray): ByteArray {
            val s = IntArray(256) { it }
            var j = 0
            for (i in 0 until 256) {
                j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            }
            var i = 0
            j = 0
            repeat(1024) {
                i = (i + 1) and 0xFF
                j = (j + s[i]) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            }
            val out = ByteArrayOutputStream(data.size)
            for (b in data) {
                i = (i + 1) and 0xFF
                j = (j + s[i]) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
                val k = s[(s[i] + s[j]) and 0xFF]
                out.write((b.toInt() xor k) and 0xFF)
            }
            return out.toByteArray()
        }
    }

    /**
     * Direct credential login; returns NeedsVerification(notificationUrl) if Xiaomi requests 2FA/captcha
     * so UI can smoothly open the official Xiaomi verification page.
     */
    suspend fun loginWithPassword(
        username: String,
        password: String,
        deviceId: String
    ): XiaomiLoginOutcome = withContext(Dispatchers.IO) {
        try {
            if (username.isBlank() || password.isBlank()) {
                return@withContext XiaomiLoginOutcome.Failure("Введите логин и пароль Xiaomi Account")
            }
            cookieStore.clear()

            val step1Req = Request.Builder()
                .url("https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "sdkVersion=3.8.6; deviceId=$deviceId")
                .get()
                .build()
            val step1Text = client.newCall(step1Req).execute().use { it.body?.string().orEmpty() }
            val step1Json = parseMiJson(step1Text)
            val sign = step1Json["_sign"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val pwdMd5 = md5Upper(password)
            val form = FormBody.Builder()
                .add("sid", "xiaomiio")
                .add("hash", pwdMd5)
                .add("callback", "https://sts.api.io.mi.com/sts")
                .add("qs", "%3Fsid%3Dxiaomiio%26_json%3Dtrue")
                .add("user", username)
                .add("_sign", sign)
                .add("_json", "true")
                .build()

            val step2Req = Request.Builder()
                .url("https://account.xiaomi.com/pass/serviceLoginAuth2")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "sdkVersion=3.8.6; deviceId=$deviceId")
                .post(form)
                .build()
            val step2Text = client.newCall(step2Req).execute().use { it.body?.string().orEmpty() }
            val step2Json = parseMiJson(step2Text)

            val notificationUrl = step2Json["notificationUrl"]?.jsonPrimitive?.contentOrNull
            if (!notificationUrl.isNullOrBlank()) {
                return@withContext XiaomiLoginOutcome.NeedsVerification(
                    notificationUrl = notificationUrl,
                    message = "Xiaomi запросил 2FA-подтверждение (SMS / Email)"
                )
            }
            val captchaUrl = step2Json["captchaUrl"]?.jsonPrimitive?.contentOrNull
            if (!captchaUrl.isNullOrBlank()) {
                return@withContext XiaomiLoginOutcome.NeedsVerification(
                    notificationUrl = WEB_LOGIN_URL,
                    message = "Xiaomi запросил капчу — завершите вход в окне Xiaomi ID"
                )
            }

            val session = completeStsFromAuthJson(step2Json, deviceId)
            XiaomiLoginOutcome.Success(session)
        } catch (e: Throwable) {
            XiaomiLoginOutcome.Failure(e.message ?: "Ошибка входа Xiaomi")
        }
    }

    /**
     * Exchanges userId + passToken (captured cleanly from in-app Xiaomi WebView login or 2FA)
     * for fresh ssecurity + serviceToken valid across ALL Xiaomi regional servers (RU + CN + DE + ...).
     */
    suspend fun loginWithPassToken(
        userId: String,
        passToken: String,
        deviceId: String
    ): Result<XiaomiAuthSession> = withContext(Dispatchers.IO) {
        runCatching {
            require(userId.isNotBlank() && passToken.isNotBlank()) {
                "Отсутствуют userId / passToken от Xiaomi"
            }
            cookieStore.clear()
            val req = Request.Builder()
                .url("https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "userId=$userId; passToken=$passToken; deviceId=$deviceId; sdkVersion=3.8.6")
                .get()
                .build()
            val body = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val obj = parseMiJson(body)
            val notif = obj["notificationUrl"]?.jsonPrimitive?.contentOrNull
            if (!notif.isNullOrBlank()) {
                throw IllegalStateException("Требуется повторное 2FA-подтверждение Xiaomi")
            }
            completeStsFromAuthJson(obj, deviceId).copy(passToken = passToken)
        }
    }

    private fun completeStsFromAuthJson(authJson: JsonObject, deviceId: String): XiaomiAuthSession {
        val ssecurity = authJson["ssecurity"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Неверный логин/пароль или сессия Xiaomi (code=${authJson["code"]})")
        val userId = authJson["userId"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Не удалось получить userId Xiaomi")
        val location = authJson["location"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Не удалось получить STS location Xiaomi")
        val passToken = authJson["passToken"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val stsReq = Request.Builder()
            .url(location)
            .header("User-Agent", USER_AGENT)
            .header("Cookie", "sdkVersion=3.8.6; deviceId=$deviceId")
            .get()
            .build()
        var serviceToken = ""
        client.newCall(stsReq).execute().use { resp ->
            resp.headers("Set-Cookie").forEach { header ->
                Regex("serviceToken=([^;]+)").find(header)?.let {
                    serviceToken = it.groupValues[1]
                }
            }
        }
        if (serviceToken.isBlank()) {
            serviceToken = cookieStore.values.flatten()
                .firstOrNull { it.name == "serviceToken" }?.value.orEmpty()
        }
        require(serviceToken.isNotBlank()) { "Не удалось получить serviceToken от Xiaomi STS" }

        return XiaomiAuthSession(
            userId = userId,
            serviceToken = serviceToken,
            ssecurity = ssecurity,
            passToken = passToken
        )
    }

    /**
     * vevs-style SIMULTANEOUS multi-region fetch!
     * Queries all selected regions (e.g., ru + cn + de) in parallel with the same Xiaomi session,
     * tagging each device with its exact origin server (`mi_server`) so controls always hit the right cloud.
     */
    suspend fun fetchDevicesMultiRegion(
        session: XiaomiAuthSession,
        regions: List<String>
    ): XiaomiMultiRegionResult = coroutineScope {
        val activeRegions = regions.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
            .ifEmpty { DEFAULT_VEVS_REGIONS }

        val jobs = activeRegions.map { region ->
            region to async { fetchDevicesForRegion(session, region) }
        }

        val devicesByDid = linkedMapOf<String, UnifiedDevice>()
        val countByRegion = linkedMapOf<String, Int>()
        val errorsByRegion = linkedMapOf<String, String>()

        for ((region, deferred) in jobs) {
            deferred.await().fold(
                onSuccess = { list ->
                    countByRegion[region] = list.size
                    for (dev in list) {
                        val did = dev.bindingFor(Ecosystem.MI_HOME)?.externalId ?: dev.uid
                        val existing = devicesByDid[did]
                        if (existing == null) {
                            devicesByDid[did] = dev
                        } else {
                            val betterOnline = !existing.isOnline && dev.isOnline
                            val betterFreshness = (dev.lastUpdatedSec ?: 0L) > (existing.lastUpdatedSec ?: 0L)
                            val betterBattery = existing.battery == null && dev.battery != null
                            val betterEntries = existing.recentLockEntries.isEmpty() && dev.recentLockEntries.isNotEmpty()
                            devicesByDid[did] = when {
                                betterOnline || betterFreshness || betterBattery || betterEntries -> dev.copy(
                                    battery = dev.battery ?: existing.battery,
                                    isOnline = existing.isOnline || dev.isOnline,
                                    recentEventsSec = dev.recentEventsSec.ifEmpty { existing.recentEventsSec },
                                    recentLockEntries = dev.recentLockEntries.ifEmpty { existing.recentLockEntries }
                                )
                                else -> existing.copy(
                                    battery = existing.battery ?: dev.battery,
                                    isOnline = existing.isOnline || dev.isOnline,
                                    recentEventsSec = existing.recentEventsSec.ifEmpty { dev.recentEventsSec },
                                    recentLockEntries = existing.recentLockEntries.ifEmpty { dev.recentLockEntries }
                                )
                            }
                        }
                    }
                },
                onFailure = { err ->
                    errorsByRegion[region] = err.message?.take(60) ?: "Ошибка"
                }
            )
        }

        XiaomiMultiRegionResult(
            devices = devicesByDid.values.toList(),
            countByRegion = countByRegion,
            errorsByRegion = errorsByRegion
        )
    }

    suspend fun fetchDevicesForRegion(
        session: XiaomiAuthSession,
        server: String
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            val didToHome = mutableMapOf<String, Pair<String, String>>() // did -> (homeName, roomName)
            runCatching {
                val homesResp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/v2/homeroom/gethome",
                    data = """{"fg":true,"fetch_share":true,"fetch_share_dev":true,"limit":300,"app_ver":7}"""
                )
                homesResp["result"]?.jsonObject?.get("homelist")?.jsonArray?.forEach { homeEl ->
                    val hObj = homeEl.jsonObject
                    val hName = hObj["name"]?.jsonPrimitive?.contentOrNull ?: "Мой дом"
                    hObj["dids"]?.jsonArray?.forEach { did ->
                        didToHome[did.jsonPrimitive.content] = hName to "Умный дом"
                    }
                    hObj["roomlist"]?.jsonArray?.forEach { roomEl ->
                        val rObj = roomEl.jsonObject
                        val rName = rObj["name"]?.jsonPrimitive?.contentOrNull ?: "Комната"
                        rObj["dids"]?.jsonArray?.forEach { did ->
                            didToHome[did.jsonPrimitive.content] = hName to rName
                        }
                    }
                }
            }

            // Query device list (also try v2 page list if primary list misses BLE/new devices)
            val rawDevices = linkedMapOf<String, JsonObject>()
            val devResp = miCloudRequest(
                session = session,
                server = server,
                path = "/home/device_list",
                data = """{"getVirtualModel":true,"getHuamiDevices":0,"get_split_device":false,"support_smart_home":true}"""
            )
            devResp["result"]?.jsonObject?.get("list")?.jsonArray?.forEach { el ->
                val obj = el.jsonObject
                val did = obj["did"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                rawDevices[did] = obj
            }

            // Also merge v2/home/device_list_page (picks up BLE/Mesh & shared devices in newer Mi Home / vevs)
            runCatching {
                val v2Resp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/v2/home/device_list_page",
                    data = """{"get_split_device":true,"support_smart_home":true,"accessKey":"IOS00026747c5acafc2","limit":200}"""
                )
                v2Resp["result"]?.jsonObject?.get("list")?.jsonArray?.forEach { el ->
                    val obj = el.jsonObject
                    val did = obj["did"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    rawDevices.putIfAbsent(did, obj)
                }
            }

            val regionUpper = server.uppercase()
            val devices = mutableListOf<UnifiedDevice>()

            for ((did, obj) in rawDevices) {
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Xiaomi устройство"
                val model = obj["model"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isOnline = obj["isOnline"]?.jsonPrimitive?.booleanOrNull ?: false
                val localIp = obj["localip"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mac = obj["mac"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val pdId = obj["pd_id"]?.jsonPrimitive?.intOrNull
                    ?: obj["pdid"]?.jsonPrimitive?.intOrNull
                    ?: if (model.equals("loock.lock.h01lyk", ignoreCase = true)) 18628 else null
                val (rawHome, room) = didToHome[did] ?: (defaultHomeForXiaomi(name, model) to "Умный дом")
                val home = HomeLocation.fromRawHomeName(rawHome, Ecosystem.MI_HOME)
                val category = mapXiaomiCategory(model, name)

                val isWirelessButton = model.contains("sensor_switch", ignoreCase = true) ||
                    name.contains("кнопка", ignoreCase = true)
                val canToggle = !isWirelessButton && (category == DeviceCategory.SOCKET ||
                    category == DeviceCategory.LIGHT ||
                    category == DeviceCategory.VACUUM ||
                    category == DeviceCategory.SWITCH)

                var lockBattery: Int? = null
                var lockCloudStatus: String? = null
                var lockRecentEntries: List<LockEntryEvent> = emptyList()
                var beaconKey = ""
                var altBeaconKey = ""
                var vacuumInfo: XiaomiVacuumStatus? = null
                var hubLightOn: Boolean? = null
                var buttonRecentRings: List<Long> = emptyList()

                if (category == DeviceCategory.DOOR_LOCK) {
                    val keys = fetchBleBeaconKeys(session, server, did, pdId, model)
                    beaconKey = keys.first
                    altBeaconKey = keys.second
                    val cloudLock = fetchDoorLockCloudStatus(session, server, did)
                    lockBattery = cloudLock.battery
                    lockCloudStatus = cloudLock.status
                    lockRecentEntries = cloudLock.recentEntries
                    Log.i(
                        "UniHomeLock",
                        "Lock [$name] did=$did model=$model server=$server mac=$mac hasKey=${beaconKey.isNotBlank()} cloudBatt=$lockBattery cloudStatus=$lockCloudStatus entries=${lockRecentEntries.map { "${it.personName}(${it.keyId})@${it.timestampSec}" }} online=$isOnline"
                    )
                } else if (category == DeviceCategory.VACUUM && isOnline) {
                    vacuumInfo = fetchVacuumCloudStatus(session, server, did, model)
                    Log.i(
                        "UniHomeVacuum",
                        "Vacuum [$name] did=$did model=$model server=$server batt=${vacuumInfo?.battery} status=${vacuumInfo?.statusCode} charge=${vacuumInfo?.chargingState} fault=${vacuumInfo?.faultCode} text=${vacuumInfo?.statusText} err=${vacuumInfo?.faultMessage}"
                    )
                } else if (category == DeviceCategory.HUB && isOnline) {
                    hubLightOn = fetchHubNightlightState(session, server, did, model)
                    Log.i(
                        "UniHomeHub",
                        "Hub [$name] did=$did model=$model server=$server nightlightOn=$hubLightOn"
                    )
                } else if (isWirelessButton) {
                    buttonRecentRings = fetchButtonRingHistory(session, server, did)
                    Log.i(
                        "UniHomeButton",
                        "Button [$name] did=$did server=$server top3=$buttonRecentRings"
                    )
                }

                val statusText = when {
                    category == DeviceCategory.DOOR_LOCK -> buildString {
                        if (!lockCloudStatus.isNullOrBlank()) {
                            append(lockCloudStatus)
                        } else {
                            append(if (isOnline) "Онлайн • Замок" else "Bluetooth замок")
                        }
                        lockBattery?.let { append(" • 🔋$it%") }
                        append(" [$regionUpper]")
                    }
                    category == DeviceCategory.VACUUM -> when {
                        !isOnline -> "Не в сети [$regionUpper]"
                        vacuumInfo?.faultMessage != null -> "⚠ ${vacuumInfo.faultMessage}"
                        !vacuumInfo?.statusText.isNullOrBlank() -> vacuumInfo!!.statusText
                        else -> "Готов к уборке"
                    }
                    category == DeviceCategory.HUB -> when {
                        !isOnline -> "Не в сети [$regionUpper]"
                        hubLightOn == true -> "Подсветка включена"
                        hubLightOn == false -> "Подсветка выключена"
                        else -> "Онлайн [$regionUpper]"
                    }
                    isWirelessButton -> when {
                        buttonRecentRings.isNotEmpty() ->
                            "Звонили: ${UnifiedDevice.formatEventDateTime(buttonRecentRings.first())}"
                        isOnline -> "Онлайн • Звонок"
                        else -> "Офлайн [$regionUpper]"
                    }
                    category == DeviceCategory.CAMERA ->
                        if (isOnline) "Онлайн • Камера [$regionUpper]" else "Офлайн [$regionUpper]"
                    category == DeviceCategory.REPELLER ->
                        "Bluetooth (BLE) [$regionUpper]"
                    else ->
                        if (isOnline) "Онлайн [$regionUpper]" else "Офлайн [$regionUpper]"
                }

                val resolvedBattery = lockBattery ?: vacuumInfo?.battery
                val resolvedCanToggle = canToggle || (category == DeviceCategory.HUB && hubLightOn != null)
                val resolvedIsOn = when {
                    category == DeviceCategory.VACUUM && vacuumInfo != null -> vacuumInfo.isCleaning
                    category == DeviceCategory.HUB && hubLightOn != null -> hubLightOn
                    canToggle -> false
                    else -> null
                }

                devices.add(
                    UnifiedDevice(
                        uid = "xiaomi_$did",
                        name = name,
                        home = home,
                        room = room,
                        category = category,
                        primarySource = Ecosystem.MI_HOME,
                        linkedSources = listOf(
                            DeviceSourceBinding(
                                ecosystem = Ecosystem.MI_HOME,
                                externalId = did,
                                rawName = name,
                                model = model,
                                extraParams = buildMap {
                                    put("mi_server", server)
                                    if (localIp.isNotBlank()) put("local_ip", localIp)
                                    if (mac.isNotBlank()) put("mac", mac)
                                    if (pdId != null) put("pd_id", pdId.toString())
                                    if (beaconKey.isNotBlank()) put("beaconkey", beaconKey)
                                    if (altBeaconKey.isNotBlank()) put("alt_beaconkey", altBeaconKey)
                                }
                            )
                        ),
                        isOnline = isOnline,
                        isOn = resolvedIsOn,
                        battery = resolvedBattery,
                        lastUpdatedSec = buttonRecentRings.firstOrNull() ?: lockRecentEntries.firstOrNull()?.timestampSec,
                        statusText = statusText,
                        canToggle = resolvedCanToggle,
                        supportsPtz = category == DeviceCategory.CAMERA,
                        faultMessage = vacuumInfo?.faultMessage,
                        recentEventsSec = buttonRecentRings,
                        recentLockEntries = lockRecentEntries
                    )
                )
            }
            devices
        }
    }

    private fun fetchSingleBeaconKey(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        pdid: Int
    ): String? = runCatching {
        val resp = miCloudRequest(
            session = session,
            server = server,
            path = "/v2/device/blt_get_beaconkey",
            data = """{"did":"$did","pdid":$pdid}"""
        )
        resp["result"]?.jsonObject?.get("beaconkey")?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf { it.length == 32 }
    }.getOrNull()

    private fun resolveDevicePdId(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        pdId: Int?,
        model: String
    ): Int? {
        if (pdId != null && pdId > 1) return pdId
        if (model.equals("loock.lock.h01lyk", ignoreCase = true)) return 18628
        return runCatching {
            val dl = miCloudRequest(
                session = session,
                server = server,
                path = "/home/device_list",
                data = """{"getVirtualModel":true,"getHuamiDevices":0,"get_split_device":false,"support_smart_home":true}"""
            )
            dl["result"]?.jsonObject?.get("list")?.jsonArray
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { it["did"]?.jsonPrimitive?.contentOrNull == did }
                ?.let { it["pd_id"]?.jsonPrimitive?.intOrNull ?: it["pdid"]?.jsonPrimitive?.intOrNull }
        }.getOrNull()
    }

    private fun fetchBleBeaconKeys(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        pdId: Int?,
        model: String
    ): Pair<String, String> {
        val effectivePdId = resolveDevicePdId(session, server, did, pdId, model)
        return if (effectivePdId != null && effectivePdId > 1) {
            val kReal = fetchSingleBeaconKey(session, server, did, effectivePdId).orEmpty()
            val kFallback = fetchSingleBeaconKey(session, server, did, 1).orEmpty()
            val primary = kReal.ifBlank { kFallback }
            val alt = if (kReal.isNotBlank() && kFallback.isNotBlank() && !kReal.equals(kFallback, ignoreCase = true)) {
                kFallback
            } else {
                ""
            }
            primary to alt
        } else {
            fetchSingleBeaconKey(session, server, did, 1).orEmpty() to ""
        }
    }

    data class XiaomiLockCloudInfo(
        val battery: Int?,
        val status: String?,
        val recentEntries: List<LockEntryEvent>
    )

    data class XiaomiLockProvisionBundle(
        val did: String,
        val beaconKey: String,
        val altBeaconKey: String = "",
        val keyNames: Map<Int, String>,
        val cloudInfo: XiaomiLockCloudInfo
    )

    suspend fun fetchSingleDoorLockCloudInfo(
        session: XiaomiAuthSession,
        server: String,
        did: String
    ): Result<XiaomiLockCloudInfo> = withContext(Dispatchers.IO) {
        runCatching { fetchDoorLockCloudStatus(session, server, did) }
    }

    suspend fun fetchDoorLockProvisionBundle(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        pdId: Int? = null,
        model: String = ""
    ): Result<XiaomiLockProvisionBundle> = withContext(Dispatchers.IO) {
        runCatching {
            val (key, altKey) = fetchBleBeaconKeys(session, server, did, pdId, model)
            if (key.isBlank()) {
                throw IllegalStateException("Mi Cloud не вернул beaconKey для замка (проверьте регион Mi Home)")
            }
            val names = fetchLockKeyIdNames(session, server, did)
            val info = fetchDoorLockCloudStatus(session, server, did)
            XiaomiLockProvisionBundle(
                did = did,
                beaconKey = key,
                altBeaconKey = altKey,
                keyNames = names,
                cloudInfo = info
            )
        }
    }

    /**
     * Fetches the latest known battery percentage, door/lock state, and last 3 distinct people
     * who unlocked the door from outside (with real member names from `/v2/device/getsettingv2`).
     */
    private fun fetchDoorLockCloudStatus(
        session: XiaomiAuthSession,
        server: String,
        did: String
    ): XiaomiLockCloudInfo {
        var battery: Int? = null
        var status: String? = null
        var recentEntries: List<LockEntryEvent> = emptyList()

        // 1. /device/batchdevicedatas (includes exact loock.lock.h01lyk E30 MIoT props 4.1003 & 3.1021!)
        runCatching {
            val resp = miCloudRequest(
                session = session,
                server = server,
                path = "/device/batchdevicedatas",
                data = """[{"did":"$did","props":["prop.4.1003","prop.3.1021","prop.4.1034","prop.battery","prop.4.1","prop.3.1","event.7","event.11","prop.100a"]}]"""
            )
            val devMap = resp["result"]?.jsonObject?.get(did)?.jsonObject
            if (devMap != null) {
                Log.i("UniHomeLock", "batchdevicedatas($did): ${devMap.toString().take(280)}")
                listOf("prop.4.1003", "prop.battery", "prop.4.1", "prop.100a").forEach { k ->
                    if (battery == null) {
                        val raw = devMap[k]?.jsonPrimitive?.contentOrNull
                        val parsed = raw?.trim()?.removeSurrounding("[", "]")?.replace("\"", "")?.toIntOrNull()
                        if (parsed != null && parsed in 0..100) battery = parsed
                    }
                }
                listOf("prop.3.1021", "prop.3.1").forEach { k ->
                    if (status == null) {
                        val raw = devMap[k]?.jsonPrimitive?.contentOrNull
                        val ds = raw?.trim()?.removeSurrounding("[", "]")?.replace("\"", "")?.toIntOrNull()
                        if (ds != null) {
                            status = when (ds) {
                                0 -> "Дверь открыта"
                                1 -> "Дверь закрыта"
                                2 -> "Не закрыта"
                                3 -> "Закрыт (защёлка)"
                                else -> null
                            }
                        }
                    }
                }
            }
        }

        // 2. /user/get_user_device_data (official Mi Cloud history endpoint used by hass-xiaomi-miot!)
        val nowSec = System.currentTimeMillis() / 1000L
        val startSec = nowSec - 90L * 24L * 3600L
        if (battery == null) {
            for (propKey in listOf("4.1003", "100a", "4.1")) {
                runCatching {
                    val resp = miCloudRequest(
                        session = session,
                        server = server,
                        path = "/user/get_user_device_data",
                        data = """{"did":"$did","key":"$propKey","type":"prop","time_start":$startSec,"time_end":${nowSec + 60},"limit":5}"""
                    )
                    val resArr = resp["result"]?.jsonArray
                    Log.i("UniHomeLock", "get_user_device_data($server, $propKey) -> ${resArr?.toString()?.take(180)}")
                    val first = resArr?.firstOrNull()?.jsonObject
                    val valStr = first?.get("value")?.jsonPrimitive?.contentOrNull
                    val parsed = extractFirstInt(valStr)
                    if (parsed != null && parsed in 0..100) {
                        battery = parsed
                    }
                }
                if (battery != null) break
            }
        }
        // Fetch keyid_* -> member name mapping via /v2/device/getsettingv2 (with pagination) + event 2.1020 entries
        runCatching {
            val evResp = miCloudRequest(
                session = session,
                server = server,
                path = "/user/get_user_device_data",
                data = """{"did":"$did","key":"2.1020","type":"event","time_start":${nowSec - 30L * 86400L},"time_end":${nowSec + 60},"limit":40}"""
            )
            val evArr = evResp["result"]?.jsonArray
            Log.i(
                "UniHomeLock",
                "get_user_device_data($server, 2.1020) count=${evArr?.size ?: 0} newestTs=${evArr?.firstOrNull()?.jsonObject?.get("time")?.jsonPrimitive?.longOrNull}"
            )
            if (evArr != null && evArr.isNotEmpty()) {
                val keyNames = fetchLockKeyIdNames(session, server, did)
                recentEntries = XiaomiLockHistoryParser.parseRecentLockEntries(evArr, keyNames, maxEntries = 3)
            }
        }
        if (status == null) {
            runCatching {
                val resp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/user/get_user_device_data",
                    data = """{"did":"$did","key":"3.1021","type":"prop","time_start":$startSec,"time_end":${nowSec + 60},"limit":3}"""
                )
                val resArr = resp["result"]?.jsonArray
                Log.i("UniHomeLock", "get_user_device_data($server, 3.1021) -> ${resArr?.toString()?.take(180)}")
                val first = resArr?.firstOrNull()?.jsonObject
                val ds = extractFirstInt(first?.get("value")?.jsonPrimitive?.contentOrNull)
                if (ds != null) {
                    status = when {
                        (ds and 64) != 0 -> "Приоткрыта"
                        (ds and 32) != 0 -> "Открыт"
                        (ds and 16) != 0 || ds == 1 -> "Закрыт"
                        ds == 0 -> "Открыт"
                        else -> null
                    }
                }
            }
        }
        if (status == null) {
            runCatching {
                val resp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/user/get_user_device_data",
                    data = """{"did":"$did","key":"2.1020","type":"event","time_start":$startSec,"time_end":${nowSec + 60},"limit":3}"""
                )
                val resArr = resp["result"]?.jsonArray
                Log.i("UniHomeLock", "get_user_device_data($server, event 2.1020) -> ${resArr?.toString()?.take(200)}")
                val first = resArr?.firstOrNull()?.jsonObject
                val valStr = first?.get("value")?.jsonPrimitive?.contentOrNull
                if (!valStr.isNullOrBlank()) {
                    // Event 2.1020 JSON array: [{"piid":1,"value":...}, {"piid":2,"value":method}, {"piid":3,"value":action}, ...]
                    val arr = json.parseToJsonElement(valStr).jsonArray
                    val byPiid = arr.associate { el ->
                        val o = el.jsonObject
                        (o["piid"]?.jsonPrimitive?.intOrNull ?: -1) to (o["value"]?.jsonPrimitive?.intOrNull ?: -1)
                    }
                    val action = byPiid[3]
                    status = when (action) {
                        1, 3 -> "Закрыт"
                        2 -> "Открыт"
                        8 -> "Режим «Вне дома»"
                        else -> "Закрыт"
                    }
                }
            }
        }

        // 3. MIoT prop/get fallback (E30 exact SIID=4 PIID=1003 & SIID=3 PIID=1021 + standard 4.1 / 3.1)
        if (battery == null || status == null) {
            runCatching {
                val resp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/miotspec/prop/get",
                    data = """{"params":[{"did":"$did","siid":4,"piid":1003},{"did":"$did","siid":3,"piid":1021},{"did":"$did","siid":4,"piid":1},{"did":"$did","siid":3,"piid":1}]}"""
                )
                resp["result"]?.jsonArray?.forEach { el ->
                    val o = el.jsonObject
                    if (o["code"]?.jsonPrimitive?.intOrNull == 0) {
                        val siid = o["siid"]?.jsonPrimitive?.intOrNull
                        val v = o["value"]?.jsonPrimitive?.intOrNull
                        if (siid == 4 && v != null && v in 0..100 && battery == null) battery = v
                        if (siid == 3 && v != null && status == null) {
                            status = if (v == 1) "Дверь закрыта" else if (v == 0) "Дверь открыта" else null
                        }
                    }
                }
            }
        }

        return XiaomiLockCloudInfo(battery, status, recentEntries)
    }

    /**
     * Fetches paginated `keyid_*` member names from Mi Cloud `/v2/device/getsettingv2`
     * (e.g., `"keyid_501_ali": "Иван used fingerprint"` -> `501 to "Иван"`).
     */
    private fun fetchLockKeyIdNames(
        session: XiaomiAuthSession,
        server: String,
        did: String
    ): Map<Int, String> {
        val out = mutableMapOf<Int, String>()
        var lastId = 0L
        repeat(6) {
            val payload = if (lastId > 0L) {
                """{"did":"$did","prefix_filter":"keyid_","last_id":$lastId}"""
            } else {
                """{"did":"$did","prefix_filter":"keyid_"}"""
            }
            val resp = runCatching {
                miCloudRequest(session = session, server = server, path = "/v2/device/getsettingv2", data = payload)
            }.getOrNull() ?: return out
            val resObj = resp["result"]?.jsonObject ?: return out
            val settingsObj = resObj["settings"]?.jsonObject
            if (settingsObj != null) {
                out.putAll(XiaomiLockHistoryParser.parseKeyIdNames(settingsObj))
            }
            val isLast = resObj["is_last_page"]?.jsonPrimitive?.booleanOrNull ?: true
            val nextLastId = resObj["last_id"]?.jsonPrimitive?.longOrNull ?: 0L
            if (isLast || nextLastId <= lastId) return out
            lastId = nextLastId
        }
        return out
    }

    private fun extractFirstInt(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return Regex("""-?\d+""").find(raw)?.value?.toIntOrNull()
    }

    /**
     * Fetches live battery, operating status, charging state, and hardware fault code
     * for Dreame / Xiaomi MIoT robot vacuums (e.g. `dreame.vacuum.mc1808`:
     * Battery = siid 2 piid 1/2, Robot Cleaner = siid 3 piid 1 fault / piid 2 status).
     */
    private fun fetchVacuumCloudStatus(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String
    ): XiaomiVacuumStatus? {
        return runCatching {
            val isDreameMc = model.contains("dreame.vacuum.mc1808", ignoreCase = true) ||
                model.contains("dreame.vacuum.p", ignoreCase = true) ||
                model.contains("dreame", ignoreCase = true)
            val dataPayload = if (isDreameMc) {
                """{"params":[{"did":"$did","siid":2,"piid":1},{"did":"$did","siid":2,"piid":2},{"did":"$did","siid":3,"piid":1},{"did":"$did","siid":3,"piid":2},{"did":"$did","siid":18,"piid":1},{"did":"$did","siid":18,"piid":6}]}"""
            } else {
                """{"params":[{"did":"$did","siid":3,"piid":1},{"did":"$did","siid":3,"piid":2},{"did":"$did","siid":2,"piid":1},{"did":"$did","siid":2,"piid":2}]}"""
            }
            val resp = miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/prop/get",
                data = dataPayload
            )
            val resultArr = resp["result"]?.jsonArray ?: return@runCatching null
            Log.i("UniHomeVacuum", "prop/get($did) -> $resultArr")
            val propMap = mutableMapOf<Pair<Int, Int>, Int>()
            for (el in resultArr) {
                val o = el.jsonObject
                if (o["code"]?.jsonPrimitive?.intOrNull == 0) {
                    val siid = o["siid"]?.jsonPrimitive?.intOrNull ?: continue
                    val piid = o["piid"]?.jsonPrimitive?.intOrNull ?: continue
                    val v = o["value"]?.jsonPrimitive?.intOrNull ?: continue
                    propMap[siid to piid] = v
                }
            }
            if (propMap.isEmpty()) return@runCatching null

            if (isDreameMc) {
                var faultCode = propMap[3 to 1]
                val statusCode = propMap[3 to 2]
                val chargingState = propMap[2 to 2]
                val workMode = propMap[18 to 1]
                var hadRecentErrorBeforeSleep = false

                // When the robot pauses/jams and sleeps after 10 min, live RPC for 3.1 returns -704220043 (timeout)
                // and 3.2 transitions 4 (Error) -> 2 (Sleep) while 18.1 transitions 12 (Error) -> 14 (Sleep).
                // Inspect cached cloud props & recent 12h 3.1/3.2/18.1 history so the alert stays visible!
                if (faultCode == null || (chargingState == 2 && statusCode != 1)) {
                    runCatching {
                        val batchResp = miCloudRequest(
                            session = session,
                            server = server,
                            path = "/device/batchdevicedatas",
                            data = """[{"did":"$did","props":["prop.3.1","prop.3.2","prop.18.1"]}]"""
                        )
                        val devMap = batchResp["result"]?.jsonObject?.get(did)?.jsonObject
                        if (faultCode == null) {
                            extractFirstInt(devMap?.get("prop.3.1")?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull)
                                ?.let { faultCode = it }
                        }
                    }

                    val nowSec = System.currentTimeMillis() / 1000L
                    val startSec = nowSec - 12L * 3600L
                    for ((type, key) in listOf("prop" to "3.1", "prop" to "3.2", "prop" to "18.1")) {
                        runCatching {
                            val histResp = miCloudRequest(
                                session = session,
                                server = server,
                                path = "/user/get_user_device_data",
                                data = """{"did":"$did","type":"$type","key":"$key","time_start":$startSec,"time_end":$nowSec,"limit":6}"""
                            )
                            val arr = histResp["result"]?.takeIf { it is JsonArray }?.jsonArray
                            if (!arr.isNullOrEmpty()) {
                                val vals = arr.mapNotNull { el ->
                                    extractFirstInt(el.jsonObject["value"]?.jsonPrimitive?.contentOrNull)
                                }
                                if (key == "3.1" && (faultCode == null || faultCode == 0)) {
                                    vals.firstOrNull()?.takeIf { it > 0 }?.let { faultCode = it }
                                } else if (key == "3.2") {
                                    // Most recent transition was Error (4) -> Sleep (2) or currently Error (4)
                                    val newest = vals.getOrNull(0)
                                    val prev = vals.getOrNull(1)
                                    if (newest == 4 || (newest == 2 && prev == 4)) {
                                        hadRecentErrorBeforeSleep = true
                                    }
                                } else if (key == "18.1") {
                                    val newest = vals.getOrNull(0)
                                    val prev = vals.getOrNull(1)
                                    if (newest == 12 || (newest == 14 && prev == 12)) {
                                        hadRecentErrorBeforeSleep = true
                                    }
                                }
                            }
                        }
                    }
                }

                XiaomiVacuumParser.parseDreameMc1808(
                    battery = propMap[2 to 1],
                    chargingState = chargingState,
                    faultCode = faultCode,
                    statusCode = statusCode,
                    workMode = workMode,
                    hadRecentErrorBeforeSleep = hadRecentErrorBeforeSleep
                )
            } else {
                XiaomiVacuumParser.parseDreameMc1808(
                    battery = propMap[3 to 1],
                    chargingState = propMap[3 to 2],
                    faultCode = propMap[2 to 2],
                    statusCode = propMap[2 to 1]
                )
            }
        }.getOrNull()
    }

    /**
     * Queries the built-in RGB nightlight state of a Xiaomi Mi Control Hub (`lumi.gateway.v3`, etc.).
     * Uses the official `lumi.gateway.v3` MiIO RPC `get_rgb` (params: []) — returns `[0]` when OFF
     * or `[argbInt]` (top byte = brightness 0..100, low 24 bits = RRGGBB) when ON!
     */
    private fun fetchHubNightlightState(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String
    ): Boolean? {
        return runCatching {
            val rgbResp = miCloudRequest(
                session = session,
                server = server,
                path = "/home/rpc/$did",
                data = """{"id":1,"method":"get_rgb","params":[]}"""
            )
            Log.i("UniHomeHub", "rpc get_rgb($did) -> $rgbResp")
            val rgbVal = rgbResp["result"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.longOrNull
            if (rgbVal != null) {
                // On lumi.gateway.v3, get_rgb returns [0] when LED ring is OFF and [argbInt > 0] when actually lit.
                // (get_corridor_light / get_night_light_rgb are static night-light settings, not live LED state.)
                val brightness = (rgbVal ushr 24) and 0xFFL
                val color = rgbVal and 0xFFFFFFL
                return@runCatching rgbVal > 0L && (brightness > 0L || color > 0L)
            }
            // Fallback for newer MIoT hubs
            val miotResp = runCatching {
                miCloudRequest(
                    session = session,
                    server = server,
                    path = "/miotspec/prop/get",
                    data = """{"params":[{"did":"$did","siid":2,"piid":1}]}"""
                )
            }.getOrNull()
            Log.i("UniHomeHub", "miot hub light($did) -> $miotResp")
            miotResp?.get("result")?.jsonArray?.firstOrNull()?.jsonObject?.let { o ->
                if (o["code"]?.jsonPrimitive?.intOrNull == 0) {
                    o["value"]?.jsonPrimitive?.booleanOrNull
                } else null
            }
        }.getOrNull()
    }

    /**
     * Fetches the recent ring/press history of a Xiaomi Zigbee doorbell button (`lumi.sensor_switch.v2`)
     * from Mi Cloud `/user/get_user_device_data` over the last 90 days, then collapses consecutive
     * rapid presses (within 2 minutes) into single distinct visits and returns the latest 3 timestamps.
     */
    private fun fetchButtonRingHistory(
        session: XiaomiAuthSession,
        server: String,
        did: String
    ): List<Long> {
        val nowSec = System.currentTimeMillis() / 1000L
        val startSec = nowSec - 90L * 86400L
        val collected = mutableListOf<Long>()

        val primaryKeys = listOf(
            "event" to "click",
            "event" to "double_click",
            "event" to "long_click_press"
        )
        for ((type, key) in primaryKeys) {
            runCatching {
                val resp = miCloudRequest(
                    session = session,
                    server = server,
                    path = "/user/get_user_device_data",
                    data = """{"did":"$did","type":"$type","key":"$key","time_start":$startSec,"time_end":$nowSec,"limit":40}"""
                )
                val arr = resp["result"]?.takeIf { it is JsonArray }?.jsonArray
                Log.i("UniHomeButton", "get_user_device_data($server, $type/$key) -> count=${arr?.size ?: 0} sample=${arr?.take(3)}")
                arr?.forEach { el ->
                    el.jsonObject["time"]?.jsonPrimitive?.longOrNull?.takeIf { it > 1_500_000_000L }?.let {
                        collected.add(it)
                    }
                }
            }
        }

        // Fallback MIoT/prop keys if legacy lumi event keys returned nothing
        if (collected.isEmpty()) {
            val fallbackKeys = listOf(
                "prop" to "click",
                "event" to "8.1",
                "event" to "2.1",
                "event" to "1.1"
            )
            for ((type, key) in fallbackKeys) {
                runCatching {
                    val resp = miCloudRequest(
                        session = session,
                        server = server,
                        path = "/user/get_user_device_data",
                        data = """{"did":"$did","type":"$type","key":"$key","time_start":$startSec,"time_end":$nowSec,"limit":40}"""
                    )
                    val arr = resp["result"]?.takeIf { it is JsonArray }?.jsonArray
                    if (!arr.isNullOrEmpty()) {
                        Log.i("UniHomeButton", "fallback($server, $type/$key) -> count=${arr.size} sample=${arr.take(3)}")
                        arr.forEach { el ->
                            el.jsonObject["time"]?.jsonPrimitive?.longOrNull?.takeIf { it > 1_500_000_000L }?.let {
                                collected.add(it)
                            }
                        }
                    }
                }
            }
        }

        return com.antigravity.unihome.data.DeviceMerger.deduplicateBurstTimestamps(
            timestampsSec = collected,
            windowSec = 120L,
            maxCount = 3
        )
    }

    suspend fun setPower(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String,
        turnOn: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val isVacuum = model.contains("vacuum", ignoreCase = true)
            val isGateway = model.contains("gateway", ignoreCase = true)
            if (isVacuum) {
                val method = if (turnOn) "app_start" else "app_charge"
                miCloudRequest(
                    session = session,
                    server = server,
                    path = "/home/rpc/$did",
                    data = """{"id":1,"method":"$method","params":[]}"""
                )
            } else if (isGateway) {
                // lumi.gateway.v3 built-in RGB nightlight: 0 = OFF, 0x64FFFFFF (1694498815) = 100% white ON
                val rgbVal = if (turnOn) 1694498815L else 0L
                miCloudRequest(
                    session = session,
                    server = server,
                    path = "/home/rpc/$did",
                    data = """{"id":1,"method":"set_rgb","params":[$rgbVal]}"""
                )
            } else {
                val miotResp = runCatching {
                    miCloudRequest(
                        session = session,
                        server = server,
                        path = "/miotspec/prop/set",
                        data = """{"params":[{"did":"$did","siid":2,"piid":1,"value":$turnOn}]}"""
                    )
                }
                if (miotResp.isFailure) {
                    val powerStr = if (turnOn) "on" else "off"
                    miCloudRequest(
                        session = session,
                        server = server,
                        path = "/home/rpc/$did",
                        data = """{"id":1,"method":"set_power","params":["$powerStr"]}"""
                    )
                }
            }
            Unit
        }
    }

    // =========================================================================
    // XIAOMI SMART CAMERA (C300 & MIoT CAMERAS): CLOUD HLS/RTSP + MIoT CONTROLS
    // =========================================================================

    private fun resolveCameraSpec(model: String): XiaomiCameraSpecIds {
        if (model.isBlank()) return XiaomiCameraSpecIds()
        cameraSpecCache[model]?.let { return it }

        val resolved = runCatching {
            val map = miotInstancesMap ?: run {
                val req = Request.Builder()
                    .url("https://miot-spec.org/miot-spec-v2/instances?status=released")
                    .get()
                    .build()
                val text = client.newCall(req).execute().use { it.body?.string().orEmpty() }
                val root = json.parseToJsonElement(text).jsonObject
                val built = mutableMapOf<String, String>()
                root["instances"]?.jsonArray?.forEach { el ->
                    val obj = el.jsonObject
                    val m = obj["model"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val t = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    built[m] = t
                }
                miotInstancesMap = built
                built
            }

            val urn = map[model] ?: return@runCatching XiaomiCameraSpecIds()
            val specReq = Request.Builder()
                .url("https://miot-spec.org/miot-spec-v2/instance?type=$urn")
                .get()
                .build()
            val specText = client.newCall(specReq).execute().use { it.body?.string().orEmpty() }
            val specObj = json.parseToJsonElement(specText).jsonObject

            var hlsSiid: Int? = null
            var hlsStartAiid: Int? = null
            var hlsStopAiid: Int? = null
            var rtspSiid: Int? = null
            var rtspStartAiid: Int? = null
            var rtspStopAiid: Int? = null
            var ctrlSiid = 2
            var onPiid = 1
            var nightPiid = 3
            var trackPiid = 8
            var calAiid: Int? = null

            specObj["services"]?.jsonArray?.forEach { sEl ->
                val svc = sEl.jsonObject
                val siid = svc["iid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                val stype = svc["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                when {
                    stype.contains("camera-stream-for-google-home") -> {
                        hlsSiid = siid
                        svc["actions"]?.jsonArray?.forEach { aEl ->
                            val a = aEl.jsonObject
                            val aiid = a["iid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                            val atype = a["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (atype.contains("start-hls-stream")) hlsStartAiid = aiid
                            if (atype.contains("stop-stream")) hlsStopAiid = aiid
                        }
                    }
                    stype.contains("camera-stream-for-amazon-alexa") -> {
                        rtspSiid = siid
                        svc["actions"]?.jsonArray?.forEach { aEl ->
                            val a = aEl.jsonObject
                            val aiid = a["iid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                            val atype = a["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (atype.contains("start-rtsp-stream")) rtspStartAiid = aiid
                            if (atype.contains("stop-stream")) rtspStopAiid = aiid
                        }
                    }
                    stype.contains("camera-control") -> {
                        ctrlSiid = siid
                        svc["properties"]?.jsonArray?.forEach { pEl ->
                            val p = pEl.jsonObject
                            val piid = p["iid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                            val ptype = p["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (ptype.contains(":on:")) onPiid = piid
                            if (ptype.contains("night-shot")) nightPiid = piid
                            if (ptype.contains("motion-tracking")) trackPiid = piid
                        }
                        svc["actions"]?.jsonArray?.forEach { aEl ->
                            val a = aEl.jsonObject
                            val aiid = a["iid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                            val atype = a["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (atype.contains("ptz-calibrate")) calAiid = aiid
                        }
                    }
                }
            }

            XiaomiCameraSpecIds(
                hlsSiid = hlsSiid ?: 9,
                hlsStartAiid = hlsStartAiid ?: 1,
                hlsStopAiid = hlsStopAiid ?: 2,
                rtspSiid = rtspSiid ?: 10,
                rtspStartAiid = rtspStartAiid ?: 1,
                rtspStopAiid = rtspStopAiid ?: 2,
                controlSiid = ctrlSiid,
                onPiid = onPiid,
                nightShotPiid = nightPiid,
                motionTrackingPiid = trackPiid,
                calibrateAiid = calAiid ?: 1
            )
        }.getOrElse { XiaomiCameraSpecIds() }

        cameraSpecCache[model] = resolved
        Log.i("UniHomeC300", "Resolved spec for $model -> $resolved")
        return resolved
    }

    /**
     * Requests a live cloud HLS (.m3u8) or RTSP (rtsp://) stream for Xiaomi Smart Camera C300
     * using official MIoT camera-stream-for-google-home / camera-stream-for-amazon-alexa actions.
     */
    suspend fun startCameraCloudStream(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String
    ): Result<XiaomiCameraStreamResult> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = resolveCameraSpec(model)
            val attempts = buildList {
                // 1. HLS (Google Home stream service) - works universally in ExoPlayer HLS over Wi-Fi & 4G/5G!
                spec.hlsSiid?.let { s ->
                    val startA = spec.hlsStartAiid ?: 1
                    val stopA = spec.hlsStopAiid ?: 2
                    add(Triple("HLS", Triple(s, startA, stopA), "[1]"))
                    add(Triple("HLS", Triple(s, startA, stopA), "[0]"))
                    add(Triple("HLS", Triple(s, startA, stopA), "[]"))
                }
                // 2. RTSP (Amazon Alexa stream service) fallback
                spec.rtspSiid?.let { s ->
                    val startA = spec.rtspStartAiid ?: 1
                    val stopA = spec.rtspStopAiid ?: 2
                    add(Triple("RTSP", Triple(s, startA, stopA), "[1]"))
                    add(Triple("RTSP", Triple(s, startA, stopA), "[0]"))
                }
            }

            var lastError = "Камера не вернула адрес видеопотока"
            var unreachableHostHint: String? = null

            for ((proto, ids, inArr) in attempts) {
                val (siid, startAiid, stopAiid) = ids
                val res = runCatching {
                    miCloudRequest(
                        session = session,
                        server = server,
                        path = "/miotspec/action",
                        data = """{"params":{"did":"$did","siid":$siid,"aiid":$startAiid,"in":$inArr}}"""
                    )
                }
                res.onSuccess { root ->
                    Log.i("UniHomeC300", "action [$proto siid=$siid aiid=$startAiid in=$inArr] -> ${root.toString().take(320)}")
                    val outArr = root["result"]?.jsonObject?.get("out")?.jsonArray
                    val url = outArr?.firstNotNullOfOrNull { el ->
                        val str = when (el) {
                            is JsonPrimitive -> el.contentOrNull
                            is JsonObject -> el["value"]?.jsonPrimitive?.contentOrNull
                            else -> null
                        }
                        str?.takeIf {
                            it.startsWith("http://") || it.startsWith("https://") ||
                                it.startsWith("rtsp://") || it.startsWith("rtsps://")
                        }
                    }
                    if (!url.isNullOrBlank()) {
                        val parsed = runCatching { java.net.URI(url) }.getOrNull()
                        val host = parsed?.host.orEmpty()
                        val port = when {
                            parsed != null && parsed.port > 0 -> parsed.port
                            url.startsWith("https://") -> 443
                            url.startsWith("http://") -> 80
                            url.startsWith("rtsps://") -> 322
                            else -> 554
                        }
                        val reachable = if (host.isNotBlank()) isTcpReachable(host, port, 2500) else true
                        Log.i("UniHomeC300", "Stream candidate [$proto] host=$host:$port reachable=$reachable")
                        if (reachable) {
                            return@runCatching XiaomiCameraStreamResult(
                                streamUrl = url,
                                protocol = if (url.startsWith("rtsp", true)) "RTSP" else "HLS",
                                stopSiid = siid,
                                stopAiid = stopAiid
                            )
                        } else {
                            // Stop unreachable stream and try next protocol (e.g. RTSP if HLS relay is blocked!)
                            runCatching {
                                miCloudRequest(
                                    session = session,
                                    server = server,
                                    path = "/miotspec/action",
                                    data = """{"params":{"did":"$did","siid":$siid,"aiid":$stopAiid,"in":[]}}"""
                                )
                            }
                            unreachableHostHint = "$host:$port"
                            lastError = "Сервер потока $host:$port недоступен (блокировка/таймаут)"
                        }
                    } else {
                        val code = root["result"]?.jsonObject?.get("code")?.jsonPrimitive?.intOrNull
                        val msg = root["message"]?.jsonPrimitive?.contentOrNull
                        lastError = "MIoT [$proto s=$siid]: code=$code ${msg.orEmpty()}"
                    }
                }.onFailure { err ->
                    lastError = err.message ?: lastError
                }
            }
            if (unreachableHostHint != null) {
                throw IllegalStateException(
                    "Сервер видео Xiaomi ($unreachableHostHint) недоступен в текущей сети. Включите VPN или добавьте домен в маршрутизацию роутера (или нажмите Mi Home)."
                )
            }
            throw IllegalStateException("Xiaomi C300 ($model): $lastError")
        }
    }

    private fun isTcpReachable(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            java.net.Socket().use { sock ->
                sock.connect(java.net.InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun stopCameraCloudStream(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        siid: Int,
        aiid: Int
    ) = withContext(Dispatchers.IO) {
        runCatching {
            miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/action",
                data = """{"params":{"did":"$did","siid":$siid,"aiid":$aiid,"in":[]}}"""
            )
        }
    }

    suspend fun fetchCameraState(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String
    ): Result<XiaomiCameraState> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = resolveCameraSpec(model)
            val resp = miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/prop/get",
                data = """{"params":[{"did":"$did","siid":${spec.controlSiid},"piid":${spec.onPiid}},{"did":"$did","siid":${spec.controlSiid},"piid":${spec.nightShotPiid}},{"did":"$did","siid":${spec.controlSiid},"piid":${spec.motionTrackingPiid}}]}"""
            )
            var isOn = true
            var nightShot = 0
            var tracking = false
            resp["result"]?.jsonArray?.forEach { el ->
                val obj = el.jsonObject
                val piid = obj["piid"]?.jsonPrimitive?.intOrNull ?: return@forEach
                val v = obj["value"]?.takeIf { it !is JsonNull }?.jsonPrimitive ?: return@forEach
                when (piid) {
                    spec.onPiid -> isOn = v.booleanOrNull ?: true
                    spec.nightShotPiid -> nightShot = v.intOrNull ?: 0
                    spec.motionTrackingPiid -> tracking = v.booleanOrNull ?: false
                }
            }
            XiaomiCameraState(isOn = isOn, nightShot = nightShot, motionTracking = tracking)
        }
    }

    suspend fun setCameraControlBool(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String,
        which: String,
        value: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = resolveCameraSpec(model)
            val piid = if (which == "tracking") spec.motionTrackingPiid else spec.onPiid
            miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/prop/set",
                data = """{"params":[{"did":"$did","siid":${spec.controlSiid},"piid":$piid,"value":$value}]}"""
            )
            Unit
        }
    }

    suspend fun setCameraNightShot(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String,
        mode: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = resolveCameraSpec(model)
            miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/prop/set",
                data = """{"params":[{"did":"$did","siid":${spec.controlSiid},"piid":${spec.nightShotPiid},"value":$mode}]}"""
            )
            Unit
        }
    }

    suspend fun calibrateCameraPtz(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = resolveCameraSpec(model)
            val aiid = spec.calibrateAiid ?: 1
            miCloudRequest(
                session = session,
                server = server,
                path = "/miotspec/action",
                data = """{"params":{"did":"$did","siid":${spec.controlSiid},"aiid":$aiid,"in":[]}}"""
            )
            Unit
        }
    }

    /**
     * Pan/Tilt motor step for Xiaomi PTZ cameras (e.g. C300 xiaomi.camera.c01a01).
     * Maps panX/tiltY -> Xiaomi operation code: 1=Left, 2=Right, 3=Up, 4=Down.
     */
    suspend fun moveCameraPtz(
        session: XiaomiAuthSession,
        server: String,
        did: String,
        model: String,
        panX: Float,
        tiltY: Float
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val op = when {
                kotlin.math.abs(panX) >= kotlin.math.abs(tiltY) -> if (panX < 0f) 1 else 2
                else -> if (tiltY > 0f) 3 else 4
            }
            val dirName = when (op) {
                1 -> "Влево"
                2 -> "Вправо"
                3 -> "Вверх"
                else -> "Вниз"
            }

            // Try standard Xiaomi camera RPC PTZ methods in order
            val rpcPayloads = listOf(
                "set_motor" to """{"id":1,"method":"set_motor","params":{"operation":$op}}""",
                "motor_move" to """{"id":1,"method":"motor_move","params":[$op]}""",
                "ptz_ctrl" to """{"id":1,"method":"ptz_ctrl","params":{"operation":$op}}"""
            )
            var lastResp = ""
            for ((methodName, payload) in rpcPayloads) {
                val res = runCatching {
                    miCloudRequest(
                        session = session,
                        server = server,
                        path = "/home/rpc/$did",
                        data = payload
                    )
                }
                res.onSuccess { obj ->
                    lastResp = obj.toString().take(240)
                    Log.i("UniHomePtz", "Xiaomi RPC [$methodName op=$op $model] -> $lastResp")
                    val code = obj["code"]?.jsonPrimitive?.intOrNull ?: -1
                    val err = obj["error"]
                    if (code == 0 && (err == null || err is JsonNull)) {
                        return@runCatching "Поворот: $dirName"
                    }
                }.onFailure { e ->
                    Log.w("UniHomePtz", "Xiaomi RPC [$methodName] failed: ${e.message}")
                    lastResp = e.message.orEmpty()
                }
            }
            throw IllegalStateException("PTZ ($dirName): $lastResp")
        }
    }

    private fun miCloudRequest(
        session: XiaomiAuthSession,
        server: String,
        path: String,
        data: String
    ): JsonObject {
        val baseHost = if (server == "cn" || server.isBlank()) "api.io.mi.com" else "$server.api.io.mi.com"
        val url = "https://$baseHost/app$path"

        val nonceBytes = buildXiaomiNonceBytes()
        val nonce = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)
        val signedNonce = signNonce(session.ssecurity, nonce)

        val params = linkedMapOf("data" to data)
        val rc4Signature = generateEncSignature(path, "POST", signedNonce, params)
        params["rc4_hash__"] = rc4Signature
        val encParams = params.mapValues { (_, v) -> encryptRc4(signedNonce, v) }.toMutableMap()
        encParams["signature"] = generateEncSignature(path, "POST", signedNonce, encParams)
        encParams["ssecurity"] = session.ssecurity
        encParams["_nonce"] = nonce

        val formBuilder = FormBody.Builder()
        encParams.forEach { (k, v) -> formBuilder.add(k, v) }

        val cookieHeader = buildString {
            append("userId=").append(session.userId)
            append("; serviceToken=").append(session.serviceToken)
            append("; yetAnotherServiceToken=").append(session.serviceToken)
            append("; locale=ru_RU; timezone=GMT+03:00; is_daylight=0; dst_offset=0; channel=MI_APP_STORE")
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Encoding", "identity")
            .header("x-xiaomi-protocal-flag-cli", "PROTOCAL-HTTP2")
            .header("MIOT-ENCRYPT-ALGORITHM", "ENCRYPT-RC4")
            .header("Cookie", cookieHeader)
            .post(formBuilder.build())
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Xiaomi [$server] HTTP ${resp.code}")
            }
            val decrypted = decryptRc4(signedNonce, raw)
            return json.parseToJsonElement(decrypted).jsonObject
        }
    }

    private fun signNonce(ssecurity: String, nonce: String): String {
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(Base64.decode(ssecurity, Base64.DEFAULT))
        sha.update(Base64.decode(nonce, Base64.DEFAULT))
        return Base64.encodeToString(sha.digest(), Base64.NO_WRAP)
    }

    private fun generateEncSignature(
        uri: String,
        method: String,
        signedNonce: String,
        params: Map<String, String>
    ): String {
        val parts = mutableListOf(method.uppercase(), uri.removePrefix("/app"))
        params.toSortedMap().forEach { (k, v) -> parts.add("$k=$v") }
        parts.add(signedNonce)
        val joined = parts.joinToString("&")
        val sha1 = MessageDigest.getInstance("SHA-1").digest(joined.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sha1, Base64.NO_WRAP)
    }

    private fun encryptRc4(signedNonce: String, plaintext: String): String {
        val key = Base64.decode(signedNonce, Base64.DEFAULT)
        val out = rc4Drop1024(key, plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decryptRc4(signedNonce: String, b64Cipher: String): String {
        val key = Base64.decode(signedNonce, Base64.DEFAULT)
        val cipher = Base64.decode(b64Cipher.trim(), Base64.DEFAULT)
        return String(rc4Drop1024(key, cipher), Charsets.UTF_8)
    }

    private fun parseMiJson(raw: String): JsonObject {
        val clean = raw.removePrefix("&&&START&&&").trim()
        return json.parseToJsonElement(clean).jsonObject
    }

    private fun md5Upper(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    private fun defaultHomeForXiaomi(@Suppress("UNUSED_PARAMETER") name: String, @Suppress("UNUSED_PARAMETER") model: String): String =
        "Мой дом"

    private fun mapXiaomiCategory(model: String, name: String): DeviceCategory {
        val m = model.lowercase()
        val n = name.lowercase()
        return when {
            m.contains("camera") || n.contains("камер") -> DeviceCategory.CAMERA
            m.contains("lock") || n.contains("lock") || n.contains("замок") -> DeviceCategory.DOOR_LOCK
            m.contains("plug") || n.contains("розетк") -> DeviceCategory.SOCKET
            m.contains("vacuum") || n.contains("пылесос") -> DeviceCategory.VACUUM
            m.contains("gateway") || n.contains("шлюз") || n.contains("hub") -> DeviceCategory.HUB
            m.contains("switch") || n.contains("кнопка") -> DeviceCategory.SWITCH
            m.contains("mosquito") || n.contains("mosquito") -> DeviceCategory.REPELLER
            else -> DeviceCategory.OTHER
        }
    }
}

/**
 * Pure JVM-testable parser for Xiaomi Smart Door Lock (E30 / `loock.lock.*`) Mi Cloud
 * `keyid_*` settings and `event 2.1020` unlock logs.
 */
object XiaomiLockHistoryParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val keyIdRegex = Regex("""^keyid_(\d+)_""")
    private val trailingActionRegex = Regex(
        """\s+(used\s+fingerprint|used\s+password|used\s+nfc|used\s+bluetooth|used\s+face|used\s+key|dual\s+verification).*$""",
        RegexOption.IGNORE_CASE
    )

    fun parseKeyIdNames(settingsObj: JsonObject): Map<Int, String> {
        val result = mutableMapOf<Int, String>()
        for ((k, v) in settingsObj) {
            val m = keyIdRegex.find(k) ?: continue
            val keyId = m.groupValues[1].toIntOrNull() ?: continue
            val rawText = v.jsonPrimitive.contentOrNull?.trim().orEmpty()
            if (rawText.isBlank()) continue
            val clean = cleanPersonName(rawText)
            if (clean.isNotBlank()) {
                result[keyId] = clean
            }
        }
        return result
    }

    private fun cleanPersonName(raw: String): String {
        val stripped = raw.replace(trailingActionRegex, "").trim()
        return when {
            stripped.equals("Device owner", ignoreCase = true) -> "Владелец"
            stripped.startsWith("Vistor", ignoreCase = true) ->
                "Гость" + stripped.removePrefix("Vistor").removePrefix("vistor")
            stripped.startsWith("Visitor", ignoreCase = true) ->
                "Гость" + stripped.removePrefix("Visitor").removePrefix("visitor")
            else -> stripped
        }.trim()
    }

    fun mapUnlockMethod(methodCode: Int?): String = when (methodCode) {
        0 -> "Bluetooth"
        1 -> "Пароль"
        2 -> "Отпечаток пальца"
        3 -> "NFC"
        4 -> "Лицо"
        5 -> "Ключ"
        6 -> "Временный пароль"
        7 -> "Одноразовый пароль"
        8 -> "Двойная проверка"
        9 -> "Одноразовый пароль"
        10 -> "Периодический пароль"
        12 -> "Под принуждением (ТРЕВОГА!)"
        14 -> "Изнутри"
        else -> "Ключ"
    }

    /**
     * Extracts the last `maxEntries` chronological outdoor unlocks (matching Mi Home Door Lock Log 1-to-1),
     * collapsing only accidental duplicate taps by the same person within 120 seconds.
     */
    fun parseRecentLockEntries(
        eventsArr: JsonArray,
        keyNames: Map<Int, String>,
        maxEntries: Int = 3
    ): List<LockEntryEvent> {
        val allEntries = mutableListOf<LockEntryEvent>()
        for (el in eventsArr) {
            val evObj = el as? JsonObject ?: continue
            val fallbackTime = evObj["time"]?.jsonPrimitive?.longOrNull ?: 0L
            val valStr = evObj["value"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val piidArr = runCatching { json.parseToJsonElement(valStr).jsonArray }.getOrNull() ?: continue
            val byPiid = mutableMapOf<Int, Long>()
            for (pEl in piidArr) {
                val po = pEl as? JsonObject ?: continue
                val piid = po["piid"]?.jsonPrimitive?.intOrNull ?: continue
                val pv = po["value"]?.jsonPrimitive?.longOrNull ?: continue
                byPiid[piid] = pv
            }
            val position = byPiid[1]?.toInt()
            val method = byPiid[2]?.toInt()
            val action = byPiid[3]?.toInt()
            val keyId = byPiid[4]?.toInt() ?: 0
            val tsSec = (byPiid[5] ?: fallbackTime).takeIf { it > 1_500_000_000L } ?: continue

            // Action 2 = unlock; require outdoor entry (position != 1 indoor) and a real user keyId > 0
            if (action != 2 || position == 1 || keyId <= 0) continue

            val personName = keyNames[keyId]?.takeIf { it.isNotBlank() } ?: "Ключ #$keyId"
            allEntries.add(
                LockEntryEvent(
                    personName = personName,
                    methodLabel = mapUnlockMethod(method),
                    timestampSec = tsSec,
                    keyId = keyId
                )
            )
        }

        val sorted = allEntries.sortedByDescending { it.timestampSec }
        val result = mutableListOf<LockEntryEvent>()
        for (entry in sorted) {
            val prev = result.lastOrNull()
            val isSameBurst = prev != null &&
                prev.personName.equals(entry.personName, ignoreCase = true) &&
                kotlin.math.abs(prev.timestampSec - entry.timestampSec) <= 120L
            if (!isSameBurst) {
                result.add(entry)
                if (result.size >= maxEntries) break
            }
        }
        return result
    }
}
