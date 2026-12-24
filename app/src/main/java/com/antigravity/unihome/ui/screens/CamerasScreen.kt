package com.antigravity.unihome.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.antigravity.unihome.connectors.XiaomiCameraState
import com.antigravity.unihome.model.*
import com.antigravity.unihome.ui.UniHomeUiState
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.components.NativeAppLauncher
import com.antigravity.unihome.ui.components.RealisticDeviceIcon
import com.antigravity.unihome.ui.theme.*
import kotlinx.coroutines.delay
import java.util.UUID
import kotlin.math.abs

private data class FullscreenStreamSession(
    val camera: CameraConfig,
    val streamUrl: String,
    val protocol: String
)

@Composable
fun CamerasScreen(
    state: UniHomeUiState,
    viewModel: UniHomeViewModel,
    focusedCameraId: String? = null,
    onClearFocusedCamera: () -> Unit = {},
    onBackToHome: () -> Unit = {},
    onFullscreenChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    var editingCamera by remember { mutableStateOf<CameraConfig?>(null) }
    var archiveCamera by remember { mutableStateOf<CameraConfig?>(null) }
    var activeLocalRtspId by remember { mutableStateOf<String?>(null) }
    var fullscreenSession by remember { mutableStateOf<FullscreenStreamSession?>(null) }
    var pendingRebootCamera by remember { mutableStateOf<CameraConfig?>(null) }

    val focusedCamera = remember(focusedCameraId, state.cameras) {
        focusedCameraId?.let { id -> state.cameras.firstOrNull { it.id == id } }
    }

    // Auto-start live video immediately when a user opens a specific camera card from Dashboard!
    LaunchedEffect(focusedCamera?.id, focusedCamera?.xiaomiDid, focusedCamera?.rtspUrl) {
        val cam = focusedCamera ?: return@LaunchedEffect
        val isCloudActive = state.activeCloudStreams.containsKey(cam.id)
        val isCloudLoading = cam.id in state.loadingCameraIds
        when {
            cam.rtspUrl.isNotBlank() -> {
                activeLocalRtspId = cam.id
            }
            cam.ecosystem == Ecosystem.MI_HOME && cam.xiaomiDid.isNotBlank() && !isCloudActive && !isCloudLoading -> {
                viewModel.startXiaomiCloudStream(cam)
            }
            cam.ecosystem == Ecosystem.HOME_ASSISTANT && cam.haEntityId.isNotBlank() && !isCloudActive && !isCloudLoading -> {
                viewModel.startHomeAssistantStream(cam)
            }
        }
    }

    LaunchedEffect(fullscreenSession) {
        onFullscreenChanged(fullscreenSession != null)
    }

    DisposableEffect(Unit) {
        onDispose { onFullscreenChanged(false) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (focusedCamera != null) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledIconButton(
                            onClick = onBackToHome,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = SurfaceCard,
                                contentColor = TextPrimary
                            )
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад в Дом", modifier = Modifier.size(20.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                focusedCamera.name,
                                color = TextPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                "${focusedCamera.home.displayName} • ${focusedCamera.room}",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onClearFocusedCamera,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.GridView, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Все (${state.cameras.size})", fontSize = 12.sp)
                    }
                } else {
                    Column {
                        Text("Камеры", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("Xiaomi P2P + ONVIF PTZ + свайпы и полный экран", color = TextSecondary, fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.discoverOnvifCameras() },
                            enabled = !state.isScanningOnvif,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            if (state.isScanningOnvif) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AccentCyan)
                            } else {
                                Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("Поиск", fontSize = 12.sp)
                        }
                        FilledIconButton(
                            onClick = {
                                editingCamera = CameraConfig(
                                    id = "cam_${UUID.randomUUID().toString().take(8)}",
                                    name = "Новая камера",
                                    home = HomeLocation.DEFAULT,
                                    room = "Улица",
                                    ecosystem = Ecosystem.LOCAL_ONVIF,
                                    supportsPtz = true
                                )
                            },
                            modifier = Modifier.size(38.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = AccentCyan,
                                contentColor = Color(0xFF04131E)
                            )
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Добавить камеру")
                        }
                    }
                }
            }

            // Discovered ONVIF cameras banner
            if (focusedCamera == null && state.discoveredCameras.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF0F2D24),
                    border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Найдены ONVIF-камеры в сети:",
                            color = AccentEmerald,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        state.discoveredCameras.forEach { disc ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(disc.label, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Text(disc.xAddr, color = TextSecondary, fontSize = 11.sp)
                                }
                                TextButton(onClick = {
                                    editingCamera = CameraConfig(
                                        id = "cam_onvif_${disc.ip.replace('.', '_')}",
                                        name = disc.label,
                                        home = HomeLocation.DEFAULT,
                                        room = "Камеры",
                                        ecosystem = Ecosystem.LOCAL_ONVIF,
                                        onvifUrl = disc.xAddr,
                                        rtspUrl = "rtsp://admin:@${disc.ip}:554/profile0",
                                        supportsPtz = true
                                    )
                                }) {
                                    Text("Настроить")
                                }
                            }
                        }
                    }
                }
            }

            val displayedCameras = remember(focusedCamera, state.cameras) {
                if (focusedCamera != null) listOf(focusedCamera) else state.cameras
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(displayedCameras, key = { it.id }) { cam ->
                    val cloudStream = state.activeCloudStreams[cam.id]
                    val isLoading = cam.id in state.loadingCameraIds
                    val activeUrl = cloudStream?.streamUrl
                        ?: if (activeLocalRtspId == cam.id && cam.rtspUrl.isNotBlank()) cam.rtspUrl else null
                    val activeProto = cloudStream?.protocol ?: if (activeUrl != null) "RTSP" else null
                    val isXiaomiCloudBound = cam.ecosystem == Ecosystem.MI_HOME && cam.xiaomiDid.isNotBlank()
                    val xiaomiCamState = state.xiaomiCameraStates[cam.id]
                    val powerSocket = remember(cam.id, state.devices) { viewModel.findPowerSocketForCamera(cam) }
                    val isFavCam = remember(cam.id, state.devices) { viewModel.isCameraFavorite(cam, state.devices) }
                    val isRebooting = cam.id in state.rebootingCameraIds
                    // Pause inline player while this exact camera is open in Fullscreen so stream isn't opened twice
                    val isFullscreenThis = fullscreenSession?.camera?.id == cam.id

                    CameraHubCard(
                        camera = cam,
                        isFocusedSingleView = focusedCamera != null,
                        isFavorite = isFavCam,
                        activeStreamUrl = if (isFullscreenThis) null else activeUrl,
                        isStreamActive = activeUrl != null,
                        activeProtocol = activeProto,
                        isLoadingStream = isLoading,
                        isXiaomiCloudBound = isXiaomiCloudBound,
                        xiaomiState = xiaomiCamState,
                        powerSocketName = powerSocket?.name,
                        isRebootingPower = isRebooting,
                        onPlayToggle = {
                            when {
                                activeUrl != null -> {
                                    if (cloudStream != null) viewModel.stopXiaomiCloudStream(cam)
                                    if (activeLocalRtspId == cam.id) activeLocalRtspId = null
                                }
                                cam.rtspUrl.isNotBlank() -> {
                                    activeLocalRtspId = cam.id
                                }
                                isXiaomiCloudBound -> {
                                    viewModel.startXiaomiCloudStream(cam)
                                }
                                cam.ecosystem == Ecosystem.HOME_ASSISTANT && cam.haEntityId.isNotBlank() -> {
                                    viewModel.startHomeAssistantStream(cam)
                                }
                                cam.ecosystem == Ecosystem.TDSEE -> {
                                    NativeAppLauncher.openEcosystemApp(context, Ecosystem.TDSEE)
                                }
                                else -> {
                                    editingCamera = cam
                                }
                            }
                        },
                        onEnterFullscreen = {
                            if (activeUrl != null) {
                                fullscreenSession = FullscreenStreamSession(cam, activeUrl, activeProto ?: "LIVE")
                            }
                        },
                        onToggleFavorite = { viewModel.toggleCameraFavorite(cam) },
                        onEdit = { editingCamera = cam },
                        onPtzMove = { dx, dy -> viewModel.movePtz(cam, dx, dy) },
                        onXiaomiTogglePower = { viewModel.toggleXiaomiCameraPower(cam) },
                        onXiaomiToggleTracking = { viewModel.toggleXiaomiCameraTracking(cam) },
                        onXiaomiCycleNight = { viewModel.cycleXiaomiNightVision(cam) },
                        onXiaomiCalibrate = { viewModel.calibrateXiaomiCamera(cam) },
                        onOpenNative = { NativeAppLauncher.openEcosystemApp(context, cam.ecosystem) },
                        onOpenNativeAdjacent = { NativeAppLauncher.openEcosystemAppAdjacent(context, cam.ecosystem) },
                        onOpenArchive = { archiveCamera = cam },
                        onRequestPowerReboot = { pendingRebootCamera = cam }
                    )
                }
            }
        }

        // ================= IMMERSIVE FULLSCREEN CAMERA OVERLAY =================
        archiveCamera?.let { cam ->
            CameraArchiveDialog(
                camera = cam,
                haBaseUrl = viewModel.prefs.homeAssistantUrl,
                onOpenNativeArchive = { eco ->
                    if (eco == Ecosystem.MI_HOME && cam.xiaomiDid.isNotBlank()) {
                        NativeAppLauncher.openMiHomeDevice(context, cam.xiaomiDid, cam.xiaomiModel)
                    } else {
                        NativeAppLauncher.openEcosystemApp(context, eco)
                    }
                },
                onPlayRtspArchive = { archiveRtspUrl ->
                    archiveCamera = null
                    fullscreenSession = FullscreenStreamSession(
                        camera = cam,
                        streamUrl = archiveRtspUrl,
                        protocol = "RTSP Архив"
                    )
                },
                onDismiss = { archiveCamera = null }
            )
        }

        fullscreenSession?.let { fs ->
            val cam = state.cameras.firstOrNull { it.id == fs.camera.id } ?: fs.camera
            val isXiaomiBound = cam.ecosystem == Ecosystem.MI_HOME && cam.xiaomiDid.isNotBlank()
            FullscreenCameraOverlay(
                camera = cam,
                streamUrl = fs.streamUrl,
                protocol = fs.protocol,
                isXiaomiCloudBound = isXiaomiBound,
                xiaomiState = state.xiaomiCameraStates[cam.id],
                onExitFullscreen = { fullscreenSession = null },
                onPtzMove = { dx, dy -> viewModel.movePtz(cam, dx, dy) },
                onXiaomiTogglePower = { viewModel.toggleXiaomiCameraPower(cam) },
                onXiaomiToggleTracking = { viewModel.toggleXiaomiCameraTracking(cam) },
                onXiaomiCycleNight = { viewModel.cycleXiaomiNightVision(cam) },
                onXiaomiCalibrate = { viewModel.calibrateXiaomiCamera(cam) }
            )
        }
    }

    editingCamera?.let { cam ->
        CameraConfigDialog(
            initial = cam,
            onDismiss = { editingCamera = null },
            onAutoFetchRtsp = { draft, onUrl ->
                viewModel.fetchOnvifRtspForCamera(draft, onUrl)
            },
            onSave = { updated ->
                viewModel.saveCameraConfig(updated)
                editingCamera = null
            }
        )
    }

    pendingRebootCamera?.let { cam ->
        val sockName = viewModel.findPowerSocketForCamera(cam)?.name ?: "розетка камера"
        AlertDialog(
            onDismissRequest = { pendingRebootCamera = null },
            containerColor = SurfaceCard,
            icon = { Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(30.dp)) },
            title = { Text("Перезагрузить питание «${cam.name}»?", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Умная розетка «$sockName» выключится на 5 секунд и автоматически включится обратно. Удобно, если камера или 4G-соединение на даче зависли.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.rebootCameraViaSocket(cam)
                        pendingRebootCamera = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentAmber, contentColor = Color(0xFF1A1204))
                ) {
                    Text("Перезагрузить", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRebootCamera = null }) {
                    Text("Отмена", color = TextPrimary)
                }
            }
        )
    }
}

