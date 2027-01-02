package com.antigravity.unihome

import com.antigravity.unihome.connectors.AdbCryptoHelper
import com.antigravity.unihome.connectors.MideaSmartHomeCrypto
import com.antigravity.unihome.connectors.SauresParser
import com.antigravity.unihome.connectors.TuyaCloudConnector
import com.antigravity.unihome.connectors.TuyaSharingCrypto
import com.antigravity.unihome.connectors.UgoosRemoteBatteryParser
import com.antigravity.unihome.connectors.XiaomiCloudConnector
import com.antigravity.unihome.connectors.XiaomiLockHistoryParser
import com.antigravity.unihome.connectors.XiaomiMiBeaconParser
import com.antigravity.unihome.connectors.XiaomiVacuumParser
import com.antigravity.unihome.connectors.YandexCapabilityParser
import com.antigravity.unihome.connectors.YandexGlagolParser
import com.antigravity.unihome.data.DeviceMerger
import com.antigravity.unihome.data.FamilyProfileManager
import com.antigravity.unihome.data.FamilyProfilePayload
import com.antigravity.unihome.data.PowerHistoryLogic
import com.antigravity.unihome.data.PowerPoint
import com.antigravity.unihome.data.SpeakerSleepTimerLogic
import com.antigravity.unihome.data.SpeakerSleepTimerRecord
import com.antigravity.unihome.data.TemperatureHistoryLogic
import com.antigravity.unihome.data.TemperaturePoint
import com.antigravity.unihome.model.*
import com.antigravity.unihome.update.AppUpdater
import org.junit.Assert.*
import org.junit.Test

class UniHomeCoreTest {

    @Test
    fun homeLocationMapping_preservesAnyUserHomeNameDynamically() {
        assertEquals(HomeLocation("Квартира"), HomeLocation.fromRawHomeName("Квартира", Ecosystem.YANDEX))
        assertEquals(HomeLocation("Офис"), HomeLocation.fromRawHomeName("Офис", Ecosystem.MI_HOME))
        assertEquals(HomeLocation("Загородный дом"), HomeLocation.fromRawHomeName("  Загородный   дом ", Ecosystem.TUYA))
        assertEquals(HomeLocation.DEFAULT, HomeLocation.fromRawHomeName("", Ecosystem.MIDEA))
        assertEquals(HomeLocation.DEFAULT, HomeLocation.fromRawHomeName("Все", Ecosystem.YANDEX))
    }

    @Test
    fun deduplication_mergesTuyaAndYandexSocketIntoSingleCard() {
        val tuyaPlug = UnifiedDevice(
            uid = "tuya_123",
            name = "Обогреватель дача",
            home = HomeLocation("Дача"),
            room = "Главная спальня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "123", "Обогреватель дача")),
            isOnline = true,
            isOn = true,
            canToggle = true
        )
        val yandexPlug = UnifiedDevice(
            uid = "yandex_456",
            name = "Обогреватель дача",
            home = HomeLocation("Дача"),
            room = "Главная спальня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.YANDEX, "456", "Обогреватель дача")),
            isOnline = true,
            isOn = true,
            canToggle = true
        )

        val merged = DeviceMerger.deduplicate(listOf(yandexPlug, tuyaPlug))
        assertEquals(1, merged.size)
        val card = merged.first()
        assertTrue(card.isMerged)
        assertEquals(Ecosystem.TUYA, card.primarySource)
        assertEquals(2, card.linkedSources.size)
        assertNotNull(card.bindingFor(Ecosystem.TUYA))
        assertNotNull(card.bindingFor(Ecosystem.YANDEX))
    }

