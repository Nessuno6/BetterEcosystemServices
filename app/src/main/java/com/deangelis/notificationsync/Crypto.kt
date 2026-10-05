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

    /** Private mailbox name for the internet relay; unlike [groupId] it's never broadcast. */
    val roomId: String

    /** Password of the devices' own Wi-Fi Direct group; like [roomId], never broadcast. */
    val directPassphrase: String

    init {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(normalize(secret).toByteArray(), "HmacSHA256"))
        key = SecretKeySpec(mac.doFinal("notifsync-key-v1".toByteArray()), "AES")
        groupId = mac.doFinal("notifsync-group-v1".toByteArray())
            .take(4).joinToString("") { "%02x".format(it) }
        roomId = mac.doFinal("notifsync-room-v1".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
        directPassphrase = mac.doFinal("notifsync-p2p-v1".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
    }

    /** Name of the devices' own Wi-Fi Direct group (Android requires the "DIRECT-xy" prefix). */
    val directName get() = "DIRECT-NS-$groupId"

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

        private const val HEX = "0123456789ABCDEF"
        private const val SUGGEST_LEN = 32
        /** Codes shorter than this are flagged as weak (but still allowed). */
        const val SAFE_LEN = 12

        /** A fresh random code to suggest: 32 hex characters (128 bits). */
        fun generateSecret(): String {
            val r = SecureRandom()
            return String(CharArray(SUGGEST_LEN) { HEX[r.nextInt(HEX.length)] })
        }

        /**
         * The code as used for key derivation: upper-cased, with spaces and the display dashes
         * removed. Codes made before custom codes were already in this form (upper-case, no
         * separators), so devices paired back then keep deriving the same key.
         */
        fun normalize(input: String): String =
            input.trim().uppercase().filterNot { it == '-' || it == ' ' }

        /** Any non-empty code is accepted; [isWeak] flags the short ones. */
        fun isValid(input: String): Boolean = normalize(input).isNotEmpty()

        /** A code short enough to be easy to guess. */
        fun isWeak(input: String): Boolean = normalize(input).length < SAFE_LEN

        /** Grouped in fours ("ABCD-EFGH-…") when it's a plain letters/digits code; other text as-is. */
        fun format(secret: String): String {
            val s = normalize(secret)
            return if (s.length >= 8 && s.all { it.isLetterOrDigit() }) s.chunked(4).joinToString("-") else s
        }
    }
}
