package com.vanish.writer

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** AES-256-GCM. The random nonce is stored in front of the ciphertext. */
object Vault {
    const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    /** [context] is not secret, but decryption fails unless it is the same. */
    fun encrypt(key: ByteArray, plain: ByteArray, context: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE_BYTES)
        return nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, context).doFinal(plain)
    }

    /** Returns null if the key is wrong or the data was damaged or tampered with. */
    fun decrypt(key: ByteArray, data: ByteArray, context: ByteArray): ByteArray? {
        if (data.size < NONCE_BYTES) {
            return null
        }
        return try {
            cipher(Cipher.DECRYPT_MODE, key, data.copyOf(NONCE_BYTES), context)
                .doFinal(data, NONCE_BYTES, data.size - NONCE_BYTES)
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, context: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(context)
        return cipher
    }
}

/**
 * Everything needed to turn a password into a folder's key, except the password. The folder
 * key itself is random and stored only encrypted, so nothing here reveals it.
 */
class FolderLock private constructor(
    private val salt: ByteArray,
    private val iterations: Int,
    private val wrappedKey: ByteArray,
) {
    /** Slow on purpose, so call it off the main thread. Returns null for a wrong password. */
    fun open(folderId: Long, password: String): ByteArray? {
        val passwordKey = derive(password, salt, iterations)
        return Vault.decrypt(passwordKey, wrappedKey, context(folderId)).also { passwordKey.fill(0) }
    }

    fun toJson(): String {
        val encoder = Base64.getEncoder()
        return JSONObject()
            .put("salt", encoder.encodeToString(salt))
            .put("iterations", iterations)
            .put("key", encoder.encodeToString(wrappedKey))
            .toString()
    }

    companion object {
        const val MIN_PASSWORD_LENGTH = 4
        private const val DEFAULT_ITERATIONS = 600_000
        private const val MAX_ITERATIONS = 10_000_000

        /** Slow on purpose, so call it off the main thread. Returns the lock and the folder's key. */
        fun create(
            folderId: Long,
            password: String,
            iterations: Int = DEFAULT_ITERATIONS,
        ): Pair<FolderLock, ByteArray> {
            val salt = Vault.randomBytes(16)
            val key = Vault.randomBytes(Vault.KEY_BYTES)
            val passwordKey = derive(password, salt, iterations)
            val wrapped = Vault.encrypt(passwordKey, key, context(folderId))
            passwordKey.fill(0)
            return FolderLock(salt, iterations, wrapped) to key
        }

        fun fromJson(json: String): FolderLock {
            val values = JSONObject(json)
            val decoder = Base64.getDecoder()
            val iterations = values.getInt("iterations")
            // A lock from a homemade file could otherwise keep the phone busy for hours.
            require(iterations in 1..MAX_ITERATIONS) { "Bad lock" }
            return FolderLock(
                decoder.decode(values.getString("salt")),
                iterations,
                decoder.decode(values.getString("key")),
            )
        }

        private fun context(folderId: Long): ByteArray = ByteBuffer.allocate(8).putLong(folderId).array()

        private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
            // Keyboards may encode the same accented letter differently.
            val normalized = Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray()
            val spec = PBEKeySpec(normalized, salt, iterations, Vault.KEY_BYTES * 8)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
                normalized.fill('\u0000')
            }
        }
    }
}
