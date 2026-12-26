package com.antigravity.unihome.connectors

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.antigravity.unihome.data.DeviceMerger
import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.LockEntryEvent
import com.antigravity.unihome.model.UnifiedDevice
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class DiscoveredBleGateway(
    val name: String,
    val baseUrl: String,
    val configured: Boolean = false,
    val matchingLockPackets: Long = 0L
)

data class BleGatewayHealth(
    val ok: Boolean,
    val service: String,
    val version: String,
    val paired: Boolean,
    val configured: Boolean,
    val pairingOpen: Boolean,
    val bluetoothEnabled: Boolean,
    val scannerActive: Boolean,
    val packetsSeen: Long,
    val matchingLockPackets: Long
)

data class BleGatewayEvent(
    val type: String,
    val summary: String,
    val timestampSec: Long,
    val alarmText: String = ""
)

data class BleGatewayLockSnapshot(
    val configured: Boolean,
    val maskedMac: String = "",
    val lockDid: String = "",
    val lockModel: String = "",
    val lockName: String = "",
    val keyNamesCount: Int = 0,
    val bluetoothEnabled: Boolean = false,
    val scannerActive: Boolean = false,
    val packetsSeen: Long = 0L,
    val packetsFromLock: Long = 0L,
    val packetsDecrypted: Long = 0L,
    val decryptErrors: Long = 0L,
    val batteryPercent: Int? = null,
    val lockState: String = "",
    val doorState: String = "",
    val isAjar: Boolean = false,
    val rssi: Int = 0,
    val lastSeenSec: Long = 0L,
    val activeAlarm: String = "",
    val activeAlarmSec: Long = 0L,
    val lastPollResult: String = "",
    val lastDecryptErrDiag: String = "",
    val recentOutdoorEntries: List<LockEntryEvent> = emptyList(),
    val recentEvents: List<BleGatewayEvent> = emptyList()
)

/**
 * Pure JVM-testable URL normalizer, JSON parser, and lock-state merger for the local LAN
 * Xiaomi E30 BLE Gateway (e.g., Honor 10 running E30BleGateway on port 8788).
 */
