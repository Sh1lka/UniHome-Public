package com.antigravity.unihome.data

import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.HomeLocation
import com.antigravity.unihome.model.SmartScenario
import com.antigravity.unihome.model.UnifiedDevice
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

data class CommandExecutionResult(
    val ok: Boolean,
    val message: String,
    val matchedNames: List<String> = emptyList()
)

class SmartCommandExecutor(private val repository: UnifiedHomeRepository) {

    private fun norm(s: String): String = s
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("[^a-zа-я0-9\\s]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private suspend fun ensureSnapshot(): Pair<List<UnifiedDevice>, List<SmartScenario>> {
        val devs = repository.latestDevices
        val scens = repository.latestScenarios
        if (devs.isNotEmpty() || scens.isNotEmpty()) {
            return devs to scens
        }
        val snap = repository.syncAll(onlyFastTelemetry = true)
        return snap.devices to snap.scenarios
    }

    fun getDevicesSummaryJson(): JSONObject = runBlocking {
        val (devices, scenarios) = ensureSnapshot()
        val devArr = JSONArray()
        devices.filter { !it.isDemoPlaceholder }.forEach { d ->
            val obj = JSONObject()
                .put("uid", d.uid)
                .put("name", d.name)
                .put("home", d.home.displayName)
                .put("room", d.room)
                .put("category", d.category.label)
                .put("source", d.primarySource.shortTag)
                .put("online", d.isOnline)
            d.isOn?.let { obj.put("isOn", it) }
            d.temperature?.let { obj.put("temp", (it * 10.0).roundToInt() / 10.0) }
            d.targetTemperature?.let { obj.put("targetTemp", it.roundToInt()) }
            d.humidity?.let { obj.put("humidity", it.roundToInt()) }
            d.brightness?.let { obj.put("brightness", it) }
            if (d.channels.isNotEmpty()) {
                val chArr = JSONArray()
                d.channels.forEach { ch ->
                    chArr.put(JSONObject().put("code", ch.code).put("label", ch.label).put("isOn", ch.isOn))
                }
                obj.put("channels", chArr)
            }
            if (d.statusText.isNotBlank()) obj.put("status", d.statusText)
            devArr.put(obj)
        }
        val scenArr = JSONArray()
        scenarios.forEach { s ->
            scenArr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("source", s.source.shortTag)
            )
        }
        JSONObject()
            .put("ok", true)
            .put("devicesCount", devArr.length())
            .put("scenariosCount", scenArr.length())
            .put("devices", devArr)
            .put("scenarios", scenArr)
    }

    fun executeStructured(
        action: String,
        target: String,
        value: String? = null,
        homeHint: String? = null
    ): CommandExecutionResult = runBlocking {
        val act = action.trim().lowercase().replace('-', '_').replace(' ', '_')
        val tgt = norm(target)
        val (allDevices, allScenarios) = ensureSnapshot()
        val devices = allDevices.filter { !it.isDemoPlaceholder }

        val homeFilter = homeHint?.trim()?.takeIf { it.isNotBlank() }?.let { norm(it) }

        val matchedChannels = findMatchingChannels(tgt, devices, homeFilter)
        if (matchedChannels.isNotEmpty() && (act == "turn_on" || act == "on" || act == "turn_off" || act == "off" || act == "status")) {
            if (act == "status") {
                val msg = matchedChannels.take(6).joinToString("; ") { (d, ch) ->
                    "${ch.label} (${d.name}, ${d.room}): ${if (ch.isOn) "включено" else "выключено"}"
                }
                return@runBlocking CommandExecutionResult(true, msg, matchedChannels.map { it.second.label })
            }
            val turnOn = (act == "turn_on" || act == "on")
            val okLabels = mutableListOf<String>()
            val errMsgs = mutableListOf<String>()
            for ((dev, ch) in matchedChannels.take(4)) {
                val res = repository.toggleSwitchChannel(dev, ch, turnOn)
                res.fold(
                    onSuccess = { okLabels.add(ch.label) },
                    onFailure = { errMsgs.add("${ch.label}: ${it.message}") }
                )
            }
            val verb = if (turnOn) "Включил" else "Выключил"
            return@runBlocking if (okLabels.isNotEmpty()) {
                CommandExecutionResult(true, "$verb: ${okLabels.joinToString(", ")}", okLabels)
            } else {
                CommandExecutionResult(false, errMsgs.joinToString("; "))
            }
        }

        if (act == "run_scenario" || act == "scenario") {
            val scen = findBestScenario(tgt, allScenarios)
                ?: return@runBlocking CommandExecutionResult(false, "Сценарий «$target» не найден.")
            val res = repository.runScenario(scen, allDevices)
            return@runBlocking res.fold(
                onSuccess = { CommandExecutionResult(true, it, listOf(scen.name)) },
                onFailure = { CommandExecutionResult(false, "Не удалось запустить «${scen.name}»: ${it.message}") }
            )
        }

        val matched = findMatchingDevices(tgt, devices, homeFilter)
        if (matched.isEmpty()) {
            // Maybe user asked for a scenario via turn_on/activate
            val scen = findBestScenario(tgt, allScenarios)
            if (scen != null) {
                val res = repository.runScenario(scen, allDevices)
                return@runBlocking res.fold(
                    onSuccess = { CommandExecutionResult(true, it, listOf(scen.name)) },
                    onFailure = { CommandExecutionResult(false, "Ошибка сценария: ${it.message}") }
                )
            }
            return@runBlocking CommandExecutionResult(false, "Устройство или комната «$target» не найдены в UniHome.")
        }

        when (act) {
            "turn_on", "on" -> toggleMany(matched, true)
            "turn_off", "off" -> toggleMany(matched, false)
            "set_temperature", "temperature", "temp" -> {
                val num = value?.replace(",", ".")?.toDoubleOrNull()
                    ?: Regex("(-?\\d+(?:[.,]\\d+)?)").find(tgt)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
                    ?: return@runBlocking CommandExecutionResult(false, "Не указана температура.")
                val dev = matched.firstOrNull { it.category == DeviceCategory.CLIMATE_AC || it.category == DeviceCategory.WATER_HEATER }
                    ?: matched.first()
                val res = repository.setTargetTemperature(dev, num)
                res.fold(
                    onSuccess = { CommandExecutionResult(true, "${dev.name}: $it", listOf(dev.name)) },
                    onFailure = { CommandExecutionResult(false, "${dev.name}: ${it.message}") }
                )
            }
            "set_brightness", "brightness" -> {
                val num = value?.replace("%", "")?.trim()?.toDoubleOrNull()
                    ?: Regex("(\\d+)").find(tgt)?.groupValues?.get(1)?.toDoubleOrNull()
                    ?: return@runBlocking CommandExecutionResult(false, "Не указана яркость.")
                val dev = matched.firstOrNull { it.category == DeviceCategory.LIGHT } ?: matched.first()
                val res = repository.setDeviceRange(dev, "brightness", num.coerceIn(1.0, 100.0), relative = false, label = "яркость ${num.toInt()}%")
                res.fold(
                    onSuccess = { CommandExecutionResult(true, "${dev.name}: яркость ${num.toInt()}%", listOf(dev.name)) },
                    onFailure = { CommandExecutionResult(false, "${dev.name}: ${it.message}") }
                )
            }
            "set_volume", "volume" -> {
                val num = value?.replace("%", "")?.trim()?.toDoubleOrNull()
                    ?: return@runBlocking CommandExecutionResult(false, "Не указана громкость.")
                val dev = matched.firstOrNull { it.category == DeviceCategory.SPEAKER || it.category == DeviceCategory.TV } ?: matched.first()
                val level0to10 = if (num <= 10.0) num.roundToInt().coerceIn(0, 10) else (num / 10.0).roundToInt().coerceIn(0, 10)
                val res = repository.setSpeakerVolume(dev, level0to10, null)
                res.fold(
                    onSuccess = { (msg, _) -> CommandExecutionResult(true, msg, listOf(dev.name)) },
                    onFailure = { CommandExecutionResult(false, "${dev.name}: ${it.message}") }
                )
            }
            "status" -> {
                val summary = matched.take(6).joinToString("; ") { d ->
                    val parts = mutableListOf<String>()
                    d.isOn?.let { parts.add(if (it) "включено" else "выключено") }
                    d.temperature?.let { parts.add("${(it * 10.0).roundToInt() / 10.0}°C") }
                    d.humidity?.let { parts.add("влажность ${it.roundToInt()}%") }
                    if (parts.isEmpty() && d.statusText.isNotBlank()) parts.add(d.statusText)
                    "${d.name} (${d.room}): ${parts.joinToString(", ").ifBlank { if (d.isOnline) "онлайн" else "офлайн" }}"
                }
                CommandExecutionResult(true, summary, matched.map { it.name })
            }
            else -> CommandExecutionResult(false, "Неизвестное действие: $action")
        }
    }

    fun executePhrase(phrase: String): CommandExecutionResult {
        val p = norm(phrase)
        if (p.isBlank()) return CommandExecutionResult(false, "Пустая команда.")

        val numMatch = Regex("(\\d+)").find(p)?.groupValues?.get(1)
        val homeHint = detectHomeFilter(p)?.displayName

        val action = when {
            p.contains("сценарий") || p.startsWith("запусти") || p.startsWith("активируй") -> "run_scenario"
            p.contains("температур") && (p.contains("постав") || p.contains("установ") || p.contains("сделай") || p.contains("нагре")) && numMatch != null -> "set_temperature"
            p.contains("яркост") && numMatch != null -> "set_brightness"
            p.contains("громкост") && numMatch != null -> "set_volume"
            Regex("\\b(выключи|выкл|отключи|останови|погаси|убери)\\b").containsMatchIn(p) -> "turn_off"
            Regex("\\b(включи|вкл|зажги|подключи|открой)\\b").containsMatchIn(p) -> "turn_on"
            Regex("\\b(какая|сколько|статус|что\\s+с|проверь)\\b").containsMatchIn(p) -> "status"
            else -> "status"
        }

        val cleanedTarget = p
            .replace(Regex("\\b(пожалуйста|алиса|гемени|джемини|включи|вкл|выключи|выкл|отключи|запусти|активируй|поставь|установи|сделай|сценарий|какая|сколько|статус|громкость|яркость|температуру|градусов|градуса|процентов|на|в|во|для)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { p }

        return executeStructured(action, cleanedTarget, numMatch, homeHint)
    }

    private suspend fun toggleMany(devices: List<UnifiedDevice>, turnOn: Boolean): CommandExecutionResult {
        val actionable = devices.filter { it.canToggle || it.isOn != null }.ifEmpty { devices }
        val okNames = mutableListOf<String>()
        val errors = mutableListOf<String>()
        for (dev in actionable.take(8)) {
            val res = repository.toggleDevice(dev, turnOn)
            res.fold(
                onSuccess = { okNames.add(dev.name) },
                onFailure = { errors.add("${dev.name}: ${it.message}") }
            )
        }
        val verb = if (turnOn) "Включил" else "Выключил"
        return if (okNames.isNotEmpty()) {
            CommandExecutionResult(true, "$verb: ${okNames.joinToString(", ")}", okNames)
        } else {
            CommandExecutionResult(false, errors.joinToString("; ").ifBlank { "Не удалось выполнить команду" })
        }
    }

    private fun detectHomeFilter(text: String): HomeLocation? {
        return null
    }

    private fun findMatchingChannels(
        query: String,
        devices: List<UnifiedDevice>,
        homeFilter: String?
    ): List<Pair<UnifiedDevice, com.antigravity.unihome.model.SwitchChannel>> {
        val pool = if (!homeFilter.isNullOrBlank()) {
            devices.filter { norm(it.home.displayName).contains(homeFilter) || homeFilter.contains(norm(it.home.displayName)) }.ifEmpty { devices }
        } else devices
        val scored = mutableListOf<Pair<Pair<UnifiedDevice, com.antigravity.unihome.model.SwitchChannel>, Int>>()
        for (d in pool) {
            if (d.channels.isEmpty()) continue
            val dRoom = norm(d.room)
            for (ch in d.channels) {
                val lbl = norm(ch.label)
                if (lbl.isBlank()) continue
                var score = 0
                if (lbl == query) score += 130
                else if (lbl.length >= 3 && (query.contains(lbl) || lbl.contains(query))) score += 80
                else score += tokenOverlapScore(query, lbl) * 35

                if (score > 0 && dRoom.isNotBlank() && (query.contains(dRoom) || tokenOverlapScore(query, dRoom) > 0)) {
                    score += 30
                }
                if (score >= 45) {
                    scored.add((d to ch) to score)
                }
            }
        }
        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.second }
        val top = scored.first().second
        return scored.filter { it.second >= top - 15 }.map { it.first }
    }

    private fun findBestScenario(query: String, scenarios: List<SmartScenario>): SmartScenario? {
        if (query.isBlank() || scenarios.isEmpty()) return null
        return scenarios.maxByOrNull { s ->
            val sn = norm(s.name)
            when {
                sn == query -> 100
                sn.contains(query) || query.contains(sn) -> 70
                else -> tokenOverlapScore(query, sn) * 15
            }
        }?.takeIf { s ->
            val sn = norm(s.name)
            sn == query || sn.contains(query) || query.contains(sn) || tokenOverlapScore(query, sn) > 0
        }
    }

    private fun findMatchingDevices(
        query: String,
        devices: List<UnifiedDevice>,
        homeFilter: String?
    ): List<UnifiedDevice> {
        val pool = if (!homeFilter.isNullOrBlank()) {
            devices.filter { norm(it.home.displayName).contains(homeFilter) || homeFilter.contains(norm(it.home.displayName)) }.ifEmpty { devices }
        } else devices
        if (pool.isEmpty()) return emptyList()

        val catHint = detectCategoryHint(query)
        val qTokens = query.split(" ").filter { it.length >= 2 }

        val scored = pool.mapNotNull { d ->
            val dName = norm(d.name)
            val dRoom = norm(d.room)
            var score = 0

            if (dName == query) score += 120
            else if (query.length >= 3 && dName.contains(query)) score += 75
            else if (dName.length >= 3 && query.contains(dName)) score += 65

            if (dRoom.isNotBlank() && (query.contains(dRoom) || dRoom.contains(query))) score += 45
            if (catHint != null && d.category == catHint) score += 40

            val overlapName = tokenOverlapScore(query, dName)
            val overlapRoom = tokenOverlapScore(query, dRoom)
            score += overlapName * 28 + overlapRoom * 22

            if (!homeFilter.isNullOrBlank() && (catHint != null || overlapRoom > 0)) {
                score += 20
            }
            if (qTokens.isEmpty() && !homeFilter.isNullOrBlank()) score += 10

            if (score >= 40) d to score else null
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return emptyList()
        val topScore = scored.first().second
        // Return all close matches (e.g. multiple lights in the same room)
        return scored.filter { it.second >= topScore - 15 }.map { it.first }
    }

    private fun detectCategoryHint(q: String): DeviceCategory? = when {
        Regex("(свет|ламп|люстр|бра|подсвет|торшер|светильн)").containsMatchIn(q) -> DeviceCategory.LIGHT
        Regex("(розетк|удлинит)").containsMatchIn(q) -> DeviceCategory.SOCKET
        Regex("(кондиц|кондей|сплит|климат)").containsMatchIn(q) -> DeviceCategory.CLIMATE_AC
        Regex("(бойлер|водонагрев)").containsMatchIn(q) -> DeviceCategory.WATER_HEATER
        Regex("(пылесос|робот)").containsMatchIn(q) -> DeviceCategory.VACUUM
        Regex("(телев|тв|tv|приставк)").containsMatchIn(q) -> DeviceCategory.TV
        Regex("(колонк|алис|станц)").containsMatchIn(q) -> DeviceCategory.SPEAKER
        Regex("(датчик|температур|термометр|влажност)").containsMatchIn(q) -> DeviceCategory.SENSOR
        Regex("(выключат|клавиш)").containsMatchIn(q) -> DeviceCategory.SWITCH
        Regex("(замок|двер)").containsMatchIn(q) -> DeviceCategory.DOOR_LOCK
        else -> null
    }

    private fun russianStem(word: String): String = when {
        word.length >= 6 -> word.dropLast(2).take(5)
        word.length == 5 -> word.dropLast(1)
        word.length == 4 -> word.dropLast(1)
        else -> word
    }

    private fun tokenOverlapScore(a: String, b: String): Int {
        val ta = a.split(" ").filter { it.length >= 3 }.map { russianStem(it) }.toSet()
        val tb = b.split(" ").filter { it.length >= 3 }.map { russianStem(it) }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0
        return ta.count { x -> tb.any { y -> x == y || x.startsWith(y) || y.startsWith(x) } }
    }
}
