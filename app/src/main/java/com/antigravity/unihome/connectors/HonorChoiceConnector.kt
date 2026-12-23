package com.antigravity.unihome.connectors

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.antigravity.unihome.model.*
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class DiscoveredHonorDevice(
    val id: String,
    val name: String,
    val brandLine: String, // "Honor" or "Honor Choice"
    val category: DeviceCategory,
    val localIp: String = "",
    val bleAddress: String = "",
    val modelName: String = "",
    val protocol: String = "Wi-Fi / HiLink",
    val rssi: Int? = null
)

/**
 * Honor & Honor Choice connector:
 * Discovers Honor / Honor Choice smart home devices via:
 * 1. Local LAN mDNS (`_hilink._tcp.`, `_honor._tcp.`, `_matter._tcp.`, `_http._tcp.`)
 * 2. Bluetooth LE scan (Honor Choice lamps, sensors, scales, kettles, audio & HiLink BLE devices)
 * Also supports manual addition and local reachability probing.
 */
class HonorChoiceConnector {

    suspend fun discoverDevices(
        context: Context,
        durationMs: Long = 3500L
    ): List<DiscoveredHonorDevice> = coroutineScope {
        val mdnsJob = async(Dispatchers.IO) { scanMdns(context, durationMs) }
        val bleJob = async(Dispatchers.IO) { scanBle(context, durationMs) }
        val combined = LinkedHashMap<String, DiscoveredHonorDevice>()
        (mdnsJob.await() + bleJob.await()).forEach { dev ->
            val key = dev.localIp.ifBlank { dev.bleAddress.ifBlank { dev.id } }
            combined.putIfAbsent(key, dev)
        }
        combined.values.sortedBy { it.name.lowercase() }
    }

