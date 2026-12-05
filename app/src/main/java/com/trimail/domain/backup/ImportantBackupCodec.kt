package com.trimail.domain.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Encrypted transfer of positive Important markers only; not a mailbox backup. */
data class ImportantMarker(val provider: String, val account: String, val identifier: String, val date: Long)

object ImportantBackupCodec {
    const val MAX_MARKERS = 5_000
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val ROUNDS = 600_000
    private val header = "TRIMAIL-IMPORTANT\u0001".toByteArray(Charsets.US_ASCII)
    private val rng = SecureRandom()

    fun marker(provider: String, account: String, remoteId: String, messageId: String?, date: Long): ImportantMarker? {
        val email = account.trim().lowercase(Locale.ROOT)
        val yahooId = messageId?.trim()
        return when {
            email.isBlank() || email.length > 320 || !email.contains('@') -> null
            provider == "GMAIL" && remoteId.matches(Regex("[0-9a-fA-F]{8,64}")) ->
                ImportantMarker(provider, email, remoteId, 0)
            provider == "YAHOO" && date > 0 && yahooId != null && yahooId.length in 3..512 &&
                yahooId.startsWith('<') && yahooId.endsWith('>') && yahooId.contains('@') &&
                yahooId.none(Char::isWhitespace) -> ImportantMarker(provider, email, yahooId, date)
            else -> null
        }
    }

    fun encode(markers: List<ImportantMarker>, password: CharArray): ByteArray {
        require(markers.size <= MAX_MARKERS)
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(markers.size)
            for (m in markers) {
                require(isValid(m))
                out.writeUTF(m.provider)
                out.writeUTF(m.account)
                out.writeUTF(m.identifier)
                out.writeLong(m.date)
            }
        }
        val cleartext = raw.toByteArray()
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(rng::nextBytes)
        val prefix = header + salt + nonce
        return try {
            val sealed = prefix + cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, prefix).doFinal(cleartext)
            require(sealed.size <= MAX_BYTES)
            sealed
        } finally {
            cleartext.fill(0)
        }
    }

    fun decode(input: InputStream, password: CharArray): List<ImportantMarker> {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(data.size() + n <= MAX_BYTES)
            data.write(buffer, 0, n)
        }
        val sealed = data.toByteArray()
        val prefixSize = header.size + SALT_BYTES + NONCE_BYTES
        require(sealed.size >= prefixSize + 4 + TAG_BITS / 8 && sealed.copyOfRange(0, header.size).contentEquals(header))
        val salt = sealed.copyOfRange(header.size, header.size + SALT_BYTES)
        val nonce = sealed.copyOfRange(header.size + SALT_BYTES, prefixSize)
        val prefix = sealed.copyOfRange(0, prefixSize)
        // Authenticate the complete file before parsing or applying anything.
        val cleartext = cipher(Cipher.DECRYPT_MODE, password, salt, nonce, prefix)
            .doFinal(sealed, prefixSize, sealed.size - prefixSize)
        return try {
            DataInputStream(ByteArrayInputStream(cleartext)).use { fields ->
                val count = fields.readInt()
                require(count in 0..MAX_MARKERS)
                List(count) {
                    ImportantMarker(fields.readUTF(), fields.readUTF(), fields.readUTF(), fields.readLong())
                        .also { require(isValid(it)) }
                }.distinct().also { require(fields.read() == -1) }
            }
        } finally {
            cleartext.fill(0)
        }
    }

    private fun isValid(m: ImportantMarker): Boolean =
        marker(m.provider, m.account, m.identifier, m.identifier, m.date) == m

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray, prefix: ByteArray): Cipher {
        require(password.size in 12..128)
        val spec = PBEKeySpec(password, salt, ROUNDS, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(prefix)
            }
        } finally {
            key.fill(0)
        }
    }
}
