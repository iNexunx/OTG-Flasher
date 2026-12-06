package com.inexunx.otgflasher.fastboot

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.inexunx.otgflasher.model.FastbootInfo
import com.inexunx.otgflasher.model.formatBytes
import com.inexunx.otgflasher.usb.UsbInterfaceMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale

class FastbootException(message: String) : IOException(message)

/**
 * Minimal, reliable host-side Fastboot implementation over USB OTG bulk endpoints.
 *
 * The protocol is host driven and synchronous. Every response is a single USB
 * bulk packet: a 4-byte ASCII status followed by an inline payload (or, for DATA,
 * an 8-digit hexadecimal size).
 */
class FastbootOtgEngine(
    private val usbManager: UsbManager,
    private val log: (String) -> Unit
) {

    companion object {
        private const val TRANSFER_CHUNK = 16384
        private const val RESPONSE_PACKET = 256
        private const val IO_TIMEOUT_MS = 1500
        private const val RESPONSE_TIMEOUT_MS = 120_000L
        private const val FALLBACK_MAX_DOWNLOAD = 64L * 1024 * 1024
        private const val MAX_DOWNLOAD_ADDRESSABLE = 0xFFFFFFFFL
    }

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
    private var maxDownloadSize: Long = 0L

    private var consecutiveReadErrors = 0

    val isConnected: Boolean
        get() = connection != null && inputEndpoint != null && outputEndpoint != null

    val maxDownload: Long
        get() = maxDownloadSize

    suspend fun connect(device: UsbDevice) = withContext(Dispatchers.IO) {
        close()
        val claimedInterface = UsbInterfaceMatcher.findFastboot(device)
            ?: throw FastbootException("El dispositivo no expone una interfaz Fastboot (255/66/3)")
        val endpoints = UsbInterfaceMatcher.findBulkEndpoints(claimedInterface)
            ?: throw FastbootException("La interfaz Fastboot no tiene endpoints Bulk IN/OUT")
        val opened = usbManager.openDevice(device)
            ?: throw FastbootException("No se pudo abrir el dispositivo USB")
        if (!opened.claimInterface(claimedInterface, true)) {
            opened.close()
            throw FastbootException("No se pudo reclamar la interfaz Fastboot")
        }

        connection = opened
        this@FastbootOtgEngine.usbInterface = claimedInterface
        inputEndpoint = endpoints.input
        outputEndpoint = endpoints.output
        consecutiveReadErrors = 0

        log(
            String.format(
                Locale.US,
                "Fastboot: interfaz %d reclamada (IN=0x%02X, OUT=0x%02X)",
                claimedInterface.id,
                endpoints.input.address,
                endpoints.output.address
            )
        )
    }

    suspend fun queryDeviceInfo(): FastbootInfo = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureConnected()

            val maxValue = runCatching { getVar("max-download-size") }.getOrNull()
            val resolvedMax = maxValue?.let(::parseSize)
            maxDownloadSize = when {
                resolvedMax != null && resolvedMax > 0 -> resolvedMax
                else -> {
                    log(
                        "Fastboot: no se pudo leer max-download-size; usando " +
                            formatBytes(FALLBACK_MAX_DOWNLOAD)
                    )
                    FALLBACK_MAX_DOWNLOAD
                }
            }
            log("Fastboot: max-download-size = ${formatBytes(maxDownloadSize)}")

            val product = runCatching { getVar("product") }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val currentSlot = runCatching { getVar("current-slot") }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }

            product?.let { log("Fastboot: product = $it") }
            currentSlot?.let { log("Fastboot: current-slot = $it") }

            runCatching { getVar("all") }
                .onFailure { log("Fastboot: getvar:all no disponible (${it.message})") }

            FastbootInfo(
                maxDownloadSize = maxDownloadSize,
                product = product,
                currentSlot = currentSlot
            )
        }
    }

    suspend fun flash(partition: String, file: File) = withContext(Dispatchers.IO) {
        if (partition.isBlank()) throw FastbootException("Partición vacía")
        if (!file.isFile) throw FastbootException("Archivo no encontrado: ${file.absolutePath}")
        val length = file.length()
        if (length <= 0L) throw FastbootException("El archivo está vacío")

        mutex.withLock {
            ensureConnected()

            if (maxDownloadSize <= 0L) {
                maxDownloadSize = runCatching { getVar("max-download-size") }
                    .getOrNull()
                    ?.let(::parseSize)
                    ?: FALLBACK_MAX_DOWNLOAD
            }

            val sparse = SparseImage.isSparse(file)
            log(
                "Imagen ${file.name}: ${formatBytes(length)} " +
                    "(${if (sparse) "Android Sparse" else "raw"})"
            )

            if (!sparse && length > maxDownloadSize) {
                throw FastbootException(
                    "Imagen raw de ${formatBytes(length)} supera max-download-size del " +
                        "dispositivo (${formatBytes(maxDownloadSize)}). Se canceló antes de " +
                        "enviar datos para evitar un fallo a ciegas."
                )
            }

            if (sparse && length > maxDownloadSize) {
                log("Sparse mayor que max-download-size: dividiendo en bloques válidos…")
                flashSparseInSlices(file, partition)
            } else {
                log("Enviando imagen completa a la partición '$partition'…")
                val progress = ProgressReporter(length, log)
                beginDownload(length)
                streamFile(file, progress)
                progress.finish()
                awaitOkay()
                sendCommand("flash:$partition")
                awaitOkay()
            }

            log("flash:$partition completado correctamente")
        }
    }

    suspend fun reboot(command: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureConnected()
            log("Fastboot: enviando '$command'")
            sendCommand(command)
            try {
                awaitTerminal()
            } catch (t: Throwable) {
                log("Fastboot: dispositivo reiniciando (${t.message ?: "sin respuesta"})")
            }
        }
    }

    private fun flashSparseInSlices(file: File, partition: String) {
        val slices = SparseImage.split(file, maxDownloadSize)
        log("Sparse dividido en ${slices.size} bloque(s)")
        val progress = ProgressReporter(file.length(), log)

        RandomAccessFile(file, "r").use { raf ->
            slices.forEachIndexed { index, slice ->
                log(
                    "Bloque sparse ${index + 1}/${slices.size}: " +
                        "${formatBytes(slice.totalSize)} · ${slice.chunks.size} chunks"
                )
                beginDownload(slice.totalSize)

                writeFully(
                    SparseImage.buildFileHeader(
                        blockSize = slice.blockSize,
                        totalBlocks = slice.totalBlocks,
                        totalChunks = slice.chunks.size
                    )
                )
                progress.add(SparseImage.FILE_HEADER_SIZE.toLong())

                for (chunk in slice.chunks) {
                    writeFully(SparseImage.buildChunkHeader(chunk))
                    progress.add(SparseImage.CHUNK_HEADER_SIZE.toLong())

                    if (chunk.dataLength > 0L) {
                        raf.seek(chunk.dataOffset)
                        var remaining = chunk.dataLength
                        val buffer = ByteArray(TRANSFER_CHUNK)
                        while (remaining > 0L) {
                            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                            val read = raf.read(buffer, 0, toRead)
                            if (read <= 0) {
                                throw FastbootException("Lectura sparse truncada")
                            }
                            writeFully(buffer, 0, read)
                            progress.add(read.toLong())
                            remaining -= read
                        }
                    }
                }

                awaitOkay()
                sendCommand("flash:$partition")
                awaitOkay()
            }
        }
        progress.finish()
    }

    private fun beginDownload(size: Long) {
        if (size <= 0L) throw FastbootException("Tamaño de descarga inválido")
        if (size > MAX_DOWNLOAD_ADDRESSABLE) {
            throw FastbootException("La imagen excede el direccionamiento de 32 bits de Fastboot")
        }
        val hexSize = java.lang.Long.toHexString(size).padStart(8, '0')
        sendCommand("download:$hexSize")
        awaitTerminal(allowData = true)
    }

    private fun streamFile(file: File, progress: ProgressReporter) {
        val buffer = ByteArray(TRANSFER_CHUNK)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                writeFully(buffer, 0, read)
                progress.add(read.toLong())
            }
        }
    }

    private fun getVar(name: String): String {
        sendCommand("getvar:$name")
        val packet = awaitTerminal()
        if (packet.kind != PacketKind.OKAY) {
            throw FastbootException("getvar:$name devolvió ${packet.kind}")
        }
        return packet.payload.trim().trim('\u0000')
    }

    private fun parseSize(raw: String): Long? {
        val value = raw.trim()
            .substringAfter(':', raw)
            .trim()
            .trim('\u0000')
            .removeSurrounding("\"")
        if (value.isEmpty()) return null
        return try {
            if (value.startsWith("0x", ignoreCase = true)) {
                value.substring(2).toLong(16)
            } else {
                value.toLongOrNull() ?: value.toLongOrNull(16)
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun ensureConnected() {
        if (!isConnected) throw FastbootException("Fastboot no está conectado")
    }

    private fun sendCommand(command: String) {
        val bytes = command.toByteArray(Charsets.US_ASCII)
        if (bytes.isEmpty() || bytes.size > 4096) {
            throw FastbootException("Comando Fastboot inválido")
        }
        writeFully(bytes)
    }

    private fun writeFully(bytes: ByteArray) = writeFully(bytes, 0, bytes.size)

    private fun writeFully(bytes: ByteArray, offset: Int, length: Int) {
        val conn = connection ?: throw FastbootException("USB cerrado")
        val endpoint = outputEndpoint ?: throw FastbootException("Endpoint OUT no disponible")
        var written = 0
        while (written < length) {
            val chunk = minOf(TRANSFER_CHUNK, length - written)
            val sent = conn.bulkTransfer(endpoint, bytes, offset + written, chunk, 5000)
            if (sent <= 0) {
                throw FastbootException("Error escribiendo en Bulk OUT ($sent)")
            }
            written += sent
        }
    }

    private fun awaitOkay() {
        val packet = awaitTerminal()
        if (packet.kind != PacketKind.OKAY) {
            throw FastbootException("Se esperaba OKAY y se recibió ${packet.kind}")
        }
    }

    private fun awaitTerminal(allowData: Boolean = false): FastbootPacket {
        val conn = connection ?: throw FastbootException("USB cerrado")
        val endpoint = inputEndpoint ?: throw FastbootException("Endpoint IN no disponible")
        var lastActivity = SystemClock.elapsedRealtime()
        val packetBuffer = ByteArray(RESPONSE_PACKET)

        while (true) {
            if (SystemClock.elapsedRealtime() - lastActivity > RESPONSE_TIMEOUT_MS) {
                throw FastbootException("Timeout esperando respuesta Fastboot")
            }

            val read = conn.bulkTransfer(endpoint, packetBuffer, packetBuffer.size, IO_TIMEOUT_MS)
            if (read <= 0) {
                if (read < 0) {
                    consecutiveReadErrors++
                    if (consecutiveReadErrors >= 5) {
                        throw FastbootException("Lectura USB Fastboot falló ($read)")
                    }
                }
                continue
            }
            consecutiveReadErrors = 0

            val text = String(packetBuffer, 0, read, Charsets.US_ASCII).trimEnd('\u0000')
            if (text.length < 4) {
                log("Fastboot: respuesta USB demasiado corta")
                continue
            }

            val tag = text.substring(0, 4)
            val payload = text.substring(4)

            when (tag) {
                "INFO" -> {
                    log("bootloader: $payload")
                    lastActivity = SystemClock.elapsedRealtime()
                }

                "TEXT" -> {
                    log("bootloader: $payload")
                    lastActivity = SystemClock.elapsedRealtime()
                }

                "OKAY" -> return FastbootPacket(PacketKind.OKAY, payload)

                "FAIL" -> throw FastbootException(
                    payload.ifBlank { "El bootloader devolvió FAIL" }
                )

                "DATA" -> {
                    val size = payload.trim().toLongOrNull(16)
                    if (size == null) {
                        throw FastbootException("Respuesta DATA inválida: '$payload'")
                    }
                    if (allowData) return FastbootPacket(PacketKind.DATA, payload, size)
                    throw FastbootException("Respuesta DATA inesperada")
                }

                else -> throw FastbootException("Respuesta Fastboot desconocida: '$tag'")
            }
        }
    }

    fun close() {
        val conn = connection
        val intf = usbInterface
        connection = null
        usbInterface = null
        inputEndpoint = null
        outputEndpoint = null
        maxDownloadSize = 0L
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

    private enum class PacketKind { OKAY, DATA }

    private data class FastbootPacket(
        val kind: PacketKind,
        val payload: String,
        val dataSize: Long? = null
    )

    private class ProgressReporter(
        private val total: Long,
        private val log: (String) -> Unit
    ) {
        private var written = 0L
        private var lastPercent = -5

        fun add(bytes: Long) {
            if (bytes <= 0L) return
            written = (written + bytes).coerceAtMost(total)
            val percent = if (total <= 0L) 100 else ((written * 100L) / total).toInt()
            if (percent >= lastPercent + 5 || percent == 100) {
                lastPercent = percent
                log("Progreso de envío: $percent%")
            }
        }

        fun finish() {
            if (lastPercent < 100) {
                lastPercent = 100
                log("Progreso de envío: 100%")
            }
        }
    }
}
