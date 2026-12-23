package com.antigravity.unihome.model

import kotlinx.serialization.Serializable

@Serializable
enum class Ecosystem(
    val displayName: String,
    val shortTag: String,
    val packageName: String,
    val accentHex: Long
) {
    YANDEX("Дом с Алисой", "Яндекс", "com.yandex.iot", 0xFF8B5CF6),
    MI_HOME("Mi Home", "Xiaomi", "com.xiaomi.smarthome", 0xFFFF6900),
    TUYA("Tuya Smart", "Tuya", "com.tuya.smart", 0xFFEF4444),
    TDSEE("TDSEE (Tenda)", "TDSEE", "com.tenda.security", 0xFF06B6D4),
    MIDEA("SmartHome (Midea)", "Midea", "com.midea.ai.overseas", 0xFF3B82F6),
    SAURES("SAURES (Счётчики)", "SAURES", "ru.saures.app", 0xFF0EA5E9),
    GOOGLE_HOME("Google Home", "Google", "com.google.android.apps.chromecast.app", 0xFF4285F4),
    HONOR_CHOICE("Honor / Honor Choice", "Honor", "com.hihonor.magichome", 0xFF00A8E8),
    HOME_ASSISTANT("Home Assistant", "HA", "io.homeassistant.companion.android", 0xFF18BCF2),
    IMOU("Imou Life", "Imou", "com.mm.android.lc", 0xFFF97316),
    LOCAL_ONVIF("RTSP / ONVIF", "ONVIF", "", 0xFF10B981)
}

@Serializable
data class HomeLocation(val displayName: String) : Comparable<HomeLocation> {
    val name: String get() = displayName
    val isAll: Boolean get() = displayName == ALL.displayName

    override fun compareTo(other: HomeLocation): Int {
        if (this.isAll && !other.isAll) return -1
        if (!this.isAll && other.isAll) return 1
        return displayName.compareTo(other.displayName, ignoreCase = true)
    }

    companion object {
        val ALL = HomeLocation("Все")
        val DEFAULT = HomeLocation("Мой дом")

        fun fromRawHomeName(raw: String, @Suppress("UNUSED_PARAMETER") ecosystem: Ecosystem = Ecosystem.YANDEX): HomeLocation {
            val clean = raw.trim().replace(Regex("\\s+"), " ")
            if (clean.isBlank() || clean.equals("all", ignoreCase = true) || clean.equals("все", ignoreCase = true)) {
                return DEFAULT
            }
            return HomeLocation(clean)
        }

        fun resolveHomes(
            devices: List<UnifiedDevice>,
            customHomes: List<String> = emptyList()
        ): List<HomeLocation> {
            val set = linkedSetOf<HomeLocation>()
            devices.forEach { if (!it.home.isAll) set.add(it.home) }
            customHomes.forEach { h ->
                val clean = h.trim()
                if (clean.isNotBlank() && !clean.equals(ALL.displayName, ignoreCase = true)) {
                    set.add(HomeLocation(clean))
                }
            }
            if (set.isEmpty()) set.add(DEFAULT)
            return set.sorted()
        }
    }
}

@Serializable
enum class DeviceCategory(val label: String) {
    LIGHT("Свет"),
    SOCKET("Розетки"),
    BREAKER("Автомат"),
    CLIMATE_AC("Климат"),
    WATER_HEATER("Бойлер"),
    VACUUM("Пылесос"),
    CAMERA("Камера"),
    DOOR_LOCK("Замок"),
    SENSOR("Датчик"),
    SPEAKER("Колонка"),
    TV("ТВ"),
    IR_REMOTE("ИК-пульт"),
    HUB("Хаб"),
    SWITCH("Выключатель"),
    REPELLER("Фумигатор"),
    OTHER("Устройство")
}

@Serializable
data class DeviceSourceBinding(
    val ecosystem: Ecosystem,
    val externalId: String,
    val rawName: String,
    val model: String = "",
    val extraParams: Map<String, String> = emptyMap()
)

@Serializable
data class DevicePlacementOverride(
    val home: HomeLocation,
    val room: String,
    val sortOrder: Int = 0
)

@Serializable
data class SwitchChannel(
    val code: String,
    val label: String,
    val isOn: Boolean = false,
    val yandexDeviceId: String = "",
    val tuyaDeviceId: String = ""
)

