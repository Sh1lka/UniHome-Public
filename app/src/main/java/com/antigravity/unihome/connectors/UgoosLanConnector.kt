package com.antigravity.unihome.connectors

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

data class UgoosRemoteBatteryInfo(
    val batteryPercent: Int?,
    val remoteName: String = "",
    val isConnected: Boolean = false,
    val boxModel: String = "",
    val timestampSec: Long = System.currentTimeMillis() / 1000L,
    val note: String = ""
)

data class DiscoveredUgoosBox(
    val ip: String,
    val port: Int = 5555,
    val model: String = "Android TV / Ugoos"
)

/**
 * Pure JVM-testable RSA-2048 key formatter and token signer matching AOSP `adb_host_auth.c`.
 */
object AdbCryptoHelper {
    private const val KEY_LENGTH_WORDS = 64 // 2048-bit RSA = 64 x uint32

    // ASN.1 DER DigestInfo prefix for SHA-1 inside PKCS#1 v1.5 signature
    private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    fun generateKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        return gen.generateKeyPair()
    }

    fun encodeKeyPair(kp: KeyPair): Pair<String, String> {
        val b64 = Base64.getEncoder()
        return b64.encodeToString(kp.private.encoded) to b64.encodeToString(kp.public.encoded)
    }

    fun decodeKeyPair(privB64: String, pubB64: String): KeyPair? = runCatching {
        val dec = Base64.getDecoder()
        val kf = KeyFactory.getInstance("RSA")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(dec.decode(privB64)))
        val pub = kf.generatePublic(X509EncodedKeySpec(dec.decode(pubB64)))
        KeyPair(pub, priv)
    }.getOrNull()

    /**
     * Converts a standard 2048-bit RSAPublicKey into Android `adbd`'s 524-byte little-endian
     * `RSAPublicKey` C struct (`len`, `n0inv`, `n[64]`, `rr[64]`, `exponent`).
     */
    fun convertRsaPublicKeyToAdbFormat(pubkey: RSAPublicKey): ByteArray {
        val r32 = BigInteger.ZERO.setBit(32)
        val n = pubkey.modulus
        val r = BigInteger.ZERO.setBit(KEY_LENGTH_WORDS * 32)
        val rr = r.modPow(BigInteger.valueOf(2), n)

        val rem = n.remainder(r32)
        val n0inv = r32.subtract(rem.modInverse(r32))

        val myN = IntArray(KEY_LENGTH_WORDS)
        val myRr = IntArray(KEY_LENGTH_WORDS)
        var tempN = n
        var tempRr = rr
        for (i in 0 until KEY_LENGTH_WORDS) {
            val resN = tempN.divideAndRemainder(r32)
            tempN = resN[0]
            myN[i] = resN[1].toInt()

            val resRr = tempRr.divideAndRemainder(r32)
            tempRr = resRr[0]
            myRr[i] = resRr[1].toInt()
        }

        val buf = ByteBuffer.allocate(4 + 4 + KEY_LENGTH_WORDS * 4 + KEY_LENGTH_WORDS * 4 + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(KEY_LENGTH_WORDS)
        buf.putInt(n0inv.toInt())
        for (w in myN) buf.putInt(w)
        for (w in myRr) buf.putInt(w)
        buf.putInt(pubkey.publicExponent.toInt())
        return buf.array()
    }

    fun buildAdbPublicKeyPayload(pubkey: RSAPublicKey, hostLabel: String = "unihome@android"): ByteArray {
        val structBytes = convertRsaPublicKeyToAdbFormat(pubkey)
        val b64 = Base64.getEncoder().encodeToString(structBytes)
        return "$b64 $hostLabel\u0000".toByteArray(Charsets.UTF_8)
    }

    /**
     * Signs a 20-byte ADB `AUTH_TOKEN` using RSA PKCS#1 v1.5 with the raw SHA-1 DigestInfo prefix
     * (without double-hashing), matching AOSP `adbd` verification.
     */
    fun signAuthToken(privateKey: PrivateKey, token: ByteArray): ByteArray {
        val input = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, input, 0, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token, 0, input, SHA1_DIGEST_INFO_PREFIX.size, token.size)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(input)
    }
}

