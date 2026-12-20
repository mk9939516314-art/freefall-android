package io.freefall.core

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The owner proof: hex HMAC-SHA256(token, role + nonce). The raw token is never sent. A brain that
 * was started with FREEFALL_OWNER_TOKEN serves only the app that proves it holds that token,
 * which on a phone keeps every other app that can reach 127.0.0.1 out.
 */
object Owner {
    enum class Role(val prefix: String) { App("freefall owner app\n"), Brain("freefall owner brain\n") }

    private const val ALNUM = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val rng = SecureRandom()

    fun proof(token: String, role: Role, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal((role.prefix + nonce).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** 32 to 128 ASCII letters and digits, fresh per session. */
    fun nonce(length: Int = 48): String = buildString { repeat(length) { append(ALNUM[rng.nextInt(ALNUM.length)]) } }

    fun newToken(): String = ByteArray(32).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Constant-time comparison of two proofs. */
    fun matches(a: String, b: String): Boolean = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
