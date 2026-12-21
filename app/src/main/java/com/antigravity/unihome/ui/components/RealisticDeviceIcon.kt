package com.antigravity.unihome.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.UnifiedDevice
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Product-accurate, layered vector/Canvas illustrations of smart home devices
 * (inspired by Yandex Smart Home & Xiaomi Home product renders), with live ON/OFF lighting & glow.
 */
@Composable
fun RealisticDeviceIcon(
    device: UnifiedDevice,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp
) {
    val isActive = device.isOn == true
    val isOnline = device.isOnline
    val nameLower = device.name.lowercase()
    val modelLower = device.linkedSources.joinToString(" ") { it.model }.lowercase()

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        when {
            // 1. Outdoor PTZ Camera
            device.primarySource == Ecosystem.TDSEE || nameLower.contains("tdsee") ||
                (device.category == DeviceCategory.CAMERA && nameLower.contains("дач")) ->
                drawTendaPtzCamera(w, h, isOnline)

            // 2. Xiaomi Smart Camera C300 (snowman dome pan-tilt)
            nameLower.contains("c300") || (device.category == DeviceCategory.CAMERA && device.primarySource == Ecosystem.MI_HOME) ->
                drawXiaomiC300Camera(w, h, isOnline)

            // 3. Tuya Smart Camera (desk lollipop camera)
            device.category == DeviceCategory.CAMERA ->
                drawTuyaDeskCamera(w, h, isOnline)

            // 4. Xiaomi Smart Door Lock E30
            device.category == DeviceCategory.DOOR_LOCK || nameLower.contains("lock") || nameLower.contains("замок") ->
                drawXiaomiDoorLockE30(w, h, isOnline)

            // 5. Tuya DIN-rail Circuit Breaker ("Breaker")
            device.category == DeviceCategory.BREAKER || nameLower.contains("breaker") || nameLower.contains("автомат") ->
                drawTuyaCircuitBreaker(w, h, isActive, isOnline)

            // 6. Midea Electric Water Heater ("Водонагреватель")
            device.category == DeviceCategory.WATER_HEATER || nameLower.contains("водонагрев") || nameLower.contains("бойлер") ->
                drawMideaWaterHeater(w, h, isActive, isOnline)

            // 7. Split Air Conditioner ("Кондиционер")
            device.category == DeviceCategory.CLIMATE_AC || nameLower.contains("кондиционер") ->
                drawSplitAirConditioner(w, h, isActive)

            // 8. Robot Vacuum
            device.category == DeviceCategory.VACUUM ->
                drawRobotVacuum(w, h, isActive, isOnline)

            // 9. Yandex Station Cube (with LED clock)
            nameLower.contains("станци") ->
                drawYandexStationCube(w, h, isOnline)

            // 10. Yandex Station Mini 2 (puck with LED clock)
            nameLower.contains("мини") || device.category == DeviceCategory.SPEAKER ->
                drawYandexMini2(w, h, isOnline)

            // 11. IR Remote Hub ("ИК пульт с датчиком")
            device.category == DeviceCategory.IR_REMOTE || nameLower.contains("ик пульт") ->
                drawIrBlasterPuck(w, h, isOnline)

            // 12. TV Set-Top Box ("ТВ приставка")
            nameLower.contains("приставка") ->
                drawTvSetTopBox(w, h, isActive)

            // 13. Smart TV ("Телевизор")
            device.category == DeviceCategory.TV || nameLower.contains("телевиз") ->
                drawSmartTv(w, h, isActive)

            // 14. Festive Christmas Tree / Garland ("ёлка")
            nameLower.contains("ёлк") || nameLower.contains("елк") ->
                drawFestiveTreeLight(w, h, isActive)

            // 15. Smart LED Bulb ("Светильник" & other lights)
            device.category == DeviceCategory.LIGHT ->
                drawSmartBulb(w, h, isActive)

            // 16. Mi Control Hub / Gateway ("Шлюз+звонок")
            device.category == DeviceCategory.HUB || nameLower.contains("шлюз") || nameLower.contains("hub") ->
                drawMiControlHub(w, h, isOnline)

            // 17. Wireless Doorbell Button ("Кнопка звонка")
            nameLower.contains("кнопка") ->
                drawMiWirelessButton(w, h, isOnline)

            // 18. Wall Smart Light Switch ("Выключатель")
            device.category == DeviceCategory.SWITCH ->
                drawWallLightSwitch(w, h, isActive)

            // 19. Mijia Smart Mosquito Repeller (BLE)
            device.category == DeviceCategory.REPELLER || nameLower.contains("mosquito") ->
                drawMijiaMosquitoRepeller(w, h, isActive)

            // 20. Climate / Temperature & Humidity Sensor
            device.category == DeviceCategory.SENSOR ->
                drawClimateSensor(w, h, isOnline)

            // 21. Xiaomi Pill-shaped Wi-Fi Smart Plug
            nameLower.contains("mi") && device.category == DeviceCategory.SOCKET ->
                drawXiaomiSmartPlug(w, h, isActive)

            // 22. Yandex / Tuya Smart Socket (cube Schuko plug)
            device.category == DeviceCategory.SOCKET ->
                drawSchukoSmartSocket(w, h, isActive, modelLower.contains("usb") || nameLower == "usb")

            else -> drawGenericSmartHub(w, h, isActive)
        }
    }
}

