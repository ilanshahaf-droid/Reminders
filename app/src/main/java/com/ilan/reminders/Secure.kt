package com.ilan.reminders

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets at rest (sign-in password, refresh token, Gemini key): AES-256-GCM with a key that lives in the Android Keystore
 * (it never leaves the secure hardware / keystore process, so a copy of the app's files is not enough to read them).
 * Stored as "v1:" + base64(iv + ciphertext). Old plain values stay readable and are re-encrypted by [migrate].
 */
object Secure {
    private const val ALIAS = "reminders_secrets_v1"
    private const val PREFIX = "v1:"

    private fun key(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }.getOrNull()

    /** encrypts; if the keystore is unavailable the value is kept as it is (the app must never lock the user out) */
    fun enc(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(PREFIX)) return plain
        val k = key() ?: return plain
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
            PREFIX + Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrDefault(plain)
    }

    fun dec(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        val k = key() ?: return ""
        return runCatching {
            val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, raw, 0, 12)) }
            String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun get(p: SharedPreferences, name: String): String = dec(p.getString(name, "") ?: "")

    /** one-time (idempotent) re-encryption of values saved by older versions */
    fun migrate(c: Context) {
        runCatching {
            fun mig(file: String, names: List<String>) {
                val p = c.getSharedPreferences(file, Context.MODE_PRIVATE)
                val e = p.edit(); var any = false
                for (n in names) { val v = p.getString(n, "") ?: ""; if (v.isNotEmpty() && !v.startsWith(PREFIX)) { val x = enc(v); if (x != v) { e.putString(n, x); any = true } } }
                if (any) e.apply()
            }
            mig("sync", listOf("pass", "refresh"))
            mig("app", listOf("geminiKey"))
        }
    }
}
