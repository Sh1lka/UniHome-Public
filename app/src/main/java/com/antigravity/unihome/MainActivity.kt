package com.antigravity.unihome

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.screens.CamerasScreen
import com.antigravity.unihome.ui.screens.ConnectionsScreen
import com.antigravity.unihome.ui.screens.DashboardScreen
import com.antigravity.unihome.ui.screens.OnboardingScreen
import com.antigravity.unihome.ui.screens.ScenariosScreen
import com.antigravity.unihome.ui.theme.*

enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Дом", Icons.Rounded.Home),
    CAMERAS("Камеры", Icons.Rounded.Videocam),
    SCENARIOS("Сценарии", Icons.Rounded.AutoAwesome),
    CONNECTIONS("Связи", Icons.Rounded.Hub)
}

class MainActivity : ComponentActivity() {
    private val viewModel: UniHomeViewModel by viewModels()

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { it }) {
            viewModel.refreshXiaomiLocksViaBle(silent = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleOAuthIntent(intent)
        ensureBluetoothPermissionsForLock()

        setContent {
            UniHomeTheme {
                UniHomeRoot(viewModel = viewModel)
            }
        }
    }

    private fun ensureBluetoothPermissionsForLock() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                btPermissionLauncher.launch(needed.toTypedArray())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPersistedSpeakerTimers()
        com.antigravity.unihome.data.UniHomeBridgeService.ensureStarted(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOAuthIntent(intent)
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data?.toString() ?: return
        val match = Regex("access_token=([^&\\s]+)").find(data)
        if (match != null) {
            viewModel.saveYandexToken(match.groupValues[1])
        }
    }
}

@Composable
private fun UniHomeRoot(viewModel: UniHomeViewModel) {
    val state by viewModel.state.collectAsState()
    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var focusedCameraId by remember { mutableStateOf<String?>(null) }
    var isCameraFullscreen by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = isCameraFullscreen || currentTab != MainTab.HOME) {
        when {
            isCameraFullscreen -> isCameraFullscreen = false
            currentTab != MainTab.HOME -> {
                focusedCameraId = null
                currentTab = MainTab.HOME
            }
        }
    }

    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            viewModel.clearToast()
        }
    }

    if (!state.onboardingCompleted) {
        Scaffold(
            containerColor = BgObsidian,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { _ ->
            OnboardingScreen(state = state, viewModel = viewModel)
        }
        return
    }

    Scaffold(
        containerColor = BgObsidian,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!isCameraFullscreen) {
                NavigationBar(
                    containerColor = SurfaceCard,
                    contentColor = TextPrimary
                ) {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = {
                                if (tab == MainTab.CAMERAS) focusedCameraId = null
                                currentTab = tab
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AccentCyan,
                                selectedTextColor = AccentCyan,
                                indicatorColor = AccentCyan.copy(alpha = 0.16f),
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isCameraFullscreen) Modifier else Modifier.padding(innerPadding))
        ) {
            when (currentTab) {
                MainTab.HOME -> DashboardScreen(
                    state = state,
                    viewModel = viewModel,
                    onNavigateToCameras = { dev ->
                        focusedCameraId = dev?.let { viewModel.resolveCameraConfig(it)?.id }
                        currentTab = MainTab.CAMERAS
                    },
                    onNavigateToConnections = { currentTab = MainTab.CONNECTIONS }
                )
                MainTab.CAMERAS -> CamerasScreen(
                    state = state,
                    viewModel = viewModel,
                    focusedCameraId = focusedCameraId,
                    onClearFocusedCamera = { focusedCameraId = null },
                    onBackToHome = {
                        focusedCameraId = null
                        currentTab = MainTab.HOME
                    },
                    onFullscreenChanged = { isCameraFullscreen = it }
                )
                MainTab.SCENARIOS -> ScenariosScreen(
                    state = state,
                    viewModel = viewModel
                )
                MainTab.CONNECTIONS -> ConnectionsScreen(
                    state = state,
                    viewModel = viewModel,
                    onOpenCamerasTab = { currentTab = MainTab.CAMERAS }
                )
            }
        }
    }
}