// =========================================================================
// INDIVIDUAL REALISTIC PRODUCT ILLUSTRATIONS
// =========================================================================

private fun DrawScope.drawTendaPtzCamera(w: Float, h: Float, isOnline: Boolean) {
    // Top mounting bracket
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFF1F5F9), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.30f, h * 0.06f),
        size = Size(w * 0.40f, h * 0.14f),
        cornerRadius = CornerRadius(w * 0.06f)
    )
    // Dual Wi-Fi antennas on sides
    drawRoundRect(
        color = Color(0xFFE2E8F0),
        topLeft = Offset(w * 0.14f, h * 0.10f),
        size = Size(w * 0.08f, h * 0.36f),
        cornerRadius = CornerRadius(w * 0.04f)
    )
    drawRoundRect(
        color = Color(0xFFE2E8F0),
        topLeft = Offset(w * 0.78f, h * 0.10f),
        size = Size(w * 0.08f, h * 0.36f),
        cornerRadius = CornerRadius(w * 0.04f)
    )
    // Weatherproof dome upper housing
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE))),
        topLeft = Offset(w * 0.22f, h * 0.18f),
        size = Size(w * 0.56f, h * 0.38f),
        cornerRadius = CornerRadius(w * 0.22f)
    )
    // Lower PTZ dark-white ball
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFCBD5E1)),
            center = Offset(w * 0.44f, h * 0.56f),
            radius = w * 0.34f
        ),
        radius = w * 0.27f,
        center = Offset(w * 0.50f, h * 0.64f)
    )
    // Black glossy front lens visor
    drawRoundRect(
        color = Color(0xFF0F172A),
        topLeft = Offset(w * 0.31f, h * 0.50f),
        size = Size(w * 0.38f, h * 0.28f),
        cornerRadius = CornerRadius(w * 0.14f)
    )
    // Camera optical glass lens
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF38BDF8), Color(0xFF0C4A6E), Color(0xFF020617)),
            center = Offset(w * 0.48f, h * 0.62f),
            radius = w * 0.11f
        ),
        radius = w * 0.10f,
        center = Offset(w * 0.50f, h * 0.64f)
    )
    // Specular highlight on lens
    drawCircle(Color.White.copy(alpha = 0.75f), radius = w * 0.025f, center = Offset(w * 0.46f, h * 0.60f))
    // IR spotlights left/right + status LED
    drawCircle(Color(0xFF94A3B8), radius = w * 0.022f, center = Offset(w * 0.36f, h * 0.64f))
    drawCircle(Color(0xFF94A3B8), radius = w * 0.022f, center = Offset(w * 0.64f, h * 0.64f))
    drawCircle(
        color = if (isOnline) Color(0xFF10B981) else Color(0xFFEF4444),
        radius = w * 0.028f,
        center = Offset(w * 0.50f, h * 0.43f)
    )
}

private fun DrawScope.drawXiaomiC300Camera(w: Float, h: Float, isOnline: Boolean) {
    // Rotating base
    drawRoundRect(
        brush = Brush.horizontalGradient(listOf(Color(0xFFCBD5E1), Color(0xFFF8FAFC), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.24f, h * 0.72f),
        size = Size(w * 0.52f, h * 0.20f),
        cornerRadius = CornerRadius(w * 0.09f)
    )
    // Snowman body
    drawRoundRect(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0)),
            center = Offset(w * 0.42f, h * 0.34f),
            radius = w * 0.48f
        ),
        topLeft = Offset(w * 0.21f, h * 0.10f),
        size = Size(w * 0.58f, h * 0.68f),
        cornerRadius = CornerRadius(w * 0.29f)
    )
    // Recessed black vertical oval eye
    drawRoundRect(
        color = Color(0xFF0B1120),
        topLeft = Offset(w * 0.34f, h * 0.22f),
        size = Size(w * 0.32f, h * 0.40f),
        cornerRadius = CornerRadius(w * 0.16f)
    )
    // Gold/amber trim ring (signature C300 detail!)
    drawCircle(
        color = Color(0xFFD97706),
        radius = w * 0.115f,
        center = Offset(w * 0.50f, h * 0.40f),
        style = Stroke(width = w * 0.022f)
    )
    // Glass lens
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF60A5FA), Color(0xFF1E3A8A), Color(0xFF020617)),
            center = Offset(w * 0.48f, h * 0.38f),
            radius = w * 0.10f
        ),
        radius = w * 0.09f,
        center = Offset(w * 0.50f, h * 0.40f)
    )
    drawCircle(Color.White.copy(alpha = 0.8f), radius = w * 0.022f, center = Offset(w * 0.47f, h * 0.37f))
    // Status LED
    drawCircle(
        color = if (isOnline) Color(0xFF38BDF8) else Color(0xFFF59E0B),
        radius = w * 0.022f,
        center = Offset(w * 0.50f, h * 0.55f)
    )
}