object BleLockGatewayParser {
    const val DEFAULT_PORT = 8788
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
        val scheme = withScheme.substringBefore("://")
        val afterScheme = withScheme.substringAfter("://")
        val hostPort = afterScheme.substringBefore("/")
        return if (hostPort.contains(":")) {
            "$scheme://$hostPort"
        } else {
            "$scheme://$hostPort:$DEFAULT_PORT"
        }
    }

    fun parseHealth(rawJson: String): BleGatewayHealth? = runCatching {
        val o = json.parseToJsonElement(rawJson).jsonObject
        BleGatewayHealth(
            ok = o["ok"]?.jsonPrimitive?.booleanOrNull ?: false,
            service = o["service"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            version = o["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            paired = o["paired"]?.jsonPrimitive?.booleanOrNull ?: false,
            configured = o["configured"]?.jsonPrimitive?.booleanOrNull ?: false,
            pairingOpen = o["pairingOpen"]?.jsonPrimitive?.booleanOrNull ?: false,
            bluetoothEnabled = o["bluetoothEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
            scannerActive = o["scannerActive"]?.jsonPrimitive?.booleanOrNull ?: false,
            packetsSeen = o["packetsSeen"]?.jsonPrimitive?.longOrNull ?: 0L,
            matchingLockPackets = o["matchingLockPackets"]?.jsonPrimitive?.longOrNull ?: 0L
        )
    }.getOrNull()

    fun parseStatus(rawJson: String): BleGatewayLockSnapshot? = runCatching {
        val o = json.parseToJsonElement(rawJson).jsonObject
        val batt = o["batteryPercent"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..100 }

        val entries = mutableListOf<LockEntryEvent>()
        val entriesArr = o["recentOutdoorEntries"] as? JsonArray
        entriesArr?.forEach { el ->
            val e = el as? JsonObject ?: return@forEach
            val ts = e["timestampSec"]?.jsonPrimitive?.longOrNull ?: 0L
            if (ts <= 1_500_000_000L) return@forEach
            entries.add(
                LockEntryEvent(
                    personName = e["personName"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Пользователь" } ?: "Пользователь",
                    methodLabel = e["methodLabel"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Ключ" } ?: "Ключ",
                    timestampSec = ts,
                    keyId = e["keyId"]?.jsonPrimitive?.intOrNull ?: 0
                )
            )
        }

        val events = mutableListOf<BleGatewayEvent>()
        val evArr = o["recentEvents"] as? JsonArray
        evArr?.forEach { el ->
            val e = el as? JsonObject ?: return@forEach
            val ts = e["timestampSec"]?.jsonPrimitive?.longOrNull ?: 0L
            val summary = e["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (summary.isBlank()) return@forEach
            events.add(
                BleGatewayEvent(
                    type = e["type"]?.jsonPrimitive?.contentOrNull ?: "event",
                    summary = summary,
                    timestampSec = ts,
                    alarmText = e["alarmText"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            )
        }

        BleGatewayLockSnapshot(
            configured = o["configured"]?.jsonPrimitive?.booleanOrNull ?: false,
            maskedMac = o["maskedMac"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            lockDid = o["lockDid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            lockModel = o["lockModel"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            lockName = o["lockName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            keyNamesCount = o["keyNamesCount"]?.jsonPrimitive?.intOrNull ?: 0,
            bluetoothEnabled = o["bluetoothEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
            scannerActive = o["scannerActive"]?.jsonPrimitive?.booleanOrNull ?: false,
            packetsSeen = o["packetsSeen"]?.jsonPrimitive?.longOrNull ?: 0L,
            packetsFromLock = o["packetsFromLock"]?.jsonPrimitive?.longOrNull ?: 0L,
            packetsDecrypted = o["packetsDecrypted"]?.jsonPrimitive?.longOrNull ?: 0L,
            decryptErrors = o["decryptErrors"]?.jsonPrimitive?.longOrNull ?: 0L,
            batteryPercent = batt,
            lockState = o["lockState"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            doorState = o["doorState"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            isAjar = o["isAjar"]?.jsonPrimitive?.booleanOrNull ?: false,
            rssi = o["rssi"]?.jsonPrimitive?.intOrNull ?: 0,
            lastSeenSec = o["lastSeenSec"]?.jsonPrimitive?.longOrNull ?: 0L,
            activeAlarm = o["activeAlarm"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            activeAlarmSec = o["activeAlarmSec"]?.jsonPrimitive?.longOrNull ?: 0L,
            lastPollResult = o["lastPollResult"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            lastDecryptErrDiag = o["lastDecryptErrDiag"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            recentOutdoorEntries = entries,
            recentEvents = events
        )
    }.getOrNull()

    fun mergeEntries(
        gatewayEntries: List<LockEntryEvent>,
        cloudEntries: List<LockEntryEvent>,
        maxEntries: Int = 3
    ): List<LockEntryEvent> {
        val sorted = (gatewayEntries + cloudEntries)
            .filter { it.timestampSec > 1_500_000_000L }
            .sortedByDescending { it.timestampSec }
        val merged = mutableListOf<LockEntryEvent>()
        for (entry in sorted) {
            val prev = merged.lastOrNull()
            val isSameBurst = prev != null &&
                prev.personName.equals(entry.personName, ignoreCase = true) &&
                kotlin.math.abs(prev.timestampSec - entry.timestampSec) <= 120L
            if (!isSameBurst) {
                merged.add(entry)
                if (merged.size >= maxEntries) break
            }
        }
        return merged
    }

    fun mergeGatewayIntoLockDevice(
        device: UnifiedDevice,
        snap: BleGatewayLockSnapshot
    ): UnifiedDevice {
        if (device.category != DeviceCategory.DOOR_LOCK || !snap.configured) return device

        val batt = snap.batteryPercent ?: device.battery
        val mergedEntries = mergeEntries(snap.recentOutdoorEntries, device.recentLockEntries, maxEntries = 3)
        val alarm = snap.activeAlarm.trim().takeIf { it.isNotBlank() }
        val stateLabel = when {
            snap.isAjar -> "Дверь приоткрыта"
            snap.lockState.isNotBlank() -> snap.lockState
            snap.doorState.isNotBlank() -> snap.doorState
            else -> device.statusText.substringBefore(" • ").ifBlank { "Bluetooth замок" }
        }
        val statusText = buildString {
            if (alarm != null) append("⚠ $alarm") else append(stateLabel)
            batt?.let { append(" • 🔋$it%") }
            append(" [Шлюз]")
        }
        val lastTs = listOfNotNull(
            snap.lastSeenSec.takeIf { it > 1_500_000_000L },
            mergedEntries.firstOrNull()?.timestampSec,
            device.lastUpdatedSec
        ).maxOrNull()

        return device.copy(
            isOnline = snap.scannerActive || snap.packetsFromLock > 0L || device.isOnline,
            battery = batt,
            statusText = statusText,
            faultMessage = alarm,
            recentLockEntries = mergedEntries,
            lastUpdatedSec = lastTs
        )
    }
}

class BleLockGatewayConnector {
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun discoverLocalGateways(
        context: Context,
        durationMs: Long = 2800L
    ): List<DiscoveredBleGateway> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, DiscoveredBleGateway>()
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
                            if (host.isBlank() || host.contains(":")) return
                            val port = if (info.port in 1..65535) info.port else BleLockGatewayParser.DEFAULT_PORT
                            val baseUrl = "http://$host:$port"
                            found[baseUrl] = DiscoveredBleGateway(
                                name = info.serviceName.orEmpty().ifBlank { "BLE-шлюз замка" },
                                baseUrl = baseUrl
                            )
                        }
                    })
                }
            }
        }

        try {
            nsd.discoverServices("_unihome-blegw._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            delay(durationMs)
        } catch (_: Throwable) {
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }

        found.values.map { gw ->
            val health = fetchHealth(gw.baseUrl).getOrNull()
            if (health != null) {
                gw.copy(configured = health.configured, matchingLockPackets = health.matchingLockPackets)
            } else gw
        }
    }

    suspend fun fetchHealth(rawBaseUrl: String): Result<BleGatewayHealth> = withContext(Dispatchers.IO) {
        runCatching {
            val base = BleLockGatewayParser.normalizeBaseUrl(rawBaseUrl)
            require(base.isNotBlank()) { "Укажите адрес BLE-шлюза" }
            val req = Request.Builder().url("$base/api/v1/health").get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Шлюз ответил HTTP ${resp.code}")
                }
                BleLockGatewayParser.parseHealth(body)
                    ?: throw IllegalStateException("Некорректный ответ health от шлюза")
            }
        }
    }

    suspend fun pairWithPin(rawBaseUrl: String, pin: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = BleLockGatewayParser.normalizeBaseUrl(rawBaseUrl)
            val cleanPin = pin.trim()
            require(base.isNotBlank()) { "Укажите IP-адрес BLE-шлюза" }
            require(cleanPin.length == 6 && cleanPin.all { it.isDigit() }) { "Введите 6-значный PIN с экрана шлюза" }

            val payload = buildJsonObject { put("pin", cleanPin) }.toString()
            val req = Request.Builder()
                .url("$base/api/v1/pair")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
                    val msg = when (err) {
                        "pairing_closed" -> "Нажмите «Открыть привязку» на экране шлюза"
                        "invalid_pin" -> "Неверный 6-значный PIN-код"
                        else -> "Ошибка привязки (HTTP ${resp.code})"
                    }
                    throw IllegalStateException(msg)
                }
                val token = json.parseToJsonElement(body).jsonObject["token"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                require(token.length >= 32) { "Шлюз не вернул токен авторизации" }
                token
            }
        }
    }

    suspend fun provisionLockKeys(
        rawBaseUrl: String,
        token: String,
        mac: String,
        did: String,
        model: String,
        name: String,
        beaconKey: String,
        altBeaconKey: String = "",
        keyNames: Map<Int, String>,
        initialBattery: Int?,
        initialLockState: String?
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val base = BleLockGatewayParser.normalizeBaseUrl(rawBaseUrl)
            require(base.isNotBlank() && token.isNotBlank()) { "Сначала привяжите BLE-шлюз по PIN" }
            require(mac.replace(":", "").length == 12) { "У замка отсутствует MAC-адрес" }
            require(beaconKey.trim().length == 32) { "Не получен beaconKey от Mi Cloud" }

            val knObj = buildJsonObject {
                keyNames.forEach { (id, person) ->
                    if (person.isNotBlank()) put(id.toString(), person.trim())
                }
            }
            val bodyJson = buildJsonObject {
                put("mac", mac.trim())
                put("did", did.trim())
                put("model", model.trim())
                put("name", name.trim())
                put("beaconKey", beaconKey.trim())
                if (altBeaconKey.trim().length == 32) put("altBeaconKey", altBeaconKey.trim())
                put("keyNames", knObj)
                if (initialBattery != null && initialBattery in 0..100) put("initialBattery", initialBattery)
                if (!initialLockState.isNullOrBlank()) put("initialLockState", initialLockState)
            }.toString()

            val req = Request.Builder()
                .url("$base/api/v1/provision")
                .header("Authorization", "Bearer $token")
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Передача ключей не удалась (HTTP ${resp.code})")
                }
                json.parseToJsonElement(body).jsonObject["keyNamesCount"]?.jsonPrimitive?.intOrNull ?: keyNames.size
            }
        }
    }

    suspend fun fetchLockStatus(rawBaseUrl: String, token: String): Result<BleGatewayLockSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = BleLockGatewayParser.normalizeBaseUrl(rawBaseUrl)
                require(base.isNotBlank() && token.isNotBlank()) { "BLE-шлюз не настроен" }
                val req = Request.Builder()
                    .url("$base/api/v1/lock/status")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    BleLockGatewayParser.parseStatus(body)
                        ?: throw IllegalStateException("Некорректный статус от шлюза")
                }
            }
        }

    suspend fun requestActiveBatteryPoll(rawBaseUrl: String, token: String): Result<BleGatewayLockSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = BleLockGatewayParser.normalizeBaseUrl(rawBaseUrl)
                require(base.isNotBlank() && token.isNotBlank()) { "BLE-шлюз не настроен" }
                val pollHttp = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build()
                val req = Request.Builder()
                    .url("$base/api/v1/lock/poll")
                    .header("Authorization", "Bearer $token")
                    .post("{}".toRequestBody(jsonMediaType))
                    .build()
                pollHttp.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    BleLockGatewayParser.parseStatus(body)
                        ?: throw IllegalStateException("Некорректный ответ опроса шлюза")
                }
            }
        }
}
