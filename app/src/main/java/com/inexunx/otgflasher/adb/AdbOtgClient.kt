package com.inexunx.otgflasher.adb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.inexunx.otgflasher.usb.UsbInterfaceMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

open class AdbException(message: String, cause: Throwable? = null) : IOException(message, cause)

class AdbAuthException(message: String) : AdbException(message)

class AdbTimeoutException(message: String) : AdbException(message)

/**
 * ADB host over USB OTG.
 *
 * Includes the RSA authentication dance, device authorization wait, and a legacy
 * shell stream (shell:<command>) with explicit OKAY/CLSE flow-control.
 */
class AdbOtgClient(
    private val usbManager: UsbManager,
    storageDir: File,
    private val log: (String) -> Unit
) {

    companion object {
        private const val HANDSHAKE_SEND_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_RESPONSE_TIMEOUT_MS = 15_000L
        private const val READ_TIMEOUT_MS = 5_000
        private const val WRITE_TIMEOUT_MS = 5_000
        private const val DISCARD_TIMEOUT_MS = 100
        private const val DISCARD_MAX_PACKETS = 32
        private const val PROMPT_LOG_INTERVAL_MS = 10_000L
    }

    private val keys: AdbKeys by lazy { AdbKeys.loadOrCreate(storageDir) }
    private val mutex = Mutex()

    @Volatile
    private var connection: UsbDeviceConnection? = null

    @Volatile
    private var usbInterface: UsbInterface? = null

    @Volatile
    private var inputEndpoint: UsbEndpoint? = null

    @Volatile
    private var outputEndpoint: UsbEndpoint? = null

    @Volatile
    private var sessionReady = false

    private var nextLocalId = 0

    val isConnected: Boolean
        get() = sessionReady

    suspend fun connect(device: UsbDevice): String = withContext(Dispatchers.IO) {
        close()
        val claimedInterface = UsbInterfaceMatcher.findAdb(device)
            ?: throw AdbException("El dispositivo no expone una interfaz ADB (255/66/1)")
        val endpoints = UsbInterfaceMatcher.findBulkEndpoints(claimedInterface)
            ?: throw AdbException("La interfaz ADB no tiene endpoints Bulk IN/OUT")

        val opened = usbManager.openDevice(device)
            ?: throw AdbException("No se pudo abrir el dispositivo USB")

        connection = opened
        this@AdbOtgClient.usbInterface = claimedInterface
        inputEndpoint = endpoints.input
        outputEndpoint = endpoints.output
        sessionReady = false
        nextLocalId = 0

        try {
            mutex.withLock {
                handshake()
            }
        } catch (failure: Throwable) {
            log("ADB: conexión fallida: ${failure.message ?: failure.javaClass.simpleName}")
            close()
            throw failure
        }
    }

    private suspend fun handshake(): String {
        val adbKeys = keys
        if (adbKeys.generated) {
            log("ADB: clave RSA generada en el almacenamiento privado de la app")
        }
        log("ADB: clave ${adbKeys.fingerprint}")

        val conn = connection ?: throw AdbException("USB cerrado")
        val adbInterface = usbInterface
            ?: throw AdbException("Interfaz ADB no disponible")
        val input = inputEndpoint ?: throw AdbException("Endpoint IN no disponible")
        val output = outputEndpoint ?: throw AdbException("Endpoint OUT no disponible")

        if (!conn.claimInterface(adbInterface, true)) {
            throw AdbException("No se pudo reclamar la interfaz ADB")
        }
        log(
            String.format(
                Locale.US,
                "ADB: interfaz %d reclamada (IN=0x%02X, OUT=0x%02X)",
                adbInterface.id,
                input.address,
                output.address
            )
        )
        discardResidualPackets()

        sendMessage(
            AdbProtocol.A_CNXN,
            AdbProtocol.A_VERSION,
            AdbProtocol.MAX_DATA,
            "host::\u0000".toByteArray(Charsets.US_ASCII),
            HANDSHAKE_SEND_TIMEOUT_MS
        )

        var deadline = SystemClock.elapsedRealtime() + HANDSHAKE_RESPONSE_TIMEOUT_MS
        var signatureSent = false
        var publicKeySent = false
        var lastPromptLog = 0L

        while (true) {
            currentCoroutineContext().ensureActive()
            val now = SystemClock.elapsedRealtime()
            if (now > deadline) {
                throw AdbTimeoutException(
                    if (lastPromptLog > 0L) {
                        "La autorización ADB no se completó en el dispositivo"
                    } else {
                        "Sin respuesta del dispositivo ADB"
                    }
                )
            }

            val remaining = (deadline - now).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val message = readMessage(remaining) ?: throw AdbTimeoutException(
                "Sin respuesta ADB durante CNXN/AUTH (lectura USB devolvió -1)"
            )

            when (message.command) {
                AdbProtocol.A_CNXN -> {
                    sessionReady = true
                    val banner = String(message.payload, Charsets.UTF_8)
                        .trimEnd('\u0000')
                        .ifBlank { "device" }
                    log("ADB: conexión establecida · $banner")
                    return banner
                }

                AdbProtocol.A_AUTH -> {
                    if (message.arg0 != AdbProtocol.AUTH_TOKEN) continue

                    if (now - lastPromptLog >= PROMPT_LOG_INTERVAL_MS) {
                        log("ADB: autoriza la depuración USB en la pantalla del dispositivo…")
                        lastPromptLog = now
                    }

                    when {
                        !signatureSent -> {
                            sendMessage(
                                AdbProtocol.A_AUTH,
                                AdbProtocol.AUTH_SIGNATURE,
                                0,
                                adbKeys.sign(message.payload),
                                HANDSHAKE_SEND_TIMEOUT_MS
                            )
                            signatureSent = true
                            deadline = SystemClock.elapsedRealtime() +
                                HANDSHAKE_RESPONSE_TIMEOUT_MS
                            log("ADB: firma RSA enviada")
                        }

                        !publicKeySent -> {
                            sendMessage(
                                AdbProtocol.A_AUTH,
                                AdbProtocol.AUTH_RSAPUBLICKEY,
                                0,
                                adbKeys.publicKeyPayload,
                                HANDSHAKE_SEND_TIMEOUT_MS
                            )
                            publicKeySent = true
                            deadline = SystemClock.elapsedRealtime() +
                                HANDSHAKE_RESPONSE_TIMEOUT_MS
                            log("ADB: firma no aceptada; clave pública enviada")
                        }

                        else -> {
                            log("ADB: esperando autorización USB en el dispositivo…")
                        }
                    }
                }

                AdbProtocol.A_STLS -> throw AdbException(
                    "El dispositivo exige ADB sobre TLS, que esta app no implementa"
                )
            }
        }
    }

    private fun discardResidualPackets() {
        val conn = connection ?: return
        val endpoint = inputEndpoint ?: return
        val scratch = ByteArray(512)
        repeat(DISCARD_MAX_PACKETS) {
            val read = runCatching {
                conn.bulkTransfer(
                    endpoint,
                    scratch,
                    0,
                    scratch.size,
                    DISCARD_TIMEOUT_MS
                )
            }.getOrDefault(-1)
            if (read <= 0) return
        }
    }

    suspend fun shell(command: String, timeoutMs: Long = 20_000L): String =
        withContext(Dispatchers.IO) {
            if (command.isBlank()) throw AdbException("Comando shell vacío")
            mutex.withLock {
                ensureReady()
                shellLocked(command, timeoutMs)
            }
        }

    suspend fun reboot(command: String) = withContext(Dispatchers.IO) {
        try {
            shell(command, 8_000L)
            log("ADB: '$command' enviado")
        } catch (timeout: AdbTimeoutException) {
            log("ADB: '$command' enviado; el dispositivo puede estar reiniciando")
        }
    }

    private suspend fun shellLocked(command: String, timeoutMs: Long): String {
        val localId = allocateLocalId()
        sendMessage(
            AdbProtocol.A_OPEN,
            localId,
            0,
            ("shell:$command\u0000").toByteArray(Charsets.UTF_8)
        )

        var remoteId = 0
        var opened = false
        var lastLineLog = 0L
        val output = StringBuilder()
        val pendingLine = StringBuilder()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs

        while (true) {
            currentCoroutineContext().ensureActive()
            if (SystemClock.elapsedRealtime() > deadline) {
                closeStream(localId, remoteId)
                throw AdbTimeoutException(
                    "Tiempo de espera agotado ejecutando 'shell:$command'"
                )
            }

            val message = readMessage(500) ?: continue
            when (message.command) {
                AdbProtocol.A_OKAY -> {
                    if (message.arg1 == localId && !opened) {
                        opened = true
                        remoteId = message.arg0
                        log("ADB: shell:$command abierto (id $remoteId)")
                    }
                }

                AdbProtocol.A_WRTE -> {
                    if (message.arg1 != localId) continue
                    if (!opened) {
                        opened = true
                        remoteId = message.arg0
                    }
                    if (remoteId == 0 || message.arg0 == remoteId) {
                        val text = String(message.payload, Charsets.UTF_8)
                        output.append(text)
                        lastLineLog = appendCompleteLines(pendingLine, text, lastLineLog)
                        sendMessage(AdbProtocol.A_OKAY, localId, remoteId, ByteArray(0))
                    }
                }

                AdbProtocol.A_CLSE -> {
                    if (message.arg1 != localId) continue
                    if (!opened) {
                        closeStream(localId, 0)
                        throw AdbException("El dispositivo rechazó 'shell:$command'")
                    }
                    if (remoteId == 0) remoteId = message.arg0
                    if (pendingLine.isNotEmpty()) {
                        log("adb: $pendingLine")
                        pendingLine.clear()
                    }
                    closeStream(localId, remoteId)
                    return output.toString()
                }

                AdbProtocol.A_STLS -> throw AdbException(
                    "El dispositivo exige ADB sobre TLS, que esta app no implementa"
                )
            }
        }
    }

    private fun appendCompleteLines(
        pending: StringBuilder,
        text: String,
        lastLog: Long
    ): Long {
        pending.append(text)
        var last = lastLog
        while (true) {
            val newline = pending.indexOf("\n")
            if (newline < 0) break
            val line = pending.substring(0, newline).trimEnd('\r')
            pending.delete(0, newline + 1)
            if (line.isNotBlank()) {
                log("adb: $line")
                last = SystemClock.elapsedRealtime()
            }
        }
        if (pending.length > 4096) {
            log("adb: $pending")
            pending.clear()
            last = SystemClock.elapsedRealtime()
        }
        return last
    }

    private fun closeStream(localId: Int, remoteId: Int) {
        if (remoteId == 0) return
        runCatching {
            sendMessage(AdbProtocol.A_CLSE, localId, remoteId, ByteArray(0))
        }
    }

    private fun allocateLocalId(): Int {
        nextLocalId = if (nextLocalId >= Int.MAX_VALUE - 1) 1 else nextLocalId + 1
        return nextLocalId
    }

    private fun ensureReady() {
        if (!sessionReady || connection == null) {
            throw AdbException("ADB no está conectado")
        }
    }

    private fun sendMessage(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray,
        writeTimeoutMs: Int = WRITE_TIMEOUT_MS
    ) {
        if (payload.size > AdbProtocol.MAX_ACCEPTED_PAYLOAD) {
            throw AdbException("Payload ADB demasiado grande")
        }
        val crc = if (payload.isEmpty()) 0L else AdbProtocol.checksum(payload)
        val conn = connection ?: throw AdbException("USB cerrado")
        val endpoint = outputEndpoint ?: throw AdbException("Endpoint OUT no disponible")
        val header = AdbProtocol.encodeHeader(command, arg0, arg1, payload.size, crc)

        writeBytes(header, 0, AdbProtocol.HEADER_SIZE, writeTimeoutMs)

        if (payload.isNotEmpty()) {
            writeBytes(payload, 0, payload.size, writeTimeoutMs)
            val maxPacketSize = endpoint.maxPacketSize
            if (maxPacketSize > 0 && payload.size % maxPacketSize == 0) {
                val sent = conn.bulkTransfer(
                    endpoint,
                    ByteArray(0),
                    0,
                    writeTimeoutMs
                )
                if (sent < 0) {
                    throw AdbException("Error enviando ZLP ADB ($sent)")
                }
            }
        }
    }

    private fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int
    ) {
        val conn = connection ?: throw AdbException("USB cerrado")
        val endpoint = outputEndpoint ?: throw AdbException("Endpoint OUT no disponible")
        var written = 0
        while (written < length) {
            val sent = try {
                conn.bulkTransfer(
                    endpoint,
                    bytes,
                    offset + written,
                    length - written,
                    timeoutMs
                )
            } catch (failure: Throwable) {
                throw AdbException(
                    "Error escribiendo Bulk OUT ADB: ${failure.message}",
                    failure
                )
            }
            if (sent <= 0) {
                throw AdbException("Error escribiendo Bulk OUT ADB ($sent)")
            }
            written += sent
        }
    }

    /**
     * Returns null when no header bytes arrive during the poll window. The header
     * is always read separately from its payload, never as one generic packet.
     */
    private fun readMessage(pollTimeoutMs: Int): AdbProtocol.Message? {
        val headerBuffer = ByteBuffer
            .allocate(AdbProtocol.HEADER_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
        val headerBytes = headerBuffer.array()
        if (!readHeader(headerBytes, pollTimeoutMs)) return null

        val command = headerBuffer.getInt(0)
        val magic = headerBuffer.getInt(20)
        if (magic != command.inv()) {
            throw AdbException("Magic ADB inválido")
        }

        val arg0 = headerBuffer.getInt(4)
        val arg1 = headerBuffer.getInt(8)
        val dataLength = headerBuffer.getInt(12)
        val dataCrc = headerBuffer.getInt(16).toLong() and 0xFFFFFFFFL

        if (dataLength < 0 || dataLength > AdbProtocol.MAX_ACCEPTED_PAYLOAD) {
            throw AdbException("Longitud ADB inválida: $dataLength")
        }

        val payload = if (dataLength == 0) {
            ByteArray(0)
        } else {
            readPayload(dataLength, maxOf(pollTimeoutMs, READ_TIMEOUT_MS))
        }

        if (dataCrc != 0L && dataCrc != AdbProtocol.checksum(payload)) {
            throw AdbException("CRC ADB inválido")
        }

        return AdbProtocol.Message(
            command = command,
            arg0 = arg0,
            arg1 = arg1,
            payload = payload
        )
    }

    private fun readHeader(headerBytes: ByteArray, timeoutMs: Int): Boolean {
        var copied = 0
        while (copied < headerBytes.size) {
            val read = bulkRead(
                headerBytes,
                copied,
                headerBytes.size - copied,
                timeoutMs
            )
            if (read <= 0) {
                if (copied == 0) return false
                throw AdbException(
                    "Lectura USB ADB incompleta en cabecera ($copied/${headerBytes.size}): $read"
                )
            }
            copied += read
        }
        return true
    }

    private fun readPayload(length: Int, timeoutMs: Int): ByteArray {
        val payload = ByteArray(length)
        var copied = 0
        while (copied < length) {
            val read = bulkRead(payload, copied, length - copied, timeoutMs)
            if (read <= 0) {
                throw AdbTimeoutException(
                    "Lectura USB ADB falló ($read) leyendo payload de $length bytes"
                )
            }
            copied += read
        }
        return payload
    }

    private fun bulkRead(
        buffer: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int
    ): Int {
        val conn = connection ?: throw AdbException("USB cerrado")
        val endpoint = inputEndpoint ?: throw AdbException("Endpoint IN no disponible")
        return try {
            conn.bulkTransfer(endpoint, buffer, offset, length, timeoutMs)
        } catch (failure: Throwable) {
            throw AdbException(
                "Lectura USB ADB falló: ${failure.message}",
                failure
            )
        }
    }

    fun close() {
        sessionReady = false
        val conn = connection
        val intf = usbInterface
        connection = null
        usbInterface = null
        inputEndpoint = null
        outputEndpoint = null
        nextLocalId = 0

        try {
            if (conn != null && intf != null) {
                conn.releaseInterface(intf)
            }
        } catch (_: Throwable) {
            // Interface may already be detached.
        }
        try {
            conn?.close()
        } catch (_: Throwable) {
            // Connection may already be gone.
        }
    }
}
