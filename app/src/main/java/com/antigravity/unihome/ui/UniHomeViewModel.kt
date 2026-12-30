package com.antigravity.unihome.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.antigravity.unihome.BuildConfig
import com.antigravity.unihome.UniHomeApplication
import com.antigravity.unihome.connectors.BleGatewayEvent
import com.antigravity.unihome.connectors.BleLockGatewayParser
import com.antigravity.unihome.connectors.BleSmartDevice
import com.antigravity.unihome.connectors.DiscoveredBleGateway
import com.antigravity.unihome.connectors.DiscoveredGoogleHomeDevice
import com.antigravity.unihome.connectors.DiscoveredHomeAssistantServer
import com.antigravity.unihome.connectors.DiscoveredHonorDevice
import com.antigravity.unihome.connectors.DiscoveredOnvifCamera
import com.antigravity.unihome.connectors.DiscoveredUgoosBox
import com.antigravity.unihome.connectors.EircLoginResult
import com.antigravity.unihome.connectors.EircTwoFactorChallenge
import com.antigravity.unihome.connectors.TuyaQrChallenge
import com.antigravity.unihome.connectors.XiaomiAuthSession
import com.antigravity.unihome.connectors.XiaomiCameraState
import com.antigravity.unihome.connectors.XiaomiCameraStreamResult
import com.antigravity.unihome.data.DeviceMerger
import com.antigravity.unihome.data.EircAutoSubmitWorker
import com.antigravity.unihome.data.FamilyProfileManager
import com.antigravity.unihome.data.PowerChartState
import com.antigravity.unihome.data.PowerPoint
import com.antigravity.unihome.data.SpeakerSleepTimerLogic
import com.antigravity.unihome.data.SpeakerSleepTimerRecord
import com.antigravity.unihome.data.SpeakerSleepTimerScheduler
import com.antigravity.unihome.data.TemperatureChartState
import com.antigravity.unihome.data.TemperatureHistoryLogic
import com.antigravity.unihome.model.*
import com.antigravity.unihome.update.AppReleaseInfo
import com.antigravity.unihome.update.AppUpdater
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlacementUndoSnapshot(
    val previousOverrides: Map<String, DevicePlacementOverride>,
    val description: String
)

data class UniHomeUiState(
    val selectedHome: HomeLocation = HomeLocation.ALL,
    val selectedCategory: DeviceCategory? = null,
    val onlyOfflineFilter: Boolean = false,
    val searchQuery: String = "",
    val devices: List<UnifiedDevice> = emptyList(),
    val customRooms: Map<String, List<String>> = emptyMap(),
    val scenarios: List<SmartScenario> = emptyList(),
    val cameras: List<CameraConfig> = emptyList(),
    val statuses: Map<Ecosystem, ConnectorStatus> = emptyMap(),
    val isSyncing: Boolean = false,
    val isScanningOnvif: Boolean = false,
    val discoveredCameras: List<DiscoveredOnvifCamera> = emptyList(),
    val activeCloudStreams: Map<String, XiaomiCameraStreamResult> = emptyMap(),
    val loadingCameraIds: Set<String> = emptySet(),
    val xiaomiCameraStates: Map<String, XiaomiCameraState> = emptyMap(),
    val isScanningBle: Boolean = false,
    val isSyncingBleLock: Boolean = false,
    val isRefreshingLockHistory: Boolean = false,
    val discoveredBle: List<BleSmartDevice> = emptyList(),
    val xiaomiRegions: List<String> = listOf("ru", "cn", "de"),
    val pendingXiaomiVerificationUrl: String? = null,
    val dedupEnabled: Boolean = true,
    val toastMessage: String? = null,
    val undoSnapshot: PlacementUndoSnapshot? = null,
    val activeDeviceDetail: UnifiedDevice? = null,
    val activeTemperatureChart: TemperatureChartState? = null,
    val activePowerChart: PowerChartState? = null,
    val pendingBreakerConfirm: UnifiedDevice? = null,
    val rebootingCameraIds: Set<String> = emptySet(),
    val pendingTuyaQr: TuyaQrChallenge? = null,
    val isRequestingTuyaQr: Boolean = false,
    val speakerSleepTimersEndAtMs: Map<String, Long> = emptyMap(),
    val speakerSleepTimerRecords: Map<String, SpeakerSleepTimerRecord> = emptyMap(),
    val timerClockMs: Long = System.currentTimeMillis(),
    // Private GitHub Self-Update & Auto-Update
    val autoUpdateEnabled: Boolean = true,
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Int = 0,
    val availableUpdate: AppReleaseInfo? = null,
    val updateStatusMessage: String = "Текущая версия: v${BuildConfig.VERSION_NAME}",
    val dismissUpdateBanner: Boolean = false,
    // Ugoos / Android TV Local ADB Connection & BT Remote Battery (Per-Device!)
    val ugoosIp: String = "",
    val ugoosRemoteName: String = "UR02 (Bluetooth)",
    val ugoosRemoteNote: String? = null,
    val isScanningUgoos: Boolean = false,
    val isRefreshingUgoosBattery: Boolean = false,
    val discoveredUgoosBoxes: List<DiscoveredUgoosBox> = emptyList(),
    val ugoosConfigsByUid: Map<String, com.antigravity.unihome.data.SecurePrefs.UgoosBoxConfig> = emptyMap(),
    val ugoosNotesByUid: Map<String, String> = emptyMap(),
    val refreshingUgoosUids: Set<String> = emptySet(),
    // Google Home & Honor / Honor Choice discovery & saved devices
    val isScanningGoogleHome: Boolean = false,
    val discoveredGoogleHome: List<DiscoveredGoogleHomeDevice> = emptyList(),
    val googleHomeDevices: List<GoogleHomeDeviceConfig> = emptyList(),
    val isScanningHonor: Boolean = false,
    val discoveredHonor: List<DiscoveredHonorDevice> = emptyList(),
    val honorDevices: List<HonorDeviceConfig> = emptyList(),
    // Home Assistant discovery
    val isScanningHomeAssistant: Boolean = false,
    val discoveredHomeAssistant: List<DiscoveredHomeAssistantServer> = emptyList(),
    // Local LAN BLE Lock Gateway (E30BleGateway)
    val bleGatewayUrl: String = "",
    val bleGatewayPaired: Boolean = false,
    val bleGatewayStatusText: String = "",
    val isScanningBleGateway: Boolean = false,
    val isPairingBleGateway: Boolean = false,
    val isProvisioningBleGateway: Boolean = false,
    val discoveredBleGateways: List<DiscoveredBleGateway> = emptyList(),
    val bleGatewayRecentEvents: List<BleGatewayEvent> = emptyList(),
    // First-launch Onboarding Wizard
    val onboardingCompleted: Boolean = true,
    // ЕИРЦ СПб (ikus.pesc.ru) Monthly Auto-Submit of SAURES T1/T2 Readings
    val eircAccountNumber: String = "",
    val eircAutoSubmitEnabled: Boolean = false,
    val eircConnected: Boolean = false,
    val eircLastSubmitText: String = "",
    val eircLastSubmitError: String = "",
    val isSubmittingEirc: Boolean = false,
    val pendingEirc2fa: EircTwoFactorChallenge? = null
)

class UniHomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as UniHomeApplication
    private val repo = app.repository
    val prefs = app.prefs
    private var undoTimerJob: Job? = null
    private var tuyaQrPollJob: Job? = null
    private var speakerTimerTickJob: Job? = null
    private var speakerLivePollJob: Job? = null
    private var initialBleLockSyncTriggered = false

    private data class PendingDeviceMutation(
        val expiresAtMs: Long,
        val isOn: Boolean? = null,
        val statusText: String? = null,
        val modes: Map<String, String> = emptyMap(),
        val ranges: Map<String, Double> = emptyMap(),
        val toggles: Map<String, Boolean> = emptyMap()
    )

    private val pendingMutations = mutableMapOf<String, PendingDeviceMutation>()

    private fun recordPendingMode(uid: String, instance: String, value: String, isOn: Boolean? = null, statusText: String? = null) {
        val prev = pendingMutations[uid]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }
        pendingMutations[uid] = PendingDeviceMutation(
            expiresAtMs = System.currentTimeMillis() + 30_000L,
            isOn = isOn ?: prev?.isOn,
            statusText = statusText ?: prev?.statusText,
            modes = (prev?.modes ?: emptyMap()) + (instance to value),
            ranges = prev?.ranges ?: emptyMap(),
            toggles = prev?.toggles ?: emptyMap()
        )
    }

    private fun recordPendingRange(uid: String, instance: String, value: Double) {
        val prev = pendingMutations[uid]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }
        pendingMutations[uid] = PendingDeviceMutation(
            expiresAtMs = System.currentTimeMillis() + 30_000L,
            isOn = prev?.isOn,
            statusText = prev?.statusText,
            modes = prev?.modes ?: emptyMap(),
            ranges = (prev?.ranges ?: emptyMap()) + (instance to value),
            toggles = prev?.toggles ?: emptyMap()
        )
    }

    private fun recordPendingToggle(uid: String, instance: String, value: Boolean) {
        val prev = pendingMutations[uid]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }
        pendingMutations[uid] = PendingDeviceMutation(
            expiresAtMs = System.currentTimeMillis() + 30_000L,
            isOn = prev?.isOn,
            statusText = prev?.statusText,
            modes = prev?.modes ?: emptyMap(),
            ranges = prev?.ranges ?: emptyMap(),
            toggles = (prev?.toggles ?: emptyMap()) + (instance to value)
        )
    }

    private fun clearPendingField(uid: String, modeInstance: String? = null, rangeInstance: String? = null, toggleInstance: String? = null) {
        val cur = pendingMutations[uid] ?: return
        val nextModes = if (modeInstance != null) cur.modes - modeInstance else cur.modes
        val nextRanges = if (rangeInstance != null) cur.ranges - rangeInstance else cur.ranges
        val nextToggles = if (toggleInstance != null) cur.toggles - toggleInstance else cur.toggles
        if (nextModes.isEmpty() && nextRanges.isEmpty() && nextToggles.isEmpty() && cur.isOn == null) {
            pendingMutations.remove(uid)
        } else {
            pendingMutations[uid] = cur.copy(modes = nextModes, ranges = nextRanges, toggles = nextToggles)
        }
    }

    private fun applyPendingMutations(dev: UnifiedDevice): UnifiedDevice {
        val pending = pendingMutations[dev.uid] ?: return dev
        val now = System.currentTimeMillis()
        if (pending.expiresAtMs <= now) {
            pendingMutations.remove(dev.uid)
            return dev
        }
        val remainingModes = pending.modes.filter { (inst, expected) ->
            dev.modeCapabilities.firstOrNull { it.instance == inst }?.currentValue != expected
        }
        val remainingRanges = pending.ranges.filter { (inst, expected) ->
            val actual = dev.rangeCapabilities.firstOrNull { it.instance == inst }?.currentValue
            actual == null || kotlin.math.abs(actual - expected) > 0.01
        }
        val remainingToggles = pending.toggles.filter { (inst, expected) ->
            dev.toggleCapabilities.firstOrNull { it.instance == inst }?.currentValue != expected
        }
        val remainingIsOn = pending.isOn?.takeIf { dev.isOn != it }
        if (remainingModes.isEmpty() && remainingRanges.isEmpty() && remainingToggles.isEmpty() && remainingIsOn == null) {
            pendingMutations.remove(dev.uid)
            return dev
        }
        pendingMutations[dev.uid] = pending.copy(
            isOn = remainingIsOn,
            modes = remainingModes,
            ranges = remainingRanges,
            toggles = remainingToggles
        )
        return dev.copy(
            isOn = remainingIsOn ?: dev.isOn,
            statusText = if (remainingModes.containsKey("thermostat") && pending.statusText != null) pending.statusText else dev.statusText,
            modeCapabilities = if (remainingModes.isEmpty()) dev.modeCapabilities else dev.modeCapabilities.map { cap ->
                remainingModes[cap.instance]?.let { cap.copy(currentValue = it) } ?: cap
            },
            rangeCapabilities = if (remainingRanges.isEmpty()) dev.rangeCapabilities else dev.rangeCapabilities.map { cap ->
                remainingRanges[cap.instance]?.let { cap.copy(currentValue = it) } ?: cap
            },
            toggleCapabilities = if (remainingToggles.isEmpty()) dev.toggleCapabilities else dev.toggleCapabilities.map { cap ->
                remainingToggles[cap.instance]?.let { cap.copy(currentValue = it) } ?: cap
            }
        )
    }

    private val _state = MutableStateFlow(
        run {
            val savedTimers = prefs.getSpeakerSleepTimerRecords()
            UniHomeUiState(
                cameras = prefs.getCameras(),
                customRooms = prefs.getCustomRooms(),
                xiaomiRegions = prefs.getXiaomiRegions(),
                dedupEnabled = prefs.deduplicationEnabled,
                autoUpdateEnabled = prefs.autoUpdateEnabled,
                speakerSleepTimerRecords = savedTimers,
                speakerSleepTimersEndAtMs = SpeakerSleepTimerLogic.toEndAtMap(savedTimers),
                timerClockMs = System.currentTimeMillis(),
                ugoosIp = prefs.ugoosIp,
                ugoosRemoteName = prefs.getCachedUgoosRemoteName(),
                ugoosConfigsByUid = prefs.getUgoosBoxConfigs(),
                googleHomeDevices = prefs.getGoogleHomeDevices(),
                honorDevices = prefs.getHonorDevices(),
                bleGatewayUrl = prefs.bleGatewayUrl,
                bleGatewayPaired = prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank(),
                bleGatewayStatusText = if (prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank()) "Привязан к ${prefs.bleGatewayUrl}" else "",
                onboardingCompleted = prefs.onboardingCompleted,
                eircAccountNumber = prefs.eircAccountNumber,
                eircAutoSubmitEnabled = prefs.eircAutoSubmitEnabled,
                eircConnected = prefs.eircAuthToken.isNotBlank() || prefs.eircVerifiedToken.isNotBlank(),
                eircLastSubmitText = prefs.eircLastSubmitText,
                eircLastSubmitError = prefs.eircLastSubmitError
            )
        }
    )
    val state: StateFlow<UniHomeUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            AppUpdater.cleanupCachedApks(app)
        }
        if (_state.value.speakerSleepTimerRecords.isNotEmpty()) {
            _state.value.speakerSleepTimerRecords.values.forEach { rec ->
                SpeakerSleepTimerScheduler.schedule(app, rec)
            }
            ensureSpeakerTimerTickerRunning()
        }
        syncAll()
        startLiveTelemetryTicker()
        if (prefs.autoUpdateEnabled) {
            viewModelScope.launch {
                delay(2_500L)
                checkForUpdates(silent = true)
            }
        }
    }

    /**
     * Periodically refreshes live cloud telemetry (Breaker kW load, voltage, amps, dacha sensors)
     * silently in the background every 12 seconds when Yandex or Tuya is connected.
     */
    private fun startLiveTelemetryTicker() {
        viewModelScope.launch {
            var tick = 0
            while (true) {
                delay(12_000L)
                tick++
                val hasTelemetryCloud = prefs.yandexToken.isNotBlank() ||
                    prefs.getTuyaSharingSession() != null ||
                    (prefs.tuyaAccessId.isNotBlank() && prefs.tuyaAccessSecret.isNotBlank()) ||
                    prefs.xiaomiServiceToken.isNotBlank()
                if (hasTelemetryCloud && !_state.value.isSyncing) {
                    // Refresh fast clouds (Tuya/Yandex) every 12s, and full Xiaomi/vacuum/hub status every ~60s
                    val fastOnly = (tick % 5 != 0)
                    syncAll(silent = true, onlyFastTelemetry = fastOnly)
                }
            }
        }
    }

    fun completeOnboarding() {
        prefs.onboardingCompleted = true
        _state.update { it.copy(onboardingCompleted = true) }
        syncAll()
    }

    fun reopenOnboarding() {
        _state.update { it.copy(onboardingCompleted = false) }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun selectHome(home: HomeLocation) {
        _state.update { it.copy(selectedHome = home, onlyOfflineFilter = false) }
    }

    fun selectCategory(category: DeviceCategory?) {
        _state.update {
            it.copy(
                selectedCategory = if (it.selectedCategory == category) null else category,
                onlyOfflineFilter = false
            )
        }
    }

    fun toggleOfflineFilter() {
        _state.update {
            it.copy(
                onlyOfflineFilter = !it.onlyOfflineFilter,
                selectedCategory = null
            )
        }
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun openDeviceDetail(device: UnifiedDevice?) {
        speakerLivePollJob?.cancel()
        speakerLivePollJob = null
        _state.update { it.copy(activeDeviceDetail = device) }
        if (device?.category == DeviceCategory.DOOR_LOCK) {
            refreshDoorLockHistory(device)
        } else if (device?.category == DeviceCategory.SPEAKER) {
            startSpeakerLivePolling(device)
        } else if (device != null &&
            (device.category == DeviceCategory.TV || device.category == DeviceCategory.CLIMATE_AC) &&
            device.bindingFor(Ecosystem.YANDEX) != null
        ) {
            refreshYandexIrDeviceDetail(device)
            if (repo.isUgoosSetTopBox(device) && repo.getUgoosConfigFor(device)?.ip?.isNotBlank() == true) {
                refreshUgoosRemoteBattery(device, silent = true)
            }
        }
    }

    private fun startSpeakerLivePolling(device: UnifiedDevice) {
        speakerLivePollJob?.cancel()
        speakerLivePollJob = viewModelScope.launch {
            while (true) {
                val active = _state.value.activeDeviceDetail
                if (active == null || active.uid != device.uid) break
                val live = repo.probeSpeakerLive(active, readYandexWebCookies())
                if (live != null) {
                    applySpeakerLiveState(device.uid, live)
                }
                delay(3_000L)
            }
        }
    }

    private fun applySpeakerLiveState(deviceUid: String, live: com.antigravity.unihome.connectors.SpeakerLiveState) {
        val pb = live.toPlaybackState()
        val label = live.formatStatusLabel()
        _state.update { st ->
            st.copy(
                devices = st.devices.map { d ->
                    if (d.uid == deviceUid) d.copy(isOn = live.isActive, statusText = label, speakerPlayback = pb) else d
                },
                activeDeviceDetail = st.activeDeviceDetail?.let { d ->
                    if (d.uid == deviceUid) d.copy(isOn = live.isActive, statusText = label, speakerPlayback = pb) else d
                }
            )
        }
    }

    private fun refreshYandexIrDeviceDetail(device: UnifiedDevice) {
        viewModelScope.launch {
            val cookies = readYandexWebCookies()
            if (cookies.isNullOrBlank()) return@launch
            repo.enrichYandexDeviceFromQuasar(device, cookies).onSuccess { enriched ->
                val patched = applyPendingMutations(enriched)
                _state.update { st ->
                    st.copy(
                        devices = st.devices.map { if (it.uid == patched.uid) patched else it },
                        activeDeviceDetail = if (st.activeDeviceDetail?.uid == patched.uid) patched else st.activeDeviceDetail
                    )
                }
            }
        }
    }

    fun refreshDoorLockHistory(device: UnifiedDevice, manual: Boolean = false) {
        if (device.category != DeviceCategory.DOOR_LOCK) return
        val prevLatestTs = device.recentLockEntries.firstOrNull()?.timestampSec ?: 0L
        viewModelScope.launch {
            _state.update { it.copy(isRefreshingLockHistory = true) }
            val res = repo.refreshDoorLockFromCloud(device)
            res.fold(
                onSuccess = { updated ->
                    val newLatestTs = updated.recentLockEntries.firstOrNull()?.timestampSec ?: 0L
                    val msg = if (!manual) {
                        null
                    } else if (newLatestTs > prevLatestTs) {
                        "Журнал замка обновлён"
                    } else {
                        "Новых событий в Mi Cloud нет (откройте Mi Home рядом с замком для выгрузки по Bluetooth)"
                    }
                    _state.update { st ->
                        st.copy(
                            isRefreshingLockHistory = false,
                            devices = st.devices.map { if (it.uid == updated.uid) updated else it },
                            activeDeviceDetail = if (st.activeDeviceDetail?.uid == updated.uid) updated else st.activeDeviceDetail,
                            toastMessage = msg ?: st.toastMessage
                        )
                    }
                },
                onFailure = { err ->
                    _state.update { st ->
                        st.copy(
                            isRefreshingLockHistory = false,
                            toastMessage = if (manual) "Ошибка обновления замка: ${err.message ?: "нет связи с Mi Cloud"}" else st.toastMessage
                        )
                    }
                }
            )
        }
    }

    fun openTemperatureChart(device: UnifiedDevice) {
        _state.update {
            it.copy(
                activeTemperatureChart = TemperatureChartState(
                    deviceUid = device.uid,
                    deviceName = device.name,
                    isLoading = true,
                    points = device.temperature?.let { t ->
                        listOf(com.antigravity.unihome.data.TemperaturePoint(System.currentTimeMillis(), t))
                    }.orEmpty(),
                    sourceLabel = "Загрузка истории с 00:00..."
                )
            )
        }
        viewModelScope.launch {
            val (points, source) = repo.fetchSensorTemperatureHistoryToday(device, readYandexWebCookies())
            _state.update { st ->
                val cur = st.activeTemperatureChart
                if (cur != null && cur.deviceUid == device.uid) {
                    st.copy(
                        activeTemperatureChart = cur.copy(
                            isLoading = false,
                            points = points,
                            sourceLabel = source,
                            errorMessage = if (points.size <= 1) {
                                "Фоновый сбор включён (раз в 15 мин) — график с 00:00 будет заполняться автоматически даже при закрытом приложении."
                            } else null
                        )
                    )
                } else st
            }
        }
    }

    fun closeTemperatureChart() {
        _state.update { it.copy(activeTemperatureChart = null) }
    }

    fun openPowerChart(device: UnifiedDevice) {
        val initWatts = if (device.isOnline) (device.powerWatts ?: 0.0) else 0.0
        _state.update {
            it.copy(
                activePowerChart = PowerChartState(
                    deviceUid = device.uid,
                    deviceName = device.name,
                    isLoading = true,
                    points = listOf(PowerPoint(System.currentTimeMillis(), initWatts)),
                    totalKwhToday = 0.0,
                    sourceLabel = "Загрузка потребления с 00:00..."
                )
            )
        }
        viewModelScope.launch {
            val (points, totalKwh, source) = repo.fetchDevicePowerHistoryToday(device, readYandexWebCookies())
            _state.update { st ->
                val cur = st.activePowerChart
                if (cur != null && cur.deviceUid == device.uid) {
                    st.copy(
                        activePowerChart = cur.copy(
                            isLoading = false,
                            points = points,
                            totalKwhToday = totalKwh,
                            sourceLabel = source,
                            errorMessage = if (points.size <= 1) {
                                "Фоновый сбор включён (раз в 15 мин) — график с 00:00 будет заполняться автоматически даже при закрытом приложении."
                            } else null
                        )
                    )
                } else st
            }
        }
    }

    fun closePowerChart() {
        _state.update { it.copy(activePowerChart = null) }
    }

    fun setDeduplication(enabled: Boolean) {
        prefs.deduplicationEnabled = enabled
        _state.update { it.copy(dedupEnabled = enabled) }
        syncAll()
    }

    fun syncAll(silent: Boolean = false, onlyFastTelemetry: Boolean = false) {
        viewModelScope.launch {
            if (!silent) {
                _state.update { it.copy(isSyncing = true) }
            }
            val snap = repo.syncAll(
                onlyFastTelemetry = onlyFastTelemetry,
                yandexWebCookies = readYandexWebCookies()
            )
            // Restore persisted BLE battery/status onto Xiaomi Door Lock cards if cloud didn't report battery yet
            val enrichedDevices = snap.devices.map { dev ->
                val withLock = if (dev.category == DeviceCategory.DOOR_LOCK) {
                    val savedBatt = prefs.getCachedLockBattery(dev.uid)
                    val savedStatus = prefs.getCachedLockStatus(dev.uid)
                    val effectiveBatt = dev.battery ?: savedBatt
                    if (effectiveBatt != null && dev.battery != null) {
                        prefs.saveCachedLockTelemetry(dev.uid, dev.battery, null)
                    }
                    dev.copy(
                        battery = effectiveBatt,
                        statusText = if (!savedStatus.isNullOrBlank() && !dev.isOnline) savedStatus else dev.statusText
                    )
                } else dev
                applyPendingMutations(withLock)
            }
            _state.update { current ->
                val updatedDetail = current.activeDeviceDetail?.let { active ->
                    enrichedDevices.firstOrNull { it.uid == active.uid }
                }
                val updatedPendingBreaker = current.pendingBreakerConfirm?.let { pending ->
                    enrichedDevices.firstOrNull { it.uid == pending.uid } ?: pending
                }
                current.copy(
                    devices = enrichedDevices,
                    scenarios = snap.scenarios,
                    statuses = snap.statuses,
                    cameras = prefs.getCameras(),
                    customRooms = prefs.getCustomRooms(),
                    xiaomiRegions = prefs.getXiaomiRegions(),
                    pendingXiaomiVerificationUrl = snap.xiaomiVerificationUrl ?: current.pendingXiaomiVerificationUrl,
                    isSyncing = false,
                    activeDeviceDetail = updatedDetail,
                    pendingBreakerConfirm = updatedPendingBreaker
                )
            }
            if (!onlyFastTelemetry && !initialBleLockSyncTriggered && enrichedDevices.any { it.category == DeviceCategory.DOOR_LOCK }) {
                initialBleLockSyncTriggered = true
                refreshXiaomiLocksViaBle(silent = true)
            }
        }
    }

    // =========================================================================
    // DRAG-AND-DROP & PERSISTENT ROOM / HOME PLACEMENT
    // =========================================================================

    fun moveDevice(device: UnifiedDevice, targetHome: HomeLocation, targetRoom: String) {
        val cleanHome = if (targetHome == HomeLocation.ALL) device.home else targetHome
        val cleanRoom = targetRoom.trim().ifBlank { "Без комнаты" }
        if (device.home == cleanHome && device.room.equals(cleanRoom, ignoreCase = true)) {
            return
        }

        val prev = prefs.getPlacementOverrides()
        val updated = prev.toMutableMap()
        val maxSort = _state.value.devices
            .filter { it.home == cleanHome && it.room == cleanRoom }
            .maxOfOrNull { it.sortOrder } ?: 0

        val placement = DevicePlacementOverride(
            home = cleanHome,
            room = cleanRoom,
            sortOrder = maxSort + 10
        )
        updated[device.uid] = placement
        updated[DeviceMerger.placementKeyForName(device.name)] = placement
        prefs.savePlacementOverrides(updated)

        // Ensure custom room stays listed if user dropped into a new room
        ensureRoomRegistered(cleanHome, cleanRoom)

        val reordered = DeviceMerger.applyPlacementsAndFavorites(
            devices = _state.value.devices,
            placements = updated,
            favorites = prefs.getFavorites()
        )
        val newDetail = _state.value.activeDeviceDetail?.let { cur ->
            reordered.firstOrNull { it.uid == cur.uid }
        }
        val moveDesc = "«${device.name}» → ${cleanHome.displayName} • $cleanRoom"
        _state.update {
            it.copy(
                devices = reordered,
                activeDeviceDetail = newDetail,
                toastMessage = moveDesc,
                undoSnapshot = PlacementUndoSnapshot(prev, moveDesc)
            )
        }
        scheduleUndoAutoDismiss()
    }

    fun reorderDeviceOnto(draggedUid: String, targetUid: String) {
        if (draggedUid == targetUid) return
        val devices = _state.value.devices
        val dragged = devices.firstOrNull { it.uid == draggedUid } ?: return
        val target = devices.firstOrNull { it.uid == targetUid } ?: return

        val prev = prefs.getPlacementOverrides()
        val updated = prev.toMutableMap()

        val targetRoomList = devices
            .filter { it.home == target.home && it.room == target.room && it.uid != draggedUid }
            .toMutableList()
        val insertIdx = targetRoomList.indexOfFirst { it.uid == targetUid }.coerceAtLeast(0)
        targetRoomList.add(insertIdx, dragged.copy(home = target.home, room = target.room))

        targetRoomList.forEachIndexed { index, dev ->
            val ov = DevicePlacementOverride(home = target.home, room = target.room, sortOrder = index * 10)
            updated[dev.uid] = ov
            updated[DeviceMerger.placementKeyForName(dev.name)] = ov
        }
        prefs.savePlacementOverrides(updated)

        val reordered = DeviceMerger.applyPlacementsAndFavorites(
            devices = devices,
            placements = updated,
            favorites = prefs.getFavorites()
        )
        val desc = if (dragged.home != target.home || dragged.room != target.room) {
            "«${dragged.name}» → ${target.home.displayName} • ${target.room}"
        } else {
            "Порядок «${dragged.name}» обновлён"
        }
        _state.update {
            it.copy(
                devices = reordered,
                toastMessage = desc,
                undoSnapshot = PlacementUndoSnapshot(prev, desc)
            )
        }
        scheduleUndoAutoDismiss()
    }

    private fun scheduleUndoAutoDismiss() {
        undoTimerJob?.cancel()
        undoTimerJob = viewModelScope.launch {
            delay(15_000L)
            _state.update { it.copy(undoSnapshot = null) }
        }
    }

    fun undoLastMove() {
        undoTimerJob?.cancel()
        val snap = _state.value.undoSnapshot ?: return
        prefs.savePlacementOverrides(snap.previousOverrides)
        val restored = DeviceMerger.applyPlacementsAndFavorites(
            devices = _state.value.devices,
            placements = snap.previousOverrides,
            favorites = prefs.getFavorites()
        )
        _state.update {
            it.copy(
                devices = restored,
                undoSnapshot = null,
                toastMessage = "Перемещение отменено"
            )
        }
    }

    fun addCustomRoom(home: HomeLocation, roomName: String) {
        val cleanHome = if (home == HomeLocation.ALL) HomeLocation.DEFAULT else home
        val clean = roomName.trim()
        if (clean.isBlank()) return
        ensureRoomRegistered(cleanHome, clean)
        _state.update {
            it.copy(
                customRooms = prefs.getCustomRooms(),
                toastMessage = "Комната «$clean» добавлена в ${cleanHome.displayName}"
            )
        }
    }

    private fun ensureRoomRegistered(home: HomeLocation, room: String) {
        val current = prefs.getCustomRooms().toMutableMap()
        val list = current[home.name]?.toMutableList() ?: mutableListOf()
        if (list.none { it.equals(room, ignoreCase = true) }) {
            list.add(room)
            current[home.name] = list
            prefs.saveCustomRooms(current)
        }
    }

    fun resetAllPlacements() {
        prefs.clearPlacementOverrides()
        _state.update { it.copy(undoSnapshot = null, toastMessage = "Расположение карточек сброшено") }
        syncAll()
    }

    fun toggleFavorite(device: UnifiedDevice) {
        val favs = prefs.getFavorites().toMutableSet()
        val nameKey = DeviceMerger.placementKeyForName(device.name)
        val willBeFav = !device.isFavorite
        if (willBeFav) {
            favs.add(device.uid)
            favs.add(nameKey)
        } else {
            favs.remove(device.uid)
            favs.remove(nameKey)
        }
        prefs.saveFavorites(favs)

        _state.update { st ->
            st.copy(
                devices = st.devices.map { if (it.uid == device.uid) it.copy(isFavorite = willBeFav) else it },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) {
                    st.activeDeviceDetail.copy(isFavorite = willBeFav)
                } else st.activeDeviceDetail,
                toastMessage = if (willBeFav) "Добавлено в Избранное" else "Убрано из Избранного"
            )
        }
    }

    fun isCameraFavorite(camera: CameraConfig, devices: List<UnifiedDevice>): Boolean {
        val matched = devices.firstOrNull { dev ->
            dev.category == DeviceCategory.CAMERA &&
                findMatchingCameraConfig(dev, listOf(camera)) != null &&
                (dev.uid == camera.id ||
                    (camera.xiaomiDid.isNotBlank() && dev.bindingFor(Ecosystem.MI_HOME)?.externalId == camera.xiaomiDid) ||
                    (dev.primarySource == camera.ecosystem && dev.home == camera.home))
        }
        if (matched != null) return matched.isFavorite
        val favs = prefs.getFavorites()
        return camera.id in favs || DeviceMerger.placementKeyForName(camera.name) in favs
    }

    fun toggleCameraFavorite(camera: CameraConfig) {
        val devices = _state.value.devices
        val matched = devices.firstOrNull { dev ->
            dev.category == DeviceCategory.CAMERA &&
                (dev.uid == camera.id ||
                    (camera.xiaomiDid.isNotBlank() && dev.bindingFor(Ecosystem.MI_HOME)?.externalId == camera.xiaomiDid) ||
                    (dev.primarySource == camera.ecosystem && dev.home == camera.home))
        }
        val favs = prefs.getFavorites().toMutableSet()
        val currentlyFav = matched?.isFavorite ?: (camera.id in favs || DeviceMerger.placementKeyForName(camera.name) in favs)
        val willBeFav = !currentlyFav

        val allKeys = buildSet {
            add(camera.id)
            add(DeviceMerger.placementKeyForName(camera.name))
            if (camera.xiaomiDid.isNotBlank()) add("xiaomi_${camera.xiaomiDid}")
            if (matched != null) {
                add(matched.uid)
                add(DeviceMerger.placementKeyForName(matched.name))
            }
        }
        if (willBeFav) favs.addAll(allKeys) else favs.removeAll(allKeys)
        prefs.saveFavorites(favs)

        _state.update { st ->
            st.copy(
                devices = st.devices.map { dev ->
                    if (matched != null && dev.uid == matched.uid) dev.copy(isFavorite = willBeFav) else dev
                },
                activeDeviceDetail = if (matched != null && st.activeDeviceDetail?.uid == matched.uid) {
                    st.activeDeviceDetail.copy(isFavorite = willBeFav)
                } else st.activeDeviceDetail,
                toastMessage = if (willBeFav) "«${camera.name}» добавлена в Избранное" else "«${camera.name}» убрана из Избранного"
            )
        }
    }

    // =========================================================================
    // DEVICE & GROUP CONTROLS
    // =========================================================================

    fun toggleDevice(device: UnifiedDevice, forceConfirmed: Boolean = false) {
        val nextOn = !(device.isOn ?: false)
        // Accidental shutoff protection for Breaker (circuit breaker / main switch)
        if (device.isProtectedBreaker && !nextOn && !forceConfirmed) {
            _state.update { it.copy(pendingBreakerConfirm = device) }
            return
        }
        val optimisticUpdated = if (device.isMultiGang) {
            val nextChannels = device.channels.map { it.copy(isOn = nextOn) }
            val draft = device.copy(isOn = nextOn, channels = nextChannels)
            draft.copy(statusText = draft.formatChannelsStatus())
        } else if (device.category == DeviceCategory.HUB) {
            device.copy(
                isOn = nextOn,
                statusText = if (nextOn) "Подсветка включена" else "Подсветка выключена"
            )
        } else {
            device.copy(isOn = nextOn)
        }
        _state.update { st ->
            st.copy(
                devices = st.devices.map {
                    if (it.uid == device.uid) optimisticUpdated else it
                },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) {
                    optimisticUpdated
                } else st.activeDeviceDetail,
                pendingBreakerConfirm = if (st.pendingBreakerConfirm?.uid == device.uid) null else st.pendingBreakerConfirm
            )
        }
        viewModelScope.launch {
            val res = repo.toggleDevice(device, nextOn)
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err ->
                    _state.update { st ->
                        st.copy(
                            devices = st.devices.map {
                                if (it.uid == device.uid) device else it
                            },
                            activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) device else st.activeDeviceDetail,
                            toastMessage = err.message ?: "Ошибка управления"
                        )
                    }
                }
            )
        }
    }

    fun toggleSwitchChannel(device: UnifiedDevice, channel: SwitchChannel) {
        val nextOn = !channel.isOn
        val nextChannels = device.channels.map { ch ->
            if (ch.code == channel.code) ch.copy(isOn = nextOn) else ch
        }
        val updatedDraft = device.copy(
            isOn = nextChannels.any { it.isOn },
            channels = nextChannels
        )
        val updated = updatedDraft.copy(statusText = updatedDraft.formatChannelsStatus())
        _state.update { st ->
            st.copy(
                devices = st.devices.map { if (it.uid == device.uid) updated else it },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) updated else st.activeDeviceDetail
            )
        }
        viewModelScope.launch {
            val res = repo.toggleSwitchChannel(device, channel, nextOn)
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err ->
                    _state.update { st ->
                        st.copy(
                            devices = st.devices.map { if (it.uid == device.uid) device else it },
                            activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) device else st.activeDeviceDetail,
                            toastMessage = err.message ?: "Ошибка управления «${channel.label}»"
                        )
                    }
                }
            )
        }
    }

    fun confirmBreakerShutoff() {
        val target = _state.value.pendingBreakerConfirm ?: return
        _state.update { it.copy(pendingBreakerConfirm = null) }
        toggleDevice(target, forceConfirmed = true)
    }

    fun dismissBreakerConfirm() {
        _state.update { it.copy(pendingBreakerConfirm = null) }
    }

    fun hideDevice(device: UnifiedDevice) {
        val updated = prefs.getHiddenDeviceIds().toMutableSet()
        updated.add(device.uid)
        device.linkedSources.forEach { src ->
            if (src.externalId.isNotBlank()) updated.add(src.externalId)
        }
        prefs.saveHiddenDeviceIds(updated)
        _state.update { st ->
            st.copy(
                devices = st.devices.filterNot { it.uid == device.uid },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) null else st.activeDeviceDetail,
                toastMessage = "«${device.name}» удалено из UniHome"
            )
        }
    }

    fun findPowerSocketForCamera(camera: CameraConfig): UnifiedDevice? {
        val list = _state.value.devices
        return list.firstOrNull { dev ->
            dev.home == camera.home &&
                dev.canToggle &&
                (dev.name.contains("розетка камер", ignoreCase = true) ||
                    (dev.category == DeviceCategory.SOCKET && dev.name.contains("камер", ignoreCase = true)))
        } ?: list.firstOrNull { dev ->
            dev.canToggle && dev.name.contains("розетка камер", ignoreCase = true)
        }
    }

    fun rebootCameraViaSocket(camera: CameraConfig) {
        val socket = findPowerSocketForCamera(camera)
        if (socket == null) {
            _state.update { it.copy(toastMessage = "Розетка питания камеры («розетка камера») не найдена") }
            return
        }
        if (camera.id in _state.value.rebootingCameraIds) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    rebootingCameraIds = it.rebootingCameraIds + camera.id,
                    toastMessage = "Выключаю «${socket.name}» для перезагрузки ${camera.name}..."
                )
            }
            val offRes = repo.toggleDevice(socket, false)
            if (offRes.isFailure) {
                _state.update {
                    it.copy(
                        rebootingCameraIds = it.rebootingCameraIds - camera.id,
                        toastMessage = offRes.exceptionOrNull()?.message
                            ?: "Подключите Дом с Алисой или Tuya для перезагрузки розетки"
                    )
                }
                return@launch
            }
            _state.update { it.copy(toastMessage = "Питание отключено — включаю «${socket.name}» через 5 сек...") }
            delay(5_000L)
            val onRes = repo.toggleDevice(socket, true)
            _state.update {
                it.copy(
                    rebootingCameraIds = it.rebootingCameraIds - camera.id,
                    toastMessage = if (onRes.isSuccess) {
                        "Питание «${camera.name}» восстановлено! Камера загрузится за ~30 сек."
                    } else {
                        "Внимание: не удалось снова включить «${socket.name}» (${onRes.exceptionOrNull()?.message})"
                    }
                )
            }
            syncAll(silent = true)
        }
    }

    fun toggleCategoryMaster(category: DeviceCategory, turnOn: Boolean) {
        val home = _state.value.selectedHome
        val targets = _state.value.devices.filter {
            (home == HomeLocation.ALL || it.home == home) &&
                it.category == category &&
                it.canToggle &&
                (turnOn || !it.isProtectedBreaker)
        }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            var ok = 0
            var fail = 0
            for (d in targets) {
                val res = repo.toggleDevice(d, turnOn)
                if (res.isSuccess) ok++ else fail++
            }
            if (ok > 0) syncAll()
            _state.update {
                it.copy(
                    toastMessage = if (ok > 0) {
                        "${category.label}: ${if (turnOn) "включено" else "выключено"} $ok устр."
                    } else {
                        "Подключите аккаунты во вкладке «Связи» для группового управления"
                    }
                )
            }
        }
    }

    fun setTemperature(device: UnifiedDevice, temp: Double) {
        val clamped = temp.coerceIn(device.minTemp, device.maxTemp)
        _state.update { st ->
            st.copy(
                devices = st.devices.map {
                    if (it.uid == device.uid) it.copy(targetTemperature = clamped) else it
                },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) {
                    st.activeDeviceDetail.copy(targetTemperature = clamped)
                } else st.activeDeviceDetail
            )
        }
        viewModelScope.launch {
            val res = repo.setTargetTemperature(device, clamped)
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message) } }
            )
        }
    }

    fun setDeviceMode(device: UnifiedDevice, instance: String, value: String, label: String) {
        val updatedModes = device.modeCapabilities.map { cap ->
            if (cap.instance == instance) cap.copy(currentValue = value) else cap
        }
        val nextIsOn = if (device.category == DeviceCategory.CLIMATE_AC && device.isOn == false) true else device.isOn
        val nextStatusText = if (device.category == DeviceCategory.CLIMATE_AC && instance == "thermostat") {
            val tempPart = device.targetTemperature?.let { " • Цель ${it.toInt()}°C" }.orEmpty()
            "$label$tempPart"
        } else device.statusText
        recordPendingMode(
            uid = device.uid,
            instance = instance,
            value = value,
            isOn = if (device.category == DeviceCategory.CLIMATE_AC && device.isOn == false) true else null,
            statusText = if (device.category == DeviceCategory.CLIMATE_AC && instance == "thermostat") nextStatusText else null
        )
        val updatedDev = device.copy(
            modeCapabilities = updatedModes,
            isOn = nextIsOn,
            statusText = nextStatusText
        )
        _state.update { st ->
            st.copy(
                devices = st.devices.map { if (it.uid == device.uid) updatedDev else it },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) updatedDev else st.activeDeviceDetail
            )
        }
        viewModelScope.launch {
            val res = repo.setDeviceMode(device, instance, value, label, readYandexWebCookies())
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err ->
                    clearPendingField(device.uid, modeInstance = instance)
                    _state.update { st ->
                        st.copy(
                            devices = st.devices.map { if (it.uid == device.uid) device else it },
                            activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) device else st.activeDeviceDetail,
                            toastMessage = err.message ?: "Ошибка смены режима"
                        )
                    }
                }
            )
        }
    }

    fun sendDeviceRangeCommand(
        device: UnifiedDevice,
        instance: String,
        value: Double,
        relative: Boolean,
        label: String
    ) {
        if (!relative) {
            recordPendingRange(device.uid, instance, value)
            val updatedRanges = device.rangeCapabilities.map { cap ->
                if (cap.instance == instance) cap.copy(currentValue = value) else cap
            }
            val updatedDev = device.copy(rangeCapabilities = updatedRanges)
            _state.update { st ->
                st.copy(
                    devices = st.devices.map { if (it.uid == device.uid) updatedDev else it },
                    activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) updatedDev else st.activeDeviceDetail
                )
            }
        }
        viewModelScope.launch {
            val res = repo.setDeviceRange(device, instance, value, relative, label, readYandexWebCookies())
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err ->
                    if (!relative) clearPendingField(device.uid, rangeInstance = instance)
                    _state.update { it.copy(toastMessage = err.message ?: "Ошибка команды") }
                }
            )
        }
    }

    fun sendDeviceToggleCommand(
        device: UnifiedDevice,
        instance: String,
        nextValue: Boolean,
        label: String
    ) {
        recordPendingToggle(device.uid, instance, nextValue)
        val updatedToggles = device.toggleCapabilities.map { cap ->
            if (cap.instance == instance && cap.retrievable) cap.copy(currentValue = nextValue) else cap
        }
        val updatedDev = device.copy(toggleCapabilities = updatedToggles)
        _state.update { st ->
            st.copy(
                devices = st.devices.map { if (it.uid == device.uid) updatedDev else it },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) updatedDev else st.activeDeviceDetail
            )
        }
        viewModelScope.launch {
            val res = repo.setDeviceToggle(device, instance, nextValue, label, readYandexWebCookies())
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err ->
                    clearPendingField(device.uid, toggleInstance = instance)
                    _state.update { it.copy(toastMessage = err.message ?: "Ошибка команды") }
                }
            )
        }
    }

    fun sendDevicePowerExplicit(device: UnifiedDevice, turnOn: Boolean) {
        val updatedDev = if (device.onOffRetrievable) device.copy(isOn = turnOn) else device
        _state.update { st ->
            st.copy(
                devices = st.devices.map { if (it.uid == device.uid) updatedDev else it },
                activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) updatedDev else st.activeDeviceDetail
            )
        }
        viewModelScope.launch {
            val res = repo.setDevicePowerExplicit(device, turnOn, readYandexWebCookies())
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message ?: "Ошибка питания") } }
            )
        }
    }

    fun pressDeviceCustomButton(device: UnifiedDevice, button: DeviceCustomButton) {
        viewModelScope.launch {
            val res = repo.pressDeviceCustomButton(device, button, readYandexWebCookies())
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message ?: "Ошибка кнопки") } }
            )
        }
    }

    // =========================================================================
    // UGOOS / ANDROID TV BOXES LOCAL ADB CONNECTION, BT REMOTE BATTERY & D-PAD
    // (Per-device so X4, X5M and any future TV boxes work independently!)
    // =========================================================================

    fun getUgoosConfigFor(device: UnifiedDevice) = repo.getUgoosConfigFor(device)

    fun isUgoosSetTopBox(device: UnifiedDevice): Boolean = repo.isUgoosSetTopBox(device)

    fun saveAndConnectUgoosIp(device: UnifiedDevice, rawIp: String) {
        val clean = rawIp.trim().substringBefore(":")
        if (clean.isBlank()) {
            _state.update { it.copy(toastMessage = "Введите IP-адрес приставки «${device.name}»") }
            return
        }
        prefs.saveUgoosIpFor(device.uid, clean, prefs.ugoosPort)
        if (repo.isLegacyDefaultX5Box(device) && prefs.getUgoosBoxConfigs().size <= 1) {
            prefs.ugoosIp = clean
        }
        _state.update { st ->
            st.copy(
                ugoosIp = if (repo.isLegacyDefaultX5Box(device)) clean else st.ugoosIp,
                ugoosConfigsByUid = prefs.getUgoosBoxConfigs(),
                ugoosNotesByUid = st.ugoosNotesByUid - device.uid
            )
        }
        refreshUgoosRemoteBattery(device, silent = false)
    }

    fun clearUgoosIp(device: UnifiedDevice) {
        prefs.clearUgoosBoxConfig(device.uid)
        _state.update { st ->
            st.copy(
                ugoosIp = prefs.ugoosIp,
                ugoosConfigsByUid = prefs.getUgoosBoxConfigs(),
                ugoosNotesByUid = st.ugoosNotesByUid - device.uid,
                discoveredUgoosBoxes = emptyList(),
                toastMessage = "Подключение к «${device.name}» сброшено"
            )
        }
    }

    fun scanUgoosBoxesOnLan(device: UnifiedDevice? = null) {
        if (_state.value.isScanningUgoos) return
        val noteKey = device?.uid ?: "__onboarding__"
        val label = device?.name ?: "ТВ-приставка"
        viewModelScope.launch {
            _state.update { st ->
                st.copy(
                    isScanningUgoos = true,
                    discoveredUgoosBoxes = emptyList(),
                    ugoosNotesByUid = st.ugoosNotesByUid + (noteKey to "Ищу ТВ-приставки в домашней сети Wi-Fi (порт 5555)...")
                )
            }
            val found = repo.discoverUgoosBoxes()
            if (found.size == 1 && device != null) {
                val box = found.first()
                prefs.saveUgoosIpFor(device.uid, box.ip, box.port, box.model)
                if (repo.isLegacyDefaultX5Box(device) && prefs.getUgoosBoxConfigs().size <= 1) {
                    prefs.ugoosIp = box.ip
                }
                _state.update { st ->
                    st.copy(
                        isScanningUgoos = false,
                        discoveredUgoosBoxes = found,
                        ugoosIp = prefs.ugoosIp,
                        ugoosConfigsByUid = prefs.getUgoosBoxConfigs(),
                        ugoosNotesByUid = st.ugoosNotesByUid - noteKey,
                        toastMessage = "Найдена приставка ${box.model} (${box.ip})"
                    )
                }
                refreshUgoosRemoteBattery(device, silent = false)
            } else {
                val note = if (found.isEmpty()) {
                    "Приставки с портом 5555 не найдены. Включите на приставке: Настройки → Настройки Ugoos → Отладка → ADB по сети, либо введите IP вручную."
                } else {
                    "Найдено приставок: ${found.size} — выберите нужную для «$label» ниже."
                }
                _state.update { st ->
                    st.copy(
                        isScanningUgoos = false,
                        discoveredUgoosBoxes = found,
                        ugoosNotesByUid = st.ugoosNotesByUid + (noteKey to note)
                    )
                }
            }
        }
    }

    fun refreshUgoosRemoteBattery(device: UnifiedDevice, silent: Boolean = false) {
        val cfg = repo.getUgoosConfigFor(device)
        val ip = cfg?.ip.orEmpty().trim()
        if (ip.isBlank()) {
            if (!silent) _state.update { it.copy(toastMessage = "Сначала укажите IP-адрес «${device.name}»") }
            return
        }
        viewModelScope.launch {
            _state.update { st ->
                st.copy(
                    isRefreshingUgoosBattery = true,
                    refreshingUgoosUids = st.refreshingUgoosUids + device.uid
                )
            }
            val res = repo.refreshUgoosRemoteBattery(device)
            res.fold(
                onSuccess = { info ->
                    val updatedCfg = repo.getUgoosConfigFor(device)
                    val effectiveBatt = info.batteryPercent ?: updatedCfg?.cachedBattery
                    val effectiveTs = if (info.batteryPercent != null) info.timestampSec else updatedCfg?.updatedSec
                    val remoteLabel = info.remoteName.ifBlank { updatedCfg?.remoteName ?: "BT-пульт" }
                    _state.update { st ->
                        fun patch(d: UnifiedDevice): UnifiedDevice = if (d.uid == device.uid) {
                            d.copy(
                                battery = effectiveBatt ?: d.battery,
                                lastUpdatedSec = effectiveTs ?: d.lastUpdatedSec
                            )
                        } else d
                        val nextNotes = if (info.note.isBlank()) {
                            st.ugoosNotesByUid - device.uid
                        } else {
                            st.ugoosNotesByUid + (device.uid to info.note)
                        }
                        st.copy(
                            isRefreshingUgoosBattery = (st.refreshingUgoosUids - device.uid).isNotEmpty(),
                            refreshingUgoosUids = st.refreshingUgoosUids - device.uid,
                            ugoosConfigsByUid = prefs.getUgoosBoxConfigs(),
                            ugoosRemoteName = remoteLabel,
                            ugoosNotesByUid = nextNotes,
                            devices = st.devices.map(::patch),
                            activeDeviceDetail = st.activeDeviceDetail?.let(::patch),
                            toastMessage = when {
                                silent -> st.toastMessage
                                info.batteryPercent != null -> "Заряд пульта $remoteLabel: ${info.batteryPercent}%"
                                else -> info.note.ifBlank { "Подключено к «${device.name}»" }
                            }
                        )
                    }
                },
                onFailure = { err ->
                    val errText = err.message ?: "Не удалось подключиться к «${device.name}» ($ip:5555)"
                    _state.update { st ->
                        st.copy(
                            isRefreshingUgoosBattery = (st.refreshingUgoosUids - device.uid).isNotEmpty(),
                            refreshingUgoosUids = st.refreshingUgoosUids - device.uid,
                            ugoosNotesByUid = st.ugoosNotesByUid + (device.uid to "Нет связи с $ip:5555 — проверьте, что приставка включена и активен «ADB по сети» ($errText)"),
                            toastMessage = if (silent) st.toastMessage else errText
                        )
                    }
                }
            )
        }
    }

    fun sendUgoosKey(device: UnifiedDevice, keyCode: Int, label: String) {
        viewModelScope.launch {
            val res = repo.sendUgoosKeyEvent(device, keyCode, label)
            res.fold(
                onSuccess = { msg -> _state.update { it.copy(toastMessage = msg) } },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message ?: "Ошибка отправки на «${device.name}»") } }
            )
        }
    }

    // =========================================================================
    // YANDEX SPEAKER CONTROLS (STOP PLAYBACK & SLEEP TIMER)
    // =========================================================================

    private fun readYandexWebCookies(): String? = runCatching {
        val cm = android.webkit.CookieManager.getInstance()
        listOf("https://iot.quasar.yandex.ru", "https://yandex.ru", "https://passport.yandex.ru")
            .mapNotNull { cm.getCookie(it) }
            .flatMap { it.split(";") }
            .map { it.trim() }
            .filter { it.contains("=") }
            .associateBy { it.substringBefore("=") }
            .values
            .joinToString("; ")
            .takeIf { it.isNotBlank() }
    }.getOrNull()

    fun stopSpeakerPlayback(device: UnifiedDevice) {
        viewModelScope.launch {
            val cookies = readYandexWebCookies()
            val res = repo.stopSpeaker(device, cookies, _state.value.scenarios)
            res.fold(
                onSuccess = { msg ->
                    _state.update { st ->
                        st.copy(
                            devices = st.devices.map {
                                if (it.uid == device.uid) {
                                    it.copy(
                                        isOn = false,
                                        statusText = "Ожидает",
                                        speakerPlayback = it.speakerPlayback?.copy(isPlaying = false)
                                    )
                                } else it
                            },
                            activeDeviceDetail = if (st.activeDeviceDetail?.uid == device.uid) {
                                st.activeDeviceDetail.copy(
                                    isOn = false,
                                    statusText = "Ожидает",
                                    speakerPlayback = st.activeDeviceDetail.speakerPlayback?.copy(isPlaying = false)
                                )
                            } else st.activeDeviceDetail,
                            toastMessage = msg
                        )
                    }
                },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message ?: "Не удалось остановить колонку") } }
            )
        }
    }

    fun controlSpeakerMedia(device: UnifiedDevice, action: String) {
        if (action == "play" || action == "pause") {
            val nextPlaying = action == "play"
            _state.update { st ->
                fun patch(d: UnifiedDevice): UnifiedDevice = if (d.uid == device.uid) {
                    val curPb = d.speakerPlayback ?: SpeakerPlaybackState()
                    d.copy(
                        isOn = nextPlaying,
                        speakerPlayback = curPb.copy(isPlaying = nextPlaying)
                    )
                } else d
                st.copy(
                    devices = st.devices.map(::patch),
                    activeDeviceDetail = st.activeDeviceDetail?.let(::patch)
                )
            }
        }
        viewModelScope.launch {
            val cookies = readYandexWebCookies()
            val res = repo.controlSpeakerPlayback(device, action, cookies)
            res.fold(
                onSuccess = { (msg, live) ->
                    if (live != null) applySpeakerLiveState(device.uid, live)
                    _state.update { it.copy(toastMessage = msg) }
                    delay(700L)
                    repo.probeSpeakerLive(device, cookies)?.let { refreshed ->
                        applySpeakerLiveState(device.uid, refreshed)
                    }
                },
                onFailure = { err ->
                    _state.update { it.copy(toastMessage = err.message ?: "Ошибка управления колонкой") }
                }
            )
        }
    }

    fun setSpeakerVolume(device: UnifiedDevice, level0to10: Int) {
        val clamped = level0to10.coerceIn(0, 10)
        val vol01 = clamped / 10.0
        _state.update { st ->
            fun patch(d: UnifiedDevice): UnifiedDevice = if (d.uid == device.uid) {
                val curPb = d.speakerPlayback ?: SpeakerPlaybackState()
                d.copy(speakerPlayback = curPb.copy(volume = vol01))
            } else d
            st.copy(
                devices = st.devices.map(::patch),
                activeDeviceDetail = st.activeDeviceDetail?.let(::patch)
            )
        }
        viewModelScope.launch {
            val cookies = readYandexWebCookies()
            val res = repo.setSpeakerVolume(device, clamped, cookies)
            res.fold(
                onSuccess = { (msg, live) ->
                    if (live != null) applySpeakerLiveState(device.uid, live)
                    _state.update { it.copy(toastMessage = msg) }
                },
                onFailure = { err ->
                    _state.update { it.copy(toastMessage = err.message ?: "Не удалось изменить громкость") }
                }
            )
        }
    }

    fun sendSpeakerQuickAction(device: UnifiedDevice, phrase: String, toastMsg: String) {
        viewModelScope.launch {
            val cookies = readYandexWebCookies()
            val res = repo.sendSpeakerPhrase(device, phrase, toastMsg, cookies)
            res.fold(
                onSuccess = { (msg, live) ->
                    if (live != null) applySpeakerLiveState(device.uid, live)
                    _state.update { it.copy(toastMessage = msg) }
                    delay(1_200L)
                    repo.probeSpeakerLive(device, cookies)?.let { refreshed ->
                        applySpeakerLiveState(device.uid, refreshed)
                    }
                },
                onFailure = { err ->
                    _state.update { it.copy(toastMessage = err.message ?: "Не удалось отправить команду") }
                }
            )
        }
    }

    fun refreshSpeakerNow(device: UnifiedDevice) {
        viewModelScope.launch {
            val live = repo.probeSpeakerLive(device, readYandexWebCookies())
            if (live != null) {
                applySpeakerLiveState(device.uid, live)
            }
        }
    }

    fun refreshPersistedSpeakerTimers() {
        val now = System.currentTimeMillis()
        val activeRecords = prefs.getSpeakerSleepTimerRecords(now)
        prefs.saveSpeakerSleepTimerRecords(activeRecords)
        _state.update { st ->
            st.copy(
                speakerSleepTimerRecords = activeRecords,
                speakerSleepTimersEndAtMs = SpeakerSleepTimerLogic.toEndAtMap(activeRecords),
                timerClockMs = now
            )
        }
        if (activeRecords.isNotEmpty()) {
            ensureSpeakerTimerTickerRunning()
        }
    }

    fun setSpeakerSleepTimer(device: UnifiedDevice, minutes: Int) {
        if (minutes <= 0) {
            cancelSpeakerSleepTimer(device)
            return
        }
        val now = System.currentTimeMillis()
        val endAt = now + minutes * 60_000L
        val yandexBinding = device.bindingFor(Ecosystem.YANDEX)
        val isSpeaker = device.category == DeviceCategory.SPEAKER
        val record = SpeakerSleepTimerRecord(
            deviceUid = device.uid,
            deviceName = device.name,
            yandexDeviceId = yandexBinding?.externalId.orEmpty(),
            yandexExtId = yandexBinding?.extraParams?.get("yandex_ext_id").orEmpty(),
            endAtMs = endAt,
            actionType = if (isSpeaker) {
                SpeakerSleepTimerRecord.ACTION_TYPE_SPEAKER_STOP
            } else {
                SpeakerSleepTimerRecord.ACTION_TYPE_POWER_OFF
            }
        )
        val nextRecords = prefs.getSpeakerSleepTimerRecords(now).toMutableMap().apply {
            put(device.uid, record)
        }
        prefs.saveSpeakerSleepTimerRecords(nextRecords)
        SpeakerSleepTimerScheduler.schedule(app, record)

        _state.update { st ->
            st.copy(
                speakerSleepTimerRecords = nextRecords,
                speakerSleepTimersEndAtMs = SpeakerSleepTimerLogic.toEndAtMap(nextRecords),
                timerClockMs = now,
                toastMessage = "Таймер отключения «${device.name}»: $minutes мин"
            )
        }
        ensureSpeakerTimerTickerRunning()

        // For Yandex speakers, also send native Alice sleep timer phrase if Quasar web session is active
        if (isSpeaker) {
            viewModelScope.launch {
                val cookies = readYandexWebCookies()
                val nativeRes = repo.sendSpeakerSleepTimerNative(device, minutes, cookies)
                if (nativeRes.isSuccess) {
                    _state.update {
                        it.copy(toastMessage = "Таймер на $minutes мин установлен прямо на «${device.name}»")
                    }
                }
            }
        } else if (repo.isUgoosSetTopBox(device)) {
            viewModelScope.launch {
                val boxRes = repo.scheduleBoxSleepTimer(device, minutes)
                if (boxRes.isSuccess) {
                    _state.update {
                        it.copy(toastMessage = "Таймер на $minutes мин запущен прямо на «${device.name}»")
                    }
                }
            }
        }
    }

    fun cancelSpeakerSleepTimer(device: UnifiedDevice) {
        val now = System.currentTimeMillis()
        val yandexBinding = device.bindingFor(Ecosystem.YANDEX)
        val yandexId = yandexBinding?.externalId.orEmpty()
        val extId = yandexBinding?.extraParams?.get("yandex_ext_id").orEmpty()
        val currentRecords = prefs.getSpeakerSleepTimerRecords(now)
        val removedKeys = currentRecords.filter { (uid, rec) ->
            uid == device.uid ||
                (yandexId.isNotBlank() && rec.yandexDeviceId == yandexId) ||
                (extId.isNotBlank() && rec.yandexExtId.equals(extId, ignoreCase = true))
        }.keys
        val nextRecords = currentRecords - removedKeys
        prefs.saveSpeakerSleepTimerRecords(nextRecords)
        (removedKeys + device.uid).forEach { uid ->
            SpeakerSleepTimerScheduler.cancel(app, uid)
        }

        _state.update { st ->
            st.copy(
                speakerSleepTimerRecords = nextRecords,
                speakerSleepTimersEndAtMs = SpeakerSleepTimerLogic.toEndAtMap(nextRecords),
                timerClockMs = now,
                toastMessage = "Таймер отключения «${device.name}» отменён"
            )
        }
        if (device.category == DeviceCategory.SPEAKER) {
            viewModelScope.launch {
                val cookies = readYandexWebCookies()
                repo.sendSpeakerSleepTimerNative(device, 0, cookies)
            }
        } else if (repo.isUgoosSetTopBox(device)) {
            viewModelScope.launch {
                repo.cancelBoxSleepTimer(device)
            }
        }
    }

    private fun ensureSpeakerTimerTickerRunning() {
        if (speakerTimerTickJob?.isActive == true) return
        speakerTimerTickJob = viewModelScope.launch {
            while (true) {
                val timers = _state.value.speakerSleepTimersEndAtMs
                if (timers.isEmpty()) break
                val now = System.currentTimeMillis()
                val expiredUids = timers.filterValues { it <= now }.keys
                if (expiredUids.isNotEmpty()) {
                    // Check persisted records: if SpeakerSleepTimerReceiver already fired in background
                    // while the phone was locked, it already removed the UID from prefs — don't fire twice!
                    val persistedRecords = prefs.getSpeakerSleepTimerRecords()
                    val unhandledExpiredUids = expiredUids.filter { it in persistedRecords }
                    val expiredRecords = _state.value.speakerSleepTimerRecords.filterKeys { it in unhandledExpiredUids }
                    val remainingRecords = (_state.value.speakerSleepTimerRecords - expiredUids).filterKeys { it in persistedRecords }
                    prefs.saveSpeakerSleepTimerRecords(remainingRecords)
                    expiredUids.forEach { uid ->
                        SpeakerSleepTimerScheduler.cancel(app, uid)
                    }
                    _state.update { st ->
                        st.copy(
                            speakerSleepTimerRecords = remainingRecords,
                            speakerSleepTimersEndAtMs = SpeakerSleepTimerLogic.toEndAtMap(remainingRecords),
                            timerClockMs = now
                        )
                    }
                    unhandledExpiredUids.forEach { uid ->
                        val rec = expiredRecords[uid]
                        _state.value.devices.firstOrNull { it.uid == uid }?.let { dev ->
                            if (rec?.actionType == SpeakerSleepTimerRecord.ACTION_TYPE_POWER_OFF ||
                                dev.category != DeviceCategory.SPEAKER
                            ) {
                                sendDevicePowerExplicit(dev, turnOn = false)
                            } else {
                                stopSpeakerPlayback(dev)
                            }
                        }
                    }
                } else {
                    _state.update { it.copy(timerClockMs = now) }
                }
                delay(1_000L)
            }
        }
    }

    // =========================================================================
    // SCENARIOS
    // =========================================================================

    fun runScenario(scenario: SmartScenario) {
        viewModelScope.launch {
            val res = repo.runScenario(scenario, _state.value.devices)
            res.fold(
                onSuccess = { msg ->
                    _state.update { it.copy(toastMessage = msg) }
                    syncAll()
                },
                onFailure = { err -> _state.update { it.copy(toastMessage = err.message) } }
            )
        }
    }

    fun saveCustomScenario(scenario: SmartScenario) {
        val current = prefs.getCustomScenarios().toMutableList()
        val idx = current.indexOfFirst { it.id == scenario.id }
        if (idx >= 0) current[idx] = scenario else current.add(0, scenario)
        prefs.saveCustomScenarios(current)
        _state.update { it.copy(toastMessage = "Сценарий «${scenario.name}» сохранён") }
        syncAll()
    }

    fun deleteCustomScenario(scenarioId: String) {
        val current = prefs.getCustomScenarios().filterNot { it.id == scenarioId }
        prefs.saveCustomScenarios(current)
        _state.update { it.copy(toastMessage = "Сценарий удалён") }
        syncAll()
    }

    // =========================================================================
    // CREDENTIALS & CAMERAS
    // =========================================================================

    fun saveYandexToken(token: String) {
        prefs.yandexToken = token
        syncAll()
    }

    // =========================================================================
    // ЕИРЦ СПб (ikus.pesc.ru) — AUTO-SUBMIT SAURES T1/T2 ON 24TH OF EACH MONTH
    // =========================================================================

    fun saveEircSettings(accountNumber: String, autoSubmitEnabled: Boolean) {
        val cleanAcc = accountNumber.trim()
        prefs.eircAccountNumber = cleanAcc
        prefs.eircAutoSubmitEnabled = autoSubmitEnabled
        _state.update {
            it.copy(
                eircAccountNumber = prefs.eircAccountNumber,
                eircAutoSubmitEnabled = autoSubmitEnabled,
                toastMessage = if (autoSubmitEnabled) {
                    "Автопередача в ЕИРЦ СПб включена (24-го числа каждого месяца)"
                } else {
                    "Автопередача в ЕИРЦ СПб выключена"
                }
            )
        }
        EircAutoSubmitWorker.schedule(app)
    }

    fun loginEirc(login: String, password: String, loginType: String, accountNumber: String) {
        val cleanLogin = login.trim()
        val cleanAcc = accountNumber.trim()
        if (cleanAcc.isNotBlank()) prefs.eircAccountNumber = cleanAcc
        prefs.eircLogin = cleanLogin
        prefs.eircPassword = password
        prefs.eircLoginType = loginType
        viewModelScope.launch {
            _state.update { it.copy(isSubmittingEirc = true, eircLastSubmitError = "") }
            when (val res = repo.eirc.login(cleanLogin, password, loginType, prefs.eircVerifiedToken)) {
                is EircLoginResult.Success -> {
                    prefs.eircAuthToken = res.tokens.auth
                    if (res.tokens.verified.isNotBlank()) prefs.eircVerifiedToken = res.tokens.verified
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            eircConnected = true,
                            eircAccountNumber = prefs.eircAccountNumber,
                            pendingEirc2fa = null,
                            toastMessage = "ЕИРЦ СПб подключён! Автопередача 24-го числа активна."
                        )
                    }
                    EircAutoSubmitWorker.schedule(app)
                }
                is EircLoginResult.TwoFactorRequired -> {
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            pendingEirc2fa = res.challenge,
                            toastMessage = "Введите код подтверждения из SMS / Email для ЕИРЦ СПб"
                        )
                    }
                }
                is EircLoginResult.Error -> {
                    prefs.eircLastSubmitError = res.message
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            eircLastSubmitError = res.message,
                            toastMessage = res.message
                        )
                    }
                }
            }
        }
    }

    fun confirmEirc2fa(code: String) {
        val challenge = _state.value.pendingEirc2fa ?: return
        viewModelScope.launch {
            _state.update { it.copy(isSubmittingEirc = true, eircLastSubmitError = "") }
            val res = repo.eirc.confirmTwoFactor(challenge.transactionId, challenge.confirmationType, code)
            res.fold(
                onSuccess = { tokens ->
                    prefs.eircAuthToken = tokens.auth
                    if (tokens.verified.isNotBlank()) prefs.eircVerifiedToken = tokens.verified
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            eircConnected = true,
                            pendingEirc2fa = null,
                            toastMessage = "2FA подтверждён! ЕИРЦ СПб подключён."
                        )
                    }
                    EircAutoSubmitWorker.schedule(app)
                },
                onFailure = { err ->
                    val msg = err.message ?: "Неверный код ЕИРЦ СПб"
                    prefs.eircLastSubmitError = msg
                    _state.update { it.copy(isSubmittingEirc = false, eircLastSubmitError = msg, toastMessage = msg) }
                }
            )
        }
    }

    fun submitSauresToEircNow() {
        viewModelScope.launch {
            _state.update { it.copy(isSubmittingEirc = true, eircLastSubmitError = "") }
            val res = repo.submitSauresToEircNow()
            res.fold(
                onSuccess = { badge ->
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            eircLastSubmitText = badge,
                            eircLastSubmitError = "",
                            toastMessage = "Готово! $badge"
                        )
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Ошибка передачи в ЕИРЦ СПб"
                    _state.update {
                        it.copy(
                            isSubmittingEirc = false,
                            eircLastSubmitError = msg,
                            toastMessage = msg
                        )
                    }
                }
            )
        }
    }

    fun logoutEirc() {
        prefs.eircAuthToken = ""
        prefs.eircVerifiedToken = ""
        prefs.eircPassword = ""
        _state.update {
            it.copy(
                eircConnected = false,
                pendingEirc2fa = null,
                toastMessage = "Вышли из ЛК ЕИРЦ СПб"
            )
        }
    }

    fun saveTuyaCreds(accessId: String, secret: String, uid: String, region: String) {
        prefs.tuyaAccessId = accessId
        prefs.tuyaAccessSecret = secret
        prefs.tuyaUid = uid
        prefs.tuyaRegion = region
        syncAll()
    }

    fun startTuyaQrLogin(userCode: String) {
        val clean = userCode.trim()
        if (clean.isBlank()) {
            _state.update { it.copy(toastMessage = "Введите Код пользователя из Tuya Smart") }
            return
        }
        prefs.tuyaUserCode = clean
        tuyaQrPollJob?.cancel()
        viewModelScope.launch {
            _state.update { it.copy(isRequestingTuyaQr = true) }
            val res = repo.tuyaSharing.requestQrCode(clean)
            res.fold(
                onSuccess = { challenge ->
                    _state.update {
                        it.copy(
                            isRequestingTuyaQr = false,
                            pendingTuyaQr = challenge
                        )
                    }
                    startTuyaQrAutoPolling(challenge)
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isRequestingTuyaQr = false,
                            toastMessage = err.message ?: "Не удалось получить QR-код Tuya"
                        )
                    }
                }
            )
        }
    }

    private fun startTuyaQrAutoPolling(challenge: TuyaQrChallenge) {
        tuyaQrPollJob?.cancel()
        tuyaQrPollJob = viewModelScope.launch {
            repeat(90) { // up to 3 minutes
                delay(2_000L)
                if (_state.value.pendingTuyaQr?.qrToken != challenge.qrToken) return@launch
                val res = repo.tuyaSharing.pollLoginResult(challenge.userCode, challenge.qrToken)
                val session = res.getOrNull()
                if (session != null) {
                    prefs.saveTuyaSharingSession(session)
                    _state.update {
                        it.copy(
                            pendingTuyaQr = null,
                            toastMessage = "Tuya Smart подключён! Загружаю Breaker и датчики..."
                        )
                    }
                    syncAll()
                    return@launch
                }
            }
        }
    }

    fun checkTuyaQrNow() {
        val challenge = _state.value.pendingTuyaQr ?: return
        viewModelScope.launch {
            val res = repo.tuyaSharing.pollLoginResult(challenge.userCode, challenge.qrToken)
            res.fold(
                onSuccess = { session ->
                    if (session != null) {
                        tuyaQrPollJob?.cancel()
                        prefs.saveTuyaSharingSession(session)
                        _state.update {
                            it.copy(
                                pendingTuyaQr = null,
                                toastMessage = "Tuya Smart подключён! Загружаю Breaker и датчики..."
                            )
                        }
                        syncAll()
                    } else {
                        _state.update { it.copy(toastMessage = "Ожидаю подтверждение QR в приложении Tuya Smart...") }
                    }
                },
                onFailure = { err ->
                    _state.update { it.copy(toastMessage = "Tuya QR: ${err.message}") }
                }
            )
        }
    }

    fun dismissTuyaQr() {
        tuyaQrPollJob?.cancel()
        _state.update { it.copy(pendingTuyaQr = null) }
    }

    fun logoutTuyaSharing() {
        tuyaQrPollJob?.cancel()
        prefs.saveTuyaSharingSession(null)
        _state.update { it.copy(pendingTuyaQr = null, toastMessage = "Сессия Tuya Smart очищена") }
        syncAll()
    }

    fun saveXiaomiCreds(
        user: String,
        pass: String,
        server: String,
        userId: String,
        serviceToken: String,
        ssecurity: String
    ) {
        prefs.xiaomiUsername = user
        prefs.xiaomiPassword = pass
        prefs.xiaomiServer = server.ifBlank { "ru" }
        prefs.xiaomiUserId = userId
        prefs.xiaomiServiceToken = serviceToken
        prefs.xiaomiSsecurity = ssecurity
        syncAll()
    }

    fun toggleXiaomiRegion(region: String) {
        val code = region.lowercase()
        val current = prefs.getXiaomiRegions().toMutableList()
        if (code in current) {
            if (current.size > 1) current.remove(code)
        } else {
            current.add(code)
        }
        prefs.saveXiaomiRegions(current)
        _state.update { it.copy(xiaomiRegions = current) }
        if (prefs.xiaomiServiceToken.isNotBlank() || prefs.xiaomiPassToken.isNotBlank()) {
            syncAll()
        }
    }

    fun openXiaomiWebLogin() {
        _state.update { it.copy(pendingXiaomiVerificationUrl = com.antigravity.unihome.connectors.XiaomiCloudConnector.WEB_LOGIN_URL) }
    }

    fun dismissXiaomiVerification() {
        _state.update { it.copy(pendingXiaomiVerificationUrl = null) }
    }

    fun completeXiaomiWebLogin(userId: String, passToken: String) {
        viewModelScope.launch {
            _state.update { it.copy(pendingXiaomiVerificationUrl = null, isSyncing = true) }
            val res = repo.xiaomi.loginWithPassToken(userId, passToken, prefs.xiaomiDeviceId)
            res.fold(
                onSuccess = { session ->
                    prefs.xiaomiUserId = session.userId
                    prefs.xiaomiServiceToken = session.serviceToken
                    prefs.xiaomiSsecurity = session.ssecurity
                    prefs.xiaomiPassToken = passToken
                    _state.update { it.copy(toastMessage = "Xiaomi ID подключён! Загружаю Global + Китай...") }
                    syncAll()
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isSyncing = false,
                            toastMessage = "Xiaomi вход: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun logoutXiaomi() {
        prefs.xiaomiUserId = ""
        prefs.xiaomiServiceToken = ""
        prefs.xiaomiSsecurity = ""
        prefs.xiaomiPassToken = ""
        prefs.xiaomiPassword = ""
        _state.update { it.copy(toastMessage = "Сессия Xiaomi очищена") }
        syncAll()
    }

    fun saveMideaCreds(email: String, pass: String) {
        val cleanEmail = email.trim()
        if (cleanEmail != prefs.mideaEmail || pass != prefs.mideaPassword) {
            prefs.clearMideaSession()
            repo.clearMideaCache()
        }
        prefs.mideaEmail = cleanEmail
        prefs.mideaPassword = pass
        _state.update { it.copy(toastMessage = "Подключаюсь к Midea SmartHome...") }
        syncAll()
    }

    fun logoutMidea() {
        prefs.mideaEmail = ""
        prefs.mideaPassword = ""
        prefs.clearMideaSession()
        repo.clearMideaCache()
        _state.update { it.copy(toastMessage = "Сессия Midea SmartHome отключена") }
        syncAll()
    }

    fun saveSauresCreds(email: String, pass: String) {
        prefs.sauresEmail = email
        prefs.sauresPassword = pass
        prefs.clearSauresSession()
        repo.clearSauresCache()
        _state.update { it.copy(toastMessage = "Подключаюсь к SAURES...") }
        syncAll()
    }

    fun logoutSaures() {
        prefs.sauresEmail = ""
        prefs.sauresPassword = ""
        prefs.clearSauresSession()
        repo.clearSauresCache()
        _state.update { it.copy(toastMessage = "Сессия SAURES отключена") }
        syncAll()
    }

    // =========================================================================
    // PRIVATE GITHUB UPDATER & AUTO-UPDATE
    // =========================================================================

    fun toggleAutoUpdate(enabled: Boolean) {
        prefs.autoUpdateEnabled = enabled
        _state.update {
            it.copy(
                autoUpdateEnabled = enabled,
                toastMessage = if (enabled) "Автообновление включено" else "Автообновление выключено"
            )
        }
    }

    fun saveUpdateRepoSettings(repoSlug: String, token: String) {
        if (repoSlug.isNotBlank()) prefs.githubUpdateRepo = repoSlug
        if (token.isNotBlank()) prefs.githubUpdateToken = token
        _state.update { it.copy(toastMessage = "Настройки обновлений сохранены") }
        checkForUpdates(silent = false)
    }

    fun dismissUpdateBanner() {
        _state.update { it.copy(dismissUpdateBanner = true) }
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (_state.value.isCheckingUpdate || _state.value.isDownloadingUpdate) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateStatusMessage = "Проверяю обновления на GitHub..."
                )
            }
            val res = AppUpdater.checkLatestRelease(
                repo = prefs.githubUpdateRepo,
                token = prefs.githubUpdateToken,
                currentVersion = BuildConfig.VERSION_NAME
            )
            res.fold(
                onSuccess = { rel ->
                    val statusMsg = if (rel.hasUpdate) {
                        "Доступна новая версия ${rel.tagName} (установлена v${BuildConfig.VERSION_NAME})"
                    } else {
                        "Установлена актуальная версия v${BuildConfig.VERSION_NAME}"
                    }
                    _state.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = rel,
                            updateStatusMessage = statusMsg,
                            dismissUpdateBanner = if (rel.hasUpdate) false else it.dismissUpdateBanner,
                            toastMessage = if (!silent) statusMsg else it.toastMessage
                        )
                    }
                },
                onFailure = { err ->
                    val errMsg = err.message ?: "Не удалось проверить обновления"
                    _state.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = "Ошибка проверки: $errMsg",
                            toastMessage = if (!silent) "Обновление: $errMsg" else it.toastMessage
                        )
                    }
                }
            )
        }
    }

    fun downloadAndInstallUpdate(context: android.content.Context) {
        val rel = _state.value.availableUpdate ?: return
        if (_state.value.isDownloadingUpdate) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isDownloadingUpdate = true,
                    updateDownloadProgress = 0,
                    updateStatusMessage = "Скачиваю ${rel.tagName}..."
                )
            }
            val dl = AppUpdater.downloadApk(
                context = context,
                release = rel,
                token = prefs.githubUpdateToken,
                onProgress = { pct ->
                    _state.update {
                        it.copy(
                            updateDownloadProgress = pct,
                            updateStatusMessage = "Скачиваю ${rel.tagName}: $pct%"
                        )
                    }
                }
            )
            dl.fold(
                onSuccess = { apkFile ->
                    _state.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = 100,
                            updateStatusMessage = "Скачано! Открываю установщик Android..."
                        )
                    }
                    val started = runCatching { AppUpdater.launchApkInstaller(context, apkFile) }.getOrDefault(false)
                    if (!started) {
                        _state.update {
                            it.copy(
                                toastMessage = "Разрешите установку из UniHome в открывшихся настройках и нажмите «Установить» ещё раз"
                            )
                        }
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Не удалось скачать APK"
                    _state.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateStatusMessage = "Ошибка загрузки: $msg",
                            toastMessage = "Ошибка загрузки: $msg"
                        )
                    }
                }
            )
        }
    }

    // =========================================================================
    // ENCRYPTED FAMILY PROFILE EXPORT / IMPORT (ALL 6 ECOSYSTEMS IN 1 TAP)
    // =========================================================================

    fun exportFamilyProfileBlob(pin: String): Result<String> {
        return runCatching { FamilyProfileManager.exportFromPrefs(prefs, pin) }
    }

    fun exportFamilyProfileFile(context: android.content.Context, pin: String): Result<File> {
        return runCatching {
            val blob = FamilyProfileManager.exportFromPrefs(prefs, pin)
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, "UniHome-Family-Profile.unihome")
            file.writeText(blob, Charsets.UTF_8)
            file
        }
    }

    fun importFamilyProfile(rawBlob: String, pin: String) {
        val res = runCatching { FamilyProfileManager.importIntoPrefs(prefs, rawBlob, pin) }
        res.fold(
            onSuccess = { count ->
                repo.clearMideaCache()
                repo.clearSauresCache()
                _state.update {
                    it.copy(
                        cameras = prefs.getCameras(),
                        customRooms = prefs.getCustomRooms(),
                        xiaomiRegions = prefs.getXiaomiRegions(),
                        dedupEnabled = prefs.deduplicationEnabled,
                        autoUpdateEnabled = prefs.autoUpdateEnabled,
                        toastMessage = "Семейный профиль загружен! Восстановлено экосистем: $count. Синхронизирую..."
                    )
                }
                syncAll()
            },
            onFailure = { err ->
                _state.update {
                    it.copy(toastMessage = err.message ?: "Ошибка импорта семейного профиля")
                }
            }
        )
    }

    fun resolveCameraConfig(device: UnifiedDevice): CameraConfig? =
        findMatchingCameraConfig(device, _state.value.cameras)

    fun saveCameraConfig(updated: CameraConfig) {
        val current = prefs.getCameras().toMutableList()
        val idx = current.indexOfFirst { it.id == updated.id }
        if (idx >= 0) current[idx] = updated else current.add(updated)
        prefs.saveCameras(current)
        _state.update { it.copy(cameras = current, toastMessage = "Камера «${updated.name}» сохранена") }
        syncAll()
    }

    fun discoverOnvifCameras() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningOnvif = true, discoveredCameras = emptyList()) }
            val found = repo.onvif.discoverOnvifCameras()
            _state.update {
                it.copy(
                    isScanningOnvif = false,
                    discoveredCameras = found,
                    toastMessage = if (found.isEmpty()) {
                        "ONVIF-камеры в текущей сети не найдены (проверьте Wi-Fi / VPN)"
                    } else {
                        "Найдено ONVIF камер: ${found.size}"
                    }
                )
            }
        }
    }

    fun fetchOnvifRtspForCamera(camera: CameraConfig, onResolved: (String) -> Unit) {
        viewModelScope.launch {
            val res = repo.onvif.fetchRtspStreamUri(camera.onvifUrl, camera.username, camera.password)
            res.fold(
                onSuccess = { rtsp ->
                    val updated = camera.copy(rtspUrl = rtsp)
                    saveCameraConfig(updated)
                    onResolved(rtsp)
                },
                onFailure = { err ->
                    _state.update { it.copy(toastMessage = "ONVIF RTSP: ${err.message}") }
                }
            )
        }
    }

    @Volatile private var lastPtzTimeMs: Long = 0L

    fun movePtz(camera: CameraConfig, panX: Float, tiltY: Float) {
        val now = System.currentTimeMillis()
        if (now - lastPtzTimeMs < 180L) return
        lastPtzTimeMs = now

        viewModelScope.launch {
            if (camera.onvifUrl.isNotBlank()) {
                val res = repo.onvif.movePtzStep(camera.onvifUrl, camera.username, camera.password, panX, tiltY)
                res.onFailure { err ->
                    _state.update { it.copy(toastMessage = "ONVIF PTZ: ${err.message}") }
                }
                return@launch
            }

            if (camera.ecosystem == Ecosystem.MI_HOME && camera.xiaomiDid.isNotBlank()) {
                // 1. Primary path: Direct binary MISS P2P cmdMotorReq (0x112) over active go2rtc stream!
                val missRes = app.go2rtcEngine.moveXiaomiPtz(
                    did = camera.xiaomiDid,
                    panX = panX,
                    tiltY = tiltY
                )
                if (missRes.isSuccess) return@launch

                // 2. Fallback to Xiaomi Cloud RPC for older models that don't use MISS PTZ
                val session = currentXiaomiSession()
                if (session == null) {
                    _state.update { it.copy(toastMessage = missRes.exceptionOrNull()?.message ?: "Войдите в Xiaomi ID") }
                    return@launch
                }
                val server = camera.xiaomiServer.ifBlank { "ru" }
                val res = repo.xiaomi.moveCameraPtz(
                    session = session,
                    server = server,
                    did = camera.xiaomiDid,
                    model = camera.xiaomiModel,
                    panX = panX,
                    tiltY = tiltY
                )
                res.onFailure {
                    _state.update {
                        it.copy(
                            toastMessage = missRes.exceptionOrNull()?.message
                                ?: "Запустите Live P2P, чтобы вращать C300"
                        )
                    }
                }
                return@launch
            }

            _state.update { it.copy(toastMessage = "Для PTZ укажите ONVIF URL или подключите Xiaomi") }
        }
    }

    // --- Xiaomi Smart Camera C300 Live Cloud HLS/RTSP & MIoT Controls ---
    private fun currentXiaomiSession(): XiaomiAuthSession? {
        if (prefs.xiaomiUserId.isBlank() || prefs.xiaomiServiceToken.isBlank() || prefs.xiaomiSsecurity.isBlank()) {
            return null
        }
        return XiaomiAuthSession(prefs.xiaomiUserId, prefs.xiaomiServiceToken, prefs.xiaomiSsecurity, prefs.xiaomiPassToken)
    }

    fun startXiaomiCloudStream(camera: CameraConfig) {
        val session = currentXiaomiSession()
        if (session == null || camera.xiaomiDid.isBlank()) {
            _state.update { it.copy(toastMessage = "Сначала войдите в Xiaomi ID и нажмите «Обновить всё»") }
            return
        }
        val server = camera.xiaomiServer.ifBlank { "ru" }
        viewModelScope.launch {
            _state.update { it.copy(loadingCameraIds = it.loadingCameraIds + camera.id) }
            // Fetch MIoT controls state in parallel
            launch {
                repo.xiaomi.fetchCameraState(session, server, camera.xiaomiDid, camera.xiaomiModel)
                    .onSuccess { camState ->
                        _state.update { it.copy(xiaomiCameraStates = it.xiaomiCameraStates + (camera.id to camState)) }
                    }
            }

            // 1. Primary path: Embedded native Xiaomi MISS / CS2 P2P engine (works without VPN / blocked RU cloud relays!)
            if (session.passToken.isNotBlank()) {
                val p2pRes = app.go2rtcEngine.ensureStreamReady(
                    userId = session.userId,
                    passToken = session.passToken,
                    camera = camera
                )
                if (p2pRes.isSuccess) {
                    val localRtsp = p2pRes.getOrThrow()
                    _state.update {
                        it.copy(
                            loadingCameraIds = it.loadingCameraIds - camera.id,
                            activeCloudStreams = it.activeCloudStreams + (
                                camera.id to XiaomiCameraStreamResult(
                                    streamUrl = localRtsp,
                                    protocol = "P2P",
                                    stopSiid = -1,
                                    stopAiid = -1
                                )
                            ),
                            toastMessage = "Подключён прямой Xiaomi P2P поток ${camera.name}"
                        )
                    }
                    return@launch
                }
            }

            // 2. Fallback: Xiaomi Cloud MIoT HLS/RTSP
            val res = repo.xiaomi.startCameraCloudStream(session, server, camera.xiaomiDid, camera.xiaomiModel)
            res.fold(
                onSuccess = { stream ->
                    _state.update {
                        it.copy(
                            loadingCameraIds = it.loadingCameraIds - camera.id,
                            activeCloudStreams = it.activeCloudStreams + (camera.id to stream),
                            toastMessage = "Подключён ${stream.protocol}-поток ${camera.name}"
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            loadingCameraIds = it.loadingCameraIds - camera.id,
                            toastMessage = err.message ?: "Не удалось получить видеопоток C300"
                        )
                    }
                }
            )
        }
    }

    fun stopXiaomiCloudStream(camera: CameraConfig) {
        val active = _state.value.activeCloudStreams[camera.id]
        _state.update { it.copy(activeCloudStreams = it.activeCloudStreams - camera.id) }
        val session = currentXiaomiSession() ?: return
        if (active != null && active.stopSiid > 0 && camera.xiaomiDid.isNotBlank()) {
            val server = camera.xiaomiServer.ifBlank { "ru" }
            viewModelScope.launch {
                repo.xiaomi.stopCameraCloudStream(session, server, camera.xiaomiDid, active.stopSiid, active.stopAiid)
            }
        }
    }

    fun toggleXiaomiCameraPower(camera: CameraConfig) {
        val session = currentXiaomiSession() ?: return
        if (camera.xiaomiDid.isBlank()) return
        val cur = _state.value.xiaomiCameraStates[camera.id] ?: XiaomiCameraState()
        val nextOn = !cur.isOn
        val server = camera.xiaomiServer.ifBlank { "ru" }
        _state.update { it.copy(xiaomiCameraStates = it.xiaomiCameraStates + (camera.id to cur.copy(isOn = nextOn))) }
        viewModelScope.launch {
            repo.xiaomi.setCameraControlBool(session, server, camera.xiaomiDid, camera.xiaomiModel, "on", nextOn)
                .fold(
                    onSuccess = { _state.update { it.copy(toastMessage = if (nextOn) "Камера C300 включена" else "Камера C300 в режиме сна") } },
                    onFailure = { err -> _state.update { it.copy(toastMessage = "Ошибка: ${err.message}") } }
                )
        }
    }

    fun toggleXiaomiCameraTracking(camera: CameraConfig) {
        val session = currentXiaomiSession() ?: return
        if (camera.xiaomiDid.isBlank()) return
        val cur = _state.value.xiaomiCameraStates[camera.id] ?: XiaomiCameraState()
        val nextTrack = !cur.motionTracking
        val server = camera.xiaomiServer.ifBlank { "ru" }
        _state.update { it.copy(xiaomiCameraStates = it.xiaomiCameraStates + (camera.id to cur.copy(motionTracking = nextTrack))) }
        viewModelScope.launch {
            repo.xiaomi.setCameraControlBool(session, server, camera.xiaomiDid, camera.xiaomiModel, "tracking", nextTrack)
                .fold(
                    onSuccess = { _state.update { it.copy(toastMessage = if (nextTrack) "Слежение за движением ВКЛ" else "Слежение ВЫКЛ") } },
                    onFailure = { err -> _state.update { it.copy(toastMessage = "Ошибка: ${err.message}") } }
                )
        }
    }

    fun cycleXiaomiNightVision(camera: CameraConfig) {
        val session = currentXiaomiSession() ?: return
        if (camera.xiaomiDid.isBlank()) return
        val cur = _state.value.xiaomiCameraStates[camera.id] ?: XiaomiCameraState()
        val nextMode = (cur.nightShot + 1) % 3
        val server = camera.xiaomiServer.ifBlank { "ru" }
        _state.update { it.copy(xiaomiCameraStates = it.xiaomiCameraStates + (camera.id to cur.copy(nightShot = nextMode))) }
        viewModelScope.launch {
            repo.xiaomi.setCameraNightShot(session, server, camera.xiaomiDid, camera.xiaomiModel, nextMode)
                .fold(
                    onSuccess = {
                        val label = when (nextMode) { 0 -> "Авто"; 1 -> "Выкл"; else -> "Вкл" }
                        _state.update { it.copy(toastMessage = "Ночной режим C300: $label") }
                    },
                    onFailure = { err -> _state.update { it.copy(toastMessage = "Ошибка: ${err.message}") } }
                )
        }
    }

    fun calibrateXiaomiCamera(camera: CameraConfig) {
        val session = currentXiaomiSession() ?: return
        if (camera.xiaomiDid.isBlank()) return
        val server = camera.xiaomiServer.ifBlank { "ru" }
        viewModelScope.launch {
            repo.xiaomi.calibrateCameraPtz(session, server, camera.xiaomiDid, camera.xiaomiModel)
                .fold(
                    onSuccess = { _state.update { it.copy(toastMessage = "Калибровка PTZ запущена") } },
                    onFailure = { err -> _state.update { it.copy(toastMessage = "Калибровка: ${err.message}") } }
                )
        }
    }

    fun refreshXiaomiLocksViaBle(silent: Boolean = false) {
        if (_state.value.isSyncingBleLock) return
        val locks = _state.value.devices.filter { it.category == DeviceCategory.DOOR_LOCK }
        if (locks.isEmpty()) return

        // Prefer local LAN BLE Gateway when configured — never blocks Mi Home on main phone!
        if (prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank()) {
            viewModelScope.launch {
                _state.update { it.copy(isSyncingBleLock = true) }
                val snapRes = repo.bleGateway.fetchLockStatus(prefs.bleGatewayUrl, prefs.bleGatewayToken)
                val initialSnap = snapRes.getOrNull()
                val snap = if (!silent && initialSnap != null && initialSnap.configured && initialSnap.batteryPercent == null) {
                    repo.bleGateway.requestActiveBatteryPoll(prefs.bleGatewayUrl, prefs.bleGatewayToken).getOrNull() ?: initialSnap
                } else initialSnap
                if (snap != null && snap.configured) {
                    _state.update { st ->
                        val updatedList = st.devices.map { d ->
                            if (d.category == DeviceCategory.DOOR_LOCK) {
                                val m = BleLockGatewayParser.mergeGatewayIntoLockDevice(d, snap)
                                prefs.saveCachedLockTelemetry(m.uid, m.battery, m.statusText)
                                m
                            } else d
                        }
                        st.copy(
                            isSyncingBleLock = false,
                            bleGatewayRecentEvents = snap.recentEvents,
                            bleGatewayStatusText = formatGatewaySummary(snap),
                            devices = updatedList,
                            activeDeviceDetail = st.activeDeviceDetail?.let { act -> updatedList.firstOrNull { it.uid == act.uid } },
                            toastMessage = if (!silent) "Статус замка обновлён через BLE-шлюз" else st.toastMessage
                        )
                    }
                    return@launch
                }
                _state.update { it.copy(isSyncingBleLock = false) }
                if (!silent) {
                    val msg = when {
                        snap != null && !snap.configured -> "Шлюз привязан, но ключи E30 ещё не переданы (нажмите «Передать ключи замка»)"
                        else -> "BLE-шлюз недоступен по Wi-Fi (${snapRes.exceptionOrNull()?.message ?: "проверьте шлюз"})"
                    }
                    _state.update { it.copy(toastMessage = msg) }
                }
            }
            return
        }

        if (!app.bleConnector.hasBluetoothPermissions()) {
            if (!silent) {
                _state.update { it.copy(toastMessage = "Разрешите доступ к «Устройствам поблизости» (Bluetooth) в настройках") }
            }
            return
        }

        viewModelScope.launch {
            _state.update { it.copy(isSyncingBleLock = true) }
            var anyUpdated = false
            var lastErr: String? = null
            for (lock in locks) {
                val miBinding = lock.bindingFor(Ecosystem.MI_HOME)
                val mac = miBinding?.extraParams?.get("mac").orEmpty()
                val beaconKey = miBinding?.extraParams?.get("beaconkey")
                val res = app.bleConnector.syncXiaomiLockViaBle(
                    targetMac = mac,
                    beaconKeyHex = beaconKey
                )
                val cloudUpdated = repo.refreshDoorLockFromCloud(lock).getOrNull()
                val baseLock = cloudUpdated ?: lock
                res.fold(
                    onSuccess = { ble ->
                        anyUpdated = true
                        val newBatt = ble.batteryPercent ?: baseLock.battery ?: prefs.getCachedLockBattery(lock.uid)
                        val newStatus = buildString {
                            append(if (ble.connectedOverGatt) "BT подключён" else "BT рядом (${ble.rssi} dBm)")
                            ble.lockStateText?.let { append(" • $it") }
                                ?: ble.doorStateText?.let { append(" • $it") }
                                ?: baseLock.statusText.substringBefore(" • ").takeIf { it.isNotBlank() }?.let { append(" • $it") }
                        }
                        prefs.saveCachedLockTelemetry(lock.uid, newBatt, newStatus)
                        _state.update { st ->
                            val updatedList = st.devices.map { d ->
                                if (d.uid == lock.uid) {
                                    baseLock.copy(
                                        isOnline = true,
                                        battery = newBatt,
                                        statusText = newStatus
                                    )
                                } else d
                            }
                            val updatedDetail = st.activeDeviceDetail?.let { act ->
                                updatedList.firstOrNull { it.uid == act.uid }
                            }
                            st.copy(
                                devices = updatedList,
                                activeDeviceDetail = updatedDetail
                            )
                        }
                    },
                    onFailure = { e ->
                        lastErr = e.message
                        if (cloudUpdated != null) {
                            anyUpdated = true
                            _state.update { st ->
                                val updatedList = st.devices.map { d -> if (d.uid == lock.uid) cloudUpdated else d }
                                val updatedDetail = st.activeDeviceDetail?.let { act ->
                                    updatedList.firstOrNull { it.uid == act.uid }
                                }
                                st.copy(devices = updatedList, activeDeviceDetail = updatedDetail)
                            }
                        }
                    }
                )
            }
            _state.update { st ->
                st.copy(
                    isSyncingBleLock = false,
                    toastMessage = when {
                        !silent && anyUpdated -> "Статус замка обновлён по Bluetooth"
                        !silent && lastErr != null -> lastErr
                        else -> st.toastMessage
                    }
                )
            }
        }
    }

    fun scanXiaomiBle() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningBle = true, discoveredBle = emptyList()) }
            val res = app.bleConnector.scanNearbyXiaomiBle()
            res.fold(
                onSuccess = { list ->
                    _state.update {
                        it.copy(
                            isScanningBle = false,
                            discoveredBle = list,
                            toastMessage = if (list.isEmpty()) "Рядом нет Xiaomi BLE-устройств" else "Найдено BLE: ${list.size}"
                        )
                    }
                },
                onFailure = { err ->
                    _state.update { it.copy(isScanningBle = false, toastMessage = err.message) }
                }
            )
        }
    }

    // --- Google Home Discovery & Management ---
    fun scanGoogleHomeDevices() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningGoogleHome = true, discoveredGoogleHome = emptyList()) }
            val found = repo.googleHome.discoverLocalDevices(app)
            _state.update {
                it.copy(
                    isScanningGoogleHome = false,
                    discoveredGoogleHome = found,
                    toastMessage = if (found.isEmpty()) {
                        "В локальной сети не найдено устройств Google Home / Cast"
                    } else {
                        "Найдено Google Home: ${found.size}"
                    }
                )
            }
        }
    }

    fun addGoogleHomeDevice(discovered: DiscoveredGoogleHomeDevice, room: String = "Гостиная") {
        viewModelScope.launch {
            val current = prefs.getGoogleHomeDevices().toMutableList()
            val id = "cast_${discovered.ip.replace('.', '_')}"
            val cfg = GoogleHomeDeviceConfig(
                id = id,
                name = discovered.name,
                home = HomeLocation.DEFAULT,
                room = room.trim().ifBlank { "Гостиная" },
                localIp = discovered.ip,
                port = discovered.port,
                modelName = discovered.modelName,
                category = discovered.category
            )
            current.removeAll { it.id == id || (it.localIp.isNotBlank() && it.localIp == discovered.ip) }
            current.add(cfg)
            prefs.saveGoogleHomeDevices(current)
            _state.update {
                it.copy(
                    googleHomeDevices = current,
                    toastMessage = "Добавлено из Google Home: ${discovered.name}"
                )
            }
            syncAll()
        }
    }

    fun addGoogleHomeManual(name: String, ip: String, room: String, category: DeviceCategory) {
        val cleanName = name.trim()
        val cleanIp = ip.trim()
        if (cleanName.isBlank() && cleanIp.isBlank()) {
            _state.update { it.copy(toastMessage = "Укажите название или IP устройства Google Home") }
            return
        }
        viewModelScope.launch {
            val probed = if (cleanIp.isNotBlank()) repo.googleHome.probeCastDevice(cleanIp) else null
            val finalName = cleanName.ifBlank { probed?.name ?: "Google Home ($cleanIp)" }
            val id = "gh_${System.currentTimeMillis()}"
            val current = prefs.getGoogleHomeDevices().toMutableList()
            current.add(
                GoogleHomeDeviceConfig(
                    id = id,
                    name = finalName,
                    home = HomeLocation.DEFAULT,
                    room = room.trim().ifBlank { "Гостиная" },
                    localIp = cleanIp,
                    port = probed?.port ?: 8008,
                    modelName = probed?.modelName ?: "Google Home",
                    category = probed?.category ?: category
                )
            )
            prefs.saveGoogleHomeDevices(current)
            _state.update {
                it.copy(
                    googleHomeDevices = current,
                    toastMessage = "Устройство Google Home добавлено: $finalName"
                )
            }
            syncAll()
        }
    }

    fun removeGoogleHomeDevice(id: String) {
        val updated = prefs.getGoogleHomeDevices().filterNot { it.id == id }
        prefs.saveGoogleHomeDevices(updated)
        _state.update { it.copy(googleHomeDevices = updated, toastMessage = "Устройство Google Home удалено") }
        syncAll()
    }

    fun saveGoogleSdmCredentials(projectId: String, accessToken: String) {
        prefs.googleSdmProjectId = projectId.trim()
        prefs.googleSdmAccessToken = accessToken.trim()
        _state.update { it.copy(toastMessage = "Google SDM Cloud сохранён") }
        syncAll()
    }

    // --- Honor & Honor Choice Discovery & Management ---
    fun scanHonorDevices() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningHonor = true, discoveredHonor = emptyList()) }
            val found = repo.honorChoice.discoverDevices(app)
            _state.update {
                it.copy(
                    isScanningHonor = false,
                    discoveredHonor = found,
                    toastMessage = if (found.isEmpty()) {
                        "Рядом не найдено устройств Honor / Honor Choice (LAN + BLE)"
                    } else {
                        "Найдено Honor / Choice: ${found.size}"
                    }
                )
            }
        }
    }

    fun addHonorDevice(discovered: DiscoveredHonorDevice, room: String = "Гостиная") {
        val current = prefs.getHonorDevices().toMutableList()
        val cfg = HonorDeviceConfig(
            id = discovered.id,
            name = discovered.name,
            home = HomeLocation.DEFAULT,
            room = room.trim().ifBlank { "Гостиная" },
            brandLine = discovered.brandLine,
            category = discovered.category,
            localIp = discovered.localIp,
            bleAddress = discovered.bleAddress,
            modelName = discovered.modelName,
            protocol = discovered.protocol
        )
        current.removeAll { it.id == discovered.id }
        current.add(cfg)
        prefs.saveHonorDevices(current)
        _state.update {
            it.copy(
                honorDevices = current,
                toastMessage = "Добавлено ${discovered.brandLine}: ${discovered.name}"
            )
        }
        syncAll()
    }

    fun addHonorManual(
        name: String,
        brandLine: String,
        category: DeviceCategory,
        ip: String,
        bleAddress: String,
        room: String
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            _state.update { it.copy(toastMessage = "Введите название устройства Honor") }
            return
        }
        val cleanIp = ip.trim()
        val cleanBle = bleAddress.trim()
        val proto = when {
            cleanIp.isNotBlank() -> "Wi-Fi / HiLink"
            cleanBle.isNotBlank() -> "Bluetooth LE"
            else -> "Honor AI Space"
        }
        val current = prefs.getHonorDevices().toMutableList()
        current.add(
            HonorDeviceConfig(
                id = "honor_${System.currentTimeMillis()}",
                name = cleanName,
                home = HomeLocation.DEFAULT,
                room = room.trim().ifBlank { "Гостиная" },
                brandLine = brandLine,
                category = category,
                localIp = cleanIp,
                bleAddress = cleanBle,
                modelName = brandLine,
                protocol = proto
            )
        )
        prefs.saveHonorDevices(current)
        _state.update {
            it.copy(
                honorDevices = current,
                toastMessage = "Добавлено $brandLine: $cleanName"
            )
        }
        syncAll()
    }

    fun removeHonorDevice(id: String) {
        val updated = prefs.getHonorDevices().filterNot { it.id == id }
        prefs.saveHonorDevices(updated)
        _state.update { it.copy(honorDevices = updated, toastMessage = "Устройство Honor удалено") }
        syncAll()
    }

    // --- Home Assistant Discovery & Auth ---
    fun scanHomeAssistantServers() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningHomeAssistant = true, discoveredHomeAssistant = emptyList()) }
            val found = repo.homeAssistant.discoverLocalServers(app)
            _state.update {
                it.copy(
                    isScanningHomeAssistant = false,
                    discoveredHomeAssistant = found,
                    toastMessage = if (found.isEmpty()) {
                        "В локальной сети не найдено серверов Home Assistant"
                    } else {
                        "Найдено серверов Home Assistant: ${found.size}"
                    }
                )
            }
        }
    }

    fun saveHomeAssistantCreds(url: String, token: String) {
        val cleanUrl = url.trim()
        val cleanToken = token.trim()
        if (cleanUrl.isBlank() || cleanToken.isBlank()) {
            _state.update { it.copy(toastMessage = "Укажите URL сервера и Long-Lived токен Home Assistant") }
            return
        }
        prefs.homeAssistantUrl = cleanUrl
        prefs.homeAssistantToken = cleanToken
        _state.update { it.copy(toastMessage = "Home Assistant сохранён, синхронизирую...") }
        syncAll()
    }

    fun scanBleGateways() {
        viewModelScope.launch {
            _state.update { it.copy(isScanningBleGateway = true, discoveredBleGateways = emptyList()) }
            val found = repo.bleGateway.discoverLocalGateways(app)
            _state.update {
                it.copy(
                    isScanningBleGateway = false,
                    discoveredBleGateways = found,
                    toastMessage = if (found.isEmpty()) {
                        "BLE-шлюз в Wi-Fi не найден (укажите IP:8788 вручную)"
                    } else {
                        "Найдено BLE-шлюзов: ${found.size}"
                    }
                )
            }
        }
    }

    fun pairBleGateway(rawUrl: String, pin: String) {
        val baseUrl = BleLockGatewayParser.normalizeBaseUrl(rawUrl)
        if (baseUrl.isBlank()) {
            _state.update { it.copy(toastMessage = "Укажите IP-адрес шлюза") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isPairingBleGateway = true) }
            val pairRes = repo.bleGateway.pairWithPin(baseUrl, pin)
            pairRes.fold(
                onSuccess = { token ->
                    prefs.bleGatewayUrl = baseUrl
                    prefs.bleGatewayToken = token
                    _state.update {
                        it.copy(
                            isPairingBleGateway = false,
                            bleGatewayUrl = baseUrl,
                            bleGatewayPaired = true,
                            bleGatewayStatusText = "Привязан к $baseUrl — передаю ключи замка...",
                            toastMessage = "BLE-шлюз привязан!"
                        )
                    }
                    if (prefs.xiaomiServiceToken.isNotBlank() || prefs.xiaomiPassToken.isNotBlank()) {
                        provisionLockToBleGateway()
                    } else {
                        testBleGateway()
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isPairingBleGateway = false,
                            toastMessage = err.message ?: "Не удалось привязать BLE-шлюз"
                        )
                    }
                }
            )
        }
    }

    fun testBleGateway() {
        val url = prefs.bleGatewayUrl
        val token = prefs.bleGatewayToken
        if (url.isBlank() || token.isBlank()) return
        viewModelScope.launch {
            repo.bleGateway.fetchLockStatus(url, token).fold(
                onSuccess = { snap ->
                    val summary = formatGatewaySummary(snap)
                    _state.update {
                        it.copy(
                            bleGatewayStatusText = summary,
                            bleGatewayRecentEvents = snap.recentEvents,
                            toastMessage = summary
                        )
                    }
                    syncAll(silent = true, onlyFastTelemetry = true)
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            bleGatewayStatusText = "Нет связи со шлюзом: ${err.message}",
                            toastMessage = "BLE-шлюз недоступен: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun provisionLockToBleGateway(targetLock: UnifiedDevice? = null) {
        if (_state.value.isProvisioningBleGateway) return
        viewModelScope.launch {
            _state.update { it.copy(isProvisioningBleGateway = true) }
            repo.provisionXiaomiLockToGateway(targetLock).fold(
                onSuccess = { msg ->
                    _state.update {
                        it.copy(
                            isProvisioningBleGateway = false,
                            bleGatewayStatusText = msg,
                            toastMessage = msg
                        )
                    }
                    delay(1_200L)
                    testBleGateway()
                },
                onFailure = { err ->
                    val msg = err.message ?: "Ошибка передачи ключей замка"
                    _state.update {
                        it.copy(
                            isProvisioningBleGateway = false,
                            bleGatewayStatusText = "⚠ $msg",
                            toastMessage = msg
                        )
                    }
                }
            )
        }
    }

    fun disconnectBleGateway() {
        prefs.clearBleGateway()
        _state.update {
            it.copy(
                bleGatewayUrl = "",
                bleGatewayPaired = false,
                bleGatewayStatusText = "",
                bleGatewayRecentEvents = emptyList(),
                toastMessage = "BLE-шлюз отключён"
            )
        }
    }

    private fun formatGatewaySummary(snap: com.antigravity.unihome.connectors.BleGatewayLockSnapshot): String = buildString {
        if (!snap.configured) {
            append("Привязан • ждёт ключи E30 (${snap.packetsFromLock} пак.)")
        } else {
            append(if (snap.scannerActive) "Онлайн" else "Пауза BT")
            append(" • ${snap.maskedMac}")
            snap.batteryPercent?.let { append(" • 🔋$it%") }
            append(" • пак. ${snap.packetsFromLock}/${snap.packetsDecrypted}")
            if (snap.activeAlarm.isNotBlank()) append(" • ⚠ ${snap.activeAlarm}")
        }
    }

    fun logoutHomeAssistant() {
        prefs.clearHomeAssistant()
        _state.update { it.copy(toastMessage = "Home Assistant отключён") }
        syncAll()
    }

    fun startHomeAssistantStream(camera: CameraConfig) {
        val url = prefs.homeAssistantUrl
        val token = prefs.homeAssistantToken
        if (url.isBlank() || token.isBlank() || camera.haEntityId.isBlank()) {
            _state.update { it.copy(toastMessage = "Не задан URL/токен Home Assistant или entity_id камеры") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(loadingCameraIds = it.loadingCameraIds + camera.id) }
            val res = repo.homeAssistant.fetchCameraHlsStream(url, token, camera.haEntityId)
            res.fold(
                onSuccess = { streamUrl ->
                    _state.update {
                        it.copy(
                            loadingCameraIds = it.loadingCameraIds - camera.id,
                            activeCloudStreams = it.activeCloudStreams + (
                                camera.id to XiaomiCameraStreamResult(
                                    streamUrl = streamUrl,
                                    protocol = "HA HLS",
                                    stopSiid = -1,
                                    stopAiid = -1
                                )
                            ),
                            toastMessage = "Подключён поток ${camera.name}"
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            loadingCameraIds = it.loadingCameraIds - camera.id,
                            toastMessage = err.message ?: "Не удалось запустить поток Home Assistant"
                        )
                    }
                }
            )
        }
    }

    companion object {
        fun findMatchingCameraConfig(device: UnifiedDevice, cameras: List<CameraConfig>): CameraConfig? {
            val xiaomiDid = device.bindingFor(Ecosystem.MI_HOME)?.externalId.orEmpty()
            if (xiaomiDid.isNotBlank()) {
                cameras.firstOrNull { it.xiaomiDid == xiaomiDid }?.let { return it }
            }
            val haEntity = device.bindingFor(Ecosystem.HOME_ASSISTANT)?.externalId.orEmpty()
            if (haEntity.isNotBlank()) {
                cameras.firstOrNull { it.haEntityId == haEntity }?.let { return it }
            }
            cameras.firstOrNull { it.id == device.uid }?.let { return it }
            cameras.firstOrNull { cam ->
                cam.ecosystem == device.primarySource && cam.home == device.home
            }?.let { return it }
            val firstToken = device.name.substringBefore(" ").trim()
            if (firstToken.length >= 3) {
                cameras.firstOrNull { cam ->
                    cam.name.contains(firstToken, ignoreCase = true) ||
                        device.name.contains(cam.name.substringBefore(" "), ignoreCase = true)
                }?.let { return it }
            }
            return cameras.firstOrNull { it.ecosystem == device.primarySource }
        }
    }
}
