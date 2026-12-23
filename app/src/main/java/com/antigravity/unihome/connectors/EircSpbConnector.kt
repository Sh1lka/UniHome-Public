package com.antigravity.unihome.connectors

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Calendar
import java.util.concurrent.TimeUnit

data class EircAuthTokens(
    val auth: String,
    val verified: String = "",
    val access: String = ""
)

data class EircTwoFactorChallenge(
    val transactionId: String,
    val types: List<String>,
    val confirmationType: String = "PHONE"
)

sealed class EircLoginResult {
    data class Success(val tokens: EircAuthTokens) : EircLoginResult()
    data class TwoFactorRequired(val challenge: EircTwoFactorChallenge) : EircLoginResult()
    data class Error(val message: String) : EircLoginResult()
}

data class EircAccount(
    val id: Int,
    val registerNumber: String,
    val alias: String,
    val providerId: Int
)

data class EircMeterIndication(
    val meterScaleId: Int,
    val scaleName: String,
    val previousReading: Int
)

data class EircMeter(
    val registrationId: String,
    val serial: String,
    val subserviceId: Int,
    val indications: List<EircMeterIndication>
)

data class SauresTariffReadings(
    val t1: Double,
    val t2: Double
) {
    val t1Int: Int get() = kotlin.math.floor(t1).toInt()
    val t2Int: Int get() = kotlin.math.floor(t2).toInt()
}

/**
 * Pure JVM-testable parser and scheduler helper for ЕИРЦ СПб (`ikus.pesc.ru`) API.
 */
object EircSpbParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val t1Regex = Regex("""[ТT]1\s*[:=]\s*(\d+(?:[.,]\d+)?)""")
    private val t2Regex = Regex("""[ТT]2\s*[:=]\s*(\d+(?:[.,]\d+)?)""")

    fun parseSauresTariffsFromStatus(statusText: String): SauresTariffReadings? {
        val t1 = t1Regex.find(statusText)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        val t2 = t2Regex.find(statusText)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        if (t1 == null || t2 == null || t1 < 0.0 || t2 < 0.0) return null
        return SauresTariffReadings(t1 = t1, t2 = t2)
    }

    fun parseAccountsJson(raw: String): List<EircAccount> = runCatching {
        val arr = json.parseToJsonElement(raw).jsonArray
        arr.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val reg = obj["tenancy"]?.jsonObject?.get("register")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val alias = obj["alias"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val providerId = obj["service"]?.jsonObject?.get("providerId")?.jsonPrimitive?.intOrNull ?: 0
            EircAccount(id = id, registerNumber = reg, alias = alias, providerId = providerId)
        }
    }.getOrDefault(emptyList())

    fun findAccountByNumber(accounts: List<EircAccount>, rawNumber: String): EircAccount? {
        val cleanTarget = rawNumber.replace(Regex("""[^0-9]"""), "")
        if (cleanTarget.isBlank()) return accounts.firstOrNull()
        return accounts.firstOrNull { acc ->
            acc.registerNumber.replace(Regex("""[^0-9]"""), "") == cleanTarget
        }
    }

    fun parseMetersJson(raw: String): List<EircMeter> = runCatching {
        val arr = json.parseToJsonElement(raw).jsonArray
        arr.mapNotNull { el ->
            val obj = el.jsonObject
            val regId = obj["id"]?.jsonObject?.get("registration")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (regId.isBlank()) return@mapNotNull null
            val serial = obj["serial"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val subserviceId = obj["subserviceId"]?.jsonPrimitive?.intOrNull ?: 0
            val inds = obj["indications"]?.jsonArray?.mapNotNull { indEl ->
                val io = indEl.jsonObject
                val scaleId = io["meterScaleId"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val scaleName = io["scaleName"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val prev = io["previousReading"]?.jsonPrimitive?.intOrNull ?: 0
                EircMeterIndication(meterScaleId = scaleId, scaleName = scaleName, previousReading = prev)
            }.orEmpty()
            EircMeter(registrationId = regId, serial = serial, subserviceId = subserviceId, indications = inds)
        }
    }.getOrDefault(emptyList())

    fun findElectricityTwoTariffMeter(meters: List<EircMeter>): EircMeter? {
        return meters.firstOrNull { m ->
            val hasT1 = m.indications.any { it.meterScaleId == 2 || it.scaleName.contains("День", true) || it.scaleName.contains("T1", true) || it.scaleName.contains("Т1", true) }
            val hasT2 = m.indications.any { it.meterScaleId == 3 || it.scaleName.contains("Ночь", true) || it.scaleName.contains("T2", true) || it.scaleName.contains("Т2", true) }
            hasT1 && hasT2
        } ?: meters.firstOrNull { it.indications.size >= 2 }
    }

    fun buildTwoTariffPayload(meter: EircMeter, readings: SauresTariffReadings): Result<JsonArray> {
        val t1Ind = meter.indications.firstOrNull {
            it.meterScaleId == 2 || it.scaleName.contains("День", true) || it.scaleName.contains("T1", true) || it.scaleName.contains("Т1", true)
        } ?: meter.indications.getOrNull(0)
        val t2Ind = meter.indications.firstOrNull {
            it.meterScaleId == 3 || it.scaleName.contains("Ночь", true) || it.scaleName.contains("T2", true) || it.scaleName.contains("Т2", true)
        } ?: meter.indications.getOrNull(1)

        if (t1Ind == null || t2Ind == null) {
            return Result.failure(IllegalStateException("У счётчика в ЕИРЦ не найдены шкалы Т1 и Т2"))
        }
        val v1 = readings.t1Int
        val v2 = readings.t2Int
        if (v1 < t1Ind.previousReading || v2 < t2Ind.previousReading) {
            return Result.failure(
                IllegalStateException(
                    "Показания SAURES меньше предыдущих в ЕИРЦ (Т1: $v1 < ${t1Ind.previousReading}, Т2: $v2 < ${t2Ind.previousReading})"
                )
            )
        }
        val arr = buildJsonArray {
            add(buildJsonObject {
                put("scaleId", t1Ind.meterScaleId)
                put("value", v1)
            })
            add(buildJsonObject {
                put("scaleId", t2Ind.meterScaleId)
                put("value", v2)
            })
        }
        return Result.success(arr)
    }

    fun isDueForMonthlySubmit(
        enabled: Boolean,
        submitDay: Int,
        lastSubmitMonth: String,
        calendar: Calendar
    ): Boolean {
        if (!enabled) return false
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        val targetDay = submitDay.coerceIn(1, 25)
        if (day !in targetDay..minOf(targetDay + 1, 25)) return false
        val yearMonth = currentYearMonth(calendar)
        return lastSubmitMonth != yearMonth
    }

    fun currentYearMonth(calendar: Calendar = Calendar.getInstance()): String {
        val y = calendar.get(Calendar.YEAR)
        val m = calendar.get(Calendar.MONTH) + 1
        return String.format("%04d-%02d", y, m)
    }

    fun formatSubmittedBadge(calendar: Calendar, t1: Int, t2: Int): String {
        val d = calendar.get(Calendar.DAY_OF_MONTH)
        val m = calendar.get(Calendar.MONTH) + 1
        val hh = calendar.get(Calendar.HOUR_OF_DAY)
        val mm = calendar.get(Calendar.MINUTE)
        return String.format("Передано %02d.%02d в %02d:%02d • Т1: %d, Т2: %d", d, m, hh, mm, t1, t2)
    }
}

/**
 * HTTP client for ЕИРЦ СПб / АО «ПСК» (`https://ikus.pesc.ru/api`).
 */
class EircSpbConnector {
    companion object {
        private const val BASE_API = "https://ikus.pesc.ru/api"
        private const val CUSTOMER_HEADER = "ikus-spb"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun login(
        login: String,
        password: String,
        loginType: String = "PHONE",
        verifiedToken: String = ""
    ): EircLoginResult = withContext(Dispatchers.IO) {
        val cleanLogin = login.trim()
        if (cleanLogin.isBlank() || password.isBlank()) {
            return@withContext EircLoginResult.Error("Введите логин и пароль от ЛК ЕИРЦ СПб")
        }
        val bodyJson = buildJsonObject {
            put("login", cleanLogin)
            put("password", password)
            put("type", if (loginType.equals("EMAIL", true)) "EMAIL" else "PHONE")
        }.toString()

        val reqBuilder = Request.Builder()
            .url("$BASE_API/v8/users/auth")
            .header("Accept", "application/json, text/plain, */*")
            .header("Content-Type", "application/json")
            .header("Customer", CUSTOMER_HEADER)
            .header("Captcha", "none")
            .header("withTotp", "true")
            .post(bodyJson.toRequestBody(JSON_TYPE))

        if (verifiedToken.isNotBlank()) {
            reqBuilder.header("Auth-verification", verifiedToken)
        }

        runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val obj = json.parseToJsonElement(text).jsonObject
                        val auth = obj["auth"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (auth.isBlank()) {
                            return@use EircLoginResult.Error("Пустой токен авторизации ЕИРЦ СПб")
                        }
                        EircLoginResult.Success(
                            EircAuthTokens(
                                auth = auth,
                                verified = obj["verified"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { verifiedToken },
                                access = obj["access"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            )
                        )
                    }
                    424 -> {
                        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                        val txId = obj?.get("transactionId")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val types = obj?.get("types")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                        val preferred = when {
                            types.any { it.equals("PHONE", true) } -> "PHONE"
                            types.any { it.equals("EMAIL", true) } -> "EMAIL"
                            types.any { it.equals("TOTP", true) } -> "TOTP"
                            else -> "PHONE"
                        }
                        if (txId.isBlank()) {
                            EircLoginResult.Error("ЕИРЦ запросил 2FA, но transactionId не получен")
                        } else {
                            if (preferred == "PHONE" || preferred == "EMAIL") {
                                requestConfirmationCode(txId, preferred)
                            }
                            EircLoginResult.TwoFactorRequired(
                                EircTwoFactorChallenge(transactionId = txId, types = types, confirmationType = preferred)
                            )
                        }
                    }
                    else -> {
                        val msg = extractErrorMessage(text, resp.code)
                        EircLoginResult.Error("ЕИРЦ СПб ($msg)")
                    }
                }
            }
        }.getOrElse { e ->
            EircLoginResult.Error("Ошибка сети ЕИРЦ СПб: ${e.message ?: "нет связи"}")
        }
    }

    private fun requestConfirmationCode(transactionId: String, confirmationType: String) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_API/v7/users/$transactionId/${confirmationType.lowercase()}/check/confirmation/send")
                .header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/json")
                .header("Customer", CUSTOMER_HEADER)
                .header("Referer", "https://ikus.pesc.ru/auth/$transactionId/verify")
                .post("{}".toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().close()
        }
    }

    suspend fun confirmTwoFactor(
        transactionId: String,
        confirmationType: String,
        code: String
    ): Result<EircAuthTokens> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanCode = code.trim()
            require(cleanCode.isNotBlank()) { "Введите код подтверждения" }
            val pathType = if (confirmationType.equals("TOTP", true)) "totp" else confirmationType.lowercase()
            val body = buildJsonObject { put("code", cleanCode) }.toString()
            val req = Request.Builder()
                .url("$BASE_API/v7/users/$transactionId/$pathType/check/verification")
                .header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/json")
                .header("Customer", CUSTOMER_HEADER)
                .header("Referer", "https://ikus.pesc.ru/auth/$transactionId/verify")
                .post(body.toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code != 200) {
                    throw IllegalStateException("Код не принят (${extractErrorMessage(text, resp.code)})")
                }
                val obj = json.parseToJsonElement(text).jsonObject
                val auth = obj["auth"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (auth.isBlank()) throw IllegalStateException("Токен ЕИРЦ не получен после 2FA")
                EircAuthTokens(
                    auth = auth,
                    verified = obj["verified"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    access = obj["access"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }
        }
    }

    suspend fun fetchAccounts(authToken: String): Result<List<EircAccount>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_API/v8/accounts")
                .header("Accept", "application/json, text/plain, */*")
                .header("Customer", CUSTOMER_HEADER)
                .header("Authorization", "Bearer $authToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code != 200) throw IllegalStateException("Счета ЕИРЦ: ${extractErrorMessage(text, resp.code)}")
                EircSpbParser.parseAccountsJson(text)
            }
        }
    }

    suspend fun fetchMeters(authToken: String, accountId: Int): Result<List<EircMeter>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_API/v6/accounts/$accountId/meters/info")
                .header("Accept", "application/json, text/plain, */*")
                .header("Customer", CUSTOMER_HEADER)
                .header("Authorization", "Bearer $authToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code != 200) throw IllegalStateException("Счётчики ЕИРЦ: ${extractErrorMessage(text, resp.code)}")
                EircSpbParser.parseMetersJson(text)
            }
        }
    }

    suspend fun submitElectricityReadings(
        authToken: String,
        accountNumber: String,
        readings: SauresTariffReadings
    ): Result<String> = withContext(Dispatchers.IO) {
        val accounts = fetchAccounts(authToken).getOrElse { return@withContext Result.failure(it) }
        val account = EircSpbParser.findAccountByNumber(accounts, accountNumber)
            ?: return@withContext Result.failure(
                IllegalStateException("Лицевой счёт № $accountNumber не найден в ЛК ЕИРЦ СПб")
            )
        val meters = fetchMeters(authToken, account.id).getOrElse { return@withContext Result.failure(it) }
        val meter = EircSpbParser.findElectricityTwoTariffMeter(meters)
            ?: return@withContext Result.failure(
                IllegalStateException("Двухтарифный счётчик электроэнергии (Т1/Т2) не найден на ЛС № $accountNumber")
            )
        val payload = EircSpbParser.buildTwoTariffPayload(meter, readings)
            .getOrElse { return@withContext Result.failure(it) }

        runCatching {
            val req = Request.Builder()
                .url("$BASE_API/v7/accounts/${account.id}/meters/${meter.registrationId}/reading")
                .header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/json")
                .header("Customer", CUSTOMER_HEADER)
                .header("Authorization", "Bearer $authToken")
                .post(payload.toString().toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code != 200) {
                    throw IllegalStateException("ЕИРЦ не принял показания: ${extractErrorMessage(text, resp.code)}")
                }
            }
            EircSpbParser.formatSubmittedBadge(Calendar.getInstance(), readings.t1Int, readings.t2Int)
        }
    }

    private fun extractErrorMessage(body: String, httpCode: Int): String {
        val parsed = runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return parsed?.takeIf { it.isNotBlank() } ?: "HTTP $httpCode"
    }
}
