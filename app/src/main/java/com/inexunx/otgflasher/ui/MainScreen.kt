package com.inexunx.otgflasher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inexunx.otgflasher.MainViewModel
import com.inexunx.otgflasher.model.AdbReboot
import com.inexunx.otgflasher.model.FastbootReboot
import com.inexunx.otgflasher.model.OtgDevice
import com.inexunx.otgflasher.model.UiState
import com.inexunx.otgflasher.model.UsbMode
import com.inexunx.otgflasher.model.formatBytes
import java.io.File

private data class RebootAction(val command: String, val label: String)

private val PARTITIONS = listOf(
    "boot",
    "recovery",
    "system",
    "vendor",
    "dtbo",
    "vbmeta",
    "super",
    "userdata",
    "cache",
    "logo"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onRequestStorageAccess: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showFileBrowser by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "OTG Flasher",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "ADB · Fastboot por USB OTG",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    TextButton(onClick = viewModel::refreshDevices) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null
                        )
                        Text("Buscar")
                    }
                    TextButton(onClick = viewModel::clearLogs) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null
                        )
                        Text("Limpiar")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = 16.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    StatusHeader(state = state)
                }
                item {
                    DevicePanel(
                        state = state,
                        onSelectDevice = viewModel::selectDevice,
                        onRefresh = viewModel::refreshDevices
                    )
                }
                item {
                    ModePanel(
                        state = state,
                        onSelectMode = viewModel::selectMode
                    )
                }
                item {
                    ConnectionPanel(
                        state = state,
                        allFilesAccess = state.allFilesAccess,
                        onConnect = viewModel::connectSelected,
                        onDisconnect = viewModel::disconnect,
                        onRetryPermission = viewModel::retryPermission,
                        onRequestStorageAccess = onRequestStorageAccess,
                        onCancel = viewModel::cancelOperation
                    )
                }
                item {
                    if (state.mode == UsbMode.FASTBOOT) {
                        FlashPanel(
                            state = state,
                            onPartition = viewModel::selectPartition,
                            onCustomPartition = viewModel::updateCustomPartition,
                            onPickFile = { showFileBrowser = true },
                            onFlash = viewModel::flashSelected
                        )
                    } else {
                        AdbShellPanel(
                            state = state,
                            onCommandChange = viewModel::updateShellCommand,
                            onRun = viewModel::runShellCommand
                        )
                    }
                }
                item {
                    RebootPanel(
                        state = state,
                        onReboot = viewModel::reboot
                    )
                }
                item {
                    InfoPanel()
                }
            }

            LogConsole(
                logs = state.logs,
                onClear = viewModel::clearLogs
            )
        }
    }

    if (showFileBrowser) {
        FileBrowserSheet(
            allFilesAccess = state.allFilesAccess,
            onRequestAccess = onRequestStorageAccess,
            onSelect = viewModel::selectFile,
            onDismiss = { showFileBrowser = false }
        )
    }
}

