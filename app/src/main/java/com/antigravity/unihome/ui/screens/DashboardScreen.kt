package com.antigravity.unihome.ui.screens

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BatteryUnknown
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.antigravity.unihome.connectors.DiscoveredUgoosBox
import com.antigravity.unihome.connectors.UgoosLanConnector
import com.antigravity.unihome.connectors.YandexCapabilityParser
import com.antigravity.unihome.data.PowerChartState
import com.antigravity.unihome.data.PowerPoint
import com.antigravity.unihome.data.SpeakerSleepTimerLogic
import com.antigravity.unihome.data.TemperatureChartState
import com.antigravity.unihome.data.TemperatureHistoryLogic
import com.antigravity.unihome.data.TemperaturePoint
import com.antigravity.unihome.model.*
import com.antigravity.unihome.ui.UniHomeUiState
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.components.NativeAppLauncher
import com.antigravity.unihome.ui.components.RealisticDeviceIcon
import com.antigravity.unihome.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.roundToInt

private class DragDropController {
    var draggingDevice by mutableStateOf<UnifiedDevice?>(null)
    var dragPosInRoot by mutableStateOf(Offset.Zero)
    var containerOriginInRoot by mutableStateOf(Offset.Zero)
    var containerHeightPx by mutableStateOf(0f)

    val homeBounds = mutableStateMapOf<HomeLocation, Rect>()
    val roomBounds = mutableStateMapOf<Pair<HomeLocation, String>, Rect>()
    val cardBounds = mutableStateMapOf<String, Rect>()
    var newRoomDropBounds by mutableStateOf<Rect?>(null)

    val isDragging: Boolean get() = draggingDevice != null

    val hoveredHome: HomeLocation?
        get() {
            if (!isDragging) return null
            return homeBounds.entries.firstOrNull { (loc, rect) ->
                loc != HomeLocation.ALL && rect.inflate(10f).contains(dragPosInRoot)
            }?.key
        }

    val isHoveringNewRoom: Boolean
        get() = isDragging && (newRoomDropBounds?.inflate(14f)?.contains(dragPosInRoot) == true)

    val hoveredCardUid: String?
        get() {
            val cur = draggingDevice ?: return null
            if (hoveredHome != null || isHoveringNewRoom) return null
            return cardBounds.entries.firstOrNull { (uid, rect) ->
                uid != cur.uid && rect.contains(dragPosInRoot)
            }?.key
        }

    val hoveredRoom: Pair<HomeLocation, String>?
        get() {
            if (!isDragging || hoveredHome != null || isHoveringNewRoom) return null
            return roomBounds.entries.firstOrNull { (_, rect) ->
                rect.contains(dragPosInRoot)
            }?.key
        }

    fun startDrag(device: UnifiedDevice, startRootPos: Offset) {
        draggingDevice = device
        dragPosInRoot = startRootPos
    }

    fun updateDrag(delta: Offset) {
        dragPosInRoot += delta
    }

