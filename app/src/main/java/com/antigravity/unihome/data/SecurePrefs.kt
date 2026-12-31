package com.antigravity.unihome.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.antigravity.unihome.connectors.TuyaSharingSession
import com.antigravity.unihome.model.CameraConfig
import com.antigravity.unihome.model.DevicePlacementOverride
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.GoogleHomeDeviceConfig
import com.antigravity.unihome.model.HomeLocation
import com.antigravity.unihome.model.HonorDeviceConfig
import com.antigravity.unihome.model.ScenarioActionSpec
import com.antigravity.unihome.model.SmartScenario
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SecurePrefs(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "unihome_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (_: Throwable) {
        context.getSharedPreferences("unihome_fallback_prefs", Context.MODE_PRIVATE)
    }

    // --- Yandex ---
    var yandexToken: String
        get() = prefs.getString("yandex_token", "").orEmpty()
        set(v) = prefs.edit().putString("yandex_token", v.trim()).apply()

    // --- Tuya Cloud OpenAPI ---
    var tuyaAccessId: String
        get() = prefs.getString("tuya_access_id", "").orEmpty()
        set(v) = prefs.edit().putString("tuya_access_id", v.trim()).apply()

    var tuyaAccessSecret: String
        get() = prefs.getString("tuya_access_secret", "").orEmpty()
        set(v) = prefs.edit().putString("tuya_access_secret", v.trim()).apply()

    var tuyaUid: String
        get() = prefs.getString("tuya_uid", "").orEmpty()
        set(v) = prefs.edit().putString("tuya_uid", v.trim()).apply()

    var tuyaRegion: String
        get() = prefs.getString("tuya_region", "eu").orEmpty()
        set(v) = prefs.edit().putString("tuya_region", v.trim()).apply()

    // --- Tuya Smart QR / Device Sharing Session (no iot.tuya.com needed!) ---
    var tuyaUserCode: String
        get() = prefs.getString("tuya_user_code", "").orEmpty()
        set(v) = prefs.edit().putString("tuya_user_code", v.trim()).apply()

    fun getTuyaSharingSession(): TuyaSharingSession? {
        val raw = prefs.getString("tuya_sharing_session_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val parsed = json.decodeFromString<TuyaSharingSession>(raw)
                if (parsed.isValid) return parsed
            }
        }
        return null
    }

    fun saveTuyaSharingSession(session: TuyaSharingSession?) {
        if (session == null) {
            prefs.edit().remove("tuya_sharing_session_json").apply()
        } else {
            prefs.edit().putString("tuya_sharing_session_json", json.encodeToString(session)).apply()
        }
    }

    // --- Xiaomi Mi Cloud ---
    var xiaomiUsername: String
        get() = prefs.getString("xiaomi_user", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_user", v.trim()).apply()

    var xiaomiPassword: String
        get() = prefs.getString("xiaomi_pass", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_pass", v).apply()

    var xiaomiServer: String
        get() = prefs.getString("xiaomi_server", "ru").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_server", v.trim().lowercase()).apply()

    var xiaomiUserId: String
        get() = prefs.getString("xiaomi_user_id", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_user_id", v.trim()).apply()

    var xiaomiServiceToken: String
        get() = prefs.getString("xiaomi_service_token", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_service_token", v.trim()).apply()

    var xiaomiSsecurity: String
        get() = prefs.getString("xiaomi_ssecurity", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_ssecurity", v.trim()).apply()

    var xiaomiPassToken: String
        get() = prefs.getString("xiaomi_pass_token", "").orEmpty()
        set(v) = prefs.edit().putString("xiaomi_pass_token", v.trim()).apply()

    var xiaomiDeviceId: String
        get() {
            val existing = prefs.getString("xiaomi_device_id", null)
            if (!existing.isNullOrBlank()) return existing
            val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
            val generated = (1..16).map { chars.random() }.joinToString("")
            prefs.edit().putString("xiaomi_device_id", generated).apply()
            return generated
        }
        set(v) = prefs.edit().putString("xiaomi_device_id", v.trim()).apply()

    // vevs-style simultaneous multi-region servers (default: RU + CN + DE)
    fun getXiaomiRegions(): List<String> {
        val raw = prefs.getString("xiaomi_regions_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val parsed = json.decodeFromString<List<String>>(raw)
                if (parsed.isNotEmpty()) return parsed
            }
        }
        return listOf("ru", "cn", "de")
    }

    fun saveXiaomiRegions(regions: List<String>) {
        val clean = regions.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
            .ifEmpty { listOf("ru", "cn", "de") }
        prefs.edit().putString("xiaomi_regions_json", json.encodeToString(clean)).apply()
    }

    // --- Midea SmartHome ---
    var mideaEmail: String
        get() = prefs.getString("midea_email", "").orEmpty()
        set(v) = prefs.edit().putString("midea_email", v.trim()).apply()

    var mideaPassword: String
        get() = prefs.getString("midea_pass", "").orEmpty()
        set(v) = prefs.edit().putString("midea_pass", v).apply()

    var mideaRegion: String
        get() = prefs.getString("midea_region", "eu").orEmpty()
        set(v) = prefs.edit().putString("midea_region", v.trim().lowercase()).apply()

    var mideaAccessToken: String
        get() = prefs.getString("midea_access_token", "").orEmpty()
        set(v) = prefs.edit().putString("midea_access_token", v.trim()).apply()

    var mideaUid: String
        get() = prefs.getString("midea_uid", "").orEmpty()
        set(v) = prefs.edit().putString("midea_uid", v.trim()).apply()

    var mideaProxyUrl: String
        get() = prefs.getString("midea_proxy_url", "").orEmpty()
        set(v) = prefs.edit().putString("midea_proxy_url", v.trim()).apply()

    fun clearMideaSession() {
        prefs.edit()
            .remove("midea_access_token")
            .remove("midea_uid")
            .remove("midea_proxy_url")
            .apply()
    }

    // --- SAURES (Smart Meters: Electricity / Water) ---
    var sauresEmail: String
        get() = prefs.getString("saures_email", "").orEmpty()
        set(v) = prefs.edit().putString("saures_email", v.trim()).apply()

    var sauresPassword: String
        get() = prefs.getString("saures_pass", "").orEmpty()
        set(v) = prefs.edit().putString("saures_pass", v).apply()

    var sauresSid: String
        get() = prefs.getString("saures_sid", "").orEmpty()
        set(v) = prefs.edit().putString("saures_sid", v.trim()).apply()

    fun clearSauresSession() {
        prefs.edit().remove("saures_sid").apply()
    }

    // --- Settings ---
    var deduplicationEnabled: Boolean
        get() = prefs.getBoolean("dedup_enabled", true)
        set(v) = prefs.edit().putBoolean("dedup_enabled", v).apply()

    // --- Private GitHub Self-Updater & Auto-Update ---
    var autoUpdateEnabled: Boolean
        get() = prefs.getBoolean("auto_update_enabled", true)
        set(v) = prefs.edit().putBoolean("auto_update_enabled", v).apply()

    var githubUpdateRepo: String
        get() = prefs.getString("github_update_repo", "").orEmpty()
            .ifBlank { com.antigravity.unihome.BuildConfig.DEFAULT_UPDATE_REPO }
        set(v) = prefs.edit().putString("github_update_repo", v.trim()).apply()

    var githubUpdateToken: String
        get() = prefs.getString("github_update_token", "").orEmpty()
            .ifBlank { com.antigravity.unihome.BuildConfig.DEFAULT_UPDATE_TOKEN }
        set(v) = prefs.edit().putString("github_update_token", v.trim()).apply()

    // --- Cached BLE Door Lock Status (persisted between launches) ---
    fun getCachedLockBattery(uid: String): Int? {
        val v = prefs.getInt("lock_batt_$uid", -1)
        return if (v in 0..100) v else null
    }

    fun getCachedLockStatus(uid: String): String? =
        prefs.getString("lock_status_$uid", null)?.takeIf { it.isNotBlank() }

    fun saveCachedLockTelemetry(uid: String, battery: Int?, statusText: String?) {
        val ed = prefs.edit()
        if (battery != null && battery in 0..100) ed.putInt("lock_batt_$uid", battery)
        if (!statusText.isNullOrBlank()) ed.putString("lock_status_$uid", statusText)
        ed.putLong("lock_ts_$uid", System.currentTimeMillis())
        ed.apply()
    }

    // --- Custom Drag & Drop Placements ---
    fun getPlacementOverrides(): Map<String, DevicePlacementOverride> {
        val raw = prefs.getString("placement_overrides_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<Map<String, DevicePlacementOverride>>(raw) }
        }
        return emptyMap()
    }

    fun savePlacementOverrides(map: Map<String, DevicePlacementOverride>) {
        prefs.edit().putString("placement_overrides_json", json.encodeToString(map)).apply()
    }

    fun clearPlacementOverrides() {
        prefs.edit().remove("placement_overrides_json").apply()
    }

    // --- Onboarding Wizard ---
    var onboardingCompleted: Boolean
        get() = prefs.getBoolean("onboarding_completed", false)
        set(v) = prefs.edit().putBoolean("onboarding_completed", v).apply()

    // --- Favorites (Google Home style pinned devices) ---
    fun getFavorites(): Set<String> {
        val raw = prefs.getString("favorites_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<Set<String>>(raw) }
        }
        return emptySet()
    }

    fun saveFavorites(favs: Set<String>) {
        prefs.edit().putString("favorites_json", json.encodeToString(favs)).apply()
    }

    // --- Custom Rooms per Home ---
    fun getCustomRooms(): Map<String, List<String>> {
        val raw = prefs.getString("custom_rooms_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<Map<String, List<String>>>(raw) }
        }
        return emptyMap()
    }

    fun saveCustomRooms(rooms: Map<String, List<String>>) {
        prefs.edit().putString("custom_rooms_json", json.encodeToString(rooms)).apply()
    }

    // --- Cameras ---
    fun getCameras(): List<CameraConfig> {
        val raw = prefs.getString("cameras_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<CameraConfig>>(raw) }
        }
        return emptyList()
    }

    fun saveCameras(cameras: List<CameraConfig>) {
        prefs.edit().putString("cameras_json", json.encodeToString(cameras)).apply()
    }

    fun defaultCameras(): List<CameraConfig> = emptyList()

    // --- Custom Multi-Ecosystem Scenarios ---
    fun getCustomScenarios(): List<SmartScenario> {
        val raw = prefs.getString("custom_scenarios_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<SmartScenario>>(raw) }
        }
        return emptyList()
    }

    fun saveCustomScenarios(scenarios: List<SmartScenario>) {
        prefs.edit().putString("custom_scenarios_json", json.encodeToString(scenarios)).apply()
    }

    // --- Hidden / Retired Devices (removed from UniHome UI & merger) ---
    fun getHiddenDeviceIds(): Set<String> {
        val raw = prefs.getString("hidden_device_ids_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<Set<String>>(raw) }
        }
        return emptySet()
    }

    fun saveHiddenDeviceIds(ids: Set<String>) {
        prefs.edit().putString("hidden_device_ids_json", json.encodeToString(ids)).apply()
    }

    // --- Persisted Speaker Sleep Timers (survive minimize, navigation & restarts) ---
    fun getSpeakerSleepTimerRecords(nowMs: Long = System.currentTimeMillis()): Map<String, SpeakerSleepTimerRecord> {
        val raw = prefs.getString("speaker_sleep_timers_v2_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val decoded = json.decodeFromString<Map<String, SpeakerSleepTimerRecord>>(raw)
                return SpeakerSleepTimerLogic.pruneExpired(decoded, nowMs)
            }
        }
        return emptyMap()
    }

    fun saveSpeakerSleepTimerRecords(records: Map<String, SpeakerSleepTimerRecord>) {
        if (records.isEmpty()) {
            prefs.edit().remove("speaker_sleep_timers_v2_json").apply()
        } else {
            prefs.edit().putString("speaker_sleep_timers_v2_json", json.encodeToString(records)).apply()
        }
    }

    // --- Local Rolling Temperature History (48h per sensor, supplements cloud graphs) ---
    fun getTemperatureHistory(sensorKey: String): List<TemperaturePoint> {
        val raw = prefs.getString("temp_hist_$sensorKey", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<TemperaturePoint>>(raw) }
        }
        return emptyList()
    }

    fun saveTemperatureHistory(sensorKey: String, points: List<TemperaturePoint>) {
        prefs.edit().putString("temp_hist_$sensorKey", json.encodeToString(points)).apply()
    }

    // --- Local Rolling Power History (48h per metered socket/heater/breaker) ---
    fun getPowerHistory(deviceKey: String): List<PowerPoint> {
        val raw = prefs.getString("power_hist_$deviceKey", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<PowerPoint>>(raw) }
        }
        return emptyList()
    }

    fun savePowerHistory(deviceKey: String, points: List<PowerPoint>) {
        prefs.edit().putString("power_hist_$deviceKey", json.encodeToString(points)).apply()
    }

    // --- Ugoos / Android TV Boxes Local ADB Connections & BT Remote Battery Cache (Per-Device!) ---
    @kotlinx.serialization.Serializable
    data class UgoosBoxConfig(
        val ip: String = "",
        val port: Int = 5555,
        val boxModel: String = "",
        val remoteName: String = "BT-пульт",
        val cachedBattery: Int? = null,
        val updatedSec: Long? = null
    )

    var ugoosIp: String
        get() = prefs.getString("ugoos_lan_ip", "").orEmpty()
        set(v) = prefs.edit().putString("ugoos_lan_ip", v.trim()).apply()

    var ugoosPort: Int
        get() = prefs.getInt("ugoos_lan_port", 5555)
        set(v) = prefs.edit().putInt("ugoos_lan_port", v.coerceIn(1, 65535)).apply()

    fun getUgoosBoxConfigs(): Map<String, UgoosBoxConfig> {
        val raw = prefs.getString("ugoos_boxes_by_uid_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<Map<String, UgoosBoxConfig>>(raw) }
        }
        return emptyMap()
    }

    fun saveUgoosBoxConfigs(map: Map<String, UgoosBoxConfig>) {
        prefs.edit().putString("ugoos_boxes_by_uid_json", json.encodeToString(map)).apply()
    }

    fun getUgoosBoxConfig(uid: String, allowLegacyFallback: Boolean = false): UgoosBoxConfig? {
        val all = getUgoosBoxConfigs()
        all[uid]?.let { return it }
        if (allowLegacyFallback && all.isEmpty() && ugoosIp.isNotBlank()) {
            return UgoosBoxConfig(
                ip = ugoosIp,
                port = ugoosPort,
                boxModel = "Android TV / Ugoos",
                remoteName = getCachedUgoosRemoteName(),
                cachedBattery = getCachedUgoosRemoteBattery(),
                updatedSec = getCachedUgoosRemoteUpdatedSec()
            )
        }
        return null
    }

    fun saveUgoosIpFor(uid: String, ip: String, port: Int = 5555, boxModel: String = "") {
        val cleanIp = ip.trim()
        val all = getUgoosBoxConfigs().toMutableMap()
        val prev = all[uid]
        all[uid] = (prev ?: UgoosBoxConfig()).copy(
            ip = cleanIp,
            port = port.coerceIn(1, 65535),
            boxModel = boxModel.ifBlank { prev?.boxModel.orEmpty() }
        )
        saveUgoosBoxConfigs(all)
    }

    fun clearUgoosBoxConfig(uid: String) {
        val all = getUgoosBoxConfigs().toMutableMap()
        val removed = all.remove(uid)
        saveUgoosBoxConfigs(all)
        if (removed != null && removed.ip == ugoosIp) {
            ugoosIp = ""
        } else if (all.isEmpty() && ugoosIp.isNotBlank()) {
            ugoosIp = ""
        }
    }

    fun saveCachedUgoosRemoteBatteryFor(
        uid: String,
        battery: Int?,
        remoteName: String?,
        boxModel: String?,
        updatedSec: Long
    ) {
        val all = getUgoosBoxConfigs().toMutableMap()
        val prev = all[uid] ?: getUgoosBoxConfig(uid, allowLegacyFallback = true) ?: UgoosBoxConfig()
        all[uid] = prev.copy(
            cachedBattery = if (battery != null && battery in 0..100) battery else prev.cachedBattery,
            updatedSec = if (battery != null && battery in 0..100) updatedSec else prev.updatedSec,
            remoteName = remoteName?.takeIf { it.isNotBlank() }?.trim() ?: prev.remoteName,
            boxModel = boxModel?.takeIf { it.isNotBlank() }?.trim() ?: prev.boxModel
        )
        saveUgoosBoxConfigs(all)
    }

    fun getCachedUgoosRemoteBattery(): Int? {
        val v = prefs.getInt("ugoos_remote_battery", -1)
        return if (v in 0..100) v else null
    }

    fun getCachedUgoosRemoteName(): String =
        prefs.getString("ugoos_remote_name", "UR02 (Bluetooth)").orEmpty().ifBlank { "UR02 (Bluetooth)" }

    fun getCachedUgoosRemoteUpdatedSec(): Long? {
        val ts = prefs.getLong("ugoos_remote_updated_sec", 0L)
        return if (ts > 1_500_000_000L) ts else null
    }

    fun saveCachedUgoosRemoteBattery(battery: Int?, remoteName: String?, updatedSec: Long) {
        prefs.edit().apply {
            if (battery != null && battery in 0..100) {
                putInt("ugoos_remote_battery", battery)
                putLong("ugoos_remote_updated_sec", updatedSec)
            }
            if (!remoteName.isNullOrBlank()) {
                putString("ugoos_remote_name", remoteName.trim())
            }
        }.apply()
    }

    fun getOrCreateUgoosAdbKeyPair(): java.security.KeyPair {
        val privB64 = prefs.getString("ugoos_adb_priv_b64", "").orEmpty()
        val pubB64 = prefs.getString("ugoos_adb_pub_b64", "").orEmpty()
        if (privB64.isNotBlank() && pubB64.isNotBlank()) {
            com.antigravity.unihome.connectors.AdbCryptoHelper.decodeKeyPair(privB64, pubB64)?.let { return it }
        }
        val fresh = com.antigravity.unihome.connectors.AdbCryptoHelper.generateKeyPair()
        val (newPriv, newPub) = com.antigravity.unihome.connectors.AdbCryptoHelper.encodeKeyPair(fresh)
        prefs.edit()
            .putString("ugoos_adb_priv_b64", newPriv)
            .putString("ugoos_adb_pub_b64", newPub)
            .apply()
        return fresh
    }

    // --- Google Home (Local Cast/mDNS + optional Google SDM Cloud) ---
    var googleSdmProjectId: String
        get() = prefs.getString("google_sdm_project_id", "").orEmpty()
        set(v) = prefs.edit().putString("google_sdm_project_id", v.trim()).apply()

    var googleSdmAccessToken: String
        get() = prefs.getString("google_sdm_access_token", "").orEmpty()
        set(v) = prefs.edit().putString("google_sdm_access_token", v.trim()).apply()

    fun getGoogleHomeDevices(): List<GoogleHomeDeviceConfig> {
        val raw = prefs.getString("google_home_devices_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<GoogleHomeDeviceConfig>>(raw) }
        }
        return emptyList()
    }

    fun saveGoogleHomeDevices(list: List<GoogleHomeDeviceConfig>) {
        prefs.edit().putString("google_home_devices_json", json.encodeToString(list)).apply()
    }

    // --- Honor & Honor Choice (LAN mDNS / HiLink / BLE) ---
    fun getHonorDevices(): List<HonorDeviceConfig> {
        val raw = prefs.getString("honor_devices_json", null)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<HonorDeviceConfig>>(raw) }
        }
        return emptyList()
    }

    fun saveHonorDevices(list: List<HonorDeviceConfig>) {
        prefs.edit().putString("honor_devices_json", json.encodeToString(list)).apply()
    }

    // --- ЕИРЦ СПб (ikus.pesc.ru) Monthly Auto-Submit of SAURES T1/T2 Readings ---
    var eircLogin: String
        get() = prefs.getString("eirc_login", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_login", v.trim()).apply()

    var eircPassword: String
        get() = prefs.getString("eirc_password", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_password", v).apply()

    var eircLoginType: String
        get() = prefs.getString("eirc_login_type", "PHONE").orEmpty().ifBlank { "PHONE" }
        set(v) = prefs.edit().putString("eirc_login_type", v.trim().uppercase()).apply()

    var eircAuthToken: String
        get() = prefs.getString("eirc_auth_token", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_auth_token", v.trim()).apply()

    var eircVerifiedToken: String
        get() = prefs.getString("eirc_verified_token", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_verified_token", v.trim()).apply()

    var eircAccountNumber: String
        get() = prefs.getString("eirc_account_number", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_account_number", v.trim()).apply()

    var eircAutoSubmitEnabled: Boolean
        get() = prefs.getBoolean("eirc_auto_submit_enabled", false)
        set(v) = prefs.edit().putBoolean("eirc_auto_submit_enabled", v).apply()

    var eircSubmitDay: Int
        get() = prefs.getInt("eirc_submit_day", 24).coerceIn(1, 25)
        set(v) = prefs.edit().putInt("eirc_submit_day", v.coerceIn(1, 25)).apply()

    var eircLastSubmitMonth: String
        get() = prefs.getString("eirc_last_submit_month", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_last_submit_month", v.trim()).apply()

    var eircLastSubmitText: String
        get() = prefs.getString("eirc_last_submit_text", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_last_submit_text", v.trim()).apply()

    var eircLastSubmitError: String
        get() = prefs.getString("eirc_last_submit_error", "").orEmpty()
        set(v) = prefs.edit().putString("eirc_last_submit_error", v.trim()).apply()

    // --- Home Assistant (LAN mDNS + REST API Long-Lived Access Token) ---
    var homeAssistantUrl: String
        get() = prefs.getString("ha_base_url", "").orEmpty()
        set(v) = prefs.edit().putString("ha_base_url", v.trim()).apply()

    var homeAssistantToken: String
        get() = prefs.getString("ha_access_token", "").orEmpty()
        set(v) = prefs.edit().putString("ha_access_token", v.trim()).apply()

    fun clearHomeAssistant() {
        prefs.edit()
            .remove("ha_base_url")
            .remove("ha_access_token")
            .apply()
    }

    // --- Local LAN BLE Lock Gateway (e.g., Honor 10 running E30BleGateway) ---
    var bleGatewayUrl: String
        get() = prefs.getString("ble_gw_url", "").orEmpty()
        set(v) = prefs.edit().putString("ble_gw_url", v.trim()).apply()

    var bleGatewayToken: String
        get() = prefs.getString("ble_gw_token", "").orEmpty()
        set(v) = prefs.edit().putString("ble_gw_token", v.trim()).apply()

    var bleGatewayProvisionRev: Int
        get() = prefs.getInt("ble_gw_prov_rev", 0)
        set(v) = prefs.edit().putInt("ble_gw_prov_rev", v).apply()

    fun clearBleGateway() {
        prefs.edit()
            .remove("ble_gw_url")
            .remove("ble_gw_token")
            .remove("ble_gw_prov_rev")
            .apply()
    }

    // --- AuraDesk / Gemini Voice Smart-Home Bridge & Synology/NAS 24/7 Server ---
    var auraBridgeEnabled: Boolean
        get() = prefs.getBoolean("aura_bridge_enabled", true)
        set(v) = prefs.edit().putBoolean("aura_bridge_enabled", v).apply()

    var auraBridgeToken: String
        get() = prefs.getString("aura_bridge_token", "").orEmpty()
        set(v) = prefs.edit().putString("aura_bridge_token", v.trim()).apply()

    var synologyBridgeUrl: String
        get() = prefs.getString("synology_bridge_url", "").orEmpty()
        set(v) = prefs.edit().putString("synology_bridge_url", v.trim()).apply()

    var synologyExternalUrl: String
        get() = prefs.getString("synology_external_url", "").orEmpty()
        set(v) = prefs.edit().putString("synology_external_url", v.trim()).apply()

    /** "always" = run via user's NAS/Docker server 24/7, "auto" = fallback & sync, "off" = local only (default) */
    var synologyMode: String
        get() = prefs.getString("synology_mode", "off").orEmpty().ifBlank { "off" }
        set(v) = prefs.edit().putString("synology_mode", v.trim()).apply()
}