/**
 * Pure JVM-testable parser for Ugoos X5M / Android TV BT remote battery output from:
 * 1) Linux kernel BLE HID battery nodes (`/sys/class/power_supply/hid-*-battery/capacity`),
 * 2) Android `dumpsys bluetooth_manager` (`mBatteryLevel`, `batteryLevel`, `Battery level`).
 */
object UgoosRemoteBatteryParser {
    private val remoteKeywords = listOf("ur02", "ur01", "ugoos", "remote", "rcu", "rc-", "tv", "airmouse", "g10", "g20", "bpr")

    fun parseShellOutput(rawOutput: String, nowSec: Long = System.currentTimeMillis() / 1000L): UgoosRemoteBatteryInfo {
        val lines = rawOutput.lines().map { it.trim() }.filter { it.isNotBlank() }
        var boxModel = ""
        var bestRemoteName = ""
        var bestBattery: Int? = null
        var bestConnected = false
        var bestScore = -1

        // 0. Parse direct BLE GATT Battery Service (0x180F / 0x2A19) helper output:
        //    GATT_BATT|AA:BB:CC:DD:EE:FF|UR02|66
        for (line in lines) {
            if (line.startsWith("GATT_BATT|")) {
                val parts = line.split("|")
                val name = parts.getOrNull(2).orEmpty().trim()
                val pct = parts.getOrNull(3).orEmpty().trim().toIntOrNull()
                if (pct != null && pct in 0..100) {
                    bestScore = 120
                    bestBattery = pct
                    if (name.isNotBlank()) bestRemoteName = name
                    bestConnected = true
                }
            }
        }

        // 1. Parse model & Linux kernel power_supply HID battery lines:
        //    MODEL:Ugoos X5M Pro
        //    PS|hid-aa:bb:cc:dd:ee:ff-battery|85|UR02
        //    UEVENT|hid-aa:bb:cc:dd:ee:ff-battery|POWER_SUPPLY_CAPACITY=66;POWER_SUPPLY_MODEL_NAME=UR02
        for (line in lines) {
            if (line.startsWith("MODEL:")) {
                boxModel = line.removePrefix("MODEL:").trim()
                continue
            }
            if (line.startsWith("UEVENT|")) {
                val parts = line.drop(7).split("|", limit = 2)
                val node = parts.getOrNull(0).orEmpty().trim()
                val kvs = parts.getOrNull(1).orEmpty()
                val cap = Regex("""POWER_SUPPLY_CAPACITY\s*=\s*(\d{1,3})""").find(kvs)?.groupValues?.get(1)?.toIntOrNull()
                val model = Regex("""POWER_SUPPLY_MODEL_NAME\s*=\s*([^;\r\n]+)""").find(kvs)?.groupValues?.get(1)?.trim().orEmpty()
                if (node.isNotBlank() && cap != null && cap in 1..100) {
                    val nodeLower = node.lowercase()
                    val isHidBattery = nodeLower.startsWith("hid") ||
                        nodeLower.contains("ble") ||
                        nodeLower.contains("bt") ||
                        remoteKeywords.any { nodeLower.contains(it) || model.lowercase().contains(it) }
                    if (isHidBattery) {
                        val score = if (remoteKeywords.any { model.lowercase().contains(it) }) 100 else 85
                        if (score > bestScore) {
                            bestScore = score
                            bestBattery = cap
                            bestRemoteName = model.ifBlank { "BT-пульт ($node)" }
                            bestConnected = true
                        }
                    }
                }
                continue
            }
            if (line.startsWith("PS|") || line.startsWith("PS:")) {
                val isPipe = line.startsWith("PS|")
                val payload = line.drop(3)
                val (node, capStr, model) = if (isPipe) {
                    val parts = payload.split("|")
                    Triple(
                        parts.getOrNull(0).orEmpty().trim(),
                        parts.getOrNull(1).orEmpty().trim(),
                        parts.drop(2).joinToString("|").trim()
                    )
                } else {
                    // Fallback when node name itself contains MAC colons (e.g., hid-aa:bb:cc:dd:ee:ff-battery:85:UR02)
                    val m = Regex("""^(.+?):(\d{1,3}):(.*)$""").matchEntire(payload)
                    if (m != null) {
                        Triple(m.groupValues[1].trim(), m.groupValues[2].trim(), m.groupValues[3].trim())
                    } else {
                        Triple("", "", "")
                    }
                }
                val cap = capStr.toIntOrNull()
                if (node.isNotBlank() && cap != null && cap in 1..100) {
                    val nodeLower = node.lowercase()
                    val isHidBattery = nodeLower.startsWith("hid") ||
                        nodeLower.contains("ble") ||
                        nodeLower.contains("bt") ||
                        remoteKeywords.any { nodeLower.contains(it) || model.lowercase().contains(it) }
                    if (isHidBattery) {
                        val score = if (remoteKeywords.any { model.lowercase().contains(it) }) 100 else 80
                        if (score > bestScore) {
                            bestScore = score
                            bestBattery = cap
                            bestRemoteName = model.ifBlank { "BT-пульт ($node)" }
                            bestConnected = true
                        }
                    }
                }
            }
        }

        // 2. Parse Android `dumpsys bluetooth_manager` & logcat entries (tracks active device context)
        var curName = ""
        var curConnected = false
        val nameRegex = Regex("""(?:name|mName|Alias|Remote device)\s*[:=]\s*["']?([^,\r\n"'\[\]]+)""", RegexOption.IGNORE_CASE)
        val battRegex = Regex("""(?:mBatteryLevel|batteryLevel|battery_level|Battery\s*level|Battery\s*Level|getBatteryLevel\(\)|EXTRA_LEVEL|Battery|batt(?:_level)?|capacity)\s*(?:[:=]|\s+)\s*(-?\d{1,3})\s*%?""", RegexOption.IGNORE_CASE)
        val hexBattRegex = Regex("""(?:battery_level|batteryLevel|mBatteryLevel|batt(?:_level)?|0x2a19)\s*[:=\s]+0x([0-9A-Fa-f]{1,2})\b""", RegexOption.IGNORE_CASE)
        val bondedLineRegex = Regex("""[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}.*?\b(UR0[12]|Ugoos[^\r\n,]*|Remote[^\r\n,]*)""", RegexOption.IGNORE_CASE)
        val anyMacRegex = Regex("""\b([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})\b""")
        var curMac = ""

        for (line in lines) {
            if (line.startsWith("PS:") || line.startsWith("PS|") || line.startsWith("UEVENT|") || line.startsWith("MODEL:")) continue
            val lower = line.lowercase()

            anyMacRegex.find(line)?.let { m ->
                val foundMac = m.groupValues[1].uppercase()
                if (foundMac != curMac && !lower.contains("battery")) {
                    curMac = foundMac
                }
            }
            bondedLineRegex.find(line)?.let { m ->
                val found = m.groupValues[1].trim().trimEnd(')', ']', ',')
                if (found.isNotBlank()) {
                    curName = found
                    if (bestRemoteName.isBlank()) bestRemoteName = found
                }
            }
            nameRegex.find(line)?.let { m ->
                val candidate = m.groupValues[1].trim()
                if (candidate.isNotBlank() && !candidate.equals("null", true) && candidate.length <= 48) {
                    curName = candidate
                    if (remoteKeywords.any { candidate.lowercase().contains(it) } && bestRemoteName.isBlank()) {
                        bestRemoteName = candidate
                    }
                }
            }
            if (lower.contains("state=connected") || lower.contains("connected: true") || lower.contains("connectionstate=2")) {
                curConnected = true
            } else if (lower.contains("state=disconnected") || lower.contains("connected: false") || lower.contains("connectionstate=0")) {
                curConnected = false
            }

            battRegex.find(line)?.let { m ->
                val pct = m.groupValues[1].toIntOrNull()
                if (pct != null && pct in 1..100) {
                    val isExplicitRemote = remoteKeywords.any { curName.lowercase().contains(it) || lower.contains(it) }
                    val score = (if (isExplicitRemote) 95 else 55) + (if (curConnected) 10 else 0)
                    if (score > bestScore) {
                        bestScore = score
                        bestBattery = pct
                        if (curName.isNotBlank()) bestRemoteName = curName
                        bestConnected = curConnected || isExplicitRemote
                    }
                }
            }
            hexBattRegex.find(line)?.let { m ->
                val pct = m.groupValues[1].toIntOrNull(16)
                if (pct != null && pct in 1..100 && bestScore < 90) {
                    bestScore = 90
                    bestBattery = pct
                    bestConnected = true
                }
            }
        }

        val note = when {
            bestBattery != null -> ""
            bestRemoteName.isNotBlank() ->
                "Пульт «$bestRemoteName» найден, но сейчас в спящем режиме — нажмите любую кнопку на пульте и обновите."
            else ->
                "Приставка ответила, но BT-пульт не передал заряд (нажмите кнопку на пульте UR02 и обновите)."
        }

        return UgoosRemoteBatteryInfo(
            batteryPercent = bestBattery,
            remoteName = bestRemoteName.ifBlank { "Ugoos BT-пульт" },
            isConnected = bestConnected || bestBattery != null,
            boxModel = boxModel,
            timestampSec = nowSec,
            note = note
        )
    }
}

