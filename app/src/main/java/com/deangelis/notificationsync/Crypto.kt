package com.deangelis.notificationsync

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Every message between the paired devices is sealed with AES-256-GCM using a key derived
 * from the pairing code, so other devices on the network can neither read nor forge them.
 */
class Crypto(secret: String) {
    private val key: SecretKeySpec
    private val random = SecureRandom()

    /** Short public tag both devices advertise over mDNS so they can find each other. */
    val groupId: String

    init {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(normalize(secret).toByteArray(), "HmacSHA256"))
        key = SecretKeySpec(mac.doFinal("notifsync-key-v1".toByteArray()), "AES")
        groupId = mac.doFinal("notifsync-group-v1".toByteArray())
            .take(4).joinToString("") { "%02x".format(it) }
    }

    fun seal(plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LEN).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(AAD)
        return nonce + cipher.doFinal(plain)
    }

    /** Returns null when the data was not sealed with our key or was tampered with. */
    fun open(data: ByteArray): ByteArray? {
        if (data.size <= NONCE_LEN) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, NONCE_LEN))
            cipher.updateAAD(AAD)
            cipher.doFinal(data, NONCE_LEN, data.size - NONCE_LEN)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val NONCE_LEN = 12
        private val AAD = "notifsync-v1".toByteArray()

        // No 0/O, 1/I/L to keep the code easy to type. 31^20 ≈ 2^99 possibilities.
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private const val CODE_LEN = 20

        fun generateSecret(): String {
            val r = SecureRandom()
            return String(CharArray(CODE_LEN) { ALPHABET[r.nextInt(ALPHABET.length)] })
        }

        fun normalize(input: String): String =
            input.uppercase().filter { it in ALPHABET }

        fun isValid(input: String): Boolean = normalize(input).length == CODE_LEN

        /** "ABCD-EFGH-..." for display. */
        fun format(secret: String): String = normalize(secret).chunked(4).joinToString("-")
    }
}