@Composable
private fun StatusHeader(state: UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(
                label = "Fastboot",
                connected = state.fastbootConnected,
                active = state.mode == UsbMode.FASTBOOT
            )
            StatusPill(
                label = "ADB",
                connected = state.adbConnected,
                active = state.mode == UsbMode.ADB
            )
            Spacer(modifier = Modifier.weight(1f))
            if (state.busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
            }
        }
        if (state.busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            text = when {
                state.busy -> "Operación en curso…"
                state.mode == UsbMode.FASTBOOT -> state.fastbootStatus
                else -> state.adbStatus
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DevicePanel(
    state: UiState,
    onSelectDevice: (Int) -> Unit,
    onRefresh: () -> Unit
) {
    val supported = state.devices.filter { it.supported }
    Panel(title = "Dispositivo USB", icon = Icons.Outlined.Usb) {
        if (supported.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (state.devices.isEmpty()) {
                        "Conecta el teléfono por OTG y activa Depuración USB o inicia el bootloader."
                    } else {
                        "Se detectaron ${state.devices.size} dispositivo(s), pero sin interfaz ADB/Fastboot."
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onRefresh,
                    shape = CircleShape
                ) {
                    Text("Buscar")
                }
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(supported, key = { it.device.deviceId }) { device ->
                    FilterChip(
                        selected = device.device.deviceId == state.selectedDeviceId,
                        onClick = { onSelectDevice(device.device.deviceId) },
                        label = {
                            Text(
                                text = device.device.productName
                                    ?: device.device.manufacturerName
                                    ?: "USB ${device.device.deviceId}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        shape = CircleShape
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            state.selectedDevice?.let { device ->
                DeviceDetails(device)
            }
        }
    }
}

@Composable
private fun DeviceDetails(device: OtgDevice) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = device.displayName,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = buildString {
                append("Interfaces: ")
                append(
                    buildList {
                        if (device.supportsFastboot) add("Fastboot")
                        if (device.supportsAdb) add("ADB")
                    }.joinToString(" · ")
                )
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (device.hasPermission) {
                    Icons.Outlined.LockOpen
                } else {
                    Icons.Outlined.Lock
                },
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (device.hasPermission) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.tertiary
                }
            )
            Text(
                text = if (device.hasPermission) {
                    "Permiso USB concedido"
                } else {
                    "Permiso USB pendiente"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ModePanel(
    state: UiState,
    onSelectMode: (UsbMode) -> Unit
) {
    val device = state.selectedDevice
    Panel(title = "Modo de trabajo", icon = Icons.Outlined.Usb) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip(
                label = "Fastboot",
                selected = state.mode == UsbMode.FASTBOOT,
                enabled = !state.busy &&
                    (device == null || device.supportsFastboot),
                onClick = { onSelectMode(UsbMode.FASTBOOT) }
            )
            ModeChip(
                label = "ADB",
                selected = state.mode == UsbMode.ADB,
                enabled = !state.busy &&
                    (device == null || device.supportsAdb),
                onClick = { onSelectMode(UsbMode.ADB) }
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Fastboot permite flashear y reiniciar. ADB permite shell y reinicios.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ConnectionPanel(
    state: UiState,
    allFilesAccess: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRetryPermission: () -> Unit,
    onRequestStorageAccess: () -> Unit,
    onCancel: () -> Unit
) {
    val connected = if (state.mode == UsbMode.FASTBOOT) {
        state.fastbootConnected
    } else {
        state.adbConnected
    }
    val device = state.selectedDevice

    Panel(title = "Conexión", icon = Icons.Outlined.Link) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onConnect,
                enabled = device != null && !state.busy && !connected,
                modifier = Modifier.weight(1f),
                shape = CircleShape
            ) {
                if (state.isConnecting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Link,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    when {
                        connected -> "Conectado"
                        state.isConnecting -> "Conectando…"
                        else -> "Conectar"
                    }
                )
            }
            OutlinedButton(
                onClick = onDisconnect,
                enabled = connected && !state.busy,
                modifier = Modifier.weight(1f),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = Icons.Outlined.LinkOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Desconectar")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onRetryPermission,
                enabled = device != null && !state.busy,
                modifier = Modifier.weight(1f),
                shape = CircleShape
            ) {
                Text("Permiso USB")
            }
            OutlinedButton(
                onClick = onRequestStorageAccess,
                enabled = !allFilesAccess,
                modifier = Modifier.weight(1f),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = if (allFilesAccess) {
                        Icons.Outlined.CheckCircle
                    } else {
                        Icons.Outlined.FolderOpen
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (allFilesAccess) "Archivos OK" else "Acceso total")
            }
        }

        if (state.busy) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = Icons.Outlined.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Cancelar operación")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        val product = state.product
        val slot = state.currentSlot
        val maxDownload = state.maxDownloadSize
        if (product != null || slot != null || maxDownload != null) {
            Spacer(modifier = Modifier.height(8.dp))
            if (product != null) InfoRow("Producto", product)
            if (slot != null) InfoRow("Slot actual", slot)
            if (maxDownload != null) {
                InfoRow("Tamaño de descarga", formatBytes(maxDownload))
            }
        }
    }
}

@Composable
private fun FlashPanel(
    state: UiState,
    onPartition: (String) -> Unit,
    onCustomPartition: (String) -> Unit,
    onPickFile: () -> Unit,
    onFlash: () -> Unit
) {
    val filePath = state.selectedFilePath
    val file = filePath?.let { File(it) }
    val fileReady = file != null && file.isFile && file.length() > 0
    val selectedDevice = state.selectedDevice
    val canFlash = !state.busy &&
        state.mode == UsbMode.FASTBOOT &&
        selectedDevice != null &&
        selectedDevice.supportsFastboot &&
        fileReady &&
        state.activePartition.isNotBlank()

    Panel(title = "Flashear partición", icon = Icons.Outlined.FlashOn) {
        OutlinedTextField(
            value = state.activePartition,
            onValueChange = onCustomPartition,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Partición") },
            placeholder = { Text("boot") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PARTITIONS.forEach { partition ->
                FilterChip(
                    selected = state.activePartition == partition,
                    onClick = { onPartition(partition) },
                    label = { Text(partition) },
                    shape = CircleShape
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (fileReady && file != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    ) {
                        Text(
                            text = file.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatBytes(file.length()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onPickFile) {
                        Text("Cambiar")
                    }
                }
            }
        } else {
            OutlinedButton(
                onClick = onPickFile,
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Seleccionar imagen")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onFlash,
            enabled = canFlash,
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape
        ) {
            Icon(
                imageVector = Icons.Outlined.FlashOn,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Flashear ${state.activePartition}")
        }

        if (state.mode != UsbMode.FASTBOOT) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Cambia a modo Fastboot para flashear.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        } else if (!state.allFilesAccess) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Concede el acceso total a archivos para leer la imagen.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        } else {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Las imágenes sparse grandes se dividen automáticamente según max-download-size.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AdbShellPanel(
    state: UiState,
    onCommandChange: (String) -> Unit,
    onRun: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val canRun = !state.busy &&
        state.mode == UsbMode.ADB &&
        state.shellCommand.isNotBlank() &&
        state.selectedDevice != null

    Panel(title = "ADB Shell", icon = Icons.Outlined.Terminal) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = state.shellCommand,
                onValueChange = onCommandChange,
                modifier = Modifier.weight(1f),
                label = { Text("Comando") },
                placeholder = { Text("getprop ro.product.model") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focusManager.clearFocus()
                        onRun()
                    }
                )
            )
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onRun()
                },
                enabled = canRun,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text("Ejecutar")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Escribe el comando sin 'adb shell'. La primera vez acepta la clave RSA en el teléfono.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RebootPanel(
    state: UiState,
    onReboot: (String, String) -> Unit
) {
    val actions = remember(state.mode) {
        if (state.mode == UsbMode.FASTBOOT) {
            FastbootReboot.entries.map { RebootAction(it.command, it.label) }
        } else {
            AdbReboot.entries.map { RebootAction(it.command, it.label) }
        }
    }
    val enabled = state.selectedDevice != null && !state.busy

    Panel(title = "Reinicio", icon = Icons.Outlined.PowerSettingsNew) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            actions.forEach { action ->
                OutlinedButton(
                    onClick = { onReboot(action.command, action.label) },
                    enabled = enabled,
                    shape = CircleShape
                ) {
                    Text("Reiniciar a ${action.label}")
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "El reinicio se envía por ${state.mode.label}. La conexión se cerrará después.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun InfoPanel() {
    Panel(title = "Seguridad", icon = Icons.Outlined.Lock) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "• El APK no incluye claves privadas de terceros.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "• La identidad ADB se genera en el almacenamiento privado de la app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "• Verifica siempre la partición y la imagen antes de flashear.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        shape = CircleShape
    )
}

@Composable
private fun StatusPill(
    label: String,
    connected: Boolean,
    active: Boolean
) {
    val container = when {
        connected -> MaterialTheme.colorScheme.secondaryContainer
        active -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        connected -> MaterialTheme.colorScheme.onSecondaryContainer
        active -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dot = when {
        connected -> MaterialTheme.colorScheme.secondary
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(container)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dot)
        )
        Text(
            text = label,
            modifier = Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            color = content
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun Panel(
    title: String,
    icon: ImageVector,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                trailing?.invoke()
            }
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}
