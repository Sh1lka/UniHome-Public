package com.antigravity.unihome.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.antigravity.unihome.connectors.YandexIoTConnector
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.model.HomeLocation
import com.antigravity.unihome.ui.UniHomeUiState
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

private enum class OnboardingEcosystemOption(
    val title: String,
    val subtitle: String,
    val accentHex: Long,
    val icon: ImageVector
) {
    YANDEX("Дом с Алисой (Яндекс)", "Свет, розетки, кондиционеры, колонки, ИК-пульты", 0xFF8B5CF6, Icons.Rounded.RecordVoiceOver),
    MI_HOME("Mi Home (Xiaomi)", "Устройства RU / CN / DE, камеры P2P+PTZ, замки, пылесосы", 0xFFFF6900, Icons.Rounded.Home),
    TUYA("Tuya Smart / Smart Life", "Вход по QR-коду: розетки, автоматы кВт, датчики климата", 0xFFEF4444, Icons.Rounded.QrCode2),
    MIDEA("SmartHome (Midea)", "Водонагреватели, кондиционеры и техника Midea", 0xFF3B82F6, Icons.Rounded.AcUnit),
    SAURES("SAURES (Счётчики)", "Умные счётчики электричества, воды и газа", 0xFF0EA5E9, Icons.Rounded.ElectricMeter),
    GOOGLE_HOME("Google Home", "Поиск Nest, Chromecast, Google TV в Wi-Fi + SDM Cloud", 0xFF4285F4, Icons.Rounded.Cast),
    HONOR_CHOICE("Honor / Honor Choice", "Поиск устройств Honor и Honor Choice (Wi-Fi / HiLink / BLE)", 0xFF00A8E8, Icons.Rounded.DevicesOther),
    HOME_ASSISTANT("Home Assistant", "Автопоиск сервера в Wi-Fi и управление по Long-Lived токену", 0xFF18BCF2, Icons.Rounded.Dns),
    LOCAL_LAN("Камеры ONVIF и Android TV", "Автопоиск IP-камер (RTSP/PTZ) и приставок Ugoos в Wi-Fi", 0xFF10B981, Icons.Rounded.Radar)
}

