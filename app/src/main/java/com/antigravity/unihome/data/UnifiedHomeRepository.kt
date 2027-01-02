package com.antigravity.unihome.data

import com.antigravity.unihome.connectors.*
import com.antigravity.unihome.model.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class SyncSnapshot(
    val devices: List<UnifiedDevice>,
    val scenarios: List<SmartScenario>,
    val statuses: Map<Ecosystem, ConnectorStatus>,
    val xiaomiVerificationUrl: String? = null
)

class UnifiedHomeRepository(
    val prefs: SecurePrefs,
    val yandex: YandexIoTConnector,
    val tuya: TuyaCloudConnector,
    val xiaomi: XiaomiCloudConnector,
    val midea: MideaCloudConnector,
    val onvif: OnvifPtzClient,
    val tuyaSharing: TuyaSharingConnector = TuyaSharingConnector(),
    val saures: SauresCloudConnector = SauresCloudConnector(),
    val glagol: YandexGlagolClient = YandexGlagolClient(null),
    val ugoos: UgoosLanConnector = UgoosLanConnector(),
    val eirc: EircSpbConnector = EircSpbConnector(),
    val googleHome: GoogleHomeConnector = GoogleHomeConnector(),
    val honorChoice: HonorChoiceConnector = HonorChoiceConnector(),
    val homeAssistant: HomeAssistantConnector = HomeAssistantConnector(),
    val bleGateway: BleLockGatewayConnector = BleLockGatewayConnector(),
    val synology: SynologyBridgeConnector = SynologyBridgeConnector()
) {
    @Volatile var latestDevices: List<UnifiedDevice> = emptyList()
        private set
    @Volatile var latestScenarios: List<SmartScenario> = emptyList()
        private set
    @Volatile private var cachedXiaomiDevices: List<UnifiedDevice>? = null
    @Volatile private var cachedXiaomiStatus: ConnectorStatus? = null
    @Volatile private var cachedMideaDevices: List<UnifiedDevice>? = null
    @Volatile private var cachedMideaStatus: ConnectorStatus? = null
    @Volatile private var cachedSauresDevices: List<UnifiedDevice>? = null
    @Volatile private var cachedSauresStatus: ConnectorStatus? = null
    @Volatile private var cachedQuasarCapsByDevId: Map<String, ParsedYandexCapabilities> = emptyMap()

    fun clearMideaCache() {
        cachedMideaDevices = null
        cachedMideaStatus = null
        midea.clearInMemorySession()
    }

    fun clearSauresCache() {
        cachedSauresDevices = null
        cachedSauresStatus = null
    }

    suspend fun submitSauresToEircNow(
        overrideReadings: SauresTariffReadings? = null
    ): Result<String> {
        val accountNum = prefs.eircAccountNumber.trim()
        if (accountNum.isBlank()) {
            val err = IllegalStateException("Укажите лицевой счёт ЕИРЦ СПб в разделе «Связи»")
            prefs.eircLastSubmitError = err.message.orEmpty()
            return Result.failure(err)
        }
        var authToken = prefs.eircAuthToken.trim()
        if (prefs.eircLogin.isNotBlank() && prefs.eircPassword.isNotBlank() && prefs.eircVerifiedToken.isNotBlank()) {
            when (val r = eirc.login(prefs.eircLogin, prefs.eircPassword, prefs.eircLoginType, prefs.eircVerifiedToken)) {
                is EircLoginResult.Success -> {
                    authToken = r.tokens.auth
                    prefs.eircAuthToken = r.tokens.auth
                    if (r.tokens.verified.isNotBlank()) prefs.eircVerifiedToken = r.tokens.verified
                }
                is EircLoginResult.TwoFactorRequired -> {
                    val err = IllegalStateException("ЕИРЦ СПб запросил повторное 2FA подтверждение в «Связи»")
                    prefs.eircLastSubmitError = err.message.orEmpty()
                    return Result.failure(err)
                }
                is EircLoginResult.Error -> {
                    if (authToken.isBlank()) {
                        prefs.eircLastSubmitError = r.message
                        return Result.failure(IllegalStateException(r.message))
                    }
                }
            }
        }
        if (authToken.isBlank()) {
            val err = IllegalStateException("Войдите в ЛК ЕИРЦ СПб в разделе «Связи»")
            prefs.eircLastSubmitError = err.message.orEmpty()
            return Result.failure(err)
        }

        val readings = overrideReadings ?: run {
            if (prefs.sauresEmail.isBlank() || prefs.sauresPassword.isBlank()) {
                val err = IllegalStateException("Подключите SAURES во вкладке «Связи»")
                prefs.eircLastSubmitError = err.message.orEmpty()
                return Result.failure(err)
            }
            val sauresRes = saures.fetchDevices(
                email = prefs.sauresEmail,
                password = prefs.sauresPassword,
                cachedSid = prefs.sauresSid,
                onSidUpdated = { sid -> prefs.sauresSid = sid }
            )
            val devs = sauresRes.getOrElse {
                prefs.eircLastSubmitError = "SAURES: ${it.message}"
                return Result.failure(it)
            }
            val meterDev = devs.firstOrNull { d ->
                d.name.contains("Электричество", ignoreCase = true) ||
                    EircSpbParser.parseSauresTariffsFromStatus(d.statusText) != null
            } ?: devs.firstOrNull()
            val parsed = meterDev?.let { EircSpbParser.parseSauresTariffsFromStatus(it.statusText) }
            if (parsed == null) {
                val err = IllegalStateException("Не найдены показания Т1/Т2 в SAURES")
                prefs.eircLastSubmitError = err.message.orEmpty()
                return Result.failure(err)
            }
            parsed
        }

        val submitRes = eirc.submitElectricityReadings(authToken, accountNum, readings)
        return submitRes.fold(
            onSuccess = { badge ->
                prefs.eircLastSubmitMonth = EircSpbParser.currentYearMonth()
                prefs.eircLastSubmitText = badge
                prefs.eircLastSubmitError = ""
                Result.success(badge)
            },
            onFailure = { err ->
                prefs.eircLastSubmitError = err.message ?: "Ошибка передачи в ЕИРЦ СПб"
                Result.failure(err)
            }
        )
    }
    /**
     * Converts manually added local RTSP/ONVIF cameras into UnifiedDevice cards
     * so they appear on the dashboard alongside cloud-synced devices.
     */
    fun buildLocalCameraDevices(
        cameras: List<CameraConfig>,
        existingLiveDevices: List<UnifiedDevice>
    ): List<UnifiedDevice> {
        val existingXiaoDids = existingLiveDevices
            .mapNotNull { it.bindingFor(Ecosystem.MI_HOME)?.externalId }
            .toSet()
        val existingHaEntities = existingLiveDevices
            .mapNotNull { it.bindingFor(Ecosystem.HOME_ASSISTANT)?.externalId }
            .toSet()
        return cameras
            .filter { cam ->
                (cam.xiaomiDid.isBlank() || cam.xiaomiDid !in existingXiaoDids) &&
                    (cam.haEntityId.isBlank() || cam.haEntityId !in existingHaEntities)
            }
            .map { cam ->
                UnifiedDevice(
                    uid = cam.id,
                    name = cam.name,
                    home = cam.home,
                    room = cam.room.ifBlank { "Камеры" },
                    category = DeviceCategory.CAMERA,
                    primarySource = cam.ecosystem,
                    linkedSources = listOf(DeviceSourceBinding(cam.ecosystem, cam.id, cam.name)),
                    isOnline = cam.rtspUrl.isNotBlank() || cam.onvifUrl.isNotBlank() || cam.xiaomiDid.isNotBlank(),
                    statusText = if (cam.rtspUrl.isNotBlank()) "RTSP / ONVIF готов" else "Камера",
                    rtspUrl = cam.rtspUrl.ifBlank { null },
                    onvifUrl = cam.onvifUrl.ifBlank { null },
                    onvifUser = cam.username.ifBlank { null },
                    onvifPass = cam.password.ifBlank { null },
                    supportsPtz = cam.supportsPtz
                )
            }
    }

    private fun synologyConfigured(): Boolean =
        prefs.synologyMode != "off" &&
            (prefs.synologyBridgeUrl.isNotBlank() || prefs.synologyExternalUrl.isNotBlank())

    private fun preferSynology(): Boolean =
        prefs.synologyMode == "always" && synologyConfigured()

    private suspend fun trySynologyCommand(
        action: String,
        target: String,
        value: String = "",
        home: String = "",
        uid: String = "",
        channelCode: String = ""
    ): Result<String>? {
        if (!synologyConfigured()) return null
        return synology.sendCommand(
            lanUrl = prefs.synologyBridgeUrl,
            externalUrl = prefs.synologyExternalUrl,
            token = prefs.auraBridgeToken,
            action = action,
            target = target,
            value = value,
            home = home,
            uid = uid,
            channelCode = channelCode
        )
    }

    suspend fun syncAll(
        onlyFastTelemetry: Boolean = false,
        yandexWebCookies: String? = null
    ): SyncSnapshot = coroutineScope {
        val statuses = mutableMapOf<Ecosystem, ConnectorStatus>()
        val liveDevices = mutableListOf<UnifiedDevice>()
        val scenarios = mutableListOf<SmartScenario>()
        scenarios.addAll(prefs.getCustomScenarios())

        val synologyJob = async {
            val needSynology = synologyConfigured() && (
                preferSynology() ||
                    prefs.yandexToken.isBlank() ||
                    (prefs.getTuyaSharingSession() == null && prefs.tuyaAccessId.isBlank())
                )
            if (!needSynology) {
                null
            } else {
                synology.fetchDevicesAndScenarios(
                    lanUrl = prefs.synologyBridgeUrl,
                    externalUrl = prefs.synologyExternalUrl,
                    token = prefs.auraBridgeToken
                ).getOrNull()
            }
        }

        val yandexJob = async {
            val token = prefs.yandexToken
            if (token.isBlank()) {
                statuses[Ecosystem.YANDEX] = ConnectorStatus(Ecosystem.YANDEX, false, false, 0, "Нажмите для входа")
                null
            } else {
                val res = yandex.fetchUserInfo(token)
                res.fold(
                    onSuccess = { data ->
                        statuses[Ecosystem.YANDEX] = ConnectorStatus(
                            Ecosystem.YANDEX, true, true, data.devices.size,
                            "Подключено (${data.devices.size} устр., ${data.scenarios.size} сцен.)",
                            System.currentTimeMillis()
                        )
                        data
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.YANDEX] = ConnectorStatus(
                            Ecosystem.YANDEX, true, false, 0,
                            "Ошибка: ${e.message?.take(60)}"
                        )
                        null
                    }
                )
            }
        }

        val tuyaJob = async {
            val sharingSession = prefs.getTuyaSharingSession()
            if (sharingSession != null) {
                val res = tuyaSharing.fetchDevices(sharingSession) { refreshed ->
                    prefs.saveTuyaSharingSession(refreshed)
                }
                res.fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.TUYA] = ConnectorStatus(
                            Ecosystem.TUYA, true, true, list.size,
                            "Подключено по QR (${list.size} устр.)", System.currentTimeMillis()
                        )
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.TUYA] = ConnectorStatus(
                            Ecosystem.TUYA, true, false, 0,
                            "Ошибка: ${e.message?.take(100)}"
                        )
                        null
                    }
                )
            } else if (prefs.tuyaAccessId.isBlank() || prefs.tuyaAccessSecret.isBlank() || prefs.tuyaUid.isBlank()) {
                statuses[Ecosystem.TUYA] = ConnectorStatus(Ecosystem.TUYA, false, false, 0, "Вход по QR / User Code (без iot.tuya.com)")
                null
            } else {
                val res = tuya.fetchDevices(prefs.tuyaAccessId, prefs.tuyaAccessSecret, prefs.tuyaUid, prefs.tuyaRegion)
                res.fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.TUYA] = ConnectorStatus(
                            Ecosystem.TUYA, true, true, list.size,
                            "Подключено (${list.size} устр.)", System.currentTimeMillis()
                        )
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.TUYA] = ConnectorStatus(
                            Ecosystem.TUYA, true, false, 0,
                            "Ошибка: ${e.message?.take(100)}"
                        )
                        null
                    }
                )
            }
        }

        var pendingXiaomi2FaUrl: String? = null

        val xiaomiJob = async {
            if (onlyFastTelemetry && cachedXiaomiStatus != null) {
                statuses[Ecosystem.MI_HOME] = cachedXiaomiStatus!!
                return@async cachedXiaomiDevices
            }
            val regions = prefs.getXiaomiRegions()
            val hasSession = prefs.xiaomiUserId.isNotBlank() &&
                prefs.xiaomiServiceToken.isNotBlank() &&
                prefs.xiaomiSsecurity.isNotBlank()
            val hasPassToken = prefs.xiaomiUserId.isNotBlank() && prefs.xiaomiPassToken.isNotBlank()
            val hasCreds = prefs.xiaomiUsername.isNotBlank() && prefs.xiaomiPassword.isNotBlank()

            if (!hasSession && !hasPassToken && !hasCreds) {
                statuses[Ecosystem.MI_HOME] = ConnectorStatus(
                    Ecosystem.MI_HOME, false, false, 0,
                    "Режимы: ${regions.joinToString("+") { it.uppercase() }} • Нажмите вход"
                )
                return@async null
            }

            var session: XiaomiAuthSession? = if (hasSession) {
                XiaomiAuthSession(
                    prefs.xiaomiUserId,
                    prefs.xiaomiServiceToken,
                    prefs.xiaomiSsecurity,
                    prefs.xiaomiPassToken
                )
            } else null

            if (session == null && hasPassToken) {
                xiaomi.loginWithPassToken(prefs.xiaomiUserId, prefs.xiaomiPassToken, prefs.xiaomiDeviceId)
                    .onSuccess { s ->
                        prefs.xiaomiUserId = s.userId
                        prefs.xiaomiServiceToken = s.serviceToken
                        prefs.xiaomiSsecurity = s.ssecurity
                        session = s
                    }
            }

            if (session == null && hasCreds) {
                when (val outcome = xiaomi.loginWithPassword(prefs.xiaomiUsername, prefs.xiaomiPassword, prefs.xiaomiDeviceId)) {
                    is XiaomiLoginOutcome.Success -> {
                        val s = outcome.session
                        prefs.xiaomiUserId = s.userId
                        prefs.xiaomiServiceToken = s.serviceToken
                        prefs.xiaomiSsecurity = s.ssecurity
                        if (s.passToken.isNotBlank()) prefs.xiaomiPassToken = s.passToken
                        session = s
                    }
                    is XiaomiLoginOutcome.NeedsVerification -> {
                        pendingXiaomi2FaUrl = outcome.notificationUrl
                        statuses[Ecosystem.MI_HOME] = ConnectorStatus(
                            Ecosystem.MI_HOME, true, false, 0,
                            outcome.message
                        )
                        return@async null
                    }
                    is XiaomiLoginOutcome.Failure -> {
                        statuses[Ecosystem.MI_HOME] = ConnectorStatus(
                            Ecosystem.MI_HOME, true, false, 0,
                            outcome.message.take(75)
                        )
                        return@async null
                    }
                }
            }

            val activeSession = session ?: return@async null
            var multi = xiaomi.fetchDevicesMultiRegion(activeSession, regions)

            // If session expired across all regions and we have passToken, auto-refresh once!
            if (multi.devices.isEmpty() && multi.errorsByRegion.size == regions.size && prefs.xiaomiPassToken.isNotBlank()) {
                val refreshed = xiaomi.loginWithPassToken(prefs.xiaomiUserId, prefs.xiaomiPassToken, prefs.xiaomiDeviceId).getOrNull()
                if (refreshed != null) {
                    prefs.xiaomiServiceToken = refreshed.serviceToken
                    prefs.xiaomiSsecurity = refreshed.ssecurity
                    multi = xiaomi.fetchDevicesMultiRegion(refreshed, regions)
                }
            }

            val anySuccess = multi.countByRegion.isNotEmpty()
            if (anySuccess) {
                val breakdown = multi.countByRegion.entries.joinToString(" • ") { (r, c) ->
                    "${r.uppercase()}: $c"
                }
                statuses[Ecosystem.MI_HOME] = ConnectorStatus(
                    Ecosystem.MI_HOME, true, true, multi.devices.size,
                    "Подключено: ${multi.devices.size} устр. ($breakdown)",
                    System.currentTimeMillis()
                )
                cachedXiaomiDevices = multi.devices
                cachedXiaomiStatus = statuses[Ecosystem.MI_HOME]
                multi.devices
            } else {
                val errSummary = multi.errorsByRegion.entries.firstOrNull()?.let { "${it.key.uppercase()}: ${it.value}" }
                    ?: "Ошибка загрузки Mi Cloud"
                statuses[Ecosystem.MI_HOME] = ConnectorStatus(
                    Ecosystem.MI_HOME, true, false, 0,
                    errSummary
                )
                cachedXiaomiStatus = statuses[Ecosystem.MI_HOME]
                null
            }
        }

        val mideaJob = async {
            if (onlyFastTelemetry && cachedMideaStatus != null) {
                statuses[Ecosystem.MIDEA] = cachedMideaStatus!!
                return@async cachedMideaDevices
            }
            if (prefs.mideaEmail.isBlank() || prefs.mideaPassword.isBlank()) {
                statuses[Ecosystem.MIDEA] = ConnectorStatus(Ecosystem.MIDEA, false, false, 0, "Введите аккаунт Midea")
                cachedMideaDevices = null
                cachedMideaStatus = statuses[Ecosystem.MIDEA]
                null
            } else {
                val cached = if (prefs.mideaAccessToken.isNotBlank() && prefs.mideaProxyUrl.isNotBlank()) {
                    MideaCachedSession(
                        accessToken = prefs.mideaAccessToken,
                        uid = prefs.mideaUid,
                        proxyUrl = prefs.mideaProxyUrl
                    )
                } else null
                midea.fetchDevices(
                    email = prefs.mideaEmail,
                    password = prefs.mideaPassword,
                    cachedSession = cached,
                    onSessionUpdated = { s ->
                        prefs.mideaAccessToken = s.accessToken
                        prefs.mideaUid = s.uid
                        prefs.mideaProxyUrl = s.proxyUrl
                    }
                ).fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.MIDEA] = ConnectorStatus(
                            Ecosystem.MIDEA, true, true, list.size,
                            "Подключено (${list.size} устр.)", System.currentTimeMillis()
                        )
                        cachedMideaDevices = list
                        cachedMideaStatus = statuses[Ecosystem.MIDEA]
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.MIDEA] = ConnectorStatus(
                            Ecosystem.MIDEA, true, false, 0,
                            "Ошибка: ${e.message?.take(110)}"
                        )
                        cachedMideaStatus = statuses[Ecosystem.MIDEA]
                        null
                    }
                )
            }
        }

        val sauresJob = async {
            if (onlyFastTelemetry && cachedSauresStatus != null) {
                statuses[Ecosystem.SAURES] = cachedSauresStatus!!
                return@async cachedSauresDevices
            }
            if (prefs.sauresEmail.isBlank() || prefs.sauresPassword.isBlank()) {
                statuses[Ecosystem.SAURES] = ConnectorStatus(Ecosystem.SAURES, false, false, 0, "Введите аккаунт SAURES")
                cachedSauresDevices = null
                cachedSauresStatus = statuses[Ecosystem.SAURES]
                null
            } else {
                saures.fetchDevices(
                    email = prefs.sauresEmail,
                    password = prefs.sauresPassword,
                    cachedSid = prefs.sauresSid,
                    onSidUpdated = { sid -> prefs.sauresSid = sid }
                ).fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.SAURES] = ConnectorStatus(
                            Ecosystem.SAURES, true, true, list.size,
                            "Подключено (${list.size} счётч.)", System.currentTimeMillis()
                        )
                        cachedSauresDevices = list
                        cachedSauresStatus = statuses[Ecosystem.SAURES]
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.SAURES] = ConnectorStatus(
                            Ecosystem.SAURES, true, false, 0,
                            "Ошибка: ${e.message?.take(110)}"
                        )
                        cachedSauresStatus = statuses[Ecosystem.SAURES]
                        null
                    }
                )
            }
        }

        val googleHomeJob = async {
            val saved = prefs.getGoogleHomeDevices()
            val sdmProject = prefs.googleSdmProjectId
            val sdmToken = prefs.googleSdmAccessToken
            if (saved.isEmpty() && (sdmProject.isBlank() || sdmToken.isBlank())) {
                statuses[Ecosystem.GOOGLE_HOME] = ConnectorStatus(
                    Ecosystem.GOOGLE_HOME, false, false, 0,
                    "Нажмите «Найти устройства» (LAN / SDM)"
                )
                emptyList()
            } else {
                googleHome.buildUnifiedDevices(saved, sdmProject, sdmToken).fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.GOOGLE_HOME] = ConnectorStatus(
                            Ecosystem.GOOGLE_HOME, true, true, list.size,
                            "Подключено (${list.size} устр.)", System.currentTimeMillis()
                        )
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.GOOGLE_HOME] = ConnectorStatus(
                            Ecosystem.GOOGLE_HOME, true, false, 0,
                            "Ошибка: ${e.message?.take(100)}"
                        )
                        emptyList()
                    }
                )
            }
        }

        val honorJob = async {
            val saved = prefs.getHonorDevices()
            if (saved.isEmpty()) {
                statuses[Ecosystem.HONOR_CHOICE] = ConnectorStatus(
                    Ecosystem.HONOR_CHOICE, false, false, 0,
                    "Нажмите «Найти Honor / Choice» (LAN + BLE)"
                )
                emptyList()
            } else {
                val list = honorChoice.buildUnifiedDevices(saved)
                statuses[Ecosystem.HONOR_CHOICE] = ConnectorStatus(
                    Ecosystem.HONOR_CHOICE, true, true, list.size,
                    "Подключено (${list.size} устр.)", System.currentTimeMillis()
                )
                list
            }
        }

        val homeAssistantJob = async {
            val url = prefs.homeAssistantUrl
            val token = prefs.homeAssistantToken
            if (url.isBlank() || token.isBlank()) {
                statuses[Ecosystem.HOME_ASSISTANT] = ConnectorStatus(
                    Ecosystem.HOME_ASSISTANT, false, false, 0,
                    "Укажите URL и Long-Lived токен HA"
                )
                emptyList()
            } else {
                homeAssistant.fetchDevices(url, token, HomeLocation.DEFAULT).fold(
                    onSuccess = { list ->
                        statuses[Ecosystem.HOME_ASSISTANT] = ConnectorStatus(
                            Ecosystem.HOME_ASSISTANT, true, true, list.size,
                            "Подключено (${list.size} устр.)", System.currentTimeMillis()
                        )
                        list
                    },
                    onFailure = { e ->
                        statuses[Ecosystem.HOME_ASSISTANT] = ConnectorStatus(
                            Ecosystem.HOME_ASSISTANT, true, false, 0,
                            "Ошибка: ${e.message?.take(100)}"
                        )
                        emptyList()
                    }
                )
            }
        }

        val yandexRes = yandexJob.await()
        // Launch Yandex Glagol local WebSocket speaker probe immediately in parallel with Xiaomi/Tuya/Midea/SAURES
        val glagolJob = async {
            val speakers = yandexRes?.devices?.filter { it.category == DeviceCategory.SPEAKER }.orEmpty()
            if (speakers.isNotEmpty() && prefs.yandexToken.isNotBlank()) {
                glagol.probeSpeakers(prefs.yandexToken, yandexWebCookies, speakers)
            } else {
                emptyMap()
            }
        }
        val quasarIrJob = async {
            val irTargets = yandexRes?.devices?.filter {
                it.category == DeviceCategory.TV || it.category == DeviceCategory.CLIMATE_AC
            }.orEmpty()
            if (!onlyFastTelemetry && irTargets.isNotEmpty()) {
                val map = mutableMapOf<String, ParsedYandexCapabilities>()
                for (dev in irTargets) {
                    val yaId = dev.bindingFor(Ecosystem.YANDEX)?.externalId ?: continue
                    yandex.fetchQuasarDeviceCapabilities(yaId, yandexWebCookies, prefs.yandexToken)
                        .onSuccess { caps -> map[yaId] = caps }
                }
                if (map.isNotEmpty()) {
                    cachedQuasarCapsByDevId = cachedQuasarCapsByDevId + map
                }
                cachedQuasarCapsByDevId
            } else {
                cachedQuasarCapsByDevId
            }
        }
        val synologyRes = synologyJob.await()
        val tuyaRes = tuyaJob.await()
        val xiaomiRes = xiaomiJob.await()
        val mideaRes = mideaJob.await()
        val sauresRes = sauresJob.await()
        val googleHomeRes = googleHomeJob.await()
        val honorRes = honorJob.await()
        val homeAssistantRes = homeAssistantJob.await()
        val liveSpeakerStates = glagolJob.await()
        val quasarIrCaps = quasarIrJob.await()
        val hasGwPrefs = prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank()
        var bleGatewaySnap = if (hasGwPrefs) {
            async { bleGateway.fetchLockStatus(prefs.bleGatewayUrl, prefs.bleGatewayToken).getOrNull() }.await()
        } else null
        if (!onlyFastTelemetry && hasGwPrefs && bleGatewaySnap != null && bleGatewaySnap!!.configured && prefs.bleGatewayProvisionRev < 2) {
            val provLock = xiaomiRes?.firstOrNull { it.category == DeviceCategory.DOOR_LOCK }
            val reProvOk = runCatching { provisionXiaomiLockToGateway(provLock).isSuccess }.getOrDefault(false)
            if (reProvOk) {
                bleGatewaySnap = bleGateway.fetchLockStatus(prefs.bleGatewayUrl, prefs.bleGatewayToken).getOrNull() ?: bleGatewaySnap
            }
        }

        // Optional silent per-device Ugoos / Android TV BT remote battery refresh
        if (!onlyFastTelemetry) {
            val boxConfigs = prefs.getUgoosBoxConfigs()
            val kp = prefs.getOrCreateUgoosAdbKeyPair()
            if (boxConfigs.isNotEmpty()) {
                boxConfigs.forEach { (uid, cfg) ->
                    if (cfg.ip.isNotBlank()) {
                        runCatching {
                            ugoos.fetchRemoteBattery(cfg.ip, cfg.port, kp).onSuccess { info ->
                                if (info.batteryPercent != null || info.boxModel.isNotBlank()) {
                                    prefs.saveCachedUgoosRemoteBatteryFor(
                                        uid = uid,
                                        battery = info.batteryPercent,
                                        remoteName = info.remoteName,
                                        boxModel = info.boxModel,
                                        updatedSec = info.timestampSec
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (prefs.ugoosIp.isNotBlank()) {
                runCatching {
                    ugoos.fetchRemoteBattery(prefs.ugoosIp, prefs.ugoosPort, kp)
                        .onSuccess { info ->
                            if (info.batteryPercent != null) {
                                prefs.saveCachedUgoosRemoteBattery(
                                    battery = info.batteryPercent,
                                    remoteName = info.remoteName,
                                    updatedSec = info.timestampSec
                                )
                            }
                        }
                }
            }
        }

        val cameras = prefs.getCameras()
        val configuredCams = cameras.count { it.rtspUrl.isNotBlank() || it.onvifUrl.isNotBlank() }
        statuses[Ecosystem.TDSEE] = ConnectorStatus(
            ecosystem = Ecosystem.TDSEE,
            isConfigured = configuredCams > 0,
            isConnected = configuredCams > 0,
            deviceCount = cameras.size,
            message = if (configuredCams > 0) "RTSP/ONVIF настроено ($configuredCams из ${cameras.size})" else "Готов быстрый запуск TDSEE + настройка RTSP"
        )

        yandexRes?.let {
            liveDevices.addAll(it.devices)
            scenarios.addAll(it.scenarios)
        }
        tuyaRes?.let { liveDevices.addAll(it) }
        if (synologyRes != null) {
            val (synDevices, synScenarios) = synologyRes
            // Before skipping stale Synology Tuya/multigang snapshots, copy their custom channel
            // labels onto live Tuya multi-gang devices while keeping 100% live Tuya ON/OFF states.
            val enrichedLive = DeviceMerger.enrichMultiGangChannelLabels(liveDevices, synDevices)
            if (enrichedLive !== liveDevices) {
                liveDevices.clear()
                liveDevices.addAll(enrichedLive)
            }
            val localLoadedSources = liveDevices.map { it.primarySource }.toSet()
            val yCount = synDevices.count { it.primarySource == Ecosystem.YANDEX }
            val tCount = synDevices.count { it.primarySource == Ecosystem.TUYA }
            if (Ecosystem.YANDEX !in localLoadedSources && (preferSynology() || prefs.yandexToken.isBlank())) {
                statuses[Ecosystem.YANDEX] = ConnectorStatus(
                    Ecosystem.YANDEX, true, true, yCount,
                    "Через Synology/NAS 24/7 ($yCount устр., ${synScenarios.size} сцен.)",
                    System.currentTimeMillis()
                )
            }
            if (Ecosystem.TUYA !in localLoadedSources && (preferSynology() || (prefs.getTuyaSharingSession() == null && prefs.tuyaAccessId.isBlank()))) {
                statuses[Ecosystem.TUYA] = ConnectorStatus(
                    Ecosystem.TUYA, true, true, tCount,
                    "Через Synology/NAS 24/7 ($tCount устр.)",
                    System.currentTimeMillis()
                )
            }
            val addedUids = liveDevices.map { it.uid }.toMutableSet()
            val coveredYandexChannelIds = liveDevices
                .flatMap { it.channels }
                .mapNotNull { it.yandexDeviceId.takeIf { id -> id.isNotBlank() } }
                .toSet()
            val coveredChannelLabelsByHome = liveDevices
                .filter { it.channels.size >= 2 }
                .groupBy { it.home }
                .mapValues { (_, list) ->
                    list.flatMap { d ->
                        d.channels.map { DeviceMerger.normalizeName(it.label) }
                    }.filter { it.length >= 2 }.toSet()
                }
            for (sd in synDevices) {
                val isTuyaLike = sd.primarySource == Ecosystem.TUYA ||
                    sd.uid.startsWith("tuya_") ||
                    sd.uid.startsWith("multigang_")
                val sdYandexId = sd.bindingFor(Ecosystem.YANDEX)?.externalId.orEmpty()
                val isCoveredYandexChannel = sd.primarySource == Ecosystem.YANDEX && (
                    (sdYandexId.isNotBlank() && sdYandexId in coveredYandexChannelIds) ||
                        (sd.category in setOf(DeviceCategory.LIGHT, DeviceCategory.SOCKET, DeviceCategory.SWITCH) &&
                            DeviceMerger.normalizeName(sd.name) in coveredChannelLabelsByHome[sd.home].orEmpty())
                    )
                val keepFromSyn = when {
                    sd.uid in addedUids -> false
                    isCoveredYandexChannel -> false
                    isTuyaLike && Ecosystem.TUYA in localLoadedSources -> false
                    sd.uid.startsWith("multigang_") && Ecosystem.YANDEX in localLoadedSources -> false
                    sd.primarySource == Ecosystem.YANDEX ->
                        sd.primarySource !in localLoadedSources
                    isTuyaLike ->
                        sd.primarySource !in localLoadedSources
                    else -> sd.primarySource !in localLoadedSources &&
                        liveDevices.none { it.name.equals(sd.name, ignoreCase = true) && it.home == sd.home }
                }
                if (keepFromSyn) {
                    liveDevices.add(sd)
                    addedUids.add(sd.uid)
                }
            }
            val scenIds = scenarios.map { it.id }.toMutableSet()
            for (ss in synScenarios) {
                if (ss.id !in scenIds) {
                    scenarios.add(ss)
                    scenIds.add(ss.id)
                }
            }
        }
        xiaomiRes?.let { xiaomiDevices ->
            liveDevices.addAll(xiaomiDevices)
            // AUTO-BIND live Xiaomi cameras (e.g., Smart Camera C300) into Cameras tab automatically!
            val liveXiaomiCams = xiaomiDevices.filter { it.category == DeviceCategory.CAMERA }
            if (liveXiaomiCams.isNotEmpty()) {
                val updatedCams = prefs.getCameras().toMutableList()
                var changed = false
                for (camDev in liveXiaomiCams) {
                    val b = camDev.bindingFor(Ecosystem.MI_HOME) ?: continue
                    val did = b.externalId
                    val model = b.model
                    val miSrv = b.extraParams["mi_server"].orEmpty().ifBlank { "ru" }
                    val ip = b.extraParams["local_ip"].orEmpty()
                    val existingIdx = updatedCams.indexOfFirst {
                        it.xiaomiDid == did ||
                            (it.id == "cam_xiaomi_c300" && (camDev.name.contains("c300", true) || camDev.name.contains("коридор", true) || model.contains("camera", true)))
                    }
                    if (existingIdx >= 0) {
                        val cur = updatedCams[existingIdx]
                        val next = cur.copy(
                            name = camDev.name.ifBlank { cur.name },
                            home = camDev.home,
                            room = camDev.room,
                            xiaomiDid = did,
                            xiaomiModel = model,
                            xiaomiServer = miSrv,
                            localIp = ip
                        )
                        if (next != cur) {
                            updatedCams[existingIdx] = next
                            changed = true
                        }
                    } else {
                        updatedCams.add(
                            CameraConfig(
                                id = "cam_xiaomi_$did",
                                name = camDev.name,
                                home = camDev.home,
                                room = camDev.room,
                                ecosystem = Ecosystem.MI_HOME,
                                supportsPtz = true,
                                xiaomiDid = did,
                                xiaomiModel = model,
                                xiaomiServer = miSrv,
                                localIp = ip
                            )
                        )
                        changed = true
                    }
                }
                if (changed) prefs.saveCameras(updatedCams)
            }
        }
        mideaRes?.let { liveDevices.addAll(it) }
        sauresRes?.let { liveDevices.addAll(it) }
        if (googleHomeRes.isNotEmpty()) liveDevices.addAll(googleHomeRes)
        if (honorRes.isNotEmpty()) liveDevices.addAll(honorRes)
        if (homeAssistantRes.isNotEmpty()) {
            liveDevices.addAll(homeAssistantRes)
            // AUTO-BIND Home Assistant cameras (Imou Ranger 2, Thingino Xiaomi, ONVIF, etc.) into Cameras tab
            val haCams = homeAssistantRes.filter { it.category == DeviceCategory.CAMERA }
            if (haCams.isNotEmpty()) {
                val updatedCams = prefs.getCameras().toMutableList()
                var changed = false
                for (camDev in haCams) {
                    val entityId = camDev.bindingFor(Ecosystem.HOME_ASSISTANT)?.externalId ?: continue
                    val camId = "cam_ha_${entityId.replace('.', '_')}"
                    val existingIdx = updatedCams.indexOfFirst { it.haEntityId == entityId || it.id == camId }
                    if (existingIdx >= 0) {
                        val cur = updatedCams[existingIdx]
                        val next = cur.copy(
                            name = camDev.name.ifBlank { cur.name },
                            haEntityId = entityId
                        )
                        if (next != cur) {
                            updatedCams[existingIdx] = next
                            changed = true
                        }
                    } else {
                        updatedCams.add(
                            CameraConfig(
                                id = camId,
                                name = camDev.name,
                                home = camDev.home,
                                room = camDev.room,
                                ecosystem = Ecosystem.HOME_ASSISTANT,
                                supportsPtz = true,
                                haEntityId = entityId
                            )
                        )
                        changed = true
                    }
                }
                if (changed) prefs.saveCameras(updatedCams)
            }
        }

        // Apply Yandex Glagol local WebSocket live playback state & Quasar IR capabilities
        val enrichedLiveDevices = liveDevices.map { dev ->
            async {
                var nextDev = dev
                if (liveSpeakerStates.isNotEmpty() && nextDev.category == DeviceCategory.SPEAKER) {
                    val extId = nextDev.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id").orEmpty()
                    val qid = YandexGlagolParser.parseQuasarExternalId(extId)?.first?.uppercase()
                    val st = qid?.let { liveSpeakerStates[it] }
                    if (st != null) {
                        nextDev = nextDev.copy(
                            isOn = st.isActive,
                            statusText = st.formatStatusLabel(),
                            speakerPlayback = st.toPlaybackState()
                        )
                    }
                }
                if (quasarIrCaps.isNotEmpty() && (nextDev.category == DeviceCategory.TV || nextDev.category == DeviceCategory.CLIMATE_AC)) {
                    val yaId = nextDev.bindingFor(Ecosystem.YANDEX)?.externalId
                    val qCaps = yaId?.let { quasarIrCaps[it] }
                    if (qCaps != null) {
                        nextDev = nextDev.copy(
                            modeCapabilities = qCaps.modes.ifEmpty { nextDev.modeCapabilities },
                            rangeCapabilities = qCaps.ranges.ifEmpty { nextDev.rangeCapabilities },
                            toggleCapabilities = qCaps.toggles.ifEmpty { nextDev.toggleCapabilities },
                            customButtons = qCaps.customButtons.ifEmpty { nextDev.customButtons },
                            onOffRetrievable = qCaps.onOffRetrievable,
                            onOffSplit = qCaps.onOffSplit || nextDev.onOffSplit
                        )
                    }
                }
                if (isUgoosSetTopBox(nextDev)) {
                    val cfg = getUgoosConfigFor(nextDev)
                    val savedCfg = prefs.getUgoosBoxConfig(nextDev.uid, allowLegacyFallback = isLegacyDefaultX5Box(nextDev))
                    val cachedBatt = savedCfg?.cachedBattery
                    val cachedTs = savedCfg?.updatedSec
                    val awake = cfg?.ip?.trim()?.takeIf { it.isNotBlank() }?.let { boxIp ->
                        kotlinx.coroutines.withTimeoutOrNull(1800L) {
                            ugoos.isBoxAwake(boxIp, cfg.port, prefs.getOrCreateUgoosAdbKeyPair())
                        }
                    }
                    android.util.Log.i("UniHomeUgoos", "Box [${nextDev.name}] uid=${nextDev.uid} ip=${cfg?.ip} awake=$awake")
                    nextDev = nextDev.copy(
                        battery = if (cachedBatt != null && nextDev.battery == null) cachedBatt else nextDev.battery,
                        lastUpdatedSec = if (cachedBatt != null && nextDev.battery == null) (cachedTs ?: nextDev.lastUpdatedSec) else nextDev.lastUpdatedSec,
                        isOn = awake ?: nextDev.isOn,
                        isOnline = if (awake != null) true else nextDev.isOnline,
                        statusText = when (awake) {
                            true -> "Включена · ${cfg?.ip}"
                            false -> "Выключена · ${cfg?.ip}"
                            null -> nextDev.statusText
                        }
                    )
                }
                if (bleGatewaySnap != null && bleGatewaySnap.configured && nextDev.category == DeviceCategory.DOOR_LOCK) {
                    nextDev = BleLockGatewayParser.mergeGatewayIntoLockDevice(nextDev, bleGatewaySnap)
                    prefs.saveCachedLockTelemetry(nextDev.uid, nextDev.battery, nextDev.statusText)
                }
                nextDev
            }
        }.map { it.await() }

        // Include user-configured local RTSP/ONVIF cameras alongside cloud devices
        val localCamDevices = buildLocalCameraDevices(cameras, enrichedLiveDevices)

        // Attach saved RTSP/ONVIF configs to any matching live cameras
        val allCombined = (enrichedLiveDevices + localCamDevices).map { dev ->
            if (dev.category == DeviceCategory.CAMERA) {
                val matchCam = cameras.firstOrNull { cam ->
                    cam.id == dev.uid ||
                        (cam.ecosystem == dev.primarySource && cam.home == dev.home) ||
                        dev.name.contains(cam.name.substringBefore(" "), ignoreCase = true)
                }
                if (matchCam != null) {
                    dev.copy(
                        rtspUrl = matchCam.rtspUrl.ifBlank { dev.rtspUrl },
                        onvifUrl = matchCam.onvifUrl.ifBlank { dev.onvifUrl },
                        onvifUser = matchCam.username.ifBlank { dev.onvifUser },
                        onvifPass = matchCam.password.ifBlank { dev.onvifPass },
                        supportsPtz = matchCam.supportsPtz || dev.supportsPtz
                    )
                } else dev
            } else dev
        }

        val hiddenIds = prefs.getHiddenDeviceIds()
        val visibleCombined = allCombined.filterNot { dev ->
            dev.uid in hiddenIds ||
                (dev.linkedSources.isNotEmpty() && dev.linkedSources.all { it.externalId in hiddenIds })
        }

        val mergedDevices = if (prefs.deduplicationEnabled) {
            DeviceMerger.deduplicate(visibleCombined)
        } else {
            visibleCombined
        }

        val finalDevices = DeviceMerger.applyPlacementsAndFavorites(
            devices = mergedDevices,
            placements = prefs.getPlacementOverrides(),
            favorites = prefs.getFavorites()
        )
        recordSensorTemperatureSamples(finalDevices)
        recordDevicePowerSamples(finalDevices)
        latestDevices = finalDevices
        latestScenarios = scenarios

        SyncSnapshot(
            devices = finalDevices,
            scenarios = scenarios,
            statuses = statuses,
            xiaomiVerificationUrl = pendingXiaomi2FaUrl
        )
    }

    private fun sensorHistoryKey(device: UnifiedDevice): String {
        val tuyaId = device.bindingFor(Ecosystem.TUYA)?.externalId.orEmpty()
        if (tuyaId.isNotBlank()) return "tuya_$tuyaId"
        val yaId = device.bindingFor(Ecosystem.YANDEX)?.externalId.orEmpty()
        if (yaId.isNotBlank()) return "yandex_$yaId"
        return device.uid
    }

    private fun recordSensorTemperatureSamples(devices: List<UnifiedDevice>): Int {
        val nowMs = System.currentTimeMillis()
        var recorded = 0
        for (dev in devices) {
            val t = dev.temperature ?: continue
            if (!dev.isOnline || dev.isDemoPlaceholder) continue
            val key = sensorHistoryKey(dev)
            val prev = prefs.getTemperatureHistory(key)
            val updated = TemperatureHistoryLogic.recordSample(prev, nowMs, t)
            if (updated != prev) {
                prefs.saveTemperatureHistory(key, updated)
            }
            recorded++
        }
        return recorded
    }

    /**
     * Lightweight background telemetry fetch (Tuya Sharing + Yandex IoT only, <0.5s) invoked by
     * WorkManager every 15 minutes so daily temperature & power charts accumulate from 00:00
     * even while UniHome is closed.
     */
    suspend fun collectBackgroundTelemetrySnapshot(): Pair<Int, Int> = coroutineScope {
        val tuyaDeferred = async {
            val sharingSession = prefs.getTuyaSharingSession()
            if (sharingSession != null) {
                tuyaSharing.fetchDevices(sharingSession) { refreshed ->
                    prefs.saveTuyaSharingSession(refreshed)
                }.getOrDefault(emptyList())
            } else emptyList()
        }
        val yandexDeferred = async {
            val token = prefs.yandexToken
            if (token.isNotBlank()) {
                yandex.fetchUserInfo(token).getOrNull()?.devices.orEmpty()
            } else emptyList()
        }
        val combined = tuyaDeferred.await() + yandexDeferred.await()
        if (combined.isEmpty()) return@coroutineScope 0 to 0
        val merged = if (prefs.deduplicationEnabled) DeviceMerger.deduplicate(combined) else combined
        val tempCount = recordSensorTemperatureSamples(merged)
        val powerCount = recordDevicePowerSamples(merged)
        tempCount to powerCount
    }

    suspend fun fetchSensorTemperatureHistoryToday(
        device: UnifiedDevice,
        yandexWebCookies: String?
    ): Pair<List<TemperaturePoint>, String> {
        val nowMs = System.currentTimeMillis()
        val startMs = TemperatureHistoryLogic.startOfTodayMs(nowMs)
        val key = sensorHistoryKey(device)
        val localPoints = prefs.getTemperatureHistory(key)

        var cloudPoints = emptyList<TemperaturePoint>()
        var sourceLabel = "Автосбор UniHome (каждые 15 мин)"

        // Query Yandex Quasar graph for native Yandex sensors (Tuya QR Sharing SDK does not expose /report-logs)
        val yaId = device.bindingFor(Ecosystem.YANDEX)?.externalId.orEmpty()
        if (yaId.isNotBlank() && !yandexWebCookies.isNullOrBlank()) {
            val res = yandex.fetchTemperatureHistoryToday(
                deviceId = yaId,
                startTimeSec = startMs / 1000L,
                endTimeSec = nowMs / 1000L,
                webCookies = yandexWebCookies
            )
            val pts = res.getOrDefault(emptyList())
            if (pts.isNotEmpty()) {
                cloudPoints = pts
                sourceLabel = "Яндекс Умный дом • сегодня с 00:00"
            }
        }

        val merged = TemperatureHistoryLogic.mergeAndFilterToday(
            cloudPoints = cloudPoints,
            localPoints = localPoints,
            currentTemp = device.temperature,
            nowMs = nowMs
        )
        if (cloudPoints.isNotEmpty()) {
            var cached = localPoints
            for (pt in cloudPoints) {
                cached = TemperatureHistoryLogic.recordSample(cached, pt.timestampMs, pt.tempC)
            }
            prefs.saveTemperatureHistory(key, cached)
        }
        val labeledSource = if (cloudPoints.isEmpty()) {
            "Фоновый журнал UniHome (15 мин • ${merged.size} точ.)"
        } else sourceLabel
        return merged to labeledSource
    }

    private fun recordDevicePowerSamples(devices: List<UnifiedDevice>): Int {
        val nowMs = System.currentTimeMillis()
        var recorded = 0
        for (dev in devices) {
            if (dev.isDemoPlaceholder) continue
            val isMetered = dev.powerWatts != null ||
                dev.isProtectedBreaker ||
                dev.name.contains("обогреватель", ignoreCase = true)
            if (!isMetered) continue
            val effectiveW = if (dev.isOnline) (dev.powerWatts ?: 0.0) else 0.0
            val key = sensorHistoryKey(dev)
            val prev = prefs.getPowerHistory(key)
            val updated = PowerHistoryLogic.recordSample(prev, nowMs, effectiveW)
            if (updated != prev) {
                prefs.savePowerHistory(key, updated)
            }
            recorded++
        }
        return recorded
    }

    suspend fun fetchDevicePowerHistoryToday(
        device: UnifiedDevice,
        yandexWebCookies: String?
    ): Triple<List<PowerPoint>, Double?, String> {
        val nowMs = System.currentTimeMillis()
        val startMs = TemperatureHistoryLogic.startOfTodayMs(nowMs)
        val key = sensorHistoryKey(device)
        val localPoints = prefs.getPowerHistory(key)

        var cloudPoints = emptyList<PowerPoint>()
        var reportedKwh: Double? = null
        var sourceLabel = "Фоновый журнал UniHome (15 мин)"

        val yaId = device.bindingFor(Ecosystem.YANDEX)?.externalId.orEmpty()
        if (yaId.isNotBlank() && !yandexWebCookies.isNullOrBlank()) {
            val res = yandex.fetchPowerHistoryToday(
                deviceId = yaId,
                startTimeSec = startMs / 1000L,
                endTimeSec = nowMs / 1000L,
                webCookies = yandexWebCookies
            )
            val pts = res.getOrDefault(emptyList())
            if (pts.isNotEmpty()) {
                cloudPoints = pts
                sourceLabel = "Яндекс Умный дом • сегодня с 00:00"
            }
        }

        val effectiveCurrentW = if (device.isOnline) (device.powerWatts ?: if (device.isOn == false) 0.0 else null) else 0.0
        val merged = PowerHistoryLogic.mergeAndFilterToday(
            cloudPoints = cloudPoints,
            localPoints = localPoints,
            currentWatts = effectiveCurrentW,
            nowMs = nowMs
        )
        val totalKwh = reportedKwh ?: PowerHistoryLogic.estimateEnergyKwh(merged)
        if (cloudPoints.isNotEmpty()) {
            var cached = localPoints
            for (pt in cloudPoints) {
                cached = PowerHistoryLogic.recordSample(cached, pt.timestampMs, pt.watts)
            }
            prefs.savePowerHistory(key, cached)
        }
        val labeledSource = if (cloudPoints.isEmpty()) {
            "Фоновый журнал UniHome (15 мин • ${merged.size} точ.)"
        } else sourceLabel
        return Triple(merged, totalKwh, labeledSource)
    }

    /**
     * Immediately refreshes a single Xiaomi Door Lock's recent entries, battery, and status
     * directly from Mi Cloud (~0.3s) and updates the local Xiaomi cache so fast ticks preserve it.
     */
    suspend fun refreshDoorLockFromCloud(device: UnifiedDevice): Result<UnifiedDevice> {
        val miBinding = device.bindingFor(Ecosystem.MI_HOME)
            ?: return Result.failure(IllegalStateException("Замок не привязан к Mi Home"))
        val did = miBinding.externalId
        val server = miBinding.extraParams["mi_server"].orEmpty().ifBlank { "ru" }
        var session = if (prefs.xiaomiUserId.isNotBlank() && prefs.xiaomiServiceToken.isNotBlank() && prefs.xiaomiSsecurity.isNotBlank()) {
            XiaomiAuthSession(prefs.xiaomiUserId, prefs.xiaomiServiceToken, prefs.xiaomiSsecurity, prefs.xiaomiPassToken)
        } else null

        if (session == null && prefs.xiaomiUserId.isNotBlank() && prefs.xiaomiPassToken.isNotBlank()) {
            xiaomi.loginWithPassToken(prefs.xiaomiUserId, prefs.xiaomiPassToken, prefs.xiaomiDeviceId)
                .onSuccess { s ->
                    prefs.xiaomiUserId = s.userId
                    prefs.xiaomiServiceToken = s.serviceToken
                    prefs.xiaomiSsecurity = s.ssecurity
                    session = s
                }
        }
        val activeSession = session
            ?: return Result.failure(IllegalStateException("Нет активной сессии Mi Home"))

        val info = xiaomi.fetchSingleDoorLockCloudInfo(activeSession, server, did).getOrElse { err ->
            val gwOnly = if (prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank()) {
                bleGateway.fetchLockStatus(prefs.bleGatewayUrl, prefs.bleGatewayToken).getOrNull()
                    ?.takeIf { it.configured }
                    ?.let { BleLockGatewayParser.mergeGatewayIntoLockDevice(device, it) }
            } else null
            return if (gwOnly != null) Result.success(gwOnly) else Result.failure(err)
        }
        val gwSnap = if (prefs.bleGatewayUrl.isNotBlank() && prefs.bleGatewayToken.isNotBlank()) {
            bleGateway.fetchLockStatus(prefs.bleGatewayUrl, prefs.bleGatewayToken).getOrNull()
        } else null
        val effectiveBatt = info.battery ?: device.battery
        if (effectiveBatt != null) {
            prefs.saveCachedLockTelemetry(device.uid, effectiveBatt, info.status)
        }
        val regionUpper = server.uppercase()
        val updatedStatus = buildString {
            append(info.status ?: device.statusText.substringBefore(" • ").ifBlank { "Bluetooth замок" })
            effectiveBatt?.let { append(" • 🔋$it%") }
            append(" [$regionUpper]")
        }
        val cloudMerged = device.copy(
            battery = effectiveBatt,
            statusText = updatedStatus,
            recentLockEntries = info.recentEntries.ifEmpty { device.recentLockEntries },
            lastUpdatedSec = info.recentEntries.firstOrNull()?.timestampSec ?: device.lastUpdatedSec
        )
        val updated = if (gwSnap != null && gwSnap.configured) {
            BleLockGatewayParser.mergeGatewayIntoLockDevice(cloudMerged, gwSnap).also {
                prefs.saveCachedLockTelemetry(it.uid, it.battery, it.statusText)
            }
        } else cloudMerged
        // Sync updated lock into cachedXiaomiDevices so 12s fast telemetry ticks keep fresh entries
        cachedXiaomiDevices = cachedXiaomiDevices?.map { cached ->
            if (cached.uid == updated.uid || cached.bindingFor(Ecosystem.MI_HOME)?.externalId == did) {
                cached.copy(
                    battery = updated.battery,
                    statusText = updated.statusText,
                    recentLockEntries = updated.recentLockEntries,
                    lastUpdatedSec = updated.lastUpdatedSec
                )
            } else cached
        }
        return Result.success(updated)
    }

    suspend fun provisionXiaomiLockToGateway(targetLock: UnifiedDevice? = null): Result<String> {
        val gwUrl = prefs.bleGatewayUrl
        val gwToken = prefs.bleGatewayToken
        if (gwUrl.isBlank() || gwToken.isBlank()) {
            return Result.failure(IllegalStateException("Сначала привяжите BLE-шлюз по PIN"))
        }
        var session = if (prefs.xiaomiUserId.isNotBlank() && prefs.xiaomiServiceToken.isNotBlank() && prefs.xiaomiSsecurity.isNotBlank()) {
            XiaomiAuthSession(prefs.xiaomiUserId, prefs.xiaomiServiceToken, prefs.xiaomiSsecurity, prefs.xiaomiPassToken)
        } else null
        if (session == null && prefs.xiaomiUserId.isNotBlank() && prefs.xiaomiPassToken.isNotBlank()) {
            xiaomi.loginWithPassToken(prefs.xiaomiUserId, prefs.xiaomiPassToken, prefs.xiaomiDeviceId)
                .onSuccess { s ->
                    prefs.xiaomiUserId = s.userId
                    prefs.xiaomiServiceToken = s.serviceToken
                    prefs.xiaomiSsecurity = s.ssecurity
                    session = s
                }
        }
        val activeSession = session
            ?: return Result.failure(IllegalStateException("Сначала войдите в аккаунт Xiaomi ID"))

        val lockDev = targetLock
            ?: cachedXiaomiDevices?.firstOrNull { it.category == DeviceCategory.DOOR_LOCK }
            ?: xiaomi.fetchDevicesMultiRegion(activeSession, prefs.getXiaomiRegions())
                .devices.firstOrNull { it.category == DeviceCategory.DOOR_LOCK }
            ?: return Result.failure(IllegalStateException("Умный замок Xiaomi не найден в аккаунте Mi Home"))

        val miBinding = lockDev.bindingFor(Ecosystem.MI_HOME)
            ?: return Result.failure(IllegalStateException("У замка отсутствует привязка Mi Home"))
        val did = miBinding.externalId
        val server = miBinding.extraParams["mi_server"].orEmpty().ifBlank { prefs.xiaomiServer.ifBlank { "ru" } }
        val mac = miBinding.extraParams["mac"].orEmpty()
        if (mac.replace(":", "").length != 12) {
            return Result.failure(IllegalStateException("Mi Cloud не сообщил MAC-адрес замка"))
        }

        val bundle = xiaomi.fetchDoorLockProvisionBundle(
            session = activeSession,
            server = server,
            did = did,
            pdId = miBinding.extraParams["pd_id"]?.toIntOrNull(),
            model = miBinding.model
        ).getOrElse {
            return Result.failure(it)
        }
        val sentNamesCount = bleGateway.provisionLockKeys(
            rawBaseUrl = gwUrl,
            token = gwToken,
            mac = mac,
            did = did,
            model = miBinding.model,
            name = lockDev.name,
            beaconKey = bundle.beaconKey,
            altBeaconKey = bundle.altBeaconKey,
            keyNames = bundle.keyNames,
            initialBattery = bundle.cloudInfo.battery ?: lockDev.battery,
            initialLockState = bundle.cloudInfo.status
        ).getOrElse { return Result.failure(it) }

        prefs.bleGatewayProvisionRev = 2
        return Result.success("Ключи замка переданы на шлюз (имён ключей: $sentNamesCount)")
    }

    suspend fun toggleSwitchChannel(
        device: UnifiedDevice,
        channel: SwitchChannel,
        turnOn: Boolean
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите ${device.primarySource.displayName} во вкладке «Связи»"))
        }
        val stateWord = if (turnOn) "Включено" else "Выключено"
        val cmdAction = if (turnOn) "turn_on" else "turn_off"

        if (preferSynology() || (synologyConfigured() && prefs.getTuyaSharingSession() == null && prefs.yandexToken.isBlank())) {
            val synRes = trySynologyCommand(
                action = cmdAction,
                target = channel.label,
                home = device.home.displayName,
                uid = device.uid,
                channelCode = channel.code
            )
            if (synRes != null && synRes.isSuccess) {
                return Result.success("${channel.label}: $stateWord")
            }
        }

        // 1) Direct Tuya Sharing (fastest & direct to the physical 4-gang relay)
        val tuyaId = channel.tuyaDeviceId.ifBlank { device.bindingFor(Ecosystem.TUYA)?.externalId.orEmpty() }
        if (tuyaId.isNotBlank()) {
            val sharingSession = prefs.getTuyaSharingSession()
            if (sharingSession != null) {
                val res = tuyaSharing.sendSwitchCommand(
                    session = sharingSession,
                    deviceId = tuyaId,
                    switchCode = channel.code,
                    turnOn = turnOn
                ) { refreshed -> prefs.saveTuyaSharingSession(refreshed) }
                if (res.isSuccess) return Result.success("${channel.label}: $stateWord")
            }
            if (prefs.tuyaAccessId.isNotBlank() && prefs.tuyaAccessSecret.isNotBlank()) {
                val res = tuya.sendSwitchCommand(
                    prefs.tuyaAccessId, prefs.tuyaAccessSecret, prefs.tuyaRegion,
                    tuyaId, channel.code, turnOn
                )
                if (res.isSuccess) return Result.success("${channel.label}: $stateWord")
            }
        }

        // 2) Yandex IoT per-channel endpoint fallback
        if (channel.yandexDeviceId.isNotBlank() && prefs.yandexToken.isNotBlank()) {
            val res = yandex.setOnOff(prefs.yandexToken, channel.yandexDeviceId, turnOn)
            if (res.isSuccess) return Result.success("${channel.label}: $stateWord")
        }

        if (!preferSynology() && synologyConfigured()) {
            val synRes = trySynologyCommand(
                action = cmdAction,
                target = channel.label,
                home = device.home.displayName,
                uid = device.uid,
                channelCode = channel.code
            )
            if (synRes != null && synRes.isSuccess) return Result.success("${channel.label}: $stateWord")
        }

        return Result.failure(IllegalStateException("Не удалось переключить «${channel.label}»"))
    }

    suspend fun toggleDevice(device: UnifiedDevice, turnOn: Boolean): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите ${device.primarySource.displayName} во вкладке «Подключения»"))
        }
        val isCloudMapped = device.bindingFor(Ecosystem.YANDEX) != null ||
            device.bindingFor(Ecosystem.TUYA) != null ||
            device.primarySource == Ecosystem.YANDEX ||
            device.primarySource == Ecosystem.TUYA
        val hasLocalCloudKeys = prefs.yandexToken.isNotBlank() || prefs.getTuyaSharingSession() != null || prefs.tuyaAccessId.isNotBlank()
        if (isCloudMapped && (preferSynology() || (synologyConfigured() && !hasLocalCloudKeys))) {
            val cmdAct = if (turnOn) "turn_on" else "turn_off"
            if (device.isMultiGang) {
                var ok = 0
                for (ch in device.channels) {
                    val sr = trySynologyCommand(cmdAct, ch.label, home = device.home.displayName, uid = device.uid, channelCode = ch.code)
                    if (sr != null && sr.isSuccess) ok++
                }
                if (ok > 0) return Result.success("${device.name}: ${if (turnOn) "Всё включено" else "Всё выключено"}")
            } else {
                val synRes = trySynologyCommand(cmdAct, device.name, home = device.home.displayName, uid = device.uid)
                if (synRes != null && synRes.isSuccess) return synRes
            }
        }

        device.bindingFor(Ecosystem.HOME_ASSISTANT)?.let { binding ->
            if (prefs.homeAssistantUrl.isNotBlank() && prefs.homeAssistantToken.isNotBlank()) {
                val res = homeAssistant.toggleEntity(prefs.homeAssistantUrl, prefs.homeAssistantToken, binding.externalId, turnOn)
                return res.fold(
                    onSuccess = { Result.success("${device.name}: ${if (turnOn) "Вкл" else "Выкл"}") },
                    onFailure = { Result.failure(it) }
                )
            }
        }

        // Multi-gang physical switch: toggle ALL channels atomically in a single Tuya batch POST (or Yandex master/per-channel)
        if (device.isMultiGang) {
            val stateWord = if (turnOn) "Всё включено" else "Всё выключено"
            val tuyaId = device.bindingFor(Ecosystem.TUYA)?.externalId
                ?: device.channels.firstOrNull { it.tuyaDeviceId.isNotBlank() }?.tuyaDeviceId
            val sharingSession = prefs.getTuyaSharingSession()
            if (!tuyaId.isNullOrBlank() && sharingSession != null) {
                val batch = device.channels.map { it.code to turnOn }
                val res = tuyaSharing.sendMultiSwitchCommand(
                    session = sharingSession,
                    deviceId = tuyaId,
                    commands = batch
                ) { refreshed -> prefs.saveTuyaSharingSession(refreshed) }
                if (res.isSuccess) return Result.success("${device.name}: $stateWord")
            }
            device.bindingFor(Ecosystem.YANDEX)?.let { binding ->
                if (prefs.yandexToken.isNotBlank()) {
                    val res = yandex.setOnOff(prefs.yandexToken, binding.externalId, turnOn)
                    if (res.isSuccess) return Result.success("${device.name}: $stateWord")
                }
            }
            if (prefs.yandexToken.isNotBlank()) {
                var ok = 0
                for (ch in device.channels) {
                    if (ch.yandexDeviceId.isNotBlank() && yandex.setOnOff(prefs.yandexToken, ch.yandexDeviceId, turnOn).isSuccess) {
                        ok++
                    }
                }
                if (ok > 0) return Result.success("${device.name}: $stateWord")
            }
            return Result.failure(IllegalStateException("Нет активного подключения для «${device.name}»"))
        }

        // Try direct Tuya Sharing (QR) or Tuya OpenAPI first only if bound, has a real switch_code (or no Yandex fallback), and configured
        device.bindingFor(Ecosystem.TUYA)?.let { binding ->
            val explicitSwitchCode = binding.extraParams["switch_code"]
            val hasYandexFallback = device.bindingFor(Ecosystem.YANDEX) != null && prefs.yandexToken.isNotBlank()
            if (!explicitSwitchCode.isNullOrBlank() || !hasYandexFallback) {
                val sharingSession = prefs.getTuyaSharingSession()
                if (sharingSession != null) {
                    val res = tuyaSharing.sendSwitchCommand(
                        session = sharingSession,
                        deviceId = binding.externalId,
                        switchCode = explicitSwitchCode ?: "switch_1",
                        turnOn = turnOn
                    ) { refreshed -> prefs.saveTuyaSharingSession(refreshed) }
                    if (res.isSuccess) return Result.success("Tuya: ${if (turnOn) "Включено" else "Выключено"}")
                }
                if (prefs.tuyaAccessId.isNotBlank() && prefs.tuyaAccessSecret.isNotBlank()) {
                    val res = tuya.sendSwitchCommand(
                        prefs.tuyaAccessId, prefs.tuyaAccessSecret, prefs.tuyaRegion,
                        binding.externalId, explicitSwitchCode ?: "switch_1", turnOn
                    )
                    if (res.isSuccess) return Result.success("Tuya: ${if (turnOn) "Включено" else "Выключено"}")
                }
            }
        }

        // Try Yandex IoT if bound & configured (covers Yandex + linked Tuya/Midea/Xiaomi!)
        device.bindingFor(Ecosystem.YANDEX)?.let { binding ->
            if (prefs.yandexToken.isNotBlank()) {
                val res = yandex.setOnOff(prefs.yandexToken, binding.externalId, turnOn)
                if (res.isSuccess) return Result.success("Яндекс: ${if (turnOn) "Включено" else "Выключено"}")
            }
        }

        // Try Xiaomi Cloud if bound & configured — routing to the EXACT region server of that device (CN / RU / DE)!
        device.bindingFor(Ecosystem.MI_HOME)?.let { binding ->
            if (prefs.xiaomiServiceToken.isNotBlank() && prefs.xiaomiSsecurity.isNotBlank()) {
                val session = XiaomiAuthSession(prefs.xiaomiUserId, prefs.xiaomiServiceToken, prefs.xiaomiSsecurity)
                val targetServer = binding.extraParams["mi_server"].orEmpty().ifBlank { prefs.xiaomiServer }
                val res = xiaomi.setPower(session, targetServer, binding.externalId, binding.model, turnOn)
                if (res.isSuccess) return Result.success("Mi Home [${targetServer.uppercase()}]: ${if (turnOn) "Включено" else "Выключено"}")
            }
        }

        return if (isCloudMapped && !preferSynology() && synologyConfigured()) {
            trySynologyCommand(if (turnOn) "turn_on" else "turn_off", device.name, home = device.home.displayName, uid = device.uid)
                ?: Result.failure(IllegalStateException("Нет активного подключения для управления «${device.name}»"))
        } else {
            Result.failure(IllegalStateException("Нет активного подключения для управления «${device.name}»"))
        }
    }

    suspend fun setTargetTemperature(device: UnifiedDevice, temp: Double): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите аккаунт во вкладке «Подключения»"))
        }
        if (preferSynology() || (synologyConfigured() && prefs.yandexToken.isBlank())) {
            val synRes = trySynologyCommand(
                action = "set_temperature",
                target = device.name,
                value = temp.toInt().toString(),
                home = device.home.displayName,
                uid = device.uid
            )
            if (synRes != null && synRes.isSuccess) return synRes
        }
        device.bindingFor(Ecosystem.YANDEX)?.let { binding ->
            if (prefs.yandexToken.isNotBlank()) {
                val res = yandex.setTargetTemperature(prefs.yandexToken, binding.externalId, temp)
                if (res.isSuccess) return Result.success("Установлено ${temp.toInt()}°C")
            }
        }
        device.bindingFor(Ecosystem.HOME_ASSISTANT)?.let { binding ->
            if (prefs.homeAssistantUrl.isNotBlank() && prefs.homeAssistantToken.isNotBlank()) {
                val res = homeAssistant.setClimateTemperature(prefs.homeAssistantUrl, prefs.homeAssistantToken, binding.externalId, temp)
                if (res.isSuccess) return Result.success("Установлено ${temp.toInt()}°C")
            }
        }
        return Result.failure(IllegalStateException("Управление температурой недоступно без подключения Яндекс/Midea"))
    }

    suspend fun setDeviceMode(
        device: UnifiedDevice,
        instance: String,
        value: String,
        label: String,
        webCookies: String? = null
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Устройство не привязано к Яндексу"))
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val official = yandex.setMode(prefs.yandexToken, binding.externalId, instance, value)
        if (official.isSuccess) return Result.success("${device.name}: $label")
        if (!webCookies.isNullOrBlank()) {
            val quasar = yandex.sendQuasarDeviceAction(
                deviceId = binding.externalId,
                type = "devices.capabilities.mode",
                instance = instance,
                value = kotlinx.serialization.json.JsonPrimitive(value),
                relative = false,
                cookieHeader = webCookies
            )
            if (quasar.isSuccess) return Result.success("${device.name}: $label")
        }
        return Result.failure(official.exceptionOrNull() ?: IllegalStateException("Не удалось сменить режим"))
    }

    suspend fun setDeviceRange(
        device: UnifiedDevice,
        instance: String,
        value: Double,
        relative: Boolean,
        label: String,
        webCookies: String? = null
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        if (instance == "brightness" && !relative && (preferSynology() || (synologyConfigured() && prefs.yandexToken.isBlank()))) {
            val synRes = trySynologyCommand(
                action = "set_brightness",
                target = device.name,
                value = value.toInt().toString(),
                home = device.home.displayName,
                uid = device.uid
            )
            if (synRes != null && synRes.isSuccess) return Result.success(label)
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Устройство не привязано к Яндексу"))
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val official = yandex.setRange(prefs.yandexToken, binding.externalId, instance, value, relative)
        if (official.isSuccess) return Result.success(label)
        if (!webCookies.isNullOrBlank()) {
            val numJson = if (value % 1.0 == 0.0) {
                kotlinx.serialization.json.JsonPrimitive(value.toInt())
            } else {
                kotlinx.serialization.json.JsonPrimitive(value)
            }
            val quasar = yandex.sendQuasarDeviceAction(
                deviceId = binding.externalId,
                type = "devices.capabilities.range",
                instance = instance,
                value = numJson,
                relative = relative,
                cookieHeader = webCookies
            )
            if (quasar.isSuccess) return Result.success(label)
        }
        return Result.failure(official.exceptionOrNull() ?: IllegalStateException("Не удалось отправить команду"))
    }

    suspend fun setDeviceToggle(
        device: UnifiedDevice,
        instance: String,
        value: Boolean,
        label: String,
        webCookies: String? = null
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Устройство не привязано к Яндексу"))
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val official = yandex.setToggle(prefs.yandexToken, binding.externalId, instance, value)
        if (official.isSuccess) return Result.success(label)
        if (!webCookies.isNullOrBlank()) {
            val quasar = yandex.sendQuasarDeviceAction(
                deviceId = binding.externalId,
                type = "devices.capabilities.toggle",
                instance = instance,
                value = kotlinx.serialization.json.JsonPrimitive(value),
                relative = false,
                cookieHeader = webCookies
            )
            if (quasar.isSuccess) return Result.success(label)
        }
        return Result.failure(official.exceptionOrNull() ?: IllegalStateException("Не удалось переключить"))
    }

    suspend fun pressDeviceCustomButton(
        device: UnifiedDevice,
        button: DeviceCustomButton,
        webCookies: String? = null
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Устройство не привязано к Яндексу"))
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        return yandex.pressCustomButton(prefs.yandexToken, binding.externalId, button.instance, webCookies)
            .map { "${device.name}: ${button.name}" }
    }

    fun isLegacyDefaultX5Box(dev: UnifiedDevice): Boolean =
        dev.name.equals("ТВ приставка", ignoreCase = true) ||
            dev.name.contains("x5", ignoreCase = true)

    fun isUgoosSetTopBox(dev: UnifiedDevice): Boolean {
        if (prefs.getUgoosBoxConfigs().containsKey(dev.uid)) return true
        val n = dev.name.lowercase()
        val m = dev.bindingFor(Ecosystem.YANDEX)?.model.orEmpty().lowercase()
        val gm = dev.bindingFor(Ecosystem.GOOGLE_HOME)?.model.orEmpty().lowercase()
        val combined = "$n $m $gm"
        val explicitBoxName = combined.contains("ugoos") ||
            combined.contains("пристав") ||
            combined.contains("x4") ||
            combined.contains("x5") ||
            combined.contains("am6") ||
            combined.contains("tox") ||
            combined.contains("android tv") ||
            combined.contains("tv box") ||
            combined.contains("tvbox") ||
            combined.contains("mi box") ||
            combined.contains("ми бокс") ||
            combined.contains("mitv") ||
            combined.contains("mi tv") ||
            combined.contains("stick") ||
            combined.contains("shield") ||
            combined.contains("chromecast") ||
            combined.contains("tv_box")
        if (explicitBoxName) return true
        return dev.category == DeviceCategory.TV && combined.contains("box")
    }

    fun getUgoosConfigFor(dev: UnifiedDevice): SecurePrefs.UgoosBoxConfig? {
        prefs.getUgoosBoxConfig(dev.uid, allowLegacyFallback = isLegacyDefaultX5Box(dev))?.let { return it }
        val castIp = dev.bindingFor(Ecosystem.GOOGLE_HOME)?.extraParams?.get("ip").orEmpty().trim()
        if (castIp.isNotBlank()) {
            return SecurePrefs.UgoosBoxConfig(ip = castIp, port = prefs.ugoosPort, boxModel = dev.name)
        }
        return null
    }

    suspend fun refreshUgoosRemoteBattery(device: UnifiedDevice): Result<UgoosRemoteBatteryInfo> {
        val cfg = getUgoosConfigFor(device)
        val ip = cfg?.ip.orEmpty().trim()
        val port = cfg?.port ?: prefs.ugoosPort
        if (ip.isBlank()) {
            return Result.failure(IllegalStateException("Укажите IP-адрес приставки «${device.name}»"))
        }
        val res = ugoos.fetchRemoteBattery(ip, port, prefs.getOrCreateUgoosAdbKeyPair())
        res.onSuccess { info ->
            prefs.saveCachedUgoosRemoteBatteryFor(
                uid = device.uid,
                battery = info.batteryPercent,
                remoteName = info.remoteName,
                boxModel = info.boxModel,
                updatedSec = info.timestampSec
            )
            if (isLegacyDefaultX5Box(device) && prefs.getUgoosBoxConfigs().size <= 1) {
                prefs.saveCachedUgoosRemoteBattery(info.batteryPercent, info.remoteName, info.timestampSec)
            }
        }
        return res
    }

    suspend fun discoverUgoosBoxes(): List<DiscoveredUgoosBox> =
        ugoos.discoverBoxesOnLan(prefs.getOrCreateUgoosAdbKeyPair(), prefs.ugoosPort)

    suspend fun sendUgoosKeyEvent(device: UnifiedDevice, keyCode: Int, label: String): Result<String> {
        val cfg = getUgoosConfigFor(device)
        val ip = cfg?.ip.orEmpty().trim()
        val port = cfg?.port ?: prefs.ugoosPort
        if (ip.isBlank()) {
            return Result.failure(IllegalStateException("Укажите IP-адрес приставки «${device.name}»"))
        }
        val title = cfg?.boxModel?.takeIf { it.isNotBlank() } ?: device.name
        return ugoos.sendKeyEvent(ip, port, prefs.getOrCreateUgoosAdbKeyPair(), keyCode)
            .map { "$title: $label" }
    }

    suspend fun scheduleBoxSleepTimer(device: UnifiedDevice, minutes: Int): Result<Unit> {
        val cfg = if (isUgoosSetTopBox(device)) getUgoosConfigFor(device) else null
        val ip = cfg?.ip.orEmpty().trim()
        if (ip.isBlank()) return Result.failure(IllegalStateException("No box IP"))
        return ugoos.scheduleBoxSleepTimer(ip, cfg!!.port, prefs.getOrCreateUgoosAdbKeyPair(), minutes)
    }

    suspend fun cancelBoxSleepTimer(device: UnifiedDevice): Result<Unit> {
        val cfg = if (isUgoosSetTopBox(device)) getUgoosConfigFor(device) else null
        val ip = cfg?.ip.orEmpty().trim()
        if (ip.isBlank()) return Result.failure(IllegalStateException("No box IP"))
        return ugoos.cancelBoxSleepTimer(ip, cfg!!.port, prefs.getOrCreateUgoosAdbKeyPair())
    }

    suspend fun setDevicePowerExplicit(
        device: UnifiedDevice,
        turnOn: Boolean,
        webCookies: String? = null
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val label = if (turnOn) "Питание: Вкл" else "Питание: Выкл"

        // If this TV box has a configured LAN ADB IP, use direct Wi-Fi SLEEP / WAKEUP and return immediately
        // on success. Sending Yandex IR on_off afterwards acts as a power TOGGLE on IR remotes and
        // wakes the box/TV right back up!
        val boxCfg = if (isUgoosSetTopBox(device)) getUgoosConfigFor(device) else null
        if (boxCfg != null && boxCfg.ip.isNotBlank()) {
            val lanRes = if (turnOn) {
                ugoos.wakeUp(boxCfg.ip, boxCfg.port, prefs.getOrCreateUgoosAdbKeyPair())
            } else {
                ugoos.putToSleep(boxCfg.ip, boxCfg.port, prefs.getOrCreateUgoosAdbKeyPair())
            }
            if (lanRes.isSuccess) {
                return Result.success("${device.name}: $label (Wi-Fi)")
            }
        }

        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return toggleDevice(device, turnOn)
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val official = yandex.setOnOff(prefs.yandexToken, binding.externalId, turnOn)
        if (official.isSuccess) {
            return Result.success("${device.name}: $label")
        }
        if (!webCookies.isNullOrBlank()) {
            val quasar = yandex.sendQuasarDeviceAction(
                deviceId = binding.externalId,
                type = "devices.capabilities.on_off",
                instance = "on",
                value = kotlinx.serialization.json.JsonPrimitive(turnOn),
                relative = false,
                cookieHeader = webCookies
            )
            if (quasar.isSuccess) {
                return Result.success("${device.name}: $label")
            }
        }
        return Result.failure(official.exceptionOrNull() ?: IllegalStateException("Не удалось переключить питание"))
    }

    suspend fun enrichYandexDeviceFromQuasar(
        device: UnifiedDevice,
        webCookies: String?
    ): Result<UnifiedDevice> {
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Не привязано к Яндексу"))
        val parsed = yandex.fetchQuasarDeviceCapabilities(binding.externalId, webCookies, prefs.yandexToken).getOrElse {
            return Result.failure(it)
        }
        return Result.success(
            device.copy(
                canToggle = device.canToggle || parsed.canToggle,
                isOn = parsed.isOn ?: device.isOn,
                onOffRetrievable = parsed.onOffRetrievable,
                onOffSplit = parsed.onOffSplit || device.onOffSplit,
                canPause = device.canPause || parsed.canPause,
                canSetTemp = device.canSetTemp || parsed.canSetTemp,
                targetTemperature = parsed.targetTemp ?: device.targetTemperature,
                minTemp = if (parsed.canSetTemp) parsed.minTemp else device.minTemp,
                maxTemp = if (parsed.canSetTemp) parsed.maxTemp else device.maxTemp,
                modeCapabilities = parsed.modes.ifEmpty { device.modeCapabilities },
                rangeCapabilities = parsed.ranges.ifEmpty { device.rangeCapabilities },
                toggleCapabilities = parsed.toggles.ifEmpty { device.toggleCapabilities },
                customButtons = parsed.customButtons.ifEmpty { device.customButtons }
            )
        )
    }

    suspend fun stopSpeaker(
        device: UnifiedDevice,
        webCookies: String?,
        existingScenarios: List<SmartScenario>
    ): Result<String> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Колонка не привязана к Яндексу"))
        if (prefs.yandexToken.isBlank()) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        // 1) Try instant local Glagol STOP (~50ms on LAN) first!
        val localStop = glagol.sendLocalStop(prefs.yandexToken, webCookies, device)
        if (localStop.isSuccess) {
            return Result.success("Воспроизведение на «${device.name}» остановлено")
        }
        // 2) Fallback to Cloud Yandex IoT / Quasar text_action
        return yandex.stopSpeakerPlayback(
            rawToken = prefs.yandexToken,
            deviceId = binding.externalId,
            speakerName = device.name,
            webCookies = webCookies,
            existingScenarios = existingScenarios
        )
    }

    suspend fun sendSpeakerSleepTimerNative(
        device: UnifiedDevice,
        minutes: Int,
        webCookies: String?
    ): Result<Unit> {
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Колонка не привязана к Яндексу"))
        val phrase = if (minutes > 0) {
            "выключи музыку через $minutes минут"
        } else {
            "отмени таймер сна"
        }
        val localRes = glagol.sendLocalTextCommand(prefs.yandexToken, webCookies, device, phrase)
        if (localRes.isSuccess) {
            return Result.success(Unit)
        }
        return yandex.sendSpeakerSleepTimerCommand(
            deviceId = binding.externalId,
            minutes = minutes,
            webCookies = webCookies
        )
    }

    suspend fun probeSpeakerLive(
        device: UnifiedDevice,
        webCookies: String?
    ): SpeakerLiveState? {
        if (prefs.yandexToken.isBlank() && webCookies.isNullOrBlank()) return null
        return glagol.probeSingleSpeaker(prefs.yandexToken, webCookies, device)
    }

    suspend fun controlSpeakerPlayback(
        device: UnifiedDevice,
        action: String,
        webCookies: String?
    ): Result<Pair<String, SpeakerLiveState?>> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Колонка не привязана к Яндексу"))
        val (cloudPhrase, toastMsg) = when (action) {
            "play" -> "продолжи" to "▶ Воспроизведение на «${device.name}»"
            "pause" -> "пауза" to "⏸ Пауза на «${device.name}»"
            "next" -> "следующий трек" to "⏭ Следующий трек"
            "prev" -> "предыдущий трек" to "⏮ Предыдущий трек"
            else -> return Result.failure(IllegalStateException("Неизвестная команда: $action"))
        }
        val localRes = when (action) {
            "play" -> glagol.sendLocalPlay(prefs.yandexToken, webCookies, device)
            "pause" -> glagol.sendLocalCommand(
                prefs.yandexToken, webCookies, device, YandexGlagolParser.buildCommandPayload("stop")
            )
            "next" -> glagol.sendLocalNext(prefs.yandexToken, webCookies, device)
            "prev" -> glagol.sendLocalPrev(prefs.yandexToken, webCookies, device)
            else -> Result.failure(IllegalStateException("unknown"))
        }
        if (localRes.isSuccess) {
            return Result.success(toastMsg to localRes.getOrNull())
        }
        val cloudRes = yandex.sendSpeakerTextCommand(binding.externalId, cloudPhrase, webCookies)
        return if (cloudRes.isSuccess) {
            Result.success(toastMsg to null)
        } else {
            Result.failure(
                localRes.exceptionOrNull()
                    ?: cloudRes.exceptionOrNull()
                    ?: IllegalStateException("Колонка недоступна")
            )
        }
    }

    suspend fun setSpeakerVolume(
        device: UnifiedDevice,
        level0to10: Int,
        webCookies: String?
    ): Result<Pair<String, SpeakerLiveState?>> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Колонка не привязана к Яндексу"))
        val clamped = level0to10.coerceIn(0, 10)
        val vol01 = clamped / 10.0
        val toastMsg = "🔊 Громкость «${device.name}»: $clamped / 10"
        val localRes = glagol.sendLocalSetVolume(prefs.yandexToken, webCookies, device, vol01)
        if (localRes.isSuccess) {
            return Result.success(toastMsg to localRes.getOrNull())
        }
        val cloudRes = yandex.sendSpeakerTextCommand(binding.externalId, "громкость $clamped", webCookies)
        return if (cloudRes.isSuccess) {
            Result.success(toastMsg to null)
        } else {
            Result.failure(
                localRes.exceptionOrNull()
                    ?: cloudRes.exceptionOrNull()
                    ?: IllegalStateException("Не удалось изменить громкость")
            )
        }
    }

    suspend fun sendSpeakerPhrase(
        device: UnifiedDevice,
        phrase: String,
        toastMsg: String,
        webCookies: String?
    ): Result<Pair<String, SpeakerLiveState?>> {
        if (device.isDemoPlaceholder) {
            return Result.failure(IllegalStateException("Подключите Дом с Алисой во вкладке «Связи»"))
        }
        val binding = device.bindingFor(Ecosystem.YANDEX)
            ?: return Result.failure(IllegalStateException("Колонка не привязана к Яндексу"))
        val localRes = glagol.sendLocalTextCommand(prefs.yandexToken, webCookies, device, phrase)
        if (localRes.isSuccess) {
            return Result.success(toastMsg to localRes.getOrNull())
        }
        val cloudRes = yandex.sendSpeakerTextCommand(binding.externalId, phrase, webCookies)
        return if (cloudRes.isSuccess) {
            Result.success(toastMsg to null)
        } else {
            Result.failure(
                localRes.exceptionOrNull()
                    ?: cloudRes.exceptionOrNull()
                    ?: IllegalStateException("Не удалось отправить команду на колонку")
            )
        }
    }

    suspend fun runScenario(scenario: SmartScenario, currentDevices: List<UnifiedDevice>): Result<String> {
        if (scenario.source == Ecosystem.YANDEX && !scenario.isCustomMultiEco) {
            if (preferSynology() || (synologyConfigured() && prefs.yandexToken.isBlank())) {
                val synRes = trySynologyCommand("run_scenario", scenario.name, uid = scenario.id)
                if (synRes != null && synRes.isSuccess) return synRes
            }
            if (prefs.yandexToken.isBlank()) {
                return Result.failure(IllegalStateException("Подключите Дом с Алисой"))
            }
            return yandex.runScenario(prefs.yandexToken, scenario.id)
                .map { "Сценарий «${scenario.name}» запущен" }
        }

        // Multi-ecosystem custom scenario
        var okCount = 0
        var failCount = 0
        for (act in scenario.actions) {
            val target = currentDevices.firstOrNull {
                it.uid == act.targetDeviceUid ||
                    it.name.equals(act.deviceName, ignoreCase = true) ||
                    it.name.contains(act.deviceName, ignoreCase = true)
            }
            if (target != null) {
                val r = toggleDevice(target, act.turnOn)
                if (r.isSuccess) okCount++ else failCount++
            } else {
                failCount++
            }
        }
        return if (okCount > 0) {
            Result.success("Выполнено: $okCount команд" + if (failCount > 0) " (пропущено: $failCount)" else "")
        } else {
            Result.failure(IllegalStateException("Подключите аккаунты во вкладке «Подключения», чтобы запускать сценарии"))
        }
    }
}