@Serializable
data class LockEntryEvent(
    val personName: String,
    val methodLabel: String,
    val timestampSec: Long,
    val keyId: Int = 0
)

@Serializable
data class DeviceModeCapability(
    val instance: String,
    val modes: List<String>,
    val currentValue: String? = null,
    val modeNames: Map<String, String> = emptyMap()
)

@Serializable
data class DeviceRangeCapability(
    val instance: String,
    val min: Double? = null,
    val max: Double? = null,
    val precision: Double = 1.0,
    val currentValue: Double? = null,
    val randomAccess: Boolean = true,
    val retrievable: Boolean = true
)

@Serializable
data class DeviceToggleCapability(
    val instance: String,
    val currentValue: Boolean? = null,
    val retrievable: Boolean = true
)

@Serializable
data class DeviceCustomButton(
    val instance: String,
    val name: String
)

@Serializable
data class SpeakerPlaybackState(
    val isPlaying: Boolean = false,
    val aliceState: String = "IDLE",
    val trackTitle: String = "",
    val artistName: String = "",
    val coverUrl: String = "",
    val durationSec: Double = 0.0,
    val progressSec: Double = 0.0,
    val volume: Double? = null,
    val hasNext: Boolean = true,
    val hasPrev: Boolean = true,
    val entityTitle: String = "",
    val updatedAtMs: Long = 0L
)

@Serializable
data class UnifiedDevice(
    val uid: String,
    val name: String,
    val home: HomeLocation,
    val room: String,
    val category: DeviceCategory,
    val primarySource: Ecosystem,
    val linkedSources: List<DeviceSourceBinding> = emptyList(),
    val isOnline: Boolean = false,
    val isOn: Boolean? = null,
    val isDemoPlaceholder: Boolean = false,
    val isFavorite: Boolean = false,
    val sortOrder: Int = 0,
    val temperature: Double? = null,
    val targetTemperature: Double? = null,
    val minTemp: Double = 16.0,
    val maxTemp: Double = 75.0,
    val humidity: Double? = null,
    val battery: Int? = null,
    val lastUpdatedSec: Long? = null,
    val powerWatts: Double? = null,
    val voltageVolts: Double? = null,
    val currentAmps: Double? = null,
    val brightness: Int? = null,
    val statusText: String = "",
    val canToggle: Boolean = false,
    val canPause: Boolean = false,
    val canSetTemp: Boolean = false,
    val rtspUrl: String? = null,
    val onvifUrl: String? = null,
    val onvifUser: String? = null,
    val onvifPass: String? = null,
    val supportsPtz: Boolean = false,
    val channels: List<SwitchChannel> = emptyList(),
    val faultMessage: String? = null,
    val recentEventsSec: List<Long> = emptyList(),
    val recentLockEntries: List<LockEntryEvent> = emptyList(),
    val modeCapabilities: List<DeviceModeCapability> = emptyList(),
    val rangeCapabilities: List<DeviceRangeCapability> = emptyList(),
    val toggleCapabilities: List<DeviceToggleCapability> = emptyList(),
    val customButtons: List<DeviceCustomButton> = emptyList(),
    val onOffRetrievable: Boolean = true,
    val onOffSplit: Boolean = false,
    val speakerPlayback: SpeakerPlaybackState? = null
) {
    val isMultiGang: Boolean
        get() = channels.size >= 2

    fun formatChannelsStatus(): String {
        if (channels.isEmpty()) return statusText
        val active = channels.filter { it.isOn }
        return when (active.size) {
            0 -> "Всё выключено"
            1 -> "Вкл: ${active.first().label}"
            channels.size -> "Всё включено (${channels.size})"
            else -> "Вкл (${active.size}): ${active.joinToString(", ") { it.label }}"
        }
    }
    val isMerged: Boolean
        get() = linkedSources.map { it.ecosystem }.distinct().size > 1

    val isProtectedBreaker: Boolean
        get() = category == DeviceCategory.BREAKER ||
            name.contains("breaker", ignoreCase = true) ||
            name.contains("автомат", ignoreCase = true) ||
            name.contains("рубильник", ignoreCase = true)

    val powerKw: Double?
        get() = powerWatts?.div(1000.0)

    fun formatPowerKw(): String? = powerWatts?.let { watts ->
        val kw = watts / 1000.0
        if (watts > 0.0 && watts < 100.0) {
            String.format(java.util.Locale.US, "%.3f кВт", kw)
        } else {
            String.format(java.util.Locale.US, "%.2f кВт", kw)
        }
    }

    fun formatLastUpdated(nowMs: Long = System.currentTimeMillis()): String? {
        val tsSec = lastUpdatedSec?.takeIf { it > 1_500_000_000L } ?: return null
        val tsMs = tsSec * 1000L
        val diffSec = ((nowMs - tsMs) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 90L -> "только что"
            diffSec < 3600L -> "${diffSec / 60L} мин назад"
            diffSec < 86400L -> {
                val hhmm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(tsMs))
                "${diffSec / 3600L} ч назад ($hhmm)"
            }
            else -> java.text.SimpleDateFormat("dd.MM в HH:mm", java.util.Locale.getDefault()).format(java.util.Date(tsMs))
        }
    }

    fun bindingFor(ecosystem: Ecosystem): DeviceSourceBinding? =
        linkedSources.firstOrNull { it.ecosystem == ecosystem }

    companion object {
        fun formatEventDateTime(tsSec: Long, nowMs: Long = System.currentTimeMillis()): String {
            val tsMs = tsSec * 1000L
            val ru = java.util.Locale("ru", "RU")
            val calNow = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
            val calTs = java.util.Calendar.getInstance().apply { timeInMillis = tsMs }
            val hhmm = java.text.SimpleDateFormat("HH:mm", ru).format(java.util.Date(tsMs))
            val sameYear = calNow.get(java.util.Calendar.YEAR) == calTs.get(java.util.Calendar.YEAR)
            val dayDiff = calNow.get(java.util.Calendar.DAY_OF_YEAR) - calTs.get(java.util.Calendar.DAY_OF_YEAR)
            return when {
                sameYear && dayDiff == 0 -> "Сегодня в $hhmm"
                sameYear && dayDiff == 1 -> "Вчера в $hhmm"
                else -> java.text.SimpleDateFormat("d MMM в HH:mm", ru).format(java.util.Date(tsMs))
            }
        }

        fun formatExactDateTime(tsSec: Long): String =
            java.text.SimpleDateFormat("dd.MM.yyyy, HH:mm:ss", java.util.Locale("ru", "RU"))
                .format(java.util.Date(tsSec * 1000L))
    }
}