/**
 * Pure-Kotlin native Android ADB-over-TCP (port 5555) connector for Ugoos X5M / Android TV boxes.
 * Supports reading real BT remote battery (UR02 / UR01), sending D-pad/media/sleep keyevents,
 * and fast local LAN discovery.
 */
class UgoosLanConnector {
    companion object {
        private const val TAG = "UniHomeUgoos"
        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3

        private const val ADB_VERSION = 0x01000001
        private const val ADB_MAXDATA = 256 * 1024

        // Standard Android TV KeyEvent codes
        const val KEY_HOME = 3
        const val KEY_BACK = 4
        const val KEY_DPAD_UP = 19
        const val KEY_DPAD_DOWN = 20
        const val KEY_DPAD_LEFT = 21
        const val KEY_DPAD_RIGHT = 22
        const val KEY_DPAD_CENTER = 23
        const val KEY_VOLUME_UP = 24
        const val KEY_VOLUME_DOWN = 25
        const val KEY_POWER = 26
        const val KEY_MENU = 82
        const val KEY_MEDIA_PLAY_PAUSE = 85
        const val KEY_MUTE = 164
        const val KEY_SLEEP = 223
        const val KEY_WAKEUP = 224
    }

    private data class AdbPacket(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray
    )

    suspend fun fetchRemoteBattery(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair
    ): Result<UgoosRemoteBatteryInfo> = withContext(Dispatchers.IO) {
        // 1. Primary path for Android 12-14 TV (Ugoos X5M / UR02):
        //    Silently deploy (once) and execute our 9 KB pure-Java BLE GATT Battery Service (0x180F/0x2A19) helper.
        val dexPath = UgoosBattDexPayload.REMOTE_PATH
        val expectedSize = UgoosBattDexPayload.BYTE_SIZE
        val gattCmd = "echo \"MODEL:\$(getprop ro.product.model)\"; if [ -f $dexPath ] && [ \"\$(wc -c < $dexPath 2>/dev/null)\" = \"$expectedSize\" ]; then CLASSPATH=$dexPath app_process /system/bin BleRemoteBatteryReader; else echo \"NEED_DEX\"; fi"
        val firstRun = runShellCommand(host, port, keyPair, gattCmd, timeoutMs = 10_000)
        if (firstRun.isSuccess) {
            var out = firstRun.getOrDefault("")
            if (out.contains("NEED_DEX")) {
                // Upload base64 payload in safe shell chunks once
                val b64 = UgoosBattDexPayload.BASE64
                val tmpB64 = "$dexPath.b64"
                runShellCommand(host, port, keyPair, "rm -f $tmpB64 $dexPath", timeoutMs = 5_000)
                val chunkSize = 2048
                var offset = 0
                while (offset < b64.length) {
                    val end = minOf(offset + chunkSize, b64.length)
                    val chunk = b64.substring(offset, end)
                    runShellCommand(host, port, keyPair, "printf '%s' '$chunk' >> $tmpB64", timeoutMs = 6_000)
                    offset = end
                }
                val decodeAndRun = runShellCommand(
                    host, port, keyPair,
                    "base64 -d $tmpB64 > $dexPath 2>/dev/null; rm -f $tmpB64; echo \"MODEL:\$(getprop ro.product.model)\"; CLASSPATH=$dexPath app_process /system/bin BleRemoteBatteryReader",
                    timeoutMs = 12_000
                )
                if (decodeAndRun.isSuccess) {
                    out = decodeAndRun.getOrDefault("")
                }
            }
            val parsed = UgoosRemoteBatteryParser.parseShellOutput(out)
            if (parsed.batteryPercent != null) {
                safeLog("Ugoos GATT battery ($host:$port): ${parsed.remoteName}=${parsed.batteryPercent}%")
                return@withContext Result.success(parsed)
            }
        }

        // 2. Fallback path for older kernels/firmwares exposing /sys/class/power_supply or dumpsys BatteryService
        val fallbackCmd = buildString {
            append("echo \"MODEL:\$(getprop ro.product.model)\"; ")
            append("for p in /sys/class/power_supply/*; do ")
            append("if [ -f \"\$p/capacity\" ]; then echo \"PS|\$(basename \"\$p\")|\$(cat \"\$p/capacity\" 2>/dev/null)|\$(cat \"\$p/model_name\" 2>/dev/null)\"; fi; ")
            append("if [ -f \"\$p/uevent\" ]; then echo \"UEVENT|\$(basename \"\$p\")|\$(grep -E '^POWER_SUPPLY_(CAPACITY|MODEL_NAME)=' \"\$p/uevent\" 2>/dev/null | tr '\\n' ';')\"; fi; ")
            append("done; ")
            append("dumpsys bluetooth_manager 2>/dev/null | grep -iE 'mBattery|batteryLevel|battery_level|UR0[12]|Ugoos' | grep -ivE 'profile connection policy|optional codec|custom metadata|BatteryController|battery listeners' | head -n 30")
        }
        runShellCommand(host, port, keyPair, fallbackCmd).map { out ->
            safeLog("Ugoos fallback battery probe ($host:$port) len=${out.length}")
            UgoosRemoteBatteryParser.parseShellOutput(out)
        }
    }