@Composable
private fun CameraHubCard(
    camera: CameraConfig,
    isFocusedSingleView: Boolean = false,
    isFavorite: Boolean = false,
    activeStreamUrl: String?,
    isStreamActive: Boolean,
    activeProtocol: String?,
    isLoadingStream: Boolean,
    isXiaomiCloudBound: Boolean,
    xiaomiState: XiaomiCameraState?,
    powerSocketName: String?,
    isRebootingPower: Boolean,
    onPlayToggle: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEdit: () -> Unit,
    onPtzMove: (Float, Float) -> Unit,
    onXiaomiTogglePower: () -> Unit,
    onXiaomiToggleTracking: () -> Unit,
    onXiaomiCycleNight: () -> Unit,
    onXiaomiCalibrate: () -> Unit,
    onOpenNative: () -> Unit,
    onOpenNativeAdjacent: () -> Unit,
    onOpenArchive: () -> Unit,
    onRequestPowerReboot: () -> Unit
) {
    val ecoColor = Color(camera.ecosystem.accentHex)
    val canPtz = camera.supportsPtz && (isXiaomiCloudBound || camera.onvifUrl.isNotBlank())
    var isMuted by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, if (isStreamActive) AccentEmerald.copy(alpha = 0.7f) else BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RealisticDeviceIcon(
                        device = UnifiedDevice(
                            uid = camera.id,
                            name = camera.name,
                            home = camera.home,
                            room = camera.room,
                            category = DeviceCategory.CAMERA,
                            primarySource = camera.ecosystem,
                            isOnline = true
                        ),
                        size = 44.dp
                    )
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(camera.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = ecoColor.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    if (isXiaomiCloudBound) "MI [${camera.xiaomiServer.uppercase().ifBlank { "RU" }}]" else camera.ecosystem.shortTag,
                                    color = ecoColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            buildString {
                                append("${camera.home.displayName} • ${camera.room}")
                                if (camera.xiaomiModel.isNotBlank()) append(" • ${camera.xiaomiModel}")
                                if (camera.localIp.isNotBlank()) append(" (${camera.localIp})")
                            },
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleFavorite) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = if (isFavorite) "Убрать из избранного" else "В избранное",
                            tint = if (isFavorite) AccentAmber else TextSecondary
                        )
                    }
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Настройки RTSP/ONVIF", tint = TextSecondary)
                    }
                }
            }

            // Video viewport (HLS + RTSP + fMP4) WITH SWIPE GESTURE PTZ & FULLSCREEN BUTTON!
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isFocusedSingleView) 276.dp else 224.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF06090F)),
                contentAlignment = Alignment.Center
            ) {
                when {
                    activeStreamUrl != null -> {
                        UnifiedCameraPlayer(
                            streamUrl = activeStreamUrl,
                            isMuted = isMuted,
                            canPtzGestures = canPtz,
                            onPtzSwipe = onPtzMove,
                            onDoubleTap = onEnterFullscreen,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (activeProtocol != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color.Black.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    "● LIVE $activeProtocol",
                                    color = AccentEmerald,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        // Top-right Quick Overlay: Mute + Fullscreen
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilledIconButton(
                                onClick = { isMuted = !isMuted },
                                modifier = Modifier.size(34.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.6f),
                                    contentColor = Color.White
                                )
                            ) {
                                Icon(
                                    if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = "Звук",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            FilledIconButton(
                                onClick = onEnterFullscreen,
                                modifier = Modifier.size(34.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.6f),
                                    contentColor = AccentCyan
                                )
                            ) {
                                Icon(
                                    Icons.Rounded.Fullscreen,
                                    contentDescription = "На весь экран",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Subtle gesture hint that fades after 4s
                        var showHint by remember(activeStreamUrl) { mutableStateOf(true) }
                        LaunchedEffect(activeStreamUrl) {
                            delay(4200L)
                            showHint = false
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = showHint,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.Black.copy(alpha = 0.65f)
                            ) {
                                Text(
                                    if (canPtz) "Свайп по видео — поворот • 2× тап — полный экран" else "2× тап — полный экран",
                                    color = TextPrimary,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    isLoadingStream -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(color = AccentCyan, strokeWidth = 3.dp)
                            Text("Подключение к Xiaomi P2P...", color = TextSecondary, fontSize = 12.sp)
                        }
                    }
                    else -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Videocam,
                                contentDescription = null,
                                tint = if (isXiaomiCloudBound || camera.rtspUrl.isNotBlank()) AccentEmerald else TextSecondary.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = when {
                                    isXiaomiCloudBound -> "Подключено к Xiaomi P2P (${camera.xiaomiServer.uppercase()}) — нажмите «Live P2P»"
                                    camera.rtspUrl.isNotBlank() -> "RTSP поток готов — нажмите «Live RTSP»"
                                    camera.ecosystem == Ecosystem.TDSEE -> "Камера на даче за 4G NAT • Быстрый вход в TDSEE (обычно или в окне) + перезагрузка через «${powerSocketName ?: "розетка камера"}»"
                                    else -> "RTSP URL не указан (укажите локальный/VPN RTSP или откройте ${camera.ecosystem.displayName})"
                                },
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Compact PTZ D-Pad row for BOTH Xiaomi C300 AND ONVIF PTZ cameras!
            if (canPtz) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Поворот:", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
                    PtzButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft) { onPtzMove(-0.5f, 0f) }
                    PtzButton(Icons.Rounded.KeyboardArrowUp) { onPtzMove(0f, 0.5f) }
                    PtzButton(Icons.Rounded.KeyboardArrowDown) { onPtzMove(0f, -0.5f) }
                    PtzButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight) { onPtzMove(0.5f, 0f) }
                }
            }

            // Xiaomi C300 Native MIoT Controls Bar
            if (isXiaomiCloudBound) {
                val camOn = xiaomiState?.isOn ?: true
                val tracking = xiaomiState?.motionTracking ?: false
                val nightLabel = when (xiaomiState?.nightShot ?: 0) {
                    0 -> "Ночь: Авто"
                    1 -> "Ночь: Выкл"
                    else -> "Ночь: Вкл"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = camOn,
                        onClick = onXiaomiTogglePower,
                        label = { Text(if (camOn) "Активна" else "Сон", fontSize = 11.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = tracking,
                        onClick = onXiaomiToggleTracking,
                        label = { Text("Слежение", fontSize = 11.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = (xiaomiState?.nightShot ?: 0) == 2,
                        onClick = onXiaomiCycleNight,
                        label = { Text(nightLabel, fontSize = 10.sp) },
                        modifier = Modifier.weight(1.1f)
                    )
                    IconButton(onClick = onXiaomiCalibrate, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = "Калибровка PTZ", tint = AccentCyan)
                    }
                }
            }

            // Action buttons: Live P2P / Fullscreen / TDSEE Quick Launch + Multi-Window + Power Reboot
            if (camera.ecosystem == Ecosystem.TDSEE && !isStreamActive && camera.rtspUrl.isBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpenNative,
                        modifier = Modifier.weight(1.25f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentCyan,
                            contentColor = Color(0xFF04131E)
                        )
                    ) {
                        Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Открыть TDSEE", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = onOpenNativeAdjacent,
                        modifier = Modifier.weight(0.95f),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SurfaceElevated,
                            contentColor = AccentCyan
                        )
                    ) {
                        Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("В окне", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (powerSocketName != null) {
                    OutlinedButton(
                        onClick = onRequestPowerReboot,
                        enabled = !isRebootingPower,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.55f))
                    ) {
                        if (isRebootingPower) {
                            CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = AccentAmber)
                            Spacer(Modifier.width(8.dp))
                            Text("Перезагружаю питание (5 с)...", color = AccentAmber, fontSize = 12.sp)
                        } else {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Перезагрузить камеру («$powerSocketName»)", color = AccentAmber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPlayToggle,
                        enabled = !isLoadingStream,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isStreamActive) AccentCoral else if (isXiaomiCloudBound) AccentEmerald else AccentCyan,
                            contentColor = if (isStreamActive) Color.White else Color(0xFF04131E)
                        )
                    ) {
                        Icon(
                            if (isStreamActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                isStreamActive -> "Стоп"
                                isLoadingStream -> "Загрузка..."
                                camera.rtspUrl.isNotBlank() -> "Live RTSP"
                                isXiaomiCloudBound -> "Live P2P"
                                else -> "Задать RTSP"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (isStreamActive) {
                        FilledTonalButton(
                            onClick = onEnterFullscreen,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = SurfaceElevated,
                                contentColor = AccentCyan
                            )
                        ) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Полный", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (camera.ecosystem.packageName.isNotBlank()) {
                        OutlinedButton(
                            onClick = onOpenNative,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, ecoColor.copy(alpha = 0.6f))
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = ecoColor, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(camera.ecosystem.shortTag, color = TextPrimary, fontSize = 13.sp)
                        }
                    }

                    FilledTonalButton(
                        onClick = onOpenArchive,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SurfaceElevated,
                            contentColor = AccentAmber
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = "Архив записей", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Архив", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraArchiveDialog(
    camera: CameraConfig,
    haBaseUrl: String,
    onOpenNativeArchive: (Ecosystem) -> Unit,
    onPlayRtspArchive: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val cameraIp = remember(camera) {
        camera.localIp.trim().ifBlank {
            listOf(camera.rtspUrl, camera.onvifUrl).firstNotNullOfOrNull { u ->
                if (u.isBlank()) null else runCatching { Uri.parse(u).host }.getOrNull()?.takeIf { it.isNotBlank() }
            }.orEmpty()
        }
    }
    val isImouLike = remember(camera) {
        val n = "${camera.name} ${camera.rtspUrl}".lowercase()
        camera.ecosystem == Ecosystem.IMOU || n.contains("imou") || n.contains("ranger") || n.contains("realmonitor")
    }
    val isThinginoLike = remember(camera) {
        val n = "${camera.name} ${camera.rtspUrl}".lowercase()
        n.contains("thingino") || n.contains("/ch0") || n.contains("/ch1")
    }
    val isStockXiaomiCamera = remember(camera, isThinginoLike) {
        (camera.ecosystem == Ecosystem.MI_HOME || camera.xiaomiDid.isNotBlank()) && !isThinginoLike
    }
    val webArchiveUrl = remember(camera, haBaseUrl, cameraIp, isThinginoLike, isStockXiaomiCamera) {
        when {
            isThinginoLike && cameraIp.isNotBlank() -> "http://$cameraIp/sd/"
            camera.ecosystem == Ecosystem.HOME_ASSISTANT && haBaseUrl.isNotBlank() ->
                "${haBaseUrl.trimEnd('/')}/media-browser"
            isStockXiaomiCamera && haBaseUrl.isNotBlank() ->
                "${haBaseUrl.trimEnd('/')}/media-browser"
            !isStockXiaomiCamera && cameraIp.isNotBlank() -> "http://$cameraIp/"
            else -> ""
        }
    }

    fun buildImouPlaybackUrl(minutesAgo: Int): String? {
        if (cameraIp.isBlank()) return null
        val parsed = runCatching { Uri.parse(camera.rtspUrl) }.getOrNull()
        val userInfo = parsed?.userInfo?.takeIf { it.isNotBlank() }
            ?: if (camera.username.isNotBlank()) "${camera.username}:${camera.password}" else "admin:${camera.password}"
        val port = parsed?.port?.takeIf { it > 0 } ?: 554
        val fmt = java.text.SimpleDateFormat("yyyy_MM_dd_HH_mm_ss", java.util.Locale.US)
        val nowMs = System.currentTimeMillis()
        val startStr = fmt.format(java.util.Date(nowMs - minutesAgo * 60_000L))
        val endStr = fmt.format(java.util.Date(nowMs))
        return "rtsp://$userInfo@$cameraIp:$port/cam/playback?channel=1&subtype=0&starttime=$startStr&endtime=$endStr"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.History, contentDescription = null, tint = AccentAmber)
                Text("Архив: ${camera.name}", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (isImouLike) {
                        "Imou Ranger 2 пишет на SD-карту в формат .dav. Можно смотреть архив прямо в плеере по RTSP Playback или открыть приложение Imou Life:"
                    } else if (isThinginoLike) {
                        "Камера Xiaomi Thingino сохраняет обычные MP4/TS-записи на SD-карту и отдаёт их через встроенный веб-сервер:"
                    } else if (isStockXiaomiCamera) {
                        "На штатной прошивке Xiaomi (C300) нет встроенного веб-сервера на порту 80 — записи на SD-карте зашифрованы протоколом Mi Home (MISS), поэтому открываются через Mi Home:"
                    } else {
                        "Выберите способ просмотра записей с SD-карты, NVR или облачного архива камеры:"
                    },
                    color = TextSecondary,
                    fontSize = 13.sp
                )

                if (isImouLike && cameraIp.isNotBlank()) {
                    Text("Воспроизвести архив в плеере (RTSP Playback):", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("−15м" to 15, "−1ч" to 60, "−3ч" to 180, "−12ч" to 720).forEach { (label, mins) ->
                            FilledTonalButton(
                                onClick = {
                                    buildImouPlaybackUrl(mins)?.let { onPlayRtspArchive(it) }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (isImouLike) {
                    Button(
                        onClick = {
                            onOpenNativeArchive(Ecosystem.IMOU)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(Ecosystem.IMOU.accentHex),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Открыть архив в Imou Life", fontWeight = FontWeight.Bold)
                    }
                } else if (camera.ecosystem.packageName.isNotBlank()) {
                    Button(
                        onClick = {
                            onOpenNativeArchive(camera.ecosystem)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(camera.ecosystem.accentHex),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isStockXiaomiCamera) "Открыть архив с SD-карты в Mi Home" else "Открыть архив в ${camera.ecosystem.displayName}",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (webArchiveUrl.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(webArchiveUrl))
                                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.6f))
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isThinginoLike) "SD-архив Thingino ($webArchiveUrl)" else "Веб-архив ($webArchiveUrl)",
                            color = TextPrimary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть", color = AccentCyan)
            }
        }
    )
}

// =========================================================================
// FULLSCREEN CAMERA OVERLAY WITH LANDSCAPE ROTATION, GESTURE PTZ & D-PAD HUD
// =========================================================================

@Composable
private fun FullscreenCameraOverlay(
    camera: CameraConfig,
    streamUrl: String,
    protocol: String,
    isXiaomiCloudBound: Boolean,
    xiaomiState: XiaomiCameraState?,
    onExitFullscreen: () -> Unit,
    onPtzMove: (Float, Float) -> Unit,
    onXiaomiTogglePower: () -> Unit,
    onXiaomiToggleTracking: () -> Unit,
    onXiaomiCycleNight: () -> Unit,
    onXiaomiCalibrate: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val haptic = LocalHapticFeedback.current
    var showHud by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var isLandscape by remember { mutableStateOf(true) }
    val canPtz = camera.supportsPtz && (isXiaomiCloudBound || camera.onvifUrl.isNotBlank())

    BackHandler { onExitFullscreen() }

    // Switch orientation + hide system bars in immersive fullscreen, restore cleanly on exit
    DisposableEffect(isLandscape) {
        val window = activity?.window
        if (activity != null && window != null) {
            activity.requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { }
    }

    DisposableEffect(Unit) {
        onDispose {
            val window = activity?.window
            if (activity != null && window != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(200f)
            .background(Color.Black)
    ) {
        UnifiedCameraPlayer(
            streamUrl = streamUrl,
            isMuted = isMuted,
            canPtzGestures = canPtz,
            onPtzSwipe = onPtzMove,
            onSingleTap = { showHud = !showHud },
            onDoubleTap = onExitFullscreen,
            modifier = Modifier.fillMaxSize()
        )

        // Floating Translucent HUD
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(14.dp)
            ) {
                // Top Bar: Camera Name + LIVE badge + Sound + Rotate + Close
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color.Black.copy(alpha = 0.62f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("● LIVE $protocol", color = AccentEmerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(camera.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FullscreenHudIconButton(
                            icon = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            desc = "Звук",
                            tint = Color.White
                        ) { isMuted = !isMuted }

                        FullscreenHudIconButton(
                            icon = Icons.Rounded.ScreenRotation,
                            desc = "Повернуть экран",
                            tint = AccentCyan
                        ) { isLandscape = !isLandscape }

                        FullscreenHudIconButton(
                            icon = Icons.Rounded.FullscreenExit,
                            desc = "Выйти из полного экрана",
                            tint = Color.White
                        ) { onExitFullscreen() }
                    }
                }

                // Bottom-Left: Xiaomi C300 Quick Controls + Gesture Hint
                Column(
                    modifier = Modifier.align(Alignment.BottomStart),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isXiaomiCloudBound) {
                        val camOn = xiaomiState?.isOn ?: true
                        val tracking = xiaomiState?.motionTracking ?: false
                        val nightLabel = when (xiaomiState?.nightShot ?: 0) {
                            0 -> "Ночь: Авто"
                            1 -> "Ночь: Выкл"
                            else -> "Ночь: Вкл"
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FullscreenQuickPill(if (camOn) "Активна" else "Сон", camOn, onXiaomiTogglePower)
                            FullscreenQuickPill("Слежение", tracking, onXiaomiToggleTracking)
                            FullscreenQuickPill(nightLabel, (xiaomiState?.nightShot ?: 0) == 2, onXiaomiCycleNight)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color.Black.copy(alpha = 0.55f)
                    ) {
                        Text(
                            "Свайп по видео — поворот • Тап — скрыть кнопки",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                // Bottom-Right: Glassmorphic Circular PTZ D-Pad Joystick!
                if (canPtz) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.58f),
                        border = BorderStroke(1.5.dp, AccentCyan.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(156.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            // UP
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPtzMove(0f, 0.6f)
                                },
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
                            ) {
                                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Вверх", tint = Color.White, modifier = Modifier.size(34.dp))
                            }
                            // DOWN
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPtzMove(0f, -0.6f)
                                },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                            ) {
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Вниз", tint = Color.White, modifier = Modifier.size(34.dp))
                            }
                            // LEFT
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPtzMove(-0.6f, 0f)
                                },
                                modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Влево", tint = Color.White, modifier = Modifier.size(34.dp))
                            }
                            // RIGHT
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPtzMove(0.6f, 0f)
                                },
                                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Вправо", tint = Color.White, modifier = Modifier.size(34.dp))
                            }
                            // CENTER: PTZ Calibrate (for C300) or Center Dot
                            FilledIconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (isXiaomiCloudBound) onXiaomiCalibrate()
                                },
                                modifier = Modifier.align(Alignment.Center).size(42.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = AccentCyan.copy(alpha = 0.25f),
                                    contentColor = AccentCyan
                                )
                            ) {
                                Icon(Icons.Rounded.MyLocation, contentDescription = "Калибровка", modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenHudIconButton(icon: ImageVector, desc: String, tint: Color, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        modifier = Modifier.size(40.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = Color.Black.copy(alpha = 0.62f),
            contentColor = tint
        )
    ) {
        Icon(icon, contentDescription = desc, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun FullscreenQuickPill(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (active) AccentEmerald.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.62f),
        border = BorderStroke(1.dp, if (active) AccentEmerald else Color.White.copy(alpha = 0.2f)),
        onClick = onClick
    ) {
        Text(
            label,
            color = if (active) Color(0xFF041C13) else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PtzButton(icon: ImageVector, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    FilledIconButton(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .size(38.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = SurfaceElevated,
            contentColor = AccentCyan
        )
    ) {
        Icon(icon, contentDescription = null)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun UnifiedCameraPlayer(
    streamUrl: String,
    isMuted: Boolean = false,
    canPtzGestures: Boolean = false,
    onPtzSwipe: (Float, Float) -> Unit = { _, _ -> },
    onSingleTap: () -> Unit = {},
    onDoubleTap: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var currentUrl by remember(streamUrl) { mutableStateOf(streamUrl) }
    var errorMsg by remember(streamUrl) { mutableStateOf<String?>(null) }
    var gestureFlashIcon by remember { mutableStateOf<ImageVector?>(null) }
    var gestureFlashTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(gestureFlashTick) {
        if (gestureFlashIcon != null) {
            delay(550L)
            gestureFlashIcon = null
        }
    }

    val exoPlayer = remember(currentUrl) {
        // Ultra-low-latency live buffer (cuts default 2.5s ExoPlayer delay down to ~0.2-0.4s!)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 150,
                /* maxBufferMs = */ 900,
                /* bufferForPlaybackMs = */ 50,
                /* bufferForPlaybackAfterRebufferMs = */ 100
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(0, false)
            .build()

        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)

        ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .build().apply {
                val mediaItem = MediaItem.fromUri(Uri.parse(currentUrl))
                val source = when {
                    currentUrl.startsWith("rtsp://", ignoreCase = true) -> {
                        RtspMediaSource.Factory()
                            .setForceUseRtpTcp(true)
                            .createMediaSource(mediaItem)
                    }
                    currentUrl.contains(".m3u8", ignoreCase = true) -> {
                        val httpFactory = DefaultHttpDataSource.Factory()
                            .setAllowCrossProtocolRedirects(true)
                            .setConnectTimeoutMs(8_000)
                            .setReadTimeoutMs(12_000)
                        HlsMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
                    }
                    else -> {
                        val httpFactory = DefaultHttpDataSource.Factory()
                            .setAllowCrossProtocolRedirects(true)
                            .setConnectTimeoutMs(8_000)
                            .setReadTimeoutMs(15_000)
                        ProgressiveMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
                    }
                }
                setMediaSource(source)
                volume = if (isMuted) 0f else 1f
                playWhenReady = true
                prepare()
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (currentUrl.contains("127.0.0.1") && currentUrl.contains("stream.mp4")) {
                            val srcName = Regex("src=([^&]+)").find(currentUrl)?.groupValues?.get(1)
                            if (!srcName.isNullOrBlank()) {
                                currentUrl = "rtsp://127.0.0.1:18554/$srcName?video"
                                return
                            }
                        }
                        errorMsg = "Ошибка видеопотока: ${error.localizedMessage ?: error.errorCodeName}"
                    }
                })
            }
    }

    // Active live-edge latency regulator: gently accelerates playback if buffer drifts behind real-time
    LaunchedEffect(exoPlayer) {
        while (true) {
            delay(200L)
            if (exoPlayer.playbackState == Player.STATE_READY && exoPlayer.isPlaying) {
                val lagMs = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)
                val targetSpeed = when {
                    lagMs > 500L -> 1.40f
                    lagMs > 240L -> 1.15f
                    lagMs < 130L -> 1.0f
                    else -> exoPlayer.playbackParameters.speed
                }
                if (exoPlayer.playbackParameters.speed != targetSpeed) {
                    exoPlayer.playbackParameters = PlaybackParameters(targetSpeed)
                }
            }
        }
    }

    LaunchedEffect(exoPlayer, isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer.release() }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                }
            },
            update = { view ->
                if (view.player !== exoPlayer) view.player = exoPlayer
            },
            modifier = Modifier.fillMaxSize()
        )

        // Transparent gesture layer for swipe-to-pan/tilt & tap/double-tap fullscreen
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(canPtzGestures) {
                    detectTapGestures(
                        onTap = { onSingleTap() },
                        onDoubleTap = { onDoubleTap() }
                    )
                }
                .pointerInput(canPtzGestures) {
                    if (!canPtzGestures) return@pointerInput
                    var accX = 0f
                    var accY = 0f
                    val threshold = 48f
                    detectDragGestures(
                        onDragStart = { accX = 0f; accY = 0f },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accX += dragAmount.x
                            accY += dragAmount.y
                            if (abs(accX) >= threshold || abs(accY) >= threshold) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (abs(accX) >= abs(accY)) {
                                    if (accX > 0f) {
                                        gestureFlashIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight
                                        onPtzSwipe(0.6f, 0f)
                                    } else {
                                        gestureFlashIcon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft
                                        onPtzSwipe(-0.6f, 0f)
                                    }
                                } else {
                                    if (accY < 0f) {
                                        gestureFlashIcon = Icons.Rounded.KeyboardArrowUp
                                        onPtzSwipe(0f, 0.6f)
                                    } else {
                                        gestureFlashIcon = Icons.Rounded.KeyboardArrowDown
                                        onPtzSwipe(0f, -0.6f)
                                    }
                                }
                                gestureFlashTick++
                                accX = 0f
                                accY = 0f
                            }
                        }
                    )
                }
        )

        // Animated directional arrow feedback HUD on swipe
        AnimatedVisibility(
            visible = gestureFlashIcon != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            gestureFlashIcon?.let { dirIcon ->
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.65f),
                    border = BorderStroke(2.dp, AccentCyan),
                    modifier = Modifier.size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(dirIcon, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(42.dp))
                    }
                }
            }
        }

        if (errorMsg != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(errorMsg!!, color = AccentCoral, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun CameraConfigDialog(
    initial: CameraConfig,
    onDismiss: () -> Unit,
    onAutoFetchRtsp: (CameraConfig, (String) -> Unit) -> Unit,
    onSave: (CameraConfig) -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var rtspUrl by remember { mutableStateOf(initial.rtspUrl) }
    var onvifUrl by remember { mutableStateOf(initial.onvifUrl) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var ptz by remember { mutableStateOf(initial.supportsPtz) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = { Text("Настройка камеры", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = rtspUrl,
                    onValueChange = { rtspUrl = it },
                    label = { Text("RTSP / HLS URL (опционально для Xiaomi P2P)") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val ipHint = initial.localIp.ifBlank { "192.168.1.100" }
                    AssistChip(
                        onClick = {
                            user = "root"
                            rtspUrl = "rtsp://$user:${pass.ifBlank { "PASSWORD" }}@$ipHint:554/ch0"
                            if (onvifUrl.isBlank()) onvifUrl = "http://$ipHint:80/onvif/device_service"
                            ptz = true
                        },
                        label = { Text("Xiaomi Thingino", fontSize = 10.sp) }
                    )
                    AssistChip(
                        onClick = {
                            user = "admin"
                            rtspUrl = "rtsp://$user:${pass.ifBlank { "SAFETY_CODE" }}@$ipHint:554/cam/realmonitor?channel=1&subtype=0"
                            if (onvifUrl.isBlank()) onvifUrl = "http://$ipHint:80/onvif/device_service"
                            ptz = true
                        },
                        label = { Text("Imou Ranger 2", fontSize = 10.sp) }
                    )
                }
                if (initial.ecosystem == Ecosystem.TDSEE) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "CP3/CP7" to "rtsp://admin:admin123456@192.168.1.100:8554/profile0",
                            "CP6/CT6" to "rtsp://admin:admin123456@192.168.1.100:554/tenda",
                            "CH3/v3" to "rtsp://admin:admin123456@192.168.1.100:554/ch=1?subtype=0"
                        ).forEach { (lbl, preset) ->
                            AssistChip(
                                onClick = {
                                    rtspUrl = preset
                                    if (onvifUrl.isBlank()) onvifUrl = "http://192.168.1.100:6688/onvif/device_service"
                                },
                                label = { Text(lbl, fontSize = 10.sp) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = onvifUrl,
                    onValueChange = { onvifUrl = it },
                    label = { Text("ONVIF URL (http://IP:80/onvif/device_service)") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("Логин") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("Пароль") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ptz, onCheckedChange = { ptz = it })
                    Text("Поддержка поворота (PTZ)", color = TextPrimary, fontSize = 13.sp)
                }
                if (onvifUrl.isNotBlank()) {
                    TextButton(onClick = {
                        val draft = initial.copy(name = name, onvifUrl = onvifUrl, username = user, password = pass, supportsPtz = ptz)
                        onAutoFetchRtsp(draft) { resolved -> rtspUrl = resolved }
                    }) {
                        Text("Автополучить RTSP через ONVIF")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    initial.copy(
                        name = name.ifBlank { initial.name },
                        rtspUrl = rtspUrl.trim(),
                        onvifUrl = onvifUrl.trim(),
                        username = user.trim(),
                        password = pass,
                        supportsPtz = ptz
                    )
                )
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
