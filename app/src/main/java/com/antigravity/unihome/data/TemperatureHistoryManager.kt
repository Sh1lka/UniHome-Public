package com.antigravity.unihome.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

@Serializable
data class TemperaturePoint(
    val timestampMs: Long,
    val tempC: Double
)

data class TemperatureChartState(
    val deviceUid: String,
    val deviceName: String,
    val isLoading: Boolean = false,
    val points: List<TemperaturePoint> = emptyList(),
    val sourceLabel: String = "",
    val errorMessage: String? = null
)

object TemperatureHistoryLogic {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val RETENTION_MS = 48L * 3_600_000L
    private const val MIN_SAMPLE_INTERVAL_MS = 5L * 60_000L
    private const val MIN_TEMP_DELTA = 0.05

    /**
     * Decodes Tuya `va_temperature` (scale=1, tenths of °C) including negative values sent either as:
     *  - standard signed integers (`-15` -> `-1.5°C`, `4` -> `0.4°C`),
     *  - 16-bit unsigned two's complement rollover (`65531` -> `-0.5°C`, common on TH06 / TuyaMCU),
     *  - 32-bit unsigned two's complement rollover (`4294967291` -> `-0.5°C`).
     */
    fun decodeTuyaVaTemperature(raw: Double): Double {
        val signed = when {
            raw in 32768.0..65535.0 -> raw - 65536.0
            raw in 2147483648.0..4294967295.0 -> raw - 4294967296.0
            else -> raw
        }
        return signed / 10.0
    }

    fun startOfTodayMs(nowMs: Long = System.currentTimeMillis(), zoneId: ZoneId = ZoneId.systemDefault()): Long {
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val midnight = ZonedDateTime.of(zdt.year, zdt.monthValue, zdt.dayOfMonth, 0, 0, 0, 0, zoneId)
        return midnight.toInstant().toEpochMilli()
    }

    fun recordSample(
        existing: List<TemperaturePoint>,
        nowMs: Long,
        tempC: Double
    ): List<TemperaturePoint> {
        val cutoff = nowMs - RETENTION_MS
        val kept = existing.filter { it.timestampMs >= cutoff }.sortedBy { it.timestampMs }.toMutableList()
        val last = kept.lastOrNull()
        if (last == null || abs(last.tempC - tempC) >= MIN_TEMP_DELTA || (nowMs - last.timestampMs) >= MIN_SAMPLE_INTERVAL_MS) {
            kept.add(TemperaturePoint(nowMs, tempC))
        }
        return if (kept.size > 400) kept.takeLast(400) else kept
    }

