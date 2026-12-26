package com.antigravity.unihome.data

import com.antigravity.unihome.connectors.TuyaSharingSession
import com.antigravity.unihome.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class FamilyProfilePayload(
    val formatVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    // Yandex IoT
    val yandexToken: String = "",
    // Tuya Smart (Sharing QR + OpenAPI)
    val tuyaSharingSession: TuyaSharingSession? = null,
    val tuyaUserCode: String = "",
    val tuyaAccessId: String = "",
    val tuyaAccessSecret: String = "",
    val tuyaUid: String = "",
    val tuyaRegion: String = "eu",
    // Xiaomi Mi Home (vevs multi-region)
    val xiaomiUsername: String = "",
    val xiaomiPassword: String = "",
    val xiaomiServer: String = "ru",
    val xiaomiUserId: String = "",
    val xiaomiServiceToken: String = "",
    val xiaomiSsecurity: String = "",
    val xiaomiPassToken: String = "",
    val xiaomiDeviceId: String = "",
    val xiaomiRegions: List<String> = listOf("ru", "cn", "de"),
    // Midea SmartHome (includes cached session token to avoid re-login push spam!)
    val mideaEmail: String = "",
    val mideaPassword: String = "",
    val mideaRegion: String = "eu",
    val mideaAccessToken: String = "",
    val mideaUid: String = "",
    val mideaProxyUrl: String = "",
    // SAURES Smart Meters
    val sauresEmail: String = "",
    val sauresPassword: String = "",
    val sauresSid: String = "",
    // Cameras, layout, favorites, hidden devices & custom scenarios
    val cameras: List<CameraConfig> = emptyList(),
    val placements: Map<String, DevicePlacementOverride> = emptyMap(),
    val customRooms: Map<String, List<String>> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val hiddenDeviceIds: Set<String> = emptySet(),
    val customScenarios: List<SmartScenario> = emptyList(),
    val deduplicationEnabled: Boolean = true,
    // Private GitHub updater settings
    val githubUpdateRepo: String = "",
    val githubUpdateToken: String = "",
    val autoUpdateEnabled: Boolean = true,
    // Local LAN BLE Lock Gateway
    val bleGatewayUrl: String = "",
    val bleGatewayToken: String = ""
)

/**
 * Pure JVM-testable AES-256-GCM + PBKDF2-HMAC-SHA256 family profile vault.
 * Lets the home owner export ALL 6 ecosystem authorizations, cameras, rooms, placements,
 * and private GitHub update config into a single PIN-protected `.unihome` file or text token
 * for 1-tap onboarding on every family member's smartphone — without ever storing secrets in Git.
 */
object FamilyProfileManager {
    private const val PREFIX = "UNIHOME1:"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val PBKDF2_ITERATIONS = 100_000
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encrypt(payload: FamilyProfilePayload, pin: String): String {
        val cleanPin = pin.trim()
        require(cleanPin.length >= 4) { "Семейный PIN должен содержать минимум 4 символа" }

        val random = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val key = deriveAesKey(cleanPin, salt)

        val plainBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plainBytes)

        val combined = ByteArray(SALT_LEN + IV_LEN + cipherBytes.size)
        System.arraycopy(salt, 0, combined, 0, SALT_LEN)
        System.arraycopy(iv, 0, combined, SALT_LEN, IV_LEN)
        System.arraycopy(cipherBytes, 0, combined, SALT_LEN + IV_LEN, cipherBytes.size)

        return PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    fun decrypt(rawBlob: String, pin: String): FamilyProfilePayload {
        val cleanPin = pin.trim()
        require(cleanPin.length >= 4) { "Введите семейный PIN (минимум 4 символа)" }

        val trimmed = rawBlob.trim()
        val body = if (trimmed.startsWith(PREFIX)) trimmed.removePrefix(PREFIX).trim() else trimmed
        val combined = runCatching { Base64.getDecoder().decode(body) }
            .getOrElse { throw IllegalArgumentException("Неверный формат файла профиля UniHome") }
        require(combined.size > SALT_LEN + IV_LEN + 16) { "Файл профиля повреждён или неполный" }

        val salt = combined.copyOfRange(0, SALT_LEN)
        val iv = combined.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val cipherBytes = combined.copyOfRange(SALT_LEN + IV_LEN, combined.size)

        val key = deriveAesKey(cleanPin, salt)
        val plainBytes = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(cipherBytes)
        }.getOrElse {
            throw IllegalStateException("Неверный семейный PIN-код или повреждённый профиль")
        }

