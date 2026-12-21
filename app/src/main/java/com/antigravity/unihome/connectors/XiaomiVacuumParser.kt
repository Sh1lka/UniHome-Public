package com.antigravity.unihome.connectors

data class XiaomiVacuumStatus(
    val battery: Int?,
    val chargingState: Int?,
    val statusCode: Int?,
    val faultCode: Int?,
    val statusText: String,
    val faultMessage: String?,
    val isCleaning: Boolean
)

/**
 * Pure JVM-testable decoder for Dreame / Xiaomi MIoT robot vacuums (`dreame.vacuum.mc1808` etc.).
 * Translates MIoT `status` (`siid=3, piid=2`), `fault` (`siid=3, piid=1`), and `charging_state`
 * (`siid=2, piid=2`) into human-readable Russian statuses & stuck/error alerts.
 */
object XiaomiVacuumParser {
    fun decodeFault(code: Int?): String? {
        if (code == null || code <= 0) return null
        return when (code) {
            1 -> "Колесо в воздухе / поднят"
            2 -> "Датчик перепада / край"
            3, 5 -> "Застрял бампер"
            4 -> "Перевёрнут / наклонён"
            6 -> "Застрял на препятствии"
            7, 24, 26, 27 -> "Загрязнён датчик"
            8 -> "Нет пылесборника"
            9 -> "Нет бака для воды"
            10 -> "Нет воды в баке"
            11 -> "Переполнен пылесборник"
            12 -> "Запуталась основная щётка"
            13 -> "Запуталась боковая щётка"
            14, 30 -> "Ошибка турбины"
            15 -> "Застряло левое колесо"
            16 -> "Застряло правое колесо"
            17, 18, 25, 40, 48, 54, 61 -> "Застрял"
            19 -> "Не может найти базу"
            20, 22 -> "Низкий заряд батареи"
            21, 28 -> "Ошибка зарядки"
            29 -> "Неисправность батареи"
            31, 32 -> "Пробуксовка колеса"
            33 -> "Сбой позиционирования"
            else -> "Ошибка #$code"
        }
    }

    fun parseDreameMc1808(
        battery: Int?,
        chargingState: Int?,
        faultCode: Int?,
        statusCode: Int?,
        workMode: Int? = null,
        hadRecentErrorBeforeSleep: Boolean = false
    ): XiaomiVacuumStatus {
        val cleanBatt = battery?.takeIf { it in 0..100 }
        val isCharging = statusCode == 6 || chargingState == 1 || chargingState == 4
        val isOffDock = chargingState == 2
        val isCleaning = statusCode == 1 || statusCode == 5

        val faultMsg = decodeFault(faultCode) ?: when {
            statusCode == 4 || workMode == 12 -> "Застрял / ошибка"
            isOffDock && !isCleaning && hadRecentErrorBeforeSleep -> "Пауза • Застрял / ошибка"
            else -> null
        }

        val text = when {
            faultMsg != null -> "⚠ $faultMsg"
            statusCode == 1 -> "Убирает"
            statusCode == 3 -> "Пауза"
            statusCode == 5 -> "Едет на базу"
            isCharging && cleanBatt == 100 -> "На базе • Заряжен"
            isCharging -> "Заряжается"
            statusCode == 2 && isOffDock -> "Пауза (вне базы)"
            statusCode == 2 -> "Ожидает"
            else -> "Готов к уборке"
        }

        return XiaomiVacuumStatus(
            battery = cleanBatt,
            chargingState = chargingState,
            statusCode = statusCode,
            faultCode = faultCode,
            statusText = text,
            faultMessage = faultMsg,
            isCleaning = isCleaning
        )
    }
}