private fun DrawScope.drawTuyaDeskCamera(w: Float, h: Float, isOnline: Boolean) {
    // Base disc
    drawRoundRect(
        brush = Brush.horizontalGradient(listOf(Color(0xFFCBD5E1), Color(0xFFF8FAFC), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.24f, h * 0.80f),
        size = Size(w * 0.52f, h * 0.11f),
        cornerRadius = CornerRadius(w * 0.06f)
    )
    // Neck stand
    drawRect(
        color = Color(0xFFE2E8F0),
        topLeft = Offset(w * 0.44f, h * 0.62f),
        size = Size(w * 0.12f, h * 0.20f)
    )
    // Round white camera head
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFCBD5E1)),
            center = Offset(w * 0.42f, h * 0.30f),
            radius = w * 0.34f
        ),
        radius = w * 0.28f,
        center = Offset(w * 0.50f, h * 0.38f)
    )
    // Dark faceplate
    drawCircle(Color(0xFF1E293B), radius = w * 0.18f, center = Offset(w * 0.50f, h * 0.38f))
    // Lens
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF38BDF8), Color(0xFF0F172A)),
            center = Offset(w * 0.48f, h * 0.36f),
            radius = w * 0.10f
        ),
        radius = w * 0.09f,
        center = Offset(w * 0.50f, h * 0.38f)
    )
    drawCircle(
        color = if (isOnline) Color(0xFF10B981) else Color(0xFF64748B),
        radius = w * 0.025f,
        center = Offset(w * 0.50f, h * 0.24f)
    )
}

private fun DrawScope.drawXiaomiDoorLockE30(w: Float, h: Float, isOnline: Boolean) {
    // Sleek matte-black vertical lock body
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color(0xFF334155), Color(0xFF111827), Color(0xFF090D16)),
            start = Offset(w * 0.26f, 0f),
            end = Offset(w * 0.62f, h)
        ),
        topLeft = Offset(w * 0.28f, h * 0.06f),
        size = Size(w * 0.32f, h * 0.88f),
        cornerRadius = CornerRadius(w * 0.07f)
    )
    // Thin metallic rim
    drawRoundRect(
        color = Color(0xFF64748B).copy(alpha = 0.55f),
        topLeft = Offset(w * 0.28f, h * 0.06f),
        size = Size(w * 0.32f, h * 0.88f),
        cornerRadius = CornerRadius(w * 0.07f),
        style = Stroke(width = w * 0.018f)
    )
    // Illuminated touch keypad dots (3x4 grid)
    val dotColor = if (isOnline) Color(0xFFE2E8F0) else Color(0xFF64748B)
    for (row in 0..3) {
        for (col in 0..2) {
            drawCircle(
                color = dotColor,
                radius = w * 0.018f,
                center = Offset(w * (0.36f + col * 0.08f), h * (0.16f + row * 0.075f))
            )
        }
    }
    // Horizontal push-lever handle extending right
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF475569), Color(0xFF1E293B))),
        topLeft = Offset(w * 0.36f, h * 0.50f),
        size = Size(w * 0.44f, h * 0.13f),
        cornerRadius = CornerRadius(w * 0.065f)
    )
    // Glowing fingerprint ring on lever pivot
    drawCircle(
        color = Color(0xFF0F172A),
        radius = w * 0.055f,
        center = Offset(w * 0.44f, h * 0.565f)
    )
    drawCircle(
        color = if (isOnline) Color(0xFF10B981) else Color(0xFF94A3B8),
        radius = w * 0.055f,
        center = Offset(w * 0.44f, h * 0.565f),
        style = Stroke(width = w * 0.02f)
    )
    // Keyhole cap at bottom
    drawCircle(Color(0xFF334155), radius = w * 0.04f, center = Offset(w * 0.44f, h * 0.80f))
}

private fun DrawScope.drawTuyaCircuitBreaker(w: Float, h: Float, isOn: Boolean, isOnline: Boolean) {
    // DIN-rail white industrial module
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0))),
        topLeft = Offset(w * 0.12f, h * 0.10f),
        size = Size(w * 0.76f, h * 0.80f),
        cornerRadius = CornerRadius(w * 0.10f)
    )
    // Center divider seam (2-pole)
    drawLine(
        color = Color(0xFFCBD5E1),
        start = Offset(w * 0.50f, h * 0.12f),
        end = Offset(w * 0.50f, h * 0.88f),
        strokeWidth = w * 0.02f
    )
    // Top & bottom wire terminal screws
    listOf(0.30f, 0.70f).forEach { cx ->
        drawCircle(Color(0xFF94A3B8), radius = w * 0.045f, center = Offset(w * cx, h * 0.21f))
        drawCircle(Color(0xFF94A3B8), radius = w * 0.045f, center = Offset(w * cx, h * 0.79f))
    }
    // Status LED
    drawCircle(
        color = when {
            !isOnline -> Color(0xFF94A3B8)
            isOn -> Color(0xFF10B981)
            else -> Color(0xFFEF4444)
        },
        radius = w * 0.032f,
        center = Offset(w * 0.24f, h * 0.34f)
    )
    // Twin red toggle levers (shifted up if ON, down if OFF)
    val leverTop = if (isOn) h * 0.38f else h * 0.50f
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFEF4444), Color(0xFFB91C1C))),
        topLeft = Offset(w * 0.22f, leverTop),
        size = Size(w * 0.56f, h * 0.16f),
        cornerRadius = CornerRadius(w * 0.04f)
    )
    // Black bridge bar linking both toggles
    drawRect(
        color = Color(0xFF7F1D1D),
        topLeft = Offset(w * 0.24f, leverTop + h * 0.06f),
        size = Size(w * 0.52f, h * 0.04f)
    )
}