@Serializable
data class CameraConfig(
    val id: String,
    val name: String,
    val home: HomeLocation,
    val room: String,
    val ecosystem: Ecosystem,
    val rtspUrl: String = "",
    val onvifUrl: String = "",
    val username: String = "admin",
    val password: String = "",
    val supportsPtz: Boolean = false,
    val xiaomiDid: String = "",
    val xiaomiModel: String = "",
    val xiaomiServer: String = "",
    val localIp: String = "",
    val haEntityId: String = ""
)

@Serializable
data class SmartScenario(
    val id: String,
    val name: String,
    val description: String = "",
    val source: Ecosystem,
    val home: HomeLocation = HomeLocation.ALL,
    val isCustomMultiEco: Boolean = false,
    val actions: List<ScenarioActionSpec> = emptyList()
)

@Serializable
data class ScenarioActionSpec(
    val targetDeviceUid: String,
    val deviceName: String,
    val turnOn: Boolean
)

data class ConnectorStatus(
    val ecosystem: Ecosystem,
    val isConfigured: Boolean = false,
    val isConnected: Boolean = false,
    val deviceCount: Int = 0,
    val message: String = "Не подключено",
    val lastSyncTime: Long = 0L
)

@Serializable
data class GoogleHomeDeviceConfig(
    val id: String,
    val name: String,
    val home: HomeLocation = HomeLocation.DEFAULT,
    val room: String = "Гостиная",
    val localIp: String = "",
    val port: Int = 8008,
    val modelName: String = "Google Cast",
    val category: DeviceCategory = DeviceCategory.SPEAKER,
    val sdmDeviceName: String = ""
)

@Serializable
data class HonorDeviceConfig(
    val id: String,
    val name: String,
    val home: HomeLocation = HomeLocation.DEFAULT,
    val room: String = "Гостиная",
    val brandLine: String = "Honor Choice", // "Honor" or "Honor Choice"
    val category: DeviceCategory = DeviceCategory.OTHER,
    val localIp: String = "",
    val bleAddress: String = "",
    val modelName: String = "",
    val protocol: String = "Wi-Fi / HiLink" // "Wi-Fi / HiLink", "BLE", "Matter"
)
