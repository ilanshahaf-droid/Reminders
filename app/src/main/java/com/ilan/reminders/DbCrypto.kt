package com.ilan.reminders

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.SecureRandom

/**
 * Encrypted Room database ("reminders.db" is AES-256 encrypted with SQLCipher; the passphrase is random and kept in the Android Keystore via [Secure]).
 *
 * One-time migration of an old plain database, safe by construction:
 *  1. the old file is only renamed (reminders_plain.db), never modified; Room upgrades it to the current schema there;
 *  2. a new encrypted reminders.db is created and every row of every table is copied;
 *  3. row counts of all tables must match, and the new file must not be readable as a plain SQLite file;
 *  4. only then is the plain copy deleted. Any failure removes the partial encrypted file, puts the old file back and the app
 *     keeps working on the plain database (state "failed: ..." is shown in Settings), so nothing is lost.
 */
object DbCrypto {
    private const val NAME = "reminders.db"
    private const val PLAIN = "reminders_plain.db"
    private const val KEY = "dbKey"
    private val HEADER = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)

    private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    /** "encrypted" | "failed: reason" | "plain" | "unreadable-reset" */
    fun state(c: Context): String = prefs(c).getString("dbEncState", "") ?: ""
    private fun setState(c: Context, s: String) = prefs(c).edit().putString("dbEncState", s).commit()

    /** the database exists but its key cannot be used: nothing is changed on disk until the user decides (see [confirmReset]) */
    class Locked(msg: String) : Exception(msg)

    fun isLocked(c: Context) = state(c) == "locked"

    /** [mayCreate] is false when an encrypted database already exists: a missing or undecryptable key must never be replaced silently. */
    private fun key(c: Context, mayCreate: Boolean): ByteArray {
        val raw = prefs(c).getString(KEY, "") ?: ""
        var k = Secure.dec(raw)
        if (k.isEmpty() && (raw.isNotEmpty() || !mayCreate)) throw Locked("מפתח ההצפנה אינו זמין")
        if (k.isEmpty()) {
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            k = b.joinToString("") { "%02x".format(it) }
            prefs(c).edit().putString(KEY, Secure.enc(k)).commit()
        }
        return k.toByteArray(Charsets.US_ASCII)
    }

    private fun isPlain(f: File): Boolean = runCatching {
        f.inputStream().use { i -> val h = ByteArray(16); i.read(h) == 16 && h.contentEquals(HEADER) }
    }.getOrDefault(false)

    private fun files(c: Context, name: String) = listOf("", "-wal", "-shm", "-journal").map { File(c.getDatabasePath(name).path + it) }
    private fun deleteAll(c: Context, name: String) = files(c, name).forEach { it.delete() }

    private fun plainRoom(c: Context, name: String) = Room.databaseBuilder(c.applicationContext, AppDb::class.java, name)
        .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
        .fallbackToDestructiveMigration().build()

    private fun encRoom(c: Context, key: ByteArray): AppDb {
        System.loadLibrary("sqlcipher")
        return Room.databaseBuilder(c.applicationContext, AppDb::class.java, NAME)
            .openHelperFactory(SupportOpenHelperFactory(key))
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
            .fallbackToDestructiveMigration().build()
    }

    /** Opens the app database (migrating first if needed). Never throws: on any problem it falls back to the plain database. */
    fun open(c: Context): AppDb {
        val main = c.getDatabasePath(NAME)
        main.parentFile?.mkdirs()
        return try {
            val hasEnc = main.exists() && main.length() > 0 && !isPlain(main)
            val k = key(c, !hasEnc)
            if (main.exists() && isPlain(main)) migrate(c, k)
            openEncrypted(c, k)
        } catch (e: Locked) {
            lockedDb(c, e.message ?: "")
        } catch (e: Throwable) {
            setState(c, "failed: " + (e.message ?: e.javaClass.simpleName).take(150))
            // keep working on the plain data if it still exists in its original place
            runCatching { if (File(c.getDatabasePath(PLAIN).path).exists() && !main.exists()) files(c, PLAIN).forEach { f -> if (f.exists()) f.renameTo(File(f.path.replace(PLAIN, NAME))) } }
            plainRoom(c, NAME)
        }
    }

    private fun openEncrypted(c: Context, k: ByteArray): AppDb {
        val main = c.getDatabasePath(NAME)
        fun tryOpen(): AppDb { val db = encRoom(c, k); db.openHelper.writableDatabase; return db }
        return try { tryOpen().also { if (state(c) != "encrypted") setState(c, "encrypted") } }
        catch (e: Throwable) {
            // wrong or lost key (reset phone, changed lock screen): NOTHING is touched. The app runs on a temporary empty in-memory
            // database, sync and backup are blocked, and the user is asked what to do (retry / start empty).
            throw Locked("המסד לא נפתח: " + (e.message ?: e.javaClass.simpleName).take(120))
        }
    }

    private fun lockedDb(c: Context, why: String): AppDb {
        setState(c, "locked")
        prefs(c).edit().putString("dbLockWhy", why).commit()
        return Room.inMemoryDatabaseBuilder(c.applicationContext, AppDb::class.java).fallbackToDestructiveMigration().build()
    }

    /**
     * Only after the user confirmed: the unreadable files are kept (never deleted) under a time-stamped name together with the old
     * key blob, a new key is made and an empty encrypted database starts. Returns the saved file name.
     */
    fun confirmReset(c: Context): String {
        val ts = System.currentTimeMillis()
        val tag = "reminders_unreadable_$ts.db"
        files(c, NAME).forEach { f -> if (f.exists()) f.renameTo(File(f.path.replace(NAME, tag))) }
        val old = prefs(c).getString(KEY, "") ?: ""
        val e = prefs(c).edit()
        if (old.isNotEmpty()) e.putString("dbKeyOld_$ts", old)
        e.remove(KEY).putString("dbEncState", "unreadable-reset").putString("dbUnreadableFile", tag).commit()
        AppDb.drop()
        return tag
    }

    private fun migrate(c: Context, k: ByteArray) {
        val main = c.getDatabasePath(NAME)
        deleteAll(c, PLAIN)
        // 1) set the plain database aside (rename only)
        files(c, NAME).forEach { f -> if (f.exists() && !f.renameTo(File(f.path.replace(NAME, PLAIN)))) error("לא ניתן להזיז את המסד") }
        var enc: AppDb? = null
        try {
            // 2) let Room bring the plain copy to the current schema
            plainRoom(c, PLAIN).also { it.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close(); it.close() }
            val src = SQLiteDatabase.openDatabase(c.getDatabasePath(PLAIN).path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                enc = encRoom(c, k)
                val dst = enc.openHelper.writableDatabase
                val tables = ArrayList<String>()
                src.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')", null).use { while (it.moveToNext()) tables.add(it.getString(0)) }
                dst.beginTransaction()
                try {
                    for (t in tables) src.rawQuery("SELECT * FROM `$t`", null).use { cur ->
                        val cols = cur.columnNames
                        while (cur.moveToNext()) {
                            val cv = ContentValues()
                            for (i in cols.indices) when (cur.getType(i)) {
                                Cursor.FIELD_TYPE_NULL -> cv.putNull(cols[i])
                                Cursor.FIELD_TYPE_INTEGER -> cv.put(cols[i], cur.getLong(i))
                                Cursor.FIELD_TYPE_FLOAT -> cv.put(cols[i], cur.getDouble(i))
                                Cursor.FIELD_TYPE_BLOB -> cv.put(cols[i], cur.getBlob(i))
                                else -> cv.put(cols[i], cur.getString(i))
                            }
                            if (dst.insert(t, SQLiteDatabase.CONFLICT_REPLACE, cv) < 0) error("כשל בהעתקת שורה בטבלה $t")
                        }
                    }
                    dst.setTransactionSuccessful()
                } finally { dst.endTransaction() }
                // 3) verify: same number of rows in every table
                for (t in tables) {
                    val a = src.rawQuery("SELECT COUNT(*) FROM `$t`", null).use { it.moveToFirst(); it.getLong(0) }
                    val b = dst.query("SELECT COUNT(*) FROM `$t`").use { it.moveToFirst(); it.getLong(0) }
                    if (a != b) error("אימות נכשל בטבלה $t ($a מול $b)")
                }
            } finally { src.close() }
            enc.close(); enc = null
            if (isPlain(main)) error("הקובץ החדש אינו מוצפן")
            // 4) done: remove the plain copy
            deleteAll(c, PLAIN)
            setState(c, "encrypted")
        } catch (e: Throwable) {
            runCatching { enc?.close() }
            deleteAll(c, NAME)
            files(c, PLAIN).forEach { f -> if (f.exists()) f.renameTo(File(f.path.replace(PLAIN, NAME))) }
            throw e
        }
    }
}
