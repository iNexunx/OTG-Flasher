package com.inexunx.otgflasher.adb

object AdbProtocol {

    const val A_VERSION = 0x01000001

    const val A_SYNC = 0x434e5953
    const val A_CNXN = 0x4e584e43
    const val A_OPEN = 0x4e45504f
    const val A_OKAY = 0x59414b4f
    const val A_CLSE = 0x45534c43
    const val A_WRTE = 0x45545257
    const val A_AUTH = 0x48545541
    const val A_STLS = 0x534c5453

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    const val HEADER_SIZE = 24
    const val MAX_DATA = 4096
    const val MAX_ACCEPTED_PAYLOAD = 1024 * 1024

    data class Header(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val dataLength: Int,
        val dataCrc: Long,
        val magic: Long
    )

    data class Message(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )

    fun checksum(data: ByteArray, offset: Int = 0, length: Int = data.size): Long {
        var sum = 0L
        for (index in offset until offset + length) {
            sum += (data[index].toLong() and 0xFFL)
        }
        return sum and 0xFFFFFFFFL
    }

    fun encodeHeader(
        command: Int,
        arg0: Int,
        arg1: Int,
        dataLength: Int,
        dataCrc: Long
    ): ByteArray {
        val out = ByteArray(HEADER_SIZE)
        putU32(out, 0, command.toLong() and 0xFFFFFFFFL)
        putU32(out, 4, arg0.toLong() and 0xFFFFFFFFL)
        putU32(out, 8, arg1.toLong() and 0xFFFFFFFFL)
        putU32(out, 12, dataLength.toLong() and 0xFFFFFFFFL)
        putU32(out, 16, dataCrc and 0xFFFFFFFFL)
        putU32(out, 20, command.inv().toLong() and 0xFFFFFFFFL)
        return out
    }

    fun decodeHeader(header: ByteArray): Header {
        require(header.size == HEADER_SIZE) { "Cabecera ADB inválida" }
        val command = readU32(header, 0).toInt()
        val magic = readU32(header, 20)
        val expectedMagic = command.inv().toLong() and 0xFFFFFFFFL
        if (magic != expectedMagic) {
            throw AdbProtocolException("Magic ADB inválido")
        }
        return Header(
            command = command,
            arg0 = readU32(header, 4).toInt(),
            arg1 = readU32(header, 8).toInt(),
            dataLength = readU32(header, 12).toInt(),
            dataCrc = readU32(header, 16),
            magic = magic
        )
    }

    private fun readU32(buffer: ByteArray, offset: Int): Long {
        return ((buffer[offset].toLong() and 0xFFL) or
            ((buffer[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buffer[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buffer[offset + 3].toLong() and 0xFFL) shl 24)) and 0xFFFFFFFFL
    }

    private fun putU32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}

class AdbProtocolException(message: String) : Exception(message)
