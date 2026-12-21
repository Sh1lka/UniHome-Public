package com.antigravity.unihome.connectors

import android.content.Context
import android.util.Log
import com.antigravity.unihome.model.CameraConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Embedded native ARM64 go2rtc engine (bundled as libgo2rtc.so in nativeLibraryDir)
 * providing genuine Xiaomi MISS / CS2 / TUTK P2P streaming for Xiaomi Smart Camera C300
 * directly on the phone with zero external PC server and zero reliance on blocked cloud relays.
 *
 * Includes a lightweight localhost HTTP CONNECT proxy so Go's static binary resolves DNS
 * through Android's real system DNS resolver instead of missing /etc/resolv.conf ([::1]:53).
 */
class LocalGo2RtcEngine(private val context: Context) {
    private val mutex = Mutex()
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile private var process: Process? = null
    @Volatile private var proxyServer: ServerSocket? = null
    @Volatile private var lastConfigSignature: String = ""

    companion object {
        const val API_PORT = 19845
        const val RTSP_PORT = 18554
        const val PROXY_PORT = 19846
        private const val TAG = "UniHomeGo2Rtc"
    }

    private fun ensureConnectProxyRunning() {
        val existing = proxyServer
        if (existing != null && !existing.isClosed) return

        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PROXY_PORT))
        proxyServer = server
        Log.i(TAG, "Local Android DNS CONNECT proxy listening on 127.0.0.1:$PROXY_PORT")

        Thread {
            while (!server.isClosed) {
                try {
                    val clientSock = server.accept()
                    Thread { handleProxyClient(clientSock) }.apply { isDaemon = true }.start()
                } catch (_: Throwable) {
                    break
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun handleProxyClient(clientSock: Socket) {
        try {
            clientSock.soTimeout = 30_000
            val input = clientSock.getInputStream()
            val output = clientSock.getOutputStream()

            // Read HTTP CONNECT header byte-by-byte until \r\n\r\n so zero TLS bytes are ever buffered away
            val headerBytes = java.io.ByteArrayOutputStream()
            var prev3 = 0; var prev2 = 0; var prev1 = 0
            while (headerBytes.size() < 8192) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                prev3 = prev2; prev2 = prev1; prev1 = b
            }
            val requestLine = headerBytes.toString(Charsets.ISO_8859_1.name()).lineSequence().firstOrNull() ?: return

            val parts = requestLine.split(" ")
            if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                output.write("HTTP/1.1 405 Method Not Allowed\r\n\r\n".toByteArray())
                output.flush()
                return
            }

            val target = parts[1]
            val lastColon = target.lastIndexOf(':')
            val host = if (lastColon > 0) target.substring(0, lastColon) else target
            val port = if (lastColon > 0) target.substring(lastColon + 1).toIntOrNull() ?: 443 else 443

            val resolved = InetAddress.getByName(host)
            val remoteSock = Socket()
            remoteSock.connect(InetSocketAddress(resolved, port), 12_000)
            remoteSock.soTimeout = 0
            clientSock.soTimeout = 0

            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            output.flush()

            val t1 = Thread {
                runCatching {
                    input.copyTo(remoteSock.getOutputStream())
                    remoteSock.shutdownOutput()
                }
            }.apply { isDaemon = true }
            t1.start()

            runCatching {
                remoteSock.getInputStream().copyTo(output)
                clientSock.shutdownOutput()
            }
            runCatching { t1.join(3000) }
            runCatching { remoteSock.close() }
        } catch (e: Throwable) {
            Log.w(TAG, "Proxy tunnel closed: ${e.message}")
        } finally {
            runCatching { clientSock.close() }
        }
    }

    suspend fun ensureStreamReady(
        userId: String,
        passToken: String,
        camera: CameraConfig
    ): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                require(userId.isNotBlank() && passToken.isNotBlank()) {
                    "Войдите в Xiaomi ID во вкладке «Связи», чтобы получить passToken"
                }
                require(camera.xiaomiDid.isNotBlank() && camera.xiaomiModel.isNotBlank()) {
                    "Данные камеры Xiaomi C300 не синхронизированы — нажмите «Обновить всё»"
                }

                val binFile = File(context.applicationInfo.nativeLibraryDir, "libgo2rtc.so")
                require(binFile.exists()) {
                    "Встроенный P2P-модуль libgo2rtc.so не найден (${binFile.absolutePath})"
                }

                ensureConnectProxyRunning()

                val region = camera.xiaomiServer.ifBlank { "ru" }.lowercase()
                val streamName = sanitizeStreamName(camera.id)
                val ipPart = camera.localIp.trim()
                val xiaomiUrl = "xiaomi://$userId:$region@$ipPart?did=${camera.xiaomiDid}&model=${camera.xiaomiModel}"

                val yaml = buildString {
                    appendLine("api:")
                    appendLine("  listen: \"127.0.0.1:$API_PORT\"")
                    appendLine("rtsp:")
                    appendLine("  listen: \"127.0.0.1:$RTSP_PORT\"")
                    appendLine("log:")
                    appendLine("  level: info")
                    appendLine("  xiaomi: debug")
                    appendLine("xiaomi:")
                    appendLine("  \"$userId\": \"$passToken\"")
                    appendLine("streams:")
                    appendLine("  $streamName: \"$xiaomiUrl\"")
                }

                val sig = "$userId|$passToken|$streamName|$xiaomiUrl"
                val alive = process?.isAlive == true
                if (!alive || lastConfigSignature != sig) {
                    stopLocked()
                    val cfgFile = File(context.filesDir, "go2rtc.yaml")
                    cfgFile.writeText(yaml, Charsets.UTF_8)

                    val caDir = listOf(
                        "/apex/com.android.conscrypt/cacerts",
                        "/system/etc/security/cacerts"
                    ).filter { File(it).isDirectory }.joinToString(":")

                    Log.i(TAG, "Starting libgo2rtc.so for $streamName (CA=$caDir) -> xiaomi://$userId:$region@$ipPart?did=${camera.xiaomiDid}&model=${camera.xiaomiModel}")
                    val pb = ProcessBuilder(binFile.absolutePath, "-c", cfgFile.absolutePath)
                        .directory(context.filesDir)
                        .redirectErrorStream(true)
                    pb.environment()["HTTPS_PROXY"] = "http://127.0.0.1:$PROXY_PORT"
                    pb.environment()["HTTP_PROXY"] = "http://127.0.0.1:$PROXY_PORT"
                    pb.environment()["NO_PROXY"] = "127.0.0.1,localhost"
                    if (caDir.isNotBlank()) {
                        pb.environment()["SSL_CERT_DIR"] = caDir
                    }

                    val proc = pb.start()
                    process = proc
                    lastConfigSignature = sig

                    Thread {
                        runCatching {
                            proc.inputStream.bufferedReader().forEachLine { line ->
                                Log.i(TAG, line)
                            }
                        }
                    }.apply { isDaemon = true }.start()

                    var ready = false
                    repeat(20) {
                        if (!proc.isAlive) {
                            throw IllegalStateException("Встроенный P2P-модуль завершился (exit=${proc.exitValue()})")
                        }
                        if (isApiReady()) {
                            ready = true
                            return@repeat
                        }
                        delay(200L)
                    }
                    require(ready) { "Не удалось запустить локальный P2P-модуль go2rtc" }
                }

                // Serve fragmented MP4 (H.265/H.264 + Opus/AAC) over localhost HTTP:
                // sub-second latency, full audio + video, avoids ExoPlayer RtpOpusReader crash!
                "http://127.0.0.1:$API_PORT/api/stream.mp4?src=$streamName&mp4=all"
            }
        }
    }

    suspend fun moveXiaomiPtz(
        did: String,
        panX: Float,
        tiltY: Float
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(did.isNotBlank()) { "DID камеры не задан" }
            val op = when {
                kotlin.math.abs(panX) >= kotlin.math.abs(tiltY) -> if (panX < 0f) 1 else 2
                else -> if (tiltY > 0f) 3 else 4
            }
            val dirName = when (op) {
                1 -> "Влево"
                2 -> "Вправо"
                3 -> "Вверх"
                else -> "Вниз"
            }
            val url = "http://127.0.0.1:$API_PORT/api/xiaomi/ptz?did=$did&op=$op"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                Log.i(TAG, "MISS PTZ [$dirName op=$op did=$did] -> HTTP ${resp.code}: $body")
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Сначала запустите «Live P2P» для поворота ($body)")
                }
            }
            "Поворот: $dirName"
        }
    }

    fun stop() {
        stopLocked()
        runCatching { proxyServer?.close() }
        proxyServer = null
    }

    private fun stopLocked() {
        runCatching { process?.destroy() }
        process = null
        lastConfigSignature = ""
    }

    private fun isApiReady(): Boolean {
        return try {
            val req = Request.Builder().url("http://127.0.0.1:$API_PORT/api").get().build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Throwable) {
            false
        }
    }

    private fun sanitizeStreamName(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9_]"), "_").ifBlank { "c300" }
}
