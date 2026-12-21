package com.antigravity.unihome.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.antigravity.unihome.model.*
import com.antigravity.unihome.ui.UniHomeUiState
import com.antigravity.unihome.ui.UniHomeViewModel
import com.antigravity.unihome.ui.components.RealisticDeviceIcon
import com.antigravity.unihome.ui.theme.*
import java.util.UUID

@Composable
fun ScenariosScreen(
    state: UniHomeUiState,
    viewModel: UniHomeViewModel
) {
    val customScenarios = state.scenarios.filter { it.isCustomMultiEco }
    val yandexScenarios = state.scenarios.filter { !it.isCustomMultiEco }
    var showCreateDialog by remember { mutableStateOf(false) }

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
            Column(Modifier.weight(1f)) {
                Text("Сценарии", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Кросс-экосистемные (Tuya + Midea + Xiaomi + Яндекс)", color = TextSecondary, fontSize = 12.sp)
            }
            FilledIconButton(
                onClick = { showCreateDialog = true },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = AccentEmerald,
                    contentColor = Color(0xFF041C13)
                )
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Создать сценарий")
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    "Мульти-экосистемные сценарии UniHome (${customScenarios.size})",
                    color = AccentCyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
            items(customScenarios, key = { it.id }) { sc ->
                ScenarioCard(
                    scenario = sc,
                    onRun = { viewModel.runScenario(sc) },
                    onDelete = { viewModel.deleteCustomScenario(sc.id) }
                )
            }

            item {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Сценарии из Дома с Алисой (${yandexScenarios.size})",
                    color = AccentViolet,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
            if (yandexScenarios.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceCard,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Подключите «Дом с Алисой» во вкладке «Связи», чтобы все ваши сценарии Алисы появились здесь автоматически.",
                            color = TextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(yandexScenarios, key = { it.id }) { sc ->
                    ScenarioCard(scenario = sc, onRun = { viewModel.runScenario(sc) }, onDelete = null)
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateScenarioDialog(
            toggleableDevices = state.devices.filter { it.canToggle },
            onDismiss = { showCreateDialog = false },
            onSave = { scenario ->
                viewModel.saveCustomScenario(scenario)
                showCreateDialog = false
            }
        )
    }
}

@Composable
private fun ScenarioCard(
    scenario: SmartScenario,
    onRun: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val accent = if (scenario.isCustomMultiEco) AccentEmerald else Color(scenario.source.accentHex)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(scenario.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (scenario.description.isNotBlank()) {
                    Text(scenario.description, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Удалить", tint = TextSecondary, modifier = Modifier.size(20.dp))
                }
            }
            FilledIconButton(
                onClick = onRun,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = accent,
                    contentColor = Color(0xFF04131E)
                )
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Запустить")
            }
        }
    }
}

@Composable
private fun CreateScenarioDialog(
    toggleableDevices: List<UnifiedDevice>,
    onDismiss: () -> Unit,
    onSave: (SmartScenario) -> Unit
) {
    var name by remember { mutableStateOf("") }
    // uid -> turnOn? (present in map means included in scenario)
    val selectedActions = remember { mutableStateMapOf<String, Boolean>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = { Text("Новый мульти-сценарий", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 420.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название (например: Спокойной ночи)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Выберите устройства и действие:", color = TextSecondary, fontSize = 12.sp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f, fill = false)) {
                    items(toggleableDevices, key = { it.uid }) { dev ->
                        val included = selectedActions.containsKey(dev.uid)
                        val turnOn = selectedActions[dev.uid] ?: false
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (included) SurfaceCardActive else SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = included,
                                    onCheckedChange = { checked ->
                                        if (checked) selectedActions[dev.uid] = false
                                        else selectedActions.remove(dev.uid)
                                    }
                                )
                                RealisticDeviceIcon(device = dev, size = 30.dp)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                    Text("${dev.home.displayName} • ${dev.primarySource.shortTag}", color = TextSecondary, fontSize = 10.sp)
                                }
                                if (included) {
                                    TextButton(onClick = { selectedActions[dev.uid] = !turnOn }) {
                                        Text(
                                            if (turnOn) "ВКЛ" else "ВЫКЛ",
                                            color = if (turnOn) AccentEmerald else AccentCoral,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && selectedActions.isNotEmpty(),
                onClick = {
                    val acts = selectedActions.mapNotNull { (uid, on) ->
                        val d = toggleableDevices.firstOrNull { it.uid == uid } ?: return@mapNotNull null
                        ScenarioActionSpec(targetDeviceUid = uid, deviceName = d.name, turnOn = on)
                    }
                    val desc = acts.joinToString(", ") { "${if (it.turnOn) "Вкл" else "Выкл"} ${it.deviceName}" }
                    onSave(
                        SmartScenario(
                            id = "custom_${UUID.randomUUID().toString().take(8)}",
                            name = name.trim(),
                            description = desc,
                            source = Ecosystem.LOCAL_ONVIF,
                            home = HomeLocation.ALL,
                            isCustomMultiEco = true,
                            actions = acts
                        )
                    )
                }
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
