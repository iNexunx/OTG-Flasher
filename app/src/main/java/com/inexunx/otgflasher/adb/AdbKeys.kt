package com.inexunx.otgflasher.adb

import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale

/**
 * ADB RSA identity persisted in app-private storage.
 *
 * Android accepts an ADB public key as a 524-byte "android_pubkey" structure:
 * u32 length (64 words), u32 n0inv, 64 little-endian modulus words, 64
 * little-endian rr words and u32 exponent, followed by a user/host suffix.
 */
class AdbKeys private constructor(
    private val privateKey: PrivateKey,
    private val publicKey: RSAPublicKey,
    val generated: Boolean
) {

    companion object {
        private const val PRIVATE_FILE = "adbkey"
        private const val PUBLIC_FILE = "adbkey.pub"
        private const val KEY_BITS = 2048
        private const val WORD_COUNT = 64
        private const val BYTE_LENGTH = WORD_COUNT * 4
        private const val ENCODED_LENGTH = 4 + 4 + BYTE_LENGTH + BYTE_LENGTH + 4
        private const val KEY_NAME = "otgflasher@android"

        fun loadOrCreate(filesDir: File): AdbKeys {
            val privateFile = File(filesDir, PRIVATE_FILE)
            val publicFile = File(filesDir, PUBLIC_FILE)

            if (privateFile.isFile) {
                try {
                    val privateKey = decodePrivate(privateFile)
                    val publicKey = when {
                        publicFile.isFile -> runCatching {
                            decodePublic(publicFile)
                        }.getOrNull()
                        else -> null
                    } ?: derivePublic(privateKey)

                    if (publicKey.modulus.bitLength() == KEY_BITS) {
                        return AdbKeys(privateKey, publicKey, generated = false)
                    }
                } catch (_: Throwable) {
                    // Corrupt or incompatible identity: generate a fresh one below.
                }
            }

            return generate(filesDir, privateFile, publicFile)
        }

        private fun generate(
            filesDir: File,
            privateFile: File,
            publicFile: File
        ): AdbKeys {
            filesDir.mkdirs()
            val generator = KeyPairGenerator.getInstance("RSA")
            try {
                generator.initialize(
                    RSAKeyGenParameterSpec(KEY_BITS, BigInteger.valueOf(65537L))
                )
            } catch (_: Throwable) {
                generator.initialize(KEY_BITS, SecureRandom())
            }
            val pair = generator.generateKeyPair()
            val privateKey = pair.private as PrivateKey
            val publicKey = pair.public as RSAPublicKey

            privateFile.writeText(
                Base64.encodeToString(privateKey.encoded, Base64.NO_WRAP)
            )
            publicFile.writeText(
                Base64.encodeToString(publicKey.encoded, Base64.NO_WRAP)
            )
            return AdbKeys(privateKey, publicKey, generated = true)
        }

        private fun decodePrivate(file: File): PrivateKey {
            val bytes = Base64.decode(file.readText().trim(), Base64.DEFAULT)
            return KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(bytes))
        }

        private fun decodePublic(file: File): RSAPublicKey {
            val bytes = Base64.decode(file.readText().trim(), Base64.DEFAULT)
            return KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(bytes)) as RSAPublicKey
        }

        private fun derivePublic(privateKey: PrivateKey): RSAPublicKey {
            val crt = privateKey as? RSAPrivateCrtKey
                ?: throw IllegalStateException("La clave privada no expone parámetros CRT")
            return KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(crt.modulus, crt.publicExponent)
            ) as RSAPublicKey
        }
    }

    private val encodedPublicKey: ByteArray = encodeAndroidPublicKey(publicKey)

    /** Base64 android_pubkey + " user@host", as expected in A_AUTH type 3. */
    val publicKeyString: String =
        Base64.encodeToString(encodedPublicKey, Base64.NO_WRAP) + " " + KEY_NAME

    /** Payload for A_AUTH type 3; the wire format is NUL terminated. */
    val publicKeyPayload: ByteArray =
        (publicKeyString + "\u0000").toByteArray(Charsets.US_ASCII)

    /** SHA-256 fingerprint of the Android public key blob. */
    val fingerprint: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256").digest(encodedPublicKey)
        digest.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    @Synchronized
    fun sign(token: ByteArray): ByteArray {
        val signature = Signature.getInstance("SHA1withRSA")
        signature.initSign(privateKey)
        signature.update(token)
        return signature.sign()
    }

    private fun encodeAndroidPublicKey(key: RSAPublicKey): ByteArray {
        val modulus = key.modulus
        val exponent = key.publicExponent
        if (modulus.signum() <= 0 || modulus.bitLength() != KEY_BITS) {
            throw IllegalStateException("La clave ADB debe ser RSA de $KEY_BITS bits")
        }
        if (exponent != BigInteger.valueOf(65537L)) {
            throw IllegalStateException("La clave ADB debe usar exponente 65537")
        }

        val mod32 = BigInteger.ONE.shiftLeft(32)
        val n0 = modulus.mod(mod32)
        val n0inv = mod32.subtract(n0.modInverse(mod32)).mod(mod32)
        val rr = BigInteger.ONE.shiftLeft(KEY_BITS * 2).mod(modulus)

        val out = ByteArray(ENCODED_LENGTH)
        putU32(out, 0, WORD_COUNT.toLong())
        putU32(out, 4, n0inv.toLong())
        writeWordsLittleEndian(out, 8, modulus)
        writeWordsLittleEndian(out, 8 + BYTE_LENGTH, rr)
        putU32(out, 8 + BYTE_LENGTH * 2, exponent.toLong())
        return out
    }

    private fun writeWordsLittleEndian(out: ByteArray, offset: Int, value: BigInteger) {
        val bigEndian = toFixedLength(value, BYTE_LENGTH)
        for (word in 0 until WORD_COUNT) {
            val source = BYTE_LENGTH - 4 * (word + 1)
            val destination = offset + word * 4
            out[destination] = bigEndian[source + 3]
            out[destination + 1] = bigEndian[source + 2]
            out[destination + 2] = bigEndian[source + 1]
            out[destination + 3] = bigEndian[source]
        }
    }

    private fun toFixedLength(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        val start = if (raw.size > 1 && raw[0] == 0.toByte()) 1 else 0
        val significant = raw.size - start
        if (significant > length) {
            throw IllegalStateException("Valor RSA demasiado grande")
        }
        val out = ByteArray(length)
        System.arraycopy(raw, start, out, length - significant, significant)
        return out
    }

    private fun putU32(out: ByteArray, offset: Int, value: Long) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
