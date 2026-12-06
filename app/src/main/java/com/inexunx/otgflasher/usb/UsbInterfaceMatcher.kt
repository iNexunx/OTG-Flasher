package com.inexunx.otgflasher.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface

/**
 * Identifies ADB/Fastboot vendor-specific interfaces without assuming endpoint indexes.
 *
 * Both protocols live on class 255 / subclass 66:
 *  - ADB      -> protocol 1
 *  - Fastboot -> protocol 3
 */
object UsbInterfaceMatcher {

    private const val VENDOR_SPECIFIC_CLASS = 255
    private const val ANDROID_SUBCLASS = 66
    private const val ADB_PROTOCOL = 1
    private const val FASTBOOT_PROTOCOL = 3

    data class BulkEndpoints(
        val input: UsbEndpoint,
        val output: UsbEndpoint
    )

    fun findAdb(device: UsbDevice): UsbInterface? = find(device, ADB_PROTOCOL)

    fun findFastboot(device: UsbDevice): UsbInterface? = find(device, FASTBOOT_PROTOCOL)

    private fun find(device: UsbDevice, protocol: Int): UsbInterface? {
        // Explicitly walk every configuration and every interface.
        for (configIndex in 0 until device.configurationCount) {
            val configuration = device.getConfiguration(configIndex)
            for (interfaceIndex in 0 until configuration.interfaceCount) {
                val candidate = configuration.getInterface(interfaceIndex)
                if (matches(candidate, protocol)) return candidate
            }
        }

        // Aggregated fallback for devices that expose unexpected configuration layouts.
        for (interfaceIndex in 0 until device.interfaceCount) {
            val candidate = device.getInterface(interfaceIndex)
            if (matches(candidate, protocol)) return candidate
        }
        return null
    }

    private fun matches(candidate: UsbInterface, protocol: Int): Boolean {
        return candidate.interfaceClass == VENDOR_SPECIFIC_CLASS &&
            candidate.interfaceSubclass == ANDROID_SUBCLASS &&
            candidate.interfaceProtocol == protocol
    }

    fun findBulkEndpoints(usbInterface: UsbInterface): BulkEndpoints? {
        var input: UsbEndpoint? = null
        var output: UsbEndpoint? = null

        for (index in 0 until usbInterface.endpointCount) {
            val endpoint = usbInterface.getEndpoint(index)
            if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (endpoint.direction == UsbConstants.USB_DIR_IN && input == null) {
                input = endpoint
            } else if (endpoint.direction == UsbConstants.USB_DIR_OUT && output == null) {
                output = endpoint
            }
        }

        val resolvedInput = input ?: return null
        val resolvedOutput = output ?: return null
        if (resolvedInput.maxPacketSize <= 0 || resolvedOutput.maxPacketSize <= 0) return null
        return BulkEndpoints(resolvedInput, resolvedOutput)
    }
}