private fun DrawScope.drawMideaWaterHeater(w: Float, h: Float, isOn: Boolean, isOnline: Boolean) {
    // Top / bottom inlet-outlet pipes (cold blue + hot red)
    drawRect(Color(0xFF38BDF8), topLeft = Offset(w * 0.34f, h * 0.06f), size = Size(w * 0.08f, h * 0.12f))
    drawRect(Color(0xFFEF4444), topLeft = Offset(w * 0.58f, h * 0.06f), size = Size(w * 0.08f, h * 0.12f))
    // White rounded-square Midea tank body
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDCE4EE))),
        topLeft = Offset(w * 0.16f, h * 0.16f),
        size = Size(w * 0.68f, h * 0.74f),
        cornerRadius = CornerRadius(w * 0.16f)
    )
    // Glossy black center control display panel
    drawRoundRect(
        color = Color(0xFF0F172A),
        topLeft = Offset(w * 0.28f, h * 0.28f),
        size = Size(w * 0.44f, h * 0.34f),
        cornerRadius = CornerRadius(w * 0.09f)
    )
    // Glowing heating ring inside display
    val ringColor = when {
        isOn -> Color(0xFFF97316)
        isOnline -> Color(0xFF38BDF8)
        else -> Color(0xFF475569)
    }
    drawCircle(
        color = ringColor,
        radius = w * 0.09f,
        center = Offset(w * 0.50f, h * 0.45f),
        style = Stroke(width = w * 0.028f)
    )
    if (isOn) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFFF97316).copy(alpha = 0.55f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.45f),
                radius = w * 0.22f
            ),
            radius = w * 0.22f,
            center = Offset(w * 0.50f, h * 0.45f)
        )
    }
    // Bottom Midea accent strip
    drawRoundRect(
        color = Color(0xFF94A3B8).copy(alpha = 0.45f),
        topLeft = Offset(w * 0.38f, h * 0.74f),
        size = Size(w * 0.24f, h * 0.04f),
        cornerRadius = CornerRadius(w * 0.02f)
    )
}

private fun DrawScope.drawSplitAirConditioner(w: Float, h: Float, isOn: Boolean) {
    // Cool airflow waves underneath when ON
    if (isOn) {
        drawOval(
            brush = Brush.radialGradient(
                listOf(Color(0xFF38BDF8).copy(alpha = 0.45f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.74f),
                radius = w * 0.42f
            ),
            topLeft = Offset(w * 0.12f, h * 0.54f),
            size = Size(w * 0.76f, h * 0.36f)
        )
    }
    // Sleek white indoor unit
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0))),
        topLeft = Offset(w * 0.06f, h * 0.22f),
        size = Size(w * 0.88f, h * 0.40f),
        cornerRadius = CornerRadius(w * 0.10f)
    )
    // Lower air outlet louver slit
    drawRoundRect(
        color = Color(0xFF334155),
        topLeft = Offset(w * 0.14f, h * 0.49f),
        size = Size(w * 0.72f, h * 0.08f),
        cornerRadius = CornerRadius(w * 0.04f)
    )
    // Digital temp indicator glow on right side
    drawRoundRect(
        color = if (isOn) Color(0xFF38BDF8) else Color(0xFF94A3B8),
        topLeft = Offset(w * 0.68f, h * 0.32f),
        size = Size(w * 0.14f, h * 0.06f),
        cornerRadius = CornerRadius(w * 0.03f)
    )
    // Breeze lines when ON
    if (isOn) {
        listOf(0.28f, 0.50f, 0.72f).forEach { x ->
            drawLine(
                color = Color(0xFF38BDF8),
                start = Offset(w * x, h * 0.68f),
                end = Offset(w * (x - 0.04f), h * 0.84f),
                strokeWidth = w * 0.035f,
                cap = StrokeCap.Round
            )
        }
    }
}

