package com.inexunx.otgflasher.fastboot

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Android sparse image reader/splitter.
 *
 * A large sparse image is split into independent sparse images, each small enough
 * for the bootloader's max-download-size. Raw chunk data is divided on block
 * boundaries so every generated sparse image remains valid.
 */
object SparseImage {

    const val MAGIC = 0xED26FF3AL
    const val CHUNK_RAW = 0xCAC1
    const val CHUNK_FILL = 0xCAC2
    const val CHUNK_DONT_CARE = 0xCAC3
    const val CHUNK_CRC32 = 0xCAC4

    const val FILE_HEADER_SIZE = 28
    const val CHUNK_HEADER_SIZE = 12

    data class Chunk(
        val type: Int,
        val blockCount: Long,
        val dataOffset: Long,
        val dataLength: Long
    )

    data class Slice(
        val blockSize: Long,
        val totalBlocks: Long,
        val chunks: List<Chunk>,
        val totalSize: Long
    )

    fun isSparse(file: File): Boolean {
        if (!file.isFile || file.length() < 4) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                readU32(magic, 0) == MAGIC
            }
        } catch (_: IOException) {
            false
        }
    }

    @Throws(IOException::class)
    fun split(file: File, maxDownloadSize: Long): List<Slice> {
        if (maxDownloadSize < FILE_HEADER_SIZE + CHUNK_HEADER_SIZE + 4L) {
            throw IOException("max-download-size demasiado pequeño para una imagen sparse")
        }
        if (file.length() < FILE_HEADER_SIZE) {
            throw IOException("Imagen sparse truncada")
        }

        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(FILE_HEADER_SIZE)
            raf.readFully(header)

            if (readU32(header, 0) != MAGIC) {
                throw IOException("La imagen no es Android Sparse")
            }
            val major = readU16(header, 4)
            if (major != 1) {
                throw IOException("Versión sparse no soportada: $major")
            }

            val fileHeaderSize = readU16(header, 8).toLong()
            val chunkHeaderSize = readU16(header, 10).toLong()
            val blockSize = readU32(header, 12)
            val declaredChunks = readU32(header, 20)

            if (fileHeaderSize < FILE_HEADER_SIZE || chunkHeaderSize < CHUNK_HEADER_SIZE) {
                throw IOException("Cabeceras sparse inválidas")
            }
            if (blockSize <= 0) {
                throw IOException("block-size sparse inválido")
            }
            if (fileHeaderSize > file.length()) {
                throw IOException("Cabecera sparse fuera de rango")
            }

            val slices = mutableListOf<Slice>()
            var currentChunks = mutableListOf<Chunk>()
            var currentSize = FILE_HEADER_SIZE.toLong()
            var currentBlocks = 0L

            fun flushSlice() {
                if (currentChunks.isEmpty()) return
                slices += Slice(
                    blockSize = blockSize,
                    totalBlocks = currentBlocks,
                    chunks = currentChunks.toList(),
                    totalSize = currentSize
                )
                currentChunks = mutableListOf()
                currentSize = FILE_HEADER_SIZE.toLong()
                currentBlocks = 0
            }

            fun addChunk(chunk: Chunk) {
                val sizeWithHeader = CHUNK_HEADER_SIZE + chunk.dataLength
                if (currentSize + sizeWithHeader > maxDownloadSize) {
                    if (currentChunks.isEmpty()) {
                        throw IOException(
                            "Un chunk sparse (${sizeWithHeader} bytes) excede max-download-size " +
                                "(${maxDownloadSize} bytes)"
                        )
                    }
                    flushSlice()
                }
                currentChunks += chunk
                currentSize += sizeWithHeader
                currentBlocks += chunk.blockCount
            }

            var fileOffset = fileHeaderSize
            val maxRawPayload = maxDownloadSize - FILE_HEADER_SIZE - CHUNK_HEADER_SIZE

            for (index in 0 until declaredChunks) {
                if (fileOffset + chunkHeaderSize > file.length()) {
                    throw IOException("Chunk sparse truncado en índice $index")
                }
                raf.seek(fileOffset)
                val chunkHeader = ByteArray(chunkHeaderSize.toInt())
                raf.readFully(chunkHeader)

                val type = readU16(chunkHeader, 0)
                val blockCount = readU32(chunkHeader, 4)
                val totalSize = readU32(chunkHeader, 8)
                if (totalSize < chunkHeaderSize) {
                    throw IOException("total_sz sparse inválido en chunk $index")
                }
                val dataLength = totalSize - chunkHeaderSize
                val dataOffset = fileOffset + chunkHeaderSize
                if (dataOffset + dataLength > file.length()) {
                    throw IOException("Datos sparse fuera de rango en chunk $index")
                }

                when (type) {
                    CHUNK_RAW -> {
                        if (dataLength == 0L) {
                            if (blockCount != 0L) {
                                throw IOException("Chunk raw vacío con bloques declarados")
                            }
                        } else {
                            if (dataLength % blockSize != 0L) {
                                throw IOException("Chunk raw no alineado a block-size")
                            }
                            if (blockSize > maxRawPayload) {
                                throw IOException(
                                    "block-size $blockSize no cabe en max-download-size"
                                )
                            }
                            val blocksPerPiece = (maxRawPayload / blockSize).coerceAtLeast(1)
                            val maxPieceBytes = blocksPerPiece * blockSize

                            var consumed = 0L
                            while (consumed < dataLength) {
                                val remaining = dataLength - consumed
                                val pieceBytes = minOf(maxPieceBytes, remaining)
                                val alignedBytes = (pieceBytes / blockSize) * blockSize
                                if (alignedBytes <= 0L) {
                                    throw IOException("No se puede dividir un chunk raw")
                                }
                                addChunk(
                                    Chunk(
                                        type = CHUNK_RAW,
                                        blockCount = alignedBytes / blockSize,
                                        dataOffset = dataOffset + consumed,
                                        dataLength = alignedBytes
                                    )
                                )
                                consumed += alignedBytes
                            }
                        }
                    }

                    CHUNK_FILL, CHUNK_DONT_CARE -> {
                        addChunk(
                            Chunk(
                                type = type,
                                blockCount = blockCount,
                                dataOffset = dataOffset,
                                dataLength = dataLength
                            )
                        )
                    }

                    CHUNK_CRC32 -> {
                        // Optional checksum chunk. It is dropped because its value would
                        // only cover a fragment after splitting; data integrity is still
                        // protected by USB transport and the bootloader's own checks.
                    }

                    else -> throw IOException(
                        String.format(Locale.US, "Tipo de chunk sparse no soportado: 0x%04X", type)
                    )
                }

                fileOffset += totalSize
            }

            flushSlice()
            if (slices.isEmpty()) {
                throw IOException("La imagen sparse no contiene chunks")
            }
            return slices
        }
    }

    fun buildFileHeader(blockSize: Long, totalBlocks: Long, totalChunks: Int): ByteArray {
        if (totalBlocks < 0 || totalBlocks > 0xFFFFFFFFL) {
            throw IOException("total_blks sparse fuera de rango")
        }
        val out = ByteArray(FILE_HEADER_SIZE)
        putU32(out, 0, MAGIC)
        putU16(out, 4, 1)
        putU16(out, 6, 0)
        putU16(out, 8, FILE_HEADER_SIZE)
        putU16(out, 10, CHUNK_HEADER_SIZE)
        putU32(out, 12, blockSize)
        putU32(out, 16, totalBlocks)
        putU32(out, 20, totalChunks.toLong())
        putU32(out, 24, 0)
        return out
    }

    fun buildChunkHeader(chunk: Chunk): ByteArray {
        val totalSize = CHUNK_HEADER_SIZE + chunk.dataLength
        val out = ByteArray(CHUNK_HEADER_SIZE)
        putU16(out, 0, chunk.type)
        putU16(out, 2, 0)
        putU32(out, 4, chunk.blockCount)
        putU32(out, 8, totalSize)
        return out
    }

    private fun readU16(buffer: ByteArray, offset: Int): Int {
        return (buffer[offset].toInt() and 0xFF) or
            ((buffer[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32(buffer: ByteArray, offset: Int): Long {
        return ((buffer[offset].toLong() and 0xFFL) or
            ((buffer[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buffer[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buffer[offset + 3].toLong() and 0xFFL) shl 24)) and 0xFFFFFFFFL
    }

    private fun putU16(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
