package com.antigravity.unihome.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.ViewGroup
import android.widget.Toast
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.antigravity.unihome.BuildConfig
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.antigravity.unihome.connectors.TuyaQrChallenge
import com.antigravity.unihome.connectors.XiaomiCloudConnector
import com.antigravity.unihome.connectors.YandexIoTConnector
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.antigravity.unihome.model.ConnectorStatus
import com.antigravity.unihome.model.DeviceCategory
import com.antigravity.unihome.model.Ecosystem
import com.antigravity.unihome.ui.UniHomeUiState
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.components.NativeAppLauncher
import com.antigravity.unihome.ui.theme.*

@Composable
fun ConnectionsScreen(
    state: UniHomeUiState,
    viewModel: UniHomeViewModel,
    onOpenCamerasTab: () -> Unit
) {
    val context = LocalContext.current
    val prefs = viewModel.prefs

    var yandexToken by remember { mutableStateOf(prefs.yandexToken) }
    var showYandexWebLogin by remember { mutableStateOf(false) }

    var tuyaUserCode by remember { mutableStateOf(prefs.tuyaUserCode) }
    var showTuyaAdvanced by remember { mutableStateOf(false) }
    var tuyaAccessId by remember { mutableStateOf(prefs.tuyaAccessId) }
    var tuyaSecret by remember { mutableStateOf(prefs.tuyaAccessSecret) }
    var tuyaUid by remember { mutableStateOf(prefs.tuyaUid) }
    var tuyaRegion by remember { mutableStateOf(prefs.tuyaRegion) }

    var miUser by remember { mutableStateOf(prefs.xiaomiUsername) }
    var miPass by remember { mutableStateOf(prefs.xiaomiPassword) }
    var miServer by remember { mutableStateOf(prefs.xiaomiServer) }
    var miUserId by remember { mutableStateOf(prefs.xiaomiUserId) }
    var miToken by remember { mutableStateOf(prefs.xiaomiServiceToken) }
    var miSsec by remember { mutableStateOf(prefs.xiaomiSsecurity) }
    var showMiAdvanced by remember { mutableStateOf(false) }

    var mideaEmail by remember { mutableStateOf(prefs.mideaEmail) }
    var mideaPass by remember { mutableStateOf(prefs.mideaPassword) }

    var sauresEmail by remember { mutableStateOf(prefs.sauresEmail) }
    var sauresPass by remember { mutableStateOf(prefs.sauresPassword) }
    var eircAccount by remember { mutableStateOf(prefs.eircAccountNumber) }
    var eircLogin by remember { mutableStateOf(prefs.eircLogin) }
    var eircPass by remember { mutableStateOf(prefs.eircPassword) }
    var eircCode by remember { mutableStateOf("") }
    var eircLoginType by remember { mutableStateOf(prefs.eircLoginType) }
    var eircAuto by remember { mutableStateOf(prefs.eircAutoSubmitEnabled) }

    // Google Home state
    var showGoogleManual by remember { mutableStateOf(false) }
    var ghManualName by remember { mutableStateOf("") }
    var ghManualIp by remember { mutableStateOf("") }
    var ghManualRoom by remember { mutableStateOf("Гостиная") }
    var ghSdmProject by remember { mutableStateOf(prefs.googleSdmProjectId) }
    var ghSdmToken by remember { mutableStateOf(prefs.googleSdmAccessToken) }

    // Honor / Honor Choice state
    var showHonorManual by remember { mutableStateOf(false) }
    var honorManualName by remember { mutableStateOf("") }
    var honorManualBrand by remember { mutableStateOf("Honor Choice") }
    var honorManualIp by remember { mutableStateOf("") }
    var honorManualBle by remember { mutableStateOf("") }
    var honorManualRoom by remember { mutableStateOf("Гостиная") }
    var honorManualCategory by remember { mutableStateOf(DeviceCategory.LIGHT) }

    // Home Assistant state
    var haUrl by remember { mutableStateOf(prefs.homeAssistantUrl) }
    var haToken by remember { mutableStateOf(prefs.homeAssistantToken) }

    // Local LAN BLE Lock Gateway state
    var bleGwUrl by remember { mutableStateOf(prefs.bleGatewayUrl) }
    var bleGwPin by remember { mutableStateOf("") }

    var familyPin by remember { mutableStateOf("") }
    var showUpdateAdvanced by remember { mutableStateOf(false) }
    var updateRepo by remember { mutableStateOf(prefs.githubUpdateRepo) }
    var updateToken by remember { mutableStateOf(prefs.githubUpdateToken) }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (content.isNullOrBlank()) {
                Toast.makeText(context, "Не удалось прочитать файл профиля", Toast.LENGTH_SHORT).show()
            } else {
                viewModel.importFamilyProfile(content, familyPin)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Подключения", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Все экосистемы умного дома", color = TextSecondary, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.reopenOnboarding() }) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = "Мастер настройки", tint = AccentCyan)
                }
                Button(
                    onClick = { viewModel.syncAll() },
                    enabled = !state.isSyncing,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                ) {
                    Text(if (state.isSyncing) "Синхр..." else "Обновить всё", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Smart Deduplication Toggle
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.MergeType, contentDescription = null, tint = AccentEmerald)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Умное объединение дубликатов", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Склеивает одинаковые устройства (например Tuya+Яндекс, Midea+Яндекс, Mi Home+Яндекс) в одну карточку.",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Switch(
                            checked = state.dedupEnabled,
                            onCheckedChange = { viewModel.setDeduplication(it) }
                        )
                    }
                }
            }

            // PRIVATE GITHUB UPDATES & AUTO-UPDATE
            item {
                val rel = state.availableUpdate
                val hasNew = rel?.hasUpdate == true
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, if (hasNew) AccentEmerald.copy(alpha = 0.7f) else AccentCyan.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (hasNew) Icons.Rounded.SystemUpdate else Icons.Rounded.CloudDone,
                                contentDescription = null,
                                tint = if (hasNew) AccentEmerald else AccentCyan,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Обновление UniHome", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    state.updateStatusMessage,
                                    color = if (hasNew) AccentEmerald else TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SurfaceElevated
                            ) {
                                Text(
                                    "v${BuildConfig.VERSION_NAME}",
                                    color = AccentCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Автообновление", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Автоматически проверять новые версии в приватном GitHub при запуске",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Switch(
                                checked = state.autoUpdateEnabled,
                                onCheckedChange = { viewModel.toggleAutoUpdate(it) }
                            )
                        }

                        if (state.isDownloadingUpdate) {
                            LinearProgressIndicator(
                                progress = { (state.updateDownloadProgress / 100f).coerceIn(0f, 1f) },
                                color = AccentEmerald,
                                trackColor = SurfaceElevated,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }

                        if (hasNew) {
                            val release = rel!!
                            if (release.releaseNotes.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = SurfaceElevated,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        release.releaseNotes.take(280),
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                            Button(
                                onClick = { viewModel.downloadAndInstallUpdate(context) },
                                enabled = !state.isDownloadingUpdate,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AccentEmerald,
                                    contentColor = Color(0xFF041C13)
                                )
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (state.isDownloadingUpdate) "Загрузка ${state.updateDownloadProgress}%..." else "Скачать и установить ${release.tagName}",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { viewModel.checkForUpdates(silent = false) },
                                enabled = !state.isCheckingUpdate && !state.isDownloadingUpdate,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f))
                            ) {
                                if (state.isCheckingUpdate) {
                                    CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = AccentCyan)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Проверяю...", color = TextPrimary, fontSize = 12.sp)
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Проверить обновления", color = TextPrimary, fontSize = 12.sp)
                                }
                            }
                            TextButton(onClick = { showUpdateAdvanced = !showUpdateAdvanced }) {
                                Text(if (showUpdateAdvanced) "Скрыть" else "GitHub", color = TextSecondary, fontSize = 11.sp)
                            }
                        }

                        if (showUpdateAdvanced) {
                            OutlinedTextField(
                                value = updateRepo,
                                onValueChange = { updateRepo = it },
                                label = { Text("Репозиторий (owner/repo)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = updateToken,
                                onValueChange = { updateToken = it },
                                label = { Text("GitHub токен (для приватного репо)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = { viewModel.saveUpdateRepoSettings(updateRepo, updateToken) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Сохранить и проверить")
                            }
                        }
                    }
                }
            }

            // ENCRYPTED FAMILY ACCESS PROFILE (SHARE ALL 6 AUTHORIZATIONS IN 1 TAP)
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Group, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Семейный профиль (все авторизации)", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    "Переносит все 6 экосистем, комнаты, камеры и автообновление на телефон члена семьи за 1 шаг под вашим семейным PIN (AES-256).",
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }

                        OutlinedTextField(
                            value = familyPin,
                            onValueChange = { familyPin = it },
                            label = { Text("Семейный PIN-код (от 4 символов)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    viewModel.exportFamilyProfileFile(context, familyPin).fold(
                                        onSuccess = { file ->
                                            val uri = FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file
                                            )
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "application/octet-stream"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(Intent.EXTRA_SUBJECT, "Семейный профиль UniHome")
                                                putExtra(
                                                    Intent.EXTRA_TEXT,
                                                    "Семейный профиль UniHome — откройте в UniHome → Связи → Загрузить файл и введите семейный PIN."
                                                )
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(shareIntent, "Отправить семье"))
                                        },
                                        onFailure = { err ->
                                            Toast.makeText(context, err.message ?: "Ошибка экспорта", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentViolet, contentColor = Color.White)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Отправить семье", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.exportFamilyProfileBlob(familyPin).fold(
                                        onSuccess = { blob ->
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("UniHome Family Profile", blob))
                                            Toast.makeText(context, "Зашифрованный профиль скопирован — отправьте в семейный чат!", Toast.LENGTH_LONG).show()
                                        },
                                        onFailure = { err ->
                                            Toast.makeText(context, err.message ?: "Ошибка экспорта", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                },
                                border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.55f))
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Код", color = TextPrimary, fontSize = 12.sp)
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    if (familyPin.trim().length < 4) {
                                        Toast.makeText(context, "Сначала введите семейный PIN-код (от 4 символов)", Toast.LENGTH_SHORT).show()
                                    } else {
                                        importFileLauncher.launch(arrayOf("*/*"))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.55f))
                            ) {
                                Icon(Icons.Rounded.FileOpen, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Загрузить файл", color = TextPrimary, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (clip.isBlank()) {
                                        Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
                                    } else {
                                        viewModel.importFamilyProfile(clip, familyPin)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.55f))
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Из буфера", color = TextPrimary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Reset Drag & Drop Placements Button
            item {
                OutlinedButton(
                    onClick = { viewModel.resetAllPlacements() },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Сбросить раскладку карточек по домам и комнатам", color = TextSecondary, fontSize = 12.sp)
                }
            }

            // 1. YANDEX IOT
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.YANDEX,
                    status = state.statuses[Ecosystem.YANDEX],
                    subtitle = "Автоматически загрузит все ваши дома, комнаты, устройства, колонки Алисы и сценарии."
                ) {
                    Button(
                        onClick = { showYandexWebLogin = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentViolet, contentColor = Color.White)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Войти через Яндекс ID (авто-токен)", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = yandexToken,
                        onValueChange = { yandexToken = it },
                        label = { Text("Или вставьте OAuth-токен (y0_...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.saveYandexToken(yandexToken) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Сохранить и синхронизировать")
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.YANDEX) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть приложение", tint = AccentViolet)
                        }
                    }
                }
            }

            // 2. TUYA SMART (Official Home Assistant QR / User Code Login — no iot.tuya.com needed!)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.TUYA,
                    status = state.statuses[Ecosystem.TUYA],
                    subtitle = "Розетки, автоматы с кВт/В/А, датчики климата, выключатели. Вход по QR без iot.tuya.com: Tuya Smart → Профиль → ⚙ → Учётная запись и безопасность → Код пользователя."
                ) {
                    OutlinedTextField(
                        value = tuyaUserCode,
                        onValueChange = { tuyaUserCode = it },
                        label = { Text("Код пользователя (User Code) из Tuya Smart") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.startTuyaQrLogin(tuyaUserCode) },
                            enabled = !state.isRequestingTuyaQr,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(Ecosystem.TUYA.accentHex),
                                contentColor = Color.White
                            )
                        ) {
                            if (state.isRequestingTuyaQr) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(8.dp))
                                Text("Создаю QR...")
                            } else {
                                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Войти по QR-коду (без ключей)", fontWeight = FontWeight.Bold)
                            }
                        }
                        if (prefs.getTuyaSharingSession() != null) {
                            TextButton(onClick = { viewModel.logoutTuyaSharing() }) {
                                Text("Выйти", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.TUYA) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Tuya", tint = AccentCoral)
                        }
                    }

                    TextButton(onClick = { showTuyaAdvanced = !showTuyaAdvanced }) {
                        Text(if (showTuyaAdvanced) "Скрыть ключи iot.tuya.com" else "Альтернатива: ключи iot.tuya.com")
                    }
                    if (showTuyaAdvanced) {
                        OutlinedTextField(
                            value = tuyaAccessId,
                            onValueChange = { tuyaAccessId = it },
                            label = { Text("Access ID (Client ID)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = tuyaSecret,
                            onValueChange = { tuyaSecret = it },
                            label = { Text("Access Secret") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = tuyaUid,
                                onValueChange = { tuyaUid = it },
                                label = { Text("Tuya App UID") },
                                singleLine = true,
                                modifier = Modifier.weight(1.4f)
                            )
                            OutlinedTextField(
                                value = tuyaRegion,
                                onValueChange = { tuyaRegion = it },
                                label = { Text("Регион (eu)") },
                                singleLine = true,
                                modifier = Modifier.weight(0.7f)
                            )
                        }
                        Button(
                            onClick = { viewModel.saveTuyaCreds(tuyaAccessId, tuyaSecret, tuyaUid, tuyaRegion) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Подключить через iot.tuya.com")
                        }
                    }
                }
            }

            // 3. XIAOMI MI HOME (vevs-style Multi-Region Global + China + 2FA WebView)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.MI_HOME,
                    status = state.statuses[Ecosystem.MI_HOME],
                    subtitle = "Одновременно загружает устройства из регионов RU, CN и DE под одним Xiaomi ID — камеры (P2P + PTZ), замки BLE, пылесосы, шлюзы, розетки и датчики."
                ) {
                    // Multi-region chips (RU + CN + DE selected by default)
                    Text("Активные серверы (как в моде vevs):", color = TextSecondary, fontSize = 11.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(XiaomiCloudConnector.ALL_REGIONS) { reg ->
                            val active = reg in state.xiaomiRegions
                            FilterChip(
                                selected = active,
                                onClick = { viewModel.toggleXiaomiRegion(reg) },
                                label = { Text(XiaomiCloudConnector.regionLabel(reg), fontSize = 11.sp) }
                            )
                        }
                    }

                    // Primary 1-tap Xiaomi WebView Login (handles 2FA, SMS, QR, Captcha seamlessly!)
                    Button(
                        onClick = { viewModel.openXiaomiWebLogin() },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(Ecosystem.MI_HOME.accentHex),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Войти через Xiaomi ID (Global + Китай)", fontWeight = FontWeight.Bold)
                    }

                    TextButton(onClick = { showMiAdvanced = !showMiAdvanced }) {
                        Text(if (showMiAdvanced) "Скрыть вход по паролю / токену" else "Альтернатива: логин/пароль или ServiceToken")
                    }
                    if (showMiAdvanced) {
                        OutlinedTextField(
                            value = miUser,
                            onValueChange = { miUser = it },
                            label = { Text("Xiaomi Email / ID / Телефон") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = miPass,
                            onValueChange = { miPass = it },
                            label = { Text("Пароль Xiaomi") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = miUserId,
                            onValueChange = { miUserId = it },
                            label = { Text("Xiaomi userId (если по токену)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = miToken,
                            onValueChange = { miToken = it },
                            label = { Text("serviceToken (опционально)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = miSsec,
                            onValueChange = { miSsec = it },
                            label = { Text("ssecurity (опционально)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { viewModel.saveXiaomiCreds(miUser, miPass, miServer, miUserId, miToken, miSsec) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Войти по логину / токену")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { viewModel.scanXiaomiBle() },
                            enabled = !state.isScanningBle,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Поиск BLE (фумигатор)", fontSize = 12.sp)
                        }
                        if (state.statuses[Ecosystem.MI_HOME]?.isConfigured == true) {
                            TextButton(onClick = { viewModel.logoutXiaomi() }) {
                                Text("Выйти", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.MI_HOME) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Mi Home", tint = Color(Ecosystem.MI_HOME.accentHex))
                        }
                    }

                    if (state.discoveredBle.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Найденные Xiaomi BLE рядом:", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            state.discoveredBle.forEach { ble ->
                                Text("• ${ble.name} (${ble.address}) RSSI ${ble.rssi} dBm", color = TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = BorderSubtle)
                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "BLE-шлюз замка Xiaomi (LAN)",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Пассивный приём статуса, заряда, входов и тревог E30 по локальному Wi-Fi — не мешает Mi Home на основном телефоне.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { viewModel.scanBleGateways() },
                            enabled = !state.isScanningBleGateway,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isScanningBleGateway) "Поиск шлюза..." else "Найти шлюз в Wi-Fi",
                                fontSize = 12.sp
                            )
                        }
                    }
                    if (state.discoveredBleGateways.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.discoveredBleGateways.forEach { gw ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceElevated,
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(gw.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text("${gw.baseUrl} • пакетов замка: ${gw.matchingLockPackets}", color = TextSecondary, fontSize = 11.sp)
                                        }
                                        Button(
                                            onClick = { bleGwUrl = gw.baseUrl },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                                        ) {
                                            Text("Выбрать", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!state.bleGatewayPaired) {
                        OutlinedTextField(
                            value = bleGwUrl,
                            onValueChange = { bleGwUrl = it },
                            label = { Text("IP или URL шлюза (например, http://192.168.1.100:8788)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = bleGwPin,
                            onValueChange = { bleGwPin = it.filter { ch -> ch.isDigit() }.take(6) },
                            label = { Text("6-значный PIN с экрана шлюза") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                viewModel.pairBleGateway(bleGwUrl, bleGwPin)
                                bleGwPin = ""
                            },
                            enabled = !state.isPairingBleGateway && bleGwUrl.isNotBlank() && bleGwPin.length == 6,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                        ) {
                            Text(
                                if (state.isPairingBleGateway) "Привязка..." else "Привязать по PIN",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        if (state.bleGatewayStatusText.isNotBlank()) {
                            Text(
                                text = state.bleGatewayStatusText,
                                color = if (state.bleGatewayStatusText.startsWith("⚠")) AccentAmber else AccentEmerald,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Button(
                            onClick = { viewModel.provisionLockToBleGateway() },
                            enabled = !state.isProvisioningBleGateway,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color(0xFF04131E))
                        ) {
                            Text(
                                if (state.isProvisioningBleGateway) "Передаю ключи..." else "Передать ключи замка E30 на шлюз",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { viewModel.testBleGateway() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Проверить связь", fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                bleGwUrl = ""
                                bleGwPin = ""
                                viewModel.disconnectBleGateway()
                            }) {
                                Text("Отключить", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // 4. MIDEA SMARTHOME
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.MIDEA,
                    status = state.statuses[Ecosystem.MIDEA],
                    subtitle = "Электрический водонагреватель (Кухня). Также может управляться через связку с Яндексом."
                ) {
                    OutlinedTextField(
                        value = mideaEmail,
                        onValueChange = { mideaEmail = it },
                        label = { Text("Email Midea SmartHome") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = mideaPass,
                        onValueChange = { mideaPass = it },
                        label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.saveMideaCreds(mideaEmail, mideaPass) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Подключить Midea")
                        }
                        if (state.statuses[Ecosystem.MIDEA]?.isConfigured == true) {
                            TextButton(onClick = {
                                mideaEmail = ""
                                mideaPass = ""
                                viewModel.logoutMidea()
                            }) {
                                Text("Выйти", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.MIDEA) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Midea", tint = Color(Ecosystem.MIDEA.accentHex))
                        }
                    }
                }
            }

            // 5. SAURES (УМНЫЕ СЧЁТЧИКИ ЭЛЕКТРОЭНЕРГИИ / ВОДЫ)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.SAURES,
                    status = state.statuses[Ecosystem.SAURES],
                    subtitle = "Прямой опрос счётчика «Электричество» (Энергомера) и других счётчиков SAURES — актуальные кВт·ч, тарифы Т1/Т2/Т3 и заряд батареи."
                ) {
                    OutlinedTextField(
                        value = sauresEmail,
                        onValueChange = { sauresEmail = it },
                        label = { Text("Email от личного кабинета SAURES") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sauresPass,
                        onValueChange = { sauresPass = it },
                        label = { Text("Пароль SAURES") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.saveSauresCreds(sauresEmail, sauresPass) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(Ecosystem.SAURES.accentHex),
                                contentColor = Color(0xFF04131E)
                            )
                        ) {
                            Text("Подключить SAURES", fontWeight = FontWeight.Bold)
                        }
                        if (state.statuses[Ecosystem.SAURES]?.isConfigured == true) {
                            TextButton(onClick = {
                                sauresEmail = ""
                                sauresPass = ""
                                viewModel.logoutSaures()
                            }) {
                                Text("Выйти", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = BorderSubtle)
                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "Автопередача Т1/Т2 в ЕИРЦ СПб (ikus.pesc.ru)",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Каждый месяц 24-го числа автоматически передаёт актуальные показания Т1 и Т2 из SAURES в ЛК ЕИРЦ СПб.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    OutlinedTextField(
                        value = eircAccount,
                        onValueChange = { eircAccount = it },
                        label = { Text("Лицевой счёт ЕИРЦ СПб") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = eircLogin,
                        onValueChange = {
                            eircLogin = it
                            eircLoginType = if (it.contains("@")) "EMAIL" else "PHONE"
                        },
                        label = { Text("Телефон или Email от ЛК ЕИРЦ СПб") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = eircPass,
                        onValueChange = { eircPass = it },
                        label = { Text("Пароль ЛК ЕИРЦ СПб") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Автопередача 24-го числа каждого месяца",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = eircAuto,
                            onCheckedChange = {
                                eircAuto = it
                                viewModel.saveEircSettings(eircAccount, it)
                            }
                        )
                    }
                    if (state.pendingEirc2fa != null) {
                        OutlinedTextField(
                            value = eircCode,
                            onValueChange = { eircCode = it },
                            label = { Text("Код подтверждения (${state.pendingEirc2fa?.confirmationType})") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { viewModel.confirmEirc2fa(eircCode) },
                            enabled = !state.isSubmittingEirc && eircCode.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color(0xFF04131E))
                        ) {
                            Text("Подтвердить код 2FA", fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.loginEirc(eircLogin, eircPass, eircLoginType, eircAccount) },
                            enabled = !state.isSubmittingEirc,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                        ) {
                            Text(if (state.eircConnected) "Обновить вход ЕИРЦ" else "Войти в ЕИРЦ СПб", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        if (state.eircConnected) {
                            Button(
                                onClick = { viewModel.submitSauresToEircNow() },
                                enabled = !state.isSubmittingEirc,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color(0xFF04131E))
                            ) {
                                Text("Передать сейчас", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                    if (state.eircLastSubmitText.isNotBlank()) {
                        Text("✓ ${state.eircLastSubmitText}", color = AccentEmerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (state.eircLastSubmitError.isNotBlank()) {
                        Text("⚠ ${state.eircLastSubmitError}", color = AccentAmber, fontSize = 11.sp)
                    }
                    if (state.eircConnected) {
                        TextButton(onClick = { viewModel.logoutEirc() }) {
                            Text("Выйти из ЕИРЦ СПб", color = AccentCoral, fontSize = 12.sp)
                        }
                    }
                }
            }

            // 5b. GOOGLE HOME (LAN CAST / mDNS + SDM CLOUD)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.GOOGLE_HOME,
                    status = state.statuses[Ecosystem.GOOGLE_HOME],
                    subtitle = "Поиск колонок Google Nest, Nest Hub, Chromecast и Google TV в локальной Wi-Fi сети, а также опционально Google Home Cloud (SDM)."
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.scanGoogleHomeDevices() },
                            enabled = !state.isScanningGoogleHome,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(Ecosystem.GOOGLE_HOME.accentHex),
                                contentColor = Color.White
                            )
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isScanningGoogleHome) "Поиск в Wi-Fi..." else "Найти Google Home",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.GOOGLE_HOME) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Google Home", tint = Color(Ecosystem.GOOGLE_HOME.accentHex))
                        }
                    }

                    if (state.discoveredGoogleHome.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Найденные устройства Google Home:", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            state.discoveredGoogleHome.forEach { dev ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceElevated,
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text("${dev.modelName} • ${dev.ip}", color = TextSecondary, fontSize = 11.sp)
                                        }
                                        Button(
                                            onClick = { viewModel.addGoogleHomeDevice(dev) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                                        ) {
                                            Text("Добавить", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.googleHomeDevices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Добавленные устройства (${state.googleHomeDevices.size}):", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            state.googleHomeDevices.forEach { cfg ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("• ${cfg.name} (${cfg.localIp.ifBlank { cfg.room }})", color = TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { viewModel.removeGoogleHomeDevice(cfg.id) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Удалить", tint = AccentCoral, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = { showGoogleManual = !showGoogleManual },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            if (showGoogleManual) "Скрыть ручное добавление и SDM Cloud ▲" else "Добавить по IP / Google SDM Cloud ▼",
                            color = AccentCyan,
                            fontSize = 12.sp
                        )
                    }

                    if (showGoogleManual) {
                        OutlinedTextField(
                            value = ghManualName,
                            onValueChange = { ghManualName = it },
                            label = { Text("Название (например, Nest Mini)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = ghManualIp,
                                onValueChange = { ghManualIp = it },
                                label = { Text("IP-адрес") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = ghManualRoom,
                                onValueChange = { ghManualRoom = it },
                                label = { Text("Комната") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(
                            onClick = {
                                viewModel.addGoogleHomeManual(ghManualName, ghManualIp, ghManualRoom, DeviceCategory.SPEAKER)
                                ghManualName = ""
                                ghManualIp = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Добавить устройство Google Home")
                        }
                        HorizontalDivider(color = BorderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                        OutlinedTextField(
                            value = ghSdmProject,
                            onValueChange = { ghSdmProject = it },
                            label = { Text("Google SDM Project ID (опционально)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = ghSdmToken,
                            onValueChange = { ghSdmToken = it },
                            label = { Text("Google OAuth2 Access Token") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { viewModel.saveGoogleSdmCredentials(ghSdmProject, ghSdmToken) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Сохранить Google SDM Cloud")
                        }
                    }
                }
            }

            // 5c. HONOR & HONOR CHOICE (Wi-Fi / HiLink / Matter + BLE)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.HONOR_CHOICE,
                    status = state.statuses[Ecosystem.HONOR_CHOICE],
                    subtitle = "Поиск и добавление устройств Honor и Honor Choice (лампы, очистители, пылесосы, датчики, роутеры) по Wi-Fi (HiLink/Matter) и Bluetooth LE."
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.scanHonorDevices() },
                            enabled = !state.isScanningHonor,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(Ecosystem.HONOR_CHOICE.accentHex),
                                contentColor = Color(0xFF04131E)
                            )
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isScanningHonor) "Поиск Honor..." else "Найти Honor / Choice",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.HONOR_CHOICE) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Honor AI Space", tint = Color(Ecosystem.HONOR_CHOICE.accentHex))
                        }
                    }

                    if (state.discoveredHonor.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Найденные устройства Honor / Honor Choice:", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            state.discoveredHonor.forEach { dev ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceElevated,
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${dev.name} (${dev.brandLine})", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            val meta = buildString {
                                                append(dev.protocol)
                                                if (dev.localIp.isNotBlank()) append(" • ${dev.localIp}")
                                                else if (dev.bleAddress.isNotBlank()) append(" • ${dev.bleAddress}")
                                                dev.rssi?.let { append(" (${it} dBm)") }
                                            }
                                            Text(meta, color = TextSecondary, fontSize = 11.sp)
                                        }
                                        Button(
                                            onClick = { viewModel.addHonorDevice(dev) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                                        ) {
                                            Text("Добавить", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.honorDevices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Добавленные устройства (${state.honorDevices.size}):", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            state.honorDevices.forEach { cfg ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("• ${cfg.name} (${cfg.brandLine} • ${cfg.room})", color = TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { viewModel.removeHonorDevice(cfg.id) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Удалить", tint = AccentCoral, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = { showHonorManual = !showHonorManual },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            if (showHonorManual) "Скрыть ручное добавление ▲" else "Добавить Honor / Honor Choice вручную ▼",
                            color = AccentCyan,
                            fontSize = 12.sp
                        )
                    }

                    if (showHonorManual) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = honorManualBrand == "Honor Choice",
                                onClick = { honorManualBrand = "Honor Choice" },
                                label = { Text("Honor Choice", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = honorManualBrand == "Honor",
                                onClick = { honorManualBrand = "Honor" },
                                label = { Text("Honor", fontSize = 12.sp) }
                            )
                        }
                        OutlinedTextField(
                            value = honorManualName,
                            onValueChange = { honorManualName = it },
                            label = { Text("Название (например, Лампа Honor Choice)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = honorManualIp,
                                onValueChange = { honorManualIp = it },
                                label = { Text("IP (если Wi-Fi)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = honorManualBle,
                                onValueChange = { honorManualBle = it },
                                label = { Text("MAC (если BLE)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = honorManualRoom,
                            onValueChange = { honorManualRoom = it },
                            label = { Text("Комната") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val cats = listOf(
                                DeviceCategory.LIGHT,
                                DeviceCategory.CLIMATE_AC,
                                DeviceCategory.VACUUM,
                                DeviceCategory.SOCKET,
                                DeviceCategory.SENSOR,
                                DeviceCategory.HUB,
                                DeviceCategory.OTHER
                            )
                            items(cats) { cat ->
                                FilterChip(
                                    selected = honorManualCategory == cat,
                                    onClick = { honorManualCategory = cat },
                                    label = { Text(cat.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Button(
                            onClick = {
                                viewModel.addHonorManual(
                                    name = honorManualName,
                                    brandLine = honorManualBrand,
                                    category = honorManualCategory,
                                    ip = honorManualIp,
                                    bleAddress = honorManualBle,
                                    room = honorManualRoom
                                )
                                honorManualName = ""
                                honorManualIp = ""
                                honorManualBle = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Добавить $honorManualBrand")
                        }
                    }
                }
            }

            // 5d. HOME ASSISTANT (mDNS + REST API)
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.HOME_ASSISTANT,
                    status = state.statuses[Ecosystem.HOME_ASSISTANT],
                    subtitle = "Автопоиск сервера Home Assistant в локальной Wi-Fi сети и подключение через Long-Lived Access Token (свет, розетки, климат, пылесосы, замки, датчики)."
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { viewModel.scanHomeAssistantServers() },
                            enabled = !state.isScanningHomeAssistant,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isScanningHomeAssistant) "Поиск в Wi-Fi..." else "Найти сервер в Wi-Fi",
                                fontSize = 12.sp
                            )
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.HOME_ASSISTANT) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть Home Assistant", tint = Color(Ecosystem.HOME_ASSISTANT.accentHex))
                        }
                    }

                    if (state.discoveredHomeAssistant.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Найденные серверы Home Assistant:", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            state.discoveredHomeAssistant.forEach { srv ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceElevated,
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(srv.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                if (srv.version.isNotBlank()) "${srv.baseUrl} • v${srv.version}" else srv.baseUrl,
                                                color = TextSecondary,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Button(
                                            onClick = { haUrl = srv.baseUrl },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                                        ) {
                                            Text("Выбрать", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = haUrl,
                        onValueChange = { haUrl = it },
                        label = { Text("URL сервера (например, http://192.168.1.100:8123)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = haToken,
                        onValueChange = { haToken = it },
                        label = { Text("Long-Lived Access Token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { viewModel.saveHomeAssistantCreds(haUrl, haToken) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(Ecosystem.HOME_ASSISTANT.accentHex),
                                contentColor = Color(0xFF04131E)
                            )
                        ) {
                            Text("Подключить Home Assistant", fontWeight = FontWeight.Bold)
                        }
                        if (state.statuses[Ecosystem.HOME_ASSISTANT]?.isConfigured == true) {
                            TextButton(onClick = {
                                haUrl = ""
                                haToken = ""
                                viewModel.logoutHomeAssistant()
                            }) {
                                Text("Выйти", color = AccentCoral, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // 6. TDSEE / ONVIF CAMERAS
            item {
                EcosystemCard(
                    ecosystem = Ecosystem.TDSEE,
                    status = state.statuses[Ecosystem.TDSEE],
                    subtitle = "Любые IP-камеры с RTSP и ONVIF PTZ (Tenda / TDSEE, Tapo, Hikvision, Dahua и др.) — автопоиск в домашней сети или ручной ввод URL."
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenCamerasTab,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                        ) {
                            Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Настроить RTSP / ONVIF")
                        }
                        IconButton(onClick = { NativeAppLauncher.openEcosystemApp(context, Ecosystem.TDSEE) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Открыть TDSEE", tint = AccentCyan)
                        }
                    }
                }
            }

            // 7. NAS 24/7 SERVER & GEMINI / AURADESK VOICE BRIDGE
            item {
                val scope = rememberCoroutineScope()
                var bridgeEnabled by remember { mutableStateOf(prefs.auraBridgeEnabled) }
                var bridgeToken by remember { mutableStateOf(prefs.auraBridgeToken) }
                var synologyUrl by remember { mutableStateOf(prefs.synologyBridgeUrl) }
                var synologyExtUrl by remember { mutableStateOf(prefs.synologyExternalUrl) }
                var synMode by remember { mutableStateOf(prefs.synologyMode) }
                var synologySyncStatus by remember { mutableStateOf("") }
                val localIp = remember { com.antigravity.unihome.data.UniHomeBridgeServer.getLocalIpv4() ?: "127.0.0.1" }
                val bridgeUrl = "http://$localIp:8788"
                val app = context.applicationContext as com.antigravity.unihome.UniHomeApplication

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Свой сервер 24/7 (Docker / NAS) и Мост Gemini",
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Режим телефона: ${
                                        when (synMode) {
                                            "always" -> "через свой сервер 24/7 (LAN / HTTPS)"
                                            "auto" -> "гибрид (локально + свой сервер)"
                                            else -> "обычный (напрямую, без сервера)"
                                        }
                                    }\nЛокальный мост на этом телефоне: $bridgeUrl",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                            Switch(
                                checked = bridgeEnabled,
                                onCheckedChange = { enabled ->
                                    bridgeEnabled = enabled
                                    prefs.auraBridgeEnabled = enabled
                                    if (enabled) {
                                        app.bridgeServer.start()
                                        com.antigravity.unihome.data.UniHomeBridgeService.ensureStarted(context)
                                    } else {
                                        com.antigravity.unihome.data.UniHomeBridgeService.stop(context)
                                        app.bridgeServer.stop()
                                    }
                                }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf("off" to "Как обычно", "always" to "Свой сервер", "auto" to "Гибрид").forEach { (modeKey, modeTitle) ->
                                FilterChip(
                                    selected = synMode == modeKey,
                                    onClick = {
                                        synMode = modeKey
                                        prefs.synologyMode = modeKey
                                    },
                                    label = { Text(modeTitle, fontSize = 11.sp) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = synologyUrl,
                            onValueChange = { synologyUrl = it },
                            label = { Text("Локальный адрес NAS (напр. http://192.168.1.X:8788)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = synologyExtUrl,
                            onValueChange = { synologyExtUrl = it },
                            label = { Text("Внешний HTTPS-адрес (напр. https://your-nas:5222/unihome)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = bridgeToken,
                            onValueChange = { bridgeToken = it },
                            label = { Text("PIN / Токен доступа (необязательно)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (synologySyncStatus.isNotBlank()) {
                            Text(synologySyncStatus, color = AccentCyan, fontSize = 12.sp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    prefs.auraBridgeToken = bridgeToken
                                    prefs.synologyBridgeUrl = synologyUrl
                                    prefs.synologyExternalUrl = synologyExtUrl
                                    prefs.synologyMode = synMode
                                    Toast.makeText(context, "Настройки сервера сохранены", Toast.LENGTH_SHORT).show()
                                    viewModel.syncAll()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                            ) {
                                Text("Сохранить")
                            }
                            OutlinedButton(
                                onClick = {
                                    prefs.auraBridgeToken = bridgeToken
                                    prefs.synologyBridgeUrl = synologyUrl
                                    prefs.synologyExternalUrl = synologyExtUrl
                                    synologySyncStatus = "Проверка связи с сервером…"
                                    scope.launch {
                                        val res = app.repository.synology.ping(synologyUrl, synologyExtUrl, bridgeToken)
                                        synologySyncStatus = res.fold(
                                            onSuccess = { p ->
                                                val via = if (p.isExternal) "внешний HTTPS" else "локально LAN"
                                                "✓ Онлайн ($via): ${p.devicesCount} устр., ${p.scenariosCount} сцен. · Яндекс ${if (p.hasYandex) "✓" else "—"} · Tuya ${if (p.hasTuya) "✓" else "—"}"
                                            },
                                            onFailure = { "⚠ ${it.message}" }
                                        )
                                    }
                                }
                            ) {
                                Text("Проверить")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    prefs.auraBridgeToken = bridgeToken
                                    prefs.synologyBridgeUrl = synologyUrl
                                    prefs.synologyExternalUrl = synologyExtUrl
                                    synologySyncStatus = "Отправка токенов и устройств на сервер…"
                                    scope.launch {
                                        val summary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            com.antigravity.unihome.data.SmartCommandExecutor(app.repository).getDevicesSummaryJson()
                                        }
                                        val payload = org.json.JSONObject()
                                            .put("yandexToken", prefs.yandexToken)
                                            .put("bridgeToken", bridgeToken.trim())
                                            .put("cachedDevices", summary.optJSONArray("devices"))
                                            .put("cachedScenarios", summary.optJSONArray("scenarios"))
                                        prefs.getTuyaSharingSession()?.let { ts ->
                                            payload.put("tuyaSession", org.json.JSONObject()
                                                .put("userCode", ts.userCode)
                                                .put("endpoint", ts.endpoint)
                                                .put("terminalId", ts.terminalId)
                                                .put("uid", ts.uid)
                                                .put("accessToken", ts.accessToken)
                                                .put("refreshToken", ts.refreshToken)
                                                .put("expireAtMs", ts.expireAtMs)
                                                .put("username", ts.username)
                                            )
                                        }
                                        val res = app.repository.synology.pushConfigSync(synologyUrl, synologyExtUrl, bridgeToken, payload)
                                        synologySyncStatus = res.fold(
                                            onSuccess = { "✓ $it" },
                                            onFailure = { "⚠ ${it.message}" }
                                        )
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color(0xFF041C13))
                            ) {
                                Text("☁ На сервер")
                            }
                            OutlinedButton(
                                onClick = {
                                    prefs.auraBridgeToken = bridgeToken
                                    prefs.synologyBridgeUrl = synologyUrl
                                    prefs.synologyExternalUrl = synologyExtUrl
                                    synologySyncStatus = "Загрузка ключей и устройств с сервера…"
                                    scope.launch {
                                        val res = app.repository.synology.pullConfig(synologyUrl, synologyExtUrl, bridgeToken)
                                        res.fold(
                                            onSuccess = { b ->
                                                if (b.yandexToken.isNotBlank()) prefs.yandexToken = b.yandexToken
                                                b.tuyaSession?.let { prefs.saveTuyaSharingSession(it) }
                                                prefs.synologyMode = synMode
                                                synologySyncStatus = "✓ Загружено с сервера: Яндекс ${if (b.yandexToken.isNotBlank()) "✓" else "—"}, Tuya ${if (b.tuyaSession != null) "✓" else "—"} (${b.devicesCount} устр.)"
                                                viewModel.syncAll()
                                            },
                                            onFailure = { synologySyncStatus = "⚠ ${it.message}" }
                                        )
                                    }
                                }
                            ) {
                                Text("⬇ С сервера")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showYandexWebLogin) {
        YandexOAuthOverlay(
            onDismiss = { showYandexWebLogin = false },
            onTokenCaptured = { token ->
                yandexToken = token
                showYandexWebLogin = false
                viewModel.saveYandexToken(token)
            }
        )
    }

    state.pendingXiaomiVerificationUrl?.let { miUrl ->
        XiaomiWebLoginOverlay(
            startUrl = miUrl,
            onDismiss = { viewModel.dismissXiaomiVerification() },
            onPassTokenCaptured = { uid, passToken ->
                viewModel.completeXiaomiWebLogin(uid, passToken)
            }
        )
    }

    state.pendingTuyaQr?.let { challenge ->
        TuyaQrLoginDialog(
            challenge = challenge,
            onSaveAndOpenTuya = { bmp ->
                val saved = saveQrBitmapToGallery(context, bmp)
                Toast.makeText(
                    context,
                    if (saved) "QR сохранён в Галерею! В Tuya Smart нажмите «+» → Сканировать → Альбом"
                    else "Откройте Tuya Smart и отсканируйте QR-код",
                    Toast.LENGTH_LONG
                ).show()
                NativeAppLauncher.openEcosystemApp(context, Ecosystem.TUYA)
            },
            onCheckNow = { viewModel.checkTuyaQrNow() },
            onDismiss = { viewModel.dismissTuyaQr() }
        )
    }
    }
}

@Composable
private fun TuyaQrLoginDialog(
    challenge: TuyaQrChallenge,
    onSaveAndOpenTuya: (Bitmap) -> Unit,
    onCheckNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val qrBitmap = remember(challenge.qrContent) {
        generateQrBitmap(challenge.qrContent, 560)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text("Вход в Tuya Smart по QR", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    modifier = Modifier.size(220.dp)
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "QR-код входа Tuya Smart",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp)
                    )
                }
                Text(
                    "На одном телефоне: нажмите кнопку ниже — QR сохранится в Галерею и откроется Tuya Smart. Там нажмите «+» → «Сканировать» → значок «Альбом» в правом верхнем углу → выберите этот QR и подтвердите вход.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                Button(
                    onClick = { onSaveAndOpenTuya(qrBitmap) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(Ecosystem.TUYA.accentHex),
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Сохранить QR и открыть Tuya Smart", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AccentCyan)
                    Text("Автоматически жду подтверждения...", color = AccentCyan, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCheckNow) {
                Text("Проверить вход", color = AccentEmerald, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = TextSecondary)
            }
        }
    )
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap {
    val hints = mapOf(
        EncodeHintType.MARGIN to 2,
        EncodeHintType.CHARACTER_SET to "UTF-8"
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val offset = y * sizePx
        for (x in 0 until sizePx) {
            pixels[offset + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
    }
}

private fun saveQrBitmapToGallery(context: Context, bitmap: Bitmap): Boolean = runCatching {
    val filename = "UniHome_Tuya_QR_${System.currentTimeMillis()}.png"
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/UniHome")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    resolver.openOutputStream(uri)?.use { out ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    } ?: return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
    true
}.getOrDefault(false)

@Composable
private fun EcosystemCard(
    ecosystem: Ecosystem,
    status: ConnectorStatus?,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val accent = Color(ecosystem.accentHex)
    val connected = status?.isConnected == true

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, if (connected) accent.copy(alpha = 0.6f) else BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (connected) AccentEmerald else accent.copy(alpha = 0.45f))
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(ecosystem.displayName, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        status?.message ?: "Не подключено",
                        color = if (connected) AccentEmerald else TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            Text(subtitle, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            content()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YandexOAuthOverlay(
    onDismiss: () -> Unit,
    onTokenCaptured: (String) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f)
            .imePadding(),
        color = SurfaceCard
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceCard)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Вход в Яндекс Умный Дом", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = TextPrimary)
                }
            }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setBackgroundColor(android.graphics.Color.WHITE)
                        webChromeClient = WebChromeClient()
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        var captured = false
                        webViewClient = object : WebViewClient() {
                            private fun inspectUrl(url: String?): Boolean {
                                if (captured || url == null) return false
                                val match = Regex("access_token=([^&\\s]+)").find(url)
                                if (match != null) {
                                    captured = true
                                    onTokenCaptured(match.groupValues[1])
                                    return true
                                }
                                return false
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                return inspectUrl(request?.url?.toString())
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                inspectUrl(url)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!inspectUrl(url) && !captured) {
                                    view?.evaluateJavascript("window.location.href") { href ->
                                        inspectUrl(href?.trim('"'))
                                    }
                                }
                            }
                        }
                        loadUrl(YandexIoTConnector.OAUTH_GUIDE_URL)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun XiaomiWebLoginOverlay(
    startUrl: String,
    onDismiss: () -> Unit,
    onPassTokenCaptured: (userId: String, passToken: String) -> Unit
) {
    var currentUrl by remember { mutableStateOf(startUrl) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun extractCookiesNow(url: String?, onFound: (String, String) -> Unit): Boolean {
        val cm = CookieManager.getInstance()
        val cookieSources = listOfNotNull(
            url,
            "https://account.xiaomi.com",
            "https://account.xiaomi.com/fe/service/login/password",
            "https://account.xiaomi.com/pass",
            "https://sts.api.io.mi.com"
        ).mapNotNull { cm.getCookie(it) }.joinToString("; ")

        val uid = Regex("""(?:^|;\s*)userId=([^;\s]+)""").find(cookieSources)?.groupValues?.get(1)
        val passToken = Regex("""(?:^|;\s*)passToken=([^;\s]+)""").find(cookieSources)?.groupValues?.get(1)
        if (!uid.isNullOrBlank() && !passToken.isNullOrBlank() && uid != "0") {
            cm.flush()
            onFound(uid, passToken)
            return true
        }
        return false
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f)
            .imePadding(),
        color = SurfaceCard
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceCard)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Вход в Xiaomi ID (Global + Китай)", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        currentUrl.removePrefix("https://").take(42),
                        color = TextSecondary,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
                TextButton(
                    onClick = {
                        if (!extractCookiesNow(currentUrl, onPassTokenCaptured)) {
                            webViewRef?.reload()
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text("Готово", color = AccentEmerald, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = TextPrimary)
                }
            }
            if (pageProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { pageProgress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = AccentCyan
                )
            }
            AndroidView(
                factory = { ctx ->
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setBackgroundColor(android.graphics.Color.WHITE)
                        cm.setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

                        var captured = false
                        fun checkNow(u: String?) {
                            if (captured) return
                            if (extractCookiesNow(u) { uid, pt ->
                                    captured = true
                                    onPassTokenCaptured(uid, pt)
                                }
                            ) {
                                Log.i("UniHomeWeb", "Captured Xiaomi passToken for userId")
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                pageProgress = newProgress
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                Log.d("UniHomeWeb", "JS [${consoleMessage?.messageLevel()}]: ${consoleMessage?.message()}")
                                return super.onConsoleMessage(consoleMessage)
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val u = request?.url?.toString()
                                if (u != null) currentUrl = u
                                checkNow(u)
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                if (url != null) currentUrl = url
                                checkNow(url)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url != null) currentUrl = url
                                Log.d("UniHomeWeb", "Loaded: $url")
                                checkNow(url)
                            }

                            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                                Log.e("UniHomeWeb", "WebView err on ${request?.url}: ${error?.description}")
                            }
                        }
                        webViewRef = this
                        loadUrl(startUrl)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}
