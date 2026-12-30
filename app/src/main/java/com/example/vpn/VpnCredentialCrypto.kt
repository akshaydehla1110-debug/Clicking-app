package com.example.vpn

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive VPN credentials (WireGuard private keys, provider API tokens,
 * OpenVPN/IKEv2 secrets) at rest using Android Keystore AES-256-GCM.
 * Never logs plaintext secrets or returns them in UI summaries.
 */
object VpnCredentialCrypto {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "tabpulse_vpn_secret_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12

    @Volatile
    private var jvmTestFallbackKey: SecretKey? = null

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrDefault("")
    }

    fun decrypt(encodedBlob: String): String {
        if (encodedBlob.isBlank()) return ""
        return runCatching {
            val combined = Base64.decode(encodedBlob, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH_BYTES) return ""
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val cipherBytes = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    private fun getOrCreateKey(): SecretKey {
        return runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                generator.init(spec)
                generator.generateKey()
            }
        }.getOrElse {
            // Ephemeral in-memory AES key used only in JVM unit tests without AndroidKeyStore
            jvmTestFallbackKey ?: synchronized(this) {
                jvmTestFallbackKey ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    .also { jvmTestFallbackKey = it }
            }
        }
    }

    fun redactSecrets(input: String): String {
        return input
            .replace(Regex("""(PrivateKey\s*=\s*)([^\s\r\n]+)""", RegexOption.IGNORE_CASE), "$1***REDACTED***")
            .replace(Regex("""(Bearer\s+)([A-Za-z0-9._\-]+)""", RegexOption.IGNORE_CASE), "$1***")
            .replace(Regex("""(token|api[_-]?key|password|secret)\s*[:=]\s*([^\s,;]+)""", RegexOption.IGNORE_CASE), "$1=***")
    }
}
