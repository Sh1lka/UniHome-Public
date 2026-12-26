package com.antigravity.unihome.connectors

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class BleSmartDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val isXiaomiBeacon: Boolean
)

data class MiBeaconTelemetry(
    val productId: Int = 0,
    val macFromFrame: String? = null,
    val isEncrypted: Boolean = false,
    val decryptedOk: Boolean = false,
    val batteryPercent: Int? = null,
    val doorStateText: String? = null,
    val lockStateText: String? = null,
    val keyId: Int? = null,
    val methodCode: Int? = null,
    val methodLabel: String? = null,
    val actionCode: Int? = null,
    val positionCode: Int? = null,
    val eventTimestampSec: Long? = null,
    val alarmCode: Int? = null,
    val alarmText: String? = null,
    val doorbellTimestampSec: Long? = null,
    val isAjar: Boolean = false
)

data class BleLockSyncResult(
    val mac: String,
    val rssi: Int,
    val connectedOverGatt: Boolean,
    val batteryPercent: Int?,
    val doorStateText: String?,
    val lockStateText: String?,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Pure JVM RFC 3610 AES-128-CCM decryptor + Xiaomi MiBeacon (0xFE95) v4/v5 packet parser.
 * Zero external crypto dependencies (uses standard AES/ECB/NoPadding available on all JVM/Android).
 */
object XiaomiMiBeaconParser {
    private val AAD_MIBEACON = byteArrayOf(0x11)

    fun parseServiceData(
        serviceData: ByteArray,
        deviceMac: String,
        beaconKeyHex: String?,
        altBeaconKeyHex: String? = null
    ): MiBeaconTelemetry {
        if (serviceData.size < 5) return MiBeaconTelemetry()

        val frameCtrl = (serviceData[0].toInt() and 0xFF) or ((serviceData[1].toInt() and 0xFF) shl 8)
        val isEncrypted = (frameCtrl and 0x0008) != 0
        val hasMac = (frameCtrl and 0x0010) != 0
        val hasCap = (frameCtrl and 0x0020) != 0
        val hasObj = (frameCtrl and 0x0040) != 0
        val hasMesh = (frameCtrl and 0x0080) != 0
        val version = (frameCtrl ushr 12) and 0x0F
        val productId = (serviceData[2].toInt() and 0xFF) or ((serviceData[3].toInt() and 0xFF) shl 8)

        var offset = 5
        var macBytes = parseMacBytes(deviceMac)
        var macFromFrame: String? = null

        if (hasMac) {
            if (serviceData.size < offset + 6) return MiBeaconTelemetry(productId = productId, isEncrypted = isEncrypted)
            val revMac = serviceData.copyOfRange(offset, offset + 6)
            macBytes = revMac.reversedArray()
            macFromFrame = macBytes.joinToString(":") { "%02X".format(it) }
            offset += 6
        }

        var capByte = -1
        if (hasCap) {
            if (serviceData.size < offset + 1) return MiBeaconTelemetry(productId, macFromFrame, isEncrypted)
            capByte = serviceData[offset].toInt() and 0xFF
            offset += 1
            if ((capByte and 0x20) != 0) {
                offset += 1 // IO capability is 1 byte (per Bluetooth-Devices/xiaomi-ble & ble_monitor)
            }
        }

        if (!hasObj || offset >= serviceData.size) {
            return MiBeaconTelemetry(productId = productId, macFromFrame = macFromFrame, isEncrypted = isEncrypted)
        }

        var objPayload: ByteArray? = null
        var decryptedOk = false
        if (isEncrypted) {
            if (version < 4 || macBytes == null || serviceData.size < offset + 8) {
                return MiBeaconTelemetry(productId = productId, macFromFrame = macFromFrame, isEncrypted = true)
            }
            val keysToTry = buildList {
                beaconKeyHex?.trim()?.takeIf { it.length == 32 }?.let { add(it) }
                altBeaconKeyHex?.trim()?.takeIf { k ->
                    k.length == 32 && none { it.equals(k, ignoreCase = true) }
                }?.let { add(it) }
            }
            if (keysToTry.isEmpty()) {
                return MiBeaconTelemetry(productId = productId, macFromFrame = macFromFrame, isEncrypted = true)
            }

            val offsetCandidates = when {
                hasCap && (capByte and 0x20) != 0 -> intArrayOf(offset, offset + 1, offset - 1)
                hasCap -> intArrayOf(offset, offset + 1)
                else -> intArrayOf(offset)
            }
            val endCandidates = if (hasMesh) {
                intArrayOf(serviceData.size, serviceData.size - 2)
            } else {
                intArrayOf(serviceData.size)
            }
            val macRev = macBytes.reversedArray()

            outer@ for (keyHex in keysToTry) {
                val keyBytes = hexToBytes(keyHex) ?: continue
                if (keyBytes.size != 16) continue
                for (endPos in endCandidates) {
                    if (endPos < 10) continue
                    val nonce = ByteArray(12)
                    System.arraycopy(macRev, 0, nonce, 0, 6)
                    System.arraycopy(serviceData, 2, nonce, 6, 3)
                    System.arraycopy(serviceData, endPos - 7, nonce, 9, 3)
                    val mic = serviceData.copyOfRange(endPos - 4, endPos)
                    for (off in offsetCandidates) {
                        if (off < 5 || off >= endPos - 7) continue
                        val ciphertext = serviceData.copyOfRange(off, endPos - 7)
                        if (ciphertext.isEmpty()) continue
                        val plain = aes128CcmDecrypt(keyBytes, nonce, AAD_MIBEACON, ciphertext, mic)
                        if (plain != null) {
                            objPayload = plain
                            decryptedOk = true
                            break@outer
                        }
                    }
                }
            }
            if (objPayload == null) {
                return MiBeaconTelemetry(productId = productId, macFromFrame = macFromFrame, isEncrypted = true)
            }
        } else {
            objPayload = serviceData.copyOfRange(offset, serviceData.size)
            decryptedOk = true
        }

        var battery: Int? = null
        var doorState: String? = null
        var lockState: String? = null
        var keyId: Int? = null
        var methodCode: Int? = null
        var methodLabel: String? = null
        var actionCode: Int? = null
        var positionCode: Int? = null
        var eventTimestampSec: Long? = null
        var alarmCode: Int? = null
        var alarmText: String? = null
        var doorbellTimestampSec: Long? = null
        var isAjar = false

        var idx = 0
        while (idx + 3 <= objPayload.size) {
            val objId = (objPayload[idx].toInt() and 0xFF) or ((objPayload[idx + 1].toInt() and 0xFF) shl 8)
            val objLen = objPayload[idx + 2].toInt() and 0xFF
            idx += 3
            if (idx + objLen > objPayload.size) break
            val v = objPayload.copyOfRange(idx, idx + objLen)
            idx += objLen

            when (objId) {
                0x100A, 0x4803, 0x5003 -> { // Battery percentage (0..100), incl. E30 0x5003 (4.p.1003)
                    if (v.isNotEmpty()) {
                        val b = v[0].toInt() and 0xFF
                        if (b in 0..100) battery = b
                    }
                }
                0x4C15 -> { // E30 Door/Lock state (3.p.1021)
                    if (v.isNotEmpty()) {
                        val s = v[0].toInt() and 0xFF
                        when {
                            (s and 0x40) != 0 -> {
                                lockState = "Не закрыта"
                                doorState = "Приоткрыта"
                                isAjar = true
                            }
                            (s and 0x20) != 0 -> {
                                lockState = "Открыт"
                                doorState = "Открыт"
                                isAjar = false
                            }
                            (s and 0x10) != 0 -> {
                                lockState = "Закрыт"
                                doorState = "Дверь закрыта"
                                isAjar = false
                            }
                            s == 0 -> {
                                lockState = "Открыт"
                                doorState = "Дверь открыта"
                                isAjar = false
                            }
                            s == 1 -> {
                                lockState = "Закрыт"
                                doorState = "Дверь закрыта"
                                isAjar = false
                            }
                            s == 2 -> {
                                lockState = "Не закрыта"
                                doorState = "Приоткрыта"
                                isAjar = true
                            }
                        }
                    }
                }
                0x4A14 -> { // E30 Lock Event (2.e.1020) — 9 bytes
                    if (v.size >= 9) {
                        positionCode = v[0].toInt() and 0xFF
                        methodCode = v[1].toInt() and 0xFF
                        methodLabel = mapE30Method(methodCode!!)
                        actionCode = v[2].toInt() and 0xFF
                        keyId = (v[3].toInt() and 0xFF) or ((v[4].toInt() and 0xFF) shl 8)
                        val ts = ((v[5].toLong() and 0xFFL)) or
                            ((v[6].toLong() and 0xFFL) shl 8) or
                            ((v[7].toLong() and 0xFFL) shl 16) or
                            ((v[8].toLong() and 0xFFL) shl 24)
                        if (ts > 1_500_000_000L) eventTimestampSec = ts
                        lockState = when (actionCode) {
                            1, 3 -> {
                                isAjar = false
                                "Закрыт"
                            }
                            2 -> "Открыт"
                            8 -> "Режим «Вне дома»"
                            else -> lockState
                        }
                        if (methodCode == 12) {
                            alarmCode = 12
                            alarmText = "ТРЕВОГА: открытие под принуждением!"
                        }
                    }
                }
                0x4A07 -> { // E30 Exception / Alarm (2.e.1007) — 5 bytes
                    if (v.size >= 5) {
                        val ts = ((v[0].toLong() and 0xFFL)) or
                            ((v[1].toLong() and 0xFFL) shl 8) or
                            ((v[2].toLong() and 0xFFL) shl 16) or
                            ((v[3].toLong() and 0xFFL) shl 24)
                        if (ts > 1_500_000_000L) eventTimestampSec = ts
                        alarmCode = v[4].toInt() and 0xFF
                        alarmText = mapE30Alarm(alarmCode!!)
                        if (alarmCode == 23 || alarmCode == 24) {
                            isAjar = true
                            doorState = "Приоткрыта"
                        }
                    }
                }
                0x5606 -> { // E30 Doorbell (5.e.1006) — 4 bytes
                    if (v.size >= 4) {
                        val ts = ((v[0].toLong() and 0xFFL)) or
                            ((v[1].toLong() and 0xFFL) shl 8) or
                            ((v[2].toLong() and 0xFFL) shl 16) or
                            ((v[3].toLong() and 0xFFL) shl 24)
                        if (ts > 1_500_000_000L) doorbellTimestampSec = ts
                    }
                }
                0x100E -> { // Lock state
                    if (v.isNotEmpty()) {
                        lockState = when (v[0].toInt() and 0xFF) {
                            0x00 -> "Открыт"
                            0x01 -> "Закрыт"
                            0x02 -> "Ночная защёлка"
                            else -> "Закрыт"
                        }
                    }
                }
                0x0007, 0x4815 -> { // Door sensor / MIoT lock door-state (3.1021)
                    if (v.isNotEmpty()) {
                        doorState = when (v[0].toInt() and 0xFF) {
                            0 -> "Дверь открыта"
                            1 -> "Дверь закрыта"
                            2 -> {
                                isAjar = true
                                "Дверь не закрыта"
                            }
                            3 -> "Стук в дверь"
                            4 -> {
                                alarmText = "Тревога взлома двери"
                                "Тревога взлома"
                            }
                            5 -> {
                                isAjar = true
                                "Оставлена открытой"
                            }
                            else -> null
                        }
                    }
                }
                0x000B -> { // Lock action event (action = low nibble, method = high nibble)
                    if (v.isNotEmpty()) {
                        val action = v[0].toInt() and 0x0F
                        lockState = when (action) {
                            0 -> "Открыт снаружи"
                            1 -> "Закрыт"
                            2 -> "Ночная защёлка ВКЛ"
                            3 -> "Ночная защёлка ВЫКЛ"
                            4 -> "Открыт изнутри"
                            5 -> "Закрыт изнутри"
                            6 -> "Детский замок ВКЛ"
                            7 -> "Детский замок ВЫКЛ"
                            else -> lockState
                        }
                    }
                }
            }
        }

        return MiBeaconTelemetry(
            productId = productId,
            macFromFrame = macFromFrame,
            isEncrypted = isEncrypted,
            decryptedOk = decryptedOk,
            batteryPercent = battery,
            doorStateText = doorState,
            lockStateText = lockState,
            keyId = keyId,
            methodCode = methodCode,
            methodLabel = methodLabel,
            actionCode = actionCode,
            positionCode = positionCode,
            eventTimestampSec = eventTimestampSec,
            alarmCode = alarmCode,
            alarmText = alarmText,
            doorbellTimestampSec = doorbellTimestampSec,
            isAjar = isAjar
        )
    }

    fun mapE30Method(code: Int): String = when (code) {
        1 -> "Телефон (Bluetooth)"
        2 -> "Отпечаток пальца"
        3 -> "Пароль"
        4 -> "NFC"
        5 -> "Лицо"
        8 -> "Механический ключ"
        9 -> "Одноразовый пароль"
        10 -> "Периодический пароль"
        11 -> "HomeKit"
        12 -> "Под принуждением (ТРЕВОГА!)"
        13 -> "Двойная проверка"
        14 -> "Вертушка изнутри"
        15 -> "Вручную"
        16 -> "Автозапирание"
        20 -> "Пользователь"
        else -> "Метод #$code"
    }

    fun mapE30Alarm(code: Int): String = when (code) {
        1 -> "Много неудачных попыток открытия"
        2 -> "Многократный неверный пароль"
        3 -> "Многократный неверный отпечаток"
        4 -> "Многократный неверный NFC"
        8 -> "Неверный механический ключ"
        9 -> "Попытка взлома / повреждение замка"
        10 -> "Не удалось запереть замок"
        11 -> "Открытие изнутри в режиме охраны"
        12 -> "Сброс настроек замка"
        13 -> "Посторонний предмет в замке"
        14 -> "Ключ не вынут из замка"
        19 -> "Низкий заряд батареи (<10%)"
        20 -> "Критический заряд батареи (<5%)"
        23 -> "Дверь оставлена открытой"
        24 -> "Дверь неплотно закрыта"
        25 -> "Силовое вскрытие двери"
        else -> "Тревога замка (код $code)"
    }

    /**
     * RFC 3610 AES-128-CCM decryption with 12-byte nonce (L=3) and 4-byte MIC tag (M=4).
     * Returns null if authentication tag (MIC) fails verification.
     */
    fun aes128CcmDecrypt(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertext: ByteArray,
        mic: ByteArray
    ): ByteArray? {
        if (key.size != 16 || nonce.size != 12 || mic.size != 4) return null
        return runCatching {
            val ecb = Cipher.getInstance("AES/ECB/NoPadding")
            ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))

            val q = 3 // L = 15 - 12 = 3
            val m = mic.size // 4

            // Counter block A_0 for tag mask S_0
            val aBlock = ByteArray(16)
            aBlock[0] = (q - 1).toByte()
            System.arraycopy(nonce, 0, aBlock, 1, 12)
            val s0 = ecb.doFinal(aBlock)

            // Decrypt ciphertext using CTR mode starting at counter = 1
            val plaintext = ByteArray(ciphertext.size)
            var counter = 1
            var pos = 0
            while (pos < ciphertext.size) {
                aBlock[13] = ((counter ushr 16) and 0xFF).toByte()
                aBlock[14] = ((counter ushr 8) and 0xFF).toByte()
                aBlock[15] = (counter and 0xFF).toByte()
                val keystream = ecb.doFinal(aBlock)
                val chunk = minOf(16, ciphertext.size - pos)
                for (j in 0 until chunk) {
                    plaintext[pos + j] = (ciphertext[pos + j].toInt() xor keystream[j].toInt()).toByte()
                }
                pos += chunk
                counter++
            }

            // Compute CBC-MAC over B_0 || B_aad || padded(plaintext)
            val b0 = ByteArray(16)
            val aadFlag = if (aad.isNotEmpty()) 0x40 else 0x00
            b0[0] = (aadFlag or (((m - 2) / 2) shl 3) or (q - 1)).toByte()
            System.arraycopy(nonce, 0, b0, 1, 12)
            val len = plaintext.size
            b0[13] = ((len ushr 16) and 0xFF).toByte()
            b0[14] = ((len ushr 8) and 0xFF).toByte()
            b0[15] = (len and 0xFF).toByte()

            var x = ecb.doFinal(b0)

            if (aad.isNotEmpty()) {
                val aadBuf = ByteArray(((2 + aad.size + 15) / 16) * 16)
                aadBuf[0] = ((aad.size ushr 8) and 0xFF).toByte()
                aadBuf[1] = (aad.size and 0xFF).toByte()
                System.arraycopy(aad, 0, aadBuf, 2, aad.size)
                var p = 0
                while (p < aadBuf.size) {
                    for (j in 0 until 16) x[j] = (x[j].toInt() xor aadBuf[p + j].toInt()).toByte()
                    x = ecb.doFinal(x)
                    p += 16
                }
            }

            if (plaintext.isNotEmpty()) {
                val msgBuf = ByteArray(((plaintext.size + 15) / 16) * 16)
                System.arraycopy(plaintext, 0, msgBuf, 0, plaintext.size)
                var p = 0
                while (p < msgBuf.size) {
                    for (j in 0 until 16) x[j] = (x[j].toInt() xor msgBuf[p + j].toInt()).toByte()
                    x = ecb.doFinal(x)
                    p += 16
                }
            }

            // Verify 4-byte MIC tag: T = X[0..3] XOR S_0[0..3]
            for (j in 0 until m) {
                val expected = (x[j].toInt() xor s0[j].toInt()).toByte()
                if (expected != mic[j]) return null
            }
            plaintext
        }.getOrNull()
    }

    fun aes128CcmEncrypt(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray
    ): Pair<ByteArray, ByteArray>? {
        if (key.size != 16 || nonce.size != 12) return null
        return runCatching {
            val ecb = Cipher.getInstance("AES/ECB/NoPadding")
            ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            val q = 3
            val m = 4

            val b0 = ByteArray(16)
            val aadFlag = if (aad.isNotEmpty()) 0x40 else 0x00
            b0[0] = (aadFlag or (((m - 2) / 2) shl 3) or (q - 1)).toByte()
            System.arraycopy(nonce, 0, b0, 1, 12)
            val len = plaintext.size
            b0[13] = ((len ushr 16) and 0xFF).toByte()
            b0[14] = ((len ushr 8) and 0xFF).toByte()
            b0[15] = (len and 0xFF).toByte()

            var x = ecb.doFinal(b0)
            if (aad.isNotEmpty()) {
                val aadBuf = ByteArray(((2 + aad.size + 15) / 16) * 16)
                aadBuf[0] = ((aad.size ushr 8) and 0xFF).toByte()
                aadBuf[1] = (aad.size and 0xFF).toByte()
                System.arraycopy(aad, 0, aadBuf, 2, aad.size)
                var p = 0
                while (p < aadBuf.size) {
                    for (j in 0 until 16) x[j] = (x[j].toInt() xor aadBuf[p + j].toInt()).toByte()
                    x = ecb.doFinal(x)
                    p += 16
                }
            }
            if (plaintext.isNotEmpty()) {
                val msgBuf = ByteArray(((plaintext.size + 15) / 16) * 16)
                System.arraycopy(plaintext, 0, msgBuf, 0, plaintext.size)
                var p = 0
                while (p < msgBuf.size) {
                    for (j in 0 until 16) x[j] = (x[j].toInt() xor msgBuf[p + j].toInt()).toByte()
                    x = ecb.doFinal(x)
                    p += 16
                }
            }

            val aBlock = ByteArray(16)
            aBlock[0] = (q - 1).toByte()
            System.arraycopy(nonce, 0, aBlock, 1, 12)
            val s0 = ecb.doFinal(aBlock)
            val mic = ByteArray(m) { j -> (x[j].toInt() xor s0[j].toInt()).toByte() }

            val ciphertext = ByteArray(plaintext.size)
            var counter = 1
            var pos = 0
            while (pos < plaintext.size) {
                aBlock[13] = ((counter ushr 16) and 0xFF).toByte()
                aBlock[14] = ((counter ushr 8) and 0xFF).toByte()
                aBlock[15] = (counter and 0xFF).toByte()
                val ks = ecb.doFinal(aBlock)
                val chunk = minOf(16, plaintext.size - pos)
                for (j in 0 until chunk) {
                    ciphertext[pos + j] = (plaintext[pos + j].toInt() xor ks[j].toInt()).toByte()
                }
                pos += chunk
                counter++
            }
            ciphertext to mic
        }.getOrNull()
    }

    fun parseMacBytes(mac: String): ByteArray? {
        val clean = mac.replace(":", "").replace("-", "").trim()
        if (clean.length != 12) return null
        return hexToBytes(clean)
    }

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        return runCatching {
            ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}