private fun DrawScope.drawRobotVacuum(w: Float, h: Float, isOn: Boolean, isOnline: Boolean) {
    if (isOn) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFF10B981).copy(alpha = 0.35f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.50f),
                radius = w * 0.48f
            ),
            radius = w * 0.48f,
            center = Offset(w * 0.50f, h * 0.50f)
        )
    }
    // White circular disc body
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE)),
            center = Offset(w * 0.42f, h * 0.40f),
            radius = w * 0.44f
        ),
        radius = w * 0.40f,
        center = Offset(w * 0.50f, h * 0.50f)
    )
    // Front bumper seam arc
    drawArc(
        color = Color(0xFF94A3B8),
        startAngle = 200f,
        sweepAngle = 140f,
        useCenter = false,
        topLeft = Offset(w * 0.14f, h * 0.14f),
        size = Size(w * 0.72f, h * 0.72f),
        style = Stroke(width = w * 0.025f)
    )
    // LiDAR turret dome
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1)),
            center = Offset(w * 0.48f, h * 0.44f),
            radius = w * 0.14f
        ),
        radius = w * 0.13f,
        center = Offset(w * 0.50f, h * 0.46f)
    )
    drawCircle(
        color = Color(0xFF334155),
        radius = w * 0.055f,
        center = Offset(w * 0.50f, h * 0.46f)
    )
    // Power LED button
    drawCircle(
        color = when {
            isOn -> Color(0xFF10B981)
            isOnline -> Color(0xFF38BDF8)
            else -> Color(0xFF94A3B8)
        },
        radius = w * 0.036f,
        center = Offset(w * 0.50f, h * 0.26f)
    )
}

private fun DrawScope.drawYandexStationCube(w: Float, h: Float, isOnline: Boolean) {
    // Fabric dark cube speaker
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color(0xFF334155), Color(0xFF1E293B), Color(0xFF0F172A))
        ),
        topLeft = Offset(w * 0.18f, h * 0.18f),
        size = Size(w * 0.64f, h * 0.68f),
        cornerRadius = CornerRadius(w * 0.12f)
    )
    // Signature Alice glowing purple/cyan top LED bar
    drawRoundRect(
        brush = Brush.horizontalGradient(
            if (isOnline) listOf(Color(0xFF8B5CF6), Color(0xFF38BDF8), Color(0xFFA855F7))
            else listOf(Color(0xFF475569), Color(0xFF64748B))
        ),
        topLeft = Offset(w * 0.24f, h * 0.22f),
        size = Size(w * 0.52f, h * 0.055f),
        cornerRadius = CornerRadius(w * 0.03f)
    )
    // Subtle LED clock segments in front mesh
    val segColor = if (isOnline) Color(0xFFE2E8F0) else Color(0xFF64748B)
    listOf(0.32f, 0.41f, 0.56f, 0.65f).forEach { x ->
        drawRoundRect(
            color = segColor,
            topLeft = Offset(w * x, h * 0.46f),
            size = Size(w * 0.055f, h * 0.12f),
            cornerRadius = CornerRadius(w * 0.02f)
        )
    }
    drawCircle(segColor, radius = w * 0.016f, center = Offset(w * 0.50f, h * 0.50f))
    drawCircle(segColor, radius = w * 0.016f, center = Offset(w * 0.50f, h * 0.55f))
}

private fun DrawScope.drawYandexMini2(w: Float, h: Float, isOnline: Boolean) {
    // Compact light-gray fabric puck
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFF1F5F9), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.12f, h * 0.34f),
        size = Size(w * 0.76f, h * 0.42f),
        cornerRadius = CornerRadius(w * 0.18f)
    )
    // Top oval surface
    drawOval(
        color = Color(0xFFFFFFFF),
        topLeft = Offset(w * 0.14f, h * 0.26f),
        size = Size(w * 0.72f, h * 0.22f)
    )
    // Alice purple LED ring on top
    drawOval(
        color = if (isOnline) Color(0xFF8B5CF6) else Color(0xFF94A3B8),
        topLeft = Offset(w * 0.38f, h * 0.31f),
        size = Size(w * 0.24f, h * 0.11f),
        style = Stroke(width = w * 0.03f)
    )
    // Clock dots on front fabric
    val c = if (isOnline) Color(0xFF334155) else Color(0xFF94A3B8)
    listOf(0.34f, 0.43f, 0.55f, 0.64f).forEach { x ->
        drawRoundRect(
            color = c,
            topLeft = Offset(w * x, h * 0.54f),
            size = Size(w * 0.05f, h * 0.10f),
            cornerRadius = CornerRadius(w * 0.02f)
        )
    }
}

private fun DrawScope.drawIrBlasterPuck(w: Float, h: Float, isOnline: Boolean) {
    // White bottom rim
    drawOval(
        color = Color(0xFFE2E8F0),
        topLeft = Offset(w * 0.14f, h * 0.52f),
        size = Size(w * 0.72f, h * 0.28f)
    )
    // Glossy jet-black IR dome puck
    drawOval(
        brush = Brush.radialGradient(
            listOf(Color(0xFF475569), Color(0xFF0F172A), Color(0xFF020617)),
            center = Offset(w * 0.40f, h * 0.38f),
            radius = w * 0.40f
        ),
        topLeft = Offset(w * 0.14f, h * 0.28f),
        size = Size(w * 0.72f, h * 0.42f)
    )
    // IR wave arcs above puck
    val waveColor = if (isOnline) Color(0xFF38BDF8) else Color(0xFF64748B)
    drawArc(
        color = waveColor,
        startAngle = 225f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(w * 0.32f, h * 0.14f),
        size = Size(w * 0.36f, h * 0.24f),
        style = Stroke(width = w * 0.03f, cap = StrokeCap.Round)
    )
}

