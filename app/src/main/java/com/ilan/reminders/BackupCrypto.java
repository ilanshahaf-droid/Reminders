package com.ilan.reminders;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password-protected backup container (pure JVM, no Android classes).
 * Layout: MAGIC(8) | iterations int32 | salt(16) | baseIv(12) | chunks...
 * chunk = ctLen int32 | AES-256-GCM(ciphertext + tag) of up to 1 MiB; nonce = baseIv with the last 4 bytes xor the chunk counter;
 * AAD = 1 byte, 1 for the last chunk, so a truncated file or reordered chunks fail authentication.
 * Key = PBKDF2-HMAC-SHA256(password, salt, iterations).
 */
public final class BackupCrypto {
    public static final byte[] MAGIC = {'S', 'Y', 'B', 'K', '2', 0, 0, 0};
    private static final int ITER = 210_000, SALT = 16, IV = 12, CHUNK = 1 << 20, TAG = 16;

    public static class BadPasswordException extends IOException { public BadPasswordException() { super("bad password"); } }

    private BackupCrypto() {}

    /** true if the stream starts with the encrypted-backup signature (the stream must support mark/reset) */
    public static boolean isEncrypted(InputStream in) throws IOException {
        in.mark(16);
        try {
            byte[] h = new byte[MAGIC.length];
            int n = 0; while (n < h.length) { int r = in.read(h, n, h.length - n); if (r < 0) break; n += r; }
            return n == MAGIC.length && Arrays.equals(h, MAGIC);
        } finally { in.reset(); }
    }

    private static SecretKey derive(char[] pw, byte[] salt, int iter) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(pw, salt, iter, 256);
        try { return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(), "AES"); }
        finally { spec.clearPassword(); }
    }

    private static byte[] nonce(byte[] base, int counter) {
        byte[] n = base.clone();
        for (int i = 0; i < 4; i++) n[IV - 1 - i] ^= (byte) (counter >>> (8 * i));
        return n;
    }

    private static void putInt(OutputStream o, int v) throws IOException { o.write(v >>> 24); o.write(v >>> 16); o.write(v >>> 8); o.write(v); }
    private static int getInt(InputStream in) throws IOException {
        int a = in.read(); if (a < 0) return -1;
        int b = in.read(), c = in.read(), d = in.read();
        if ((b | c | d) < 0) throw new EOFException();
        return (a << 24) | (b << 16) | (c << 8) | d;
    }
    private static int readFully(InputStream in, byte[] b, int len) throws IOException {
        int n = 0; while (n < len) { int r = in.read(b, n, len - n); if (r < 0) break; n += r; } return n;
    }

    public static void encrypt(InputStream plain, OutputStream out, char[] pw) throws IOException {
        try {
            SecureRandom rnd = new SecureRandom();
            byte[] salt = new byte[SALT], iv = new byte[IV];
            rnd.nextBytes(salt); rnd.nextBytes(iv);
            SecretKey key = derive(pw, salt, ITER);
            out.write(MAGIC); putInt(out, ITER); out.write(salt); out.write(iv);
            byte[] cur = new byte[CHUNK], nxt = new byte[CHUNK];
            int curLen = readFully(plain, cur, CHUNK);
            int counter = 0;
            while (true) {
                int nxtLen = curLen == CHUNK ? readFully(plain, nxt, CHUNK) : 0;
                boolean last = nxtLen == 0;
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG * 8, nonce(iv, counter++)));
                c.updateAAD(new byte[]{(byte) (last ? 1 : 0)});
                byte[] ct = c.doFinal(cur, 0, curLen);
                putInt(out, ct.length); out.write(ct);
                if (last) break;
                byte[] t = cur; cur = nxt; nxt = t; curLen = nxtLen;
            }
            out.flush();
        } catch (GeneralSecurityException e) { throw new IOException("encrypt failed: " + e.getMessage(), e); }
    }

    /** @throws BadPasswordException if the password is wrong (or the very first block is damaged) */
    public static void decrypt(InputStream in, OutputStream out, char[] pw) throws IOException {
        byte[] h = new byte[MAGIC.length];
        if (readFully(in, h, h.length) != h.length || !Arrays.equals(h, MAGIC)) throw new IOException("not an encrypted backup");
        int iter = getInt(in);
        if (iter < 10_000 || iter > 5_000_000) throw new IOException("bad header");
        byte[] salt = new byte[SALT], iv = new byte[IV];
        if (readFully(in, salt, SALT) != SALT || readFully(in, iv, IV) != IV) throw new EOFException();
        try {
            SecretKey key = derive(pw, salt, iter);
            int len = getInt(in);
            int counter = 0;
            while (true) {
                if (len < TAG || len > CHUNK + TAG) throw new IOException("backup file is damaged");
                byte[] ct = new byte[len];
                if (readFully(in, ct, len) != len) throw new EOFException("backup file is truncated");
                int next = getInt(in);
                boolean last = next < 0;
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG * 8, nonce(iv, counter)));
                c.updateAAD(new byte[]{(byte) (last ? 1 : 0)});
                byte[] pt;
                try { pt = c.doFinal(ct); }
                catch (AEADBadTagException e) {
                    if (counter == 0) throw new BadPasswordException();
                    throw new IOException("backup file is damaged or incomplete", e);
                }
                out.write(pt);
                counter++;
                if (last) break;
                len = next;
            }
            out.flush();
        } catch (GeneralSecurityException e) { throw new IOException("decrypt failed: " + e.getMessage(), e); }
    }
}