    suspend fun sendKeyEvent(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair,
        keyCode: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runShellCommand(host, port, keyPair, "input keyevent $keyCode").map { Unit }
    }

    suspend fun putToSleep(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair
    ): Result<Unit> = withContext(Dispatchers.IO) {
        // Send KEY_SLEEP first; on Mi TV Stick / Android TV sticks Wi-Fi drops immediately on sleep,
        // so run the fallback KEY_POWER check detached in background to avoid socket timeout on disconnect.
        val cmd = "input keyevent $KEY_SLEEP && (sleep 1; if dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake'; then input keyevent $KEY_POWER; fi) >/dev/null 2>&1 &"
        runShellCommand(host, port, keyPair, cmd).map { Unit }
    }

    /**
     * Schedules a detached background sleep timer directly on the TV box/stick itself so it fires
     * reliably even if the phone is locked or restricted by OS battery/Doze policies.
     */
    suspend fun scheduleBoxSleepTimer(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair,
        minutes: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val sec = (minutes.coerceAtLeast(1)) * 60
        val cmd = "if [ -f /data/local/tmp/unihome_sleep.pid ]; then kill \$(cat /data/local/tmp/unihome_sleep.pid) 2>/dev/null; fi; " +
            "(sleep $sec; rm -f /data/local/tmp/unihome_sleep.pid; input keyevent $KEY_SLEEP) </dev/null >/dev/null 2>&1 & " +
            "echo \$! > /data/local/tmp/unihome_sleep.pid"
        runShellCommand(host, port, keyPair, cmd).map { Unit }
    }

