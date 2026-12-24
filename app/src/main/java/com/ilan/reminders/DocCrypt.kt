package com.ilan.reminders

import android.content.Context
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Documents (docx / pdf / xlsx / pptx, also in the recycle bin) are kept encrypted in the app folder: AES-256-GCM, one random key kept in the
 * Android Keystore through [Secure]. File layout: MAGIC(8) | iv(12) | ciphertext+tag.
 * Reading is tolerant: a file that is not encrypted yet is read as is, so a half-finished migration never loses anything, and a failure to
 * encrypt just leaves the file as it was. Plain copies needed by other apps (share / open with) are made in cache/share and cleaned up.
 */
object DocCrypt {
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'Y'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte(), 0, 0, 0)
    const val OVERHEAD = 8 + 12 + 16
    @Volatile private var app: Context? = null
    @Volatile private var keyBytes: ByteArray? = null

    fun init(c: Context) { app = c.applicationContext }

    private fun key(): ByteArray? {
        keyBytes?.let { return it }
        val c = app ?: return null
        return synchronized(this) {
            keyBytes ?: runCatching {
                val p = c.getSharedPreferences("app", Context.MODE_PRIVATE)
                var hex = Secure.get(p, "docKey")
                if (hex.length != 64) {
                    if ((p.getString("docKey", "") ?: "").isNotEmpty()) error("document key present but unreadable")   // never replace it silently
                    val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    hex = b.joinToString("") { "%02x".format(it) }
                    p.edit().putString("docKey", Secure.enc(hex)).commit()
                }
                ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            }.getOrNull()?.also { keyBytes = it }
        }
    }

    fun isEncrypted(f: File): Boolean = runCatching {
        f.inputStream().use { i -> val h = ByteArray(8); i.read(h) == 8 && h.contentEquals(MAGIC) }
    }.getOrDefault(false)

    fun encrypt(plain: ByteArray): ByteArray? {
        val k = key() ?: return null
        return runCatching {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            MAGIC + iv + c.doFinal(plain)
        }.getOrNull()
    }

    fun decrypt(raw: ByteArray): ByteArray {
        if (raw.size < OVERHEAD || !raw.copyOfRange(0, 8).contentEquals(MAGIC)) return raw   // not encrypted
        val k = key() ?: error("מפתח ההצפנה של המסמכים אינו זמין")
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, raw.copyOfRange(8, 20)))
        return c.doFinal(raw, 20, raw.size - 20)
    }

    /** the size of the document itself (the file on disk is [OVERHEAD] bytes bigger when encrypted) */
    fun plainLength(f: File): Long = if (isEncrypted(f)) f.length() - OVERHEAD else f.length()

    /** Encrypts [f] where it is. The new content is verified before it replaces the old one; the modified time is kept. Returns true if it is encrypted afterwards. */
    fun encryptInPlace(f: File): Boolean {
        if (!f.exists() || isEncrypted(f)) return f.exists()
        return runCatching {
            val plain = f.readBytes(); val mod = f.lastModified()
            val enc = encrypt(plain) ?: return false
            if (!decrypt(enc).contentEquals(plain)) return false
            val tmp = File(f.parentFile, f.name + ".enc")
            tmp.writeBytes(enc)
            if (!tmp.renameTo(f)) { tmp.delete(); return false }
            f.setLastModified(mod); true
        }.getOrDefault(false)
    }

    /** Encrypts every document (and recycle-bin document) that is still plain. Safe to run on every start. */
    fun migrateAll(c: Context) {
        init(c)
        val files = (Docs.dir(c).listFiles()?.toList() ?: emptyList()) + (Docs.trashDir(c).listFiles()?.toList() ?: emptyList())
        var left = 0
        files.filter { it.isFile && !it.name.endsWith(".enc") && !it.name.endsWith(".part") && !it.name.endsWith(".dl") }.forEach { if (!isEncrypted(it) && !encryptInPlace(it)) left++ }
        c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("docEncState", if (left == 0) "encrypted" else "partial:$left").apply()
        clearShare(c, 0)
    }

    private fun shareDir(c: Context) = File(c.cacheDir, "share").apply { mkdirs() }

    /** A readable copy of [f] for another app / for OCR (cache/share). */
    fun plainCopy(c: Context, f: File, name: String = f.name): File {
        val out = File(shareDir(c), name)
        out.writeBytes(f.docBytes())
        return out
    }

    fun clearShare(c: Context, olderThanMs: Long = 3_600_000L) {
        val limit = System.currentTimeMillis() - olderThanMs
        runCatching { shareDir(c).listFiles()?.forEach { if (it.isFile && it.lastModified() < limit) it.delete() } }
    }
}

/** The content of a document file, decrypted when it is encrypted. */
fun File.docBytes(): ByteArray = DocCrypt.decrypt(readBytes())

/** Writes a document file encrypted (plain if encryption is somehow impossible, so data is never lost). */
fun File.docWrite(bytes: ByteArray) { writeBytes(DocCrypt.encrypt(bytes) ?: bytes) }
