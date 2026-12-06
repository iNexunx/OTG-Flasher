package com.inexunx.otgflasher

import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.inexunx.otgflasher.adb.AdbOtgClient
import com.inexunx.otgflasher.fastboot.FastbootOtgEngine
import com.inexunx.otgflasher.model.LogLevel
import com.inexunx.otgflasher.model.LogLine
import com.inexunx.otgflasher.model.OtgDevice
import com.inexunx.otgflasher.model.UiState
import com.inexunx.otgflasher.model.UsbMode
import com.inexunx.otgflasher.model.formatBytes
import com.inexunx.otgflasher.usb.UsbOtgManager
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val MAX_LOGS = 800
        private const val PREFS = "otg_flasher"
        private const val KEY_ASKED_ALL_FILES = "asked_all_files"
        private val TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss")
    }

    private val app: Application = application
    private val preferences =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val state = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = state.asStateFlow()

    private val nextLogId = AtomicLong(0L)
    private var operationJob: Job? = null
    private var lastAttemptedDeviceId: Int? = null
    private val permissionRequestedIds = mutableSetOf<Int>()
    private var lastStorageAccess: Boolean? = null

    private val usbManager =
        app.getSystemService(Context.USB_SERVICE) as UsbManager

    private val fastboot = FastbootOtgEngine(usbManager) { message ->
        addLog(message)
    }

    private val adb = AdbOtgClient(usbManager, app.filesDir) { message ->
        addLog(message)
    }

    private val usbOtgManager = UsbOtgManager(
        context = app,
        onDevices = ::handleDevices,
        onPermissionResult = ::handlePermission,
        onAttached = { },
        onDetached = ::handleDetached,
        onLog = { message -> addLog(message) }
    )

    init {
        addLog("OTG Flasher iniciado", LogLevel.OK)
        refreshStorageAccess()
        maybeAutoPromptStorage()
        usbOtgManager.start()
    }

    fun clearLogs() {
        state.update { it.copy(logs = emptyList()) }
    }

    fun refreshDevices() {
        addLog("Actualizando dispositivos USB…")
        usbOtgManager.refresh()
    }

    fun selectDevice(deviceId: Int) {
        if (state.value.busy) {
            addLog("Espera a que termine la operación actual", LogLevel.WARN)
            return
        }
        val device = state.value.devices.firstOrNull {
            it.device.deviceId == deviceId && it.supported
        } ?: return

        val current = state.value
        val mode = modeFor(device, current.mode)
        if (
            current.selectedDeviceId == deviceId &&
            current.mode == mode &&
            (current.fastbootConnected || current.adbConnected)
        ) {
            return
        }

        closeEngines()
        state.update {
            it.copy(
                selectedDeviceId = deviceId,
                mode = mode,
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = "Sin conexión",
                adbStatus = "Sin conexión",
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }

        if (!usbOtgManager.hasPermission(device.device)) {
            requestPermissionOnce(device.device)
        } else {
            setReadyState(device, mode)
        }
    }

    fun selectMode(mode: UsbMode) {
        if (state.value.busy) {
            addLog("Espera a que termine la operación actual", LogLevel.WARN)
            return
        }
        val device = state.value.selectedDevice
        if (device == null) {
            state.update { it.copy(mode = mode) }
            return
        }
        if (!device.supports(mode)) {
            addLog(
                "El dispositivo no expone la interfaz ${mode.label}",
                LogLevel.WARN
            )
            return
        }
        if (
            state.value.mode == mode &&
            (state.value.fastbootConnected || state.value.adbConnected)
        ) {
            return
        }

        closeEngines()
        state.update {
            it.copy(
                mode = mode,
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = "Sin conexión",
                adbStatus = "Sin conexión",
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }

        if (!usbOtgManager.hasPermission(device.device)) {
            requestPermissionOnce(device.device)
        } else {
            setReadyState(device, mode)
        }
    }

    fun connectSelected() {
        if (state.value.busy) return
        val device = state.value.selectedDevice
        if (device == null) {
            addLog("No hay un dispositivo compatible seleccionado", LogLevel.WARN)
            return
        }
        lastAttemptedDeviceId = device.device.deviceId
        if (!usbOtgManager.hasPermission(device.device)) {
            permissionRequestedIds.remove(device.device.deviceId)
            requestPermissionOnce(device.device)
            return
        }
        connectInternal(device, state.value.mode)
    }

    fun disconnect() {
        if (state.value.busy) {
            addLog("Cancela la operación antes de desconectar", LogLevel.WARN)
            return
        }
        operationJob?.cancel()
        closeEngines()
        state.update {
            it.copy(
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = "Desconectado",
                adbStatus = "Desconectado",
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }
        addLog("Conexión cerrada")
    }

    fun retryPermission() {
        val device = state.value.selectedDevice
            ?: state.value.devices.firstOrNull { it.supported }
            ?: return
        permissionRequestedIds.remove(device.device.deviceId)
        state.update { it.copy(selectedDeviceId = device.device.deviceId) }
        addLog("Reintentando permiso USB…")
        usbOtgManager.requestPermission(device.device)
    }

    fun selectPartition(partition: String) {
        state.update { it.copy(partition = partition, customPartition = "") }
    }

    fun updateCustomPartition(value: String) {
        state.update { it.copy(customPartition = value) }
    }

    fun updateShellCommand(value: String) {
        state.update { it.copy(shellCommand = value) }
    }

    fun selectFile(path: String) {
        val file = File(path)
        state.update { it.copy(selectedFilePath = path) }
        addLog(
            "Imagen seleccionada: ${file.name} (${formatBytes(file.length())})",
            LogLevel.DEVICE
        )
    }

    fun flashSelected() {
        val snapshot = state.value
        if (snapshot.busy) {
            addLog("Ya hay una operación en curso", LogLevel.WARN)
            return
        }
        if (snapshot.mode != UsbMode.FASTBOOT) {
            addLog("Cambia a modo Fastboot para flashear", LogLevel.WARN)
            return
        }
        val device = snapshot.selectedDevice
        if (device == null) {
            addLog("Selecciona un dispositivo compatible", LogLevel.WARN)
            return
        }
        if (!device.supportsFastboot) {
            addLog("El dispositivo no expone Fastboot", LogLevel.WARN)
            return
        }
        if (!snapshot.allFilesAccess) {
            addLog(
                "Concede el acceso total a archivos para leer la imagen",
                LogLevel.WARN
            )
            return
        }
        val path = snapshot.selectedFilePath
        if (path.isNullOrBlank()) {
            addLog("Selecciona una imagen primero", LogLevel.WARN)
            return
        }
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) {
            addLog("La imagen seleccionada no existe o está vacía", LogLevel.ERROR)
            return
        }
        val partition = snapshot.activePartition.trim()
        if (partition.isEmpty()) {
            addLog("Indica una partición", LogLevel.WARN)
            return
        }
        if (!usbOtgManager.hasPermission(device.device)) {
            addLog("El permiso USB está pendiente", LogLevel.WARN)
            requestPermissionOnce(device.device)
            return
        }

        operationJob = viewModelScope.launch {
            state.update { it.copy(busy = true) }
            try {
                addLog(
                    "Preparando flash de '$partition' desde ${file.name}…",
                    LogLevel.DEVICE
                )
                ensureFastboot(device)
                fastboot.flash(partition, file)
                state.update { it.copy(fastbootStatus = "Conectado") }
                addLog("Flasheo de '$partition' completado", LogLevel.OK)
            } catch (cancelled: CancellationException) {
                addLog("Flasheo cancelado", LogLevel.WARN)
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message ?: error.javaClass.simpleName
                addLog("Fallo al flashear '$partition': $detail", LogLevel.ERROR)
                state.update { it.copy(fastbootStatus = "Error de flasheo") }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun reboot(command: String, label: String) {
        val snapshot = state.value
        if (snapshot.busy) {
            addLog("Ya hay una operación en curso", LogLevel.WARN)
            return
        }
        val device = snapshot.selectedDevice
        if (device == null) {
            addLog("Selecciona un dispositivo compatible", LogLevel.WARN)
            return
        }
        if (!device.supports(snapshot.mode)) {
            addLog("El modo actual no está disponible", LogLevel.WARN)
            return
        }

        operationJob = viewModelScope.launch {
            state.update { it.copy(busy = true) }
            try {
                addLog("Reiniciando a $label…", LogLevel.DEVICE)
                if (snapshot.mode == UsbMode.FASTBOOT) {
                    ensureFastboot(device)
                    fastboot.reboot(command)
                    fastboot.close()
                } else {
                    ensureAdb(device)
                    adb.reboot(command)
                    adb.close()
                }
                state.update {
                    it.copy(
                        isConnecting = false,
                        fastbootConnected = false,
                        adbConnected = false,
                        fastbootStatus = "Reinicio solicitado",
                        adbStatus = "Reinicio solicitado",
                        maxDownloadSize = null,
                        product = null,
                        currentSlot = null
                    )
                }
                addLog("Reinicio a $label solicitado", LogLevel.OK)
            } catch (cancelled: CancellationException) {
                addLog("Reinicio cancelado", LogLevel.WARN)
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message ?: error.javaClass.simpleName
                addLog("No se pudo reiniciar: $detail", LogLevel.ERROR)
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun runShellCommand() {
        val snapshot = state.value
        if (snapshot.busy) {
            addLog("Ya hay una operación en curso", LogLevel.WARN)
            return
        }
        if (snapshot.mode != UsbMode.ADB) {
            addLog("El shell solo está disponible en modo ADB", LogLevel.WARN)
            return
        }
        val command = snapshot.shellCommand.trim()
        if (command.isEmpty()) {
            addLog("Escribe un comando ADB", LogLevel.WARN)
            return
        }
        val device = snapshot.selectedDevice
        if (device == null) {
            addLog("Selecciona un dispositivo compatible", LogLevel.WARN)
            return
        }
        if (!usbOtgManager.hasPermission(device.device)) {
            addLog("El permiso USB está pendiente", LogLevel.WARN)
            requestPermissionOnce(device.device)
            return
        }

        operationJob = viewModelScope.launch {
            state.update { it.copy(busy = true) }
            try {
                ensureAdb(device)
                addLog("adb shell> $command", LogLevel.DEVICE)
                val output = adb.shell(command, 30_000L)
                if (output.isBlank()) {
                    addLog("(sin salida)", LogLevel.INFO)
                }
                addLog("Comando completado", LogLevel.OK)
            } catch (cancelled: CancellationException) {
                addLog("Comando cancelado", LogLevel.WARN)
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message ?: error.javaClass.simpleName
                addLog("Error de shell: $detail", LogLevel.ERROR)
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun cancelOperation() {
        if (!state.value.busy) return
        operationJob?.cancel()
        closeEngines()
        state.update {
            it.copy(
                busy = false,
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = "Cancelado",
                adbStatus = "Cancelado",
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }
        addLog("Operación cancelada por el usuario", LogLevel.WARN)
    }

    fun refreshStorageAccess() {
        val granted = hasStorageAccess()
        val previous = lastStorageAccess
        lastStorageAccess = granted
        state.update { it.copy(allFilesAccess = granted) }

        when {
            previous == null -> addLog(
                if (granted) {
                    "Acceso total a archivos concedido"
                } else {
                    "Acceso a archivos pendiente: concede Todos los archivos"
                },
                if (granted) LogLevel.OK else LogLevel.WARN
            )

            previous != granted -> addLog(
                if (granted) {
                    "Acceso total a archivos concedido"
                } else {
                    "Se retiró el acceso total a archivos"
                },
                if (granted) LogLevel.OK else LogLevel.WARN
            )
        }
    }

    fun openAllFilesSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            addLog("Este Android no requiere el permiso especial de archivos")
            return
        }
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${app.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launched = runCatching { app.startActivity(appIntent) }
            .recoverCatching { app.startActivity(fallback) }
        if (launched.isFailure) {
            addLog(
                "No se pudo abrir los ajustes de archivos: " +
                    (launched.exceptionOrNull()?.message ?: "desconocido"),
                LogLevel.ERROR
            )
        } else {
            addLog("Abriendo ajustes de acceso total a archivos…")
        }
    }

    private fun maybeAutoPromptStorage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (hasStorageAccess()) return
        if (preferences.getBoolean(KEY_ASKED_ALL_FILES, false)) return
        preferences.edit().putBoolean(KEY_ASKED_ALL_FILES, true).apply()
        openAllFilesSettings()
    }

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                app,
                android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    private fun handleDevices(devices: List<OtgDevice>) {
        val supported = devices.filter { it.supported }
        val current = state.value
        val chosen = supported.firstOrNull {
            it.device.deviceId == current.selectedDeviceId
        } ?: supported.firstOrNull()
        val mode = chosen?.let { modeFor(it, current.mode) } ?: current.mode

        val previousDeviceId = current.selectedDeviceId
        if (
            previousDeviceId != null &&
            previousDeviceId != chosen?.device?.deviceId &&
            !current.busy
        ) {
            closeEngines()
        }

        state.update {
            it.copy(
                devices = devices,
                selectedDeviceId = chosen?.device?.deviceId,
                mode = mode,
                fastbootConnected = if (previousDeviceId != chosen?.device?.deviceId) {
                    false
                } else {
                    it.fastbootConnected
                },
                adbConnected = if (previousDeviceId != chosen?.device?.deviceId) {
                    false
                } else {
                    it.adbConnected
                },
                fastbootStatus = if (
                    previousDeviceId != chosen?.device?.deviceId
                ) {
                    "Sin conexión"
                } else {
                    it.fastbootStatus
                },
                adbStatus = if (previousDeviceId != chosen?.device?.deviceId) {
                    "Sin conexión"
                } else {
                    it.adbStatus
                },
                maxDownloadSize = if (
                    previousDeviceId != chosen?.device?.deviceId
                ) {
                    null
                } else {
                    it.maxDownloadSize
                },
                product = if (previousDeviceId != chosen?.device?.deviceId) {
                    null
                } else {
                    it.product
                },
                currentSlot = if (
                    previousDeviceId != chosen?.device?.deviceId
                ) {
                    null
                } else {
                    it.currentSlot
                }
            )
        }

        if (chosen == null) return
        if (!usbOtgManager.hasPermission(chosen.device)) {
            requestPermissionOnce(chosen.device)
        } else {
            setReadyState(chosen, mode)
        }
    }

    private fun handlePermission(device: UsbDevice, granted: Boolean) {
        val current = state.value
        val otg = current.devices.firstOrNull {
            it.device.deviceId == device.deviceId
        }

        if (!granted) {
            addLog(
                "Permiso USB denegado. Pulsa 'Reintentar permiso'.",
                LogLevel.WARN
            )
            state.update {
                it.copy(
                    fastbootStatus = if (it.mode == UsbMode.FASTBOOT) {
                        "Permiso USB denegado"
                    } else {
                        it.fastbootStatus
                    },
                    adbStatus = if (it.mode == UsbMode.ADB) {
                        "Permiso USB denegado"
                    } else {
                        it.adbStatus
                    }
                )
            }
            return
        }

        if (otg == null || !otg.supported) return
        val mode = modeFor(otg, current.mode)
        state.update {
            it.copy(selectedDeviceId = otg.device.deviceId, mode = mode)
        }
        addLog("Permiso USB concedido; pulsa 'Conectar' para iniciar", LogLevel.OK)
        setReadyState(otg, mode)
    }

    private fun handleDetached(device: UsbDevice) {
        if (lastAttemptedDeviceId == device.deviceId) {
            lastAttemptedDeviceId = null
        }
        permissionRequestedIds.remove(device.deviceId)
        if (state.value.selectedDeviceId != device.deviceId) return
        val wasBusy = state.value.busy
        operationJob?.cancel()
        closeEngines()
        state.update {
            it.copy(
                selectedDeviceId = null,
                busy = false,
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = "Desconectado",
                adbStatus = "Desconectado",
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }
        addLog(
            if (wasBusy) {
                "USB desconectado durante la operación; se canceló"
            } else {
                "Dispositivo USB desconectado"
            },
            if (wasBusy) LogLevel.ERROR else LogLevel.WARN
        )
    }

    private fun modeFor(device: OtgDevice, preferred: UsbMode): UsbMode {
        return when {
            device.supports(preferred) -> preferred
            device.supportsFastboot -> UsbMode.FASTBOOT
            else -> UsbMode.ADB
        }
    }

    private fun setReadyState(device: OtgDevice, mode: UsbMode) {
        state.update {
            if (it.busy) return@update it
            val alreadyConnected = when (mode) {
                UsbMode.FASTBOOT -> it.fastbootConnected
                UsbMode.ADB -> it.adbConnected
            }
            if (alreadyConnected && it.selectedDeviceId == device.device.deviceId) {
                return@update it
            }
            it.copy(
                selectedDeviceId = device.device.deviceId,
                mode = mode,
                isConnecting = false,
                fastbootConnected = false,
                adbConnected = false,
                fastbootStatus = if (mode == UsbMode.FASTBOOT) {
                    "Listo para conectar"
                } else {
                    "Sin conexión"
                },
                adbStatus = if (mode == UsbMode.ADB) {
                    "Listo para conectar"
                } else {
                    "Sin conexión"
                },
                maxDownloadSize = null,
                product = null,
                currentSlot = null
            )
        }
    }

    private fun requestPermissionOnce(device: UsbDevice) {
        if (!permissionRequestedIds.add(device.deviceId)) return
        usbOtgManager.requestPermission(device)
    }

    private fun connectInternal(device: OtgDevice, mode: UsbMode) {
        if (state.value.busy) {
            addLog("Hay una operación en curso; no se reconecta", LogLevel.WARN)
            return
        }
        if (!usbOtgManager.hasPermission(device.device)) {
            requestPermissionOnce(device.device)
            return
        }

        lastAttemptedDeviceId = device.device.deviceId
        operationJob?.cancel()
        operationJob = viewModelScope.launch {
            state.update {
                it.copy(
                    busy = true,
                    isConnecting = true,
                    mode = mode,
                    fastbootConnected = false,
                    adbConnected = false,
                    fastbootStatus = if (mode == UsbMode.FASTBOOT) {
                        "Conectando…"
                    } else {
                        "Sin conexión"
                    },
                    adbStatus = if (mode == UsbMode.ADB) {
                        "Conectando…"
                    } else {
                        "Sin conexión"
                    },
                    maxDownloadSize = null,
                    product = null,
                    currentSlot = null
                )
            }

            try {
                closeEngines()
                when (mode) {
                    UsbMode.FASTBOOT -> {
                        fastboot.connect(device.device)
                        val info = fastboot.queryDeviceInfo()
                        state.update {
                            it.copy(
                                fastbootConnected = true,
                                fastbootStatus = "Conectado",
                                maxDownloadSize = info.maxDownloadSize,
                                product = info.product,
                                currentSlot = info.currentSlot
                            )
                        }
                        addLog(
                            "Fastboot listo · ${info.product ?: "dispositivo"}",
                            LogLevel.OK
                        )
                    }

                    UsbMode.ADB -> {
                        val banner = adb.connect(device.device)
                        state.update {
                            it.copy(
                                adbConnected = true,
                                adbStatus = "Conectado"
                            )
                        }
                        addLog("ADB listo · $banner", LogLevel.OK)
                    }
                }
            } catch (cancelled: CancellationException) {
                addLog("Conexión cancelada", LogLevel.WARN)
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message ?: error.javaClass.simpleName
                addLog("Error conectando ${mode.label}: $detail", LogLevel.ERROR)
                closeEngines()
                state.update {
                    it.copy(
                        fastbootConnected = false,
                        adbConnected = false,
                        fastbootStatus = if (mode == UsbMode.FASTBOOT) {
                            "Error: $detail"
                        } else {
                            it.fastbootStatus
                        },
                        adbStatus = if (mode == UsbMode.ADB) {
                            "Error: $detail"
                        } else {
                            it.adbStatus
                        }
                    )
                }
            } finally {
                state.update { it.copy(busy = false, isConnecting = false) }
            }
        }
    }

    private suspend fun ensureFastboot(device: OtgDevice) {
        if (state.value.fastbootConnected && fastboot.isConnected) return
        if (!usbOtgManager.hasPermission(device.device)) {
            throw IllegalStateException("Permiso USB pendiente")
        }
        adb.close()
        state.update {
            it.copy(
                fastbootStatus = "Conectando…",
                adbConnected = false,
                adbStatus = "Sin conexión"
            )
        }
        fastboot.connect(device.device)
        val info = fastboot.queryDeviceInfo()
        state.update {
            it.copy(
                fastbootConnected = true,
                fastbootStatus = "Conectado",
                maxDownloadSize = info.maxDownloadSize,
                product = info.product,
                currentSlot = info.currentSlot
            )
        }
    }

    private suspend fun ensureAdb(device: OtgDevice) {
        if (state.value.adbConnected && adb.isConnected) return
        if (!usbOtgManager.hasPermission(device.device)) {
            throw IllegalStateException("Permiso USB pendiente")
        }
        fastboot.close()
        state.update {
            it.copy(
                adbStatus = "Conectando…",
                fastbootConnected = false,
                fastbootStatus = "Sin conexión"
            )
        }
        val banner = adb.connect(device.device)
        state.update { it.copy(adbConnected = true, adbStatus = "Conectado") }
        addLog("ADB listo · $banner", LogLevel.OK)
    }

    private fun closeEngines() {
        fastboot.close()
        adb.close()
    }

    private fun addLog(message: String, level: LogLevel = LogLevel.INFO) {
        val line = LogLine(
            id = nextLogId.incrementAndGet(),
            time = LocalTime.now().format(TIME_FORMAT),
            level = level,
            message = message
        )
        state.update { current ->
            val logs = if (current.logs.size >= MAX_LOGS) {
                current.logs.drop(current.logs.size - MAX_LOGS + 1) + line
            } else {
                current.logs + line
            }
            current.copy(logs = logs)
        }
    }

    override fun onCleared() {
        usbOtgManager.stop()
        operationJob?.cancel()
        closeEngines()
        super.onCleared()
    }
}
