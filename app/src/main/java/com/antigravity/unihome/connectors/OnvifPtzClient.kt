package com.antigravity.unihome.connectors

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

data class DiscoveredOnvifCamera(
    val ip: String,
    val xAddr: String,
    val label: String
)

class OnvifPtzClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val soapMediaType = "application/soap+xml; charset=utf-8".toMediaType()

    /**
     * WS-Discovery UDP multicast probe (239.255.255.250:3702) for ONVIF cameras
     * on the local Wi-Fi or routed VPN subnet (works for Tenda TDSEE CP/CH/CT, etc.).
     */
    suspend fun discoverOnvifCameras(timeoutMs: Int = 2800): List<DiscoveredOnvifCamera> =
        withContext(Dispatchers.IO) {
            val results = linkedMapOf<String, DiscoveredOnvifCamera>()
            val probeXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
                    xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
                    xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
                    xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
                  <e:Header>
                    <w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID>
                    <w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
                    <w:Action a:mustUnderstand="true" xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>
                  </e:Header>
                  <e:Body>
                    <d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe>
                  </e:Body>
                </e:Envelope>
            """.trimIndent()

            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 700
                    socket.broadcast = true
                    val data = probeXml.toByteArray(Charsets.UTF_8)
                    val addr = InetAddress.getByName("239.255.255.250")
                    socket.send(DatagramPacket(data, data.size, addr, 3702))

                    val endAt = System.currentTimeMillis() + timeoutMs
                    val buf = ByteArray(8192)
                    while (System.currentTimeMillis() < endAt) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                            val xml = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val ip = packet.address.hostAddress ?: continue
                            val xAddr = Regex("<[^:>]*XAddrs[^>]*>([^<]+)<").find(xml)
                                ?.groupValues?.get(1)?.trim()?.split(" ")?.firstOrNull()
                                ?: "http://$ip:80/onvif/device_service"
                            val scopes = Regex("<[^:>]*Scopes[^>]*>([^<]+)<").find(xml)
                                ?.groupValues?.get(1).orEmpty()
                            val nameMatch = Regex("onvif://www\\.onvif\\.org/name/([^\\s]+)").find(scopes)
                                ?.groupValues?.get(1)
                            val label = nameMatch?.replace("%20", " ") ?: "ONVIF Камера ($ip)"
                            results[ip] = DiscoveredOnvifCamera(ip = ip, xAddr = xAddr, label = label)
                        } catch (_: Exception) {
                            // timeout tick
                        }
                    }
                }
            }
            results.values.toList()
        }

    /**
     * Queries ONVIF Media service for profile token and RTSP Stream URI.
     */
    suspend fun fetchRtspStreamUri(
        onvifUrl: String,
        username: String,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val mediaUrl = resolveServiceUrl(onvifUrl, "media_service")
            val profilesXml = sendSoap(
                mediaUrl,
                username,
                password,
                """<trt:GetProfiles xmlns:trt="http://www.onvif.org/ver10/media/wsdl"/>"""
            )
            val profileToken = Regex("""token="([^"]+)"""").find(profilesXml)?.groupValues?.get(1)
                ?: "Profile_1"

            val streamXml = sendSoap(
                mediaUrl,
                username,
                password,
                """
                <trt:GetStreamUri xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
                    xmlns:tt="http://www.onvif.org/ver10/schema">
                  <trt:StreamSetup>
                    <tt:Stream>RTP-Unicast</tt:Stream>
                    <tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport>
                  </trt:StreamSetup>
                  <trt:ProfileToken>$profileToken</trt:ProfileToken>
                </trt:GetStreamUri>
                """.trimIndent()
            )
            val uri = Regex("<[^:>]*Uri[^>]*>([^<]+)<").find(streamXml)?.groupValues?.get(1)?.trim()
                ?: throw IllegalStateException("ONVIF не вернул RTSP URI")
            if (username.isNotBlank() && !uri.contains("@")) {
                uri.replaceFirst("rtsp://", "rtsp://$username:$password@")
            } else {
                uri
            }
        }
    }

    /**
     * Sends ONVIF ContinuousMove PTZ command (panX in -1..1, tiltY in -1..1) and auto-stops.
     */
    suspend fun movePtzStep(
        onvifUrl: String,
        username: String,
        password: String,
        panX: Float,
        tiltY: Float,
        durationMs: Long = 450L
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(onvifUrl.isNotBlank()) { "Укажите ONVIF URL камеры (например http://192.168.1.50:80/onvif/device_service)" }
            val ptzUrl = resolveServiceUrl(onvifUrl, "ptz_service")
            val mediaUrl = resolveServiceUrl(onvifUrl, "media_service")
            val profileToken = runCatching {
                val pXml = sendSoap(
                    mediaUrl, username, password,
                    """<trt:GetProfiles xmlns:trt="http://www.onvif.org/ver10/media/wsdl"/>"""
                )
                Regex("""token="([^"]+)"""").find(pXml)?.groupValues?.get(1)
            }.getOrNull() ?: "Profile_1"

            sendSoap(
                ptzUrl,
                username,
                password,
                """
                <tptz:ContinuousMove xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"
                    xmlns:tt="http://www.onvif.org/ver10/schema">
                  <tptz:ProfileToken>$profileToken</tptz:ProfileToken>
                  <tptz:Velocity>
                    <tt:PanTilt x="$panX" y="$tiltY"/>
                  </tptz:Velocity>
                </tptz:ContinuousMove>
                """.trimIndent()
            )
            Thread.sleep(durationMs)
            sendSoap(
                ptzUrl,
                username,
                password,
                """
                <tptz:Stop xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
                  <tptz:ProfileToken>$profileToken</tptz:ProfileToken>
                  <tptz:PanTilt>true</tptz:PanTilt>
                  <tptz:Zoom>true</tptz:Zoom>
                </tptz:Stop>
                """.trimIndent()
            )
            Unit
        }
    }

    private fun resolveServiceUrl(base: String, serviceName: String): String {
        val clean = base.trim()
        return if (clean.contains("device_service", ignoreCase = true)) {
            clean.replace("device_service", serviceName, ignoreCase = true)
        } else {
            clean
        }
    }

    private fun sendSoap(url: String, user: String, pass: String, bodyXml: String): String {
        val securityHeader = if (user.isNotBlank()) buildWsSecurityHeader(user, pass) else ""
        val envelope = """
            <?xml version="1.0" encoding="UTF-8"?>
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope">
              <s:Header>$securityHeader</s:Header>
              <s:Body>$bodyXml</s:Body>
            </s:Envelope>
        """.trimIndent()

        val req = Request.Builder()
            .url(url)
            .post(envelope.toRequestBody(soapMediaType))
            .build()
        client.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && !txt.contains("Envelope")) {
                throw IllegalStateException("ONVIF HTTP ${resp.code}")
            }
            return txt
        }
    }

    private fun buildWsSecurityHeader(user: String, pass: String): String {
        val nonceBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val nonceB64 = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(nonceBytes)
        sha1.update(created.toByteArray(Charsets.UTF_8))
        sha1.update(pass.toByteArray(Charsets.UTF_8))
        val digest = Base64.encodeToString(sha1.digest(), Base64.NO_WRAP)

        return """
            <Security s:mustUnderstand="1" xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd">
              <UsernameToken>
                <Username>$user</Username>
                <Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$digest</Password>
                <Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">$nonceB64</Nonce>
                <Created xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">$created</Created>
              </UsernameToken>
            </Security>
        """.trimIndent()
    }
}