    fun mergeAndFilterToday(
        cloudPoints: List<TemperaturePoint>,
        localPoints: List<TemperaturePoint>,
        currentTemp: Double?,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<TemperaturePoint> {
        val start = startOfTodayMs(nowMs, zoneId)
        val combined = buildList {
            addAll(cloudPoints)
            addAll(localPoints)
            if (currentTemp != null) {
                add(TemperaturePoint(nowMs, currentTemp))
            }
        }
            .filter { it.timestampMs in start..(nowMs + 60_000L) }
            .sortedBy { it.timestampMs }

        if (combined.isEmpty()) return emptyList()
        val deduped = mutableListOf<TemperaturePoint>()
        for (pt in combined) {
            val prev = deduped.lastOrNull()
            if (prev == null || abs(pt.timestampMs - prev.timestampMs) >= 60_000L || abs(pt.tempC - prev.tempC) >= 0.05) {
                deduped.add(pt)
            } else {
                deduped[deduped.lastIndex] = pt
            }
        }
        return deduped
    }

    /**
     * Parses Tuya cloud `report-logs` / `logs` responses (supports both `result.logs` and `result.list`).
     * Scales `va_temperature` / `wsdcg` tenths-of-degree integers automatically (`4` -> `0.4°C`, `235` -> `23.5°C`).
     */
    fun parseTuyaReportLogs(rawJson: String, scaleTenths: Boolean = true): List<TemperaturePoint> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val result = root["result"] ?: return emptyList()
        val array = when (result) {
            is JsonArray -> result
            is JsonObject -> result["logs"]?.jsonArray
                ?: result["list"]?.jsonArray
                ?: result["data"]?.jsonArray
                ?: result["records"]?.jsonArray
                ?: return emptyList()
            else -> return emptyList()
        }
        val out = mutableListOf<TemperaturePoint>()
        for (el in array) {
            val obj = el as? JsonObject ?: continue
            val code = obj["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (code.isNotBlank() && code != "va_temperature" && code != "temp_current" && code != "temperature") {
                continue
            }
            val rawTime = obj["event_time"]?.jsonPrimitive?.longOrNull
                ?: obj["time"]?.jsonPrimitive?.longOrNull
                ?: obj["timestamp"]?.jsonPrimitive?.longOrNull
                ?: continue
            val tsMs = if (rawTime < 10_000_000_000L) rawTime * 1000L else rawTime
            val rawVal = obj["value"]?.jsonPrimitive?.doubleOrNull
                ?: obj["value"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: continue
            val tempC = when {
                scaleTenths && (code == "va_temperature" || code.isBlank() || abs(rawVal) > 60.0) -> decodeTuyaVaTemperature(rawVal)
                abs(rawVal) > 80.0 -> decodeTuyaVaTemperature(rawVal)
                else -> rawVal
            }
            if (tempC in -60.0..90.0) {
                out.add(TemperaturePoint(tsMs, tempC))
            }
        }
        return out.sortedBy { it.timestampMs }
    }

    /**
     * Parses Yandex Quasar `/m/v3/user/devices/{id}/properties/temperature/history/graph` JSON responses.
     */
    fun parseYandexHistoryGraph(rawJson: String): List<TemperaturePoint> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val graphData = root["history"]?.jsonObject?.get("graph_data")?.jsonArray
            ?: root["graph_data"]?.jsonArray
            ?: root["history"]?.jsonObject?.get("points")?.jsonArray
            ?: root["points"]?.jsonArray
            ?: root["data"]?.jsonArray
            ?: return emptyList()

        val out = mutableListOf<TemperaturePoint>()
        for (el in graphData) {
            val obj = el as? JsonObject ?: continue
            val tsRaw = obj["timestamp"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: obj["time"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: obj["ts"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: continue
            val tsMs = if (tsRaw < 10_000_000_000L) tsRaw * 1000L else tsRaw
            val value = obj["value"]?.jsonPrimitive?.doubleOrNull
                ?: obj["avg"]?.jsonPrimitive?.doubleOrNull
                ?: continue
            if (value in -60.0..90.0) {
                out.add(TemperaturePoint(tsMs, value))
            }
        }
        return out.sortedBy { it.timestampMs }
    }
}

@Serializable
data class PowerPoint(
    val timestampMs: Long,
    val watts: Double
)

data class PowerChartState(
    val deviceUid: String,
    val deviceName: String,
    val isLoading: Boolean = false,
    val points: List<PowerPoint> = emptyList(),
    val totalKwhToday: Double? = null,
    val sourceLabel: String = "",
    val errorMessage: String? = null
)

object PowerHistoryLogic {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val RETENTION_MS = 48L * 3_600_000L
    private const val MIN_SAMPLE_INTERVAL_MS = 5L * 60_000L
    private const val MIN_WATTS_DELTA = 5.0

    fun recordSample(
        existing: List<PowerPoint>,
        nowMs: Long,
        watts: Double
    ): List<PowerPoint> {
        val safeW = watts.coerceAtLeast(0.0)
        val cutoff = nowMs - RETENTION_MS
        val kept = existing.filter { it.timestampMs >= cutoff }.sortedBy { it.timestampMs }.toMutableList()
        val last = kept.lastOrNull()
        if (last == null || abs(last.watts - safeW) >= MIN_WATTS_DELTA || (nowMs - last.timestampMs) >= MIN_SAMPLE_INTERVAL_MS) {
            kept.add(PowerPoint(nowMs, safeW))
        }
        return if (kept.size > 400) kept.takeLast(400) else kept
    }

    fun mergeAndFilterToday(
        cloudPoints: List<PowerPoint>,
        localPoints: List<PowerPoint>,
        currentWatts: Double?,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<PowerPoint> {
        val start = TemperatureHistoryLogic.startOfTodayMs(nowMs, zoneId)
        val combined = buildList {
            addAll(cloudPoints)
            addAll(localPoints)
            if (currentWatts != null) {
                add(PowerPoint(nowMs, currentWatts.coerceAtLeast(0.0)))
            }
        }
            .filter { it.timestampMs in start..(nowMs + 60_000L) }
            .sortedBy { it.timestampMs }

        if (combined.isEmpty()) return emptyList()
        val deduped = mutableListOf<PowerPoint>()
        for (pt in combined) {
            val prev = deduped.lastOrNull()
            if (prev == null || abs(pt.timestampMs - prev.timestampMs) >= 60_000L || abs(pt.watts - prev.watts) >= 5.0) {
                deduped.add(pt)
            } else {
                deduped[deduped.lastIndex] = pt
            }
        }
        return deduped
    }

    /**
     * Estimates cumulative energy in kWh from timestamped Watt readings using trapezoidal integration.
     */
    fun estimateEnergyKwh(points: List<PowerPoint>): Double {
        if (points.size < 2) return 0.0
        val sorted = points.sortedBy { it.timestampMs }
        var wattMs = 0.0
        for (i in 1 until sorted.size) {
            val dtMs = (sorted[i].timestampMs - sorted[i - 1].timestampMs).coerceIn(0L, 4L * 3_600_000L)
            val avgW = (sorted[i - 1].watts + sorted[i].watts) / 2.0
            wattMs += avgW * dtMs.toDouble()
        }
        return wattMs / 3_600_000_000.0
    }

    /**
     * Parses Tuya cloud `report-logs` / `logs` for smart plug power (`cur_power`, `power`, `active_power`, `add_ele`).
     * Returns `(powerPointsInWatts, reportedAddEleKwhOrNull)`.
     */
    fun parseTuyaPowerReportLogs(rawJson: String): Pair<List<PowerPoint>, Double?> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList<PowerPoint>() to null
        val result = root["result"] ?: return emptyList<PowerPoint>() to null
        val array = when (result) {
            is JsonArray -> result
            is JsonObject -> result["logs"]?.jsonArray
                ?: result["list"]?.jsonArray
                ?: result["data"]?.jsonArray
                ?: result["records"]?.jsonArray
                ?: return emptyList<PowerPoint>() to null
            else -> return emptyList<PowerPoint>() to null
        }

        val pts = mutableListOf<PowerPoint>()
        var addEleSum = 0.0
        var hasAddEle = false

        for (el in array) {
            val obj = el as? JsonObject ?: continue
            val code = obj["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val rawTime = obj["event_time"]?.jsonPrimitive?.longOrNull
                ?: obj["time"]?.jsonPrimitive?.longOrNull
                ?: obj["timestamp"]?.jsonPrimitive?.longOrNull
                ?: continue
            val tsMs = if (rawTime < 10_000_000_000L) rawTime * 1000L else rawTime
            val rawVal = obj["value"]?.jsonPrimitive?.doubleOrNull
                ?: obj["value"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: continue

            when (code) {
                "cur_power" -> {
                    val watts = (rawVal / 10.0).coerceAtLeast(0.0)
                    if (watts <= 25_000.0) pts.add(PowerPoint(tsMs, watts))
                }
                "power", "active_power", "power_a" -> {
                    val watts = rawVal.coerceAtLeast(0.0)
                    if (watts <= 25_000.0) pts.add(PowerPoint(tsMs, watts))
                }
                "add_ele" -> {
                    if (rawVal >= 0.0) {
                        addEleSum += rawVal / 1000.0
                        hasAddEle = true
                    }
                }
            }
        }
        return pts.sortedBy { it.timestampMs } to (if (hasAddEle) addEleSum else null)
    }

    fun parseYandexPowerGraph(rawJson: String): List<PowerPoint> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val graphData = root["history"]?.jsonObject?.get("graph_data")?.jsonArray
            ?: root["graph_data"]?.jsonArray
            ?: root["history"]?.jsonObject?.get("points")?.jsonArray
            ?: root["points"]?.jsonArray
            ?: root["data"]?.jsonArray
            ?: return emptyList()

        val out = mutableListOf<PowerPoint>()
        for (el in graphData) {
            val obj = el as? JsonObject ?: continue
            val tsRaw = obj["timestamp"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: obj["time"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: obj["ts"]?.jsonPrimitive?.doubleOrNull?.toLong()
                ?: continue
            val tsMs = if (tsRaw < 10_000_000_000L) tsRaw * 1000L else tsRaw
            val value = obj["value"]?.jsonPrimitive?.doubleOrNull
                ?: obj["avg"]?.jsonPrimitive?.doubleOrNull
                ?: continue
            if (value in 0.0..25_000.0) {
                out.add(PowerPoint(tsMs, value))
            }
        }
        return out.sortedBy { it.timestampMs }
    }
}