private fun DrawScope.drawTvSetTopBox(w: Float, h: Float, isOn: Boolean) {
    // Compact white rounded Android TV / Yandex box
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.12f, h * 0.36f),
        size = Size(w * 0.76f, h * 0.32f),
        cornerRadius = CornerRadius(w * 0.09f)
    )
    // Front LED indicator
    drawCircle(
        color = if (isOn) Color(0xFF10B981) else Color(0xFF64748B),
        radius = w * 0.03f,
        center = Offset(w * 0.50f, h * 0.58f)
    )
    // Mini remote silhouette on top-right
    rotate(-18f, pivot = Offset(w * 0.64f, h * 0.34f)) {
        drawRoundRect(
            color = Color(0xFF334155),
            topLeft = Offset(w * 0.54f, h * 0.14f),
            size = Size(w * 0.20f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.06f)
        )
        drawCircle(Color(0xFF94A3B8), radius = w * 0.045f, center = Offset(w * 0.64f, h * 0.26f))
    }
}

private fun DrawScope.drawSmartTv(w: Float, h: Float, isOn: Boolean) {
    // TV stand legs
    drawLine(Color(0xFF94A3B8), Offset(w * 0.32f, h * 0.72f), Offset(w * 0.24f, h * 0.86f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
    drawLine(Color(0xFF94A3B8), Offset(w * 0.68f, h * 0.72f), Offset(w * 0.76f, h * 0.86f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
    // Thin bezel frame
    drawRoundRect(
        color = Color(0xFF334155),
        topLeft = Offset(w * 0.08f, h * 0.18f),
        size = Size(w * 0.84f, h * 0.56f),
        cornerRadius = CornerRadius(w * 0.06f)
    )
    // Screen panel (glowing colorful ambient when ON, dark reflective glass when OFF)
    drawRoundRect(
        brush = if (isOn) {
            Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF8B5CF6), Color(0xFFEC4899)))
        } else {
            Brush.linearGradient(listOf(Color(0xFF1E293B), Color(0xFF090D16)))
        },
        topLeft = Offset(w * 0.12f, h * 0.22f),
        size = Size(w * 0.76f, h * 0.48f),
        cornerRadius = CornerRadius(w * 0.03f)
    )
}

private fun DrawScope.drawFestiveTreeLight(w: Float, h: Float, isOn: Boolean) {
    if (isOn) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFFFBBF24).copy(alpha = 0.45f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.48f),
                radius = w * 0.48f
            ),
            radius = w * 0.48f,
            center = Offset(w * 0.50f, h * 0.48f)
        )
    }
    // Trunk
    drawRoundRect(
        color = Color(0xFF92400E),
        topLeft = Offset(w * 0.44f, h * 0.76f),
        size = Size(w * 0.12f, h * 0.16f),
        cornerRadius = CornerRadius(w * 0.02f)
    )
    // Layered evergreen tree path
    val tree = Path().apply {
        moveTo(w * 0.50f, h * 0.10f)
        lineTo(w * 0.78f, h * 0.46f)
        lineTo(w * 0.65f, h * 0.46f)
        lineTo(w * 0.84f, h * 0.78f)
        lineTo(w * 0.16f, h * 0.78f)
        lineTo(w * 0.35f, h * 0.46f)
        lineTo(w * 0.22f, h * 0.46f)
        close()
    }
    drawPath(
        path = tree,
        brush = Brush.verticalGradient(
            if (isOn) listOf(Color(0xFF34D399), Color(0xFF059669))
            else listOf(Color(0xFF334155), Color(0xFF1E293B))
        )
    )
    // Glowing garland lights
    val lights = listOf(
        Offset(w * 0.50f, h * 0.12f) to Color(0xFFFBBF24),
        Offset(w * 0.42f, h * 0.36f) to Color(0xFFEF4444),
        Offset(w * 0.58f, h * 0.42f) to Color(0xFF38BDF8),
        Offset(w * 0.36f, h * 0.62f) to Color(0xFFFBBF24),
        Offset(w * 0.52f, h * 0.66f) to Color(0xFFA855F7),
        Offset(w * 0.66f, h * 0.64f) to Color(0xFFEF4444)
    )
    lights.forEach { (pos, col) ->
        drawCircle(if (isOn) col else Color(0xFF64748B), radius = w * 0.042f, center = pos)
    }
}

