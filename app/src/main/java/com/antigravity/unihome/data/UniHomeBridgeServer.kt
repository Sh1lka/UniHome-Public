package com.antigravity.unihome.data

import com.antigravity.unihome.BuildConfig
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class UniHomeBridgeServer(
    private val prefs: SecurePrefs,
    private val repository: UnifiedHomeRepository,
    private val port: Int = 8788
) {
    private val executor = Executors.newCachedThreadPool()
    private val commandExecutor = SmartCommandExecutor(repository)
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (running) return
        running = true
        executor.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    executor.execute {
                        try {
                            handleClient(client)
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 20000
                val input = BufferedInputStream(sock.getInputStream())
                val reqLine = readLine(input) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val fullTarget = parts[1]
                val qIdx = fullTarget.indexOf('?')
                val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget

                var contentLength = 0
                var headerToken = ""
                while (true) {
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) break
                    val colon = h.indexOf(':')
                    if (colon > 0) {
                        val hk = h.substring(0, colon).trim()
                        val hv = h.substring(colon + 1).trim()
                        if (hk.equals("Content-Length", true)) {
                            contentLength = hv.toIntOrNull() ?: 0
                        } else if (hk.equals("X-UniHome-Token", true)) {
                            headerToken = hv
                        }
                    }
                }

                val out = sock.getOutputStream()
                if (method == "OPTIONS") {
                    sendJson(out, 204, JSONObject())
                    return
                }

                val requiredToken = prefs.auraBridgeToken.trim()
                if (requiredToken.isNotEmpty() && headerToken != requiredToken) {
                    sendJson(out, 401, JSONObject().put("ok", false).put("error", "Неверный PIN / токен моста UniHome"))
                    return
                }

                val bodyBytes = if (contentLength in 1..2_000_000) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    buf
                } else ByteArray(0)

                when (path) {
                    "/api/unihome/ping" -> {
                        sendJson(
                            out,
                            200,
                            JSONObject()
                                .put("ok", true)
                                .put("app", "UniHome")
                                .put("version", BuildConfig.VERSION_NAME)
                                .put("devicesCount", repository.latestDevices.size)
                                .put("scenariosCount", repository.latestScenarios.size)
                        )
                    }
                    "/api/unihome/devices" -> {
                        sendJson(out, 200, commandExecutor.getDevicesSummaryJson())
                    }
                    "/api/unihome/command" -> {
                        val req = JSONObject(String(bodyBytes, Charsets.UTF_8).ifBlank { "{}" })
                        val phrase = req.optString("phrase", "").trim()
                        val result = if (phrase.isNotEmpty()) {
                            commandExecutor.executePhrase(phrase)
                        } else {
                            commandExecutor.executeStructured(
                                action = req.optString("action", "status"),
                                target = req.optString("target", ""),
                                value = req.optString("value", "").ifBlank { null },
                                homeHint = req.optString("home", "").ifBlank { null }
                            )
                        }
                        sendJson(
                            out,
                            200,
                            JSONObject()
                                .put("ok", result.ok)
                                .put("message", result.message)
                                .put("matchedCount", result.matchedNames.size)
                        )
                    }
                    else -> sendJson(out, 404, JSONObject().put("ok", false).put("error", "Not found"))
                }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: java.io.EOFException) {
            } catch (e: Exception) {
                try {
                    sendJson(sock.getOutputStream(), 500, JSONObject().put("ok", false).put("error", e.message ?: "Error"))
                } catch (_: Throwable) {}
            } catch (_: Throwable) {
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString("UTF-8")
    }

    private fun sendJson(out: java.io.OutputStream, status: Int, obj: JSONObject) {
        val body = obj.toString().toByteArray(Charsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 $status OK\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(hdr)
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    companion object {
        fun getLocalIpv4(): String? {
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in ifaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val s = addr.hostAddress ?: continue
                            if (!s.startsWith("169.254.")) return s
                        }
                    }
                }
            } catch (_: Exception) {}
            return null
        }
    }
}
