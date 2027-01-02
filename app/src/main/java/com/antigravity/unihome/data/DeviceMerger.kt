package com.antigravity.unihome.data

import com.antigravity.unihome.model.*
import java.util.Base64

/**
 * Pure, framework-independent smart home device merging, deduplication,
 * and drag-and-drop placement engine (100% unit-testable on JVM).
 */
object DeviceMerger {
    fun normalizeName(raw: String): String =
        raw.lowercase()
            .replace(Regex("[^a-zа-яё0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun placementKeyForName(name: String): String = "name:${normalizeName(name)}"

    /**
     * Collapses repeated consecutive button presses (e.g., ringing a doorbell multiple times in a row
     * within `windowSec` seconds) into a single visit and returns up to `maxCount` newest distinct timestamps.
     */
    fun deduplicateBurstTimestamps(
        timestampsSec: List<Long>,
        windowSec: Long = 120L,
        maxCount: Int = 3
    ): List<Long> {
        val sorted = timestampsSec.filter { it > 1_500_000_000L }.distinct().sortedDescending()
        if (sorted.isEmpty()) return emptyList()
        val distinctVisits = mutableListOf<Long>()
        var lastSeenInCurrentBurst: Long? = null
        for (ts in sorted) {
            val prev = lastSeenInCurrentBurst
            if (prev == null) {
                distinctVisits.add(ts)
                lastSeenInCurrentBurst = ts
            } else if (prev - ts <= windowSec) {
                // Still part of the same consecutive ringing burst; slide burst tail without adding a new visit
                lastSeenInCurrentBurst = ts
            } else {
                distinctVisits.add(ts)
                lastSeenInCurrentBurst = ts
            }
            if (distinctVisits.size >= maxCount) break
        }
        return distinctVisits
    }

    /**
     * Checks whether a Yandex IoT `external_id` embeds a Xiaomi `did` (Base64-encoded inside the
     * Mi Home skill token, e.g. `...` -> `100200300`) or directly equals a cloud ID.
     */
    fun yandexExtIdMatchesExternalId(yandexExtId: String, targetExternalId: String): Boolean {
        val ext = yandexExtId.trim()
        val target = targetExternalId.trim()
        if (ext.isBlank() || target.length < 6) return false
        if (ext.equals(target, ignoreCase = true)) return true
        val base = ext.substringBefore('.')
        if (base.length < 16) return false
        val decoder = Base64.getDecoder()
        for (offset in 0..3) {
            if (offset >= base.length) break
            var sub = base.substring(offset)
            val rem = sub.length % 4
            if (rem == 1) {
                sub = sub.dropLast(1)
            } else if (rem > 0) {
                sub += "=".repeat(4 - rem)
            }
            val decoded = runCatching {
                String(decoder.decode(sub), Charsets.ISO_8859_1)
            }.getOrNull() ?: continue
            if (decoded.contains(target, ignoreCase = false)) return true
        }
        return false
    }

    private fun hasMatchingHardwareBinding(a: UnifiedDevice, b: UnifiedDevice): Boolean {
        val pairs = listOf(a to b, b to a)
        for ((yaDev, otherDev) in pairs) {
            val yaExt = yaDev.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id")
                ?.takeIf { it.isNotBlank() } ?: continue
            for (src in otherDev.linkedSources) {
                if (src.ecosystem == Ecosystem.YANDEX) continue
                if (yandexExtIdMatchesExternalId(yaExt, src.externalId)) return true
            }
        }
        return false
    }

    private fun isGenericFactoryName(name: String): Boolean {
        val n = normalizeName(name)
        return n.startsWith("умная розетка") ||
            n.startsWith("mi smart plug") ||
            n.startsWith("smart plug") ||
            n == "mi control hub" ||
            n == "smart ir"
    }

    fun isSamePhysicalDevice(a: UnifiedDevice, b: UnifiedDevice): Boolean {
        if (a.uid == b.uid) return true
        if (!a.home.displayName.equals(b.home.displayName, ignoreCase = true)) return false
        if (hasMatchingHardwareBinding(a, b)) return true
        val na = normalizeName(a.name)
        val nb = normalizeName(b.name)
        if (na == nb && (na.length >= 4 || (a.category == b.category && na.length >= 2))) return true
        if (a.category == DeviceCategory.TV && b.category == DeviceCategory.TV) {
            val ipA = a.bindingFor(Ecosystem.GOOGLE_HOME)?.extraParams?.get("ip")?.trim().orEmpty()
            val ipB = b.bindingFor(Ecosystem.GOOGLE_HOME)?.extraParams?.get("ip")?.trim().orEmpty()
            if (ipA.isNotBlank() && ipA == ipB) return true
        }
        if ((na.contains("smart ir") || na.contains("ик пульт")) &&
            (nb.contains("smart ir") || nb.contains("ик пульт")) &&
            a.room.equals(b.room, ignoreCase = true)
        ) return true
        return false
    }

    private val multiGangExtIdRegex = Regex("^([a-zA-Z0-9]{12,})_(switch_\\d+|all)$")
    private val genericChannelLabelRegex = Regex("^(клавиша|розетка|кнопка|канал|switch)\\s*\\d+$")

    fun isGenericChannelLabel(label: String): Boolean {
        val n = normalizeName(label)
        return n.isBlank() || genericChannelLabelRegex.matches(n)
    }

    private fun extractTuyaBaseId(dev: UnifiedDevice): String {
        val fromBinding = dev.bindingFor(Ecosystem.TUYA)?.externalId?.trim().orEmpty()
        if (fromBinding.isNotBlank()) return fromBinding.lowercase()
        return when {
            dev.uid.startsWith("multigang_") -> dev.uid.removePrefix("multigang_").trim().lowercase()
            dev.uid.startsWith("tuya_") -> dev.uid.removePrefix("tuya_").trim().lowercase()
            else -> ""
        }
    }

    /**
     * Preserves custom channel labels (e.g. "Ванная", "Кухня", "USB", "ёлка") and Yandex channel IDs
     * from reference multi-gang cards (e.g. Synology cache or local cache) onto live Tuya multi-gang
     * devices whose Tuya Sharing response only provides generic "Клавиша N" / "Розетка N" labels,
     * while keeping 100% live `isOn` states from `liveDevices`.
     */
    fun enrichMultiGangChannelLabels(
        liveDevices: List<UnifiedDevice>,
        referenceDevices: List<UnifiedDevice>
    ): List<UnifiedDevice> {
        if (liveDevices.isEmpty() || referenceDevices.isEmpty()) return liveDevices
        val refByTuyaId = linkedMapOf<String, UnifiedDevice>()
        for (ref in referenceDevices) {
            if (ref.channels.size < 2) continue
            val hasCustomLabel = ref.channels.any { !isGenericChannelLabel(it.label) }
            if (!hasCustomLabel) continue
            val baseId = extractTuyaBaseId(ref)
            if (baseId.isBlank()) continue
            val existing = refByTuyaId[baseId]
            if (existing == null || ref.uid.startsWith("multigang_")) {
                refByTuyaId[baseId] = ref
            }
        }
        if (refByTuyaId.isEmpty()) return liveDevices

        return liveDevices.map { dev ->
            if (dev.channels.size < 2) return@map dev
            val baseId = extractTuyaBaseId(dev)
            val ref = if (baseId.isNotBlank()) refByTuyaId[baseId] else null
            if (ref == null) return@map dev

            val refChannelByCode = ref.channels.associateBy { it.code.lowercase() }
            val refOrderByCode = ref.channels.mapIndexed { idx, ch -> ch.code.lowercase() to idx }.toMap()

            var changed = false
            val enrichedChannels = dev.channels.map { ch ->
                val refCh = refChannelByCode[ch.code.lowercase()]
                if (refCh != null) {
                    val newLabel = if (isGenericChannelLabel(ch.label) && !isGenericChannelLabel(refCh.label)) {
                        changed = true
                        refCh.label
                    } else {
                        ch.label
                    }
                    val newYandexId = ch.yandexDeviceId.ifBlank { refCh.yandexDeviceId }
                    if (newYandexId != ch.yandexDeviceId) changed = true
                    ch.copy(label = newLabel, yandexDeviceId = newYandexId)
                } else {
                    ch
                }
            }.sortedWith(
                compareBy<SwitchChannel>(
                    { refOrderByCode[it.code.lowercase()] ?: 100 },
                    { it.code.removePrefix("switch_").toIntOrNull() ?: 99 }
                )
            )

            if (!changed && enrichedChannels == dev.channels) return@map dev

            val updatedName = if (isGenericFactoryName(dev.name) && !isGenericFactoryName(ref.name) && ref.name.isNotBlank()) {
                ref.name
            } else {
                dev.name
            }
            val updated = dev.copy(
                name = updatedName,
                channels = enrichedChannels,
                isOn = enrichedChannels.any { it.isOn }
            )
            updated.copy(
                statusText = if (updated.isOnline) updated.formatChannelsStatus() else "Не в сети"
            )
        }
    }

    /**
     * Consolidates a physical multi-gang wall switch (e.g., Tuya 4-gang S604 + its Yandex
     * `_switch_1..4` light endpoints and `_all` master endpoint) into a SINGLE UnifiedDevice
     * card containing interactive SwitchChannel buttons.
     */
    fun consolidateMultiGangSwitches(devices: List<UnifiedDevice>): List<UnifiedDevice> {
        val yandexGroups = linkedMapOf<String, MutableList<Pair<UnifiedDevice, String>>>()
        for (dev in devices) {
            val yaExt = dev.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_ext_id") ?: continue
            val m = multiGangExtIdRegex.matchEntire(yaExt.trim()) ?: continue
            val baseId = m.groupValues[1]
            val suffix = m.groupValues[2].lowercase()
            yandexGroups.getOrPut(baseId) { mutableListOf() }.add(dev to suffix)
        }

        val consumedUids = mutableSetOf<String>()
        val consolidatedCards = mutableListOf<UnifiedDevice>()

        for ((baseId, entries) in yandexGroups) {
            val channelEntries = entries.filter { it.second.startsWith("switch_") }
            if (channelEntries.size < 2) continue

            val home = channelEntries.first().first.home
            val masterYandex = entries.firstOrNull { it.second == "all" }?.first
            val tuyaParent = devices.firstOrNull { dev ->
                dev.bindingFor(Ecosystem.TUYA)?.externalId.equals(baseId, ignoreCase = true)
            }

            // Mark every constituent card consumed so none remain as separate duplicates
            entries.forEach { consumedUids.add(it.first.uid) }
            tuyaParent?.let { consumedUids.add(it.uid) }

            val tuyaChannelMap = tuyaParent?.channels?.associateBy { it.code }.orEmpty()
            val tuyaOnline = tuyaParent?.isOnline == true

            val builtChannels = channelEntries.map { (yaDev, swCode) ->
                val tuyaCh = tuyaChannelMap[swCode]
                val resolvedOn = when {
                    tuyaOnline && tuyaCh != null -> tuyaCh.isOn
                    yaDev.isOn != null -> yaDev.isOn
                    else -> tuyaCh?.isOn ?: false
                }
                SwitchChannel(
                    code = swCode,
                    label = yaDev.name,
                    isOn = resolvedOn,
                    yandexDeviceId = yaDev.bindingFor(Ecosystem.YANDEX)?.externalId.orEmpty(),
                    tuyaDeviceId = tuyaParent?.bindingFor(Ecosystem.TUYA)?.externalId ?: baseId
                )
            }.sortedBy { it.code.removePrefix("switch_").toIntOrNull() ?: 99 }

            val combinedSources = buildList {
                tuyaParent?.linkedSources?.let { addAll(it) }
                masterYandex?.linkedSources?.let { addAll(it) }
                if (masterYandex == null) {
                    channelEntries.firstOrNull()?.first?.linkedSources?.let { addAll(it) }
                }
            }.distinctBy { "${it.ecosystem}:${it.externalId}" }

            val anyOnline = (tuyaParent?.isOnline == true) || entries.any { it.first.isOnline }
            val anyOn = builtChannels.any { it.isOn }
            val maxLastUpdated = (entries.mapNotNull { it.first.lastUpdatedSec } + listOfNotNull(tuyaParent?.lastUpdatedSec))
                .maxOrNull()
            val primaryEco = if (tuyaParent != null && tuyaOnline) Ecosystem.TUYA else Ecosystem.YANDEX
            val room = masterYandex?.room?.takeIf { it.isNotBlank() && it != "Без комнаты" }
                ?: channelEntries.firstOrNull { it.first.room.isNotBlank() && it.first.room != "Без комнаты" }?.first?.room
                ?: channelEntries.first().first.room

            val isSocketStrip = tuyaParent?.category == DeviceCategory.SOCKET
            val cardName = if (isSocketStrip) {
                tuyaParent?.name?.takeIf { it.isNotBlank() } ?: "Сетевой фильтр"
            } else {
                tuyaParent?.name?.takeIf { it.isNotBlank() && it.length > 4 } ?: "Выключатель света"
            }
            val cardCategory = if (isSocketStrip) DeviceCategory.SOCKET else DeviceCategory.LIGHT

            val card = UnifiedDevice(
                uid = "multigang_$baseId",
                name = cardName,
                home = home,
                room = room,
                category = cardCategory,
                primarySource = primaryEco,
                linkedSources = combinedSources,
                isOnline = anyOnline,
                isOn = anyOn,
                lastUpdatedSec = maxLastUpdated,
                canToggle = true,
                channels = builtChannels
            )
            consolidatedCards.add(
                card.copy(statusText = if (anyOnline) card.formatChannelsStatus() else "Не в сети")
            )
        }

        if (consumedUids.isEmpty()) return devices
        return devices.filterNot { it.uid in consumedUids } + consolidatedCards
    }

    fun deduplicate(devices: List<UnifiedDevice>): List<UnifiedDevice> {
        val afterMultiGang = consolidateMultiGangSwitches(devices)
        val merged = mutableListOf<UnifiedDevice>()
        for (dev in afterMultiGang) {
            val matchIdx = merged.indexOfFirst { existing -> isSamePhysicalDevice(existing, dev) }
            if (matchIdx == -1) {
                merged.add(dev)
            } else {
                merged[matchIdx] = mergePair(merged[matchIdx], dev)
            }
        }
        return merged
    }

    private val nativeYandexSkills = setOf("IOT_CLOUD", "YANDEX_IO", "Q")

    /**
     * Returns true when a Yandex IoT entry is merely a cloud-to-cloud bridge to a third-party
     * ecosystem (e.g., Mi Home, Tuya, Midea, SAURES) rather than native Yandex hardware.
     * Yandex `/v1.0/user/info` omits `state` (`null`) for bridged devices and serves cached battery/on-off.
     */
    private fun isYandexThirdPartyBridge(dev: UnifiedDevice): Boolean {
        if (dev.primarySource != Ecosystem.YANDEX) return false
        val skill = dev.bindingFor(Ecosystem.YANDEX)?.extraParams?.get("yandex_skill_id").orEmpty()
        return skill.isNotBlank() && skill !in nativeYandexSkills
    }

    fun mergePair(a: UnifiedDevice, b: UnifiedDevice): UnifiedDevice {
        val aIsYandexBridge = isYandexThirdPartyBridge(a)
        val bIsYandexBridge = isYandexThirdPartyBridge(b)
        val aIsDirectNative = !a.isDemoPlaceholder && a.primarySource != Ecosystem.YANDEX
        val bIsDirectNative = !b.isDemoPlaceholder && b.primarySource != Ecosystem.YANDEX
        val nativeOverridesYandexBridge = (aIsDirectNative && bIsYandexBridge) || (bIsDirectNative && aIsYandexBridge)

        val primary = when {
            !a.isDemoPlaceholder && b.isDemoPlaceholder -> a
            a.isDemoPlaceholder && !b.isDemoPlaceholder -> b
            aIsDirectNative && bIsYandexBridge -> a
            bIsDirectNative && aIsYandexBridge -> b
            a.isOnline && !b.isOnline -> a
            !a.isOnline && b.isOnline -> b
            a.primarySource != Ecosystem.YANDEX && b.primarySource == Ecosystem.YANDEX -> a
            else -> b
        }
        val secondary = if (primary === a) b else a
        val combinedSources = (primary.linkedSources + secondary.linkedSources)
            .distinctBy { "${it.ecosystem}:${it.externalId}" }

        val mergedOnline = if (nativeOverridesYandexBridge) {
            primary.isOnline
        } else {
            primary.isOnline || secondary.isOnline
        }
        val mergedName = if (isGenericFactoryName(primary.name) && !isGenericFactoryName(secondary.name)) {
            secondary.name
        } else {
            primary.name
        }
        val mergedIsOn = when {
            !mergedOnline -> false
            primary.primarySource == Ecosystem.MI_HOME &&
                primary.category != DeviceCategory.HUB &&
                primary.category != DeviceCategory.VACUUM &&
                secondary.primarySource == Ecosystem.YANDEX &&
                secondary.isOn != null -> secondary.isOn
            else -> primary.isOn ?: secondary.isOn
        }
        val mergedCategory = when {
            primary.category == DeviceCategory.BREAKER || secondary.category == DeviceCategory.BREAKER -> DeviceCategory.BREAKER
            primary.category == DeviceCategory.OTHER && secondary.category != DeviceCategory.OTHER -> secondary.category
            else -> primary.category
        }
        val mergedBattery = if (nativeOverridesYandexBridge && !mergedOnline) {
            primary.battery
        } else {
            primary.battery ?: secondary.battery
        }
        val mergedStatusText = when {
            nativeOverridesYandexBridge && !mergedOnline -> "Не в сети"
            !primary.isOnline && secondary.isOnline && secondary.statusText.isNotBlank() -> secondary.statusText
            primary.statusText.equals("Не в сети", ignoreCase = true) && mergedOnline ->
                secondary.statusText.ifBlank { "Онлайн" }
            else -> primary.statusText.ifBlank { secondary.statusText }
        }

        return primary.copy(
            name = mergedName,
            category = mergedCategory,
            linkedSources = combinedSources,
            isOnline = mergedOnline,
            isOn = mergedIsOn,
            temperature = primary.temperature ?: secondary.temperature,
            targetTemperature = primary.targetTemperature ?: secondary.targetTemperature,
            humidity = primary.humidity ?: secondary.humidity,
            battery = mergedBattery,
            lastUpdatedSec = listOfNotNull(primary.lastUpdatedSec, secondary.lastUpdatedSec).maxOrNull(),
            powerWatts = if (!mergedOnline) null else if (mergedIsOn == false && primary.canToggle) {
                (primary.powerWatts ?: secondary.powerWatts)?.let { 0.0 }
            } else {
                primary.powerWatts ?: secondary.powerWatts
            },
            voltageVolts = if (!mergedOnline) null else primary.voltageVolts ?: secondary.voltageVolts,
            currentAmps = if (!mergedOnline) null else if (mergedIsOn == false && primary.canToggle) {
                (primary.currentAmps ?: secondary.currentAmps)?.let { 0.0 }
            } else {
                primary.currentAmps ?: secondary.currentAmps
            },
            statusText = mergedStatusText,
            canToggle = primary.canToggle || secondary.canToggle,
            canPause = primary.canPause || secondary.canPause,
            canSetTemp = primary.canSetTemp || secondary.canSetTemp,
            rtspUrl = primary.rtspUrl ?: secondary.rtspUrl,
            onvifUrl = primary.onvifUrl ?: secondary.onvifUrl,
            isDemoPlaceholder = primary.isDemoPlaceholder && secondary.isDemoPlaceholder,
            channels = primary.channels.ifEmpty { secondary.channels },
            faultMessage = primary.faultMessage ?: secondary.faultMessage,
            recentEventsSec = deduplicateBurstTimestamps(
                primary.recentEventsSec + secondary.recentEventsSec,
                windowSec = 120L,
                maxCount = 3
            ),
            recentLockEntries = primary.recentLockEntries.ifEmpty { secondary.recentLockEntries },
            modeCapabilities = primary.modeCapabilities.ifEmpty { secondary.modeCapabilities },
            rangeCapabilities = primary.rangeCapabilities.ifEmpty { secondary.rangeCapabilities },
            toggleCapabilities = primary.toggleCapabilities.ifEmpty { secondary.toggleCapabilities },
            customButtons = primary.customButtons.ifEmpty { secondary.customButtons },
            onOffRetrievable = primary.onOffRetrievable && secondary.onOffRetrievable,
            onOffSplit = primary.onOffSplit || secondary.onOffSplit,
            speakerPlayback = primary.speakerPlayback ?: secondary.speakerPlayback
        )
    }

    fun applyPlacementsAndFavorites(
        devices: List<UnifiedDevice>,
        placements: Map<String, DevicePlacementOverride>,
        favorites: Set<String>
    ): List<UnifiedDevice> {
        return devices.mapIndexed { idx, dev ->
            val override = placements[dev.uid] ?: placements[placementKeyForName(dev.name)]
            val fav = dev.uid in favorites || placementKeyForName(dev.name) in favorites
            if (override != null) {
                dev.copy(
                    home = if (override.home == HomeLocation.ALL) dev.home else override.home,
                    room = override.room.ifBlank { dev.room },
                    sortOrder = override.sortOrder,
                    isFavorite = fav
                )
            } else {
                dev.copy(sortOrder = idx * 10, isFavorite = fav)
            }
        }.sortedWith(compareBy<UnifiedDevice>({ it.home }, { it.room }, { it.sortOrder }, { it.name }))
    }

    fun extractYandexToken(raw: String): String {
        val trimmed = raw.trim()
        val match = Regex("access_token=([^&\\s]+)").find(trimmed)
        return match?.groupValues?.get(1) ?: trimmed.removePrefix("Bearer ").trim()
    }
}
