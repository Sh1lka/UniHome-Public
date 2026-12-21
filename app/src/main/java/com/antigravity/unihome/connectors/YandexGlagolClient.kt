package com.antigravity.unihome.connectors

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.SpeakerPlaybackState
import com.antigravity.unihome.model.UnifiedDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class SpeakerLiveState(
    val quasarDeviceId: String,
    val isPlaying: Boolean,
    val aliceState: String,
    val isActive: Boolean,
    val trackTitle: String = "",
    val trackSubtitle: String = "",
    val coverUrl: String = "",
    val durationSec: Double = 0.0,
    val progressSec: Double = 0.0,
    val volume: Double? = null,
    val hasNext: Boolean = true,
    val hasPrev: Boolean = true,
    val entityTitle: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toPlaybackState(): SpeakerPlaybackState = SpeakerPlaybackState(
        isPlaying = isPlaying,
        aliceState = aliceState,
        trackTitle = trackTitle,
        artistName = trackSubtitle,
        coverUrl = coverUrl,
        durationSec = durationSec,
        progressSec = progressSec,
        volume = volume,
        hasNext = hasNext,
        hasPrev = hasPrev,
        entityTitle = entityTitle,
        updatedAtMs = updatedAtMs
    )

    fun formatStatusLabel(): String {
        val track = listOf(trackTitle, trackSubtitle)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString(" — ")
        return when {
            isPlaying && track.isNotBlank() -> "▶ $track"
            isPlaying -> "▶ Играет"
            aliceState.equals("SPEAKING", ignoreCase = true) -> "🎙 Алиса говорит"
            aliceState.equals("LISTENING", ignoreCase = true) -> "🎙 Алиса слушает"
            aliceState.equals("BUSY", ignoreCase = true) -> "🎙 Алиса отвечает"
            track.isNotBlank() -> "⏸ $track"
            else -> "Ожидает"
        }
    }
}

/**
 * Pure JVM-testable parser for Yandex Glagol local WebSocket state payloads (`wss://<ip>:1961`).
 */
object YandexGlagolParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun normalizeCoverUri(rawUri: String?): String {
        val clean = rawUri?.trim().orEmpty()
        if (clean.isBlank()) return ""
        val sized = clean.replace("%%", "400x400")
        return when {
            sized.startsWith("https://", ignoreCase = true) -> sized
            sized.startsWith("http://", ignoreCase = true) -> "https://" + sized.removePrefix("http://")
            sized.startsWith("//") -> "https:$sized"
            else -> "https://$sized"
        }
    }

    fun buildCommandPayload(
        command: String,
        volume: Double? = null,
        text: String? = null
    ): String = buildJsonObject {
        put("command", command)
        if (volume != null) {
            val clamped = kotlin.math.round(volume.coerceIn(0.0, 1.0) * 100.0) / 100.0
            put("volume", clamped)
        }
        if (text != null) {
            put("text", text)
        }
    }.toString()

    fun parseStateJson(quasarDeviceId: String, rawJson: String, nowMs: Long = System.currentTimeMillis()): SpeakerLiveState? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val state = root["state"]?.takeIf { it !is JsonNull }?.jsonObject ?: return null

        val playing = state["playing"]?.jsonPrimitive?.booleanOrNull ?: false
        val aliceState = state["aliceState"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
        val volume = state["volume"]?.jsonPrimitive?.doubleOrNull
        val playerState = state["playerState"]?.takeIf { it !is JsonNull }?.jsonObject
        val extra = playerState?.get("extra")?.takeIf { it !is JsonNull }?.jsonObject
        val entityInfo = playerState?.get("entityInfo")?.takeIf { it !is JsonNull }?.jsonObject

        val title = playerState?.get("title")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extra?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val subtitle = playerState?.get("subtitle")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extra?.get("subtitle")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawCover = extra?.get("coverURI")?.jsonPrimitive?.contentOrNull
            ?: extra?.get("coverUri")?.jsonPrimitive?.contentOrNull
            ?: playerState?.get("coverURI")?.jsonPrimitive?.contentOrNull
            ?: extra?.get("ogImage")?.jsonPrimitive?.contentOrNull
        val coverUrl = normalizeCoverUri(rawCover)
        val durationSec = playerState?.get("duration")?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0) ?: 0.0
        val progressSec = playerState?.get("progress")?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0) ?: 0.0
        val hasNext = playerState?.get("hasNext")?.jsonPrimitive?.booleanOrNull ?: true
        val hasPrev = playerState?.get("hasPrev")?.jsonPrimitive?.booleanOrNull ?: true
        val stateType = extra?.get("stateType")?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
        val entityTitle = entityInfo?.get("description")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: entityInfo?.get("title")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            ?: when (stateType) {
                "music" -> "Яндекс Музыка"
                "radio" -> "Радио"
                "video" -> "Видео"
                "podcast" -> "Подкаст"
                else -> ""
            }

        val aliceBusy = aliceState == "SPEAKING" || aliceState == "LISTENING" || aliceState == "BUSY"
        val isActive = playing || aliceBusy

        return SpeakerLiveState(
            quasarDeviceId = quasarDeviceId,
            isPlaying = playing,
            aliceState = aliceState.ifBlank { "IDLE" },
            isActive = isActive,
            trackTitle = title,
            trackSubtitle = subtitle,
            coverUrl = coverUrl,
            durationSec = durationSec,
            progressSec = progressSec,
            volume = volume,
            hasNext = hasNext,
            hasPrev = hasPrev,
            entityTitle = entityTitle,
            updatedAtMs = nowMs
        )
    }

    /**
     * Extracts `(quasarDeviceId, platform)` from Yandex IoT `external_id`, e.g.:
     * `"FF98F029E314B9D073CF4A4B.yandexmini"` -> `("FF98F029E314B9D073CF4A4B", "yandexmini")`.
     */
    fun parseQuasarExternalId(extId: String): Pair<String, String>? {
        val clean = extId.trim()
        val dot = clean.indexOf('.')
        if (dot <= 3 || dot >= clean.length - 2) return null
        return clean.substring(0, dot) to clean.substring(dot + 1)
    }
}

/**
 * Local Yandex Station / Mini Glagol client (`_yandexio._tcp.` mDNS + `quasar.yandex.ru/glagol/token`
 * + `wss://<speaker-ip>:1961`).
 * Probes live playback (`playing`, `aliceState`, `playerState.title`) in ~50ms on LAN and supports
 * instant local `stop` commands.
 */
class YandexGlagolClient(context: Context? = null) {
    companion object {
        private const val TAG = "UniHomeGlagol"
        private const val SERVICE_TYPE = "_yandexio._tcp."
        private const val TOKEN_TTL_MS = 10L * 60_000L
    }

    private data class Endpoint(val ip: String, val port: Int, val platform: String = "")
    private data class CachedJwt(val token: String, val fetchedAtMs: Long)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val discoveredEndpoints = ConcurrentHashMap<String, Endpoint>()
    private val tokenCache = ConcurrentHashMap<String, CachedJwt>()
    private var nsdManager: NsdManager? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var lastCloudListFetchMs: Long = 0L