@Composable
fun OnboardingScreen(
    state: UniHomeUiState,
    viewModel: UniHomeViewModel
) {
    var step by remember { mutableIntStateOf(0) }
    var selectedOptions by remember {
        mutableStateOf(setOf(OnboardingEcosystemOption.YANDEX, OnboardingEcosystemOption.MI_HOME))
    }
    var showYandexWebLogin by remember { mutableStateOf(false) }

    // Form fields for selected ecosystems
    var miUser by remember { mutableStateOf(viewModel.prefs.xiaomiUsername) }
    var miPass by remember { mutableStateOf(viewModel.prefs.xiaomiPassword) }
    var miRegions by remember { mutableStateOf(state.xiaomiRegions.toSet()) }
    var tuyaUserCode by remember { mutableStateOf(viewModel.prefs.tuyaUserCode) }
    var mideaEmail by remember { mutableStateOf(viewModel.prefs.mideaEmail) }
    var mideaPass by remember { mutableStateOf(viewModel.prefs.mideaPassword) }
    var sauresEmail by remember { mutableStateOf(viewModel.prefs.sauresEmail) }
    var sauresPass by remember { mutableStateOf(viewModel.prefs.sauresPassword) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF0D1424), BgObsidian))
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Step Indicator Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                (0..3).forEach { idx ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (idx <= step) AccentCyan else SurfaceElevated)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            TextButton(onClick = { viewModel.completeOnboarding() }) {
                Text("Пропустить", color = TextSecondary, fontSize = 12.sp)
            }
        }

        // Scrollable Step Content
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (step) {
                0 -> OnboardingWelcomeStep()
                1 -> OnboardingEcosystemSelectStep(
                    selected = selectedOptions,
                    onToggle = { opt ->
                        selectedOptions = if (opt in selectedOptions) selectedOptions - opt else selectedOptions + opt
                    }
                )
                2 -> OnboardingConnectStep(
                    selected = selectedOptions,
                    state = state,
                    miUser = miUser,
                    onMiUserChange = { miUser = it },
                    miPass = miPass,
                    onMiPassChange = { miPass = it },
                    miRegions = miRegions,
                    onToggleMiRegion = { r ->
                        val next = if (r in miRegions) miRegions - r else miRegions + r
                        if (next.isNotEmpty()) miRegions = next
                    },
                    tuyaUserCode = tuyaUserCode,
                    onTuyaUserCodeChange = { tuyaUserCode = it },
                    mideaEmail = mideaEmail,
                    onMideaEmailChange = { mideaEmail = it },
                    mideaPass = mideaPass,
                    onMideaPassChange = { mideaPass = it },
                    sauresEmail = sauresEmail,
                    onSauresEmailChange = { sauresEmail = it },
                    sauresPass = sauresPass,
                    onSauresPassChange = { sauresPass = it },
                    onOpenYandexLogin = { showYandexWebLogin = true },
                    onConnectXiaomi = {
                        viewModel.prefs.saveXiaomiRegions(miRegions.toList())
                        viewModel.saveXiaomiCreds(miUser, miPass, miRegions.firstOrNull() ?: "ru", "", "", "")
                    },
                    onStartTuyaQr = { viewModel.startTuyaQrLogin(tuyaUserCode) },
                    onConnectMidea = { viewModel.saveMideaCreds(mideaEmail, mideaPass) },
                    onConnectSaures = { viewModel.saveSauresCreds(sauresEmail, sauresPass) },
                    onScanOnvif = { viewModel.discoverOnvifCameras() },
                    onScanUgoos = { viewModel.scanUgoosBoxesOnLan() }
                )
                3 -> OnboardingSummaryStep(
                    state = state,
                    onToggleDedup = { viewModel.setDeduplication(it) },
                    onRefresh = { viewModel.syncAll() }
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        // Bottom Navigation Bar
        Surface(
            color = SurfaceCard,
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (step > 0) {
                    OutlinedButton(
                        onClick = { step-- },
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Назад", color = TextPrimary)
                    }
                }
                Button(
                    onClick = {
                        when (step) {
                            0 -> step = 1
                            1 -> step = if (selectedOptions.isEmpty()) 3 else 2
                            2 -> {
                                viewModel.syncAll()
                                step = 3
                            }
                            else -> viewModel.completeOnboarding()
                        }
                    },
                    modifier = Modifier.weight(1f).height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (step == 3) AccentEmerald else AccentCyan,
                        contentColor = Color(0xFF04131E)
                    )
                ) {
                    Text(
                        text = when (step) {
                            0 -> "Начать настройку"
                            1 -> if (selectedOptions.isEmpty()) "Пропустить выбор" else "Далее (${selectedOptions.size})"
                            2 -> "Проверить устройства"
                            else -> "Открыть мой умный дом"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    if (step < 3) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    if (showYandexWebLogin) {
        OnboardingYandexWebLoginDialog(
            onTokenReceived = { token ->
                showYandexWebLogin = false
                viewModel.saveYandexToken(token)
            },
            onDismiss = { showYandexWebLogin = false }
        )
    }
}

@Composable
private fun OnboardingWelcomeStep() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(92.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(AccentCyan.copy(alpha = 0.28f), AccentViolet.copy(alpha = 0.28f)))
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Home, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(48.dp))
        }

        Text(
            text = "Добро пожаловать в UniHome",
            color = TextPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = "Единый пульт управления для всех ваших устройств умного дома без переключения между приложениями.",
            color = TextSecondary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp
        )

        Spacer(Modifier.height(4.dp))

        OnboardingFeatureRow(
            icon = Icons.Rounded.Hub,
            accent = AccentCyan,
            title = "6 экосистем в одном окне",
            desc = "Дом с Алисой, Mi Home (RU/CN/DE), Tuya Smart, Midea, SAURES, камеры ONVIF/RTSP и Android TV."
        )
        OnboardingFeatureRow(
            icon = Icons.Rounded.Lock,
            accent = AccentEmerald,
            title = "Полная приватность",
            desc = "Все токены и пароли шифруются локально на вашем смартфоне (AES-256). Никаких сторонних серверов."
        )
        OnboardingFeatureRow(
            icon = Icons.Rounded.AutoAwesome,
            accent = AccentViolet,
            title = "Умная склейка и локальная работа",
            desc = "Дубли устройств автоматически объединяются, а колонки, камеры и приставки работают мгновенно по Wi-Fi."
        )
    }
}

