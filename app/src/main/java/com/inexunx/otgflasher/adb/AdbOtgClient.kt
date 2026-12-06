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
        private const val IO_TIMEOUT_MS = 500
        private const val HEADER_STALL_TIMEOUT_MS = 10_000L
        private const val HANDSHAKE_IDLE_TIMEOUT_MS = 30_000L
        private const val AUTH_WAIT_TIMEOUT_MS = 300_000L
        private const val RX_BUFFER_SIZE = 64 * 1024
        private const val WRITE_CHUNK = 16384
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
    private var consecutiveReadErrors = 0

    private val rxBuffer = ByteArray(RX_BUFFER_SIZE)
    private var rxPos = 0
    private var rxLen = 0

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
        if (!opened.claimInterface(claimedInterface, true)) {
            opened.close()
            throw AdbException("No se pudo reclamar la interfaz ADB")
        }

        connection = opened
        this@AdbOtgClient.usbInterface = claimedInterface
        inputEndpoint = endpoints.input
        outputEndpoint = endpoints.output
        sessionReady = false
        nextLocalId = 0
        consecutiveReadErrors = 0
        rxPos = 0
        rxLen = 0

        log(
            String.format(
                Locale.US,
                "ADB: interfaz %d reclamada (IN=0x%02X, OUT=0x%02X)",
                claimedInterface.id,
                endpoints.input.address,
                endpoints.output.address
            )
        )

        mutex.withLock {
            handshake()
        }
    }

    private suspend fun handshake(): String {
        val adbKeys = keys
        if (adbKeys.generated) {
            log("ADB: clave RSA generada en el almacenamiento privado de la app")
        }
        log("ADB: clave ${adbKeys.fingerprint}")

        sendMessage(
            AdbProtocol.A_CNXN,
            AdbProtocol.A_VERSION,
            AdbProtocol.MAX_DATA,
            "host::\u0000".toByteArray(Charsets.US_ASCII)
        )

        var deadline = SystemClock.elapsedRealtime() + HANDSHAKE_IDLE_TIMEOUT_MS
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

            val message = readMessage(1000) ?: continue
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
                    deadline = SystemClock.elapsedRealtime() + AUTH_WAIT_TIMEOUT_MS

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
                                adbKeys.sign(message.payload)
                            )
                            signatureSent = true
                            log("ADB: firma RSA enviada")
                        }

                        !publicKeySent -> {
                            sendMessage(
                                AdbProtocol.A_AUTH,
                                AdbProtocol.AUTH_RSAPUBLICKEY,
                                0,
                                adbKeys.publicKeyPayload
                            )
                            publicKeySent = true
                            log("ADB: firma no aceptada; clave pública enviada")
                        }

                        else -> throw AdbAuthException(
                            "ADB rechazó la identidad. Elimina la autorización USB del " +
                                "dispositivo y vuelve a conectar."
                        )
                    }
                }

                AdbProtocol.A_STLS -> throw AdbException(
                    "El dispositivo exige ADB sobre TLS, que esta app no implementa"
                )
            }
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
        payload: ByteArray
    ) {
        if (payload.size > AdbProtocol.MAX_ACCEPTED_PAYLOAD) {
            throw AdbException("Payload ADB demasiado grande")
        }
        val crc = if (payload.isEmpty()) 0L else AdbProtocol.checksum(payload)
        val header = AdbProtocol.encodeHeader(command, arg0, arg1, payload.size, crc)

        val packet = if (payload.isEmpty()) {
            header
        } else {
            ByteArray(AdbProtocol.HEADER_SIZE + payload.size).also {
                System.arraycopy(header, 0, it, 0, AdbProtocol.HEADER_SIZE)
                System.arraycopy(
                    payload,
                    0,
                    it,
                    AdbProtocol.HEADER_SIZE,
                    payload.size
                )
            }
        }
        writeFully(packet)
    }

    private fun writeFully(bytes: ByteArray) {
        val conn = connection ?: throw AdbException("USB cerrado")
        val endpoint = outputEndpoint ?: throw AdbException("Endpoint OUT no disponible")
        var written = 0
        while (written < bytes.size) {
            val chunk = minOf(WRITE_CHUNK, bytes.size - written)
            val sent = conn.bulkTransfer(endpoint, bytes, written, chunk, 5000)
            if (sent <= 0) {
                throw AdbException("Error escribiendo Bulk OUT ADB ($sent)")
            }
            written += sent
        }
    }

    /**
     * Returns null when no bytes arrive during the poll window. Once a header is
     * available, the full message is read with a hard stall timeout.
     */
    private fun readMessage(pollTimeoutMs: Int): AdbProtocol.Message? {
        if (!awaitData(pollTimeoutMs)) return null

        val headerBytes = readExact(AdbProtocol.HEADER_SIZE)
        val header = try {
            AdbProtocol.decodeHeader(headerBytes)
        } catch (t: Throwable) {
            throw AdbException("Cabecera ADB inválida: ${t.message}", t)
        }

        if (header.dataLength < 0 || header.dataLength > AdbProtocol.MAX_ACCEPTED_PAYLOAD) {
            throw AdbException("Longitud ADB inválida: ${header.dataLength}")
        }

        val payload = if (header.dataLength == 0) {
            ByteArray(0)
        } else {
            readExact(header.dataLength)
        }

        if (header.dataCrc != 0L && header.dataCrc != AdbProtocol.checksum(payload)) {
            throw AdbException("CRC ADB inválido")
        }

        return AdbProtocol.Message(
            command = header.command,
            arg0 = header.arg0,
            arg1 = header.arg1,
            payload = payload
        )
    }

    private fun awaitData(timeoutMs: Int): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (rxPos < rxLen) return true
            if (fillRx()) return true
        }
        return false
    }

    private fun readExact(length: Int): ByteArray {
        val out = ByteArray(length)
        var copied = 0
        var lastProgress = SystemClock.elapsedRealtime()

        while (copied < length) {
            if (rxPos >= rxLen) {
                if (fillRx()) {
                    lastProgress = SystemClock.elapsedRealtime()
                } else if (
                    SystemClock.elapsedRealtime() - lastProgress > HEADER_STALL_TIMEOUT_MS
                ) {
                    throw AdbTimeoutException("Timeout leyendo mensaje ADB")
                }
                continue
            }

            val take = minOf(length - copied, rxLen - rxPos)
            System.arraycopy(rxBuffer, rxPos, out, copied, take)
            rxPos += take
            copied += take
        }
        return out
    }

    private fun fillRx(): Boolean {
        val conn = connection ?: throw AdbException("USB cerrado")
        val endpoint = inputEndpoint ?: throw AdbException("Endpoint IN no disponible")
        rxPos = 0
        rxLen = 0

        val read = conn.bulkTransfer(endpoint, rxBuffer, 0, rxBuffer.size, IO_TIMEOUT_MS)
        if (read < 0) {
            consecutiveReadErrors++
            if (consecutiveReadErrors >= 5) {
                throw AdbException("Lectura USB ADB falló ($read)")
            }
            return false
        }
        consecutiveReadErrors = 0
        if (read == 0) return false
        rxLen = read
        return true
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
        rxPos = 0
        rxLen = 0
        consecutiveReadErrors = 0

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