    private val cloudClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    // LAN-only WebSocket client accepting the speaker's self-signed Glagol certificate
    private val localWsClient: OkHttpClient by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
        }
        OkHttpClient.Builder()
            .sslSocketFactory(sslCtx.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    init {
        if (context != null) {
            startMdnsDiscovery(context.applicationContext)
        }
    }

    @Suppress("DEPRECATION")
    private fun startMdnsDiscovery(appCtx: Context) {
        runCatching {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                multicastLock = wm.createMulticastLock("UniHomeGlagol").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            val mgr = appCtx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    safeLog("mDNS discovery started for $regType")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    safeLog("mDNS serviceFound name=${serviceInfo.serviceName} type=${serviceInfo.serviceType}")
                    runCatching {
                        mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                                safeLog("mDNS resolveFailed name=${si.serviceName} code=$errorCode")
                            }
                            override fun onServiceResolved(si: NsdServiceInfo) {
                                val host = si.host?.hostAddress?.takeIf { it.isNotBlank() } ?: return
                                val port = si.port.takeIf { it > 0 } ?: 1961
                                val attrs = si.attributes
                                val did = attrs["deviceId"]?.let { String(it, Charsets.UTF_8) }?.trim()
                                    ?: si.serviceName.substringAfterLast('-').trim()
                                val platform = attrs["platform"]?.let { String(it, Charsets.UTF_8) }?.trim().orEmpty()
                                if (did.isNotBlank()) {
                                    discoveredEndpoints[did.uppercase()] = Endpoint(host, port, platform)
                                    safeLog("mDNS resolved speaker did=$did platform=$platform at $host:$port")
                                }
                            }
                        })
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    safeLog("mDNS startDiscoveryFailed code=$errorCode")
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            discoveryListener = listener
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { e ->
            safeLog("mDNS init error: ${e.message}")
        }
    }

    /**
     * Probes all Yandex speakers in parallel over LAN Glagol WebSocket and returns a map of
     * `quasarDeviceId -> SpeakerLiveState`.
     */
    suspend fun probeSpeakers(
        rawOAuthToken: String,
        webCookies: String?,
        speakers: List<UnifiedDevice>
    ): Map<String, SpeakerLiveState> = withContext(Dispatchers.IO) {
        val oauth = com.antigravity.unihome.data.DeviceMerger.extractYandexToken(rawOAuthToken)
        if (speakers.isEmpty() || (oauth.isBlank() && webCookies.isNullOrBlank())) {
            return@withContext emptyMap()
        }

        val now = System.currentTimeMillis()
        if (discoveredEndpoints.isEmpty() || now - lastCloudListFetchMs > 5L * 60_000L) {
            refreshGlagolDeviceList(oauth, webCookies)
            lastCloudListFetchMs = now
        }

        val targets = speakers.mapNotNull { sp ->
            val extId = sp.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id").orEmpty()
            val parsed = YandexGlagolParser.parseQuasarExternalId(extId) ?: return@mapNotNull null
            val (did, platform) = parsed
            val ep = discoveredEndpoints[did.uppercase()] ?: return@mapNotNull null
            Triple(did, ep.platform.ifBlank { platform }, ep)
        }
        safeLog("probeSpeakers: speakers=${speakers.size} discovered=${discoveredEndpoints.keys} matchedTargets=${targets.size} hasCookies=${!webCookies.isNullOrBlank()}")
        if (targets.isEmpty()) return@withContext emptyMap()

        val results = ConcurrentHashMap<String, SpeakerLiveState>()
        coroutineScope {
            targets.map { (did, platform, ep) ->
                async {
                    val jwt = getOrFetchGlagolToken(oauth, webCookies, did, platform) ?: return@async
                    val state = querySpeakerViaWebSocket(did, ep.ip, ep.port, jwt)
                    if (state != null) {
                        results[did.uppercase()] = state
                        safeLog("Speaker [$did] at ${ep.ip}:${ep.port} -> playing=${state.isPlaying} alice=${state.aliceState} active=${state.isActive} label=${state.formatStatusLabel()}")
                    }
                }
            }.awaitAll()
        }
        results
    }

    /**
     * Probes a single Yandex speaker over LAN Glagol WebSocket in ~50ms.
     */
    suspend fun probeSingleSpeaker(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice
    ): SpeakerLiveState? = withContext(Dispatchers.IO) {
        val oauth = com.antigravity.unihome.data.DeviceMerger.extractYandexToken(rawOAuthToken)
        if (oauth.isBlank() && webCookies.isNullOrBlank()) return@withContext null
        val extId = speaker.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id").orEmpty()
        val (did, platform) = YandexGlagolParser.parseQuasarExternalId(extId) ?: return@withContext null
        val ep = discoveredEndpoints[did.uppercase()] ?: run {
            refreshGlagolDeviceList(oauth, webCookies)
            discoveredEndpoints[did.uppercase()]
        } ?: return@withContext null
        val jwt = getOrFetchGlagolToken(oauth, webCookies, did, ep.platform.ifBlank { platform })
            ?: return@withContext null
        querySpeakerViaWebSocket(did, ep.ip, ep.port, jwt)
    }

    /**
     * Sends an instant local Glagol command (`play`, `stop`, `next`, `prev`, `setVolume`, `sendText`)
     * over LAN WebSocket (`wss://<ip>:1961`) and returns the latest speaker state if received.
     */
    suspend fun sendLocalCommand(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice,
        payloadJson: String
    ): Result<SpeakerLiveState?> = withContext(Dispatchers.IO) {
        runCatching {
            val oauth = com.antigravity.unihome.data.DeviceMerger.extractYandexToken(rawOAuthToken)
            val extId = speaker.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id").orEmpty()
            val (did, platform) = YandexGlagolParser.parseQuasarExternalId(extId)
                ?: throw IllegalStateException("Нет Glagol ID колонки")
            val ep = discoveredEndpoints[did.uppercase()] ?: run {
                refreshGlagolDeviceList(oauth, webCookies)
                discoveredEndpoints[did.uppercase()]
            } ?: throw IllegalStateException("Колонка не найдена в локальной сети Wi-Fi")
            val jwt = getOrFetchGlagolToken(oauth, webCookies, did, ep.platform.ifBlank { platform })
                ?: throw IllegalStateException("Не удалось получить Glagol-токен")

            val (ok, freshState) = sendWebSocketCommand(did, ep.ip, ep.port, jwt, payloadJson)
            require(ok) { "Колонка не ответила локально" }
            safeLog("Local Glagol cmd=$payloadJson sent to $did (${ep.ip}:${ep.port})")
            freshState
        }
    }

    suspend fun sendLocalStop(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice
    ): Result<Unit> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("stop")
    ).map { Unit }

    suspend fun sendLocalPlay(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice
    ): Result<SpeakerLiveState?> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("play")
    )

    suspend fun sendLocalNext(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice
    ): Result<SpeakerLiveState?> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("next")
    )

    suspend fun sendLocalPrev(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice
    ): Result<SpeakerLiveState?> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("prev")
    )

    suspend fun sendLocalSetVolume(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice,
        volume01: Double
    ): Result<SpeakerLiveState?> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("setVolume", volume = volume01)
    )

    suspend fun sendLocalTextCommand(
        rawOAuthToken: String,
        webCookies: String?,
        speaker: UnifiedDevice,
        text: String
    ): Result<SpeakerLiveState?> = sendLocalCommand(
        rawOAuthToken, webCookies, speaker, YandexGlagolParser.buildCommandPayload("sendText", text = text)
    )

    private fun refreshGlagolDeviceList(oauth: String, webCookies: String?) {
        val urls = listOf(
            "https://quasar.yandex.ru/glagol/device_list",
            "https://iot.quasar.yandex.ru/m/v3/user/devices"
        )
        for (url in urls) {
            val res = runCatching {
                val rb = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .get()
                if (url.contains("quasar.yandex.ru/glagol") && oauth.isNotBlank()) {
                    rb.header("Authorization", "OAuth $oauth")
                }
                if (!webCookies.isNullOrBlank()) {
                    rb.header("Cookie", webCookies)
                }
                cloudClient.newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        safeLog("GET $url -> HTTP ${resp.code} body=${txt.take(160)}")
                        return@use false
                    }
                    val root = json.parseToJsonElement(txt).jsonObject
                    val arr = root["devices"]?.jsonArray
                    safeLog("GET $url -> HTTP 200 devices=${arr?.size} sample=${txt.take(260)}")
                    if (arr == null) return@use false
                    var found = 0
                    for (el in arr) {
                        val obj = el.jsonObject
                        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                        val platform = obj["platform"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val net = obj["networkInfo"]?.takeIf { it !is JsonNull }?.jsonObject
                        val ip = net?.get("ip_addresses")?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                        val port = net?.get("external_port")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: 1961
                        if (!ip.isNullOrBlank()) {
                            discoveredEndpoints[id.uppercase()] = Endpoint(ip, port, platform)
                            found++
                        }
                    }
                    if (found > 0) safeLog("Glagol device_list discovered $found LAN speaker(s)")
                    found > 0
                }
            }.getOrDefault(false)
            if (res) break
        }
    }

    private fun getOrFetchGlagolToken(
        oauth: String,
        webCookies: String?,
        deviceId: String,
        platform: String
    ): String? {
        val cached = tokenCache[deviceId]
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.fetchedAtMs < TOKEN_TTL_MS) {
            return cached.token
        }
        val url = "https://quasar.yandex.ru/glagol/token?device_id=$deviceId&platform=$platform"
        val attempts = buildList {
            if (oauth.isNotBlank()) add("oauth")
            if (!webCookies.isNullOrBlank()) add("cookie")
        }
        for (mode in attempts) {
            val tok = runCatching {
                val rb = Request.Builder().url(url).get()
                if (mode == "oauth") rb.header("Authorization", "OAuth $oauth")
                else rb.header("Cookie", webCookies!!)
                cloudClient.newCall(rb.build()).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        safeLog("glagol/token($mode, $deviceId) -> HTTP ${resp.code}")
                        return@use null
                    }
                    json.parseToJsonElement(txt).jsonObject["token"]?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull()
            if (!tok.isNullOrBlank()) {
                tokenCache[deviceId] = CachedJwt(tok, now)
                return tok
            }
        }
        return null
    }

    private suspend fun querySpeakerViaWebSocket(
        did: String,
        ip: String,
        port: Int,
        jwt: String
    ): SpeakerLiveState? {
        val deferred = CompletableDeferred<SpeakerLiveState?>()
        val req = Request.Builder().url("wss://$ip:$port/").build()
        val ws = localWsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val msg = """{"conversationToken":"$jwt","id":"${UUID.randomUUID()}","sentTime":${System.currentTimeMillis()},"payload":{"command":"ping"}}"""
                webSocket.send(msg)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val parsed = YandexGlagolParser.parseStateJson(did, text)
                if (parsed != null && !deferred.isCompleted) {
                    deferred.complete(parsed)
                    webSocket.close(1000, "done")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!deferred.isCompleted) deferred.complete(null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        })
        val res = withTimeoutOrNull(2_200L) { deferred.await() }
        runCatching { ws.cancel() }
        return res
    }

    private suspend fun sendWebSocketCommand(
        did: String,
        ip: String,
        port: Int,
        jwt: String,
        payloadJson: String
    ): Pair<Boolean, SpeakerLiveState?> {
        val sentDeferred = CompletableDeferred<Boolean>()
        val stateDeferred = CompletableDeferred<SpeakerLiveState?>()
        val req = Request.Builder().url("wss://$ip:$port/").build()
        val ws = localWsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val msg = """{"conversationToken":"$jwt","id":"${UUID.randomUUID()}","sentTime":${System.currentTimeMillis()},"payload":$payloadJson}"""
                val sent = webSocket.send(msg)
                if (!sentDeferred.isCompleted) sentDeferred.complete(sent)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val parsed = YandexGlagolParser.parseStateJson(did, text)
                if (parsed != null && !stateDeferred.isCompleted) {
                    stateDeferred.complete(parsed)
                }
                webSocket.close(1000, "ok")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!sentDeferred.isCompleted) sentDeferred.complete(false)
                if (!stateDeferred.isCompleted) stateDeferred.complete(null)
            }
        })
        val ok = withTimeoutOrNull(2_000L) { sentDeferred.await() } ?: false
        val state = if (ok) withTimeoutOrNull(450L) { stateDeferred.await() } else null
        runCatching { ws.close(1000, "done") }
        return ok to state
    }

    private fun safeLog(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