@Composable
private fun OnboardingFeatureRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    desc: String
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(desc, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}

@Composable
private fun OnboardingEcosystemSelectStep(
    selected: Set<OnboardingEcosystemOption>,
    onToggle: (OnboardingEcosystemOption) -> Unit
) {
    Text(
        "Какие экосистемы вы используете?",
        color = TextPrimary,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold
    )
    Text(
        "Отметьте нужные — на следующем шаге мы подключим только их. Остальные можно добавить позже во вкладке «Связи».",
        color = TextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp
    )

    OnboardingEcosystemOption.entries.forEach { opt ->
        val isChecked = opt in selected
        val accent = Color(opt.accentHex)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (isChecked) accent.copy(alpha = 0.14f) else SurfaceCard,
            border = BorderStroke(if (isChecked) 1.5.dp else 1.dp, if (isChecked) accent else BorderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle(opt) }
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(opt.icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(opt.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(opt.subtitle, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
                }
                Checkbox(
                    checked = isChecked,
                    onCheckedChange = { onToggle(opt) },
                    colors = CheckboxDefaults.colors(checkedColor = accent)
                )
            }
        }
    }
}

@Composable
private fun OnboardingConnectStep(
    selected: Set<OnboardingEcosystemOption>,
    state: UniHomeUiState,
    miUser: String,
    onMiUserChange: (String) -> Unit,
    miPass: String,
    onMiPassChange: (String) -> Unit,
    miRegions: Set<String>,
    onToggleMiRegion: (String) -> Unit,
    tuyaUserCode: String,
    onTuyaUserCodeChange: (String) -> Unit,
    mideaEmail: String,
    onMideaEmailChange: (String) -> Unit,
    mideaPass: String,
    onMideaPassChange: (String) -> Unit,
    sauresEmail: String,
    onSauresEmailChange: (String) -> Unit,
    sauresPass: String,
    onSauresPassChange: (String) -> Unit,
    onOpenYandexLogin: () -> Unit,
    onConnectXiaomi: () -> Unit,
    onStartTuyaQr: () -> Unit,
    onConnectMidea: () -> Unit,
    onConnectSaures: () -> Unit,
    onScanOnvif: () -> Unit,
    onScanUgoos: () -> Unit
) {
    Text(
        "Подключение аккаунтов",
        color = TextPrimary,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold
    )
    Text(
        "Войдите в выбранные сервисы — можно подключить один сейчас, а остальные добавить в любой момент.",
        color = TextSecondary,
        fontSize = 13.sp
    )

    if (OnboardingEcosystemOption.YANDEX in selected) {
        val st = state.statuses[Ecosystem.YANDEX]
        OnboardingConnectCard(
            title = "Дом с Алисой (Яндекс)",
            accent = AccentViolet,
            connectedText = if (st?.isConnected == true) "✓ ${st.message}" else null
        ) {
            Button(
                onClick = onOpenYandexLogin,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentViolet, contentColor = Color.White)
            ) {
                Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Войти через Яндекс ID", fontWeight = FontWeight.Bold)
            }
        }
    }

    if (OnboardingEcosystemOption.MI_HOME in selected) {
        val st = state.statuses[Ecosystem.MI_HOME]
        OnboardingConnectCard(
            title = "Mi Home (Xiaomi)",
            accent = Color(Ecosystem.MI_HOME.accentHex),
            connectedText = if (st?.isConnected == true) "✓ ${st.message}" else null
        ) {
            OutlinedTextField(
                value = miUser,
                onValueChange = onMiUserChange,
                label = { Text("Email, телефон или Xiaomi ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = miPass,
                onValueChange = onMiPassChange,
                label = { Text("Пароль Mi Account") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ru" to "RU", "cn" to "CN", "de" to "EU").forEach { (code, lbl) ->
                    FilterChip(
                        selected = code in miRegions,
                        onClick = { onToggleMiRegion(code) },
                        label = { Text(lbl, fontSize = 12.sp) }
                    )
                }
            }
            Button(
                onClick = onConnectXiaomi,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(Ecosystem.MI_HOME.accentHex),
                    contentColor = Color.White
                )
            ) {
                Text("Войти в Mi Home", fontWeight = FontWeight.Bold)
            }
        }
    }

    if (OnboardingEcosystemOption.TUYA in selected) {
        val st = state.statuses[Ecosystem.TUYA]
        OnboardingConnectCard(
            title = "Tuya Smart / Smart Life",
            accent = Color(Ecosystem.TUYA.accentHex),
            connectedText = if (st?.isConnected == true) "✓ ${st.message}" else null
        ) {
            Text(
                "Tuya Smart → Профиль → ⚙ → Учётная запись и безопасность → Код пользователя",
                color = TextSecondary,
                fontSize = 11.sp
            )
            OutlinedTextField(
                value = tuyaUserCode,
                onValueChange = onTuyaUserCodeChange,
                label = { Text("Код пользователя Tuya") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = onStartTuyaQr,
                enabled = !state.isRequestingTuyaQr,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(Ecosystem.TUYA.accentHex),
                    contentColor = Color.White
                )
            ) {
                Text(if (state.isRequestingTuyaQr) "Генерирую QR-код..." else "Получить QR-код для входа", fontWeight = FontWeight.Bold)
            }
            state.pendingTuyaQr?.let { qr ->
                val bmp = remember(qr.qrContent) { generateOnboardingQrBitmap(qr.qrContent) }
                if (bmp != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Tuya QR",
                            modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp))
                        )
                        Text(
                            "Отсканируйте QR-код в приложении Tuya Smart (иконка сканера в правом верхнем углу)",
                            color = AccentAmber,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    if (OnboardingEcosystemOption.MIDEA in selected) {
        val st = state.statuses[Ecosystem.MIDEA]
        OnboardingConnectCard(
            title = "SmartHome (Midea)",
            accent = Color(Ecosystem.MIDEA.accentHex),
            connectedText = if (st?.isConnected == true) "✓ ${st.message}" else null
        ) {
            OutlinedTextField(
                value = mideaEmail,
                onValueChange = onMideaEmailChange,
                label = { Text("Email Midea SmartHome") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = mideaPass,
                onValueChange = onMideaPassChange,
                label = { Text("Пароль") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = onConnectMidea,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(Ecosystem.MIDEA.accentHex),
                    contentColor = Color.White
                )
            ) {
                Text("Подключить Midea", fontWeight = FontWeight.Bold)
            }
        }
    }

    if (OnboardingEcosystemOption.SAURES in selected) {
        val st = state.statuses[Ecosystem.SAURES]
        OnboardingConnectCard(
            title = "SAURES (Счётчики)",
            accent = Color(Ecosystem.SAURES.accentHex),
            connectedText = if (st?.isConnected == true) "✓ ${st.message}" else null
        ) {
            OutlinedTextField(
                value = sauresEmail,
                onValueChange = onSauresEmailChange,
                label = { Text("Email личного кабинета SAURES") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = sauresPass,
                onValueChange = onSauresPassChange,
                label = { Text("Пароль SAURES") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = onConnectSaures,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(Ecosystem.SAURES.accentHex),
                    contentColor = Color(0xFF04131E)
                )
            ) {
                Text("Подключить SAURES", fontWeight = FontWeight.Bold)
            }
        }
    }

    if (OnboardingEcosystemOption.LOCAL_LAN in selected) {
        OnboardingConnectCard(
            title = "Локальная сеть Wi-Fi",
            accent = AccentEmerald,
            connectedText = if (state.discoveredCameras.isNotEmpty() || state.ugoosIp.isNotBlank()) {
                "✓ Камер: ${state.discoveredCameras.size} • ТВ-приставка: ${state.ugoosIp.ifBlank { "не задана" }}"
            } else null
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onScanOnvif,
                    enabled = !state.isScanningOnvif,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.6f))
                ) {
                    Text(
                        if (state.isScanningOnvif) "Поиск..." else "Найти камеры",
                        color = AccentEmerald,
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(
                    onClick = onScanUgoos,
                    enabled = !state.isScanningUgoos,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.6f))
                ) {
                    Text(
                        if (state.isScanningUgoos) "Поиск..." else "Найти Android TV",
                        color = AccentCyan,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingConnectCard(
    title: String,
    accent: Color,
    connectedText: String?,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, if (connectedText != null) AccentEmerald else accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                if (connectedText != null) {
                    Text("Готово", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (connectedText != null) {
                Text(connectedText, color = AccentEmerald, fontSize = 12.sp)
            }
            content()
        }
    }
}

@Composable
private fun OnboardingSummaryStep(
    state: UniHomeUiState,
    onToggleDedup: (Boolean) -> Unit,
    onRefresh: () -> Unit
) {
    val homes = remember(state.devices, state.customRooms) {
        HomeLocation.resolveHomes(state.devices, state.customRooms.keys.toList())
    }
    val connectedEcos = state.statuses.values.count { it.isConnected }

    Text(
        "Всё готово к запуску!",
        color = TextPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold
    )
    Text(
        "UniHome загрузил ваши дома и устройства. Все карточки можно перетаскивать между комнатами и добавлять в Избранное.",
        color = TextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Сводка импорта", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                if (state.isSyncing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AccentCyan)
                } else {
                    IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить", tint = AccentCyan)
                    }
                }
            }
            Text("Подключено экосистем: $connectedEcos", color = AccentEmerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("Найдено устройств: ${state.devices.size}", color = TextPrimary, fontSize = 13.sp)
            Text("Сценариев: ${state.scenarios.size}", color = TextSecondary, fontSize = 13.sp)
            Text(
                "Дома: ${homes.joinToString(", ") { it.displayName }}",
                color = AccentCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text("Объединять дубли устройств", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Если устройство есть и в Яндексе, и в Tuya/Mi Home — объединить в одну умную карточку.",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(checked = state.dedupEnabled, onCheckedChange = onToggleDedup)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OnboardingYandexWebLoginDialog(
    onTokenReceived: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = RoundedCornerShape(20.dp),
            color = SurfaceCard
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Вход в Яндекс ID", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = TextSecondary)
                    }
                }
                AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                private fun checkUrl(url: String?): Boolean {
                                    val u = url.orEmpty()
                                    val m = Regex("access_token=([^&\\s]+)").find(u)
                                    if (m != null) {
                                        CookieManager.getInstance().flush()
                                        onTokenReceived(m.groupValues[1])
                                        return true
                                    }
                                    return false
                                }

                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                                    checkUrl(request?.url?.toString())

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    checkUrl(url)
                                }
                            }
                            loadUrl(YandexIoTConnector.OAUTH_GUIDE_URL)
                        }
                    }
                )
            }
        }
    }
}

private fun generateOnboardingQrBitmap(content: String, sizePx: Int = 512): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    bmp
}.getOrNull()