    suspend fun cancelBoxSleepTimer(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cmd = "if [ -f /data/local/tmp/unihome_sleep.pid ]; then kill \$(cat /data/local/tmp/unihome_sleep.pid) 2>/dev/null; rm -f /data/local/tmp/unihome_sleep.pid; fi"
        runShellCommand(host, port, keyPair, cmd).map { Unit }
    }

    suspend fun wakeUp(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair
    ): Result<Unit> = sendKeyEvent(host, port, keyPair, KEY_WAKEUP)

    /**
     * Queries `dumpsys power` over LAN ADB to determine if the TV box is currently awake (`true`),
     * asleep/dozing (`false`), or unreachable (`null`).
     */
    suspend fun isBoxAwake(
        host: String,
        port: Int = 5555,
        keyPair: KeyPair
    ): Boolean? = withContext(Dispatchers.IO) {
        val out = runShellCommand(host, port, keyPair, "dumpsys power 2>/dev/null | grep -m1 'mWakefulness='")
            .getOrNull() ?: return@withContext null
        when {
            out.contains("Awake", ignoreCase = true) -> true
            out.contains("Asleep", ignoreCase = true) || out.contains("Dozing", ignoreCase = true) -> false
            else -> null
        }
    }

    /**
     * Scans the phone's current IPv4 /24 Wi-Fi subnet for Android TV / Ugoos devices listening on TCP 5555.
     * Invoked only when the user explicitly taps «Найти Ugoos в Wi-Fi».
     */
    suspend fun discoverBoxesOnLan(keyPair: KeyPair, port: Int = 5555): List<DiscoveredUgoosBox> =
        withContext(Dispatchers.IO) {
            val localIp = findLocalIpv4() ?: return@withContext emptyList()
            val prefix = localIp.substringBeforeLast('.') + "."
            safeLog("Scanning LAN $prefix*:$port for Ugoos / Android TV boxes...")

            val openIps = coroutineScope {
                (1..254).map { lastOctet ->
                    async {
                        val candidate = "$prefix$lastOctet"
                        if (candidate == localIp) return@async null
                        val reachable = runCatching {
                            Socket().use { s ->
                                s.connect(InetSocketAddress(candidate, port), 320)
                                true
                            }
                        }.getOrDefault(false)
                        if (reachable) candidate else null
                    }
                }.awaitAll().filterNotNull()
            }

            safeLog("Found ${openIps.size} host(s) with port $port open: $openIps")
            openIps.map { ip ->
                val model = runShellCommand(ip, port, keyPair, "getprop ro.product.model", timeoutMs = 2_500)
                    .getOrNull()?.trim()?.takeIf { it.isNotBlank() }
                    ?: "Ugoos / Android TV ($ip)"
                DiscoveredUgoosBox(ip = ip, port = port, model = model)
            }
        }