    @Test
    fun deduplication_mergesMideaAndYandexWaterHeater() {
        val mideaBoiler = UnifiedDevice(
            uid = "midea_wh1",
            name = "Водонагреватель",
            home = HomeLocation("Дача"),
            room = "Кухня",
            category = DeviceCategory.WATER_HEATER,
            primarySource = Ecosystem.MIDEA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.MIDEA, "wh1", "Водонагреватель")),
            isOnline = false,
            canToggle = true,
            canSetTemp = true
        )
        val yandexBoiler = UnifiedDevice(
            uid = "yandex_wh2",
            name = "Водонагреватель",
            home = HomeLocation("Дача"),
            room = "Кухня",
            category = DeviceCategory.WATER_HEATER,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.YANDEX, "wh2", "Водонагреватель")),
            isOnline = true,
            targetTemperature = 55.0,
            canToggle = true,
            canSetTemp = true
        )

        val merged = DeviceMerger.deduplicate(listOf(mideaBoiler, yandexBoiler))
        assertEquals(1, merged.size)
        assertTrue(merged.first().isOnline)
        assertEquals(55.0, merged.first().targetTemperature ?: 0.0, 0.01)
        assertTrue(merged.first().isMerged)
    }

    @Test
    fun deduplication_mergesXiaomiAndYandexHubByHardwareId() {
        val miHub = UnifiedDevice(
            uid = "xiaomi_133035083",
            name = "Шлюз",
            home = HomeLocation("Квартира"),
            room = "Коридор",
            category = DeviceCategory.HUB,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.MI_HOME, "133035083", "Шлюз")),
            isOnline = true
        )
        val yaHub = UnifiedDevice(
            uid = "yandex_h2",
            name = "Mi Control Hub",
            home = HomeLocation("Квартира"),
            room = "Коридор",
            category = DeviceCategory.HUB,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.YANDEX,
                    "h2",
                    "Mi Control Hub",
                    extraParams = mapOf("yandex_ext_id" to "133035083")
                )
            ),
            isOnline = false
        )
        val merged = DeviceMerger.deduplicate(listOf(miHub, yaHub))
        assertEquals(1, merged.size)
        assertEquals(2, merged.first().linkedSources.size)
    }

    @Test
    fun dragAndDropPlacement_movesDeviceAcrossHomesAndRoomsAndSurvivesCloudUidChange() {
        val seedBreaker = UnifiedDevice(
            uid = "dacha_breaker",
            name = "Breaker",
            home = HomeLocation("Дача"),
            room = "Коридор",
            category = DeviceCategory.BREAKER,
            primarySource = Ecosystem.TUYA
        )
        // User drags Breaker to OUR_HOME -> Щиток
        val override = DevicePlacementOverride(HomeLocation("Мой дом"), "Щиток", sortOrder = 5)
        val overrides = mapOf(
            seedBreaker.uid to override,
            DeviceMerger.placementKeyForName(seedBreaker.name) to override
        )

        // Later, real Tuya Cloud sync arrives with a brand new cloud UID ("tuya_bf9812...")
        val liveBreaker = seedBreaker.copy(uid = "tuya_bf98123456")
        val applied = DeviceMerger.applyPlacementsAndFavorites(
            devices = listOf(liveBreaker),
            placements = overrides,
            favorites = setOf(DeviceMerger.placementKeyForName("Breaker"))
        )

        assertEquals(1, applied.size)
        assertEquals(HomeLocation("Мой дом"), applied.first().home)
        assertEquals("Щиток", applied.first().room)
        assertEquals(5, applied.first().sortOrder)
        assertTrue(applied.first().isFavorite)
    }

    @Test
    fun yandexTokenExtractor_handlesRawBearerAndFullOAuthRedirectUrl() {
        val raw = "y0_AgAAAAB1234567890"
        assertEquals(raw, DeviceMerger.extractYandexToken(raw))
        assertEquals(raw, DeviceMerger.extractYandexToken("Bearer $raw"))
        assertEquals(
            raw,
            DeviceMerger.extractYandexToken(
                "https://oauth.yandex.ru/verification_code#access_token=$raw&token_type=bearer&expires_in=31536000"
            )
        )
    }

    @Test
    fun xiaomiNonceAndRc4Drop1024_followOfficialMiCloudSpec() {
        val epochMs = 1_700_000_040_000L // exact minute multiple
        val nonce = XiaomiCloudConnector.buildXiaomiNonceBytes(epochMs)
        assertEquals(12, nonce.size)
        val expectedMinutes = (epochMs / 60_000L).toInt()
        val decodedMinutes = ((nonce[8].toInt() and 0xFF) shl 24) or
            ((nonce[9].toInt() and 0xFF) shl 16) or
            ((nonce[10].toInt() and 0xFF) shl 8) or
            (nonce[11].toInt() and 0xFF)
        assertEquals(expectedMinutes, decodedMinutes)

        val key = "test_signed_nonce_key_32bytes!!!".toByteArray()
        val plaintext = """{"did":"123456","model":"lumi.lock.e30"}""".toByteArray()
        val encrypted = XiaomiCloudConnector.rc4Drop1024(key, plaintext)
        assertFalse(plaintext.contentEquals(encrypted))
        val decrypted = XiaomiCloudConnector.rc4Drop1024(key, encrypted)
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun xiaomiMultiRegion_keepsBothGlobalRuAndChinaCnDevicesSimultaneously() {
        val ruCamera = UnifiedDevice(
            uid = "xiaomi_1001",
            name = "Xiaomi Smart Camera C300",
            home = HomeLocation("Мой дом"),
            room = "Коридор",
            category = DeviceCategory.CAMERA,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(
                DeviceSourceBinding(Ecosystem.MI_HOME, "1001", "Xiaomi Smart Camera C300", extraParams = mapOf("mi_server" to "ru"))
            ),
            isOnline = true
        )
        val cnLock = UnifiedDevice(
            uid = "xiaomi_2002",
            name = "Xiaomi Smart Door Lock E30",
            home = HomeLocation("Мой дом"),
            room = "Коридор",
            category = DeviceCategory.DOOR_LOCK,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(
                DeviceSourceBinding(Ecosystem.MI_HOME, "2002", "Xiaomi Smart Door Lock E30", extraParams = mapOf("mi_server" to "cn"))
            ),
            isOnline = true
        )
        val merged = DeviceMerger.deduplicate(listOf(ruCamera, cnLock))
        assertEquals(2, merged.size)
        assertEquals("ru", merged.first { it.uid == "xiaomi_1001" }.bindingFor(Ecosystem.MI_HOME)?.extraParams?.get("mi_server"))
        assertEquals("cn", merged.first { it.uid == "xiaomi_2002" }.bindingFor(Ecosystem.MI_HOME)?.extraParams?.get("mi_server"))
    }

    @Test
    fun mideaSmartHomeCrypto_matchesMSmartV5SpecAndRegionalProxyUrls() {
        // Basic auth header must be Base64(APP_KEY:meicloud)
        assertTrue(MideaSmartHomeCrypto.basicAuthHeader.startsWith("Basic "))
        val decoded = String(java.util.Base64.getDecoder().decode(MideaSmartHomeCrypto.basicAuthHeader.removePrefix("Basic ")))
        assertEquals("${MideaSmartHomeCrypto.APP_KEY}:${MideaSmartHomeCrypto.IOT_KEY}", decoded)

        // Sign uses IOT_KEY ("meicloud") + payload + random with HMAC_KEY
        val sig = MideaSmartHomeCrypto.signPayload("""{"a":1}""", "1700000000")
        assertEquals(64, sig.length)
        assertEquals(
            MideaSmartHomeCrypto.hmacSha256Hex("meicloud{\"a\":1}1700000000", "PROD_VnoClJI9aikS8dyy"),
            sig
        )

        // iampwd must be SHA256(loginId + MD5(MD5(password)) + APP_KEY), NOT raw double-MD5
        val iam = MideaSmartHomeCrypto.encryptIamPassword("login123", "secretPass")
        val rawDoubleMd5 = MideaSmartHomeCrypto.md5Hex(MideaSmartHomeCrypto.md5Hex("secretPass"))
        assertEquals(64, iam.length)
        assertNotEquals(rawDoubleMd5, iam)
        assertEquals(
            MideaSmartHomeCrypto.sha256Hex("login123$rawDoubleMd5${MideaSmartHomeCrypto.APP_KEY}"),
            iam
        )

        // Account AES-128-CBC encryption for unitcenter routing returns hex multiple of 32 chars (16-byte blocks)
        val encAccount = MideaSmartHomeCrypto.encryptAccountForRouting("user@example.com")
        assertTrue(encAccount.isNotEmpty() && encAccount.length % 32 == 0)

        // Regional MAS URL normalization handles bare host, proxy path, and existing ?alias=
        assertEquals(
            "https://mapp-eu.appsmb.com/mas/v5/app/proxy?alias=/mj/user/login",
            MideaSmartHomeCrypto.buildProxyUrl("https://mapp-eu.appsmb.com", "/mj/user/login")
        )
        assertEquals(
            "https://mapp-eu.appsmb.com/mas/v5/app/proxy?alias=/v1/user/login/id/get",
            MideaSmartHomeCrypto.buildProxyUrl("https://mapp-eu.appsmb.com/mas/v5/app/proxy?alias=", "/v1/user/login/id/get")
        )
    }

    @Test
    fun breakerTelemetry_parsesTuyaPhaseAFormatsKwAndFlagsProtection() {
        // 230.0 V (0x08FC), 6.250 A (0x00186A), 1437 W (0x00059D)
        val rawBytes = byteArrayOf(
            0x08, 0xFC.toByte(),
            0x00, 0x18, 0x6A,
            0x00, 0x05, 0x9D.toByte()
        )
        val b64 = java.util.Base64.getEncoder().encodeToString(rawBytes)
        val metrics = TuyaCloudConnector.parseTuyaPhaseA(b64)
        assertNotNull(metrics)
        assertEquals(230.0, metrics!!.voltageVolts, 0.01)
        assertEquals(6.25, metrics.currentAmps, 0.001)
        assertEquals(1437.0, metrics.powerWatts, 0.01)

        val tuyaBreaker = UnifiedDevice(
            uid = "tuya_brk",
            name = "Breaker",
            home = HomeLocation("Дача"),
            room = "Коридор",
            category = DeviceCategory.BREAKER,
            primarySource = Ecosystem.TUYA,
            isOnline = true,
            isOn = true,
            powerWatts = metrics.powerWatts,
            voltageVolts = metrics.voltageVolts,
            currentAmps = metrics.currentAmps,
            canToggle = true
        )
        assertTrue(tuyaBreaker.isProtectedBreaker)
        assertEquals("1.44 кВт", tuyaBreaker.formatPowerKw())

        val yandexBreaker = UnifiedDevice(
            uid = "yandex_brk",
            name = "Breaker",
            home = HomeLocation("Дача"),
            room = "Коридор",
            category = DeviceCategory.SWITCH,
            primarySource = Ecosystem.YANDEX,
            isOnline = true,
            isOn = true,
            canToggle = true
        )
        val merged = DeviceMerger.deduplicate(listOf(yandexBreaker, tuyaBreaker))
        assertEquals(1, merged.size)
        assertEquals(DeviceCategory.BREAKER, merged.first().category)
        assertEquals("1.44 кВт", merged.first().formatPowerKw())
        assertEquals(230.0, merged.first().voltageVolts ?: 0.0, 0.01)
    }

    @Test
    fun tuyaSharingCrypto_aesGcmRoundTripAndRestfulSignMatchOfficialSdk() {
        val rid = "550e8400-e29b-41d4-a716-446655440000"
        val refreshToken = "refresh_abc123"
        val hashKey = TuyaSharingCrypto.hashKey(rid, refreshToken)
        assertEquals(32, hashKey.length)

        val secret = TuyaSharingCrypto.deriveSecret(rid, "", hashKey)
        assertEquals(16, secret.length)

        val rawJson = """{"homeId":"123456"}"""
        val enc = TuyaSharingCrypto.aesGcmEncrypt(rawJson, secret, nonceOverride = "AbCdEfGh2345")
        val dec = TuyaSharingCrypto.aesGcmDecrypt(enc, secret)
        assertEquals(rawJson, dec)

        val headers = mapOf(
            "X-appKey" to TuyaSharingCrypto.CLIENT_ID,
            "X-requestId" to rid,
            "X-sid" to "",
            "X-time" to "1700000000000",
            "X-token" to "tok_xyz"
        )
        val expectedMsg = "X-appKey=${TuyaSharingCrypto.CLIENT_ID}||X-requestId=$rid||X-time=1700000000000||X-token=tok_xyz$enc"
        assertEquals(
            TuyaSharingCrypto.hmacSha256Hex(key = hashKey, message = expectedMsg),
            TuyaSharingCrypto.restfulSign(hashKey, enc, "", headers)
        )
    }

    @Test
    fun xiaomiMiBeaconParser_decryptsAes128CcmV5LockBatteryAndDoorState() {
        val mac = "AA:BB:CC:DD:EE:FF"
        val keyHex = "00112233445566778899aabbccddeeff"
        val keyBytes = XiaomiMiBeaconParser.hexToBytes(keyHex)!!
        val macRev = XiaomiMiBeaconParser.parseMacBytes(mac)!!.reversedArray()

        // Frame control: v5 (0x5000) | hasObj (0x40) | hasMac (0x10) | encrypted (0x08) = 0x5058
        val header = byteArrayOf(0x58, 0x50, 0x34, 0x12, 0x07) // productId=0x1234, frameCnt=7
        val extCnt = byteArrayOf(0x01, 0x02, 0x03)
        // Plaintext MiBeacon objects: Battery 0x100A (len=1, val=87%) + Door 0x0007 (len=1, val=1 closed)
        val plainObj = byteArrayOf(0x0A, 0x10, 0x01, 87, 0x07, 0x00, 0x01, 0x01)

        val nonce = ByteArray(12)
        System.arraycopy(macRev, 0, nonce, 0, 6)
        System.arraycopy(header, 2, nonce, 6, 3)
        System.arraycopy(extCnt, 0, nonce, 9, 3)

        val encPair = XiaomiMiBeaconParser.aes128CcmEncrypt(keyBytes, nonce, byteArrayOf(0x11), plainObj)
        assertNotNull(encPair)
        val (cipher, mic) = encPair!!

        val serviceData = header + macRev + cipher + extCnt + mic
        val parsed = XiaomiMiBeaconParser.parseServiceData(serviceData, mac, keyHex)
        assertTrue(parsed.isEncrypted)
        assertTrue(parsed.decryptedOk)
        assertEquals(87, parsed.batteryPercent)
        assertEquals("Дверь закрыта", parsed.doorStateText)
        assertEquals(mac, parsed.macFromFrame)
    }

    @Test
    fun deviceFreshness_formatsRelativeLastUpdatedAndMergesMaxTimestamp() {
        val nowMs = 1_760_000_000_000L
        val recent = UnifiedDevice(
            uid = "ya_sens",
            name = "Датчик климата",
            home = HomeLocation("Мой дом"),
            room = "Детская",
            category = DeviceCategory.SENSOR,
            primarySource = Ecosystem.YANDEX,
            isOnline = true,
            battery = 100,
            lastUpdatedSec = (nowMs / 1000L) - 45L
        )
        assertEquals("только что", recent.formatLastUpdated(nowMs))

        val tenMinAgo = recent.copy(lastUpdatedSec = (nowMs / 1000L) - 600L)
        assertEquals("10 мин назад", tenMinAgo.formatLastUpdated(nowMs))

        val merged = DeviceMerger.mergePair(tenMinAgo, recent.copy(uid = "tuya_sens"))
        assertEquals(recent.lastUpdatedSec, merged.lastUpdatedSec)
    }

    @Test
    fun deduplication_mergesOfflineTuyaSmartIrWithOnlineYandexIrAndFixesStatusText() {
        val tuyaIr = UnifiedDevice(
            uid = "tuya_ir_1",
            name = "Smart IR",
            home = HomeLocation("Мой дом"),
            room = "Гостиная",
            category = DeviceCategory.IR_REMOTE,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "ir_1", "Smart IR")),
            isOnline = false,
            statusText = "Не в сети"
        )
        val yandexIr = UnifiedDevice(
            uid = "yandex_ir_1",
            name = "ИК пульт с датчиком",
            home = HomeLocation("Мой дом"),
            room = "Гостиная",
            category = DeviceCategory.IR_REMOTE,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.YANDEX, "y_ir_1", "ИК пульт с датчиком")),
            isOnline = true,
            statusText = "Онлайн"
        )

        val merged = DeviceMerger.deduplicate(listOf(yandexIr, tuyaIr))
        assertEquals(1, merged.size)
        val card = merged.first()
        assertTrue(card.isOnline)
        assertEquals(Ecosystem.YANDEX, card.primarySource)
        assertEquals("ИК пульт с датчиком", card.name)
        assertEquals("Онлайн", card.statusText)
        assertEquals(2, card.linkedSources.size)
    }

    @Test
    fun deduplication_mergesYandexShkafchikiWithXiaomiPlugByEmbeddedDidAndKeepsFriendlyName() {
        val yandexShkafchiki = UnifiedDevice(
            uid = "yandex_shk1",
            name = "Шкафчики",
            home = HomeLocation("Квартира"),
            room = "Гостиная",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.YANDEX,
                    externalId = "ya_uuid_1",
                    rawName = "Шкафчики",
                    extraParams = mapOf(
                        "yandex_ext_id" to "M1GAxtaW9A0LXNwZWMtdjIVhIAFGA9AjaHVhbmdtaS1obWkyMDYVFBgJMTAwMjAwMzAwFcKFCAA.2"
                    )
                )
            ),
            isOnline = true,
            isOn = true,
            canToggle = true
        )
        val miPlug = UnifiedDevice(
            uid = "xiaomi_100200300",
            name = "Умная розетка Mi (WiFi)",
            home = HomeLocation("Квартира"),
            room = "Гостиная",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.MI_HOME,
                    externalId = "100200300",
                    rawName = "Умная розетка Mi (WiFi)",
                    model = "chuangmi.plug.hmi206"
                )
            ),
            isOnline = true,
            isOn = false,
            canToggle = true
        )

        val merged = DeviceMerger.deduplicate(listOf(yandexShkafchiki, miPlug))
        assertEquals(1, merged.size)
        val card = merged.first()
        assertEquals("Шкафчики", card.name)
        assertEquals(true, card.isOn)
        assertEquals(2, card.linkedSources.size)
        assertNotNull(card.bindingFor(Ecosystem.MI_HOME))
        assertNotNull(card.bindingFor(Ecosystem.YANDEX))
    }

    @Test
    fun consolidation_mergesFourGangSwitchS604AndFourYandexLightsIntoSingleFourButtonCard() {
        val baseId = "bf0000000000000000test1"
        val tuyaS604 = UnifiedDevice(
            uid = "tuya_$baseId",
            name = "S604",
            home = HomeLocation("Квартира"),
            room = "Главная спальня",
            category = DeviceCategory.SWITCH,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, baseId, "S604")),
            isOnline = true,
            isOn = true,
            canToggle = true,
            channels = listOf(
                SwitchChannel("switch_1", "Клавиша 1", isOn = false, tuyaDeviceId = baseId),
                SwitchChannel("switch_2", "Клавиша 2", isOn = false, tuyaDeviceId = baseId),
                SwitchChannel("switch_3", "Клавиша 3", isOn = false, tuyaDeviceId = baseId),
                SwitchChannel("switch_4", "Клавиша 4", isOn = true, tuyaDeviceId = baseId)
            )
        )
        fun yaLight(id: String, name: String, room: String, suffix: String, on: Boolean) = UnifiedDevice(
            uid = "yandex_$id",
            name = name,
            home = HomeLocation("Квартира"),
            room = room,
            category = if (suffix == "all") DeviceCategory.SWITCH else DeviceCategory.LIGHT,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.YANDEX,
                    id,
                    name,
                    extraParams = mapOf("yandex_ext_id" to "${baseId}_$suffix")
                )
            ),
            isOnline = true,
            isOn = on,
            canToggle = true
        )

        val raw = listOf(
            tuyaS604,
            yaLight("ya_all", "Выключатель", "Коридор", "all", false),
            yaLight("ya_1", "Ванная", "Ванная", "switch_1", false),
            yaLight("ya_2", "Туалет", "Туалет", "switch_2", false),
            yaLight("ya_3", "Кухня", "Кухня", "switch_3", false),
            yaLight("ya_4", "Коридор", "Коридор", "switch_4", true)
        )

        val merged = DeviceMerger.deduplicate(raw)
        assertEquals(1, merged.size)
        val card = merged.first()
        assertTrue(card.isMultiGang)
        assertEquals(DeviceCategory.LIGHT, card.category)
        assertEquals("Коридор", card.room)
        assertEquals(listOf("Ванная", "Туалет", "Кухня", "Коридор"), card.channels.map { it.label })
        assertEquals(true, card.isOn)
        assertEquals("Вкл: Коридор", card.formatChannelsStatus())
        assertEquals("ya_4", card.channels.first { it.label == "Коридор" }.yandexDeviceId)
        assertEquals("switch_4", card.channels.first { it.label == "Коридор" }.code)
        assertEquals(baseId, card.channels.first { it.label == "Коридор" }.tuyaDeviceId)
    }

    @Test
    fun sauresParser_parsesMultiTariffElectricityMeterAndMergesWithYandex() {
        val recentDt = java.time.LocalDateTime.now().minusHours(2)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val raw = """
            {
              "status": "ok",
              "data": {
                "sensors": [
                  {
                    "sn": "R1-12345",
                    "bat": 92,
                    "readout_dt": "$recentDt",
                    "meters": [
                      {
                        "meter_id": 10001,
                        "meter_name": "Электричество",
                        "type": {"name": "Электричество", "number": 8},
                        "unit": "кВт·ч",
                        "vals": [10520.5, 4210.25],
                        "state": {"name": "Норма", "number": 0}
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = SauresParser.parseObjectMetersJson(raw, "Квартира")
        assertEquals(1, parsed.size)
        val sauresMeter = parsed.first()
        assertEquals(HomeLocation("Квартира"), sauresMeter.home)
        assertEquals(92, sauresMeter.battery)
        assertEquals("m10001", sauresMeter.bindingFor(Ecosystem.SAURES)?.externalId)
        assertTrue(sauresMeter.statusText.contains("Т1: 10520.50"))
        assertTrue(sauresMeter.statusText.contains("Т2: 4210.25"))

        val staleYandexMeter = UnifiedDevice(
            uid = "yandex_meter",
            name = "Электричество",
            home = HomeLocation("Квартира"),
            room = "Коридор",
            category = DeviceCategory.SENSOR,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.YANDEX,
                    externalId = "3cf5a110-161b-4880-9e16-93a5565cf879",
                    rawName = "Электричество",
                    extraParams = mapOf("yandex_ext_id" to "m10001")
                )
            ),
            isOnline = true,
            lastUpdatedSec = 1691326541L,
            statusText = "8149.27"
        )

        val merged = DeviceMerger.deduplicate(listOf(staleYandexMeter, sauresMeter))
        assertEquals(1, merged.size)
        val card = merged.first()
        assertEquals(Ecosystem.SAURES, card.primarySource)
        assertEquals(92, card.battery)
        assertTrue(card.statusText.contains("10520.50"))
        assertEquals(2, card.linkedSources.size)
    }

    @Test
    fun xiaomiVacuumParser_decodesDreameMc1808BatteryStatusAndStuckFaults() {
        val full = XiaomiVacuumParser.parseDreameMc1808(battery = 100, chargingState = 1, faultCode = 0, statusCode = 6)
        assertEquals(100, full.battery)
        assertEquals("На базе • Заряжен", full.statusText)
        assertNull(full.faultMessage)
        assertFalse(full.isCleaning)

        val cleaning = XiaomiVacuumParser.parseDreameMc1808(battery = 72, chargingState = 2, faultCode = 0, statusCode = 1)
        assertEquals("Убирает", cleaning.statusText)
        assertTrue(cleaning.isCleaning)

        val stuck = XiaomiVacuumParser.parseDreameMc1808(battery = 41, chargingState = 2, faultCode = 18, statusCode = 4)
        assertEquals("Застрял", stuck.faultMessage)
        assertEquals("⚠ Застрял", stuck.statusText)
        assertFalse(stuck.isCleaning)

        val sleptAfterError = XiaomiVacuumParser.parseDreameMc1808(
            battery = 81,
            chargingState = 2,
            faultCode = null,
            statusCode = 2,
            workMode = 14,
            hadRecentErrorBeforeSleep = true
        )
        assertEquals("Пауза • Застрял / ошибка", sleptAfterError.faultMessage)
        assertEquals("⚠ Пауза • Застрял / ошибка", sleptAfterError.statusText)
    }

    @Test
    fun doorbellHistory_deduplicatesConsecutivePressBurstsAndReturnsTopThreeVisits() {
        val base = 1_797_600_000L
        val rawPresses = listOf(
            // Visit 1 (newest): 3 rapid presses within 25 sec -> should count as 1 visit (base)
            base,
            base - 10L,
            base - 25L,
            // Visit 2 (2 hours earlier): 2 rapid presses within 40 sec -> should count as 1 visit (base - 7200)
            base - 7200L,
            base - 7240L,
            // Visit 3 (1 day earlier): 1 press
            base - 86400L,
            // Visit 4 (2 days earlier): should be trimmed beyond top 3
            base - 172800L
        )
        val top3 = DeviceMerger.deduplicateBurstTimestamps(rawPresses, windowSec = 120L, maxCount = 3)
        assertEquals(listOf(base, base - 7200L, base - 86400L), top3)
    }

    @Test
    fun familyProfileManager_encryptsAndDecryptsAllEcosystemsAndRejectsWrongPin() {
        val sample = FamilyProfilePayload(
            yandexToken = "y0_sample_token",
            xiaomiUserId = "1611270095",
            xiaomiPassToken = "pt_abc",
            mideaEmail = "user@example.com",
            mideaAccessToken = "midea_cached_tok",
            sauresEmail = "user@example.com",
            sauresSid = "sid-uuid-123",
            favorites = setOf("dacha_breaker"),
            githubUpdateRepo = "Sh1lka/UniHome-Public",
            autoUpdateEnabled = true
        )
        val blob = FamilyProfileManager.encrypt(sample, "2026")
        assertTrue(blob.startsWith("UNIHOME1:"))
        assertFalse(blob.contains("y0_sample_token"))

        val decoded = FamilyProfileManager.decrypt(blob, "2026")
        assertEquals("y0_sample_token", decoded.yandexToken)
        assertEquals("1611270095", decoded.xiaomiUserId)
        assertEquals("midea_cached_tok", decoded.mideaAccessToken)
        assertEquals("sid-uuid-123", decoded.sauresSid)
        assertEquals(setOf("dacha_breaker"), decoded.favorites)

        val wrongPinResult = runCatching { FamilyProfileManager.decrypt(blob, "9999") }
        assertTrue(wrongPinResult.isFailure)
    }

    @Test
    fun appUpdater_comparesSemanticVersionsAccurately() {
        assertTrue(AppUpdater.isNewerVersion("v2.14.1", "2.14.0"))
        assertTrue(AppUpdater.isNewerVersion("v3.0.0", "2.14.0"))
        assertFalse(AppUpdater.isNewerVersion("v2.14.0", "2.14.0"))
        assertFalse(AppUpdater.isNewerVersion("v2.13.9", "2.14.0"))
    }

    @Test
    fun yandexGlagolParser_detectsPlayingMusicSpeakingAndIdleSpeakerStates() {
        val playingJson = """
            {"state":{"aliceState":"IDLE","playing":true,"volume":0.5,"playerState":{"title":"Группа крови","subtitle":"Кино"}}}
        """.trimIndent()
        val playing = YandexGlagolParser.parseStateJson("FF98F029", playingJson)
        assertNotNull(playing)
        assertTrue(playing!!.isActive)
        assertTrue(playing.isPlaying)
        assertEquals("▶ Группа крови — Кино", playing.formatStatusLabel())

        val speakingJson = """{"state":{"aliceState":"SPEAKING","playing":false}}"""
        val speaking = YandexGlagolParser.parseStateJson("FF98F029", speakingJson)
        assertTrue(speaking!!.isActive)
        assertEquals("🎙 Алиса говорит", speaking.formatStatusLabel())

        val idleJson = """{"state":{"aliceState":"IDLE","playing":false}}"""
        val idle = YandexGlagolParser.parseStateJson("FF98F029", idleJson)
        assertFalse(idle!!.isActive)
        assertEquals("Ожидает", idle.formatStatusLabel())

        assertEquals(
            "FF98F029E314B9D073CF4A4B" to "yandexmini",
            YandexGlagolParser.parseQuasarExternalId("FF98F029E314B9D073CF4A4B.yandexmini")
        )
    }

    @Test
    fun speakerSleepTimerLogic_prunesExpiredAndMatchesByUidOrQuasarId() {
        val now = 1_800_000_000_000L
        val activeRec = SpeakerSleepTimerRecord(
            deviceUid = "yandex_21b726d0",
            deviceName = "Яндекс Мини 2",
            yandexDeviceId = "21b726d0",
            yandexExtId = "MG0000000000000038010000c383ef65.yandexmini_2",
            endAtMs = now + 900_000L
        )
        val expiredRec = SpeakerSleepTimerRecord(
            deviceUid = "yandex_old",
            deviceName = "Старая",
            endAtMs = now - 5_000L
        )
        val pruned = SpeakerSleepTimerLogic.pruneExpired(
            mapOf(activeRec.deviceUid to activeRec, expiredRec.deviceUid to expiredRec),
            nowMs = now
        )
        assertEquals(1, pruned.size)
        assertTrue(activeRec.deviceUid in pruned)

        val liveSpeaker = UnifiedDevice(
            uid = "yandex_alt_uid",
            name = "Яндекс Мини 2",
            home = HomeLocation("Мой дом"),
            room = "Детская",
            category = DeviceCategory.SPEAKER,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    ecosystem = Ecosystem.YANDEX,
                    externalId = "21b726d0",
                    rawName = "Яндекс Мини 2",
                    extraParams = mapOf("yandex_ext_id" to "MG0000000000000038010000C383EF65.yandexmini_2")
                )
            )
        )
        assertEquals(
            activeRec.endAtMs,
            SpeakerSleepTimerLogic.findTimerEndMs(liveSpeaker, SpeakerSleepTimerLogic.toEndAtMap(pruned), pruned)
        )
    }

    @Test
    fun cameraConfigMatching_resolvesXiaomiC300DirectlyByDid() {
        val cameras = listOf(
            CameraConfig(id = "cam_tdsee_dacha", name = "Дача (TDSEE PTZ)", home = HomeLocation("Дача"), room = "Улица", ecosystem = Ecosystem.TDSEE),
            CameraConfig(id = "cam_xiaomi_c300", name = "Xiaomi Smart Camera C300", home = HomeLocation("Мой дом"), room = "Коридор", ecosystem = Ecosystem.MI_HOME, xiaomiDid = "1073449635"),
            CameraConfig(id = "cam_tuya_dacha", name = "Smart Camera", home = HomeLocation("Дача"), room = "Спальня", ecosystem = Ecosystem.TUYA)
        )
        val c300Card = UnifiedDevice(
            uid = "xiaomi_1073449635",
            name = "Xiaomi Smart Camera C300",
            home = HomeLocation("Мой дом"),
            room = "Коридор",
            category = DeviceCategory.CAMERA,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.MI_HOME, "1073449635", "Xiaomi Smart Camera C300"))
        )
        val matched = com.antigravity.unihome.ui.UniHomeViewModel.findMatchingCameraConfig(c300Card, cameras)
        assertEquals("cam_xiaomi_c300", matched?.id)
    }

    @Test
    fun deduplication_prefersLiveTuyaPowerStripChannelsOverStaleYandexState() {
        val tuyaStrip = UnifiedDevice(
            uid = "tuya_bf0000000000000000test2",
            name = "Сетевой фильтр 4х1,5",
            home = HomeLocation("Мой дом"),
            room = "Кухня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000test2", "Сетевой фильтр 4х1,5")),
            isOnline = true,
            isOn = true,
            canToggle = true,
            channels = listOf(
                SwitchChannel("switch_1", "Розетка 1", isOn = true, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_2", "Розетка 2", isOn = false, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_3", "Розетка 3", isOn = false, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_4", "Розетка 4", isOn = true, tuyaDeviceId = "bf0000000000000000test2")
            )
        )
        fun yaEndpoint(id: String, name: String, extSuffix: String, staleOn: Boolean) = UnifiedDevice(
            uid = "yandex_$id",
            name = name,
            home = HomeLocation("Мой дом"),
            room = "Кухня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.YANDEX,
                    id,
                    name,
                    extraParams = mapOf(
                        "yandex_ext_id" to "bf0000000000000000test2_$extSuffix",
                        "yandex_skill_id" to "35e2897a-c583-495a-9e33-f5d6f0f4cb49"
                    )
                )
            ),
            isOnline = true,
            isOn = staleOn,
            canToggle = true
        )

        val merged = DeviceMerger.deduplicate(
            listOf(
                tuyaStrip,
                yaEndpoint("u1", "USB", "switch_1", false),
                yaEndpoint("u2", "подсветка", "switch_2", false),
                yaEndpoint("u3", "Светильник", "switch_3", false),
                yaEndpoint("u4", "ёлка", "switch_4", false),
                yaEndpoint("ua", "Розетка", "all", false)
            )
        )
        assertEquals(1, merged.size)
        val card = merged.first()
        assertEquals("Сетевой фильтр 4х1,5", card.name)
        assertEquals(DeviceCategory.SOCKET, card.category)
        assertTrue(card.isOn == true)
        assertTrue(card.channels.first { it.label == "ёлка" }.isOn)
        assertTrue(card.channels.first { it.label == "USB" }.isOn)
        assertFalse(card.channels.first { it.label == "Светильник" }.isOn)
    }

    @Test
    fun enrichMultiGangChannelLabels_preservesCustomNamesFromSynologyWithLiveTuyaStates() {
        val liveTuyaSwitch = UnifiedDevice(
            uid = "tuya_bf0000000000000000sw04",
            name = "Выключатель света",
            home = HomeLocation("Квартира"),
            room = "Коридор",
            category = DeviceCategory.LIGHT,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000sw04", "Выключатель света")),
            isOnline = true,
            isOn = false,
            canToggle = true,
            channels = listOf(
                SwitchChannel("switch_1", "Клавиша 1", isOn = false, tuyaDeviceId = "bf0000000000000000sw04"),
                SwitchChannel("switch_2", "Клавиша 2", isOn = false, tuyaDeviceId = "bf0000000000000000sw04"),
                SwitchChannel("switch_3", "Клавиша 3", isOn = false, tuyaDeviceId = "bf0000000000000000sw04"),
                SwitchChannel("switch_4", "Клавиша 4", isOn = false, tuyaDeviceId = "bf0000000000000000sw04")
            )
        )
        val liveTuyaStrip = UnifiedDevice(
            uid = "tuya_bf0000000000000000test2",
            name = "Сетевой фильтр 4х1,5",
            home = HomeLocation("Мой дом"),
            room = "Кухня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000test2", "Сетевой фильтр 4х1,5")),
            isOnline = true,
            isOn = true,
            canToggle = true,
            channels = listOf(
                SwitchChannel("switch_1", "Розетка 1", isOn = true, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_2", "Розетка 2", isOn = false, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_3", "Розетка 3", isOn = false, tuyaDeviceId = "bf0000000000000000test2"),
                SwitchChannel("switch_4", "Розетка 4", isOn = true, tuyaDeviceId = "bf0000000000000000test2")
            )
        )
        val synRefs = listOf(
            UnifiedDevice(
                uid = "multigang_bf0000000000000000sw04",
                name = "Выключатель света",
                home = HomeLocation("Квартира"),
                room = "Коридор",
                category = DeviceCategory.LIGHT,
                primarySource = Ecosystem.TUYA,
                linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000sw04", "Выключатель света")),
                channels = listOf(
                    SwitchChannel("switch_1", "Ванная", isOn = false),
                    SwitchChannel("switch_2", "Туалет", isOn = false),
                    SwitchChannel("switch_4", "Коридор", isOn = false),
                    SwitchChannel("switch_3", "Кухня", isOn = true)
                )
            ),
            UnifiedDevice(
                uid = "multigang_bf0000000000000000test2",
                name = "Сетевой фильтр 4х1,5",
                home = HomeLocation("Мой дом"),
                room = "Кухня",
                category = DeviceCategory.SOCKET,
                primarySource = Ecosystem.TUYA,
                linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000test2", "Сетевой фильтр 4х1,5")),
                channels = listOf(
                    SwitchChannel("switch_1", "USB", isOn = false),
                    SwitchChannel("switch_2", "подсветка", isOn = true),
                    SwitchChannel("switch_3", "Светильник", isOn = true),
                    SwitchChannel("switch_4", "ёлка", isOn = false)
                )
            )
        )

        val enriched = DeviceMerger.enrichMultiGangChannelLabels(listOf(liveTuyaSwitch, liveTuyaStrip), synRefs)
        val sw = enriched.first { it.uid == liveTuyaSwitch.uid }
        assertEquals(listOf("Ванная", "Туалет", "Коридор", "Кухня"), sw.channels.map { it.label })
        assertFalse(sw.channels.first { it.label == "Кухня" }.isOn)
        assertEquals(false, sw.isOn)

        val strip = enriched.first { it.uid == liveTuyaStrip.uid }
        assertEquals(listOf("USB", "подсветка", "Светильник", "ёлка"), strip.channels.map { it.label })
        assertTrue(strip.channels.first { it.label == "USB" }.isOn)
        assertTrue(strip.channels.first { it.label == "ёлка" }.isOn)
        assertFalse(strip.channels.first { it.label == "Светильник" }.isOn)
    }

    @Test
    fun deduplication_trustsMiHomeOfflineOverYandexBridgeStaleOnlineAndBattery() {
        val miVacuumOffline = UnifiedDevice(
            uid = "xiaomi_294412986",
            name = "Робот-пылесос",
            home = HomeLocation("Квартира"),
            room = "Спальня",
            category = DeviceCategory.VACUUM,
            primarySource = Ecosystem.MI_HOME,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.MI_HOME, "294000001", "Робот-пылесос")),
            isOnline = false,
            isOn = false,
            battery = null,
            statusText = "Не в сети [RU]"
        )
        val yandexBridgeStale = UnifiedDevice(
            uid = "yandex_patrik",
            name = "Робот-пылесос",
            home = HomeLocation("Квартира"),
            room = "Спальня",
            category = DeviceCategory.VACUUM,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.YANDEX,
                    "patrik",
                    "Робот-пылесос",
                    extraParams = mapOf(
                        "yandex_ext_id" to "M1GAxtaW9A0LXNwZWMtdjIVjIAFGA1kcmVhbWUtbWMxODA4FRQYCTI5NDQxMjk4NhWKiggA",
                        "yandex_skill_id" to "ad26f8c2-fc31-4928-a653-d829fda7e6c2"
                    )
                )
            ),
            isOnline = true,
            isOn = false,
            battery = 77,
            statusText = "🔋77%"
        )

        val merged = DeviceMerger.deduplicate(listOf(yandexBridgeStale, miVacuumOffline))
        assertEquals(1, merged.size)
        val card = merged.first()
        assertFalse(card.isOnline)
        assertEquals("Не в сети", card.statusText)
        assertEquals(null, card.battery)
    }

    @Test
    fun deduplication_clearsStalePowerOnOfflineAndSwitchedOffHeaterPlug() {
        val tuyaHeaterOffline = UnifiedDevice(
            uid = "tuya_bff5ad0f287c89ea33luw4",
            name = "Обогреватель дача",
            home = HomeLocation("Дача"),
            room = "Главная спальня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.TUYA,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.TUYA, "bf0000000000000000test3", "Обогреватель дача")),
            isOnline = false,
            isOn = false,
            canToggle = true,
            powerWatts = 954.9,
            currentAmps = 4.167,
            statusText = "Не в сети"
        )
        val yandexHeaterBridge = UnifiedDevice(
            uid = "yandex_heater",
            name = "Обогреватель дача",
            home = HomeLocation("Дача"),
            room = "Главная спальня",
            category = DeviceCategory.SOCKET,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.YANDEX,
                    "heater",
                    "Обогреватель дача",
                    extraParams = mapOf(
                        "yandex_ext_id" to "bf0000000000000000test3",
                        "yandex_skill_id" to "35e2897a-c583-495a-9e33-f5d6f0f4cb49"
                    )
                )
            ),
            isOnline = true,
            isOn = false,
            canToggle = true
        )

        val offlineMerged = DeviceMerger.deduplicate(listOf(yandexHeaterBridge, tuyaHeaterOffline)).first()
        assertFalse(offlineMerged.isOnline)
        assertEquals(null, offlineMerged.powerWatts)
        assertEquals(null, offlineMerged.currentAmps)

        val onlineOffMerged = DeviceMerger.deduplicate(
            listOf(yandexHeaterBridge, tuyaHeaterOffline.copy(isOnline = true, isOn = false))
        ).first()
        assertTrue(onlineOffMerged.isOnline)
        assertEquals(0.0, onlineOffMerged.powerWatts!!, 0.001)
        assertEquals(0.0, onlineOffMerged.currentAmps!!, 0.001)
    }

    @Test
    fun temperatureHistoryLogic_parsesTuyaAndYandexAndFiltersSinceMidnight() {
        val zone = java.time.ZoneId.of("Europe/Moscow")
        val nowMs = java.time.ZonedDateTime.of(2026, 12, 20, 16, 20, 0, 0, zone).toInstant().toEpochMilli()
        val midnightMs = TemperatureHistoryLogic.startOfTodayMs(nowMs, zone)
        assertEquals(
            java.time.ZonedDateTime.of(2026, 12, 20, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            midnightMs
        )

        val tuyaJson = """
            {"success":true,"result":{"logs":[
              {"code":"va_temperature","event_time":${midnightMs - 3600_000L},"value":"-2"},
              {"code":"va_temperature","event_time":${midnightMs + 3600_000L},"value":"1"},
              {"code":"va_temperature","event_time":${midnightMs + 7200_000L},"value":"4"}
            ]}}
        """.trimIndent()
        val tuyaPts = TemperatureHistoryLogic.parseTuyaReportLogs(tuyaJson, scaleTenths = true)
        assertEquals(3, tuyaPts.size)
        assertEquals(-0.2, tuyaPts[0].tempC, 0.001)
        assertEquals(0.1, tuyaPts[1].tempC, 0.001)
        assertEquals(0.4, tuyaPts[2].tempC, 0.001)

        val todayOnly = TemperatureHistoryLogic.mergeAndFilterToday(
            cloudPoints = tuyaPts,
            localPoints = emptyList(),
            currentTemp = 0.5,
            nowMs = nowMs,
            zoneId = zone
        )
        assertEquals(3, todayOnly.size)
        assertEquals(0.1, todayOnly[0].tempC, 0.001)
        assertEquals(0.4, todayOnly[1].tempC, 0.001)
        assertEquals(0.5, todayOnly[2].tempC, 0.001)

        val yandexJson = """
            {"status":"ok","history":{"graph_data":[
              {"timestamp":${(midnightMs + 1800_000L) / 1000L},"value":23.4},
              {"timestamp":${(midnightMs + 5400_000L) / 1000L},"value":23.8}
            ]}}
        """.trimIndent()
        val yaPts = TemperatureHistoryLogic.parseYandexHistoryGraph(yandexJson)
        assertEquals(2, yaPts.size)
        assertEquals(23.4, yaPts[0].tempC, 0.001)
        assertEquals(23.8, yaPts[1].tempC, 0.001)
    }

    @Test
    fun powerHistoryLogic_parsesTuyaCurPowerAndIntegratesKwhSinceMidnight() {
        val zone = java.time.ZoneId.of("Europe/Moscow")
        val nowMs = java.time.ZonedDateTime.of(2026, 12, 20, 16, 0, 0, 0, zone).toInstant().toEpochMilli()
        val midnightMs = TemperatureHistoryLogic.startOfTodayMs(nowMs, zone)

        val tuyaPowerJson = """
            {"success":true,"result":{"logs":[
              {"code":"cur_power","event_time":${midnightMs + 3_600_000L},"value":"10000"},
              {"code":"cur_power","event_time":${midnightMs + 7_200_000L},"value":"10000"},
              {"code":"cur_power","event_time":${midnightMs + 10_800_000L},"value":"0"}
            ]}}
        """.trimIndent()
        val (pts, addEleKwh) = PowerHistoryLogic.parseTuyaPowerReportLogs(tuyaPowerJson)
        assertEquals(3, pts.size)
        assertEquals(null, addEleKwh)
        assertEquals(1000.0, pts[0].watts, 0.01)
        assertEquals(1000.0, pts[1].watts, 0.01)
        assertEquals(0.0, pts[2].watts, 0.01)

        // 1h at 1000W (1.0 kWh) + 1h ramp 1000W->0W (0.5 kWh) = 1.5 kWh
        val kwh = PowerHistoryLogic.estimateEnergyKwh(pts)
        assertEquals(1.5, kwh, 0.01)
    }

    @Test
    fun tuyaTemperatureDecoder_handlesSignedAndUnsignedNegativeRollover() {
        assertEquals(0.4, TemperatureHistoryLogic.decodeTuyaVaTemperature(4.0), 0.001)
        assertEquals(24.4, TemperatureHistoryLogic.decodeTuyaVaTemperature(244.0), 0.001)
        assertEquals(-1.5, TemperatureHistoryLogic.decodeTuyaVaTemperature(-15.0), 0.001)
        assertEquals(-0.5, TemperatureHistoryLogic.decodeTuyaVaTemperature(65531.0), 0.001)
        assertEquals(-10.0, TemperatureHistoryLogic.decodeTuyaVaTemperature(65436.0), 0.001)
        assertEquals(-0.5, TemperatureHistoryLogic.decodeTuyaVaTemperature(4294967291.0), 0.001)
    }

    @Test
    fun xiaomiLockHistoryParser_resolvesMemberNamesAndReturnsLast3DistinctPeople() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val settingsObj = json.parseToJsonElement(
            """
            {
              "keyid_501_ali": "Иван used fingerprint",
              "keyid_502_ali": "Анна used fingerprint",
              "keyid_506_ali": "Олег used fingerprint",
              "keyid_509_ali": "Гость used fingerprint",
              "keyid_1001_ali": "Иван used password"
            }
            """.trimIndent()
        ).let { it as kotlinx.serialization.json.JsonObject }

        val keyNames = XiaomiLockHistoryParser.parseKeyIdNames(settingsObj)
        assertEquals("Иван", keyNames[501])
        assertEquals("Анна", keyNames[502])
        assertEquals("Олег", keyNames[506])
        assertEquals("Гость", keyNames[509])
        assertEquals("Иван", keyNames[1001])

        val eventsArr = json.parseToJsonElement(
            """
            [
              {"time":1797766436,"value":"[{\"piid\":1,\"value\":3},{\"piid\":2,\"value\":2},{\"piid\":3,\"value\":2},{\"piid\":4,\"value\":501},{\"piid\":5,\"value\":1797766436}]"},
              {"time":1797766410,"value":"[{\"piid\":1,\"value\":3},{\"piid\":2,\"value\":2},{\"piid\":3,\"value\":2},{\"piid\":4,\"value\":501},{\"piid\":5,\"value\":1797766410}]"},
              {"time":1797766256,"value":"[{\"piid\":1,\"value\":3},{\"piid\":2,\"value\":2},{\"piid\":3,\"value\":2},{\"piid\":4,\"value\":509},{\"piid\":5,\"value\":1797766256}]"},
              {"time":1797609360,"value":"[{\"piid\":1,\"value\":3},{\"piid\":2,\"value\":2},{\"piid\":3,\"value\":2},{\"piid\":4,\"value\":509},{\"piid\":5,\"value\":1797609360}]"},
              {"time":1797594383,"value":"[{\"piid\":1,\"value\":3},{\"piid\":2,\"value\":2},{\"piid\":3,\"value\":2},{\"piid\":4,\"value\":501},{\"piid\":5,\"value\":1797594383}]"}
            ]
            """.trimIndent()
        ).let { it as kotlinx.serialization.json.JsonArray }

        val last3 = XiaomiLockHistoryParser.parseRecentLockEntries(eventsArr, keyNames, maxEntries = 3)
        assertEquals(3, last3.size)
        assertEquals("Иван", last3[0].personName)
        assertEquals(1797766436L, last3[0].timestampSec)
        assertEquals("Отпечаток пальца", last3[0].methodLabel)
        assertEquals("Гость", last3[1].personName)
        assertEquals(1797766256L, last3[1].timestampSec)
        assertEquals("Гость", last3[2].personName)
        assertEquals(1797609360L, last3[2].timestampSec)
    }

    @Test
    fun yandexCapabilityParser_parsesAcModesAndTvBoxIrCapabilitiesAndBuildsRelativePayload() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val acCaps = json.parseToJsonElement(
            """
            [
              {"type":"devices.capabilities.on_off","retrievable":true,"state":{"instance":"on","value":true}},
              {"type":"devices.capabilities.range","retrievable":true,"parameters":{"instance":"temperature","random_access":true,"range":{"min":16,"max":30,"precision":1}},"state":{"instance":"temperature","value":22}},
              {"type":"devices.capabilities.mode","retrievable":true,"parameters":{"instance":"thermostat","modes":[{"value":"auto"},{"value":"cool"},{"value":"heat"},{"value":"dry"},{"value":"fan_only"}]},"state":{"instance":"thermostat","value":"cool"}},
              {"type":"devices.capabilities.mode","retrievable":true,"parameters":{"instance":"fan_speed","modes":[{"value":"auto"},{"value":"low"},{"value":"medium"},{"value":"high"}]},"state":{"instance":"fan_speed","value":"auto"}},
              {"type":"devices.capabilities.mode","retrievable":true,"parameters":{"instance":"swing","modes":[{"value":"auto"},{"value":"vertical"}]},"state":{"instance":"swing","value":"auto"}},
              {"type":"devices.capabilities.toggle","retrievable":true,"parameters":{"instance":"backlight"},"state":{"instance":"backlight","value":false}}
            ]
            """.trimIndent()
        ).let { it as kotlinx.serialization.json.JsonArray }

        val parsedAc = YandexCapabilityParser.parseCapabilities(acCaps)
        assertTrue(parsedAc.canToggle)
        assertEquals(true, parsedAc.isOn)
        assertTrue(parsedAc.canSetTemp)
        assertEquals(22.0, parsedAc.targetTemp!!, 0.001)
        assertEquals(16.0, parsedAc.minTemp, 0.001)
        assertEquals(30.0, parsedAc.maxTemp, 0.001)
        assertEquals(3, parsedAc.modes.size)
        assertEquals(listOf("auto", "cool", "heat", "dry", "fan_only"), parsedAc.modes[0].modes)
        assertEquals("cool", parsedAc.modes[0].currentValue)
        assertEquals("Охлаждение", YandexCapabilityParser.labelForThermostatMode("cool"))
        assertEquals("Обогрев", YandexCapabilityParser.labelForThermostatMode("heat"))
        assertEquals("Средняя", YandexCapabilityParser.labelForFanSpeed("medium"))
        assertEquals(1, parsedAc.toggles.size)
        assertEquals("backlight", parsedAc.toggles[0].instance)

        val stbCaps = json.parseToJsonElement(
            """
            [
              {"type":"devices.capabilities.on_off","retrievable":false,"parameters":{"split":false}},
              {"type":"devices.capabilities.range","retrievable":false,"parameters":{"instance":"volume","random_access":false}},
              {"type":"devices.capabilities.range","retrievable":false,"parameters":{"instance":"channel","random_access":false}},
              {"type":"devices.capabilities.toggle","retrievable":false,"parameters":{"instance":"mute"}},
              {"type":"devices.capabilities.mode","retrievable":false,"parameters":{"instance":"input_source","modes":[{"value":"one"},{"value":"two"}]}},
              {"type":"devices.capabilities.custom_button","retrievable":false,"parameters":{"instance":"btn_ok","name":"OK"}}
            ]
            """.trimIndent()
        ).let { it as kotlinx.serialization.json.JsonArray }

        val parsedStb = YandexCapabilityParser.parseCapabilities(stbCaps)
        assertTrue(parsedStb.canToggle)
        assertFalse(parsedStb.onOffRetrievable)
        assertEquals(2, parsedStb.ranges.size)
        assertFalse(parsedStb.ranges[0].randomAccess)
        assertEquals("volume", parsedStb.ranges[0].instance)
        assertEquals("channel", parsedStb.ranges[1].instance)
        assertEquals("mute", parsedStb.toggles.first().instance)
        assertEquals("input_source", parsedStb.modes.first().instance)
        assertEquals(1, parsedStb.customButtons.size)
        assertEquals("OK", parsedStb.customButtons.first().name)

        val relPayload = YandexCapabilityParser.buildActionPayload(
            deviceId = "dev_123",
            type = "devices.capabilities.range",
            instance = "volume",
            value = kotlinx.serialization.json.JsonPrimitive(1),
            relative = true
        ).toString()
        assertTrue(relPayload.contains("\"relative\":true"))
        assertTrue(relPayload.contains("\"instance\":\"volume\""))
        assertTrue(relPayload.contains("\"value\":1"))
    }

    @Test
    fun yandexGlagolParser_parsesFullPlayerStateCoverArtAndBuildsMediaCommands() {
        val raw = """
            {
              "state": {
                "playing": true,
                "aliceState": "IDLE",
                "volume": 0.6,
                "playerState": {
                  "title": "Кукла колдуна",
                  "subtitle": "Король и Шут",
                  "duration": 203.5,
                  "progress": 42.0,
                  "hasNext": true,
                  "hasPrev": true,
                  "entityInfo": {
                    "description": "Моя волна"
                  },
                  "extra": {
                    "coverURI": "avatars.yandex.net/get-music-content/12345/abcd.1/%%",
                    "stateType": "music"
                  }
                }
              }
            }
        """.trimIndent()

        val st = YandexGlagolParser.parseStateJson("FF98F029", raw, nowMs = 1_700_000_000_000L)
        assertNotNull(st)
        assertTrue(st!!.isPlaying)
        assertTrue(st.isActive)
        assertEquals("Кукла колдуна", st.trackTitle)
        assertEquals("Король и Шут", st.trackSubtitle)
        assertEquals("https://avatars.yandex.net/get-music-content/12345/abcd.1/400x400", st.coverUrl)
        assertEquals(203.5, st.durationSec, 0.01)
        assertEquals(42.0, st.progressSec, 0.01)
        assertEquals(0.6, st.volume!!, 0.001)
        assertEquals("Моя волна", st.entityTitle)

        val pb = st.toPlaybackState()
        assertEquals("Король и Шут", pb.artistName)
        assertEquals("Кукла колдуна", pb.trackTitle)

        assertEquals("""{"command":"play"}""", YandexGlagolParser.buildCommandPayload("play"))
        assertEquals("""{"command":"next"}""", YandexGlagolParser.buildCommandPayload("next"))
        assertEquals("""{"command":"prev"}""", YandexGlagolParser.buildCommandPayload("prev"))
        assertEquals("""{"command":"setVolume","volume":0.7}""", YandexGlagolParser.buildCommandPayload("setVolume", volume = 0.7))
        assertTrue(YandexGlagolParser.buildCommandPayload("sendText", text = "лайк").contains("\"text\":\"лайк\""))
    }

    @Test
    fun sleepTimerRecord_supportsTvBoxPowerOffAndLegacySpeakerJsonDeserialization() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val tvRec = SpeakerSleepTimerRecord(
            deviceUid = "yandex_stb_1",
            deviceName = "ТВ приставка",
            yandexDeviceId = "d821d6f7-983d-4bba-8800-c9985714bd77",
            yandexExtId = "iot_ir_3894ee25-8ae8-4221-a06a-6a834d7a64d5",
            endAtMs = 2_000_000_000_000L,
            actionType = SpeakerSleepTimerRecord.ACTION_TYPE_POWER_OFF
        )
        val encoded = json.encodeToString(SpeakerSleepTimerRecord.serializer(), tvRec)
        val decoded = json.decodeFromString(SpeakerSleepTimerRecord.serializer(), encoded)
        assertEquals(SpeakerSleepTimerRecord.ACTION_TYPE_POWER_OFF, decoded.actionType)
        assertEquals("ТВ приставка", decoded.deviceName)

        // Legacy persisted speaker timer JSON without actionType defaults cleanly to SPEAKER_STOP
        val legacyJson = """{"deviceUid":"yandex_mini2","deviceName":"Яндекс Мини 2","endAtMs":2000000000000}"""
        val legacyDecoded = json.decodeFromString(SpeakerSleepTimerRecord.serializer(), legacyJson)
        assertEquals(SpeakerSleepTimerRecord.ACTION_TYPE_SPEAKER_STOP, legacyDecoded.actionType)
    }

    @Test
    fun ugoosAdbCryptoAndRemoteBatteryParser_verifiesRsaStructAndUr02BatteryParsing() {
        val kp = AdbCryptoHelper.generateKeyPair()
        val (privB64, pubB64) = AdbCryptoHelper.encodeKeyPair(kp)
        val restored = AdbCryptoHelper.decodeKeyPair(privB64, pubB64)
        assertNotNull(restored)

        val adbPubStruct = AdbCryptoHelper.convertRsaPublicKeyToAdbFormat(restored!!.public as java.security.interfaces.RSAPublicKey)
        assertEquals(524, adbPubStruct.size)
        val bb = java.nio.ByteBuffer.wrap(adbPubStruct).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, bb.int) // RSANUMWORDS for 2048-bit key

        val token = ByteArray(20) { (it + 1).toByte() }
        val sig = AdbCryptoHelper.signAuthToken(restored.private, token)
        assertEquals(256, sig.size)
        // Verify signature round-trips with public key (matches adbd RSA verification)
        val verifier = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        verifier.init(javax.crypto.Cipher.DECRYPT_MODE, restored.public)
        val decrypted = verifier.doFinal(sig)
        assertEquals(35, decrypted.size) // 15-byte SHA-1 DigestInfo prefix + 20-byte token
        assertEquals(0x30.toByte(), decrypted[0])
        assertEquals(0x21.toByte(), decrypted[1])
        assertArrayEquals(token, decrypted.copyOfRange(15, 35))

        // 1) Linux kernel BLE HID battery node (e.g., Ugoos X5M + UR02)
        val hidOut = """
            MODEL:Ugoos X5M Pro
            PS:ac:100:
            PS:hid-aa:bb:cc:dd:ee:ff-battery:85:UR02
        """.trimIndent()
        val parsedHid = UgoosRemoteBatteryParser.parseShellOutput(hidOut, nowSec = 1_797_800_000L)
        assertEquals(85, parsedHid.batteryPercent)
        assertEquals("UR02", parsedHid.remoteName)
        assertEquals("Ugoos X5M Pro", parsedHid.boxModel)
        assertTrue(parsedHid.isConnected)

        // 2) Android dumpsys bluetooth_manager fallback format
        val btDumpOut = """
            MODEL:Ugoos X5M
            Bonded devices:
              AA:BB:CC:DD:EE:FF [LE] UR02
              name=UR02, state=CONNECTED, mBatteryLevel=70
        """.trimIndent()
        val parsedBt = UgoosRemoteBatteryParser.parseShellOutput(btDumpOut, nowSec = 1_797_800_000L)
        assertEquals(70, parsedBt.batteryPercent)
        assertEquals("UR02", parsedBt.remoteName)
        assertTrue(parsedBt.isConnected)

        // 3) Sleeping remote (-1) should NOT return fake battery
        val sleepingOut = """
            MODEL:Ugoos X5M
            name=UR02, state=DISCONNECTED, mBatteryLevel=-1
        """.trimIndent()
        val parsedSleep = UgoosRemoteBatteryParser.parseShellOutput(sleepingOut, nowSec = 1_797_800_000L)
        assertNull(parsedSleep.batteryPercent)
        assertTrue(parsedSleep.note.contains("UR02"))

        // 5) UEVENT format matching Ugoos X5M UR02 (66%)
        val ueventOut = """
            MODEL:Ugoos X5M
            UEVENT|hid-aa:bb:cc:dd:ee:ff-battery|POWER_SUPPLY_CAPACITY=66;POWER_SUPPLY_MODEL_NAME=UR02;
        """.trimIndent()
        val parsedUevent = UgoosRemoteBatteryParser.parseShellOutput(ueventOut, nowSec = 1_797_800_000L)
        assertEquals(66, parsedUevent.batteryPercent)
        assertEquals("UR02", parsedUevent.remoteName)

        // 6) Direct BLE GATT Battery Service helper output (Android 12-14 TV)
        val gattOut = "MODEL:X5M\nGATT_BATT|AA:BB:CC:DD:EE:FF|UR02|66"
        val parsedGatt = UgoosRemoteBatteryParser.parseShellOutput(gattOut, nowSec = 1_797_800_000L)
        assertEquals(66, parsedGatt.batteryPercent)
        assertEquals("UR02", parsedGatt.remoteName)
        assertEquals("X5M", parsedGatt.boxModel)
        assertTrue(parsedGatt.isConnected)
    }

    @Test
    fun eircSpbParser_parsesSauresT1T2MatchesAccountAndBuildsPayload() {
        val readings = com.antigravity.unihome.connectors.EircSpbParser.parseSauresTariffsFromStatus(
            "11271.57 кВт·ч • Т1: 8111.14 • Т2: 3160.43"
        )
        assertNotNull(readings)
        assertEquals(8111, readings!!.t1Int)
        assertEquals(3160, readings.t2Int)

        val accountsJson = """
            [{"id": 991, "alias": "Квартира", "tenancy": {"register": "70000000001"}, "service": {"providerId": 1}}]
        """.trimIndent()
        val accounts = com.antigravity.unihome.connectors.EircSpbParser.parseAccountsJson(accountsJson)
        val matched = com.antigravity.unihome.connectors.EircSpbParser.findAccountByNumber(accounts, "№ 70000000001")
        assertNotNull(matched)
        assertEquals(991, matched!!.id)

        val metersJson = """
            [{
              "id": {"registration": "reg_el_1"},
              "serial": "100000001",
              "subserviceId": 1,
              "indications": [
                {"meterScaleId": 2, "scaleName": "День", "previousReading": 8050},
                {"meterScaleId": 3, "scaleName": "Ночь", "previousReading": 3100}
              ]
            }]
        """.trimIndent()
        val meters = com.antigravity.unihome.connectors.EircSpbParser.parseMetersJson(metersJson)
        val el = com.antigravity.unihome.connectors.EircSpbParser.findElectricityTwoTariffMeter(meters)
        assertNotNull(el)
        val payload = com.antigravity.unihome.connectors.EircSpbParser.buildTwoTariffPayload(el!!, readings)
        assertTrue(payload.isSuccess)
        val txt = payload.getOrThrow().toString()
        assertTrue(txt.contains("8111") && txt.contains("3160"))

        val cal24 = java.util.Calendar.getInstance().apply { set(2026, 11, 24, 10, 0) }
        assertTrue(com.antigravity.unihome.connectors.EircSpbParser.isDueForMonthlySubmit(true, 24, "2026-11", cal24))
        assertFalse(com.antigravity.unihome.connectors.EircSpbParser.isDueForMonthlySubmit(true, 24, "2026-12", cal24))
    }

    @Test
    fun xiaomiMiBeaconParser_decodesE30MiotLockStateBatteryEventsAlarmsAndDoorbell() {
        val mac = "AA:BB:CC:11:22:33"
        val keyHex = "00112233445566778899aabbccddeeff"
        val keyBytes = XiaomiMiBeaconParser.hexToBytes(keyHex)!!
        val macRev = XiaomiMiBeaconParser.parseMacBytes(mac)!!.reversedArray()

        fun buildFrame(plainObj: ByteArray, cnt: Int): ByteArray {
            val header = byteArrayOf(0x58, 0x50, 0xC4.toByte(), 0x48, cnt.toByte())
            val extCnt = byteArrayOf(0x01, 0x02, cnt.toByte())
            val nonce = ByteArray(12)
            System.arraycopy(macRev, 0, nonce, 0, 6)
            System.arraycopy(header, 2, nonce, 6, 3)
            System.arraycopy(extCnt, 0, nonce, 9, 3)
            val (cipher, mic) = XiaomiMiBeaconParser.aes128CcmEncrypt(keyBytes, nonce, byteArrayOf(0x11), plainObj)!!
            return header + macRev + cipher + extCnt + mic
        }

        val stateBatt = byteArrayOf(0x15, 0x4C, 0x01, 0x40, 0x03, 0x50, 0x01, 79)
        val p1 = XiaomiMiBeaconParser.parseServiceData(buildFrame(stateBatt, 1), mac, keyHex)
        assertTrue(p1.decryptedOk)
        assertEquals(18628, p1.productId)
        assertTrue(p1.isAjar)
        assertEquals("Приоткрыта", p1.doorStateText)
        assertEquals(79, p1.batteryPercent)

        val ts = 1797766436L
        val evObj = byteArrayOf(
            0x14, 0x4A, 0x09,
            0x02, 0x02, 0x02,
            (501 and 0xFF).toByte(), ((501 ushr 8) and 0xFF).toByte(),
            (ts and 0xFF).toByte(), ((ts ushr 8) and 0xFF).toByte(), ((ts ushr 16) and 0xFF).toByte(), ((ts ushr 24) and 0xFF).toByte()
        )
        val p2 = XiaomiMiBeaconParser.parseServiceData(buildFrame(evObj, 2), mac, keyHex)
        assertEquals(501, p2.keyId)
        assertEquals("Отпечаток пальца", p2.methodLabel)
        assertEquals(ts, p2.eventTimestampSec)
        assertEquals("Открыт", p2.lockStateText)

        val alarmObj = byteArrayOf(
            0x07, 0x4A, 0x05,
            (ts and 0xFF).toByte(), ((ts ushr 8) and 0xFF).toByte(), ((ts ushr 16) and 0xFF).toByte(), ((ts ushr 24) and 0xFF).toByte(),
            0x03
        )
        val p3 = XiaomiMiBeaconParser.parseServiceData(buildFrame(alarmObj, 3), mac, keyHex)
        assertEquals(3, p3.alarmCode)
        assertTrue(p3.alarmText?.contains("отпечаток") == true)

        val bellObj = byteArrayOf(
            0x06, 0x56, 0x04,
            (ts and 0xFF).toByte(), ((ts ushr 8) and 0xFF).toByte(), ((ts ushr 16) and 0xFF).toByte(), ((ts ushr 24) and 0xFF).toByte()
        )
        val p4 = XiaomiMiBeaconParser.parseServiceData(buildFrame(bellObj, 4), mac, keyHex)
        assertEquals(ts, p4.doorbellTimestampSec)
    }

    @Test
    fun bleLockGatewayParser_normalizesUrlParsesSnapshotAndMergesLiveEntriesIntoDoorLock() {
        assertEquals("http://192.168.1.50:8788", com.antigravity.unihome.connectors.BleLockGatewayParser.normalizeBaseUrl("192.168.1.50"))
        assertEquals("http://192.168.1.50:9000", com.antigravity.unihome.connectors.BleLockGatewayParser.normalizeBaseUrl("http://192.168.1.50:9000/"))

        val json = """
            {
              "ok": true,
              "configured": true,
              "scannerActive": true,
              "batteryPercent": 88,
              "lockState": "Закрыт",
              "packetsFromLock": 12,
              "activeAlarm": "Дверь неплотно закрыта",
              "lastSeenSec": 1797766500,
              "recentOutdoorEntries": [
                {"personName": "Владелец", "methodLabel": "Отпечаток пальца", "timestampSec": 1797766500, "keyId": 501}
              ]
            }
        """.trimIndent()
        val snap = com.antigravity.unihome.connectors.BleLockGatewayParser.parseStatus(json)
        assertNotNull(snap)
        assertTrue(snap!!.configured)
        assertEquals(88, snap.batteryPercent)

        val baseLock = UnifiedDevice(
            uid = "xiaomi_lock_1",
            name = "Smart Door Lock E30",
            home = HomeLocation.DEFAULT,
            room = "Коридор",
            category = DeviceCategory.DOOR_LOCK,
            primarySource = Ecosystem.MI_HOME,
            recentLockEntries = listOf(
                LockEntryEvent("Владелец", "Отпечаток пальца", 1797766450L, 501), // same burst (<120s)
                LockEntryEvent("Гость", "Пароль", 1797760000L, 502)
            )
        )
        val merged = com.antigravity.unihome.connectors.BleLockGatewayParser.mergeGatewayIntoLockDevice(baseLock, snap)
        assertTrue(merged.isOnline)
        assertEquals(88, merged.battery)
        assertEquals("Дверь неплотно закрыта", merged.faultMessage)
        assertEquals(2, merged.recentLockEntries.size)
        assertEquals(1797766500L, merged.recentLockEntries[0].timestampSec)
        assertEquals("Гость", merged.recentLockEntries[1].personName)
    }

    @Test
    fun miBeaconParser_decryptsHasCap1ByteIoAndDualKeyFallback() {
        val mac = "AA:BB:CC:DD:EE:FF"
        val macBytes = XiaomiMiBeaconParser.parseMacBytes(mac)!!
        val macRev = macBytes.reversedArray()
        val wrongKeyHex = "00112233445566778899aabbccddeeff"
        val realKeyHex = "fedcba98765432100123456789abcdef"
        val realKey = XiaomiMiBeaconParser.hexToBytes(realKeyHex)!!
        val ts = 1798312800L
        // E30 0x4A14 event: pos=2 (outdoor), method=2 (fingerprint), action=2 (unlock), keyId=501 (0x01F5), ts LE
        val obj = byteArrayOf(
            0x14, 0x4A, 0x09,
            0x02, 0x02, 0x02,
            0xF5.toByte(), 0x01,
            (ts and 0xFF).toByte(),
            ((ts ushr 8) and 0xFF).toByte(),
            ((ts ushr 16) and 0xFF).toByte(),
            ((ts ushr 24) and 0xFF).toByte()
        )
        // frameCtrl = 0x5578: ver=5, hasObj=1, hasCap=1, hasMac=1, isEncrypted=1
        val header = byteArrayOf(0x78, 0x55, 0xC4.toByte(), 0x48, 0x09)
        val capAndIo = byteArrayOf(0x20, 0x00) // hasCap bit 0x20 set -> 1-byte IO cap
        val extCnt = byteArrayOf(0x11, 0x22, 0x33)
        val nonce = macRev + byteArrayOf(0xC4.toByte(), 0x48, 0x09) + extCnt
        val (ct, mic) = XiaomiMiBeaconParser.aes128CcmEncrypt(realKey, nonce, byteArrayOf(0x11), obj)!!
        val frame = header + macRev + capAndIo + ct + extCnt + mic

        val parsed = XiaomiMiBeaconParser.parseServiceData(
            serviceData = frame,
            deviceMac = mac,
            beaconKeyHex = wrongKeyHex,
            altBeaconKeyHex = realKeyHex
        )
        assertTrue(parsed.isEncrypted)
        assertTrue(parsed.decryptedOk)
        assertEquals(501, parsed.keyId)
        assertEquals(2, parsed.methodCode)
        assertEquals(2, parsed.actionCode)
        assertEquals("Отпечаток пальца", parsed.methodLabel)
        assertEquals(ts, parsed.eventTimestampSec)
    }

    @Test
    fun deviceMerger_deduplicatesShortNamedTvBoxesLikeX5M() {
        val yandexBox = UnifiedDevice(
            uid = "yandex_x5m",
            name = "X5M",
            home = HomeLocation("Наш дом"),
            room = "Главная спальня",
            category = DeviceCategory.TV,
            primarySource = Ecosystem.YANDEX,
            linkedSources = listOf(DeviceSourceBinding(Ecosystem.YANDEX, "ya_1", "X5M")),
            isOnline = true
        )
        val castBox = UnifiedDevice(
            uid = "gh_cast_box",
            name = "X5M",
            home = HomeLocation("Наш дом"),
            room = "Главная спальня",
            category = DeviceCategory.TV,
            primarySource = Ecosystem.GOOGLE_HOME,
            linkedSources = listOf(
                DeviceSourceBinding(
                    Ecosystem.GOOGLE_HOME,
                    "cast_box",
                    "X5M",
                    extraParams = mapOf("ip" to "192.168.1.50")
                )
            ),
            isOnline = true
        )
        val merged = DeviceMerger.deduplicate(listOf(yandexBox, castBox))
        assertEquals(1, merged.size)
        assertEquals(2, merged.first().linkedSources.size)
    }
}