private fun DrawScope.drawSmartBulb(w: Float, h: Float, isOn: Boolean) {
    if (isOn) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFFFBBF24).copy(alpha = 0.55f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.40f),
                radius = w * 0.48f
            ),
            radius = w * 0.48f,
            center = Offset(w * 0.50f, h * 0.40f)
        )
    }
    // E27 metallic screw base
    drawRoundRect(
        brush = Brush.horizontalGradient(listOf(Color(0xFF64748B), Color(0xFFCBD5E1), Color(0xFF64748B))),
        topLeft = Offset(w * 0.36f, h * 0.68f),
        size = Size(w * 0.28f, h * 0.22f),
        cornerRadius = CornerRadius(w * 0.07f)
    )
    // Frosted A60 glass dome
    drawCircle(
        brush = Brush.radialGradient(
            if (isOn) listOf(Color(0xFFFFFBEB), Color(0xFFFDE68A), Color(0xFFF59E0B))
            else listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1)),
            center = Offset(w * 0.44f, h * 0.34f),
            radius = w * 0.34f
        ),
        radius = w * 0.29f,
        center = Offset(w * 0.50f, h * 0.40f)
    )
    // Lower neck connecting dome to base
    drawRoundRect(
        color = if (isOn) Color(0xFFF59E0B) else Color(0xFFCBD5E1),
        topLeft = Offset(w * 0.33f, h * 0.56f),
        size = Size(w * 0.34f, h * 0.16f),
        cornerRadius = CornerRadius(w * 0.05f)
    )
}

private fun DrawScope.drawMiControlHub(w: Float, h: Float, isOnline: Boolean) {
    // Iconic circular Xiaomi Gateway with speaker grille + glowing RGB halo
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE)),
            center = Offset(w * 0.44f, h * 0.40f),
            radius = w * 0.42f
        ),
        radius = w * 0.39f,
        center = Offset(w * 0.50f, h * 0.50f)
    )
    // Glowing perimeter ring
    drawCircle(
        color = if (isOnline) Color(0xFF38BDF8) else Color(0xFF94A3B8),
        radius = w * 0.36f,
        center = Offset(w * 0.50f, h * 0.50f),
        style = Stroke(width = w * 0.032f)
    )
    // Speaker grille concentric dots
    for (ring in 1..2) {
        val count = ring * 8
        val r = w * (ring * 0.10f)
        for (i in 0 until count) {
            val angle = (2.0 * PI * i / count)
            drawCircle(
                color = Color(0xFF94A3B8),
                radius = w * 0.016f,
                center = Offset(
                    (w * 0.50f + cos(angle) * r).toFloat(),
                    (h * 0.50f + sin(angle) * r).toFloat()
                )
            )
        }
    }
    drawCircle(Color(0xFF64748B), radius = w * 0.02f, center = Offset(w * 0.50f, h * 0.50f))
}

private fun DrawScope.drawMiWirelessButton(w: Float, h: Float, isOnline: Boolean) {
    drawRoundRect(
        brush = Brush.radialGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE)),
            center = Offset(w * 0.40f, h * 0.36f),
            radius = w * 0.50f
        ),
        topLeft = Offset(w * 0.14f, h * 0.14f),
        size = Size(w * 0.72f, h * 0.72f),
        cornerRadius = CornerRadius(w * 0.22f)
    )
    drawCircle(
        color = Color(0xFFCBD5E1),
        radius = w * 0.20f,
        center = Offset(w * 0.50f, h * 0.50f),
        style = Stroke(width = w * 0.025f)
    )
    drawCircle(
        color = if (isOnline) Color(0xFF38BDF8) else Color(0xFF94A3B8),
        radius = w * 0.03f,
        center = Offset(w * 0.50f, h * 0.25f)
    )
}

private fun DrawScope.drawWallLightSwitch(w: Float, h: Float, isOn: Boolean) {
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0))),
        topLeft = Offset(w * 0.14f, h * 0.14f),
        size = Size(w * 0.72f, h * 0.72f),
        cornerRadius = CornerRadius(w * 0.10f)
    )
    // Dual rocker split
    drawLine(Color(0xFFCBD5E1), Offset(w * 0.50f, h * 0.18f), Offset(w * 0.50f, h * 0.82f), strokeWidth = w * 0.025f)
    // Status LED slits
    val led = if (isOn) Color(0xFF38BDF8) else Color(0xFF94A3B8)
    drawRoundRect(led, Offset(w * 0.26f, h * 0.68f), Size(w * 0.12f, h * 0.04f), CornerRadius(w * 0.02f))
    drawRoundRect(led, Offset(w * 0.62f, h * 0.68f), Size(w * 0.12f, h * 0.04f), CornerRadius(w * 0.02f))
}

private fun DrawScope.drawMijiaMosquitoRepeller(w: Float, h: Float, isOn: Boolean) {
    // White cylindrical drum body
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE))),
        topLeft = Offset(w * 0.16f, h * 0.30f),
        size = Size(w * 0.68f, h * 0.50f),
        cornerRadius = CornerRadius(w * 0.18f)
    )
    // Recessed circular top vent
    drawOval(
        color = Color(0xFFCBD5E1),
        topLeft = Offset(w * 0.22f, h * 0.22f),
        size = Size(w * 0.56f, h * 0.22f)
    )
    drawOval(
        color = Color(0xFFF8FAFC),
        topLeft = Offset(w * 0.30f, h * 0.26f),
        size = Size(w * 0.40f, h * 0.14f)
    )
    // Power LED dot
    drawCircle(
        color = if (isOn) Color(0xFF10B981) else Color(0xFF38BDF8),
        radius = w * 0.032f,
        center = Offset(w * 0.50f, h * 0.64f)
    )
}