    suspend fun runShellCommand(
        host: String,
        port: Int,
        keyPair: KeyPair,
        command: String,
        timeoutMs: Int = 6_000
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanHost = host.trim()
            require(cleanHost.isNotBlank()) { "Укажите IP-адрес Ugoos X5M" }

            Socket().use { socket ->
                socket.connect(InetSocketAddress(cleanHost, port), 2_500)
                socket.soTimeout = timeoutMs
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()

                // 1. Handshake (CNXN + optional RSA AUTH)
                writePacket(output, A_CNXN, ADB_VERSION, ADB_MAXDATA, "host::\u0000".toByteArray(Charsets.UTF_8))
                var sentPubKey = false
                var connected = false
                while (!connected) {
                    val pkt = readPacket(input)
                    when (pkt.command) {
                        A_CNXN -> connected = true
                        A_AUTH -> {
                            if (pkt.arg0 == AUTH_TOKEN) {
                                if (!sentPubKey) {
                                    val sig = AdbCryptoHelper.signAuthToken(keyPair.private, pkt.data)
                                    writePacket(output, A_AUTH, AUTH_SIGNATURE, 0, sig)
                                    // If server rejects signature, next AUTH_TOKEN triggers pubkey enrollment
                                    val next = readPacket(input)
                                    when (next.command) {
                                        A_CNXN -> connected = true
                                        A_AUTH -> {
                                            sentPubKey = true
                                            val pubPayload = AdbCryptoHelper.buildAdbPublicKeyPayload(
                                                keyPair.public as RSAPublicKey
                                            )
                                            // Wait up to 20s for user to tap "Разрешить всегда" on TV screen
                                            socket.soTimeout = 20_000
                                            writePacket(output, A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                                        }
                                        else -> throw IllegalStateException("Неожиданный ответ ADB: 0x${next.command.toString(16)}")
                                    }
                                } else {
                                    throw IllegalStateException("Подтвердите запрос «Разрешить отладку» на экране ТВ")
                                }
                            }
                        }
                        else -> throw IllegalStateException("ADB отклонил соединение (0x${pkt.command.toString(16)})")
                    }
                }

                // 2. Open shell stream & read stdout
                socket.soTimeout = timeoutMs
                val localId = 1
                writePacket(output, A_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.UTF_8))
                val outBuf = ByteArrayOutputStream()
                var remoteId = 0
                var done = false
                while (!done) {
                    val pkt = try {
                        readPacket(input)
                    } catch (_: EOFException) {
                        break
                    }
                    when (pkt.command) {
                        A_OKAY -> {
                            if (pkt.arg1 == localId) remoteId = pkt.arg0
                        }
                        A_WRTE -> {
                            if (pkt.arg1 == localId) {
                                remoteId = pkt.arg0
                                outBuf.write(pkt.data)
                                writePacket(output, A_OKAY, localId, remoteId, ByteArray(0))
                            }
                        }
                        A_CLSE -> {
                            if (pkt.arg1 == localId) {
                                runCatching { writePacket(output, A_CLSE, localId, pkt.arg0, ByteArray(0)) }
                                done = true
                            }
                        }
                    }
                }
                outBuf.toString("UTF-8")
            }
        }
    }

    private fun writePacket(out: OutputStream, cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        var crc = 0
        for (b in data) crc += (b.toInt() and 0xFF)
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(cmd)
        header.putInt(arg0)
        header.putInt(arg1)
        header.putInt(data.size)
        header.putInt(crc)
        header.putInt(cmd xor -1)
        out.write(header.array())
        if (data.isNotEmpty()) out.write(data)
        out.flush()
    }

    private fun readPacket(input: DataInputStream): AdbPacket {
        val hdr = ByteArray(24)
        input.readFully(hdr)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val dataLen = bb.int
        bb.int // crc
        bb.int // magic
        val data = if (dataLen in 1..(2 * 1024 * 1024)) {
            ByteArray(dataLen).also { input.readFully(it) }
        } else {
            ByteArray(0)
        }
        return AdbPacket(cmd, arg0, arg1, data)
    }

    private fun findLocalIpv4(): String? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress.orEmpty()
                    if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                        return@runCatching host
                    }
                }
            }
        }
        null
    }.getOrNull()

    private fun safeLog(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