    fun clear() {
        draggingDevice = null
        dragPosInRoot = Offset.Zero
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    state: UniHomeUiState,
    viewModel: UniHomeViewModel,
    onNavigateToCameras: (UnifiedDevice?) -> Unit,
    onNavigateToConnections: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val dragCtrl = remember { DragDropController() }

    var searchExpanded by remember { mutableStateOf(false) }
    var showNewRoomDialogForDevice by remember { mutableStateOf<UnifiedDevice?>(null) }
    var showStandaloneNewRoomDialog by remember { mutableStateOf(false) }
    var sleepTimerDialogSpeaker by remember { mutableStateOf<UnifiedDevice?>(null) }

    // Auto-scroll LazyColumn when dragging a card near top or bottom edges
    LaunchedEffect(dragCtrl.isDragging) {
        while (dragCtrl.isDragging) {
            val relY = dragCtrl.dragPosInRoot.y - dragCtrl.containerOriginInRoot.y
            val h = dragCtrl.containerHeightPx
            if (h > 0f) {
                when {
                    relY < 320f && relY > 180f -> listState.scrollBy(-22f)
                    relY > h - 220f -> listState.scrollBy(26f)
                }
            }
            delay(16L)
        }
    }

    val filteredByHome = remember(state.devices, state.selectedHome) {
        if (state.selectedHome == HomeLocation.ALL) state.devices
        else state.devices.filter { it.home == state.selectedHome }
    }

    val visibleDevices = remember(filteredByHome, state.selectedCategory, state.onlyOfflineFilter, state.searchQuery) {
        filteredByHome.filter { dev ->
            val matchCat = state.selectedCategory == null || dev.category == state.selectedCategory
            val matchOffline = !state.onlyOfflineFilter || !dev.isOnline
            val q = state.searchQuery.trim()
            val matchQuery = q.isBlank() ||
                dev.name.contains(q, ignoreCase = true) ||
                dev.room.contains(q, ignoreCase = true) ||
                dev.home.displayName.contains(q, ignoreCase = true) ||
                dev.primarySource.displayName.contains(q, ignoreCase = true)
            matchCat && matchOffline && matchQuery
        }
    }

    val availableHomes = remember(state.devices, state.customRooms) {
        HomeLocation.resolveHomes(state.devices, state.customRooms.keys.toList())
    }
    val homeFilterList = remember(availableHomes) {
        listOf(HomeLocation.ALL) + availableHomes
    }

    // Build ordered room sections (including empty custom rooms for the current home!)
    val roomSections = remember(visibleDevices, state.selectedHome, state.customRooms, availableHomes, state.searchQuery, state.selectedCategory, state.onlyOfflineFilter) {
        val grouped = linkedMapOf<Pair<HomeLocation, String>, MutableList<UnifiedDevice>>()
        visibleDevices.forEach { dev ->
            grouped.getOrPut(dev.home to dev.room) { mutableListOf() }.add(dev)
        }
        // Include empty custom rooms when not filtering/searching so user can drag cards into them!
        if (state.searchQuery.isBlank() && state.selectedCategory == null && !state.onlyOfflineFilter) {
            val homesToShow = if (state.selectedHome == HomeLocation.ALL) availableHomes
            else listOf(state.selectedHome)
            homesToShow.forEach { h ->
                state.customRooms[h.name].orEmpty().forEach { r ->
                    grouped.putIfAbsent(h to r, mutableListOf())
                }
            }
        }
        grouped.entries.toList()
    }

    val favoriteDevices = remember(filteredByHome) {
        filteredByHome.filter { it.isFavorite }
    }

    val connectedCount = state.statuses.values.count { it.isConnected }
    val activeOnCount = filteredByHome.count { it.isOn == true }
    val offlineCount = filteredByHome.count { !it.isOnline }
    val lights = filteredByHome.filter { it.category == DeviceCategory.LIGHT }
    val sockets = filteredByHome.filter { it.category == DeviceCategory.SOCKET || it.category == DeviceCategory.BREAKER }
    val cameras = filteredByHome.filter { it.category == DeviceCategory.CAMERA }
    val climateSensors = filteredByHome.filter { it.temperature != null }

    fun finishDragDrop() {
        val dragged = dragCtrl.draggingDevice ?: return
        val dropNewRoom = dragCtrl.isHoveringNewRoom
        val dropHome = dragCtrl.hoveredHome
        val dropCardUid = dragCtrl.hoveredCardUid
        val dropRoom = dragCtrl.hoveredRoom
        dragCtrl.clear()

        when {
            dropNewRoom -> {
                showNewRoomDialogForDevice = dragged
            }
            dropHome != null -> {
                val targetRoom = if (dragged.home == dropHome) dragged.room else dragged.room.ifBlank { "Общая" }
                viewModel.moveDevice(dragged, dropHome, targetRoom)
            }
            dropCardUid != null -> {
                viewModel.reorderDeviceOnto(dragged.uid, dropCardUid)
            }
            dropRoom != null -> {
                viewModel.moveDevice(dragged, dropRoom.first, dropRoom.second)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
            .onGloballyPositioned { coords ->
                val b = coords.boundsInRoot()
                dragCtrl.containerOriginInRoot = Offset(b.left, b.top)
                dragCtrl.containerHeightPx = b.height
            }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ================= TOP HEADER =================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("UniHome", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = AccentCyan.copy(alpha = 0.16f)
                        ) {
                            Text(
                                "v${com.antigravity.unihome.BuildConfig.VERSION_NAME}",
                                color = AccentCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        "${filteredByHome.size} устр. • вкл: $activeOnCount • экосистем: $connectedCount/5",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(
                        onClick = {
                            searchExpanded = !searchExpanded
                            if (!searchExpanded) viewModel.setSearchQuery("")
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (searchExpanded) AccentCyan.copy(alpha = 0.2f) else SurfaceCard)
                    ) {
                        Icon(
                            if (searchExpanded) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = "Поиск",
                            tint = AccentCyan
                        )
                    }
                    IconButton(
                        onClick = { showStandaloneNewRoomDialog = true },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(SurfaceCard)
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Новая комната", tint = AccentEmerald)
                    }
                    IconButton(
                        onClick = { viewModel.syncAll() },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(SurfaceCard)
                    ) {
                        if (state.isSyncing) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentCyan)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Обновить", tint = AccentCyan)
                        }
                    }
                }
            }

            // Expandable Search Bar
            AnimatedVisibility(visible = searchExpanded) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text("Поиск: розетка, лампа, камера, замок...", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = AccentCyan) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 8.dp)
                )
            }

            // ================= HOME SWITCHER PILLS (ALSO LIVE DROP TARGETS!) =================
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                items(homeFilterList) { loc ->
                    val selected = state.selectedHome == loc
                    val isDropTarget = dragCtrl.isDragging && loc != HomeLocation.ALL
                    val isHovered = dragCtrl.hoveredHome == loc
                    val scale by animateFloatAsState(if (isHovered) 1.09f else 1f, label = "home_pill_scale")
                    val count = if (loc == HomeLocation.ALL) state.devices.size
                    else state.devices.count { it.home == loc }

                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = when {
                            isHovered -> AccentEmerald
                            isDropTarget -> Color(0xFF14312C)
                            selected -> AccentCyan
                            else -> SurfaceCard
                        },
                        border = BorderStroke(
                            width = if (isHovered || isDropTarget) 1.8.dp else 1.dp,
                            color = when {
                                isHovered -> Color.White
                                isDropTarget -> AccentEmerald
                                selected -> AccentCyan
                                else -> BorderSubtle
                            }
                        ),
                        modifier = Modifier
                            .scale(scale)
                            .onGloballyPositioned { coords ->
                                dragCtrl.homeBounds[loc] = coords.boundsInRoot()
                            }
                            .clickable { viewModel.selectHome(loc) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            if (isDropTarget) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.DriveFileMove,
                                    contentDescription = null,
                                    tint = if (isHovered) Color(0xFF041C13) else AccentEmerald,
                                    modifier = Modifier
                                        .size(15.dp)
                                        .padding(end = 4.dp)
                                )
                            }
                            Text(
                                text = if (isHovered) "В «${loc.displayName}»" else "${loc.displayName} ($count)",
                                color = when {
                                    isHovered -> Color(0xFF041C13)
                                    selected && !isDropTarget -> Color(0xFF04131E)
                                    else -> TextPrimary
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // ================= DRAG-AND-DROP LIVE GUIDANCE + "+ НОВАЯ КОМНАТА" DROP ZONE =================
            AnimatedVisibility(visible = dragCtrl.isDragging) {
                val hoveredNew = dragCtrl.isHoveringNewRoom
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF102438),
                        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.OpenWith, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when {
                                    hoveredNew -> "Отпустите → создать новую комнату"
                                    dragCtrl.hoveredHome != null -> "Отпустите → перенести в «${dragCtrl.hoveredHome!!.displayName}»"
                                    dragCtrl.hoveredRoom != null -> "Отпустите → «${dragCtrl.hoveredRoom!!.second}»"
                                    else -> "Тяните на дом сверху или комнату ниже"
                                },
                                color = TextPrimary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (hoveredNew) AccentEmerald else Color(0xFF153027),
                        border = BorderStroke(1.5.dp, if (hoveredNew) Color.White else AccentEmerald),
                        modifier = Modifier.onGloballyPositioned { coords ->
                            dragCtrl.newRoomDropBounds = coords.boundsInRoot()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                tint = if (hoveredNew) Color(0xFF041C13) else AccentEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                "Комната",
                                color = if (hoveredNew) Color(0xFF041C13) else AccentEmerald,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // ================= UNDO MOVE BAR =================
            AnimatedVisibility(visible = state.undoSnapshot != null && !dragCtrl.isDragging) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF132C24),
                    border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            state.undoSnapshot?.description.orEmpty(),
                            color = TextPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.undoLastMove() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Отменить", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }

            // ================= SCROLLABLE MAIN CONTENT =================
            androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                isRefreshing = state.isSyncing,
                onRefresh = { viewModel.syncAll() },
                modifier = Modifier.fillMaxSize()
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Auto-Update Banner (appears automatically when a newer release exists in private GitHub)
                val availUpdate = state.availableUpdate
                if (availUpdate?.hasUpdate == true && !state.dismissUpdateBanner && !dragCtrl.isDragging) {
                    item(key = "update_banner") {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xFF0E2A22),
                            border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Доступно обновление ${availUpdate.tagName}",
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        if (state.isDownloadingUpdate) "Загрузка ${state.updateDownloadProgress}%..." else "Нажмите «Обновить» для установки",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                Button(
                                    onClick = { viewModel.downloadAndInstallUpdate(context) },
                                    enabled = !state.isDownloadingUpdate,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color(0xFF041C13))
                                ) {
                                    Text(
                                        if (state.isDownloadingUpdate) "${state.updateDownloadProgress}%" else "Обновить",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.dismissUpdateBanner() },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Скрыть", tint = TextSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                // Onboarding Connect Banner
                if (connectedCount == 0 && !dragCtrl.isDragging) {
                    item(key = "connect_banner") {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xFF13253B),
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToConnections() }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Hub, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Подключите Дом с Алисой в 1 клик", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text("Зажмите любую карточку, чтобы перетащить её в другую комнату или дом.", color = TextSecondary, fontSize = 11.sp)
                                }
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AccentCyan)
                            }
                        }
                    }
                }

                // "Дом с Алисой" Style Category Summary Pills (Свет, Розетки, Климат, Камеры, Не в сети)
                item(key = "summary_pills") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (offlineCount > 0) {
                            item {
                                AliceSummaryPill(
                                    icon = Icons.Rounded.WifiOff,
                                    title = "Не в сети",
                                    subtitle = "$offlineCount устр",
                                    accent = AccentCoral,
                                    selected = state.onlyOfflineFilter,
                                    onClick = { viewModel.toggleOfflineFilter() }
                                )
                            }
                        }
                        if (lights.isNotEmpty()) {
                            val lightsOn = lights.count { it.isOn == true }
                            item {
                                AliceSummaryPill(
                                    icon = Icons.Rounded.Lightbulb,
                                    title = "Свет",
                                    subtitle = if (lightsOn > 0) "${lights.size} • $lightsOn вкл" else "${lights.size} устр",
                                    accent = AccentAmber,
                                    selected = state.selectedCategory == DeviceCategory.LIGHT,
                                    showMasterPower = true,
                                    masterIsOn = lightsOn > 0,
                                    onMasterToggle = { viewModel.toggleCategoryMaster(DeviceCategory.LIGHT, lightsOn == 0) },
                                    onClick = { viewModel.selectCategory(DeviceCategory.LIGHT) }
                                )
                            }
                        }
                        if (sockets.isNotEmpty()) {
                            val socketsOn = sockets.count { it.isOn == true }
                            item {
                                AliceSummaryPill(
                                    icon = Icons.Rounded.Power,
                                    title = "Розетки",
                                    subtitle = if (socketsOn > 0) "${sockets.size} • $socketsOn вкл" else "${sockets.size} устр",
                                    accent = AccentEmerald,
                                    selected = state.selectedCategory == DeviceCategory.SOCKET,
                                    showMasterPower = true,
                                    masterIsOn = socketsOn > 0,
                                    onMasterToggle = { viewModel.toggleCategoryMaster(DeviceCategory.SOCKET, socketsOn == 0) },
                                    onClick = { viewModel.selectCategory(DeviceCategory.SOCKET) }
                                )
                            }
                        }
                        if (cameras.isNotEmpty()) {
                            item {
                                AliceSummaryPill(
                                    icon = Icons.Rounded.Videocam,
                                    title = "Камеры",
                                    subtitle = "${cameras.size} устр • HD",
                                    accent = AccentCyan,
                                    selected = state.selectedCategory == DeviceCategory.CAMERA,
                                    onClick = { onNavigateToCameras(null) }
                                )
                            }
                        }
                        if (climateSensors.isNotEmpty()) {
                            val first = climateSensors.first()
                            item {
                                AliceSummaryPill(
                                    icon = Icons.Rounded.Thermostat,
                                    title = "Климат",
                                    subtitle = "${"%.1f".format(first.temperature)}°C" + (first.humidity?.let { " • ${it.toInt()}%" } ?: ""),
                                    accent = AccentViolet,
                                    selected = state.selectedCategory == DeviceCategory.SENSOR,
                                    onClick = { viewModel.selectCategory(DeviceCategory.SENSOR) }
                                )
                            }
                        }
                    }
                }

                // "Google Home" Style Favorites Quick-Access Strip (when no filter/search)
                if (favoriteDevices.isNotEmpty() && state.selectedCategory == null && !state.onlyOfflineFilter && state.searchQuery.isBlank()) {
                    item(key = "fav_header") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Icon(Icons.Rounded.Star, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(16.dp))
                            Text("Избранное", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    item(key = "fav_strip") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(favoriteDevices, key = { "fav_${it.uid}" }) { favDev ->
                                val favTimerEnd = SpeakerSleepTimerLogic.findTimerEndMs(
                                    favDev,
                                    state.speakerSleepTimersEndAtMs,
                                    state.speakerSleepTimerRecords
                                )
                                val favTimerSec = favTimerEnd?.let { ((it - state.timerClockMs) / 1000L).coerceAtLeast(0L) }
                                FavoriteCompactTile(
                                    device = favDev,
                                    sleepTimerRemainingSec = favTimerSec,
                                    onToggle = { viewModel.toggleDevice(favDev) },
                                    onUnfavorite = { viewModel.toggleFavorite(favDev) },
                                    onClick = {
                                        when {
                                            favDev.category == DeviceCategory.CAMERA -> onNavigateToCameras(favDev)
                                            (favDev.category == DeviceCategory.SENSOR || favDev.category == DeviceCategory.IR_REMOTE) && favDev.temperature != null ->
                                                viewModel.openTemperatureChart(favDev)
                                            favDev.name.contains("обогреватель", ignoreCase = true) ->
                                                viewModel.openPowerChart(favDev)
                                            else -> viewModel.openDeviceDetail(favDev)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // ================= EMPTY STATE (NEW USER / NO DEVICES YET) =================
                if (state.devices.isEmpty() && !state.isSyncing) {
                    item(key = "empty_home_cta") {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = SurfaceCard,
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Home,
                                    contentDescription = null,
                                    tint = AccentCyan,
                                    modifier = Modifier.size(44.dp)
                                )
                                Text(
                                    "Ваш умный дом пока пуст",
                                    color = TextPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Подключите Яндекс, Mi Home, Tuya, Midea, SAURES или локальные камеры — UniHome объединит все устройства на одном экране.",
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                                Button(
                                    onClick = { viewModel.reopenOnboarding() },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AccentCyan,
                                        contentColor = Color(0xFF04131E)
                                    )
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Запустить мастер настройки", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // ================= ROOM SECTIONS (DRAG-AND-DROP ZONES!) =================
                roomSections.forEach { (roomKey, roomDevices) ->
                    val (homeLoc, roomName) = roomKey
                    val sectionTitle = if (state.selectedHome == HomeLocation.ALL) {
                        "${homeLoc.displayName} • $roomName"
                    } else {
                        roomName
                    }
                    val isRoomHovered = dragCtrl.hoveredRoom == roomKey

                    item(key = "room_block_${homeLoc.name}_$roomName") {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = if (isRoomHovered) Color(0xFF132D36) else Color.Transparent,
                            border = if (isRoomHovered) {
                                BorderStroke(2.dp, AccentCyan)
                            } else if (dragCtrl.isDragging) {
                                BorderStroke(1.dp, BorderSubtle.copy(alpha = 0.7f))
                            } else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    dragCtrl.roomBounds[roomKey] = coords.boundsInRoot()
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(if (dragCtrl.isDragging) 8.dp else 0.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Room Header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = sectionTitle,
                                            color = if (isRoomHovered) AccentCyan else TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "${roomDevices.size}",
                                            color = TextSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                    if (isRoomHovered) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = AccentCyan.copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                "Отпустите сюда",
                                                color = AccentCyan,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }

                                if (roomDevices.isEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = SurfaceCard.copy(alpha = 0.6f),
                                        border = BorderStroke(1.dp, BorderSubtle),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            "Перетащите сюда карточку любого устройства",
                                            color = TextSecondary,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(16.dp)
                                        )
                                    }
                                } else {
                                    val multiGangDevices = roomDevices.filter { it.isMultiGang }
                                    val regularDevices = roomDevices.filterNot { it.isMultiGang }

                                    multiGangDevices.forEach { dev ->
                                        val isBeingDragged = dragCtrl.draggingDevice?.uid == dev.uid
                                        val isHoveredTarget = dragCtrl.hoveredCardUid == dev.uid
                                        MultiGangSwitchCard(
                                            device = dev,
                                            isBeingDragged = isBeingDragged,
                                            isDropHovered = isHoveredTarget,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .onGloballyPositioned { coords ->
                                                    dragCtrl.cardBounds[dev.uid] = coords.boundsInRoot()
                                                }
                                                .pointerInput(dev.uid) {
                                                    detectDragGesturesAfterLongPress(
                                                        onDragStart = { localOffset ->
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            val bounds = dragCtrl.cardBounds[dev.uid]
                                                            val startRoot = if (bounds != null) {
                                                                Offset(bounds.left + localOffset.x, bounds.top + localOffset.y)
                                                            } else {
                                                                dragCtrl.containerOriginInRoot + localOffset
                                                            }
                                                            dragCtrl.startDrag(dev, startRoot)
                                                        },
                                                        onDrag = { change, dragAmount ->
                                                            change.consume()
                                                            dragCtrl.updateDrag(dragAmount)
                                                        },
                                                        onDragEnd = { finishDragDrop() },
                                                        onDragCancel = { dragCtrl.clear() }
                                                    )
                                                },
                                            onToggleChannel = { ch -> viewModel.toggleSwitchChannel(dev, ch) },
                                            onMasterToggle = { viewModel.toggleDevice(dev) },
                                            onHeaderClick = { viewModel.openDeviceDetail(dev) }
                                        )
                                    }

                                    val rows = regularDevices.chunked(2)
                                    rows.forEach { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            for (dev in pair) {
                                                val isBeingDragged = dragCtrl.draggingDevice?.uid == dev.uid
                                                val isHoveredTarget = dragCtrl.hoveredCardUid == dev.uid
                                                val timerEndMs = SpeakerSleepTimerLogic.findTimerEndMs(
                                                    dev,
                                                    state.speakerSleepTimersEndAtMs,
                                                    state.speakerSleepTimerRecords
                                                )
                                                val timerRemainSec = timerEndMs?.let { ((it - state.timerClockMs) / 1000L).coerceAtLeast(0L) }
                                                ExpressiveDeviceCard(
                                                    device = dev,
                                                    isBeingDragged = isBeingDragged,
                                                    isDropHovered = isHoveredTarget,
                                                    sleepTimerRemainingSec = timerRemainSec,
                                                    eircSubmittedBadge = state.eircLastSubmitText.ifBlank { null },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .onGloballyPositioned { coords ->
                                                            dragCtrl.cardBounds[dev.uid] = coords.boundsInRoot()
                                                        }
                                                        .pointerInput(dev.uid) {
                                                            detectDragGesturesAfterLongPress(
                                                                onDragStart = { localOffset ->
                                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                    val bounds = dragCtrl.cardBounds[dev.uid]
                                                                    val startRoot = if (bounds != null) {
                                                                        Offset(bounds.left + localOffset.x, bounds.top + localOffset.y)
                                                                    } else {
                                                                        dragCtrl.containerOriginInRoot + localOffset
                                                                    }
                                                                    dragCtrl.startDrag(dev, startRoot)
                                                                },
                                                                onDrag = { change, dragAmount ->
                                                                    change.consume()
                                                                    dragCtrl.updateDrag(dragAmount)
                                                                },
                                                                onDragEnd = { finishDragDrop() },
                                                                onDragCancel = { dragCtrl.clear() }
                                                            )
                                                        },
                                                    onToggle = {
                                                        if (dev.category == DeviceCategory.TV && !dev.canToggle) {
                                                            viewModel.sendDevicePowerExplicit(dev, turnOn = dev.isOn != true)
                                                        } else {
                                                            viewModel.toggleDevice(dev)
                                                        }
                                                    },
                                                    onTempStep = { delta ->
                                                        viewModel.setTemperature(dev, (dev.targetTemperature ?: 22.0) + delta)
                                                    },
                                                    onSpeakerStop = { viewModel.stopSpeakerPlayback(dev) },
                                                    onSpeakerTimerClick = { sleepTimerDialogSpeaker = dev },
                                                    onClick = {
                                                        when {
                                                            dev.category == DeviceCategory.CAMERA -> onNavigateToCameras(dev)
                                                            (dev.category == DeviceCategory.SENSOR || dev.category == DeviceCategory.IR_REMOTE) && dev.temperature != null ->
                                                                viewModel.openTemperatureChart(dev)
                                                            dev.name.contains("обогреватель", ignoreCase = true) ->
                                                                viewModel.openPowerChart(dev)
                                                            else -> viewModel.openDeviceDetail(dev)
                                                        }
                                                    }
                                                )
                                            }
                                            if (pair.size == 1) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        }

        // ================= FLOATING DRAG PREVIEW GHOST OVERLAY =================
        val ghost = dragCtrl.draggingDevice
        if (ghost != null) {
            val density = LocalDensity.current
            val cardWidthPx = with(density) { 176.dp.toPx() }
            val cardHeightPx = with(density) { 146.dp.toPx() }
            val localX = (dragCtrl.dragPosInRoot.x - dragCtrl.containerOriginInRoot.x - cardWidthPx / 2f).roundToInt()
            val localY = (dragCtrl.dragPosInRoot.y - dragCtrl.containerOriginInRoot.y - cardHeightPx / 2f).roundToInt()

            Box(
                modifier = Modifier
                    .zIndex(50f)
                    .offset { IntOffset(localX, localY) }
                    .width(176.dp)
                    .graphicsLayer {
                        scaleX = 1.06f
                        scaleY = 1.06f
                        rotationZ = 2f
                        shadowElevation = 24f
                    }
            ) {
                ExpressiveDeviceCard(
                    device = ghost,
                    isBeingDragged = false,
                    isDropHovered = true,
                    onToggle = {},
                    onTempStep = {},
                    onClick = {}
                )
            }
        }
    }

    // ================= DEVICE DETAIL SHEET (WITH MOVE PICKER & FAVORITE) =================
    val detailDevice = state.activeDeviceDetail
    if (detailDevice != null) {
        val availableRoomsForHome = remember(state.devices, state.customRooms, availableHomes) {
            availableHomes.associateWith { h ->
                val fromDevices = state.devices.filter { it.home == h }.map { it.room }
                val fromCustom = state.customRooms[h.name].orEmpty()
                (fromDevices + fromCustom + listOf("Гостиная", "Кухня", "Коридор", "Спальня", "Улица"))
                    .distinct()
            }
        }
        val detailSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { viewModel.openDeviceDetail(null) },
            sheetState = detailSheetState,
            containerColor = SurfaceCard,
            contentColor = TextPrimary
        ) {
            val detailTimerEnd = SpeakerSleepTimerLogic.findTimerEndMs(
                detailDevice,
                state.speakerSleepTimersEndAtMs,
                state.speakerSleepTimerRecords
            )
            val detailTimerSec = detailTimerEnd?.let { ((it - state.timerClockMs) / 1000L).coerceAtLeast(0L) }
            val boxCfg = viewModel.getUgoosConfigFor(detailDevice)
            DeviceDetailSheetContent(
                device = detailDevice,
                roomsByHome = availableRoomsForHome,
                isSyncingBleLock = state.isSyncingBleLock,
                isRefreshingLockHistory = state.isRefreshingLockHistory,
                bleGatewayPaired = state.bleGatewayPaired,
                isProvisioningBleGateway = state.isProvisioningBleGateway,
                sleepTimerRemainingSec = detailTimerSec,
                ugoosIp = boxCfg?.ip.orEmpty(),
                ugoosRemoteName = boxCfg?.remoteName?.ifBlank { "BT-пульт" } ?: "BT-пульт",
                ugoosRemoteNote = state.ugoosNotesByUid[detailDevice.uid],
                isScanningUgoos = state.isScanningUgoos,
                isRefreshingUgoosBattery = detailDevice.uid in state.refreshingUgoosUids,
                discoveredUgoosBoxes = state.discoveredUgoosBoxes,
                onSaveUgoosIp = { ip -> viewModel.saveAndConnectUgoosIp(detailDevice, ip) },
                onClearUgoosIp = { viewModel.clearUgoosIp(detailDevice) },
                onScanUgoos = { viewModel.scanUgoosBoxesOnLan(detailDevice) },
                onRefreshUgoosBattery = { viewModel.refreshUgoosRemoteBattery(detailDevice, silent = false) },
                onSendUgoosKey = { code, lbl -> viewModel.sendUgoosKey(detailDevice, code, lbl) },
                onToggle = { viewModel.toggleDevice(detailDevice) },
                onPowerExplicit = { turnOn -> viewModel.sendDevicePowerExplicit(detailDevice, turnOn) },
                onToggleChannel = { ch -> viewModel.toggleSwitchChannel(detailDevice, ch) },
                onToggleFavorite = { viewModel.toggleFavorite(detailDevice) },
                onSetTemp = { viewModel.setTemperature(detailDevice, it) },
                onSetMode = { instance, value, label ->
                    viewModel.setDeviceMode(detailDevice, instance, value, label)
                },
                onSendRange = { instance, value, relative, label ->
                    viewModel.sendDeviceRangeCommand(detailDevice, instance, value, relative, label)
                },
                onSendToggle = { instance, nextValue, label ->
                    viewModel.sendDeviceToggleCommand(detailDevice, instance, nextValue, label)
                },
                onPressCustomButton = { btn ->
                    viewModel.pressDeviceCustomButton(detailDevice, btn)
                },
                onMoveTo = { newHome, newRoom ->
                    viewModel.moveDevice(detailDevice, newHome, newRoom)
                },
                onSyncLockBle = { viewModel.refreshXiaomiLocksViaBle(silent = false) },
                onRefreshLockHistory = { viewModel.refreshDoorLockHistory(detailDevice, manual = true) },
                onProvisionLockGateway = { viewModel.provisionLockToBleGateway(detailDevice) },
                onSpeakerStop = { viewModel.stopSpeakerPlayback(detailDevice) },
                onSpeakerMediaAction = { act -> viewModel.controlSpeakerMedia(detailDevice, act) },
                onSpeakerSetVolume = { lvl -> viewModel.setSpeakerVolume(detailDevice, lvl) },
                onSpeakerQuickPhrase = { phrase, toast ->
                    viewModel.sendSpeakerQuickAction(detailDevice, phrase, toast)
                },
                onSpeakerRefresh = { viewModel.refreshSpeakerNow(detailDevice) },
                onSpeakerSetTimer = { mins -> viewModel.setSpeakerSleepTimer(detailDevice, mins) },
                onSpeakerCancelTimer = { viewModel.cancelSpeakerSleepTimer(detailDevice) },
                onOpenCameras = {
                    val target = detailDevice
                    viewModel.openDeviceDetail(null)
                    onNavigateToCameras(target)
                },
                onOpenNativeApp = { eco ->
                    NativeAppLauncher.openEcosystemApp(context, eco)
                },
                onHideDevice = { viewModel.hideDevice(detailDevice) }
            )
        }
    }

    // Dialog: Create new room and drop dragged device into it
    showNewRoomDialogForDevice?.let { targetDev ->
        NewRoomDialog(
            initialHome = if (state.selectedHome == HomeLocation.ALL) targetDev.home else state.selectedHome,
            availableHomes = availableHomes,
            title = "Новая комната для «${targetDev.name}»",
            onDismiss = { showNewRoomDialogForDevice = null },
            onConfirm = { home, room ->
                viewModel.moveDevice(targetDev, home, room)
                showNewRoomDialogForDevice = null
            }
        )
    }

    // Dialog: Accidental Shutoff Protection for Breaker (circuit breaker)
    state.pendingBreakerConfirm?.let { breaker ->
        val loadText = breaker.formatPowerKw()
        AlertDialog(
            onDismissRequest = { viewModel.dismissBreakerConfirm() },
            containerColor = SurfaceCard,
            icon = {
                Icon(
                    Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = AccentCoral,
                    modifier = Modifier.size(34.dp)
                )
            },
            title = {
                Text(
                    "Отключить автомат «${breaker.name}»?",
                    color = TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (loadText != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AccentAmber.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                                Text(
                                    buildString {
                                        append("Текущая нагрузка: $loadText")
                                        breaker.voltageVolts?.let { append(" • ${it.toInt()} В") }
                                        breaker.currentAmps?.let { append(" • ${String.format(java.util.Locale.US, "%.1f", it)} А") }
                                    },
                                    color = AccentAmber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Text(
                        "Отключение автомата обесточит подключённые линии (${breaker.home.displayName} • ${breaker.room}), включая обогреватель или роутер. Подтвердите отключение.",
                        color = TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmBreakerShutoff() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentCoral,
                        contentColor = Color.White
                    )
                ) {
                    Text("Да, отключить", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissBreakerConfirm() }) {
                    Text("Отмена", color = TextPrimary)
                }
            }
        )
    }

    // Dialog: Speaker Sleep Timer picker (Яндекс Мини 2 / Станция)
    sleepTimerDialogSpeaker?.let { speaker ->
        val endMs = SpeakerSleepTimerLogic.findTimerEndMs(
            speaker,
            state.speakerSleepTimersEndAtMs,
            state.speakerSleepTimerRecords
        )
        val remainSec = endMs?.let { ((it - state.timerClockMs) / 1000L).coerceAtLeast(0L) }
        SpeakerSleepTimerDialog(
            speaker = speaker,
            remainingSec = remainSec,
            onDismiss = { sleepTimerDialogSpeaker = null },
            onSelectMinutes = { mins ->
                viewModel.setSpeakerSleepTimer(speaker, mins)
                sleepTimerDialogSpeaker = null
            },
            onCancelTimer = {
                viewModel.cancelSpeakerSleepTimer(speaker)
                sleepTimerDialogSpeaker = null
            }
        )
    }

    // Dialog: Daily Temperature Chart (since 00:00 today) for Climate Sensors
    state.activeTemperatureChart?.let { chartState ->
        val sensorDev = state.devices.firstOrNull { it.uid == chartState.deviceUid }
        TemperatureChartDialog(
            chartState = chartState,
            device = sensorDev,
            onRefresh = { if (sensorDev != null) viewModel.openTemperatureChart(sensorDev) },
            onOpenSettings = {
                viewModel.closeTemperatureChart()
                if (sensorDev != null) viewModel.openDeviceDetail(sensorDev)
            },
            onDismiss = { viewModel.closeTemperatureChart() }
        )
    }

    // Dialog: Daily Power Consumption Chart (since 00:00 today) for metered sockets & heaters
    state.activePowerChart?.let { powerState ->
        val powerDev = state.devices.firstOrNull { it.uid == powerState.deviceUid }
        PowerChartDialog(
            chartState = powerState,
            device = powerDev,
            onRefresh = { if (powerDev != null) viewModel.openPowerChart(powerDev) },
            onOpenSettings = {
                viewModel.closePowerChart()
                if (powerDev != null) viewModel.openDeviceDetail(powerDev)
            },
            onDismiss = { viewModel.closePowerChart() }
        )
    }

    // Dialog: Create empty custom room
    if (showStandaloneNewRoomDialog) {
        NewRoomDialog(
            initialHome = if (state.selectedHome == HomeLocation.ALL) (availableHomes.firstOrNull() ?: HomeLocation.DEFAULT) else state.selectedHome,
            availableHomes = availableHomes,
            title = "Добавить комнату",
            onDismiss = { showStandaloneNewRoomDialog = false },
            onConfirm = { home, room ->
                viewModel.addCustomRoom(home, room)
                showStandaloneNewRoomDialog = false
            }
        )
    }
}

// =========================================================================
// SUB-COMPONENTS (ALICE PILLS, GOOGLE HOME TILES, DETAIL SHEET)
// =========================================================================

@Composable
private fun AliceSummaryPill(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    selected: Boolean,
    showMasterPower: Boolean = false,
    masterIsOn: Boolean = false,
    onMasterToggle: () -> Unit = {},
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) accent.copy(alpha = 0.22f) else SurfaceCard,
        border = BorderStroke(1.dp, if (selected) accent else BorderSubtle),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
            }
            Column {
                Text(title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = TextSecondary, fontSize = 11.sp)
            }
            if (showMasterPower) {
                FilledIconButton(
                    onClick = onMasterToggle,
                    modifier = Modifier.size(26.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (masterIsOn) accent else SurfaceElevated,
                        contentColor = if (masterIsOn) Color(0xFF04131E) else TextSecondary
                    )
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Вкл/Выкл все", modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun FavoriteCompactTile(
    device: UnifiedDevice,
    sleepTimerRemainingSec: Long? = null,
    onToggle: () -> Unit,
    onUnfavorite: () -> Unit,
    onClick: () -> Unit
) {
    val isActive = device.isOn == true
    val activeAccent = activeAccentForCategory(device.category)

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isActive) activeAccent.copy(alpha = 0.16f) else SurfaceCard,
        border = BorderStroke(1.dp, if (isActive) activeAccent.copy(alpha = 0.7f) else BorderSubtle),
        modifier = Modifier
            .width(156.dp)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RealisticDeviceIcon(device = device, size = 38.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    device.name,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val hasTimer = device.category == DeviceCategory.SPEAKER && sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
                Text(
                    text = if (hasTimer) "⏱ ${formatTimerCountdown(sleepTimerRemainingSec!!)}" else device.home.displayName,
                    color = if (hasTimer) AccentViolet else TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = if (hasTimer) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1
                )
            }
            if (device.canToggle) {
                FilledIconButton(
                    onClick = onToggle,
                    modifier = Modifier.size(28.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (isActive) activeAccent else SurfaceElevated,
                        contentColor = if (isActive) Color(0xFF04131E) else TextSecondary
                    )
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(15.dp))
                }
            } else {
                IconButton(
                    onClick = onUnfavorite,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = "Убрать из избранного",
                        tint = AccentAmber,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpressiveDeviceCard(
    device: UnifiedDevice,
    isBeingDragged: Boolean,
    isDropHovered: Boolean,
    sleepTimerRemainingSec: Long? = null,
    eircSubmittedBadge: String? = null,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
    onTempStep: (Double) -> Unit,
    onSpeakerStop: () -> Unit = {},
    onSpeakerTimerClick: () -> Unit = {},
    onClick: () -> Unit
) {
    val isActive = device.isOn == true
    val activeAccent = activeAccentForCategory(device.category)

    val bgBrush = when {
        isActive && (device.category == DeviceCategory.LIGHT || device.category == DeviceCategory.SPEAKER) ->
            Brush.linearGradient(listOf(Color(0xFF352811), Color(0xFF1F190E)))
        isActive && device.category == DeviceCategory.WATER_HEATER ->
            Brush.linearGradient(listOf(Color(0xFF361D13), Color(0xFF1E130E)))
        isActive && device.category == DeviceCategory.CLIMATE_AC ->
            Brush.linearGradient(listOf(Color(0xFF0F2B3D), Color(0xFF0E1D2B)))
        isActive ->
            Brush.linearGradient(listOf(Color(0xFF0F2F28), Color(0xFF11202A)))
        else ->
            Brush.linearGradient(listOf(SurfaceCard, SurfaceCard))
    }

    val hasFault = !device.faultMessage.isNullOrBlank()
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color.Transparent,
        border = BorderStroke(
            width = if (isDropHovered || hasFault) 2.dp else 1.dp,
            color = when {
                isDropHovered -> AccentCyan
                hasFault -> AccentCoral
                isActive -> activeAccent.copy(alpha = 0.7f)
                else -> BorderSubtle
            }
        ),
        modifier = modifier
            .height(158.dp)
            .alpha(if (isBeingDragged) 0.25f else 1f)
            .clip(RoundedCornerShape(22.dp))
            .background(bgBrush)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Row: Realistic Product Illustration + Quick Action Control
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                RealisticDeviceIcon(device = device, size = 48.dp)

                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (device.canToggle || device.category == DeviceCategory.TV) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (device.category == DeviceCategory.TV) {
                                val hasTimer = sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
                                FilledIconButton(
                                    onClick = onSpeakerTimerClick,
                                    modifier = Modifier.size(32.dp),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = if (hasTimer) AccentViolet else SurfaceElevated,
                                        contentColor = if (hasTimer) Color.White else AccentViolet
                                    )
                                ) {
                                    Icon(
                                        Icons.Rounded.Timer,
                                        contentDescription = "Таймер отключения",
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                            if (device.isProtectedBreaker) {
                                Icon(
                                    Icons.Rounded.Shield,
                                    contentDescription = "Защита от случайного отключения",
                                    tint = if (isActive) AccentAmber else TextSecondary.copy(alpha = 0.6f),
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            FilledIconButton(
                                onClick = onToggle,
                                modifier = Modifier.size(34.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (isActive) activeAccent else SurfaceElevated,
                                    contentColor = if (isActive) Color(0xFF04131E) else TextSecondary
                                )
                            ) {
                                Icon(
                                    Icons.Rounded.PowerSettingsNew,
                                    contentDescription = "Вкл/Выкл",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else if (device.category == DeviceCategory.CAMERA) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (device.isOnline) AccentEmerald.copy(alpha = 0.2f) else AccentCoral.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = if (!device.rtspUrl.isNullOrBlank()) "RTSP" else if (device.isOnline) "HD" else "OFF",
                                color = if (device.isOnline) AccentEmerald else AccentCoral,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else if (device.category == DeviceCategory.SPEAKER) {
                        val hasTimer = sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            FilledIconButton(
                                onClick = onSpeakerStop,
                                modifier = Modifier.size(32.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = AccentCoral.copy(alpha = 0.22f),
                                    contentColor = AccentCoral
                                )
                            ) {
                                Icon(
                                    Icons.Rounded.Stop,
                                    contentDescription = "Остановить воспроизведение",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            FilledIconButton(
                                onClick = onSpeakerTimerClick,
                                modifier = Modifier.size(32.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (hasTimer) AccentViolet else SurfaceElevated,
                                    contentColor = if (hasTimer) Color.White else AccentViolet
                                )
                            ) {
                                Icon(
                                    Icons.Rounded.Timer,
                                    contentDescription = "Таймер отключения",
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    } else if (device.category != DeviceCategory.TV && (device.category == DeviceCategory.DOOR_LOCK || device.battery != null)) {
                        val batt = device.battery
                        val isStaleOffline = !device.isOnline && device.category != DeviceCategory.DOOR_LOCK
                        val battColor = when {
                            isStaleOffline -> TextSecondary
                            batt == null -> TextSecondary
                            batt < 20 -> AccentCoral
                            batt < 50 -> AccentAmber
                            else -> AccentEmerald
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (device.category == DeviceCategory.DOOR_LOCK) {
                                Icon(
                                    if (device.isOnline) Icons.Rounded.BluetoothConnected else Icons.Rounded.Bluetooth,
                                    contentDescription = "Bluetooth",
                                    tint = if (device.isOnline) AccentCyan else TextSecondary.copy(alpha = 0.6f),
                                    modifier = Modifier.size(15.dp)
                                )
                            } else if (isStaleOffline) {
                                Icon(
                                    Icons.Rounded.WifiOff,
                                    contentDescription = "Не в сети",
                                    tint = AccentCoral.copy(alpha = 0.85f),
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = battColor.copy(alpha = if (isStaleOffline) 0.10f else 0.16f),
                                border = BorderStroke(1.dp, battColor.copy(alpha = if (isStaleOffline) 0.30f else 0.55f))
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        when {
                                            batt == null -> Icons.AutoMirrored.Rounded.BatteryUnknown
                                            batt < 20 -> Icons.Rounded.BatteryAlert
                                            batt < 50 -> Icons.Rounded.Battery3Bar
                                            else -> Icons.Rounded.BatteryFull
                                        },
                                        contentDescription = "Заряд батареи",
                                        tint = battColor,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = when {
                                            batt == null -> "—%"
                                            isStaleOffline -> "~$batt%"
                                            else -> "$batt%"
                                        },
                                        color = battColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp, end = 4.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (device.isOnline) AccentEmerald else AccentAmber.copy(alpha = 0.55f))
                        )
                    }

                    // Live battery % badge on Vacuum & TV Box (Ugoos BT remote) cards right underneath the top buttons
                    if ((device.category == DeviceCategory.VACUUM || device.category == DeviceCategory.TV) && device.battery != null) {
                        val batt = device.battery
                        val battColor = when {
                            batt < 20 -> AccentCoral
                            batt < 50 -> AccentAmber
                            else -> AccentEmerald
                        }
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = battColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, battColor.copy(alpha = 0.55f))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    when {
                                        device.category == DeviceCategory.TV -> Icons.Rounded.SettingsRemote
                                        batt < 20 -> Icons.Rounded.BatteryAlert
                                        batt < 50 -> Icons.Rounded.Battery3Bar
                                        else -> Icons.Rounded.BatteryFull
                                    },
                                    contentDescription = if (device.category == DeviceCategory.TV) "Заряд пульта ДУ" else "Заряд пылесоса",
                                    tint = battColor,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "$batt%",
                                    color = battColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Active Sleep Timer countdown badge on Yandex Speaker & TV/STB cards
                    if ((device.category == DeviceCategory.SPEAKER || device.category == DeviceCategory.TV) &&
                        sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
                    ) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = AccentViolet.copy(alpha = 0.24f),
                            border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.7f)),
                            modifier = Modifier.clickable { onSpeakerTimerClick() }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(11.dp))
                                Text(
                                    text = formatTimerCountdown(sleepTimerRemainingSec),
                                    color = TextPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Live kW consumption badge right on Breaker (and any online metered socket!)
                    if (device.isProtectedBreaker || (device.isOnline && device.powerWatts != null)) {
                        val kwText = device.formatPowerKw() ?: "— кВт"
                        val hasLiveLoad = (device.powerWatts ?: 0.0) > 5.0
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = if (hasLiveLoad) AccentAmber.copy(alpha = 0.2f) else SurfaceElevated.copy(alpha = 0.92f),
                            border = BorderStroke(
                                1.dp,
                                if (hasLiveLoad) AccentAmber.copy(alpha = 0.65f) else BorderSubtle
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = if (hasLiveLoad) AccentAmber else AccentCyan,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = kwText,
                                    color = if (hasLiveLoad) AccentAmber else TextPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                }
            }

            // Middle: Device Name & Live Telemetry (or Large Tactile Temp Stepper for AC / Water Heater)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = device.name,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (device.canSetTemp && device.targetTemperature != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .size(width = 44.dp, height = 36.dp)
                                .clickable { onTempStep(-1.0) }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Remove,
                                    contentDescription = "Уменьшить температуру",
                                    tint = AccentCyan,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Text(
                            text = "${device.targetTemperature.toInt()}°",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .size(width = 44.dp, height = 36.dp)
                                .clickable { onTempStep(1.0) }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = "Увеличить температуру",
                                    tint = AccentCyan,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = when {
                            !device.faultMessage.isNullOrBlank() -> "⚠ ${device.faultMessage}"
                            device.category == DeviceCategory.HUB && device.isOnline && device.isOn != null ->
                                if (device.isOn == true) "Подсветка включена" else "Подсветка выключена"
                            (device.category == DeviceCategory.SPEAKER || device.category == DeviceCategory.TV) &&
                                sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L ->
                                "Откл. через ${formatTimerCountdown(sleepTimerRemainingSec)}"
                            device.isProtectedBreaker -> buildString {
                                val parts = mutableListOf<String>()
                                device.voltageVolts?.let { parts.add("${it.toInt()} В") }
                                device.currentAmps?.let { parts.add("${String.format(java.util.Locale.US, "%.1f", it)} А") }
                                if (parts.isNotEmpty()) {
                                    append(parts.joinToString(" • "))
                                } else if (device.powerWatts != null) {
                                    append(if (isActive) "Вкл • Защита откл." else "Выключен")
                                } else {
                                    append("Защита откл. • Подкл. Tuya/Яндекс")
                                }
                            }
                            device.temperature != null && device.humidity != null ->
                                "${"%.1f".format(device.temperature)}°C • ${device.humidity.toInt()}%"
                            (device.primarySource == Ecosystem.SAURES || device.name.contains("Электричество", ignoreCase = true)) &&
                                !eircSubmittedBadge.isNullOrBlank() ->
                                "✓ $eircSubmittedBadge"
                            else -> device.statusText.ifBlank { if (device.isOnline) "Онлайн" else "Не в сети" }
                        },
                        color = when {
                            !device.faultMessage.isNullOrBlank() -> AccentCoral
                            (device.primarySource == Ecosystem.SAURES || device.name.contains("Электричество", ignoreCase = true)) &&
                                !eircSubmittedBadge.isNullOrBlank() -> AccentEmerald
                            (device.category == DeviceCategory.HUB || device.category == DeviceCategory.SPEAKER) && device.isOn == true -> AccentAmber
                            device.isOnline -> TextSecondary
                            else -> AccentAmber.copy(alpha = 0.85f)
                        },
                        fontWeight = if (
                            !device.faultMessage.isNullOrBlank() ||
                            ((device.primarySource == Ecosystem.SAURES || device.name.contains("Электричество", ignoreCase = true)) &&
                                !eircSubmittedBadge.isNullOrBlank()) ||
                            ((device.category == DeviceCategory.HUB || device.category == DeviceCategory.SPEAKER) && device.isOn == true)
                        ) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Normal
                        },
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Bottom: Ecosystem Tags + Merged & Favorite badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val distinctEcosystems = device.linkedSources.map { it.ecosystem }.distinct().ifEmpty {
                        listOf(device.primarySource)
                    }
                    distinctEcosystems.take(2).forEach { eco ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(eco.accentHex).copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = eco.shortTag,
                                color = Color(eco.accentHex),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (device.isMerged) {
                        Icon(
                            Icons.AutoMirrored.Rounded.MergeType,
                            contentDescription = "Объединено",
                            tint = AccentEmerald,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                if (device.isFavorite) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = "Избранное",
                        tint = AccentAmber,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MultiGangSwitchCard(
    device: UnifiedDevice,
    isBeingDragged: Boolean,
    isDropHovered: Boolean,
    modifier: Modifier = Modifier,
    onToggleChannel: (SwitchChannel) -> Unit,
    onMasterToggle: () -> Unit,
    onHeaderClick: () -> Unit
) {
    val anyOn = device.channels.any { it.isOn }
    val bgColor = when {
        isDropHovered -> Color(0xFF15374B)
        anyOn -> Color(0xFF282217)
        else -> SurfaceCard
    }
    val borderColor = when {
        isDropHovered -> AccentCyan
        anyOn -> AccentAmber.copy(alpha = 0.58f)
        else -> BorderSubtle
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = bgColor,
        border = BorderStroke(if (isDropHovered || anyOn) 1.5.dp else 1.dp, borderColor),
        modifier = modifier.graphicsLayer { alpha = if (isBeingDragged) 0.25f else 1f }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card Header (tap to open full device details)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onHeaderClick() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RealisticDeviceIcon(device = device, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = device.name,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val ecos = device.linkedSources.map { it.ecosystem }.distinct()
                            .ifEmpty { listOf(device.primarySource) }
                        ecos.take(2).forEach { eco ->
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(eco.accentHex))
                            )
                        }
                    }
                    Text(
                        text = device.formatChannelsStatus(),
                        color = if (anyOn) AccentAmber else TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Master ON/OFF pill for all 4 lights at once
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (anyOn) AccentAmber else SurfaceElevated,
                    border = BorderStroke(1.dp, if (anyOn) AccentAmber else BorderSubtle),
                    modifier = Modifier.clickable { onMasterToggle() }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            Icons.Rounded.PowerSettingsNew,
                            contentDescription = "Вкл/выкл все",
                            tint = if (anyOn) Color(0xFF1A1204) else TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (anyOn) "Выкл всё" else "Вкл всё",
                            color = if (anyOn) Color(0xFF1A1204) else TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 2x2 Tactile Light Buttons Grid (Ванная, Туалет, Коридор, Кухня)
            val buttonRows = device.channels.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buttonRows.forEach { rowChannels ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowChannels.forEach { ch ->
                            val chBg = if (ch.isOn) {
                                AccentAmber.copy(alpha = 0.24f)
                            } else {
                                SurfaceElevated
                            }
                            val chBorder = if (ch.isOn) {
                                AccentAmber.copy(alpha = 0.85f)
                            } else {
                                BorderSubtle
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = chBg,
                                border = BorderStroke(if (ch.isOn) 1.4.dp else 1.dp, chBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onToggleChannel(ch) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Lightbulb,
                                        contentDescription = null,
                                        tint = if (ch.isOn) AccentAmber else TextSecondary.copy(alpha = 0.5f),
                                        modifier = Modifier.size(19.dp)
                                    )
                                    Text(
                                        text = ch.label,
                                        color = if (ch.isOn) Color.White else TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (ch.isOn) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (ch.isOn) AccentAmber else TextSecondary.copy(alpha = 0.3f))
                                    )
                                }
                            }
                        }
                        if (rowChannels.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceDetailSheetContent(
    device: UnifiedDevice,
    roomsByHome: Map<HomeLocation, List<String>>,
    isSyncingBleLock: Boolean,
    isRefreshingLockHistory: Boolean = false,
    bleGatewayPaired: Boolean = false,
    isProvisioningBleGateway: Boolean = false,
    sleepTimerRemainingSec: Long? = null,
    ugoosIp: String = "",
    ugoosRemoteName: String = "UR02 (Bluetooth)",
    ugoosRemoteNote: String? = null,
    isScanningUgoos: Boolean = false,
    isRefreshingUgoosBattery: Boolean = false,
    discoveredUgoosBoxes: List<DiscoveredUgoosBox> = emptyList(),
    onSaveUgoosIp: (String) -> Unit = {},
    onClearUgoosIp: () -> Unit = {},
    onScanUgoos: () -> Unit = {},
    onRefreshUgoosBattery: () -> Unit = {},
    onSendUgoosKey: (Int, String) -> Unit = { _, _ -> },
    onToggle: () -> Unit,
    onPowerExplicit: (Boolean) -> Unit = {},
    onToggleChannel: (SwitchChannel) -> Unit = {},
    onToggleFavorite: () -> Unit,
    onSetTemp: (Double) -> Unit,
    onSetMode: (instance: String, value: String, label: String) -> Unit = { _, _, _ -> },
    onSendRange: (instance: String, value: Double, relative: Boolean, label: String) -> Unit = { _, _, _, _ -> },
    onSendToggle: (instance: String, nextValue: Boolean, label: String) -> Unit = { _, _, _ -> },
    onPressCustomButton: (DeviceCustomButton) -> Unit = {},
    onMoveTo: (HomeLocation, String) -> Unit,
    onSyncLockBle: () -> Unit,
    onRefreshLockHistory: () -> Unit = {},
    onProvisionLockGateway: () -> Unit = {},
    onSpeakerStop: () -> Unit = {},
    onSpeakerMediaAction: (String) -> Unit = {},
    onSpeakerSetVolume: (Int) -> Unit = {},
    onSpeakerQuickPhrase: (phrase: String, toast: String) -> Unit = { _, _ -> },
    onSpeakerRefresh: () -> Unit = {},
    onSpeakerSetTimer: (Int) -> Unit = {},
    onSpeakerCancelTimer: () -> Unit = {},
    onOpenCameras: () -> Unit,
    onOpenNativeApp: (Ecosystem) -> Unit,
    onHideDevice: () -> Unit = {}
) {
    var selectedMoveHome by remember(device.uid) { mutableStateOf(device.home) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RealisticDeviceIcon(device = device, size = 58.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text("${device.home.displayName} • ${device.room}", fontSize = 13.sp, color = TextSecondary)
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    if (device.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "Избранное",
                    tint = if (device.isFavorite) AccentAmber else TextSecondary
                )
            }
            val showHeaderSwitch = device.canToggle &&
                !(device.category == DeviceCategory.TV && !device.onOffRetrievable)
            if (showHeaderSwitch) {
                Switch(checked = device.isOn == true, onCheckedChange = { onToggle() })
            }
        }

        if (device.category == DeviceCategory.TV) {
            TvRemoteControlPanel(
                device = device,
                sleepTimerRemainingSec = sleepTimerRemainingSec,
                ugoosIp = ugoosIp,
                ugoosRemoteName = ugoosRemoteName,
                ugoosRemoteNote = ugoosRemoteNote,
                isScanningUgoos = isScanningUgoos,
                isRefreshingUgoosBattery = isRefreshingUgoosBattery,
                discoveredUgoosBoxes = discoveredUgoosBoxes,
                onSaveUgoosIp = onSaveUgoosIp,
                onClearUgoosIp = onClearUgoosIp,
                onScanUgoos = onScanUgoos,
                onRefreshUgoosBattery = onRefreshUgoosBattery,
                onSendUgoosKey = onSendUgoosKey,
                onPowerExplicit = onPowerExplicit,
                onTogglePower = onToggle,
                onSendRange = onSendRange,
                onSendToggle = onSendToggle,
                onSetMode = onSetMode,
                onPressCustomButton = onPressCustomButton,
                onSetSleepTimer = onSpeakerSetTimer,
                onCancelSleepTimer = onSpeakerCancelTimer
            )
        }

        if (device.category == DeviceCategory.CLIMATE_AC) {
            AcSettingsControlPanel(
                device = device,
                onTogglePower = onToggle,
                onSetTemp = onSetTemp,
                onSetMode = onSetMode,
                onSendToggle = onSendToggle
            )
        }

        if (device.category == DeviceCategory.SPEAKER) {
            SpeakerMediaPlayerPanel(
                device = device,
                onMediaAction = onSpeakerMediaAction,
                onSetVolume = onSpeakerSetVolume,
                onQuickPhrase = onSpeakerQuickPhrase,
                onRefresh = onSpeakerRefresh
            )
        }

        if (device.statusText.isNotBlank() &&
            device.category != DeviceCategory.TV &&
            device.category != DeviceCategory.CLIMATE_AC &&
            device.category != DeviceCategory.SPEAKER
        ) {
            Text(device.statusText, color = TextSecondary, fontSize = 13.sp)
        }

        // Telemetry freshness & battery status banner (shows real last_updated from Yandex/Tuya!)
        val updatedLabel = device.formatLastUpdated()
        if (updatedLabel != null || (device.battery != null && device.category != DeviceCategory.DOOR_LOCK)) {
            val isStale = !device.isOnline && device.category != DeviceCategory.DOOR_LOCK
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isStale) AccentAmber.copy(alpha = 0.12f) else SurfaceElevated,
                border = BorderStroke(1.dp, if (isStale) AccentAmber.copy(alpha = 0.45f) else BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (updatedLabel != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                if (isStale) Icons.Rounded.WifiOff else Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = if (isStale) AccentAmber else AccentCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (isStale) "Не в сети • Последние данные: $updatedLabel" else "Обновлено: $updatedLabel",
                                color = if (isStale) AccentAmber else TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (device.battery != null && device.category != DeviceCategory.DOOR_LOCK) {
                        Text(
                            text = if (isStale) {
                                "Заряд: ~${device.battery}% (значение из кэша — проверьте связь с хабом или батарейку CR2032)"
                            } else {
                                "Заряд батареи: ${device.battery}%"
                            },
                            color = TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }

        val isDoorbellCard = device.recentEventsSec.isNotEmpty() ||
            device.name.contains("звонок", ignoreCase = true) ||
            device.name.contains("звонк", ignoreCase = true) ||
            device.name.contains("кнопка", ignoreCase = true)
        if (isDoorbellCard) {
            val ringEvents = device.recentEventsSec.ifEmpty {
                listOfNotNull(device.lastUpdatedSec?.takeIf { it > 1_500_000_000L })
            }.take(3)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = AccentCyan,
                            modifier = Modifier.size(19.dp)
                        )
                        Text(
                            "Последние 3 звонка",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (ringEvents.isEmpty()) {
                        Text(
                            "За последние 90 дней нажатий не зафиксировано",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        ringEvents.forEachIndexed { idx, tsSec ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (idx == 0) AccentCyan.copy(alpha = 0.24f) else SurfaceCard,
                                    border = BorderStroke(1.dp, if (idx == 0) AccentCyan else BorderSubtle),
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "${idx + 1}",
                                            color = if (idx == 0) AccentCyan else TextSecondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = UnifiedDevice.formatEventDateTime(tsSec),
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium
                                    )
                                    Text(
                                        text = UnifiedDevice.formatExactDateTime(tsSec),
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        Text(
                            "Повторные нажатия подряд (в пределах 2 мин) считаются как один звонок",
                            color = TextSecondary.copy(alpha = 0.8f),
                            fontSize = 10.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        }

        if (device.category == DeviceCategory.VACUUM) {
            val batt = device.battery
            val battColor = when {
                batt == null -> TextSecondary
                batt < 20 -> AccentCoral
                batt < 50 -> AccentAmber
                else -> AccentEmerald
            }
            val fault = device.faultMessage
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (fault != null) AccentCoral.copy(alpha = 0.14f) else SurfaceElevated,
                border = BorderStroke(1.dp, if (fault != null) AccentCoral.copy(alpha = 0.6f) else AccentEmerald.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (fault != null) "⚠ $fault" else device.statusText.ifBlank { "Готов к уборке" },
                            color = if (fault != null) AccentCoral else TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (batt != null) {
                            Text(
                                text = "$batt%",
                                color = battColor,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (batt != null) {
                        LinearProgressIndicator(
                            progress = { (batt / 100f).coerceIn(0f, 1f) },
                            color = battColor,
                            trackColor = SurfaceCard,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }
                }
            }
        }

        if (device.isMultiGang) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Клавиши выключателя (${device.channels.size})",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    device.channels.forEach { ch ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleChannel(ch) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Lightbulb,
                                    contentDescription = null,
                                    tint = if (ch.isOn) AccentAmber else TextSecondary.copy(alpha = 0.5f),
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(ch.label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                            Switch(checked = ch.isOn, onCheckedChange = { onToggleChannel(ch) })
                        }
                    }
                }
            }
        }

        if (device.isProtectedBreaker || device.powerWatts != null || device.voltageVolts != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                            Text("Текущее потребление", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = device.formatPowerKw() ?: "— кВт",
                            color = AccentAmber,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        device.powerWatts?.let {
                            Text("${it.toInt()} Вт", color = TextSecondary, fontSize = 12.sp)
                        }
                        device.voltageVolts?.let {
                            Text("Напряжение: ${it.toInt()} В", color = TextSecondary, fontSize = 12.sp)
                        }
                        device.currentAmps?.let {
                            Text("Ток: ${String.format(java.util.Locale.US, "%.2f", it)} А", color = TextSecondary, fontSize = 12.sp)
                        }
                    }
                    if (device.isProtectedBreaker) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Shield, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(15.dp))
                            Text(
                                "Защита от случайного отключения активна (требуется подтверждение)",
                                color = AccentEmerald,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }

        if (device.canSetTemp && device.category != DeviceCategory.CLIMATE_AC) {
            val curTemp = device.targetTemperature ?: 22.0
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Целевая температура", color = TextPrimary, fontSize = 14.sp)
                        Text("${curTemp.toInt()}°C", color = AccentCyan, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = curTemp.toFloat(),
                        onValueChange = { onSetTemp(it.toDouble()) },
                        valueRange = device.minTemp.toFloat()..device.maxTemp.toFloat()
                    )
                }
            }
        }

        // Quick Move between Homes & Rooms
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = SurfaceElevated,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                    Text("Расположение (можно и перетаскивать)", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(roomsByHome.keys.toList()) { h ->
                        FilterChip(
                            selected = selectedMoveHome == h,
                            onClick = {
                                selectedMoveHome = h
                                if (h != device.home) onMoveTo(h, device.room)
                            },
                            label = { Text(h.displayName, fontSize = 12.sp) }
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val rooms = roomsByHome[selectedMoveHome].orEmpty()
                    items(rooms) { rm ->
                        val isCurrent = device.home == selectedMoveHome && device.room == rm
                        FilterChip(
                            selected = isCurrent,
                            onClick = { onMoveTo(selectedMoveHome, rm) },
                            label = { Text(rm, fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        if (device.category == DeviceCategory.SPEAKER) {
            val hasTimer = sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(18.dp))
                            Text("Таймер сна", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (hasTimer) {
                            Text(
                                text = formatTimerCountdown(sleepTimerRemainingSec!!),
                                color = AccentCyan,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text("Выключить через:", color = TextSecondary, fontSize = 12.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(listOf(10, 15, 30, 45, 60)) { mins ->
                            FilledTonalButton(
                                onClick = { onSpeakerSetTimer(mins) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = SurfaceCard,
                                    contentColor = AccentViolet
                                )
                            ) {
                                Text("$mins мин", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (hasTimer) {
                        OutlinedButton(
                            onClick = onSpeakerCancelTimer,
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.55f))
                        ) {
                            Icon(Icons.Rounded.TimerOff, contentDescription = null, tint = AccentCoral, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Отменить таймер (${formatTimerCountdown(sleepTimerRemainingSec!!)})", color = AccentCoral, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (device.category == DeviceCategory.DOOR_LOCK) {
            val batt = device.battery
            val battColor = when {
                batt == null -> TextSecondary
                batt < 20 -> AccentCoral
                batt < 50 -> AccentAmber
                else -> AccentEmerald
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.BluetoothConnected, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                            Text("Заряд батареи замка", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = if (batt != null) "$batt%" else "Нет данных",
                            color = battColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (batt != null) {
                        LinearProgressIndicator(
                            progress = { (batt / 100f).coerceIn(0f, 1f) },
                            color = battColor,
                            trackColor = SurfaceCard,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }
                    Button(
                        onClick = onSyncLockBle,
                        enabled = !isSyncingBleLock,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentCyan,
                            contentColor = Color(0xFF04131E)
                        )
                    ) {
                        if (isSyncingBleLock) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF04131E))
                            Spacer(Modifier.width(8.dp))
                            Text("Подключаюсь по Bluetooth...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (bleGatewayPaired) "Обновить через BLE-шлюз" else "Обновить статус и батарею по BT",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (!device.faultMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AccentCoral.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "⚠ ${device.faultMessage}",
                                color = AccentCoral,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                    if (bleGatewayPaired) {
                        OutlinedButton(
                            onClick = onProvisionLockGateway,
                            enabled = !isProvisioningBleGateway,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (isProvisioningBleGateway) "Передаю ключи..." else "LAN BLE-шлюз: обновить ключи E30",
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Recent 3 people who unlocked the door from outside (Mi Cloud event 2.1020 + keyid_* names)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = AccentEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                "Последние 3 входа",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (isRefreshingLockHistory) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = AccentEmerald
                            )
                        } else {
                            IconButton(
                                onClick = onRefreshLockHistory,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = "Обновить журнал входов",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                    if (device.recentLockEntries.isEmpty()) {
                        Text(
                            "История входов появится после синхронизации с Mi Home",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        device.recentLockEntries.take(3).forEachIndexed { idx, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(SurfaceCard)
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(AccentEmerald.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "${idx + 1}",
                                            color = AccentEmerald,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = entry.personName,
                                            color = TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = entry.methodLabel,
                                            color = TextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                                Text(
                                    text = UnifiedDevice.formatEventDateTime(entry.timestampSec),
                                    color = AccentCyan,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (!device.isOnline) {
                            Text(
                                text = "Замок работает по Bluetooth: свежие входы попадают в облако после синхронизации с Mi Home (или через Bluetooth-шлюз Xiaomi).",
                                color = TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }

        if (device.category == DeviceCategory.CAMERA) {
            Button(
                onClick = onOpenCameras,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
            ) {
                Icon(Icons.Rounded.Videocam, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Открыть видео и PTZ в UniHome", fontWeight = FontWeight.Bold)
            }
        }

        val ecos = device.linkedSources.map { it.ecosystem }.distinct().ifEmpty { listOf(device.primarySource) }
        ecos.forEach { eco ->
            OutlinedButton(
                onClick = { onOpenNativeApp(eco) },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Color(eco.accentHex).copy(alpha = 0.55f))
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = Color(eco.accentHex), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Открыть в ${eco.displayName}", color = TextPrimary)
            }
        }

        OutlinedButton(
            onClick = onHideDevice,
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.45f))
        ) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = AccentCoral, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Скрыть / удалить из UniHome", color = AccentCoral)
        }
    }
}

@Composable
private fun TvRemoteControlPanel(
    device: UnifiedDevice,
    sleepTimerRemainingSec: Long? = null,
    ugoosIp: String = "",
    ugoosRemoteName: String = "UR02 (Bluetooth)",
    ugoosRemoteNote: String? = null,
    isScanningUgoos: Boolean = false,
    isRefreshingUgoosBattery: Boolean = false,
    discoveredUgoosBoxes: List<DiscoveredUgoosBox> = emptyList(),
    onSaveUgoosIp: (String) -> Unit = {},
    onClearUgoosIp: () -> Unit = {},
    onScanUgoos: () -> Unit = {},
    onRefreshUgoosBattery: () -> Unit = {},
    onSendUgoosKey: (Int, String) -> Unit = { _, _ -> },
    onPowerExplicit: (Boolean) -> Unit,
    onTogglePower: () -> Unit,
    onSendRange: (instance: String, value: Double, relative: Boolean, label: String) -> Unit,
    onSendToggle: (instance: String, nextValue: Boolean, label: String) -> Unit,
    onSetMode: (instance: String, value: String, label: String) -> Unit,
    onPressCustomButton: (DeviceCustomButton) -> Unit,
    onSetSleepTimer: (Int) -> Unit = {},
    onCancelSleepTimer: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val volumeCap = device.rangeCapabilities.firstOrNull { it.instance == "volume" }
    val channelCap = device.rangeCapabilities.firstOrNull { it.instance == "channel" }
    val muteCap = device.toggleCapabilities.firstOrNull { it.instance == "mute" }
    val pauseCap = device.toggleCapabilities.firstOrNull { it.instance == "pause" }
    val inputCap = device.modeCapabilities.firstOrNull { it.instance == "input_source" }
    var showNumpad by remember(device.uid) { mutableStateOf(false) }
    val hasTimer = sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0L
    val isSetTopBox = remember(device.uid, device.name, device.category, ugoosIp) {
        val n = device.name.lowercase()
        val m = device.bindingFor(Ecosystem.YANDEX)?.model.orEmpty().lowercase()
        ugoosIp.isNotBlank() || (device.category == DeviceCategory.TV && (
            n.contains("приставка") || n.contains("ugoos") || n.contains("x4") || n.contains("x5") ||
                n.contains("am6") || n.contains("tox") || n.contains("android tv") ||
                n.contains("tv box") || n.contains("tvbox") || n.contains("mi box") ||
                n.contains("ми бокс") || n.contains("mitv") || n.contains("mi tv") ||
                n.contains("stick") || n.contains("shield") || n.contains("chromecast") ||
                n.contains("box") || m.contains("tv_box")
            ))
    }
    val ugoosConnected = isSetTopBox && ugoosIp.isNotBlank()
    var showUgoosSetup by remember(device.uid, ugoosIp) { mutableStateOf(isSetTopBox && ugoosIp.isBlank()) }
    var ipInput by remember(ugoosIp) { mutableStateOf(ugoosIp) }

    fun tapHaptic() {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1D243A), Color(0xFF131927))
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Remote header strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.SettingsRemote,
                        contentDescription = null,
                        tint = AccentViolet,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        if (device.bindingFor(Ecosystem.YANDEX) != null) "Пульт ДУ • Яндекс" else "Пульт ДУ • Wi-Fi",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = (if (device.bindingFor(Ecosystem.YANDEX) != null) AccentViolet else AccentCyan).copy(alpha = 0.16f)
                ) {
                    Text(
                        text = if (device.bindingFor(Ecosystem.YANDEX) != null) "ИК-пульт" else "Wi-Fi ADB",
                        color = if (device.bindingFor(Ecosystem.YANDEX) != null) AccentViolet else AccentCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // 1. Power Controls (split Включить / Выключить for Yandex IR split remotes OR any Wi-Fi ADB box)
            if (device.canToggle || ugoosConnected) {
                if (device.onOffSplit || ugoosConnected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = AccentEmerald.copy(alpha = 0.18f),
                            border = BorderStroke(1.2.dp, AccentEmerald.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .clickable {
                                    tapHaptic()
                                    onPowerExplicit(true)
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Rounded.PowerSettingsNew,
                                    contentDescription = "Включить",
                                    tint = AccentEmerald,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    "Включить",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = AccentCoral.copy(alpha = 0.18f),
                            border = BorderStroke(1.2.dp, AccentCoral.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .clickable {
                                    tapHaptic()
                                    onPowerExplicit(false)
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Rounded.PowerSettingsNew,
                                    contentDescription = "Выключить",
                                    tint = AccentCoral,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    "Выключить",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = CircleShape,
                        color = AccentCoral.copy(alpha = 0.2f),
                        border = BorderStroke(1.5.dp, AccentCoral.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .size(62.dp)
                            .clickable {
                                tapHaptic()
                                onTogglePower()
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.PowerSettingsNew,
                                contentDescription = "Питание",
                                tint = AccentCoral,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }
            }

            // 2. Quick Media Toggles (Mute / Pause) if supported
            if (muteCap != null || pauseCap != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (muteCap != null) {
                        val isMuted = muteCap.currentValue == true
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isMuted) AccentAmber.copy(alpha = 0.22f) else SurfaceElevated,
                            border = BorderStroke(1.dp, if (isMuted) AccentAmber else BorderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clickable {
                                    tapHaptic()
                                    onSendToggle("mute", !isMuted, "${device.name}: Без звука")
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Rounded.VolumeOff,
                                    contentDescription = "Без звука",
                                    tint = if (isMuted) AccentAmber else TextPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Без звука",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    if (pauseCap != null) {
                        val isPaused = pauseCap.currentValue == true
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, BorderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clickable {
                                    tapHaptic()
                                    onSendToggle("pause", !isPaused, "${device.name}: Пауза / Плей")
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = "Пауза",
                                    tint = AccentCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Пауза",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // 3. Yandex Signature Vertical Rocker Pills (Громкость + Канал)
            if (volumeCap != null || channelCap != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (volumeCap != null) {
                        RemoteVerticalRocker(
                            title = "Громкость",
                            centerIcon = Icons.Rounded.VolumeUp,
                            topIcon = Icons.Rounded.Add,
                            bottomIcon = Icons.Rounded.Remove,
                            accent = AccentCyan,
                            modifier = if (channelCap != null) Modifier.weight(1f) else Modifier.width(156.dp),
                            onTopClick = {
                                tapHaptic()
                                onSendRange("volume", 1.0, true, "${device.name}: Громкость +")
                            },
                            onBottomClick = {
                                tapHaptic()
                                onSendRange("volume", -1.0, true, "${device.name}: Громкость −")
                            }
                        )
                    }
                    if (channelCap != null) {
                        RemoteVerticalRocker(
                            title = "Канал",
                            centerIcon = Icons.Rounded.Tv,
                            topIcon = Icons.Rounded.KeyboardArrowUp,
                            bottomIcon = Icons.Rounded.KeyboardArrowDown,
                            accent = AccentViolet,
                            modifier = if (volumeCap != null) Modifier.weight(1f) else Modifier.width(156.dp),
                            onTopClick = {
                                tapHaptic()
                                onSendRange("channel", 1.0, true, "${device.name}: Канал +")
                            },
                            onBottomClick = {
                                tapHaptic()
                                onSendRange("channel", -1.0, true, "${device.name}: Канал −")
                            }
                        )
                    }
                }
            }

            // 4. Input Source Selector (Один / Два / Три / HDMI...)
            if (inputCap != null && inputCap.modes.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Input,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Источник сигнала",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        inputCap.modes.forEach { srcVal ->
                            val label = inputCap.modeNames[srcVal]
                                ?: YandexCapabilityParser.labelForInputSource(srcVal)
                            val selected = inputCap.currentValue == srcVal
                            Surface(
                                shape = RoundedCornerShape(13.dp),
                                color = if (selected) AccentViolet.copy(alpha = 0.25f) else SurfaceElevated,
                                border = BorderStroke(1.dp, if (selected) AccentViolet else BorderSubtle),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clickable {
                                        tapHaptic()
                                        onSetMode("input_source", srcVal, "Источник: $label")
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color.White else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. Channel Number Pad (1–9, 0) when channel supports random_access
            if (channelCap != null && channelCap.randomAccess) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SurfaceElevated,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showNumpad = !showNumpad }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Dialpad, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                            Text("Цифры каналов (0–9)", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                        Icon(
                            if (showNumpad) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                AnimatedVisibility(visible = showNumpad) {
                    val rows = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(0))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rows.forEach { rowNums ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                            ) {
                                rowNums.forEach { num ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = SurfaceElevated,
                                        border = BorderStroke(1.dp, BorderSubtle),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .clickable {
                                                tapHaptic()
                                                onSendRange("channel", num.toDouble(), false, "${device.name}: Канал $num")
                                            }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = "$num",
                                                color = TextPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 6. Custom Trained Yandex IR Buttons (auto-grouped into D-pad + tactile button grid)
            if (device.customButtons.isNotEmpty()) {
                val upBtn = device.customButtons.firstOrNull { it.name.lowercase() in setOf("вверх", "up", "▲") }
                val downBtn = device.customButtons.firstOrNull { it.name.lowercase() in setOf("вниз", "down", "▼") }
                val leftBtn = device.customButtons.firstOrNull { it.name.lowercase() in setOf("влево", "left", "◀") }
                val rightBtn = device.customButtons.firstOrNull { it.name.lowercase() in setOf("вправо", "right", "▶") }
                val okBtn = device.customButtons.firstOrNull { it.name.lowercase() in setOf("ok", "ок", "enter", "выбор") }
                val dpadSet = setOfNotNull(upBtn, downBtn, leftBtn, rightBtn, okBtn).map { it.instance }.toSet()

                if (dpadSet.size >= 3) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        upBtn?.let { b ->
                            RemoteRoundButton(
                                icon = Icons.Rounded.KeyboardArrowUp,
                                label = b.name,
                                onClick = { tapHaptic(); onPressCustomButton(b) }
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            leftBtn?.let { b ->
                                RemoteRoundButton(
                                    icon = Icons.Rounded.KeyboardArrowLeft,
                                    label = b.name,
                                    onClick = { tapHaptic(); onPressCustomButton(b) }
                                )
                            }
                            okBtn?.let { b ->
                                Surface(
                                    shape = CircleShape,
                                    color = AccentViolet.copy(alpha = 0.28f),
                                    border = BorderStroke(1.5.dp, AccentViolet),
                                    modifier = Modifier
                                        .size(58.dp)
                                        .clickable { tapHaptic(); onPressCustomButton(b) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("OK", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            rightBtn?.let { b ->
                                RemoteRoundButton(
                                    icon = Icons.Rounded.KeyboardArrowRight,
                                    label = b.name,
                                    onClick = { tapHaptic(); onPressCustomButton(b) }
                                )
                            }
                        }
                        downBtn?.let { b ->
                            RemoteRoundButton(
                                icon = Icons.Rounded.KeyboardArrowDown,
                                label = b.name,
                                onClick = { tapHaptic(); onPressCustomButton(b) }
                            )
                        }
                    }
                }

                val otherCustom = device.customButtons.filterNot { it.instance in dpadSet }
                if (otherCustom.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Кнопки пульта", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        otherCustom.chunked(3).forEach { rowBtns ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowBtns.forEach { btn ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = SurfaceElevated,
                                        border = BorderStroke(1.dp, BorderSubtle),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .clickable { tapHaptic(); onPressCustomButton(btn) }
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        ) {
                                            Text(
                                                text = btn.name,
                                                color = TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                                repeat(3 - rowBtns.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }

            // 7. Native Ugoos X5M LAN D-Pad & Navigation (unlocked once Ugoos IP is linked!)
            if (ugoosConnected) {
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.7f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Навигация ${device.name} (Wi-Fi)",
                        color = AccentCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        ugoosIp,
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }

                // Circular D-Pad (↑ ↓ ← → + OK)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RemoteRoundButton(
                        icon = Icons.Rounded.KeyboardArrowUp,
                        label = "Вверх",
                        onClick = { tapHaptic(); onSendUgoosKey(UgoosLanConnector.KEY_DPAD_UP, "Вверх") }
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RemoteRoundButton(
                            icon = Icons.Rounded.KeyboardArrowLeft,
                            label = "Влево",
                            onClick = { tapHaptic(); onSendUgoosKey(UgoosLanConnector.KEY_DPAD_LEFT, "Влево") }
                        )
                        Surface(
                            shape = CircleShape,
                            color = AccentCyan.copy(alpha = 0.24f),
                            border = BorderStroke(1.5.dp, AccentCyan),
                            modifier = Modifier
                                .size(62.dp)
                                .clickable {
                                    tapHaptic()
                                    onSendUgoosKey(UgoosLanConnector.KEY_DPAD_CENTER, "OK")
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("OK", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        RemoteRoundButton(
                            icon = Icons.Rounded.KeyboardArrowRight,
                            label = "Вправо",
                            onClick = { tapHaptic(); onSendUgoosKey(UgoosLanConnector.KEY_DPAD_RIGHT, "Вправо") }
                        )
                    }
                    RemoteRoundButton(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        label = "Вниз",
                        onClick = { tapHaptic(); onSendUgoosKey(UgoosLanConnector.KEY_DPAD_DOWN, "Вниз") }
                    )
                }

                // Android TV Nav Row: Назад | Домой | Меню
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val navItems = listOf(
                        Triple(Icons.Rounded.Undo, "Назад", UgoosLanConnector.KEY_BACK),
                        Triple(Icons.Rounded.Home, "Домой", UgoosLanConnector.KEY_HOME),
                        Triple(Icons.Rounded.Menu, "Меню", UgoosLanConnector.KEY_MENU)
                    )
                    navItems.forEach { (ico, lbl, code) ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, BorderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clickable { tapHaptic(); onSendUgoosKey(code, lbl) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(ico, contentDescription = lbl, tint = TextPrimary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(lbl, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Quick Media Row: Play/Pause | Без звука
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable {
                                tapHaptic()
                                onSendUgoosKey(UgoosLanConnector.KEY_MEDIA_PLAY_PAUSE, "Play/Pause")
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Play / Pause", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable {
                                tapHaptic()
                                onSendUgoosKey(UgoosLanConnector.KEY_MUTE, "Без звука")
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.VolumeOff, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Без звука", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Volume Control Row: Громкость − | Громкость +
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable {
                                tapHaptic()
                                onSendUgoosKey(UgoosLanConnector.KEY_VOLUME_DOWN, "Громкость −")
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.VolumeDown, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Громкость −", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable {
                                tapHaptic()
                                onSendUgoosKey(UgoosLanConnector.KEY_VOLUME_UP, "Громкость +")
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Громкость +", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    // Remote Control Battery Status Card (Ugoos X5M UR02 Bluetooth Remote via LAN ADB + cloud fallback)
    val remoteBatt = device.battery
    val battColor = when {
        remoteBatt == null -> TextSecondary
        remoteBatt < 20 -> AccentCoral
        remoteBatt < 50 -> AccentAmber
        else -> AccentEmerald
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceElevated,
        border = BorderStroke(
            1.dp,
            if (remoteBatt != null) battColor.copy(alpha = 0.5f) else AccentCyan.copy(alpha = 0.35f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        when {
                            remoteBatt == null -> Icons.AutoMirrored.Rounded.BatteryUnknown
                            remoteBatt < 20 -> Icons.Rounded.BatteryAlert
                            remoteBatt < 50 -> Icons.Rounded.Battery3Bar
                            else -> Icons.Rounded.BatteryFull
                        },
                        contentDescription = "Заряд пульта ДУ",
                        tint = battColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = if (isSetTopBox) "Заряд пульта $ugoosRemoteName" else "Заряд пульта ДУ",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isSetTopBox && ugoosIp.isNotBlank()) {
                            val upd = device.formatLastUpdated()
                            Text(
                                text = if (upd != null) "${device.name} ($ugoosIp) • $upd" else "${device.name} ($ugoosIp)",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (remoteBatt != null) "$remoteBatt%" else if (ugoosConnected) "Нет данных" else "Не подкл.",
                        color = if (remoteBatt != null) battColor else AccentAmber,
                        fontSize = if (remoteBatt != null) 17.sp else 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isSetTopBox && ugoosIp.isNotBlank()) {
                        if (isRefreshingUgoosBattery) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = AccentCyan
                            )
                        } else {
                            IconButton(
                                onClick = { tapHaptic(); onRefreshUgoosBattery() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = "Обновить заряд пульта",
                                    tint = AccentCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    if (isSetTopBox) {
                        IconButton(
                            onClick = { showUgoosSetup = !showUgoosSetup },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Settings,
                                contentDescription = "Настроить IP Ugoos X5M",
                                tint = TextSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }

            if (remoteBatt != null) {
                LinearProgressIndicator(
                    progress = { (remoteBatt / 100f).coerceIn(0f, 1f) },
                    color = battColor,
                    trackColor = SurfaceCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
            }

            if (isSetTopBox && !ugoosRemoteNote.isNullOrBlank()) {
                Text(
                    text = ugoosRemoteNote,
                    color = AccentAmber,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            } else if (!isSetTopBox && remoteBatt == null) {
                Text(
                    text = "Телевизор управляется по ИК — заряд батареек физического пульта не передаётся.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }

            // Ugoos X5M LAN ADB setup & auto-discovery panel
            if (isSetTopBox && showUgoosSetup) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Подключение «${device.name}» по Wi-Fi (заряд BT-пульта + полный D-pad)",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "На приставке «${device.name}»: Настройки → Настройки Ugoos → Отладка → включите «ADB по сети» (порт 5555). При первом подключении нажмите «Разрешить всегда» на экране ТВ.",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )

                        Button(
                            onClick = { tapHaptic(); onScanUgoos() },
                            enabled = !isScanningUgoos,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AccentCyan,
                                contentColor = Color(0xFF04131E)
                            )
                        ) {
                            if (isScanningUgoos) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF04131E)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Ищу Ugoos X5M в Wi-Fi...", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            } else {
                                Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Найти приставку в домашней сети", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        if (discoveredUgoosBoxes.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                discoveredUgoosBoxes.forEach { box ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = SurfaceElevated,
                                        border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.55f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                ipInput = box.ip
                                                onSaveUgoosIp(box.ip)
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(box.model, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            Text(box.ip, color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = ipInput,
                                onValueChange = { ipInput = it },
                                label = { Text("IP приставки (напр. 192.168.1.50)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = {
                                    tapHaptic()
                                    onSaveUgoosIp(ipInput)
                                },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = AccentViolet,
                                    contentColor = Color.White
                                )
                            ) {
                                Text("OK", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (ugoosIp.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    ipInput = ""
                                    onClearUgoosIp()
                                },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Отвязать IP", color = AccentCoral, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    // Persistent Shutoff Timer Card (works in background via AlarmManager -> sends Power OFF)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, AccentViolet.copy(alpha = if (hasTimer) 0.65f else 0.35f)),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        Icons.Rounded.Bedtime,
                        contentDescription = null,
                        tint = AccentViolet,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        "Таймер отключения",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (hasTimer) {
                    Text(
                        text = formatTimerCountdown(sleepTimerRemainingSec!!),
                        color = AccentCyan,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Text("Выключить «${device.name}» через:", color = TextSecondary, fontSize = 12.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(listOf(15, 30, 45, 60, 90, 120)) { mins ->
                    FilledTonalButton(
                        onClick = {
                            tapHaptic()
                            onSetSleepTimer(mins)
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SurfaceCard,
                            contentColor = AccentViolet
                        )
                    ) {
                        Text(
                            text = if (mins >= 60 && mins % 60 == 0) "${mins / 60} ч" else "$mins мин",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (hasTimer) {
                OutlinedButton(
                    onClick = {
                        tapHaptic()
                        onCancelSleepTimer()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.55f))
                ) {
                    Icon(Icons.Rounded.TimerOff, contentDescription = null, tint = AccentCoral, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Отменить таймер (${formatTimerCountdown(sleepTimerRemainingSec!!)})",
                        color = AccentCoral,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun RemoteVerticalRocker(
    title: String,
    centerIcon: ImageVector,
    topIcon: ImageVector,
    bottomIcon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onTopClick: () -> Unit,
    onBottomClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = modifier.height(176.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clickable(onClick = onTopClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    topIcon,
                    contentDescription = "$title +",
                    tint = TextPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(vertical = 2.dp)
            ) {
                Icon(
                    centerIcon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = title,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clickable(onClick = onBottomClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    bottomIcon,
                    contentDescription = "$title −",
                    tint = TextPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
    }
}

@Composable
private fun RemoteRoundButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = SurfaceElevated,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = TextPrimary, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun AcSettingsControlPanel(
    device: UnifiedDevice,
    onTogglePower: () -> Unit,
    onSetTemp: (Double) -> Unit,
    onSetMode: (instance: String, value: String, label: String) -> Unit,
    onSendToggle: (instance: String, nextValue: Boolean, label: String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isOn = device.isOn == true
    val thermostatCap = device.modeCapabilities.firstOrNull { it.instance == "thermostat" }
    val fanCap = device.modeCapabilities.firstOrNull { it.instance == "fan_speed" }
    val swingCap = device.modeCapabilities.firstOrNull { it.instance == "swing" }
    val extraModes = device.modeCapabilities.filterNot {
        it.instance in setOf("thermostat", "fan_speed", "swing")
    }

    val currentMode = thermostatCap?.currentValue ?: "cool"
    val modeAccent = acModeColor(currentMode)
    val activeAccent = if (isOn) modeAccent else TextSecondary

    val minT = device.minTemp.coerceAtMost(device.maxTemp - 1.0)
    val maxT = device.maxTemp.coerceAtLeast(minT + 1.0)
    val curTemp = (device.targetTemperature ?: 22.0).coerceIn(minT, maxT)
    var sliderVal by remember(device.uid, curTemp) { mutableStateOf(curTemp.toFloat()) }

    fun tapHaptic() {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Hero Temperature Card (Yandex Smart Home AC style)
        val heroBg = if (isOn) {
            Brush.verticalGradient(
                listOf(modeAccent.copy(alpha = 0.22f), Color(0xFF131B2A))
            )
        } else {
            Brush.verticalGradient(
                listOf(SurfaceElevated, SurfaceElevated)
            )
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Transparent,
            border = BorderStroke(1.2.dp, if (isOn) modeAccent.copy(alpha = 0.55f) else BorderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(heroBg)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val modeText = thermostatCap?.modeNames?.get(currentMode)
                        ?: YandexCapabilityParser.labelForThermostatMode(currentMode)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            acModeIcon(currentMode),
                            contentDescription = null,
                            tint = activeAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (isOn) modeText else "$modeText • Выключен",
                            color = if (isOn) modeAccent else TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isOn) modeAccent else SurfaceCard,
                        border = BorderStroke(1.dp, if (isOn) modeAccent else BorderSubtle),
                        modifier = Modifier.clickable {
                            tapHaptic()
                            onTogglePower()
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.PowerSettingsNew,
                                contentDescription = "Питание",
                                tint = if (isOn) Color(0xFF04131E) else TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (isOn) "Включён" else "Выключен",
                                color = if (isOn) Color(0xFF04131E) else TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                if (device.canSetTemp) {
                    // Big − [ 20°C ] + row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = SurfaceCard,
                            border = BorderStroke(1.2.dp, activeAccent.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(56.dp)
                                .clickable {
                                    val next = (sliderVal.roundToInt() - 1).toDouble().coerceIn(minT, maxT)
                                    sliderVal = next.toFloat()
                                    tapHaptic()
                                    onSetTemp(next)
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Remove,
                                    contentDescription = "Понизить температуру",
                                    tint = activeAccent,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "${sliderVal.roundToInt()}°C",
                                color = TextPrimary,
                                fontSize = 42.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Диапазон ${minT.toInt()}°–${maxT.toInt()}°C",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = SurfaceCard,
                            border = BorderStroke(1.2.dp, activeAccent.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(56.dp)
                                .clickable {
                                    val next = (sliderVal.roundToInt() + 1).toDouble().coerceIn(minT, maxT)
                                    sliderVal = next.toFloat()
                                    tapHaptic()
                                    onSetTemp(next)
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = "Повысить температуру",
                                    tint = activeAccent,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }

                    // Smooth temperature slider (commits on release)
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Slider(
                            value = sliderVal,
                            onValueChange = { sliderVal = it },
                            onValueChangeFinished = {
                                val target = sliderVal.roundToInt().toDouble().coerceIn(minT, maxT)
                                sliderVal = target.toFloat()
                                tapHaptic()
                                onSetTemp(target)
                            },
                            valueRange = minT.toFloat()..maxT.toFloat(),
                            steps = ((maxT - minT).toInt() - 1).coerceAtLeast(0),
                            colors = SliderDefaults.colors(
                                thumbColor = if (isOn) modeAccent else AccentCyan,
                                activeTrackColor = if (isOn) modeAccent else AccentCyan,
                                inactiveTrackColor = SurfaceCard
                            )
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("${minT.toInt()}°", color = TextSecondary, fontSize = 11.sp)
                            Text("${((minT + maxT) / 2.0).toInt()}°", color = TextSecondary, fontSize = 11.sp)
                            Text("${maxT.toInt()}°", color = TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // 2. Operating Mode Grid (Режим работы: Авто, Охлаждение, Нагрев, Осушение, Вентиляция)
        if (thermostatCap != null && thermostatCap.modes.isNotEmpty()) {
            val order = listOf("auto", "cool", "heat", "dry", "fan_only", "wind", "eco")
            val sortedModes = thermostatCap.modes.sortedBy { m ->
                val idx = order.indexOf(m.lowercase())
                if (idx >= 0) idx else 100
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Режим работы",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    sortedModes.chunked(3).forEach { rowModes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowModes.forEach { m ->
                                val selected = thermostatCap.currentValue.equals(m, ignoreCase = true)
                                val mColor = acModeColor(m)
                                val label = thermostatCap.modeNames[m]
                                    ?: YandexCapabilityParser.labelForThermostatMode(m)
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) mColor.copy(alpha = 0.22f) else SurfaceCard,
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) mColor else BorderSubtle
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            tapHaptic()
                                            onSetMode("thermostat", m, label)
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(vertical = 11.dp, horizontal = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            acModeIcon(m),
                                            contentDescription = label,
                                            tint = if (selected) mColor else TextSecondary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Text(
                                            text = label,
                                            color = if (selected) Color.White else TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Fan Speed Selector (Скорость вентилятора: Авто, Низкая, Средняя, Высокая)
        if (fanCap != null && fanCap.modes.isNotEmpty()) {
            val fanOrder = listOf("auto", "quiet", "min", "low", "medium", "normal", "high", "max", "turbo")
            val sortedFan = fanCap.modes.sortedBy { s ->
                val idx = fanOrder.indexOf(s.lowercase())
                if (idx >= 0) idx else 100
            }
            AcModeChipSection(
                title = "Скорость вентилятора",
                icon = Icons.Rounded.Air,
                modes = sortedFan,
                currentValue = fanCap.currentValue,
                accent = AccentCyan,
                labelFor = { v -> fanCap.modeNames[v] ?: YandexCapabilityParser.labelForFanSpeed(v) },
                onSelect = { v, lbl ->
                    tapHaptic()
                    onSetMode("fan_speed", v, "Вентилятор: $lbl")
                }
            )
        }

        // 4. Airflow Direction / Swing (Направление воздуха)
        if (swingCap != null && swingCap.modes.isNotEmpty()) {
            AcModeChipSection(
                title = "Направление воздуха",
                icon = Icons.Rounded.SwapVert,
                modes = swingCap.modes,
                currentValue = swingCap.currentValue,
                accent = AccentViolet,
                labelFor = { v -> swingCap.modeNames[v] ?: YandexCapabilityParser.labelForSwing(v) },
                onSelect = { v, lbl ->
                    tapHaptic()
                    onSetMode("swing", v, "Поток: $lbl")
                }
            )
        }

        // 5. Any extra Yandex AC mode capabilities
        extraModes.forEach { cap ->
            if (cap.modes.isNotEmpty()) {
                AcModeChipSection(
                    title = cap.instance.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    icon = Icons.Rounded.Tune,
                    modes = cap.modes,
                    currentValue = cap.currentValue,
                    accent = AccentCyan,
                    labelFor = { v -> cap.modeNames[v] ?: v.replaceFirstChar { it.uppercase() } },
                    onSelect = { v, lbl ->
                        tapHaptic()
                        onSetMode(cap.instance, v, lbl)
                    }
                )
            }
        }

        // 6. Extra AC toggles (backlight, ionization, oscillation, etc.) if present
        if (device.toggleCapabilities.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Дополнительно", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    device.toggleCapabilities.forEach { tog ->
                        val checked = tog.currentValue == true
                        val lbl = YandexCapabilityParser.labelForToggle(tog.instance)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    tapHaptic()
                                    onSendToggle(tog.instance, !checked, "${device.name}: $lbl")
                                }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(lbl, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Switch(
                                checked = checked,
                                onCheckedChange = { next ->
                                    tapHaptic()
                                    onSendToggle(tog.instance, next, "${device.name}: $lbl")
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AcModeChipSection(
    title: String,
    icon: ImageVector,
    modes: List<String>,
    currentValue: String?,
    accent: Color,
    labelFor: (String) -> String,
    onSelect: (value: String, label: String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
                Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            val perRow = if (modes.size <= 4) modes.size.coerceAtLeast(1) else 3
            modes.chunked(perRow).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { v ->
                        val selected = currentValue.equals(v, ignoreCase = true)
                        val label = labelFor(v)
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = if (selected) accent.copy(alpha = 0.24f) else SurfaceCard,
                            border = BorderStroke(
                                width = if (selected) 1.4.dp else 1.dp,
                                color = if (selected) accent else BorderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clickable { onSelect(v, label) }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) Color.White else TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun acModeColor(mode: String): Color = when (mode.lowercase()) {
    "cool" -> AccentCyan
    "heat" -> Color(0xFFF97316)
    "dry" -> AccentViolet
    "fan_only", "wind" -> AccentEmerald
    "eco" -> AccentEmerald
    "auto" -> Color(0xFF60A5FA)
    else -> AccentCyan
}

private fun acModeIcon(mode: String): ImageVector = when (mode.lowercase()) {
    "cool" -> Icons.Rounded.AcUnit
    "heat" -> Icons.Rounded.WbSunny
    "dry" -> Icons.Rounded.WaterDrop
    "fan_only", "wind" -> Icons.Rounded.Air
    "eco" -> Icons.Rounded.Eco
    "auto" -> Icons.Rounded.AutoAwesome
    else -> Icons.Rounded.Tune
}

private val speakerCoverArtCache = LruCache<String, ImageBitmap>(24)
private val speakerCoverHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
        .build()
}

@Composable
private fun CoverArtImage(
    url: String,
    modifier: Modifier = Modifier,
    fallbackIcon: ImageVector = Icons.Rounded.MusicNote,
    fallbackTint: Color = AccentViolet
) {
    var bitmap by remember(url) { mutableStateOf(if (url.isNotBlank()) speakerCoverArtCache.get(url) else null) }

    LaunchedEffect(url) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url).get().build()
                speakerCoverHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body?.bytes() ?: return@use null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            }.getOrNull()
        }
        if (loaded != null) {
            speakerCoverArtCache.put(url, loaded)
            bitmap = loaded
        }
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = "Обложка",
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(
                Brush.linearGradient(
                    listOf(fallbackTint.copy(alpha = 0.28f), Color(0xFF151E33))
                )
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                fallbackIcon,
                contentDescription = null,
                tint = fallbackTint,
                modifier = Modifier.size(30.dp)
            )
        }
    }
}

private fun formatTrackSeconds(sec: Double): String {
    val total = sec.roundToInt().coerceAtLeast(0)
    val mins = total / 60
    val rem = total % 60
    return String.format(java.util.Locale.US, "%d:%02d", mins, rem)
}

@Composable
private fun SpeakerMediaPlayerPanel(
    device: UnifiedDevice,
    onMediaAction: (String) -> Unit,
    onSetVolume: (Int) -> Unit,
    onQuickPhrase: (phrase: String, toast: String) -> Unit,
    onRefresh: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val pb = device.speakerPlayback
    val isPlaying = pb?.isPlaying ?: (device.isOn == true)
    val aliceState = pb?.aliceState.orEmpty()
    val trackTitle = pb?.trackTitle.orEmpty()
    val artistName = pb?.artistName.orEmpty()
    val coverUrl = pb?.coverUrl.orEmpty()
    val durationSec = pb?.durationSec ?: 0.0
    val baseProgressSec = pb?.progressSec ?: 0.0
    val entityTitle = pb?.entityTitle.orEmpty()

    var liveElapsedExtra by remember(pb?.updatedAtMs, isPlaying) { mutableStateOf(0.0) }
    LaunchedEffect(pb?.updatedAtMs, isPlaying, durationSec) {
        liveElapsedExtra = 0.0
        if (!isPlaying || durationSec <= 0.0) return@LaunchedEffect
        val startMs = System.currentTimeMillis()
        while (true) {
            delay(1_000L)
            liveElapsedExtra = (System.currentTimeMillis() - startMs) / 1000.0
        }
    }
    val shownProgress = if (durationSec > 0.0) {
        (baseProgressSec + liveElapsedExtra).coerceIn(0.0, durationSec)
    } else 0.0

    val initialVolLevel = ((pb?.volume ?: 0.5) * 10.0).roundToInt().coerceIn(0, 10)
    var sliderVol by remember(device.uid, pb?.volume) { mutableStateOf(initialVolLevel.toFloat()) }

    fun tapHaptic() {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val stateBadgeText = when {
        isPlaying -> "Сейчас играет"
        aliceState.equals("SPEAKING", ignoreCase = true) -> "Алиса говорит"
        aliceState.equals("LISTENING", ignoreCase = true) -> "Алиса слушает"
        trackTitle.isNotBlank() -> "На паузе"
        else -> "Ожидает"
    }
    val stateBadgeColor = when {
        isPlaying -> AccentAmber
        aliceState.equals("SPEAKING", true) || aliceState.equals("LISTENING", true) -> AccentViolet
        trackTitle.isNotBlank() -> AccentCyan
        else -> TextSecondary
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Now Playing + Transport + Volume Card
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Transparent,
            border = BorderStroke(
                1.2.dp,
                if (isPlaying) AccentAmber.copy(alpha = 0.65f) else AccentViolet.copy(alpha = 0.4f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(
                    if (isPlaying) {
                        Brush.verticalGradient(listOf(Color(0xFF332714), Color(0xFF151C2C)))
                    } else {
                        Brush.verticalGradient(listOf(Color(0xFF1F1D36), Color(0xFF131A29)))
                    }
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Status header row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(stateBadgeColor)
                        )
                        Text(
                            text = stateBadgeText,
                            color = stateBadgeColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (entityTitle.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = SurfaceCard.copy(alpha = 0.8f)
                            ) {
                                Text(
                                    text = entityTitle,
                                    color = TextSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            tapHaptic()
                            onRefresh()
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Обновить состояние",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Cover art + Track title + Artist subtitle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CoverArtImage(
                        url = coverUrl,
                        fallbackIcon = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                        fallbackTint = if (isPlaying) AccentAmber else AccentViolet,
                        modifier = Modifier
                            .size(76.dp)
                            .clip(RoundedCornerShape(16.dp))
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = trackTitle.ifBlank {
                                if (isPlaying) "Воспроизведение" else "Сейчас ничего не играет"
                            },
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = artistName.ifBlank {
                                if (isPlaying) device.name else "Нажмите Play, чтобы включить музыку"
                            },
                            color = if (artistName.isNotBlank()) AccentCyan else TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (artistName.isNotBlank()) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Track progress bar (when duration is reported)
                if (durationSec > 0.0) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { (shownProgress / durationSec).toFloat().coerceIn(0f, 1f) },
                            color = if (isPlaying) AccentAmber else AccentViolet,
                            trackColor = SurfaceCard,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatTrackSeconds(shownProgress), color = TextSecondary, fontSize = 11.sp)
                            Text(formatTrackSeconds(durationSec), color = TextSecondary, fontSize = 11.sp)
                        }
                    }
                }

                // Transport buttons: Prev | Play | Pause | Next
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier
                            .size(48.dp)
                            .clickable {
                                tapHaptic()
                                onMediaAction("prev")
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.SkipPrevious,
                                contentDescription = "Предыдущий трек",
                                tint = TextPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    // Explicit Play button
                    Surface(
                        shape = CircleShape,
                        color = if (!isPlaying) AccentEmerald else SurfaceElevated,
                        border = BorderStroke(
                            width = 1.4.dp,
                            color = if (!isPlaying) AccentEmerald else AccentEmerald.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .size(56.dp)
                            .clickable {
                                tapHaptic()
                                onMediaAction("play")
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = "Воспроизвести",
                                tint = if (!isPlaying) Color(0xFF041C13) else AccentEmerald,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    // Explicit Pause button
                    Surface(
                        shape = CircleShape,
                        color = if (isPlaying) AccentAmber else SurfaceElevated,
                        border = BorderStroke(
                            width = 1.4.dp,
                            color = if (isPlaying) AccentAmber else AccentCoral.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .size(56.dp)
                            .clickable {
                                tapHaptic()
                                onMediaAction("pause")
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Pause,
                                contentDescription = "Пауза",
                                tint = if (isPlaying) Color(0xFF1F1402) else AccentCoral,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier
                            .size(48.dp)
                            .clickable {
                                tapHaptic()
                                onMediaAction("next")
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.SkipNext,
                                contentDescription = "Следующий трек",
                                tint = TextPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }

                // Volume Control (0..10) with − / Slider / +
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = AccentCyan,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                "Громкость",
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "${sliderVol.roundToInt()} / 10",
                            color = AccentCyan,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = SurfaceCard,
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .size(40.dp)
                                .clickable {
                                    val next = (sliderVol.roundToInt() - 1).coerceIn(0, 10)
                                    sliderVol = next.toFloat()
                                    tapHaptic()
                                    onSetVolume(next)
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Remove, contentDescription = "Тише", tint = AccentCyan, modifier = Modifier.size(20.dp))
                            }
                        }

                        Slider(
                            value = sliderVol,
                            onValueChange = { sliderVol = it },
                            onValueChangeFinished = {
                                val next = sliderVol.roundToInt().coerceIn(0, 10)
                                sliderVol = next.toFloat()
                                tapHaptic()
                                onSetVolume(next)
                            },
                            valueRange = 0f..10f,
                            steps = 9,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = AccentCyan,
                                activeTrackColor = AccentCyan,
                                inactiveTrackColor = SurfaceCard
                            )
                        )

                        Surface(
                            shape = CircleShape,
                            color = SurfaceCard,
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .size(40.dp)
                                .clickable {
                                    val next = (sliderVol.roundToInt() + 1).coerceIn(0, 10)
                                    sliderVol = next.toFloat()
                                    tapHaptic()
                                    onSetVolume(next)
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Add, contentDescription = "Громче", tint = AccentCyan, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }

        // 2. Live Artist Card («Исполнитель сейчас») whenever an artist is playing/loaded
        if (artistName.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CoverArtImage(
                            url = coverUrl,
                            fallbackIcon = Icons.Rounded.Person,
                            fallbackTint = AccentViolet,
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "ИСПОЛНИТЕЛЬ СЕЙЧАС",
                                color = AccentViolet,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = artistName,
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (trackTitle.isNotBlank()) {
                                Text(
                                    text = "Звучит: $trackTitle",
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = AccentCoral.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, AccentCoral.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(40.dp)
                                .clickable {
                                    tapHaptic()
                                    onQuickPhrase("лайк", "❤️ Лайк поставлен для «$trackTitle»")
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.FavoriteBorder,
                                    contentDescription = "Поставить лайк",
                                    tint = AccentCoral,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = AccentViolet.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clickable {
                                    tapHaptic()
                                    onQuickPhrase(
                                        "включи $artistName",
                                        "🎵 Включаю треки $artistName"
                                    )
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Ещё треки",
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = AccentCyan.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clickable {
                                    tapHaptic()
                                    onQuickPhrase(
                                        "включи похожее на $artistName",
                                        "✨ Включаю похожее на $artistName"
                                    )
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Похожее",
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NewRoomDialog(
    initialHome: HomeLocation,
    availableHomes: List<HomeLocation>,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (HomeLocation, String) -> Unit
) {
    val homes = availableHomes.ifEmpty { listOf(HomeLocation.DEFAULT) }
    var selectedHome by remember { mutableStateOf(if (initialHome == HomeLocation.ALL) homes.first() else initialHome) }
    var roomName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = { Text(title, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Выберите дом:", color = TextSecondary, fontSize = 12.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(homes) { h ->
                        FilterChip(
                            selected = selectedHome == h,
                            onClick = { selectedHome = h },
                            label = { Text(h.displayName, fontSize = 11.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = roomName,
                    onValueChange = { roomName = it },
                    label = { Text("Название комнаты (например Веранда)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (roomName.isNotBlank()) onConfirm(selectedHome, roomName.trim()) },
                enabled = roomName.isNotBlank()
            ) {
                Text("Создать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun SpeakerSleepTimerDialog(
    speaker: UnifiedDevice,
    remainingSec: Long?,
    onDismiss: () -> Unit,
    onSelectMinutes: (Int) -> Unit,
    onCancelTimer: () -> Unit
) {
    var sliderMinutes by remember { mutableFloatStateOf(30f) }
    val hasActive = remainingSec != null && remainingSec > 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        icon = { Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(30.dp)) },
        title = {
            Text(
                "Таймер отключения • ${speaker.name}",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (hasActive) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AccentViolet.copy(alpha = 0.2f),
                        border = BorderStroke(1.dp, AccentViolet.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Активный таймер:", color = TextPrimary, fontSize = 12.sp)
                            Text(
                                formatTimerCountdown(remainingSec!!),
                                color = AccentCyan,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Text("Быстрый выбор:", color = TextSecondary, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10, 15, 30, 45, 60).forEach { mins ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (sliderMinutes.toInt() == mins) AccentViolet else SurfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onSelectMinutes(mins) }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                Text(
                                    "${mins}м",
                                    color = if (sliderMinutes.toInt() == mins) Color.White else TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Своё время:", color = TextSecondary, fontSize = 12.sp)
                    Text("${sliderMinutes.toInt()} мин", color = AccentCyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = sliderMinutes,
                    onValueChange = { sliderMinutes = it },
                    valueRange = 5f..120f,
                    steps = 22
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSelectMinutes(sliderMinutes.toInt()) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentViolet, contentColor = Color.White)
            ) {
                Text("Поставить (${sliderMinutes.toInt()} мин)", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            if (hasActive) {
                TextButton(onClick = onCancelTimer) {
                    Text("Сбросить", color = AccentCoral, fontWeight = FontWeight.Bold)
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text("Отмена", color = TextSecondary)
                }
            }
        }
    )
}

private fun formatTimerCountdown(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val h = safe / 3600L
    val m = (safe % 3600L) / 60L
    val s = safe % 60L
    return if (h > 0L) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d", m, s)
    }
}

private fun activeAccentForCategory(category: DeviceCategory): Color = when (category) {
    DeviceCategory.LIGHT, DeviceCategory.HUB, DeviceCategory.SPEAKER -> AccentAmber
    DeviceCategory.WATER_HEATER -> Color(0xFFF97316)
    DeviceCategory.CLIMATE_AC -> AccentCyan
    DeviceCategory.SOCKET, DeviceCategory.BREAKER, DeviceCategory.VACUUM -> AccentEmerald
    else -> AccentCyan
}

@Composable
private fun TemperatureChartDialog(
    chartState: TemperatureChartState,
    device: UnifiedDevice?,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val nowMs = remember(chartState.points, chartState.isLoading) { System.currentTimeMillis() }
    val startOfDayMs = remember(nowMs) { TemperatureHistoryLogic.startOfTodayMs(nowMs) }
    val points = chartState.points
    val currentTemp = device?.temperature ?: points.lastOrNull()?.tempC
    val minTemp = points.minOfOrNull { it.tempC } ?: currentTemp
    val maxTemp = points.maxOfOrNull { it.tempC } ?: currentTemp
    var selectedPoint by remember(points) { mutableStateOf<TemperaturePoint?>(null) }

    val timeFmt = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()) }
    val dateFmt = remember { java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = SurfaceCard,
            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(AccentCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Thermostat, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(22.dp))
                        }
                        Column {
                            Text(
                                text = "Температура • ${chartState.deviceName}",
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "За сегодня с 00:00 (${dateFmt.format(java.util.Date(nowMs))})",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = TextSecondary)
                    }
                }

                // Min / Current / Max KPI Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TempMetricChip(
                        label = "Мин",
                        value = minTemp?.let { String.format(java.util.Locale.US, "%.1f°C", it) } ?: "—",
                        accent = Color(0xFF38BDF8),
                        modifier = Modifier.weight(1f)
                    )
                    TempMetricChip(
                        label = if (device?.humidity != null) "Сейчас • ${device.humidity.toInt()}%" else "Сейчас",
                        value = currentTemp?.let { String.format(java.util.Locale.US, "%.1f°C", it) } ?: "—",
                        accent = if ((currentTemp ?: 10.0) <= 2.0) Color(0xFF38BDF8) else AccentAmber,
                        modifier = Modifier.weight(1.25f)
                    )
                    TempMetricChip(
                        label = "Макс",
                        value = maxTemp?.let { String.format(java.util.Locale.US, "%.1f°C", it) } ?: "—",
                        accent = AccentCoral,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Selected point readout or loading badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedPoint?.let { pt ->
                            "Выбрано: ${timeFmt.format(java.util.Date(pt.timestampMs))}  •  ${String.format(java.util.Locale.US, "%.1f°C", pt.tempC)}"
                        } ?: chartState.sourceLabel.ifBlank { "Сегодня с 00:00" },
                        color = if (selectedPoint != null) AccentCyan else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selectedPoint != null) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (chartState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = AccentCyan
                        )
                    }
                }

                // Interactive Temperature Line + Area Chart (00:00 -> now)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF0A1220),
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
                        val rawMin = (minTemp ?: 0.0)
                        val rawMax = (maxTemp ?: 1.0)
                        val pad = ((rawMax - rawMin) * 0.25).coerceAtLeast(1.0)
                        val yMin = kotlin.math.floor((rawMin - pad) * 2.0) / 2.0
                        val yMax = kotlin.math.ceil((rawMax + pad) * 2.0) / 2.0
                        val ySpan = (yMax - yMin).coerceAtLeast(1.0)
                        val xSpan = (nowMs - startOfDayMs).coerceAtLeast(3_600_000L).toFloat()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(190.dp)
                        ) {
                            // Y-Axis labels column
                            Column(
                                modifier = Modifier
                                    .width(40.dp)
                                    .fillMaxHeight()
                                    .padding(end = 4.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                                horizontalAlignment = Alignment.End
                            ) {
                                val yMid = (yMax + yMin) / 2.0
                                Text(String.format(java.util.Locale.US, "%.1f°", yMax), color = TextSecondary, fontSize = 10.sp)
                                Text(String.format(java.util.Locale.US, "%.1f°", yMid), color = TextSecondary, fontSize = 10.sp)
                                Text(String.format(java.util.Locale.US, "%.1f°", yMin), color = TextSecondary, fontSize = 10.sp)
                            }

                            // Canvas Plot Area
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .pointerInput(points, startOfDayMs, nowMs) {
                                        detectTapGestures { offset ->
                                            if (points.isNotEmpty() && size.width > 0) {
                                                val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                                val targetTs = startOfDayMs + (frac * xSpan).toLong()
                                                selectedPoint = points.minByOrNull { kotlin.math.abs(it.timestampMs - targetTs) }
                                            }
                                        }
                                    }
                                    .pointerInput(points, startOfDayMs, nowMs) {
                                        detectHorizontalDragGestures { change, _ ->
                                            if (points.isNotEmpty() && size.width > 0) {
                                                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                                val targetTs = startOfDayMs + (frac * xSpan).toLong()
                                                selectedPoint = points.minByOrNull { kotlin.math.abs(it.timestampMs - targetTs) }
                                            }
                                        }
                                    }
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val w = size.width
                                    val h = size.height
                                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                                    // Horizontal grid lines (top, middle, bottom) + subtle vertical time grid lines
                                    listOf(0f, 0.5f, 1f).forEach { f ->
                                        val y = h * f
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.08f),
                                            start = Offset(0f, y),
                                            end = Offset(w, y),
                                            strokeWidth = 1.dp.toPx(),
                                            pathEffect = dash
                                        )
                                    }
                                    listOf(1f / 3f, 2f / 3f).forEach { f ->
                                        val x = w * f
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.05f),
                                            start = Offset(x, 0f),
                                            end = Offset(x, h),
                                            strokeWidth = 1.dp.toPx(),
                                            pathEffect = dash
                                        )
                                    }

                                    // Freezing 0°C highlight line if within range
                                    if (0.0 in yMin..yMax) {
                                        val zeroY = h - (((0.0 - yMin) / ySpan).toFloat() * h)
                                        drawLine(
                                            color = Color(0xFF38BDF8).copy(alpha = 0.45f),
                                            start = Offset(0f, zeroY),
                                            end = Offset(w, zeroY),
                                            strokeWidth = 1.2.dp.toPx(),
                                            pathEffect = dash
                                        )
                                    }

                                    if (points.isNotEmpty()) {
                                        val coords = points.map { pt ->
                                            val x = (((pt.timestampMs - startOfDayMs).coerceAtLeast(0L).toFloat() / xSpan) * w)
                                                .coerceIn(0f, w)
                                            val y = (h - (((pt.tempC - yMin) / ySpan).toFloat() * h))
                                                .coerceIn(6f, h - 6f)
                                            Offset(x, y)
                                        }

                                        if (coords.size >= 2) {
                                            val curvePath = buildSmoothCurvePath(coords, minY = 4f, maxY = h - 4f)
                                            val fillPath = Path().apply {
                                                addPath(curvePath)
                                                lineTo(coords.last().x, h)
                                                lineTo(coords.first().x, h)
                                                close()
                                            }
                                            drawPath(
                                                path = fillPath,
                                                brush = Brush.verticalGradient(
                                                    colors = listOf(
                                                        AccentCyan.copy(alpha = 0.36f),
                                                        AccentCyan.copy(alpha = 0.02f)
                                                    )
                                                )
                                            )
                                            drawPath(
                                                path = curvePath,
                                                color = AccentCyan.copy(alpha = 0.28f),
                                                style = Stroke(
                                                    width = 6.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                            drawPath(
                                                path = curvePath,
                                                color = AccentCyan,
                                                style = Stroke(
                                                    width = 2.8.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                        } else {
                                            val pt = coords.first()
                                            drawLine(
                                                color = AccentCyan.copy(alpha = 0.5f),
                                                start = Offset(0f, pt.y),
                                                end = Offset(pt.x, pt.y),
                                                strokeWidth = 2.4.dp.toPx(),
                                                pathEffect = dash
                                            )
                                        }

                                        // Subtle glowing live endpoint marker (no scattered dots on intermediate samples!)
                                        val lastPt = coords.last()
                                        drawCircle(
                                            color = AccentCyan.copy(alpha = 0.25f),
                                            radius = 7.dp.toPx(),
                                            center = lastPt
                                        )
                                        drawCircle(
                                            color = AccentCyan,
                                            radius = 3.5.dp.toPx(),
                                            center = lastPt
                                        )

                                        // Highlight active scrubbed point when user touches/drags
                                        selectedPoint?.let { sel ->
                                            val idx = points.indexOf(sel)
                                            if (idx in coords.indices) {
                                                val sc = coords[idx]
                                                drawLine(
                                                    color = AccentAmber.copy(alpha = 0.75f),
                                                    start = Offset(sc.x, 0f),
                                                    end = Offset(sc.x, h),
                                                    strokeWidth = 1.4.dp.toPx(),
                                                    pathEffect = dash
                                                )
                                                drawCircle(
                                                    color = Color(0xFF0A1220),
                                                    radius = 6.5.dp.toPx(),
                                                    center = sc
                                                )
                                                drawCircle(
                                                    color = AccentAmber,
                                                    radius = 4.5.dp.toPx(),
                                                    center = sc
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // X-Axis Time Labels (strictly starting at 00:00 -> now)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 40.dp, top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val mid1 = startOfDayMs + ((nowMs - startOfDayMs) / 3L)
                            val mid2 = startOfDayMs + ((nowMs - startOfDayMs) * 2L / 3L)
                            Text("00:00", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(timeFmt.format(java.util.Date(mid1)), color = TextSecondary, fontSize = 10.sp)
                            Text(timeFmt.format(java.util.Date(mid2)), color = TextSecondary, fontSize = 10.sp)
                            Text(timeFmt.format(java.util.Date(nowMs)), color = AccentCyan, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (!chartState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = chartState.errorMessage,
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }

                // Bottom Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRefresh,
                        enabled = !chartState.isLoading,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Обновить", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Карточка", fontSize = 12.sp)
                    }
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF04131E))
                    ) {
                        Text("Закрыть", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun TempMetricChip(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, color = TextSecondary, fontSize = 10.sp, maxLines = 1)
            Text(value, color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

private fun formatPowerMetric(watts: Double): String = if (watts >= 100.0) {
    String.format(java.util.Locale.US, "%.2f кВт", watts / 1000.0)
} else {
    "${watts.toInt()} Вт"
}

/**
 * Builds a monotone cubic Hermite (Fritsch-Carlson) Bézier curve passing cleanly through every
 * sample point without overshooting or visual kinks.
 */
private fun buildSmoothCurvePath(
    coords: List<Offset>,
    minY: Float,
    maxY: Float
): Path {
    val path = Path()
    if (coords.isEmpty()) return path
    path.moveTo(coords.first().x, coords.first().y)
    if (coords.size == 1) return path
    if (coords.size == 2) {
        val p0 = coords[0]
        val p1 = coords[1]
        val midX = (p0.x + p1.x) / 2f
        path.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
        return path
    }

    val n = coords.size
    val dx = FloatArray(n - 1)
    val dy = FloatArray(n - 1)
    val slope = FloatArray(n - 1)
    for (i in 0 until n - 1) {
        dx[i] = (coords[i + 1].x - coords[i].x).coerceAtLeast(0.001f)
        dy[i] = coords[i + 1].y - coords[i].y
        slope[i] = dy[i] / dx[i]
    }

    val tangent = FloatArray(n)
    tangent[0] = slope[0]
    tangent[n - 1] = slope[n - 2]
    for (i in 1 until n - 1) {
        tangent[i] = if (slope[i - 1] * slope[i] <= 0f) {
            0f
        } else {
            (slope[i - 1] + slope[i]) / 2f
        }
    }

    for (i in 0 until n - 1) {
        if (kotlin.math.abs(slope[i]) < 1e-6f) {
            tangent[i] = 0f
            tangent[i + 1] = 0f
        } else {
            val a = tangent[i] / slope[i]
            val b = tangent[i + 1] / slope[i]
            val h2 = a * a + b * b
            if (h2 > 9f) {
                val tau = 3f / kotlin.math.sqrt(h2)
                tangent[i] = tau * a * slope[i]
                tangent[i + 1] = tau * b * slope[i]
            }
        }
    }

    for (i in 0 until n - 1) {
        val p0 = coords[i]
        val p1 = coords[i + 1]
        val step = dx[i] / 3f
        val c1x = p0.x + step
        val c1y = (p0.y + tangent[i] * step).coerceIn(minY, maxY)
        val c2x = p1.x - step
        val c2y = (p1.y - tangent[i + 1] * step).coerceIn(minY, maxY)
        path.cubicTo(c1x, c1y, c2x, c2y, p1.x, p1.y)
    }
    return path
}

@Composable
private fun PowerChartDialog(
    chartState: PowerChartState,
    device: UnifiedDevice?,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val nowMs = remember(chartState.points, chartState.isLoading) { System.currentTimeMillis() }
    val startOfDayMs = remember(nowMs) { TemperatureHistoryLogic.startOfTodayMs(nowMs) }
    val points = chartState.points
    val currentWatts = if (device?.isOnline == true) (device.powerWatts ?: 0.0) else 0.0
    val maxWatts = points.maxOfOrNull { it.watts } ?: currentWatts
    val totalKwh = chartState.totalKwhToday ?: 0.0
    var selectedPoint by remember(points) { mutableStateOf<PowerPoint?>(null) }

    val timeFmt = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()) }
    val dateFmt = remember { java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = SurfaceCard,
            border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(AccentAmber.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(22.dp))
                        }
                        Column {
                            Text(
                                text = "Потребление • ${chartState.deviceName}",
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "За сегодня с 00:00 (${dateFmt.format(java.util.Date(nowMs))})",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = TextSecondary)
                    }
                }

                // Now / Peak / Today kWh KPI Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TempMetricChip(
                        label = if (device?.isOnline == false) "Не в сети" else "Сейчас",
                        value = if (device?.isOnline == false) "—" else formatPowerMetric(currentWatts),
                        accent = if (currentWatts > 10.0) AccentAmber else TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TempMetricChip(
                        label = "Пик",
                        value = formatPowerMetric(maxWatts),
                        accent = AccentCoral,
                        modifier = Modifier.weight(1f)
                    )
                    TempMetricChip(
                        label = "За сегодня",
                        value = String.format(java.util.Locale.US, "%.2f кВт·ч", totalKwh),
                        accent = AccentEmerald,
                        modifier = Modifier.weight(1.2f)
                    )
                }

                // Selected point readout or loading indicator
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedPoint?.let { pt ->
                            "Выбрано: ${timeFmt.format(java.util.Date(pt.timestampMs))}  •  ${formatPowerMetric(pt.watts)}"
                        } ?: chartState.sourceLabel.ifBlank { "Сегодня с 00:00" },
                        color = if (selectedPoint != null) AccentAmber else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selectedPoint != null) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (chartState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = AccentAmber
                        )
                    }
                }

                // Interactive Power Consumption Chart (00:00 -> now)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF14110B),
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
                        val yMin = 0.0
                        val yMax = maxOf(maxWatts * 1.2, 1000.0).let { kotlin.math.ceil(it / 100.0) * 100.0 }
                        val ySpan = (yMax - yMin).coerceAtLeast(100.0)
                        val xSpan = (nowMs - startOfDayMs).coerceAtLeast(3_600_000L).toFloat()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(190.dp)
                        ) {
                            // Y-Axis labels (kW)
                            Column(
                                modifier = Modifier
                                    .width(46.dp)
                                    .fillMaxHeight()
                                    .padding(end = 4.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                                horizontalAlignment = Alignment.End
                            ) {
                                Text(String.format(java.util.Locale.US, "%.1f кВт", yMax / 1000.0), color = TextSecondary, fontSize = 9.sp)
                                Text(String.format(java.util.Locale.US, "%.1f кВт", yMax / 2000.0), color = TextSecondary, fontSize = 9.sp)
                                Text("0 кВт", color = TextSecondary, fontSize = 9.sp)
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .pointerInput(points, startOfDayMs, nowMs) {
                                        detectTapGestures { offset ->
                                            if (points.isNotEmpty() && size.width > 0) {
                                                val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                                val targetTs = startOfDayMs + (frac * xSpan).toLong()
                                                selectedPoint = points.minByOrNull { kotlin.math.abs(it.timestampMs - targetTs) }
                                            }
                                        }
                                    }
                                    .pointerInput(points, startOfDayMs, nowMs) {
                                        detectHorizontalDragGestures { change, _ ->
                                            if (points.isNotEmpty() && size.width > 0) {
                                                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                                val targetTs = startOfDayMs + (frac * xSpan).toLong()
                                                selectedPoint = points.minByOrNull { kotlin.math.abs(it.timestampMs - targetTs) }
                                            }
                                        }
                                    }
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val w = size.width
                                    val h = size.height
                                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                                    listOf(0f, 0.5f, 1f).forEach { f ->
                                        val y = h * f
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.08f),
                                            start = Offset(0f, y),
                                            end = Offset(w, y),
                                            strokeWidth = 1.dp.toPx(),
                                            pathEffect = dash
                                        )
                                    }
                                    listOf(1f / 3f, 2f / 3f).forEach { f ->
                                        val x = w * f
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.05f),
                                            start = Offset(x, 0f),
                                            end = Offset(x, h),
                                            strokeWidth = 1.dp.toPx(),
                                            pathEffect = dash
                                        )
                                    }

                                    if (points.isNotEmpty()) {
                                        val coords = points.map { pt ->
                                            val x = (((pt.timestampMs - startOfDayMs).coerceAtLeast(0L).toFloat() / xSpan) * w)
                                                .coerceIn(0f, w)
                                            val y = (h - (((pt.watts - yMin) / ySpan).toFloat() * h))
                                                .coerceIn(6f, h - 6f)
                                            Offset(x, y)
                                        }

                                        if (coords.size >= 2) {
                                            val curvePath = buildSmoothCurvePath(coords, minY = 4f, maxY = h - 4f)
                                            val fillPath = Path().apply {
                                                addPath(curvePath)
                                                lineTo(coords.last().x, h)
                                                lineTo(coords.first().x, h)
                                                close()
                                            }
                                            drawPath(
                                                path = fillPath,
                                                brush = Brush.verticalGradient(
                                                    colors = listOf(
                                                        AccentAmber.copy(alpha = 0.38f),
                                                        AccentAmber.copy(alpha = 0.03f)
                                                    )
                                                )
                                            )
                                            drawPath(
                                                path = curvePath,
                                                color = AccentAmber.copy(alpha = 0.28f),
                                                style = Stroke(
                                                    width = 6.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                            drawPath(
                                                path = curvePath,
                                                color = AccentAmber,
                                                style = Stroke(
                                                    width = 2.8.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                        } else {
                                            val pt = coords.first()
                                            drawLine(
                                                color = AccentAmber.copy(alpha = 0.5f),
                                                start = Offset(0f, pt.y),
                                                end = Offset(pt.x, pt.y),
                                                strokeWidth = 2.4.dp.toPx(),
                                                pathEffect = dash
                                            )
                                        }

                                        val lastPt = coords.last()
                                        drawCircle(
                                            color = AccentAmber.copy(alpha = 0.25f),
                                            radius = 7.dp.toPx(),
                                            center = lastPt
                                        )
                                        drawCircle(
                                            color = AccentAmber,
                                            radius = 3.5.dp.toPx(),
                                            center = lastPt
                                        )

                                        selectedPoint?.let { sel ->
                                            val idx = points.indexOf(sel)
                                            if (idx in coords.indices) {
                                                val sc = coords[idx]
                                                drawLine(
                                                    color = AccentCyan.copy(alpha = 0.75f),
                                                    start = Offset(sc.x, 0f),
                                                    end = Offset(sc.x, h),
                                                    strokeWidth = 1.4.dp.toPx(),
                                                    pathEffect = dash
                                                )
                                                drawCircle(
                                                    color = Color(0xFF14110B),
                                                    radius = 6.5.dp.toPx(),
                                                    center = sc
                                                )
                                                drawCircle(
                                                    color = AccentCyan,
                                                    radius = 4.5.dp.toPx(),
                                                    center = sc
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // X-Axis Time Labels (00:00 -> now)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 46.dp, top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val mid1 = startOfDayMs + ((nowMs - startOfDayMs) / 3L)
                            val mid2 = startOfDayMs + ((nowMs - startOfDayMs) * 2L / 3L)
                            Text("00:00", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(timeFmt.format(java.util.Date(mid1)), color = TextSecondary, fontSize = 10.sp)
                            Text(timeFmt.format(java.util.Date(mid2)), color = TextSecondary, fontSize = 10.sp)
                            Text(timeFmt.format(java.util.Date(nowMs)), color = AccentAmber, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (!chartState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = chartState.errorMessage,
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }

                // Bottom Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRefresh,
                        enabled = !chartState.isLoading,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Обновить", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Карточка", fontSize = 12.sp)
                    }
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentAmber, contentColor = Color(0xFF1A1204))
                    ) {
                        Text("Закрыть", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
