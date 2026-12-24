package com.ilan.reminders

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One zip with reminders, notes, categories and the documents. Written to / read from any place the system file picker offers (Drive, OneDrive, device). */
object Backup {
    const val NEED_PW = "NEED_PASSWORD"
    const val BAD_PW = "הסיסמה שגויה"
    private const val MAX_ENTRIES = 5000
    private const val MAX_TOTAL = 2L shl 30          // 2 GB of uncompressed data
    private const val MAX_JSON = 64L shl 20          // data.json

    // ---- backup password (kept encrypted with the Keystore; needed so the daily backup can run without asking) ----
    private fun ap(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    fun password(c: Context): String = Secure.get(ap(c), "backupPw")
    fun hasPassword(c: Context) = password(c).isNotEmpty()
    fun setPassword(c: Context, pw: String?) {
        if (pw.isNullOrEmpty()) ap(c).edit().remove("backupPw").apply() else ap(c).edit().putString("backupPw", Secure.enc(pw)).apply()
    }
    /** the file name extension of new backups */
    fun ext(c: Context) = if (hasPassword(c)) ".sybk" else ".zip"

    suspend fun export(c: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        if (DbCrypto.isLocked(c)) return@withContext "המסד המוצפן נעול – הגיבוי נעצר כדי שלא ידרוס עותקים תקינים"
        val tmp = File.createTempFile("backup", ".zip", c.cacheDir)
        try {
            val db = AppDb.get(c)
            val tasks = JSONArray().also { a -> db.dao().allNow().filter { it.deletedAt == 0L }.forEach { a.put(Sync.toJson(it)) } }
            val notes = JSONArray().also { a -> db.notes().allNow().filter { it.deletedAt == 0L }.forEach { a.put(Sync.noteToJson(it)) } }
            val cats = JSONArray().also { a -> db.dao().categoriesNow().forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)) } }
            val docs = Docs.list(c)
            ZipOutputStream(tmp.outputStream().buffered()).use { z ->
                z.putNextEntry(ZipEntry("data.json"))
                z.write(JSONObject().put("app", "seder-yom").put("version", 1).put("time", System.currentTimeMillis())
                    .put("tasks", tasks).put("notes", notes).put("categories", cats).toString().toByteArray(Charsets.UTF_8))
                z.closeEntry()
                docs.forEach { f -> z.putNextEntry(ZipEntry("docs/" + f.name).also { it.time = f.lastModified() }); z.write(f.docBytes()); z.closeEntry() }
            }
            val pw = password(c)
            c.contentResolver.openOutputStream(uri, "wt")!!.use { os ->
                val out = os.buffered()
                if (pw.isEmpty()) tmp.inputStream().use { it.copyTo(out) }
                else tmp.inputStream().buffered().use { BackupCrypto.encrypt(it, out, pw.toCharArray()) }
                out.flush()
            }
            "הגיבוי נשמר" + (if (pw.isEmpty()) " (ללא סיסמה)" else " (מוצפן)") + ": ${tasks.length()} תזכורות, ${notes.length()} פתקים, ${docs.size} מסמכים"
        } catch (e: Throwable) { "הגיבוי נכשל: " + (e.message ?: e.javaClass.simpleName) }
        finally { tmp.delete() }
    }

    /** true when the chosen file is a password-protected backup */
    suspend fun isEncrypted(c: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { c.contentResolver.openInputStream(uri)!!.use { BackupCrypto.isEncrypted(it.buffered()) } }.getOrDefault(false)
    }

    /** Adds what is missing and takes the backup copy only when it is newer. Nothing on the phone is deleted.
     *  [pw]: password of an encrypted backup (null = try the saved one). Returns [NEED_PW] when a password is needed / wrong. */
    suspend fun restore(c: Context, uri: Uri, pw: String? = null): String = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("restore", ".zip", c.cacheDir)
        try {
            val db = AppDb.get(c)
            var json: JSONObject? = null
            val dir = Docs.dir(c)
            val dirCanon = dir.canonicalPath + File.separator
            var docsBack = 0
            // 1) get the plain zip into a temp file (decrypting when the backup is protected)
            c.contentResolver.openInputStream(uri)!!.use { raw ->
                val ins = raw.buffered()
                if (BackupCrypto.isEncrypted(ins)) {
                    val pass = pw ?: password(c)
                    if (pass.isEmpty()) return@withContext NEED_PW
                    try { tmp.outputStream().buffered().use { BackupCrypto.decrypt(ins, it, pass.toCharArray()) } }
                    catch (e: BackupCrypto.BadPasswordException) { return@withContext NEED_PW }
                } else tmp.outputStream().buffered().use { ins.copyTo(it) }
            }
            // 2) unzip with limits and path checks
            var entries = 0; var total = 0L
            ZipInputStream(tmp.inputStream().buffered()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (++entries > MAX_ENTRIES) error("בגיבוי יותר מדי קבצים")
                    if (e.name == "data.json") {
                        val bytes = readLimited(z, MAX_JSON); total += bytes.size
                        json = JSONObject(String(bytes, Charsets.UTF_8))
                    } else if (e.name.startsWith("docs/") && !e.isDirectory) {
                        val name = e.name.removePrefix("docs/").substringAfterLast('/')
                        val f = File(dir, name)
                        // never write outside the documents folder (zip slip)
                        if (name.isNotBlank() && name != "." && name != ".." && f.canonicalPath.startsWith(dirCanon) &&
                            (!f.exists() || (e.time > f.lastModified() + 2000))) {
                            val bytes = readLimited(z, MAX_TOTAL - total); total += bytes.size
                            f.docWrite(bytes); if (e.time > 0) f.setLastModified(e.time); docsBack++
                        }
                    }
                    if (total > MAX_TOTAL) error("הגיבוי גדול מדי")
                    e = z.nextEntry
                }
            }
            val j = json ?: error("זה לא קובץ גיבוי של האפליקציה")
            val catIds = db.dao().categoriesNow().map { it.id }.toSet()
            j.optJSONArray("categories")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { r ->
                    if (r.getLong("id") !in catIds) db.dao().addCategory(Category(r.getLong("id"), r.optString("name"), r.optLong("color")))
                }
            }
            val localT = db.dao().allNow().associateBy { it.id }
            var t = 0
            j.optJSONArray("tasks")?.let { a ->
                for (i in 0 until a.length()) {
                    val r = Sync.fromJson(a.getJSONObject(i)); val l = localT[r.id]
                    if (l == null || (l.deletedAt == 0L && r.updatedAt > l.updatedAt)) { Reminders.applyRemote(c, r); t++ }
                }
            }
            val localN = db.notes().allNow().associateBy { it.id }
            var n = 0
            j.optJSONArray("notes")?.let { a ->
                for (i in 0 until a.length()) {
                    val r = Sync.noteFromJson(a.getJSONObject(i)); val l = localN[r.id]
                    if (l == null || r.updatedAt > l.updatedAt) { db.notes().upsert(r); n++ }
                }
            }
            ReminderWidget.refreshNow(c); WearBridge.pushList(c); Sync.schedulePush(c)
            "שוחזרו: $t תזכורות, $n פתקים, $docsBack מסמכים"
        } catch (e: Throwable) { "השחזור נכשל: " + (e.message ?: e.javaClass.simpleName) }
        finally { tmp.delete() }
    }

    private fun readLimited(z: java.io.InputStream, limit: Long): ByteArray {
        val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(1 shl 16); var n = 0L
        while (true) { val r = z.read(buf); if (r < 0) break; n += r; if (n > limit) error("קובץ בגיבוי גדול מדי"); bo.write(buf, 0, r) }
        return bo.toByteArray()
    }

    // ---- weekly automatic backup into a folder the user picked once (Drive / OneDrive / device) ----
    /** One file per weekday (last 7 days kept), so a bad day never overwrites every good copy. */
    private fun autoBase() = "סדר יום - גיבוי אוטומטי - " + java.text.SimpleDateFormat("EEE", java.util.Locale.US).format(java.util.Date())
    fun autoFolder(c: Context): Uri? = c.getSharedPreferences("app", Context.MODE_PRIVATE).getString("autoBackupDir", null)?.let { Uri.parse(it) }
    fun autoLast(c: Context): Long = c.getSharedPreferences("app", Context.MODE_PRIVATE).getLong("autoBackupAt", 0L)

    fun setAutoFolder(c: Context, tree: Uri?) {
        val p = c.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (tree == null) {
            p.edit().remove("autoBackupDir").apply()
            androidx.work.WorkManager.getInstance(c).cancelUniqueWork("autoBackup")
            return
        }
        runCatching { c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        p.edit().putString("autoBackupDir", tree.toString()).apply()
        schedule(c)
    }

    /** Daily; also called at app start so installs that had the old weekly schedule switch over. */
    fun schedule(c: Context) {
        if (autoFolder(c) == null) return
        androidx.work.WorkManager.getInstance(c.applicationContext).enqueueUniquePeriodicWork(
            "autoBackup", androidx.work.ExistingPeriodicWorkPolicy.UPDATE,
            androidx.work.PeriodicWorkRequestBuilder<AutoBackupWorker>(1, java.util.concurrent.TimeUnit.DAYS).build()
        )
    }

    /** once backups are encrypted, the older unprotected daily copies in the folder are deleted, so no readable copy stays behind */
    private fun removeOldPlainCopies(c: Context, tree: Uri) = runCatching {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val victims = ArrayList<Uri>()
        c.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q ->
            while (q.moveToNext()) { val n = q.getString(1); if (n.startsWith(autoBase().substringBeforeLast(" - ") + " - ") && n.endsWith(".zip")) victims.add(DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0))) }
        }
        victims.forEach { runCatching { DocumentsContract.deleteDocument(c.contentResolver, it) } }
    }

    /** Writes (overwrites) one zip in the chosen folder. */
    suspend fun runAuto(c: Context): String {
        val tree = autoFolder(c) ?: return "לא נבחרה תיקיית גיבוי"
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val target = withContext(Dispatchers.IO) {
            val name = autoBase() + ext(c)
            runCatching {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                var found: Uri? = null
                c.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q ->
                    while (q.moveToNext()) if (q.getString(1) == name) { found = DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0)); break }
                }
                found ?: DocumentsContract.createDocument(c.contentResolver, parent, if (hasPassword(c)) "application/octet-stream" else "application/zip", name)
            }.getOrNull()
        } ?: return "לא ניתן לכתוב לתיקיית הגיבוי"
        val msg = export(c, target)
        if (msg.startsWith("הגיבוי נשמר")) {
            c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putLong("autoBackupAt", System.currentTimeMillis()).apply()
            if (hasPassword(c)) withContext(Dispatchers.IO) { removeOldPlainCopies(c, tree) }
        }
        return msg
    }
}

class AutoBackupWorker(c: Context, p: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(c, p) {
    override suspend fun doWork(): Result =
        if (Backup.runAuto(applicationContext).startsWith("הגיבוי נשמר")) Result.success() else Result.retry()
}
