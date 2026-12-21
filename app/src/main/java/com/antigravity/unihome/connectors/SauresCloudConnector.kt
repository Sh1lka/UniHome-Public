package com.antigravity.unihome.connectors

import android.util.Log
import com.antigravity.unihome.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Pure, JVM-testable parser for SAURES Cloud API v1.0 responses (`object/meters`).
 */
object SauresParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseReadoutDtSec(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        // Handle epoch seconds directly if server returns numeric timestamp
        trimmed.toLongOrNull()?.let { if (it > 1_500_000_000L) return it }
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "dd.MM.yyyy HH:mm:ss",
            "dd.MM.yyyy HH:mm"
        )
        for (pattern in patterns) {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                if (!pattern.contains("XXX") && !pattern.contains("'Z'")) {
                    timeZone = TimeZone.getTimeZone("Europe/Moscow")
                } else if (pattern.contains("'Z'")) {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
            }
            val parsed = runCatching { sdf.parse(trimmed)?.time }.getOrNull()
            if (parsed != null && parsed > 1_500_000_000_000L) {
                return parsed / 1000L
            }
        }
        return null
    }

    fun formatReading(vals: List<Double>, unit: String): String {
        if (vals.isEmpty()) return ""
        val cleanUnit = unit.trim().ifBlank { "кВт·ч" }
        fun fmt(v: Double): String =
            if (v % 1.0 == 0.0) v.toLong().toString() else String.format(Locale.US, "%.2f", v)

        return when (vals.size) {
            1 -> "${fmt(vals[0])} $cleanUnit"
            else -> {
                val tariffs = vals.mapIndexed { idx, v -> "Т${idx + 1}: ${fmt(v)}" }.joinToString(" • ")
                val sum = vals.sum()
                "$tariffs ($cleanUnit, всего ${fmt(sum)})"
            }
        }
    }

    fun parseObjectMetersJson(rawJson: String, objectLabel: String): List<UnifiedDevice> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"]?.takeIf { it !is JsonNull }?.jsonObject ?: return emptyList()
        val sensors = data["sensors"]?.jsonArray ?: return emptyList()
        val home = HomeLocation.fromRawHomeName(objectLabel, Ecosystem.SAURES)
        val result = mutableListOf<UnifiedDevice>()

        for (sEl in sensors) {
            val sensor = sEl.jsonObject
            val sn = sensor["sn"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val battery = sensor["bat"]?.jsonPrimitive?.intOrNull
                ?: sensor["battery"]?.jsonPrimitive?.intOrNull
            val readoutDt = sensor["readout_dt"]?.jsonPrimitive?.contentOrNull
                ?: sensor["last_connection"]?.jsonPrimitive?.contentOrNull
            val lastUpdatedSec = parseReadoutDtSec(readoutDt)
            val sensorOnline = sensor["online"]?.jsonPrimitive?.booleanOrNull
                ?: (lastUpdatedSec != null && (System.currentTimeMillis() / 1000L - lastUpdatedSec) < 7L * 86400L)
                ?: true

            val meters = sensor["meters"]?.jsonArray ?: continue
            for (mEl in meters) {
                val meter = mEl.jsonObject
                val meterId = meter["meter_id"]?.jsonPrimitive?.contentOrNull
                    ?: meter["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val typeObj = meter["type"]?.takeIf { it !is JsonNull }?.jsonObject
                val typeName = typeObj?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                val typeNum = typeObj?.get("number")?.jsonPrimitive?.intOrNull ?: 0
                val rawMeterName = meter["meter_name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val displayName = rawMeterName.ifBlank { typeName.ifBlank { "Счётчик #$meterId" } }
                val unit = meter["unit"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank {
                    when {
                        typeName.contains("электр", true) || typeNum == 8 -> "кВт·ч"
                        typeName.contains("вод", true) || typeName.contains("газ", true) -> "м³"
                        typeName.contains("тепл", true) -> "Гкал"
                        else -> ""
                    }
                }
                val vals = meter["vals"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.doubleOrNull }
                    .orEmpty()
                val stateName = meter["state"]?.takeIf { it !is JsonNull }?.jsonObject
                    ?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()

                val readingStr = formatReading(vals, unit)
                val statusParts = mutableListOf<String>()
                if (readingStr.isNotBlank()) statusParts.add(readingStr)
                if (stateName.isNotBlank() && !stateName.equals("ok", true) && !stateName.equals("норма", true)) {
                    statusParts.add(stateName)
                }
                if (statusParts.isEmpty()) statusParts.add(if (sensorOnline) "Онлайн" else "Не в сети")

                // Use `m<meterId>` as externalId so DeviceMerger automatically merges it with
                // Yandex Smart Home SAURES skill (`external_id = "m10001"`)!
                val extId = if (meterId.startsWith("m", ignoreCase = true)) meterId else "m$meterId"
                val room = when {
                    displayName.contains("ванн", true) || displayName.contains("вод", true) -> "Ванная"
                    displayName.contains("кухн", true) -> "Кухня"
                    displayName.contains("туалет", true) -> "Туалет"
                    else -> "Коридор"
                }

                result.add(
                    UnifiedDevice(
                        uid = "saures_$extId",
                        name = displayName,
                        home = home,
                        room = room,
                        category = DeviceCategory.SENSOR,
                        primarySource = Ecosystem.SAURES,
                        linkedSources = listOf(
                            DeviceSourceBinding(
                                ecosystem = Ecosystem.SAURES,
                                externalId = extId,
                                rawName = displayName,
                                model = typeName.ifBlank { "SAURES" },
                                extraParams = buildMap {
                                    put("meter_id", meterId)
                                    if (sn.isNotBlank()) put("controller_sn", sn)
                                }
                            )
                        ),
                        isOnline = sensorOnline,
                        battery = battery,
                        lastUpdatedSec = lastUpdatedSec,
                        statusText = statusParts.joinToString(" • "),
                        canToggle = false
                    )
                )
            }
        }
        return result
    }
}

/**
 * Official SAURES Cloud API v1.0 connector (`https://api.saures.ru/1.0/`).
 * Authenticates via email + password to obtain a session `sid` (cached locally),
 * fetches all user objects and live meter readings (electricity kWh / T1-T3, water, battery, readout_dt).
 */
class SauresCloudConnector {
    companion object {
        private const val TAG = "UniHomeSaures"
        private const val BASE_URL = "https://api.saures.ru/1.0"
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun fetchDevices(
        email: String,
        password: String,
        cachedSid: String,
        onSidUpdated: (String) -> Unit
    ): Result<List<UnifiedDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            require(email.isNotBlank() && password.isNotBlank()) { "Введите email и пароль SAURES" }

            var activeSid = cachedSid.trim()
            var objectsJson: JsonObject? = null

            if (activeSid.isNotBlank()) {
                val probe = runCatching { fetchUserObjectsRaw(activeSid) }.getOrNull()
                if (probe != null && probe["status"]?.jsonPrimitive?.contentOrNull == "ok") {
                    objectsJson = probe
                    safeLog("Reused cached SAURES sid")
                }
            }

            if (objectsJson == null) {
                activeSid = login(email.trim(), password)
                onSidUpdated(activeSid)
                objectsJson = fetchUserObjectsRaw(activeSid)
                if (objectsJson["status"]?.jsonPrimitive?.contentOrNull != "ok") {
                    val err = extractSauresError(objectsJson)
                    throw IllegalStateException("SAURES objects: $err")
                }
            }

            val objectsArr = objectsJson["data"]?.takeIf { it !is JsonNull }?.jsonObject
                ?.get("objects")?.jsonArray ?: JsonArray(emptyList())

            val allDevices = mutableListOf<UnifiedDevice>()
            for (objEl in objectsArr) {
                val obj = objEl.jsonObject
                val objId = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val label = listOfNotNull(
                    obj["label"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    obj["street"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    obj["house"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ).joinToString(" ").ifBlank { "Мой дом" }

                val metersRaw = fetchObjectMetersRaw(activeSid, objId)
                val parsed = SauresParser.parseObjectMetersJson(metersRaw, label)
                safeLog("SAURES object [$label] (id=$objId) -> ${parsed.size} meter(s)")
                parsed.forEach { dev ->
                    safeLog("SauresMeter [${dev.name}] ext=${dev.linkedSources.firstOrNull()?.externalId} status=${dev.statusText} batt=${dev.battery} upd=${dev.lastUpdatedSec}")
                }
                allDevices.addAll(parsed)
            }
            allDevices
        }
    }

    private fun login(email: String, password: String): String {
        val form = FormBody.Builder()
            .add("email", email)
            .add("password", password)
            .build()
        val req = Request.Builder()
            .url("$BASE_URL/login")
            .post(form)
            .build()
        client.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("SAURES login HTTP ${resp.code}")
            }
            val root = json.parseToJsonElement(txt).jsonObject
            if (root["status"]?.jsonPrimitive?.contentOrNull != "ok") {
                throw IllegalStateException("SAURES вход: ${extractSauresError(root)}")
            }
            val sid = root["data"]?.jsonObject?.get("sid")?.jsonPrimitive?.contentOrNull
                ?: throw IllegalStateException("SAURES не вернул sid")
            safeLog("SAURES login OK")
            return sid
        }
    }

    private fun fetchUserObjectsRaw(sid: String): JsonObject {
        val req = Request.Builder()
            .url("$BASE_URL/user/objects?sid=$sid")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("SAURES objects HTTP ${resp.code}")
            }
            return json.parseToJsonElement(txt).jsonObject
        }
    }

    private fun fetchObjectMetersRaw(sid: String, objectId: String): String {
        val req = Request.Builder()
            .url("$BASE_URL/object/meters?sid=$sid&id=$objectId")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("SAURES meters HTTP ${resp.code}")
            }
            return txt
        }
    }

    private fun extractSauresError(root: JsonObject): String {
        val errors = root["errors"]?.takeIf { it !is JsonNull }?.jsonArray
        if (errors != null && errors.isNotEmpty()) {
            val first = errors.first().jsonObject
            val msg = first["msg"]?.jsonPrimitive?.contentOrNull
                ?: first["message"]?.jsonPrimitive?.contentOrNull
                ?: first["name"]?.jsonPrimitive?.contentOrNull
            if (!msg.isNullOrBlank()) return msg
        }
        return root["message"]?.jsonPrimitive?.contentOrNull ?: "Ошибка авторизации"
    }

    private fun safeLog(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
