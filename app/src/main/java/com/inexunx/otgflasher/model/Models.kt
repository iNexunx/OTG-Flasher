package com.inexunx.otgflasher.model

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import java.util.Locale

enum class UsbMode {
    FASTBOOT,
    ADB;

    val label: String
        get() = when (this) {
            FASTBOOT -> "Fastboot"
            ADB -> "ADB"
        }
}

enum class LogLevel {
    INFO,
    OK,
    WARN,
    ERROR,
    DEVICE
}

data class LogLine(
    val id: Long,
    val time: String,
    val level: LogLevel,
    val message: String
)

data class OtgDevice(
    val device: UsbDevice,
    val adbInterface: UsbInterface?,
    val fastbootInterface: UsbInterface?,
    val hasPermission: Boolean
) {
    val supportsAdb: Boolean get() = adbInterface != null
    val supportsFastboot: Boolean get() = fastbootInterface != null
    val supported: Boolean get() = supportsAdb || supportsFastboot

    fun supports(mode: UsbMode): Boolean = when (mode) {
        UsbMode.ADB -> supportsAdb
        UsbMode.FASTBOOT -> supportsFastboot
    }

    val displayName: String
        get() = buildString {
            append(device.productName?.takeIf { it.isNotBlank() }
                ?: device.manufacturerName?.takeIf { it.isNotBlank() }
                ?: "Dispositivo USB")
            append(" · ")
            append(String.format(Locale.US, "%04X:%04X", device.vendorId, device.productId))
        }
}

data class FastbootInfo(
    val maxDownloadSize: Long,
    val product: String?,
    val currentSlot: String?
)

enum class FastbootReboot(val command: String, val label: String) {
    SYSTEM("reboot", "Sistema"),
    BOOTLOADER("reboot-bootloader", "Bootloader"),
    RECOVERY("reboot-recovery", "Recovery"),
    FASTBOOTD("reboot-fastboot", "Fastbootd")
}

enum class AdbReboot(val command: String, val label: String) {
    SYSTEM("reboot", "Sistema"),
    BOOTLOADER("reboot bootloader", "Bootloader"),
    RECOVERY("reboot recovery", "Recovery"),
    FASTBOOTD("reboot fastboot", "Fastbootd")
}

data class UiState(
    val devices: List<OtgDevice> = emptyList(),
    val selectedDeviceId: Int? = null,
    val mode: UsbMode = UsbMode.FASTBOOT,
    val logs: List<LogLine> = emptyList(),
    val selectedFilePath: String? = null,
    val partition: String = "boot",
    val customPartition: String = "",
    val shellCommand: String = "",
    val allFilesAccess: Boolean = false,
    val busy: Boolean = false,
    val isConnecting: Boolean = false,
    val fastbootConnected: Boolean = false,
    val adbConnected: Boolean = false,
    val fastbootStatus: String = "Sin conexión",
    val adbStatus: String = "Sin conexión",
    val maxDownloadSize: Long? = null,
    val product: String? = null,
    val currentSlot: String? = null
) {
    val selectedDevice: OtgDevice?
        get() = devices.firstOrNull { it.device.deviceId == selectedDeviceId }

    val activePartition: String
        get() = customPartition.trim().ifBlank { partition }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.US, "%.1f %s", value, units[unit])
}