private fun DrawScope.drawClimateSensor(w: Float, h: Float, isOnline: Boolean) {
    // Rounded white sensor body
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0))),
        topLeft = Offset(w * 0.14f, h * 0.14f),
        size = Size(w * 0.72f, h * 0.72f),
        cornerRadius = CornerRadius(w * 0.18f)
    )
    // Mini LCD screen window
    drawRoundRect(
        color = Color(0xFFE0F2FE),
        topLeft = Offset(w * 0.24f, h * 0.24f),
        size = Size(w * 0.52f, h * 0.34f),
        cornerRadius = CornerRadius(w * 0.06f)
    )
    // Thermometer & water drop bars inside LCD
    drawRoundRect(
        color = if (isOnline) Color(0xFFF59E0B) else Color(0xFF94A3B8),
        topLeft = Offset(w * 0.32f, h * 0.32f),
        size = Size(w * 0.07f, h * 0.18f),
        cornerRadius = CornerRadius(w * 0.035f)
    )
    drawCircle(
        color = if (isOnline) Color(0xFF0284C7) else Color(0xFF94A3B8),
        radius = w * 0.055f,
        center = Offset(w * 0.60f, h * 0.42f)
    )
    // Bottom vents
    drawRoundRect(Color(0xFF94A3B8), Offset(w * 0.34f, h * 0.70f), Size(w * 0.32f, h * 0.04f), CornerRadius(w * 0.02f))
}

private fun DrawScope.drawXiaomiSmartPlug(w: Float, h: Float, isOn: Boolean) {
    // Pill-shaped Xiaomi Wi-Fi plug
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE))),
        topLeft = Offset(w * 0.24f, h * 0.08f),
        size = Size(w * 0.52f, h * 0.84f),
        cornerRadius = CornerRadius(w * 0.26f)
    )
    // Recessed Schuko well
    drawCircle(Color(0xFFCBD5E1), radius = w * 0.19f, center = Offset(w * 0.50f, h * 0.56f))
    drawCircle(Color(0xFF1E293B), radius = w * 0.042f, center = Offset(w * 0.41f, h * 0.56f))
    drawCircle(Color(0xFF1E293B), radius = w * 0.042f, center = Offset(w * 0.59f, h * 0.56f))
    // Top power button + LED
    drawCircle(
        color = if (isOn) Color(0xFF10B981) else Color(0xFF94A3B8),
        radius = w * 0.042f,
        center = Offset(w * 0.50f, h * 0.24f)
    )
}

private fun DrawScope.drawSchukoSmartSocket(w: Float, h: Float, isOn: Boolean, isUsb: Boolean) {
    if (isOn) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFF10B981).copy(alpha = 0.35f), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.50f),
                radius = w * 0.48f
            ),
            radius = w * 0.48f,
            center = Offset(w * 0.50f, h * 0.50f)
        )
    }
    // Rounded-cube white smart plug body
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFDDE5EE))),
        topLeft = Offset(w * 0.14f, h * 0.14f),
        size = Size(w * 0.72f, h * 0.72f),
        cornerRadius = CornerRadius(w * 0.20f)
    )
    // Circular Schuko recess
    drawCircle(Color(0xFFCBD5E1), radius = w * 0.24f, center = Offset(w * 0.50f, h * 0.50f))
    drawCircle(Color(0xFF0F172A), radius = w * 0.048f, center = Offset(w * 0.39f, h * 0.50f))
    drawCircle(Color(0xFF0F172A), radius = w * 0.048f, center = Offset(w * 0.61f, h * 0.50f))
    // Grounding clips top & bottom
    drawRect(Color(0xFF94A3B8), Offset(w * 0.47f, h * 0.26f), Size(w * 0.06f, h * 0.07f))
    drawRect(Color(0xFF94A3B8), Offset(w * 0.47f, h * 0.67f), Size(w * 0.06f, h * 0.07f))
    // Glowing power ring LED
    drawCircle(
        color = if (isOn) Color(0xFF10B981) else Color(0xFF64748B),
        radius = w * 0.038f,
        center = Offset(w * 0.74f, h * 0.24f)
    )
    if (isUsb) {
        drawRoundRect(Color(0xFF38BDF8), Offset(w * 0.42f, h * 0.76f), Size(w * 0.16f, h * 0.055f), CornerRadius(w * 0.02f))
    }
}

private fun DrawScope.drawGenericSmartHub(w: Float, h: Float, isOn: Boolean) {
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1))),
        topLeft = Offset(w * 0.16f, h * 0.16f),
        size = Size(w * 0.68f, h * 0.68f),
        cornerRadius = CornerRadius(w * 0.20f)
    )
    drawCircle(
        color = if (isOn) Color(0xFF10B981) else Color(0xFF38BDF8),
        radius = w * 0.12f,
        center = Offset(w * 0.50f, h * 0.50f)
    )
}