class XiaomiBleConnector(private val context: Context) {
    private val xiaomiServiceUuid = ParcelUuid.fromString("0000fe95-0000-1000-8000-00805f9b34fb")
    private val batteryServiceUuid = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val batteryLevelCharUuid = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    companion object {
        private const val TAG = "UniHomeLockBle"
    }

    fun hasBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun scanNearbyXiaomiBle(durationMs: Long = 3500L): Result<List<BleSmartDevice>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(hasBluetoothPermissions()) { "Разрешите доступ к Bluetooth (Устройства поблизости)" }
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = manager?.adapter
                    ?: throw IllegalStateException("Bluetooth недоступен")
                if (!adapter.isEnabled) {
                    throw IllegalStateException("Включите Bluetooth для поиска Xiaomi BLE-устройств")
                }
                val scanner = adapter.bluetoothLeScanner
                    ?: throw IllegalStateException("BLE сканер недоступен")

                val found = linkedMapOf<String, BleSmartDevice>()
                val cb = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        val dev = result.device ?: return
                        val rec = result.scanRecord
                        val hasMiService = rec?.serviceData?.containsKey(xiaomiServiceUuid) == true
                        val name = rec?.deviceName ?: dev.name.orEmpty()
                        if (hasMiService || name.contains("mosquito", true) || name.contains("mijia", true) || name.contains("xiaomi", true) || name.contains("lock", true)) {
                            found[dev.address] = BleSmartDevice(
                                name = name.ifBlank { "Xiaomi BLE (${dev.address.takeLast(5)})" },
                                address = dev.address,
                                rssi = result.rssi,
                                isXiaomiBeacon = hasMiService
                            )
                        }
                    }
                }
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                scanner.startScan(null, settings, cb)
                delay(durationMs)
                scanner.stopScan(cb)
                found.values.sortedByDescending { it.rssi }
            }
        }

    /**
     * Connects to a Xiaomi Smart Door Lock (e.g. E30) via Bluetooth LE on startup or manual refresh:
     * 1. Scans BLE for matching MAC (or Xiaomi lock advertisement) and decodes MiBeacon (0xFE95)
     *    including AES-128-CCM encrypted packets using the lock's Mi Cloud beaconkey.
     * 2. Performs a brief BLE GATT connection to confirm live reachability and read Battery Service
     *    (0x180F / 0x2A19) if battery wasn't already present in MiBeacon frames, then cleanly disconnects.
     */
    @SuppressLint("MissingPermission")
    suspend fun syncXiaomiLockViaBle(
        targetMac: String,
        beaconKeyHex: String?,
        scanDurationMs: Long = 4500L
    ): Result<BleLockSyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(hasBluetoothPermissions()) { "Нет разрешения на Bluetooth (Устройства поблизости)" }
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: throw IllegalStateException("Bluetooth недоступен")
            if (!adapter.isEnabled) throw IllegalStateException("Включите Bluetooth на смартфоне")

            val normalizedTarget = targetMac.trim().uppercase()
            var matchedDevice: BluetoothDevice? = null
            var bestRssi = -100
            var parsedBattery: Int? = null
            var parsedDoor: String? = null
            var parsedLock: String? = null

            val scanner = adapter.bluetoothLeScanner
            if (scanner != null) {
                val cb = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        val dev = result.device ?: return
                        val addr = dev.address.uppercase()
                        val rec = result.scanRecord
                        val miData = rec?.getServiceData(xiaomiServiceUuid)
                        val advName = rec?.deviceName ?: dev.name.orEmpty()

                        val telemetry = miData?.let {
                            XiaomiMiBeaconParser.parseServiceData(it, addr, beaconKeyHex)
                        }
                        val macMatches = normalizedTarget.isNotBlank() &&
                            (addr == normalizedTarget || telemetry?.macFromFrame?.equals(normalizedTarget, true) == true)
                        val nameMatches = normalizedTarget.isBlank() &&
                            (advName.contains("lock", true) || advName.contains("e30", true))

                        if (macMatches || nameMatches) {
                            matchedDevice = dev
                            bestRssi = result.rssi
                            telemetry?.batteryPercent?.let { parsedBattery = it }
                            telemetry?.doorStateText?.let { parsedDoor = it }
                            telemetry?.lockStateText?.let { parsedLock = it }
                            Log.i(
                                TAG,
                                "BLE Lock adv seen: mac=$addr rssi=${result.rssi} raw=${miData?.joinToString("") { "%02x".format(it) }} enc=${telemetry?.isEncrypted} dec=${telemetry?.decryptedOk} batt=$parsedBattery door=$parsedDoor lock=$parsedLock"
                            )
                        }
                    }
                }
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                val filters = if (normalizedTarget.length == 17) {
                    listOf(ScanFilter.Builder().setDeviceAddress(normalizedTarget).build())
                } else {
                    null
                }
                runCatching {
                    scanner.startScan(filters, settings, cb)
                    delay(scanDurationMs)
                }
                runCatching { scanner.stopScan(cb) }
            }

            // If we know the exact MAC from Mi Cloud, we can also attempt direct GATT connect even if adv was quiet
            val gattTarget = matchedDevice ?: run {
                if (normalizedTarget.length == 17) runCatching { adapter.getRemoteDevice(normalizedTarget) }.getOrNull() else null
            }

            var gattConnected = false
            var gattBattery: Int? = null
            var gattRssi = bestRssi

            if (gattTarget != null) {
                val gattResult = readGattBatteryAndStatus(gattTarget)
                gattConnected = gattResult.first
                if (gattResult.second != null) gattBattery = gattResult.second
                if (gattResult.third != null) gattRssi = gattResult.third!!
            }

            if (matchedDevice == null && !gattConnected) {
                throw IllegalStateException("Замок не найден рядом по Bluetooth (подойдите ближе или проверьте BT)")
            }

            val finalBattery = parsedBattery ?: gattBattery
            Log.i(
                TAG,
                "BLE Lock sync complete: mac=${gattTarget?.address ?: normalizedTarget} gatt=$gattConnected rssi=$gattRssi batt=$finalBattery door=$parsedDoor lock=$parsedLock"
            )
            BleLockSyncResult(
                mac = gattTarget?.address ?: normalizedTarget,
                rssi = gattRssi,
                connectedOverGatt = gattConnected,
                batteryPercent = finalBattery,
                doorStateText = parsedDoor,
                lockStateText = parsedLock
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun readGattBatteryAndStatus(device: BluetoothDevice): Triple<Boolean, Int?, Int?> {
        val resultDeferred = CompletableDeferred<Triple<Boolean, Int?, Int?>>()
        var gattRef: BluetoothGatt? = null
        var connected = false
        var battery: Int? = null
        var rssi: Int? = null

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    connected = true
                    Log.i(TAG, "GATT connected to lock ${device.address}, discovering services...")
                    gatt.readRemoteRssi()
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(Triple(connected, battery, rssi))
                    }
                }
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssiVal: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) rssi = rssiVal
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val svcs = gatt.services.joinToString("; ") { s ->
                        "${s.uuid.toString().take(8)}[${s.characteristics.joinToString(",") { it.uuid.toString().take(8) }}]"
                    }
                    Log.i(TAG, "GATT services on ${device.address}: $svcs")
                    val battSvc = gatt.getService(batteryServiceUuid)
                    var battChar = battSvc?.getCharacteristic(batteryLevelCharUuid)
                    var battSvcUuid = battSvc?.uuid
                    if (battChar == null) {
                        outer@ for (svc in gatt.services) {
                            for (ch in svc.characteristics) {
                                val u = ch.uuid.toString()
                                if (u.startsWith("00002a19", ignoreCase = true)) {
                                    Log.i(TAG, "Found 2A19 char: svc=${svc.uuid} char=${ch.uuid} props=0x${ch.properties.toString(16)}")
                                    battChar = ch
                                    battSvcUuid = svc.uuid
                                    break@outer
                                }
                            }
                        }
                    }
                    if (battChar != null) {
                        Log.i(TAG, "Reading GATT Battery Level (0x2A19) from svc=$battSvcUuid char=${battChar.uuid} props=0x${battChar.properties.toString(16)} on ${device.address}...")
                        val started = gatt.readCharacteristic(battChar)
                        if (started) return
                        Log.w(TAG, "readCharacteristic(0x2A19) returned false on ${device.address}")
                    } else {
                        Log.w(TAG, "No 0x2A19 characteristic found in any GATT service on ${device.address}")
                    }
                }
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(Triple(connected, battery, rssi))
                }
            }

            @Deprecated("Deprecated in Android 13, kept for compatibility")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val hex = characteristic.value?.joinToString("") { "%02x".format(it) }.orEmpty()
                Log.i(TAG, "GATT read(legacy) uuid=${characteristic.uuid} status=$status len=${characteristic.value?.size ?: 0} hex=$hex")
                if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid.toString().startsWith("00002a19", ignoreCase = true)) {
                    val v = characteristic.value
                    if (v != null && v.isNotEmpty()) {
                        val candidates = v.map { it.toInt() and 0xFF }
                        battery = candidates.firstOrNull { it in 1..100 } ?: candidates.firstOrNull { it == 0 }
                    }
                }
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(Triple(connected, battery, rssi))
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                val hex = value.joinToString("") { "%02x".format(it) }
                Log.i(TAG, "GATT read uuid=${characteristic.uuid} status=$status len=${value.size} hex=$hex")
                if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid.toString().startsWith("00002a19", ignoreCase = true)) {
                    if (value.isNotEmpty()) {
                        val candidates = value.map { it.toInt() and 0xFF }
                        battery = candidates.firstOrNull { it in 1..100 } ?: candidates.firstOrNull { it == 0 }
                    }
                }
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(Triple(connected, battery, rssi))
                }
            }
        }

        val outcome = withTimeoutOrNull(7_000L) {
            gattRef = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            resultDeferred.await()
        } ?: Triple(connected, battery, rssi)

        runCatching { gattRef?.disconnect() }
        runCatching { gattRef?.close() }
        return outcome
    }
}