        return json.decodeFromString(String(plainBytes, Charsets.UTF_8))
    }

    fun exportFromPrefs(prefs: SecurePrefs, pin: String): String {
        val payload = FamilyProfilePayload(
            yandexToken = prefs.yandexToken,
            tuyaSharingSession = prefs.getTuyaSharingSession(),
            tuyaUserCode = prefs.tuyaUserCode,
            tuyaAccessId = prefs.tuyaAccessId,
            tuyaAccessSecret = prefs.tuyaAccessSecret,
            tuyaUid = prefs.tuyaUid,
            tuyaRegion = prefs.tuyaRegion,
            xiaomiUsername = prefs.xiaomiUsername,
            xiaomiPassword = prefs.xiaomiPassword,
            xiaomiServer = prefs.xiaomiServer,
            xiaomiUserId = prefs.xiaomiUserId,
            xiaomiServiceToken = prefs.xiaomiServiceToken,
            xiaomiSsecurity = prefs.xiaomiSsecurity,
            xiaomiPassToken = prefs.xiaomiPassToken,
            xiaomiDeviceId = prefs.xiaomiDeviceId,
            xiaomiRegions = prefs.getXiaomiRegions(),
            mideaEmail = prefs.mideaEmail,
            mideaPassword = prefs.mideaPassword,
            mideaRegion = prefs.mideaRegion,
            mideaAccessToken = prefs.mideaAccessToken,
            mideaUid = prefs.mideaUid,
            mideaProxyUrl = prefs.mideaProxyUrl,
            sauresEmail = prefs.sauresEmail,
            sauresPassword = prefs.sauresPassword,
            sauresSid = prefs.sauresSid,
            cameras = prefs.getCameras(),
            placements = prefs.getPlacementOverrides(),
            customRooms = prefs.getCustomRooms(),
            favorites = prefs.getFavorites(),
            hiddenDeviceIds = prefs.getHiddenDeviceIds(),
            customScenarios = prefs.getCustomScenarios(),
            deduplicationEnabled = prefs.deduplicationEnabled,
            githubUpdateRepo = prefs.githubUpdateRepo,
            githubUpdateToken = prefs.githubUpdateToken,
            autoUpdateEnabled = prefs.autoUpdateEnabled,
            bleGatewayUrl = prefs.bleGatewayUrl,
            bleGatewayToken = prefs.bleGatewayToken
        )
        return encrypt(payload, pin)
    }

    fun importIntoPrefs(prefs: SecurePrefs, rawBlob: String, pin: String): Int {
        val p = decrypt(rawBlob, pin)
        var restoredAccounts = 0

        if (p.yandexToken.isNotBlank()) {
            prefs.yandexToken = p.yandexToken
            restoredAccounts++
        }
        if (p.tuyaSharingSession != null && p.tuyaSharingSession.isValid) {
            prefs.saveTuyaSharingSession(p.tuyaSharingSession)
            restoredAccounts++
        }
        if (p.tuyaUserCode.isNotBlank()) prefs.tuyaUserCode = p.tuyaUserCode
        if (p.tuyaAccessId.isNotBlank()) prefs.tuyaAccessId = p.tuyaAccessId
        if (p.tuyaAccessSecret.isNotBlank()) prefs.tuyaAccessSecret = p.tuyaAccessSecret
        if (p.tuyaUid.isNotBlank()) prefs.tuyaUid = p.tuyaUid
        if (p.tuyaRegion.isNotBlank()) prefs.tuyaRegion = p.tuyaRegion

        if (p.xiaomiServiceToken.isNotBlank() || p.xiaomiPassToken.isNotBlank()) {
            prefs.xiaomiUsername = p.xiaomiUsername
            prefs.xiaomiPassword = p.xiaomiPassword
            prefs.xiaomiServer = p.xiaomiServer
            prefs.xiaomiUserId = p.xiaomiUserId
            prefs.xiaomiServiceToken = p.xiaomiServiceToken
            prefs.xiaomiSsecurity = p.xiaomiSsecurity
            prefs.xiaomiPassToken = p.xiaomiPassToken
            if (p.xiaomiDeviceId.isNotBlank()) prefs.xiaomiDeviceId = p.xiaomiDeviceId
            if (p.xiaomiRegions.isNotEmpty()) prefs.saveXiaomiRegions(p.xiaomiRegions)
            restoredAccounts++
        }

        if (p.mideaEmail.isNotBlank() && p.mideaPassword.isNotBlank()) {
            prefs.mideaEmail = p.mideaEmail
            prefs.mideaPassword = p.mideaPassword
            prefs.mideaRegion = p.mideaRegion
            prefs.mideaAccessToken = p.mideaAccessToken
            prefs.mideaUid = p.mideaUid
            prefs.mideaProxyUrl = p.mideaProxyUrl
            restoredAccounts++
        }

        if (p.sauresEmail.isNotBlank() && p.sauresPassword.isNotBlank()) {
            prefs.sauresEmail = p.sauresEmail
            prefs.sauresPassword = p.sauresPassword
            prefs.sauresSid = p.sauresSid
            restoredAccounts++
        }

        if (p.cameras.isNotEmpty()) prefs.saveCameras(p.cameras)
        if (p.placements.isNotEmpty()) prefs.savePlacementOverrides(p.placements)
        if (p.customRooms.isNotEmpty()) prefs.saveCustomRooms(p.customRooms)
        if (p.favorites.isNotEmpty()) prefs.saveFavorites(p.favorites)
        if (p.hiddenDeviceIds.isNotEmpty()) prefs.saveHiddenDeviceIds(p.hiddenDeviceIds)
        if (p.customScenarios.isNotEmpty()) prefs.saveCustomScenarios(p.customScenarios)
        prefs.deduplicationEnabled = p.deduplicationEnabled

        if (p.githubUpdateRepo.isNotBlank()) prefs.githubUpdateRepo = p.githubUpdateRepo
        if (p.githubUpdateToken.isNotBlank()) prefs.githubUpdateToken = p.githubUpdateToken
        prefs.autoUpdateEnabled = p.autoUpdateEnabled
        if (p.bleGatewayUrl.isNotBlank()) prefs.bleGatewayUrl = p.bleGatewayUrl
        if (p.bleGatewayToken.isNotBlank()) prefs.bleGatewayToken = p.bleGatewayToken

        return restoredAccounts
    }

    private fun deriveAesKey(pin: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = skf.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }
}