    private suspend fun scanMdns(context: Context, durationMs: Long): List<DiscoveredHonorDevice> {
        val found = ConcurrentHashMap<String, DiscoveredHonorDevice>()
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return emptyList()

        val serviceTypes = listOf("_hilink._tcp.", "_honor._tcp.", "_matter._tcp.", "_http._tcp.")
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        for (st in serviceTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    runCatching { nsd.stopServiceDiscovery(this) }
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    val rawName = serviceInfo.serviceName.orEmpty()
                    val isExplicitHonorType = st.contains("hilink") || st.contains("honor")
                    if (!isExplicitHonorType && !matchesHonorKeywords(rawName)) return
                    runCatching {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = info.host?.hostAddress?.trim().orEmpty()
                                if (host.isBlank() || host.contains(':')) return
                                val name = info.serviceName.orEmpty().ifBlank { "Honor ($host)" }
                                val brand = detectBrandLine(name)
                                val proto = when {
                                    st.contains("matter") -> "Matter (LAN)"
                                    st.contains("hilink") -> "HiLink (Wi-Fi)"
                                    else -> "Wi-Fi / LAN"
                                }
                                found[host] = DiscoveredHonorDevice(
                                    id = "lan_${host.replace('.', '_')}",
                                    name = name,
                                    brandLine = brand,
                                    category = inferCategory(name),
                                    localIp = host,
                                    modelName = brand,
                                    protocol = proto
                                )
                            }
                        })
                    }
                }
            }
            if (runCatching { nsd.discoverServices(st, NsdManager.PROTOCOL_DNS_SD, listener) }.isSuccess) {
                listeners.add(listener)
            }
        }

        delay(durationMs)
        listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        return found.values.toList()
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanBle(context: Context, durationMs: Long): List<DiscoveredHonorDevice> {
        val found = ConcurrentHashMap<String, DiscoveredHonorDevice>()
        val btManager = runCatching {
            context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        }.getOrNull() ?: return emptyList()
        val adapter = btManager.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull() ?: return emptyList()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val devName = runCatching {
                    result.scanRecord?.deviceName ?: result.device?.name
                }.getOrNull().orEmpty().trim()
                val addr = result.device?.address?.trim().orEmpty()
                if (addr.isBlank() || devName.isBlank()) return
                if (!matchesHonorKeywords(devName)) return

                val brand = detectBrandLine(devName)
                found[addr] = DiscoveredHonorDevice(
                    id = "ble_${addr.replace(":", "").lowercase()}",
                    name = devName,
                    brandLine = brand,
                    category = inferCategory(devName),
                    bleAddress = addr,
                    modelName = brand,
                    protocol = "Bluetooth LE",
                    rssi = result.rssi
                )
            }
        }

        val started = runCatching {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, callback)
            true
        }.getOrDefault(false)

        if (started) {
            delay(durationMs)
            runCatching { scanner.stopScan(callback) }
        }
        return found.values.toList()
    }

    suspend fun buildUnifiedDevices(savedConfigs: List<HonorDeviceConfig>): List<UnifiedDevice> =
        withContext(Dispatchers.IO) {
            savedConfigs.map { cfg ->
                val lanReachable = if (cfg.localIp.isNotBlank()) isHostReachable(cfg.localIp) else false
                val isOnline = lanReachable || cfg.bleAddress.isNotBlank()
                val subtitle = buildString {
                    append(cfg.brandLine)
                    if (cfg.protocol.isNotBlank()) append(" · ${cfg.protocol}")
                    if (cfg.localIp.isNotBlank()) append(" · ${cfg.localIp}")
                    else if (cfg.bleAddress.isNotBlank()) append(" · ${cfg.bleAddress}")
                }
                UnifiedDevice(
                    uid = "honor_${cfg.id}",
                    name = cfg.name,
                    home = cfg.home,
                    room = cfg.room.ifBlank { "Гостиная" },
                    category = cfg.category,
                    primarySource = Ecosystem.HONOR_CHOICE,
                    linkedSources = listOf(
                        DeviceSourceBinding(
                            ecosystem = Ecosystem.HONOR_CHOICE,
                            externalId = cfg.id,
                            rawName = cfg.name,
                            model = cfg.modelName.ifBlank { cfg.brandLine },
                            extraParams = buildMap {
                                put("brand", cfg.brandLine)
                                if (cfg.localIp.isNotBlank()) put("ip", cfg.localIp)
                                if (cfg.bleAddress.isNotBlank()) put("ble", cfg.bleAddress)
                            }
                        )
                    ),
                    isOnline = isOnline,
                    statusText = subtitle,
                    canToggle = false
                )
            }
        }

    private fun isHostReachable(ip: String): Boolean = runCatching {
        for (port in listOf(80, 443, 8080, 55443)) {
            val ok = runCatching {
                Socket().use { s ->
                    s.connect(InetSocketAddress(ip, port), 500)
                    true
                }
            }.getOrDefault(false)
            if (ok) return@runCatching true
        }
        false
    }.getOrDefault(false)

    companion object {
        fun matchesHonorKeywords(raw: String): Boolean {
            val s = raw.lowercase()
            return s.contains("honor") ||
                s.contains("choice") ||
                s.contains("hilink") ||
                s.contains("aispace") ||
                s.contains("magichome")
        }

        fun detectBrandLine(raw: String): String {
            return if (raw.contains("choice", ignoreCase = true)) "Honor Choice" else "Honor"
        }

        fun inferCategory(raw: String): DeviceCategory {
            val s = raw.lowercase()
            return when {
                s.contains("lamp") || s.contains("light") || s.contains("bulb") || s.contains("ламп") -> DeviceCategory.LIGHT
                s.contains("vac") || s.contains("robot") || s.contains("пылесос") -> DeviceCategory.VACUUM
                s.contains("cam") || s.contains("камер") -> DeviceCategory.CAMERA
                s.contains("plug") || s.contains("socket") || s.contains("розет") -> DeviceCategory.SOCKET
                s.contains("purif") || s.contains("humid") || s.contains("air") || s.contains("увлаж") || s.contains("очист") -> DeviceCategory.CLIMATE_AC
                s.contains("router") || s.contains("hub") || s.contains("gw") || s.contains("роутер") -> DeviceCategory.HUB
                s.contains("speaker") || s.contains("earbud") || s.contains("колонк") -> DeviceCategory.SPEAKER
                s.contains("sensor") || s.contains("scale") || s.contains("датчик") -> DeviceCategory.SENSOR
                s.contains("lock") || s.contains("замок") -> DeviceCategory.DOOR_LOCK
                else -> DeviceCategory.OTHER
            }
        }
    }
}
