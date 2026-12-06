package com.inexunx.otgflasher.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.inexunx.otgflasher.model.OtgDevice

/**
 * Owns USB OTG discovery and permission flow.
 *
 * Detection does not depend on a single broadcast: every entry of UsbManager.deviceList
 * is scanned and each configuration/interface is inspected for ADB/Fastboot signatures.
 */
class UsbOtgManager(
    private val context: Context,
    private val onDevices: (List<OtgDevice>) -> Unit,
    private val onPermissionResult: (UsbDevice, Boolean) -> Unit,
    private val onAttached: (UsbDevice) -> Unit,
    private val onDetached: (UsbDevice) -> Unit,
    private val onLog: (String) -> Unit
) {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.inexunx.otgflasher.USB_PERMISSION"
    }

    val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = intent.usbDevice()
                    val granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED,
                        false
                    )
                    if (device == null) {
                        onLog("Resultado de permiso USB sin dispositivo asociado")
                        return
                    }
                    onLog(
                        if (granted) "Permiso USB concedido: ${device.deviceName}"
                        else "Permiso USB denegado: ${device.deviceName}"
                    )
                    onPermissionResult(device, granted)
                    refresh()
                }

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = intent.usbDevice()
                    onLog("USB OTG conectado${device?.let { ": ${it.deviceName}" } ?: ""}")
                    refresh()
                    if (device != null) onAttached(device)
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = intent.usbDevice()
                    onLog("USB OTG desconectado${device?.let { ": ${it.deviceName}" } ?: ""}")
                    if (device != null) onDetached(device)
                    refresh()
                }
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        registered = true
        refresh()
    }

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver already unregistered by the framework.
        }
        registered = false
    }

    fun refresh() {
        onDevices(scan())
    }

    fun scan(): List<OtgDevice> {
        val devices = try {
            usbManager.deviceList.values.toList()
        } catch (t: Throwable) {
            onLog("Error enumerando USB: ${t.message ?: t.javaClass.simpleName}")
            return emptyList()
        }

        return devices
            .map { device ->
                OtgDevice(
                    device = device,
                    adbInterface = UsbInterfaceMatcher.findAdb(device),
                    fastbootInterface = UsbInterfaceMatcher.findFastboot(device),
                    hasPermission = usbManager.hasPermission(device)
                )
            }
            .sortedWith(
                compareBy<OtgDevice>(
                    { !it.supported },
                    { it.device.deviceName }
                )
            )
    }

    fun requestPermission(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            onPermissionResult(device, true)
            refresh()
            return
        }

        val permissionIntent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            permissionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        )
        onLog("Solicitando permiso USB para ${device.deviceName}…")
        usbManager.requestPermission(device, pendingIntent)
    }

    fun openDevice(device: UsbDevice): UsbDeviceConnection? = usbManager.openDevice(device)

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    @Suppress("DEPRECATION")
    private fun Intent.usbDevice(): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }
}
