package com.example.privacyguardian.security.encryption

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-based encryption for exported reports (".pgreport"). The Android Keystore key cannot leave the phone,
 * so exported files use a key derived from a password the user chooses (never stored):
 * PBKDF2 (HMAC-SHA256, or HMAC-SHA1 on Android 7 where SHA256 is not offered) → AES-256-GCM.
 *
 * File format (UTF-8): one JSON header line, then the hex of ciphertext||tag. The header is authenticated as
 * GCM associated data, so it cannot be altered without detection. tools/DecryptReport.java reads the format.
 */
object ReportCrypto {
    const val FORMAT = "privacy-guardian-encrypted-report"
    const val ITERATIONS = 210_000
    const val MIN_PASSWORD = 10
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    class Header(val kdf: String, val iterations: Int, val salt: ByteArray, val iv: ByteArray, val contentType: String) {
        fun toLine(): String =
            "{\"format\":\"$FORMAT\",\"version\":1,\"kdf\":\"$kdf\",\"iterations\":$iterations,\"salt\":\"${hex(salt)}\"," +
                "\"cipher\":\"AES-256-GCM\",\"iv\":\"${hex(iv)}\",\"contentType\":\"$contentType\"}"
    }

    fun encrypt(plain: ByteArray, password: CharArray, contentType: String = "application/json"): String {
        require(password.size >= MIN_PASSWORD) { "Use a password of at least $MIN_PASSWORD characters." }
        val kdf = availableKdf()
        val header = Header(kdf, ITERATIONS, ByteArray(SALT_BYTES).also { random.nextBytes(it) }, ByteArray(IV_BYTES).also { random.nextBytes(it) }, contentType)
        val line = header.toLine()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, header), GCMParameterSpec(TAG_BITS, header.iv))
        cipher.updateAAD(line.toByteArray(Charsets.UTF_8))
        return line + "\n" + hex(cipher.doFinal(plain)) + "\n"
    }

    /** Throws on a wrong password or any modification of the file. */
    fun decrypt(file: String, password: CharArray): ByteArray {
        val lines = file.trim().split('\n')
        require(lines.size == 2) { "Not a Privacy Guardian encrypted report." }
        val line = lines[0].trim()
        fun field(name: String): String = Regex("\"$name\":\"?([^\",}]*)").find(line)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("Missing $name in header.")
        require(field("format") == FORMAT) { "Not a Privacy Guardian encrypted report." }
        val header = Header(field("kdf"), field("iterations").toInt(), unhex(field("salt")), unhex(field("iv")), field("contentType"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, header), GCMParameterSpec(TAG_BITS, header.iv))
        cipher.updateAAD(line.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(unhex(lines[1].trim()))
    }

    fun availableKdf(): String =
        if (runCatching { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256") }.isSuccess) "PBKDF2WithHmacSHA256" else "PBKDF2WithHmacSHA1"

    private fun deriveKey(password: CharArray, h: Header): SecretKeySpec {
        val spec = PBEKeySpec(password, h.salt, h.iterations, KEY_BITS)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance(h.kdf).generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun hex(b: ByteArray): String {
        val chars = "0123456789abcdef"
        val out = StringBuilder(b.size * 2)
        for (x in b) {
            val v = x.toInt() and 0xFF
            out.append(chars[v ushr 4]).append(chars[v and 0x0F])
        }
        return out.toString()
    }

    fun unhex(s: String): ByteArray {
        require(s.length % 2 == 0) { "Corrupt file." }
        return ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }
}
