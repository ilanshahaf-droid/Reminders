package com.ilan.reminders

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONObject
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Files of the "Documents" tab live in the app's private folder (local to this phone). */
object Docs {
    fun dir(c: Context): File = File(c.filesDir, "docs").apply { mkdirs() }
    fun ext(f: File) = f.extension.lowercase()
    private fun prefs(c: Context) = c.getSharedPreferences("docs", Context.MODE_PRIVATE)
    fun favs(c: Context): Set<String> = prefs(c).getStringSet("favs", emptySet()) ?: emptySet()
    fun isFav(c: Context, f: File) = f.name in favs(c)
    fun setFav(c: Context, name: String, on: Boolean) {
        val n = favs(c).toMutableSet()
        if (on) n.add(name) else n.remove(name)
        prefs(c).edit().putStringSet("favs", n).apply()
    }
    fun renameFav(c: Context, from: String, to: String) {
        if (from in favs(c)) { setFav(c, from, false); setFav(c, to, true) }
        val o = openedMap(c); o[from]?.let { o.remove(from); o[to] = it; saveOpened(c, o) }
    }
    private fun openedMap(c: Context): MutableMap<String, Long> {
        val j = runCatching { JSONObject(prefs(c).getString("opened", "{}") ?: "{}") }.getOrElse { JSONObject() }
        val m = mutableMapOf<String, Long>(); j.keys().forEach { m[it] = j.optLong(it) }; return m
    }
    private fun saveOpened(c: Context, m: Map<String, Long>) {
        val j = JSONObject(); m.forEach { (k, v) -> j.put(k, v) }; prefs(c).edit().putString("opened", j.toString()).apply()
    }
    fun markOpened(c: Context, name: String) { val m = openedMap(c); m[name] = System.currentTimeMillis(); saveOpened(c, m) }
    fun openedAt(c: Context, f: File): Long = openedMap(c)[f.name] ?: 0L
    @Synchronized fun setSource(c: Context, name: String, label: String) {
        val j = runCatching { JSONObject(prefs(c).getString("src", "{}") ?: "{}") }.getOrElse { JSONObject() }
        j.put(name, label); prefs(c).edit().putString("src", j.toString()).apply()
    }
    fun sourceOf(c: Context, f: File): String =
        runCatching { JSONObject(prefs(c).getString("src", "{}") ?: "{}").optString(f.name, "") }.getOrDefault("")
    @Synchronized fun moveSource(c: Context, from: String, to: String?) {
        val j = runCatching { JSONObject(prefs(c).getString("src", "{}") ?: "{}") }.getOrElse { JSONObject() }
        val v = j.optString(from, ""); j.remove(from); if (to != null && v.isNotBlank()) j.put(to, v)
        prefs(c).edit().putString("src", j.toString()).apply()
    }
    fun sectionOf(c: Context, f: File): String {
        if (isFav(c, f)) return "מועדפים"
        if (openedAt(c, f) > 0) return "נפתחו לאחרונה"
        val days = (System.currentTimeMillis() - f.lastModified()) / 86_400_000L
        val sameDay = java.time.LocalDate.now() == java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return if (sameDay) "היום" else if (days <= 1) "אתמול" else if (days <= 7) "השבוע" else if (days <= 31) "החודש" else "קודם"
    }
    fun pageView(c: Context) = prefs(c).getBoolean("pageView", false)
    fun setPageView(c: Context, on: Boolean) = prefs(c).edit().putBoolean("pageView", on).apply()
    /** existing documents open straight in the editor (full width, like the Word app); false = the read-only view first */
    fun openInEdit(c: Context) = prefs(c).getBoolean("openInEdit", true)
    fun setOpenInEdit(c: Context, on: Boolean) = prefs(c).edit().putBoolean("openInEdit", on).apply()

    /** Favorites always first, then newest. */
    fun list(c: Context): List<File> {
        val fv = favs(c); val op = openedMap(c)
        return dir(c).listFiles()?.filter { it.isFile && ext(it) in setOf("docx", "pdf", "xlsx", "pptx", "txt") }
            ?.sortedWith(compareByDescending<File> { it.name in fv }.thenByDescending { op[it.name] ?: 0L }.thenByDescending { it.lastModified() }) ?: emptyList()
    }

    // ---- recycle bin: deleted documents are kept 30 days as "<deletedAt>__<name>" ----
    fun trashDir(c: Context): File = File(c.filesDir, "docs_trash").apply { mkdirs() }
    class Trashed(val file: File, val name: String, val deletedAt: Long)
    fun trashList(c: Context): List<Trashed> = (trashDir(c).listFiles() ?: emptyArray()).mapNotNull { f ->
        val ts = f.name.substringBefore("__").toLongOrNull() ?: return@mapNotNull null
        Trashed(f, f.name.substringAfter("__"), ts)
    }.sortedByDescending { it.deletedAt }

    /** Moves the document to the bin and removes what is kept next to it (favorite, cloud link, source label). The cloud copy is marked deleted. */
    fun deleteDoc(c: Context, f: File) {
        val dest = File(trashDir(c), System.currentTimeMillis().toString() + "__" + f.name)
        if (!f.renameTo(dest)) { f.copyTo(dest, true); f.delete() }
        Sync.markDocGone(c, f.name); setFav(c, f.name, false); unlink(c, f.name); moveSource(c, f.name, null); dropHistory(c, f)
        openedMap(c).let { it.remove(f.name); saveOpened(c, it) }
    }

    // ---- version history: the last 10 saved versions (at most one per 2 minutes), encrypted like the documents ----
    private fun histDir(c: Context, f: File) = File(c.filesDir, "docs_hist/" + f.name)
    fun snapshot(c: Context, f: File, force: Boolean = false) {
        runCatching {
            if (!f.exists() || f.length() == 0L) return
            val d = histDir(c, f).apply { mkdirs() }
            val old = d.listFiles()?.sortedByDescending { it.name } ?: emptyList()
            val last = old.firstOrNull()?.name?.substringBefore('.')?.toLongOrNull() ?: 0L
            if (!force && System.currentTimeMillis() - last < 120_000L) return
            File(d, System.currentTimeMillis().toString() + ".docx").docWrite(f.docBytes())
            old.drop(9).forEach { it.delete() }
        }
    }
    fun versions(c: Context, f: File): List<File> = histDir(c, f).listFiles()?.sortedByDescending { it.name } ?: emptyList()
    fun dropHistory(c: Context, f: File) { runCatching { histDir(c, f).deleteRecursively() } }

    /** Puts a document back. It gets a new modified time so the sync treats it as newer than the cloud's "deleted" mark. */
    fun restore(c: Context, t: Trashed): File {
        val target = unique(c, t.name.substringBeforeLast('.'), ext(t.file.let { File(t.name) }))
        if (!t.file.renameTo(target)) { t.file.copyTo(target, true); t.file.delete() }
        target.setLastModified(System.currentTimeMillis())
        Sync.unmarkDocGone(c, target.name)
        return target
    }

    fun purge(c: Context, t: Trashed) { t.file.delete(); Ocr.forget(c, File(dir(c), t.name)) }
    fun purgeExpired(c: Context) {
        val limit = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        trashList(c).filter { it.deletedAt < limit }.forEach { purge(c, it) }
    }

    fun clean(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").trim().ifBlank { "מסמך" }.take(80)

    fun unique(c: Context, base: String, ext: String): File {
        val b = clean(base)
        var f = File(dir(c), "$b.$ext")
        var i = 2
        while (f.exists()) { f = File(dir(c), "$b ($i).$ext"); i++ }
        return f
    }

    @Volatile var lastError = ""
    fun import(c: Context, uri: Uri): File? = runCatching {
        lastError = ""
        var name = "מסמך"
        c.contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) {
                val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) name = it.getString(i) ?: name
            }
        }
        val ext = name.substringAfterLast('.', "").lowercase().ifBlank {
            if (c.contentResolver.getType(uri)?.contains("pdf") == true) "pdf" else if (c.contentResolver.getType(uri)?.startsWith("text/") == true) "txt" else if (c.contentResolver.getType(uri)?.contains("spreadsheet") == true) "xlsx" else if (c.contentResolver.getType(uri)?.contains("presentation") == true) "pptx" else "docx"
        }
        if (ext !in setOf("docx", "pdf", "xlsx", "pptx", "txt")) { lastError = "סוג קובץ לא נתמך ($name)"; return null }
        val same = File(dir(c), clean(name.substringBeforeLast('.')) + "." + ext)
        val size = runCatching { c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        if (same.exists() && size > 0 && DocCrypt.plainLength(same) == size) return same.also { it.setLastModified(System.currentTimeMillis()) }
        val out = unique(c, name.substringBeforeLast('.'), ext)
        c.contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
        DocCrypt.encryptInPlace(out)
        out
    }.onFailure { lastError = (it::class.java.simpleName + ": " + (it.message ?: "")).take(120) }.getOrNull()

    // ---- cloud links (Google Drive / OneDrive via the system file picker) ----
    private fun linksJson(c: Context) = runCatching { JSONObject(prefs(c).getString("links", "{}") ?: "{}") }.getOrElse { JSONObject() }
    private fun saveLinks(c: Context, j: JSONObject) = prefs(c).edit().putString("links", j.toString()).apply()
    fun linkOf(c: Context, f: File): Uri? = linksJson(c).optJSONObject(f.name)?.optString("u")?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
    fun isLinked(c: Context, f: File) = linkOf(c, f) != null
    @Synchronized fun setLink(c: Context, f: File, uri: Uri, mod: Long) {
        val j = linksJson(c); j.put(f.name, JSONObject().put("u", uri.toString()).put("m", mod)); saveLinks(c, j)
    }
    @Synchronized fun unlink(c: Context, name: String) { val j = linksJson(c); j.remove(name); saveLinks(c, j) }
    @Synchronized fun renameLink(c: Context, from: String, to: String) {
        val j = linksJson(c); val o = j.optJSONObject(from) ?: return
        j.remove(from); j.put(to, o); saveLinks(c, j)
    }
    private fun recMod(c: Context, f: File) = linksJson(c).optJSONObject(f.name)?.optLong("m", 0L) ?: 0L
    fun displayName(c: Context, uri: Uri): String? = runCatching {
        c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
        }
    }.getOrNull()
    fun cloudMod(c: Context, uri: Uri): Long = runCatching {
        c.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

    /** Refresh the local copy from the cloud file when it changed elsewhere. Returns false if the cloud could not be read. */
    fun pull(c: Context, f: File): Boolean {
        val u = linkOf(c, f) ?: return true
        return runCatching {
            val m = cloudMod(c, u)
            if (m == 0L || m != recMod(c, f)) {
                val tmp = File(f.parentFile, f.name + ".dl")
                c.contentResolver.openInputStream(u)?.use { ins -> tmp.outputStream().use { ins.copyTo(it) } } ?: error("no stream")
                if (tmp.length() > 0) { f.docWrite(tmp.readBytes()); setLink(c, f, u, m) }
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    /** Write the local file back to its cloud file (in the background). */
    fun push(c: Context, f: File) {
        val u = linkOf(c, f) ?: return
        val app = c.applicationContext
        Thread {
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            try {
                val now = cloudMod(app, u); val rec = recMod(app, f)
                if (now > 0 && rec > 0 && now != rec) {
                    h.post { Toast.makeText(app, "הקובץ בענן השתנה במקום אחר – השינויים נשמרו רק בטלפון. השתמש ב\"שמור בענן\" כדי לדרוס.", Toast.LENGTH_LONG).show() }
                    return@Thread
                }
                app.contentResolver.openOutputStream(u, "wt")?.use { it.write(f.docBytes()) } ?: error("no stream")
                setLink(app, f, u, cloudMod(app, u))
                h.post { Toast.makeText(app, "נשמר גם בענן ☁️", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                h.post { Toast.makeText(app, "השמירה בענן נכשלה – נשמר בטלפון", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /** Overwrite cloud with the local copy, ignoring a conflict. */
    fun forcePush(c: Context, f: File) { val u = linkOf(c, f) ?: return; setLink(c, f, u, cloudMod(c, u)); push(c, f) }

    /** True when the app got a lasting WRITE permission, i.e. saving back to the cloud will work. */
    fun keep(c: Context, uri: Uri): Boolean {
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (runCatching { c.contentResolver.takePersistableUriPermission(uri, rw) }.isSuccess) return true
        runCatching { c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return false
    }

    @Volatile var lastLinked = false

    /** Open a cloud file: keep a local working copy linked to it. */
    fun importLinked(c: Context, uri: Uri): File? {
        lastLinked = keep(c, uri)
        if (!lastLinked) return import(c, uri)
        val j = linksJson(c)
        j.keys().forEach { k ->
            if (j.getJSONObject(k).optString("u") == uri.toString()) {
                val f = File(dir(c), k)
                if (f.exists()) { pull(c, f); f.setLastModified(System.currentTimeMillis()); return f }
            }
        }
        val f = import(c, uri) ?: return null
        setLink(c, f, uri, cloudMod(c, uri))
        return f
    }

    /** Create/choose a cloud file and copy the local file into it, linking them. */
    fun linkTo(c: Context, f: File, uri: Uri): Boolean {
        keep(c, uri)
        return runCatching {
            c.contentResolver.openOutputStream(uri, "wt")?.use { it.write(f.docBytes()) } ?: error("no stream")
            setLink(c, f, uri, cloudMod(c, uri)); true
        }.getOrDefault(false)
    }

    /** a readable copy in the cache for another app (the stored file is encrypted) */
    fun uri(c: Context, f: File): Uri = FileProvider.getUriForFile(c, c.packageName + ".files", DocCrypt.plainCopy(c, f, "" + System.currentTimeMillis() % 100000 + "_" + f.name))
    fun mime(f: File) =
        when (ext(f)) { "txt" -> "text/plain"; "pdf" -> "application/pdf"; "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"; "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"; else -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document" }

    fun share(c: Context, f: File) {
        c.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri(c, f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null
            )
        )
    }

    fun openExternal(c: Context, f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri(c, f), mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { c.startActivity(Intent.createChooser(i, null)) }
            .onFailure { Toast.makeText(c, "אין אפליקציה לפתיחת הקובץ", Toast.LENGTH_SHORT).show() }
    }
}



/** "Save as": pick a name and where to save a copy (Google Drive / OneDrive / this device / inside the app). */
@Composable
fun SaveAsDialog(file: File, onDismiss: () -> Unit, onSavedLocal: () -> Unit, onRenamed: (File) -> Unit = {}) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(file.nameWithoutExtension) }
    var mode by remember { mutableStateOf("") }
    val ext = Docs.ext(file)
    fun fname() = Docs.clean(name) + "." + ext
    /** Every "save as" renames the file in the list to the name it was saved under (one file, no copies). */
    fun adopt(base: String): File {
        val b = Docs.clean(base)
        if (b.isBlank() || b == file.nameWithoutExtension) return file
        val t = Docs.unique(ctx, b, ext)
        if (!file.renameTo(t)) return file
        Sync.markDocGone(ctx, file.name); Docs.renameFav(ctx, file.name, t.name)
        Docs.renameLink(ctx, file.name, t.name); Docs.moveSource(ctx, file.name, t.name)
        android.os.Handler(android.os.Looper.getMainLooper()).post { onRenamed(t) }
        return t
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        if (mode == "drive") {
                            // the name typed in the Drive picker wins over the one proposed in this dialog
                            val picked = Docs.displayName(ctx, uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                            val target = adopt(picked ?: name)
                            Docs.linkTo(ctx, target, uri)
                        } else {
                            ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(file.docBytes()) } ?: error("no stream")
                            adopt(Docs.displayName(ctx, uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: name)
                            true
                        }
                    }.getOrDefault(false)
                }
                Toast.makeText(
                    ctx, if (!ok) "השמירה נכשלה" else if (mode == "drive") "נשמר ב-Drive ☁️ (הקובץ ברשימה מקושר ומשתמש באותו שם)" else "נשמר במכשיר (שם הקובץ ברשימה עודכן)", Toast.LENGTH_LONG
                ).show()
                if (ok) { onSavedLocal(); onDismiss() }
            }
        }
    }
    fun launchCreate(m: String, initial: Uri?) {
        mode = m
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Docs.mime(file))
            .putExtra(Intent.EXTRA_TITLE, fname())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        if (initial != null) runCatching { i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial) }
        runCatching { create.launch(i) }.onFailure { Toast.makeText(ctx, "לא ניתן לפתוח את בורר השמירה", Toast.LENGTH_SHORT).show() }
    }

    fun sendTo(pkg: String, label: String) {
        val f = File(File(ctx.cacheDir, "share").apply { mkdirs() }, fname())
        runCatching {
            f.writeBytes(file.docBytes())
            val i = Intent(Intent.ACTION_SEND).setType(Docs.mime(file))
                .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f))
                .putExtra(Intent.EXTRA_TITLE, fname()).putExtra(Intent.EXTRA_SUBJECT, fname())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).setPackage(pkg)
            ctx.startActivity(i)
            adopt(name); onSavedLocal()
            onDismiss()
        }.onFailure { Toast.makeText(ctx, "$label לא מותקן או לא מקבל קבצים", Toast.LENGTH_SHORT).show() }
    }

    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("שמירה בשם") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("שם הקובץ") }, singleLine = true, trailingIcon = { if (name.isNotEmpty()) IconButton({ name = "" }) { Icon(Icons.Default.Close, "נקה שם") } }, modifier = Modifier.fillMaxWidth())
                Text("שמור ב:", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                OutlinedButton({ sendTo("com.google.android.apps.docs", "Google Drive") }, Modifier.fillMaxWidth()) { Text("☁️ Google Drive – באפליקציה (עותק)") }
                OutlinedButton({ launchCreate("drive", DocumentsContract.buildDocumentUri("com.google.android.apps.docs.storage", "root")) }, Modifier.fillMaxWidth()) { Text("☁️ Google Drive – מקושר (בורר המערכת)") }
                OutlinedButton({ sendTo("com.microsoft.skydrive", "OneDrive") }, Modifier.fillMaxWidth()) { Text("☁️ OneDrive") }
                OutlinedButton({ launchCreate("device", DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")) }, Modifier.fillMaxWidth()) { Text("📱 במכשיר") }
                OutlinedButton({
                    val c = adopt(name)
                    Toast.makeText(ctx, "שם הקובץ עודכן: ${c.nameWithoutExtension}", Toast.LENGTH_SHORT).show()
                    onSavedLocal(); onDismiss()
                }, Modifier.fillMaxWidth()) { Text("📂 עותק באפליקציה") }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("ביטול") } }
    )
}

/** Starting points for a new Word document (name, html). */
internal val DOC_TEMPLATES = listOf(
    "📄 מסמך ריק" to "",
    "🗒 סיכום פגישה" to "<h1>סיכום פגישה</h1><p><b>תאריך:</b> </p><p><b>משתתפים:</b> </p><h2>נושאים</h2><ul><li> </li></ul><h2>החלטות</h2><ul><li> </li></ul><h2>משימות להמשך</h2><ul class=\"cl\"><li> </li></ul>",
    "📅 לוז שבועי" to "<h1>לוז שבועי</h1><table dir=\"rtl\"><tr><td><b>יום</b></td><td><b>שעה</b></td><td><b>פעילות</b></td></tr><tr><td>ראשון</td><td> </td><td> </td></tr><tr><td>שני</td><td> </td><td> </td></tr><tr><td>שלישי</td><td> </td><td> </td></tr><tr><td>רביעי</td><td> </td><td> </td></tr><tr><td>חמישי</td><td> </td><td> </td></tr></table><p> </p>",
    "✅ רשימת משימות" to "<h1>רשימת משימות</h1><ul class=\"cl\"><li> </li><li> </li><li> </li></ul>",
    "✉️ מכתב" to "<p style=\"text-align:left\"> </p><p>לכבוד: </p><p>הנדון: <b> </b></p><p>שלום רב,</p><p> </p><p>בברכה,</p><p> </p>",
    "📝 סיכום הדרכה / מפגש" to "<h1>סיכום מפגש</h1><table dir=\"rtl\"><tr><td><b>תאריך</b></td><td> </td></tr><tr><td><b>משתתפים</b></td><td> </td></tr><tr><td><b>נושא</b></td><td> </td></tr></table><h2>עיקרי הדברים</h2><p> </p><h2>המשך / מעקב</h2><ul class=\"cl\"><li> </li></ul>"
)

/** Intent for "save to Drive / OneDrive" (creates a cloud file the app can keep writing to). */
internal fun cloudCreateIntent(f: File): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Docs.mime(f))
        .putExtra(Intent.EXTRA_TITLE, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocsHost(onReminders: () -> Unit, onNotes: () -> Unit, onDiary: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = appDark()
    var tick by remember { mutableStateOf(0) }
    val files = remember(tick) { Docs.list(ctx) }
    var editing by remember { mutableStateOf<File?>(null) }
    var autoPdf by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var template by remember { mutableStateOf("") }
    var viewing by remember { mutableStateOf<File?>(null) }
    var sheeting by remember { mutableStateOf<File?>(null) }
    var sliding by remember { mutableStateOf<File?>(null) }
    var texting by remember { mutableStateOf<File?>(null) }
    fun openIt(f: File) { Docs.markOpened(ctx, f.name); tick++; when (Docs.ext(f)) { "pdf" -> viewing = f; "xlsx" -> sheeting = f; "pptx" -> sliding = f; "txt" -> texting = f; else -> editing = f } }
    var organizing by remember { mutableStateOf<File?>(null) }
    var toolsMenu by remember { mutableStateOf(false) }
    var mergeDlg by remember { mutableStateOf(false) }
    var mergePick by remember { mutableStateOf(listOf<String>()) }
    var job by remember { mutableStateOf<PdfJobSpec?>(null) }
    var scanShots by remember { mutableStateOf(listOf<ByteArray>()) }
    var scanDlg by remember { mutableStateOf(false) }
    var compressDlg by remember { mutableStateOf(false) }
    var compressFile by remember { mutableStateOf<File?>(null) }
    var compressOrig by remember { mutableStateOf(0L) }
    val shotFile = remember { File(ctx.cacheDir, "share").apply { mkdirs() }.let { File(it, "scan.jpg") } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && shotFile.exists() && shotFile.length() > 0) { scanShots = listOf(shotFile.readBytes()); scanDlg = true }
    }
    val scanScope = rememberCoroutineScope()
    var scanSrcDlg by remember { mutableStateOf(false) }
    var trashDlg by remember { mutableStateOf(false) }
    var trashTick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { Docs.purgeExpired(ctx) }
    val onScanUris: (List<android.net.Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) scanScope.launch {
            val blobs = withContext(Dispatchers.IO) { uris.mapNotNull { u -> runCatching { ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() } }.getOrNull() } }
            if (blobs.isEmpty()) Toast.makeText(ctx, "לא נמצאו תמונות", Toast.LENGTH_SHORT).show() else { scanShots = blobs; scanDlg = true }
        }
    }
    val galleryPick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { onScanUris(it) }
    val filesPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { onScanUris(it) }
    fun shoot() {
        scanDlg = false
        runCatching { shotFile.delete(); camera.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", shotFile)) }
            .onFailure { Toast.makeText(ctx, "המצלמה לא זמינה", Toast.LENGTH_SHORT).show() }
    }
    val scope = rememberCoroutineScope()
    val imgPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val blobs = withContext(Dispatchers.IO) {
                uris.mapNotNull { u ->
                    runCatching {
                        val b = ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() }
                        b to (ctx.contentResolver.getType(u) ?: "image/*")
                    }.getOrNull()
                }
            }
            if (blobs.isEmpty()) Toast.makeText(ctx, "לא נמצאו תמונות", Toast.LENGTH_SHORT).show()
            else job = PdfJobSpec("images", "תמונות", blobs)
        }
    }
    val pendingScan = PendingOpen.scanBlobs
    LaunchedEffect(pendingScan) {
        if (pendingScan != null) { PendingOpen.scanBlobs = null; scanShots = pendingScan; scanDlg = true }
    }
    val pendingTpl = PendingOpen.template
    LaunchedEffect(pendingTpl) {
        if (pendingTpl != null) { PendingOpen.template = null; template = pendingTpl; creating = true }
    }
    val pending = PendingOpen.file
    LaunchedEffect(pending) {
        if (pending != null) {
            PendingOpen.file = null; tick++
            openIt(pending)
        }
    }
    var menuFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick) { if (Sync.configured(ctx)) Sync.schedulePush(ctx) }
    DisposableEffect(Unit) {
        val p = Sync.prefs(ctx)
        val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k == "docsChangedAt") tick++ }
        p.registerOnSharedPreferenceChangeListener(l)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(l) }
    }
    var ocrBusy by remember { mutableStateOf<String?>(null) }
    var ocrShow by remember { mutableStateOf<File?>(null) }
    fun ocrRun(f: File) {
        ocrBusy = "מתחיל…"
        scope.launch {
            val ok = runCatching { Ocr.run(ctx, f) { p, n -> ocrBusy = "עמוד $p מתוך $n" } }
            ocrBusy = null
            ok.onSuccess { t ->
                if (t.isBlank()) Toast.makeText(ctx, "לא זוהה טקסט", Toast.LENGTH_LONG).show() else ocrShow = f
            }.onFailure { Toast.makeText(ctx, "הזיהוי נכשל", Toast.LENGTH_LONG).show() }
        }
    }
    var renaming by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<File?>(null) }

    var linkTarget by remember { mutableStateOf<File?>(null) }
    var saveAsFor by remember { mutableStateOf<File?>(null) }
    var pendingLabel by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("all") }
    var newDlg by remember { mutableStateOf(false) }
    var openDlg by remember { mutableStateOf(false) }
    var sortBy by remember { mutableStateOf(ctx.getSharedPreferences("docs", Context.MODE_PRIVATE).getString("sortBy", "recent") ?: "recent") }
    var sortMenu by remember { mutableStateOf(false) }
    val shown = files.filter { f ->
        (typeFilter == "all" || (typeFilter == "scan" && Docs.sourceOf(ctx, f) == "סריקה") || Docs.ext(f) == typeFilter) && (query.isBlank() || f.shownName.contains(query.trim(), ignoreCase = true))
    }.let { l -> when (sortBy) { "name" -> l.sortedBy { it.shownName.lowercase() }; "size" -> l.sortedByDescending { it.length() }; else -> l } }
    fun pickedUri(r: androidx.activity.result.ActivityResult): Uri? {
        val d = r.data ?: return null
        return d.data ?: d.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }
    val cloudOpen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = pickedUri(r)
        if (uri != null) {
            Toast.makeText(ctx, "טוען את הקובץ מהענן…", Toast.LENGTH_SHORT).show()
            scope.launch {
                val f = withContext(Dispatchers.IO) { runCatching { Docs.importLinked(ctx, uri) }.getOrNull() }
                if (f == null) Toast.makeText(ctx, "לא הצלחתי לפתוח את הקובץ: " + Docs.lastError, Toast.LENGTH_LONG).show()
                else {
                    tick++
                    if (pendingLabel.isNotBlank()) Docs.setSource(ctx, f.name, pendingLabel)
                    if (!Docs.isLinked(ctx, f)) Toast.makeText(ctx, "נפתח כעותק – השירות לא מאפשר שמירה חזרה. אפשר לשמור בענן מתפריט ⋮", Toast.LENGTH_LONG).show()
                    openIt(f)
                }
            }
        } else {
            Toast.makeText(ctx, "האפליקציה חזרה בלי קובץ (קוד ${r.resultCode}, נתונים: ${if (r.data == null) "אין" else "יש"})", Toast.LENGTH_LONG).show()
        }
    }
    val cloudGet = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = pickedUri(r)
        if (uri != null) {
            scope.launch {
                val f = withContext(Dispatchers.IO) { Docs.import(ctx, uri) }
                if (f == null) Toast.makeText(ctx, "לא הצלחתי לפתוח את הקובץ: " + Docs.lastError, Toast.LENGTH_LONG).show()
                else { tick++; openIt(f) }
            }
        }
    }
    /** Opens the service's own file picker (Drive / OneDrive app UI); falls back to the system picker. */
    fun openIn(pkg: String, name: String) {
        val mimes = arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
        val grant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        fun mk(action: String) = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, mimes).addFlags(grant).setPackage(pkg)
        pendingLabel = name
        val ok = listOf(Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT).any { a ->
            runCatching { cloudOpen.launch(mk(a)) }.isSuccess
        }
        if (!ok) Toast.makeText(ctx, "$name לא מותקן או לא מאפשר בחירת קבצים", Toast.LENGTH_SHORT).show()
    }
    val cloudSave = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data; val f = linkTarget; linkTarget = null
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null && f != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    val done = Docs.linkTo(ctx, f, uri)
                    if (done) {
                        // keep the name chosen in the Drive picker: rename the local file (and its favourite / link / source) to match
                        val picked = Docs.displayName(ctx, uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                        if (picked != null && Docs.clean(picked) != f.nameWithoutExtension) {
                            val t = Docs.unique(ctx, picked, Docs.ext(f))
                            if (f.renameTo(t)) { Sync.markDocGone(ctx, f.name); Docs.renameFav(ctx, f.name, t.name); Docs.renameLink(ctx, f.name, t.name); Docs.moveSource(ctx, f.name, t.name) }
                        }
                    }
                    done
                }
                Toast.makeText(ctx, if (ok) "נשמר בענן ☁️ ומקושר לקובץ" else "השמירה בענן נכשלה", Toast.LENGTH_SHORT).show()
                tick++
            }
        }
    }
    fun openDoc(f: File) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Docs.pull(ctx, f) }
            if (!ok) Toast.makeText(ctx, "אין גישה לענן – נפתח העותק שבטלפון", Toast.LENGTH_SHORT).show()
            openIt(f)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val f = Docs.import(ctx, uri)
            if (f == null) Toast.makeText(ctx, "אפשר לייבא קובצי Word, Excel, PowerPoint, PDF וטקסט", Toast.LENGTH_SHORT).show()
            else { tick++; Toast.makeText(ctx, "הקובץ נוסף", Toast.LENGTH_SHORT).show() }
        }
    }

    BackHandler(enabled = editing == null && !creating && viewing == null && organizing == null && sheeting == null && sliding == null && texting == null) { onReminders() }

    Box(Modifier.fillMaxSize().background(cs.background)) {
        if (organizing != null) {
            PdfOrganizerScreen(organizing!!, dark, onClose = { organizing = null; tick++ })
        } else if (texting != null) {
            TxtScreen(texting!!, onClose = { texting = null; tick++ })
        } else if (sliding != null) {
            SlideScreen(sliding!!, dark, onClose = { sliding = null; tick++ })
        } else if (sheeting != null) {
            SheetScreen(sheeting!!, dark, onClose = { sheeting = null; tick++ })
        } else if (viewing != null) {
            PdfViewerScreen(viewing!!, dark, onClose = { viewing = null; tick++ })
        } else if (editing != null || creating) {
            DocEditorScreen(editing, dark, template, autoPdf = autoPdf, onPdfCreated = { typeFilter = "all"; tick++ }, onClose = { editing = null; creating = false; template = ""; autoPdf = false; tick++ })
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
                TabSwitch("docs", onReminders = onReminders, onNotes = onNotes, onDocs = {}, hPad = 6.dp, onDiary = onDiary)
                Column(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                    Text("מסמכים", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        if (files.isEmpty()) "אין מסמכים עדיין" else "${files.size} מסמכים",
                        style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
                // same search shape as the other screens: a full-width pill with a search icon
                OutlinedTextField(
                    query, { query = it }, singleLine = true, placeholder = { Text("חיפוש מסמך") },
                    shape = RoundedCornerShape(28.dp),
                    leadingIcon = { Icon(Icons.Default.Search, "חיפוש", tint = cs.onSurfaceVariant) },
                    trailingIcon = if (query.isNotEmpty()) {
                        { IconButton({ query = "" }) { Icon(Icons.Default.Close, "נקה חיפוש") } }
                    } else null,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = cs.surface, unfocusedContainerColor = cs.surface,
                        focusedBorderColor = cs.primary, unfocusedBorderColor = cs.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TypeChip("הכול", typeFilter == "all", Color(0xFF3F4A6B)) { typeFilter = "all" }
                    TypeChip("Word", typeFilter == "docx", Color(0xFF1E5BB8)) { typeFilter = "docx" }
                    TypeChip("Excel", typeFilter == "xlsx", Color(0xFF1E8E3E)) { typeFilter = "xlsx" }
                    TypeChip("PPT", typeFilter == "pptx", Color(0xFFD32F2F)) { typeFilter = "pptx" }
                    TypeChip("סריקות", typeFilter == "scan", Color(0xFF00838F)) { typeFilter = "scan" }
                    TypeChip("PDF", typeFilter == "pdf", Color(0xFF6A1B9A)) { typeFilter = "pdf" }
                    TypeChip("TXT", typeFilter == "txt", Color(0xFF546E7A)) { typeFilter = "txt" }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${shown.size} מסמכים", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Box {
                        TextButton({ sortMenu = true }) { Text("מיון: " + when (sortBy) { "name" -> "שם"; "size" -> "גודל"; else -> "אחרונים" } + " ▾") }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            listOf("recent" to "אחרונים (מקובץ לפי זמן)", "name" to "שם", "size" to "גודל").forEach { (k, l) ->
                                DropdownMenuItem(text = { Text(l, fontWeight = if (sortBy == k) FontWeight.Bold else FontWeight.Normal) }, onClick = {
                                    sortMenu = false; sortBy = k; ctx.getSharedPreferences("docs", Context.MODE_PRIVATE).edit().putString("sortBy", k).apply()
                                })
                            }
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 150.dp)) {
                    if (files.isEmpty()) item {
                        Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "אין מסמכים עדיין. אפשר ליצור מסמך חדש, או לפתוח קובץ Word, Excel או PDF מהטלפון או מהענן.",
                                color = cs.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({ newDlg = true }) {
                                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("מסמך חדש")
                                }
                                OutlinedButton({ openDlg = true }) { Text("פתיחת קובץ") }
                            }
                        }
                    }
                    if (files.isNotEmpty() && shown.isEmpty()) item {
                        Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("לא נמצאו מסמכים לחיפוש או לסינון הנוכחי", color = cs.onSurfaceVariant)
                            OutlinedButton({ query = ""; typeFilter = "all" }) { Text("נקה חיפוש וסינון") }
                        }
                    }
                    shown.forEachIndexed { idx, f ->
                      val sec = Docs.sectionOf(ctx, f)
                      if (sortBy == "recent" && (idx == 0 || sec != Docs.sectionOf(ctx, shown[idx - 1]))) item(key = "h_$sec") {
                          Text(sec, Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp), style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant, fontWeight = FontWeight.Bold)
                      }
                      item(key = f.name) {
                        val isPdf = Docs.ext(f) == "pdf"
                        Box {
                            Surface(
                                shape = RoundedCornerShape(16.dp), color = cs.surface, shadowElevation = 1.dp,
                                modifier = Modifier.fillMaxWidth().combinedClickable(
                                    onClick = { openDoc(f) },
                                    onLongClick = { menuFor = f.name }
                                )
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    DocTypeIcon(Docs.ext(f), 40.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.Top) {
                                            if (Docs.isFav(ctx, f)) { Icon(AppIcons.Star, "מועדף", Modifier.size(16.dp), tint = cs.primary); Spacer(Modifier.width(4.dp)) }
                                            if (Docs.isLinked(ctx, f)) { Icon(AppIcons.Cloud, "מקושר לענן", Modifier.size(16.dp), tint = cs.primary); Spacer(Modifier.width(4.dp)) }
                                            Text(f.shownName, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                        // fixed template: line 1 = type · source · date, line 2 = size; every part is isolated so numbers and units never flip
                                        fun iso(x: String) = "\u2068" + x + "\u2069"
                                        Text(
                                            iso(when (Docs.ext(f)) { "pdf" -> "PDF"; "xlsx" -> "Excel"; "pptx" -> "PowerPoint"; "txt" -> "טקסט"; else -> "Word" }) +
                                                Docs.sourceOf(ctx, f).let { if (it.isBlank()) "" else " · " + iso(it) } +
                                                " · " + iso(SimpleDateFormat("d.M.yyyy HH:mm", Locale.US).format(Date(f.lastModified()))),
                                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "גודל: " + iso(if (f.length() > 1_000_000) "%.1f MB".format(Locale.US, f.length() / 1e6) else "${f.length() / 1000 + 1} KB"),
                                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant
                                        )
                                    }
                                    IconButton({ menuFor = f.name }, Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, "עוד") }
                                }
                            }
                            DropdownMenu(expanded = menuFor == f.name, onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(text = { Text(if (isPdf) "פתח וסמן" else if (Docs.ext(f) == "xlsx" || Docs.ext(f) == "pptx") "פתח וערוך" else "ערוך") }, onClick = {
                                    menuFor = null; openDoc(f)
                                })
                                DropdownMenuItem(text = { Text(if (Docs.isFav(ctx, f)) "הסר ממועדפים" else "⭐ הוסף למועדפים") }, onClick = {
                                    menuFor = null; Docs.setFav(ctx, f.name, !Docs.isFav(ctx, f)); tick++
                                })
                                if (Docs.isLinked(ctx, f)) {
                                    DropdownMenuItem(text = { Text("☁️ דרוס את הקובץ בענן") }, onClick = { menuFor = null; Docs.forcePush(ctx, f) })
                                    DropdownMenuItem(text = { Text("נתק מהענן") }, onClick = { menuFor = null; Docs.unlink(ctx, f.name); tick++ })
                                } else DropdownMenuItem(text = { Text("☁️ שמור ב-Drive / OneDrive") }, onClick = {
                                    menuFor = null; linkTarget = f
                                    cloudSave.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Docs.mime(f))
                                        .putExtra(Intent.EXTRA_TITLE, f.name)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
                                })
                                if (isPdf) DropdownMenuItem(text = { Text("🔤 זיהוי טקסט (OCR)") }, onClick = { menuFor = null; ocrRun(f) })
                                if (isPdf && Ocr.text(ctx, f) != null) DropdownMenuItem(text = { Text("📝 הטקסט שזוהה") }, onClick = { menuFor = null; ocrShow = f })
                                if (Docs.ext(f) == "docx") DropdownMenuItem(text = { Text("📄 שמור כ-PDF") }, onClick = { menuFor = null; autoPdf = true; editing = f })
                                if (isPdf) DropdownMenuItem(text = { Text("ארגן עמודים") }, onClick = { menuFor = null; organizing = f })
                                DropdownMenuItem(text = { Text("פתח באפליקציה אחרת") }, onClick = { menuFor = null; Docs.openExternal(ctx, f) })
                                DropdownMenuItem(text = { Text("שתף") }, onClick = { menuFor = null; Docs.share(ctx, f) })
                                DropdownMenuItem(text = { Text("שמירה בשם…") }, onClick = { menuFor = null; saveAsFor = f })
                                DropdownMenuItem(text = { Text("שנה שם") }, onClick = { menuFor = null; renameText = f.shownName; renaming = f })
                                DropdownMenuItem(text = { Text("מחק", color = cs.error) }, onClick = { menuFor = null; deleting = f })
                            }
                        }
                      }
                    }
                }
            }
            // compact floating dock: one pill with New / Open / Tools
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 14.dp),
                shape = RoundedCornerShape(32.dp), color = cs.surface, shadowElevation = 10.dp, tonalElevation = 2.dp
            ) {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(onClick = { newDlg = true }, shape = RoundedCornerShape(26.dp), color = cs.primary, modifier = Modifier.height(46.dp)) {
                        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Add, null, tint = cs.onPrimary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("חדש", color = cs.onPrimary, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                    }
                    Surface(onClick = { openDlg = true }, shape = RoundedCornerShape(26.dp), color = Color.Transparent, modifier = Modifier.height(46.dp)) {
                        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppIcons.Folder, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp))
                            Text("פתיחה", fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                        }
                    }
                    Box {
                        Surface(onClick = { toolsMenu = true }, shape = RoundedCornerShape(26.dp), color = Color.Transparent, modifier = Modifier.height(46.dp)) {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.Build, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp))
                                Text("כלים", fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                            }
                        }
                        DropdownMenu(expanded = toolsMenu, onDismissRequest = { toolsMenu = false }) {
                            DropdownMenuItem(text = { Text("📷 סריקה ל-PDF") }, onClick = { toolsMenu = false; scanShots = emptyList(); scanSrcDlg = true })
                            DropdownMenuItem(text = { Text("🔎 חיפוש בכל האפליקציה") }, onClick = { toolsMenu = false; GlobalSearch.open = true })
                            DropdownMenuItem(text = { Text("🗑 סל מחזור (${trashTick.let { Docs.trashList(ctx).size }})") }, onClick = { toolsMenu = false; trashDlg = true })
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Column { Text("📑 איחוד קובצי PDF"); Text("חיבור כמה קבצים לקובץ אחד", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) } },
                                onClick = {
                                    toolsMenu = false
                                    if (files.count { Docs.ext(it) == "pdf" } < 2) Toast.makeText(ctx, "צריך לפחות שני קובצי PDF ברשימה", Toast.LENGTH_SHORT).show()
                                    else { mergePick = emptyList(); mergeDlg = true }
                                })
                            DropdownMenuItem(
                                text = { Column { Text("🗜 דחיסת PDF"); Text("הקטנת הקובץ, למשל לשליחה במייל", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) } },
                                onClick = {
                                    toolsMenu = false
                                    if (files.none { Docs.ext(it) == "pdf" }) Toast.makeText(ctx, "אין קובצי PDF ברשימה", Toast.LENGTH_SHORT).show() else compressDlg = true
                                })
                        }
                    }
                }
            }
        }
    }

    saveAsFor?.let { f -> SaveAsDialog(f, { saveAsFor = null }, { tick++ }) }

    ocrBusy?.let { msg ->
        AlertDialog(
            onDismissRequest = {}, title = { Text("מזהה טקסט…") }, confirmButton = {},
            text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(14.dp)); Text(msg) } }
        )
    }
    ocrShow?.let { f ->
        val t = remember(f) { Ocr.text(ctx, f).orEmpty() }
        AlertDialog(
            onDismissRequest = { ocrShow = null }, title = { Text("הטקסט שזוהה") },
            text = {
                Column {
                    Text("הטקסט נשמר, ומעכשיו החיפוש הגלובלי ימצא את המסמך גם לפי התוכן שלו.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(t, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = {
                TextButton({
                    val now = System.currentTimeMillis()
                    val esc = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")
                    scope.launch { Notes.save(ctx, Note(now, f.nameWithoutExtension, esc, t, "", false, 0, now, now, 0)) }
                    Toast.makeText(ctx, "נוצר פתק", Toast.LENGTH_SHORT).show(); ocrShow = null
                }) { Text("📝 צור פתק") }
            },
            dismissButton = {
                Row {
                    TextButton({
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("ocr", t))
                        Toast.makeText(ctx, "הועתק", Toast.LENGTH_SHORT).show()
                    }) { Text("העתק") }
                    TextButton({ ocrShow = null }) { Text("סגור") }
                }
            }
        )
    }

    if (scanDlg && scanShots.isNotEmpty()) ScanEditorScreen(
        scanShots, dark,
        onClose = { scanDlg = false; scanShots = emptyList() },
        onCreated = { f -> scanDlg = false; scanShots = emptyList(); tick++; openIt(f) }
    )

    if (trashDlg) {
        val items = remember(trashTick) { Docs.trashList(ctx) }
        AlertDialog(
            onDismissRequest = { trashDlg = false }, title = { Text("סל מחזור") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (items.isEmpty()) Text("הסל ריק. קבצים שנמחקים נשמרים כאן 30 יום.")
                    items.forEach { t ->
                        val left = 30 - ((System.currentTimeMillis() - t.deletedAt) / 86400000L).toInt()
                        Surface(shape = RoundedCornerShape(12.dp), color = cs.surfaceVariant) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("יימחק סופית בעוד ${left.coerceAtLeast(0)} ימים", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                }
                                TextButton({ Docs.restore(ctx, t); trashTick++; tick++ }) { Text("שחזר") }
                                TextButton({ Docs.purge(ctx, t); trashTick++ }) { Text("מחק", color = cs.error) }
                            }
                        }
                    }
                }
            },
            confirmButton = { if (items.isNotEmpty()) TextButton({ items.forEach { Docs.purge(ctx, it) }; trashTick++ }) { Text("רוקן סל", color = cs.error) } },
            dismissButton = { TextButton({ trashDlg = false }) { Text("סגור") } }
        )
    }

    if (scanSrcDlg) AlertDialog(
        onDismissRequest = { scanSrcDlg = false }, title = { Text("סריקה ל-PDF – מאיפה?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({ scanSrcDlg = false; shoot() }, Modifier.fillMaxWidth()) { Text("📷 מצלמה") }
                OutlinedButton({
                    scanSrcDlg = false
                    runCatching { galleryPick.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        .onFailure { Toast.makeText(ctx, "הגלריה לא זמינה", Toast.LENGTH_SHORT).show() }
                }, Modifier.fillMaxWidth()) { Text("🖼 גלריה") }
                OutlinedButton({ scanSrcDlg = false; filesPick.launch(arrayOf("image/*")) }, Modifier.fillMaxWidth()) { Text("📁 הקבצים שלי") }
            }
        },
        confirmButton = {}, dismissButton = { TextButton({ scanSrcDlg = false }) { Text("ביטול") } }
    )

    if (compressDlg) AlertDialog(
        onDismissRequest = { compressDlg = false; compressFile = null }, title = { Text(if (compressFile == null) "דחיסת PDF – בחר קובץ" else "רמת דחיסה") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val cf = compressFile
                if (cf == null) files.filter { Docs.ext(it) == "pdf" }.forEach { f ->
                    OutlinedButton({ compressFile = f }, Modifier.fillMaxWidth()) { Text(f.shownName + "  ·  " + f.length() / 1024 + " KB", maxLines = 1) }
                } else {
                    Text("הדחיסה הופכת כל עמוד לתמונה, כך שהטקסט כבר לא ניתן לסימון או חיפוש. נוצר קובץ חדש והמקור נשמר.", style = MaterialTheme.typography.bodySmall)
                    listOf("medium" to "בינונית (איכות טובה)", "strong" to "חזקה (קטן יותר)").forEach { (lv, label) ->
                        Button({
                            compressDlg = false; compressFile = null; compressOrig = cf.length()
                            scope.launch {
                                val b = withContext(Dispatchers.IO) { cf.docBytes() }
                                job = PdfJobSpec("compress", cf.nameWithoutExtension + " (דחוס)", listOf(b to "application/pdf"), lv)
                            }
                        }, Modifier.fillMaxWidth()) { Text(label) }
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton({ compressDlg = false; compressFile = null }) { Text("ביטול") } }
    )

    if (newDlg) AlertDialog(
        onDismissRequest = { newDlg = false }, title = { Text("מסמך חדש") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({ newDlg = false; sheeting = Docs.unique(ctx, "גיליון חדש", "xlsx") }, Modifier.fillMaxWidth()) { Text("📗 גיליון Excel חדש") }
                OutlinedButton({ newDlg = false; sliding = Docs.unique(ctx, "מצגת חדשה", "pptx") }, Modifier.fillMaxWidth()) { Text("📙 מצגת PowerPoint חדשה") }
                Text("מסמך Word חדש", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                DOC_TEMPLATES.forEach { (n, h) ->
                    OutlinedButton({ newDlg = false; template = h; creating = true }, Modifier.fillMaxWidth()) { Text(n) }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton({ newDlg = false }) { Text("ביטול") } }
    )

    if (openDlg) AlertDialog(
        onDismissRequest = { openDlg = false }, title = { Text("פתיחת קובץ מ…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({
                    openDlg = false
                    picker.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "text/plain", "application/octet-stream"))
                }, Modifier.fillMaxWidth()) { Text("📱 מכשיר זה") }
                OutlinedButton({ openDlg = false; openIn("com.google.android.apps.docs", "Google Drive") }, Modifier.fillMaxWidth()) { Text("☁️ Google Drive") }
                OutlinedButton({ openDlg = false; openIn("com.microsoft.skydrive", "OneDrive") }, Modifier.fillMaxWidth()) { Text("☁️ OneDrive") }
                OutlinedButton({
                    openDlg = false
                    cloudGet.launch(Intent.createChooser(
                        Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation")),
                        "פתח מ…"
                    ))
                }, Modifier.fillMaxWidth()) { Text("🗂 מקור אחר (כל אפליקציה)") }
            }
        },
        confirmButton = {}, dismissButton = { TextButton({ openDlg = false }) { Text("ביטול") } }
    )

    if (mergeDlg) {
        val pdfs = files.filter { Docs.ext(it) == "pdf" }
        AlertDialog(
            onDismissRequest = { mergeDlg = false }, title = { Text("איחוד קובצי PDF") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("סמן את הקבצים לפי הסדר שבו הם יחוברו", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    pdfs.forEach { f ->
                        val idx = mergePick.indexOf(f.name)
                        Row(
                            Modifier.fillMaxWidth().combinedClickable(onClick = {
                                mergePick = if (idx >= 0) mergePick - f.name else mergePick + f.name
                            }).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (idx >= 0) "${idx + 1}" else "○", Modifier.width(28.dp), fontWeight = FontWeight.Bold, color = cs.primary)
                            Text(f.shownName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({
                    val picked = mergePick.map { File(Docs.dir(ctx), it) }.filter { it.exists() }
                    mergeDlg = false
                    if (picked.size >= 2) scope.launch {
                        val blobs = withContext(Dispatchers.IO) { picked.map { it.docBytes() to "application/pdf" } }
                        job = PdfJobSpec("merge", "איחוד PDF", blobs)
                    } else Toast.makeText(ctx, "בחר לפחות שני קבצים", Toast.LENGTH_SHORT).show()
                }, enabled = mergePick.size >= 2) { Text("אחד") }
            },
            dismissButton = { TextButton({ mergeDlg = false }) { Text("ביטול") } }
        )
    }
    job?.let { spec ->
        PdfJobRunner(
            spec,
            onResult = { b64 ->
                job = null
                scope.launch(Dispatchers.IO) {
                    val out = runCatching {
                        val f = Docs.unique(ctx, spec.name, "pdf")
                        f.docWrite(Base64.decode(b64, Base64.DEFAULT)); f
                    }.getOrNull()
                    withContext(Dispatchers.Main) {
                        if (out != null) {
                            if (spec.kind == "compress" && out.length() >= compressOrig) {
                                out.delete()
                                Toast.makeText(ctx, "הקובץ כבר קטן – הדחיסה לא הקטינה אותו", Toast.LENGTH_LONG).show()
                            } else {
                                tick++
                                val extra = if (spec.kind == "compress") " (${compressOrig / 1024} KB ← ${out.length() / 1024} KB)" else ""
                                Toast.makeText(ctx, "נוצר: ${out.nameWithoutExtension}$extra", Toast.LENGTH_LONG).show()
                            }
                        }
                        else Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onFail = { m -> job = null; Toast.makeText(ctx, m, Toast.LENGTH_LONG).show() }
        )
    }
    renaming?.let { f ->
        AlertDialog(
            onDismissRequest = { renaming = null }, title = { Text("שינוי שם") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true, trailingIcon = { if (renameText.isNotEmpty()) IconButton({ renameText = "" }) { Icon(Icons.Default.Close, "נקה שם") } }) },
            confirmButton = {
                TextButton({
                    val target = File(Docs.dir(ctx), Docs.clean(renameText) + "." + Docs.ext(f))
                    if (target.name != f.name) {
                        if (target.exists()) Toast.makeText(ctx, "כבר קיים קובץ בשם הזה", Toast.LENGTH_SHORT).show()
                        else { if (f.renameTo(target)) { Sync.markDocGone(ctx, f.name); Docs.renameFav(ctx, f.name, target.name); Docs.renameLink(ctx, f.name, target.name); Docs.moveSource(ctx, f.name, target.name) }; tick++ }
                    }
                    renaming = null
                }) { Text("שמור") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("ביטול") } }
        )
    }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null }, title = { Text("מחיקת קובץ") },
            text = { Text("למחוק את \"${f.shownName}\" לצמיתות? אי אפשר לשחזר.") },
            confirmButton = { TextButton({ Docs.deleteDoc(ctx, f); deleting = null; tick++ }) { Text("העבר לסל", color = cs.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("ביטול") } }
        )
    }
}

@Composable
fun DeleteDocDialog(file: File, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("מחיקת קובץ") },
        text = { Text("להעביר את \"${file.shownName}\" לסל המחזור? אפשר לשחזר אותו במשך 30 יום.") },
        confirmButton = { TextButton({ Docs.deleteDoc(ctx, file); onDeleted() }) { Text("העבר לסל", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text("ביטול") } }
    )
}

@SuppressLint("SetJavaScriptEnabled")
/** Full-screen reading mode for document screens: hides the top bar and the system bars; restores them on exit / dispose. */
@Composable
fun rememberFullscreen(): androidx.compose.runtime.MutableState<Boolean> {
    val st = remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val actv = remember(ctx) { var c = ctx; while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext; c as? android.app.Activity }
    LaunchedEffect(st.value) {
        actv?.window?.let { w ->
            val ic = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
            if (st.value) { ic.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; ic.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
            else ic.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) { onDispose { actv?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) } } }
    return st
}

/** CSS that strips the in-page toolbars (PDF tools, spreadsheet toolbar/tabs, text-editor toolbar) while full screen is on */
fun fsJs(on: Boolean): String =
    "(function(){var s=document.getElementById('fsx');if(!s){s=document.createElement('style');s.id='fsx';document.head.appendChild(s)}s.textContent='" +
        (if (on) "#fbar,#sbar,#bar,#tray,#tb,#tabs,.ne-bar,.ne-row,.ne-pal{display:none!important}" else "") + "';window.dispatchEvent(new Event('resize'))})()"

/** the only control left in full screen: a small round ✕ floating in the top corner */
@Composable
fun FullscreenExit(fs: androidx.compose.runtime.MutableState<Boolean>) {
    if (fs.value) Box(Modifier.fillMaxWidth().height(0.dp)) {
        androidx.compose.ui.window.Popup(alignment = Alignment.TopEnd, properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
            Box(
                Modifier.padding(10.dp).size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x99000000)).clickable { fs.value = false },
                contentAlignment = Alignment.Center
            ) { Text("✕", color = Color.White, fontSize = 18.sp) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocEditorScreen(file: File?, dark: Boolean, template: String = "", autoPdf: Boolean = false, onPdfCreated: (File) -> Unit = {}, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val fs = rememberFullscreen()
    val scope = rememberCoroutineScope()
    var cur by remember { mutableStateOf(file) }
    var title by remember { mutableStateOf(file?.nameWithoutExtension ?: "") }
    var edited by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(file == null) }
    var saving by remember { mutableStateOf(false) }
    var closeAfter by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var delAsk by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var findQ by remember { mutableStateOf("") }
    var snipDlg by remember { mutableStateOf(false) }
    var pageView by remember { mutableStateOf(Docs.pageView(ctx)) }
    var reading by remember { mutableStateOf(file != null && !Docs.openInEdit(ctx)) }
    val dv = remember { mutableStateOf<WebView?>(null) }
    var dvReady by remember { mutableStateOf(false) }
    var markerSet by remember { mutableStateOf(false) }
    val reader = rememberSpeechReader()
    var showSaveAs by remember { mutableStateOf(false) }
    var linkTick by remember { mutableStateOf(0) }
    val cloudSave = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data; val f = cur
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null && f != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Docs.linkTo(ctx, f, uri) }
                Toast.makeText(ctx, if (ok) "נשמר בענן ☁️ – מעכשיו כל שמירה תתעדכן גם שם" else "השמירה בענן נכשלה", Toast.LENGTH_LONG).show()
                linkTick++
            }
        }
    }
    var plain by remember { mutableStateOf("") }
    var hasImg by remember { mutableStateOf(false) }
    val web = remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(fs.value) { web.value?.evaluateJavascript(fsJs(fs.value), null); dv.value?.evaluateJavascript(fsJs(fs.value), null) }
    val voiceDoc = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == android.app.Activity.RESULT_OK && !text.isNullOrBlank())
            web.value?.evaluateJavascript("NE.insert(${org.json.JSONObject.quote(text + " ")})", null)
    }
    val initial = remember { file?.let { Base64.encodeToString(it.docBytes(), Base64.NO_WRAP) } ?: "" }

    fun exportPdf(thenClose: Boolean) {
        val w = web.value ?: return
        val n = Docs.clean(title.ifBlank { "מסמך" })
        val out = Docs.unique(ctx, n, "pdf")
        // the editor's own WebView is as narrow as the phone, so printing it gives a narrow, enlarged column: print the document in a separate WebView that lays out on the paper width
        w.evaluateJavascript("(function(){var e=document.querySelector('.ne-ed');return e?(window.DocRibbon?DocRibbon.cleanHtml(e.innerHTML):e.innerHTML):''})()") { raw ->
            val body = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (body.isBlank()) { Toast.makeText(ctx, "אין תוכן להמרה", Toast.LENGTH_SHORT).show(); return@evaluateJavascript }
            val css = "html,body{margin:0;padding:0;background:#fff;color:#000}body{direction:rtl;font-family:Arial,'Noto Sans Hebrew',sans-serif;font-size:16px;line-height:1.5;text-align:start;word-break:break-word}" +
                "hr.pb{border:0;height:0;margin:0;page-break-after:always}hr.cb{display:none}sub{vertical-align:sub;font-size:smaller}sup{vertical-align:super;font-size:smaller}[dir=rtl]{direction:rtl;unicode-bidi:isolate}[dir=ltr]{direction:ltr;unicode-bidi:isolate}table[data-nb] td,table[data-nb] th{border-color:transparent}" +
                "p,h1,h2,h3,li,td,th{unicode-bidi:plaintext;text-align:start}p{margin:0 0 6px}ul,ol{margin:4px 0;padding-inline-start:26px}" +
                "img{max-width:100%;height:auto}table{border-collapse:collapse;margin:8px 0;width:100%}td,th{border:1px solid #8a8fa3;padding:4px 7px;vertical-align:top;overflow-wrap:anywhere}th{font-weight:700}td p,th p{margin:0}" +
                "font[size=\"1\"]{font-size:13px}font[size=\"2\"]{font-size:15px}font[size=\"3\"]{font-size:18px}font[size=\"4\"]{font-size:21px}font[size=\"5\"]{font-size:26px}font[size=\"6\"]{font-size:32px}font[size=\"7\"]{font-size:40px}"
            val html = "<!doctype html><html dir=\"rtl\"><head><meta charset=\"utf-8\"><style>$css</style></head><body>$body</body></html>"
            val pv = android.webkit.WebView(ctx)
            var started = false
            pv.webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(v: android.webkit.WebView, url: String?) {
                    if (started) return
                    started = true
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        android.print.PdfPrinter().print(v.createPrintDocumentAdapter(n), out, 800, 750) { ok ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                Toast.makeText(ctx, if (ok) "נוצר PDF: ${out.nameWithoutExtension} – בראש רשימת המסמכים תחת ״נפתחו לאחרונה״" else "ההמרה נכשלה", Toast.LENGTH_LONG).show()
                                if (!ok) out.delete() else { Docs.markOpened(ctx, out.name); onPdfCreated(out) }
                                runCatching { pv.destroy() }
                                if (thenClose) onClose()
                            }
                        }
                    }, 500)
                }
            }
            pv.loadDataWithBaseURL("https://localhost/", html, "text/html", "utf-8", null)
        }
    }
    LaunchedEffect(loaded) {
        if (autoPdf && loaded) { delay(1200); web.value?.evaluateJavascript("NE.view('page')", null); delay(800); exportPdf(true) }
    }

    fun titleChanged() = cur != null && title.isNotBlank() && Docs.clean(title) != cur!!.nameWithoutExtension

    fun requestSave(thenClose: Boolean) {
        if (!loaded) { if (thenClose) onClose(); return }
        if (file == null && plain.isBlank() && !hasImg && title.isBlank()) { if (thenClose) onClose(); return }
        if (!edited && !titleChanged() && file != null) { if (thenClose) onClose(); return }
        saving = true; closeAfter = thenClose
        web.value?.evaluateJavascript("DOC.save(${org.json.JSONObject.quote(title.ifBlank { "מסמך" })})", null)
        if (thenClose) scope.launch { delay(6000); if (closeAfter) onClose() }
    }

    fun write(b64: String) {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        var f = cur
        val wanted = Docs.clean(title.ifBlank { f?.nameWithoutExtension ?: "מסמך" })
        if (f == null) f = Docs.unique(ctx, wanted, "docx")
        else if (wanted != f.nameWithoutExtension) {
            val t = File(Docs.dir(ctx), "$wanted.docx")
            if (!t.exists() && f.renameTo(t)) { Sync.markDocGone(ctx, f.name); Docs.renameFav(ctx, f.name, t.name); Docs.renameLink(ctx, f.name, t.name); f = t }
        }
        if (f.exists()) Docs.snapshot(ctx, f)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.docWrite(bytes)
        if (!tmp.renameTo(f)) { f.docWrite(bytes); tmp.delete() }
        Docs.push(ctx, f)
        cur = f
    }

    // autosave 3 s after the last change
    LaunchedEffect(plain, hasImg, title, edited) {
        if (!edited) return@LaunchedEffect
        delay(3000)
        if (!saving) requestSave(false)
    }
    BackHandler { requestSave(true) }
    BackHandler(enabled = fs.value) { fs.value = false }
    LaunchedEffect(loaded) {
        if (loaded && file == null && template.isNotBlank()) {
            delay(400)
            web.value?.evaluateJavascript("NE.load(" + org.json.JSONObject.quote(template) + "," + dark + ")", null)
            edited = true
        }
    }
    if (showSaveAs) cur?.let { SaveAsDialog(it, { showSaveAs = false }, {}, { f -> cur = f }) }
    LaunchedEffect(dvReady, pageView) { if (dvReady) dv.value?.evaluateJavascript("DV.set($pageView)", null) }
    fun speakJson(r: String?) { reader.start(runCatching { org.json.JSONTokener(r).nextValue() as? String }.getOrNull() ?: "") }
    /** Reads from the orange marker (tap the text to place it) – or from the top of the screen when none was placed. */
    fun readAloud() {
        if (reader.state != 0) { reader.stop(); return }
        if (reading) {
            if (!markerSet) Toast.makeText(ctx, "מתחיל מראש המסך. הקש על הטקסט כדי לסמן נקודת התחלה אחרת", Toast.LENGTH_LONG).show()
            dv.value?.evaluateJavascript("DV.textFrom()") { speakJson(it) }
        } else web.value?.evaluateJavascript("NE.fromCaret()") { speakJson(it) }
    }
    LaunchedEffect(loaded, pageView) {
        if (loaded) {
            delay(150)
            web.value?.evaluateJavascript("NE.view('" + (if (pageView) "page" else "phone") + "')", null)
        }
    }
    var versionsDlg by remember { mutableStateOf(false) }
    val photoFile = remember { File(File(ctx.cacheDir, "share").apply { mkdirs() }, "docphoto.jpg") }
    var photoEnhance by remember { mutableStateOf(false) }
    val photoCam = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && photoFile.exists() && photoFile.length() > 0) scope.launch {
            val url = withContext(Dispatchers.IO) { photoDataUrl(photoFile) }
            photoFile.delete()
            if (url == null) Toast.makeText(ctx, "התמונה לא נטענה", Toast.LENGTH_SHORT).show()
            else web.value?.evaluateJavascript("NE.photo(${JSONObject.quote(url)}, $photoEnhance)", null)
        }
    }
    /** runs a command of the editor's own menus (they live in the editing view, so leave the reading view first) */
    fun inEdit(js: String) {
        if (reading) { reading = false; reader.stop(); scope.launch { delay(300); web.value?.evaluateJavascript(js, null) } }
        else web.value?.evaluateJavascript(js, null)
    }
    fun handleAct(a: String) {
        when (a) {
            "read" -> readAloud()
            "view:page" -> { pageView = true; Docs.setPageView(ctx, true) }
            "view:phone" -> { pageView = false; Docs.setPageView(ctx, false) }
            "camera", "scan" -> {
                if (reading) { reading = false; reader.stop() }
                photoEnhance = a == "scan"
                runCatching { photoFile.delete(); photoCam.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", photoFile)) }
                    .onFailure { Toast.makeText(ctx, "המצלמה לא זמינה", Toast.LENGTH_SHORT).show() }
            }
        }
    }
    fun launchVoice() {
        val ok = runCatching {
            voiceDoc.launch(
                Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            )
        }.isSuccess
        if (!ok) Toast.makeText(ctx, "הקלדה קולית לא זמינה", Toast.LENGTH_SHORT).show()
    }

    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().navigationBarsPadding().imePadding()) {
        FullscreenExit(fs)
        if (!fs.value) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ requestSave(true) }) { Icon(Icons.Default.Check, "סיום") }
            if (reading) Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            else { Text(if (saving) "שומר…" else if (!loaded) "טוען…" else "", color = cs.onSurfaceVariant, fontSize = 13.sp); Spacer(Modifier.weight(1f)) }
            if (reading) TextButton({ reading = false; reader.stop() }) { Icon(AppIcons.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("עריכה", fontWeight = FontWeight.Bold) }
            else TextButton({
                val ok = runCatching {
                    voiceDoc.launch(
                        Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
                    )
                }.isSuccess
                if (!ok) Toast.makeText(ctx, "הקלדה קולית לא זמינה", Toast.LENGTH_SHORT).show()
            }) { Icon(AppIcons.Mic, "הכתבה") }
            if (!reading) {
                IconButton({ requestSave(false); Toast.makeText(ctx, "נשמר", Toast.LENGTH_SHORT).show() }) { Text("💾", fontSize = 19.sp) }
                IconButton({ finding = !finding; if (!finding) { findQ = ""; web.value?.clearMatches() } }) { Icon(Icons.Default.Search, "חיפוש") }
            }
            IconButton({ handleAct(if (pageView) "view:phone" else "view:page") }) { Text(if (pageView) "📱" else "📄", fontSize = 19.sp) }
            IconButton({ fs.value = true }) { Text("⛶", fontSize = 20.sp) }
            IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "עוד") }
        }
        if (moreMenu) ModalBottomSheet(onDismissRequest = { moreMenu = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
                fun done(a: () -> Unit) { moreMenu = false; a() }
                SheetRow("📤", "שתף") { done { scope.launch { requestSave(false); delay(1200); cur?.let { Docs.share(ctx, it) } } } }
                SheetRow("📄", "שמור כ-PDF (בלשונית מסמכים)") { done { exportPdf(false) } }
                SheetRow("💾", "שמור") { done { requestSave(false); Toast.makeText(ctx, "נשמר", Toast.LENGTH_SHORT).show() } }
                SheetRow("📝", "שמור בשם…") {
                    done {
                        scope.launch {
                            requestSave(false); delay(1500)
                            if (cur?.exists() == true) showSaveAs = true else Toast.makeText(ctx, "אין עדיין מה לשמור", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                key(linkTick) {
                    if (cur?.let { Docs.isLinked(ctx, it) } != true) SheetRow("☁️", "שמור ב-Drive / OneDrive") {
                        done {
                            scope.launch {
                                requestSave(false); delay(1500)
                                val f = cur
                                if (f == null || !f.exists()) Toast.makeText(ctx, "אין עדיין מה לשמור", Toast.LENGTH_SHORT).show()
                                else cloudSave.launch(cloudCreateIntent(f))
                            }
                        }
                    } else SheetRow("☁️", "מקושר לענן – נשמר אוטומטית") { done { } }
                }
                SheetRow(if (pageView) "📱" else "📄", if (pageView) "מעבר לתצוגה ניידת (טקסט לרוחב המסך)" else "מעבר לתצוגת הדפסה (עמוד שלם)") { done { handleAct(if (pageView) "view:phone" else "view:page") } }
                if (!reading && !edited && cur?.exists() == true) SheetRow("📖", "תצוגת קריאה בלבד") { done { reading = true } }
                var oie by remember { mutableStateOf(Docs.openInEdit(ctx)) }
                SheetRow(if (oie) "✅" else "⬜", "לפתוח קבצים ישר בעורך") { oie = !oie; Docs.setOpenInEdit(ctx, oie) }
                SheetRow("🔊", if (reader.state != 0) "עצור הקראה" else "קרא בקול רם") { done { readAloud() } }
                SheetRow("☰", "כותרות") { done { inEdit("NE.outline()") } }
                SheetRow("🕘", "היסטוריית גרסאות", enabled = cur?.exists() == true) { done { versionsDlg = true } }
                SheetRow("🖨", "הדפסה") {
                    done {
                        web.value?.let {
                            val pm = ctx.getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
                            val n = title.ifBlank { "מסמך" }
                            pm.print(n, it.createPrintDocumentAdapter(n), null)
                        }
                    }
                }
                SheetRow("🎤", "הכתבה") { done { if (reading) reading = false; launchVoice() } }
                SheetRow("🔢", "ספירת מילים") { done { inEdit("NE.wordCount()") } }
                SheetRow("📋", "קטעי טקסט") { done { snipDlg = true } }
                SheetRow("⚙️", "הגדרות עורך") { done { inEdit("NE.settings()") } }
                if (cur?.exists() == true) { HorizontalDivider(); SheetRow("🗑", "מחק את הקובץ", color = cs.error) { done { delAsk = true } } }
            }
        }
        if (snipDlg) SnippetsDialog(onInsert = { t -> web.value?.evaluateJavascript("NE.insert(${org.json.JSONObject.quote(t + " ")})", null) }, onDismiss = { snipDlg = false })
        if (finding) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                findQ, { findQ = it; web.value?.findAllAsync(it) }, singleLine = true, placeholder = { Text("חיפוש במסמך") },
                modifier = Modifier.weight(1f)
            )
            TextButton({ web.value?.findNext(false) }) { Text("▲") }
            TextButton({ web.value?.findNext(true) }) { Text("▼") }
            TextButton({ finding = false; findQ = ""; web.value?.clearMatches() }) { Text("✕") }
        }
        if (delAsk) cur?.let { f -> DeleteDocDialog(f, { delAsk = false }, { delAsk = false; onClose() }) }
        ReadAloudBar(reader)
        if (reading && markerSet && reader.state == 0) MarkerBar(onRead = { readAloud() }, onClear = { dv.value?.evaluateJavascript("DV.clear()", null); markerSet = false })
        if (!reading) TextField(
            title, { title = it; edited = true }, singleLine = true,
            placeholder = { Text("שם המסמך", style = MaterialTheme.typography.headlineSmall, color = cs.onSurfaceVariant) },
            textStyle = MaterialTheme.typography.headlineSmall,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth()
        )
        var fileCb by remember { mutableStateOf<android.webkit.ValueCallback<Array<Uri>>?>(null) }
        val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            fileCb?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
            fileCb = null
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    addJavascriptInterface(
                        EditorBridge(
                            c,
                            onReady = {
                                if (initial.isNotEmpty()) evaluateJavascript("DOC.open($dark)", null)
                                else evaluateJavascript("NE.load('', $dark)", null)
                            },
                            onChanged = { h, t -> plain = t; hasImg = h.contains("<img"); if (loaded) edited = true },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() },
                            docData = { initial },
                            onAct = { a -> handleAct(a) },
                            onDocOpened = { loaded = true; edited = false },
                            onDocSaved = { b64 ->
                                runCatching { write(b64) }.onFailure {
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false; edited = false
                                    if (closeAfter) { closeAfter = false; onClose() }
                                }
                            }
                        ), "Android"
                    )
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onShowFileChooser(
                            w: WebView?, cb: android.webkit.ValueCallback<Array<Uri>>?, p: FileChooserParams?
                        ): Boolean {
                            fileCb?.onReceiveValue(null)
                            fileCb = cb
                            val ok = runCatching { fileLauncher.launch(p!!.createIntent()) }.isSuccess
                            if (!ok) { cb?.onReceiveValue(null); fileCb = null }
                            return ok
                        }
                    }
                    loadUrl("file:///android_asset/note_editor.html?doc=1")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
        if (reading) AndroidView(
            modifier = Modifier.fillMaxSize().background(Color.White),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.setSupportZoom(true); settings.builtInZoomControls = true; settings.displayZoomControls = false
                    addJavascriptInterface(
                        DocViewBridge(
                            data = { initial }, onReady = { dvReady = true },
                            onFailed = { reading = false; Toast.makeText(ctx, "לא ניתן להציג בתצוגת קריאה – נפתח העורך", Toast.LENGTH_SHORT).show() },
                            onMarked = {
                                markerSet = true
                                // tapping another spot while reading jumps there
                                if (reader.state != 0) { reader.stop(); dv.value?.evaluateJavascript("DV.textFrom()") { speakJson(it) } }
                            }
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/docx_view.html")
                    dv.value = this
                }
            },
            onRelease = { dvReady = false; it.destroy() }
        )
        if (reading && !fs.value) Surface(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
            shape = RoundedCornerShape(32.dp), color = cs.surface, shadowElevation = 10.dp, tonalElevation = 2.dp
        ) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ cur?.let { Docs.share(ctx, it) } }) { Text("📤", fontSize = 20.sp) }
                IconButton({ inEdit("NE.newComment()") }) { Text("💬", fontSize = 20.sp) }
                IconButton({ readAloud() }) { Text(if (reader.state != 0) "⏹" else "🔊", fontSize = 20.sp) }
                IconButton({ handleAct("scan") }) { Text("📷", fontSize = 20.sp) }
            }
        }
        }
        if (versionsDlg) cur?.let { f ->
            val vs = remember(versionsDlg) { Docs.versions(ctx, f) }
            AlertDialog(
                onDismissRequest = { versionsDlg = false }, title = { Text("היסטוריית גרסאות") },
                text = {
                    if (vs.isEmpty()) Text("עדיין אין גרסאות קודמות. גרסה נשמרת לפני כל שמירה שיש בה שינוי (לכל היותר אחת ל-2 דקות), ונשמרות 10 האחרונות.")
                    else Column(Modifier.verticalScroll(rememberScrollState())) {
                        vs.forEach { v ->
                            val t = v.name.substringBefore('.').toLongOrNull() ?: 0L
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(SimpleDateFormat("d.M.yyyy HH:mm", Locale("he")).format(Date(t)), Modifier.weight(1f))
                                TextButton({
                                    scope.launch {
                                        edited = false
                                        withContext(Dispatchers.IO) { Docs.snapshot(ctx, f, true); f.docWrite(v.docBytes()); f.setLastModified(System.currentTimeMillis()) }
                                        Docs.push(ctx, f)
                                        versionsDlg = false
                                        Toast.makeText(ctx, "הגרסה שוחזרה – פתח את המסמך מחדש", Toast.LENGTH_LONG).show()
                                        onClose()
                                    }
                                }) { Text("שחזר") }
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ versionsDlg = false }) { Text("סגור") } }
            )
        }
    }
}

@Composable
private fun SheetRow(icon: String, label: String, enabled: Boolean = true, color: Color = Color.Unspecified, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, fontSize = 20.sp, modifier = Modifier.width(38.dp))
        Text(label, fontSize = 17.sp, color = if (enabled) color else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), modifier = Modifier.weight(1f))
    }
}

/** the photo as a data URL (rotated upright, at most ~2000 px) for the editor */
private fun photoDataUrl(f: File): String? = runCatching {
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(f.path, o)
    var k = 1
    while (maxOf(o.outWidth, o.outHeight) / k > 2000) k *= 2
    val bm = android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = k }) ?: return@runCatching null
    val deg = when (android.media.ExifInterface(f.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
    val r = if (deg != 0f) android.graphics.Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, android.graphics.Matrix().apply { postRotate(deg) }, true) else bm
    val out = java.io.ByteArrayOutputStream()
    r.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
    "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}.getOrNull()

/** JS side of the faithful Word reader (docx_view.html). */
internal class DocViewBridge(val data: () -> String, val onReady: () -> Unit, val onFailed: () -> Unit, val onMarked: () -> Unit = {}) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @android.webkit.JavascriptInterface fun docData(): String = data()
    @android.webkit.JavascriptInterface fun ready() { main.post { onReady() } }
    @android.webkit.JavascriptInterface fun rendered() {}
    @android.webkit.JavascriptInterface fun marked() { main.post { onMarked() } }
    @android.webkit.JavascriptInterface fun failed(e: String) { main.post { onFailed() } }
}

/** JS side of the PDF viewer (pdf_viewer.html). */
internal class PdfBridge(
    val ctx: Context, val file: String, val data: () -> String, val onOpened: () -> Unit, val onSaved: (String) -> Unit, val onSaveFailed: () -> Unit,
    val onDirty: (Boolean) -> Unit, val onToast: (String) -> Unit, val onReady: () -> Unit, val onPresent: (Boolean) -> Unit = {}, val onText: (String) -> Unit = {}
) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @android.webkit.JavascriptInterface fun ready() { main.post { onReady() } }
    @android.webkit.JavascriptInterface fun docData(): String = data()
    @android.webkit.JavascriptInterface fun opened() { main.post { onOpened() } }
    @android.webkit.JavascriptInterface fun text(t: String) { main.post { onText(t) } }
    @android.webkit.JavascriptInterface fun docSaved(b64: String) { onSaved(b64) }
    @android.webkit.JavascriptInterface fun saveFailed() { main.post { onSaveFailed() } }
    @android.webkit.JavascriptInterface fun dirty(v: Boolean) { main.post { onDirty(v) } }
    @android.webkit.JavascriptInterface fun toast(m: String) { main.post { onToast(m) } }
    @android.webkit.JavascriptInterface fun orient(land: Boolean) {
        main.post { onPresent(land) }
        main.post { var cc: Context? = ctx; while (cc is android.content.ContextWrapper && cc !is android.app.Activity) cc = cc.baseContext; (cc as? android.app.Activity)?.requestedOrientation = if (land) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    @android.webkit.JavascriptInterface fun getPos(): String =
        ctx.getSharedPreferences("docs", Context.MODE_PRIVATE).getString("pos_" + file, "") ?: ""
    @android.webkit.JavascriptInterface fun savePos(r: String) {
        ctx.getSharedPreferences("docs", Context.MODE_PRIVATE).edit().putString("pos_" + file, r).apply()
    }
    @android.webkit.JavascriptInterface fun getSig(): String =
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString("pdfSig", "") ?: ""
    @android.webkit.JavascriptInterface fun saveSig(s: String) {
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("pdfSig", s).apply()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PdfViewerScreen(file: File, dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val fs = rememberFullscreen()
    var cur by remember { mutableStateOf(file) }
    var dirty by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var delAsk by remember { mutableStateOf(false) }
    val reader = rememberSpeechReader()
    var closeAfter by remember { mutableStateOf(false) }
    var asCopy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val web = remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(fs.value) { web.value?.evaluateJavascript(fsJs(fs.value), null); delay(400); web.value?.evaluateJavascript("window.__fsFit&&window.__fsFit(" + fs.value + ")", null) }
    val initial = remember { Base64.encodeToString(file.docBytes(), Base64.NO_WRAP) }

    fun save(copy: Boolean, thenClose: Boolean) {
        if (saving) return
        saving = true; asCopy = copy; closeAfter = thenClose
        web.value?.evaluateJavascript("PV.save()", null)
    }
    fun finish() { if (dirty) confirm = true else onClose() }
    BackHandler { finish() }
    BackHandler(enabled = fs.value) { fs.value = false }
    val scope = rememberCoroutineScope()
    var showSaveAs by remember { mutableStateOf(false) }
    var linkTick by remember { mutableStateOf(0) }
    val cloudSave = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Docs.linkTo(ctx, cur, uri) }
                Toast.makeText(ctx, if (ok) "נשמר בענן ☁️ – מעכשיו כל שמירה תתעדכן גם שם" else "השמירה בענן נכשלה", Toast.LENGTH_LONG).show()
                linkTick++
            }
        }
    }

    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().navigationBarsPadding().imePadding()) {
        FullscreenExit(fs)
        if (!fs.value) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Column(Modifier.weight(1f)) {
                Text(cur.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    if (saving) "שומר…" else if (!opened) "טוען…" else if (dirty) "יש שינויים שלא נשמרו" else "",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
            }
            if (dirty) TextButton({ save(false, false) }) { Text("שמור") }
            IconButton({ fs.value = true }) { Text("⛶", fontSize = 20.sp) }
            Box {
                IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "עוד") }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    DropdownMenuItem(text = { Text(if (reader.state != 0) "⏹ עצור הקראה" else "🔊 הקרא את הקובץ") }, onClick = {
                        moreMenu = false
                        if (reader.state != 0) reader.stop() else { Toast.makeText(ctx, "מתחיל מהעמוד המוצג", Toast.LENGTH_SHORT).show(); web.value?.evaluateJavascript("PVtext(PVpage()).then(function(t){Android.text(t)})", null) }
                    })
                    DropdownMenuItem(text = { Text("🔍 חיפוש בקובץ") }, onClick = { moreMenu = false; web.value?.evaluateJavascript("PV.findOpen()", null) })
                    DropdownMenuItem(text = { Text("💾 שמירה בשם…") }, onClick = {
                        moreMenu = false
                        scope.launch { if (dirty) { save(false, false); delay(2500) }; showSaveAs = true }
                    })
                    key(linkTick) {
                        if (!Docs.isLinked(ctx, cur)) DropdownMenuItem(text = { Text("☁️ שמור ב-Drive / OneDrive") }, onClick = {
                            moreMenu = false; cloudSave.launch(cloudCreateIntent(cur))
                        }) else DropdownMenuItem(text = { Text("☁️ מקושר לענן – נשמר אוטומטית") }, onClick = { moreMenu = false })
                    }
                    DropdownMenuItem(text = { Text("📤 שתף") }, onClick = { moreMenu = false; Docs.share(ctx, cur) })
                    DropdownMenuItem(text = { Text("↗️ פתח באפליקציה אחרת") }, onClick = { moreMenu = false; Docs.openExternal(ctx, cur) })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("🗑 מחק את הקובץ", color = cs.error) }, onClick = { moreMenu = false; delAsk = true })
                }
            }
        }
        ReadAloudBar(reader)
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    addJavascriptInterface(
                        PdfBridge(
                            c, cur.name, data = { initial },
                            onOpened = { opened = true },
                            onSaved = { b64 ->
                                val ok = runCatching {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    val target = if (asCopy) Docs.unique(ctx, cur.nameWithoutExtension + " - מסומן", "pdf") else cur
                                    val tmp = File(target.parentFile, target.name + ".tmp")
                                    tmp.docWrite(bytes)
                                    if (!tmp.renameTo(target)) { target.docWrite(bytes); tmp.delete() }
                                    cur = target
                                    Docs.push(ctx, target)
                                }.isSuccess
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false
                                    if (ok) {
                                        dirty = false
                                        Toast.makeText(ctx, if (asCopy) "נשמר עותק: ${cur.nameWithoutExtension}" else "נשמר", Toast.LENGTH_SHORT).show()
                                        if (closeAfter) { closeAfter = false; onClose() }
                                    } else Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onSaveFailed = { saving = false; closeAfter = false },
                            onDirty = { dirty = it },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() },
                            onReady = { evaluateJavascript("PV.open($dark)", null) },
                            onText = { t ->
                                val txt = t.ifBlank { Ocr.text(ctx, cur) ?: "" }
                                if (txt.isBlank()) Toast.makeText(ctx, "אין טקסט בקובץ. אפשר להפעיל זיהוי טקסט (OCR) בלשונית מסמכים ← ⋮ ← 🔤 זיהוי טקסט", Toast.LENGTH_LONG).show()
                                else reader.start(txt)
                            }
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/pdf_viewer.html")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
    }

    if (showSaveAs) SaveAsDialog(cur, { showSaveAs = false }, {}, { f -> cur = f })

    if (delAsk) DeleteDocDialog(cur, { delAsk = false }, { delAsk = false; onClose() })
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("לשמור את הסימונים?") },
        text = { Text("הסימונים יישמרו בתוך קובץ ה-PDF. אפשר גם לשמור כעותק ולהשאיר את המקור כמו שהוא.") },
        confirmButton = { TextButton({ confirm = false; save(false, true) }) { Text("שמור וסגור") } },
        dismissButton = {
            Row {
                TextButton({ confirm = false; onClose() }) { Text("סגור בלי לשמור", color = cs.error) }
                TextButton({ confirm = false }) { Text("המשך") }
            }
        }
    )
}


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SheetScreen(file: File, dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val fs = rememberFullscreen()
    var cur by remember { mutableStateOf(file) }
    var dirty by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var delAsk by remember { mutableStateOf(false) }
    var closeAfter by remember { mutableStateOf(false) }
    var asCopy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val web = remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(fs.value) { web.value?.evaluateJavascript(fsJs(fs.value), null) }
    var pageView by remember { mutableStateOf(Docs.pageView(ctx)) }
    LaunchedEffect(opened, pageView) { if (opened) { delay(200); web.value?.evaluateJavascript("SE.view($pageView)", null) } }
    val initial = remember { if (file.exists()) Base64.encodeToString(file.docBytes(), Base64.NO_WRAP) else "" }

    fun save(copy: Boolean, thenClose: Boolean) {
        if (saving) return
        saving = true; asCopy = copy; closeAfter = thenClose
        web.value?.evaluateJavascript("SE.save()", null)
    }
    fun finish() { if (dirty) confirm = true else onClose() }
    BackHandler { finish() }
    BackHandler(enabled = fs.value) { fs.value = false }
    val scope = rememberCoroutineScope()
    var showSaveAs by remember { mutableStateOf(false) }
    var linkTick by remember { mutableStateOf(0) }
    val cloudSave = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Docs.linkTo(ctx, cur, uri) }
                Toast.makeText(ctx, if (ok) "נשמר בענן ☁️ – מעכשיו כל שמירה תתעדכן גם שם" else "השמירה בענן נכשלה", Toast.LENGTH_LONG).show()
                linkTick++
            }
        }
    }

    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().navigationBarsPadding().imePadding()) {
        FullscreenExit(fs)
        if (!fs.value) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Column(Modifier.weight(1f)) {
                Text(cur.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    if (saving) "שומר…" else if (!opened) "טוען…" else if (dirty) "יש שינויים שלא נשמרו" else "",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
            }
            if (dirty) TextButton({ save(false, false) }) { Text("שמור") }
            IconButton({ pageView = !pageView; Docs.setPageView(ctx, pageView) }) { Text(if (pageView) "📱" else "📄", fontSize = 19.sp) }
            IconButton({ fs.value = true }) { Text("⛶", fontSize = 20.sp) }
            Box {
                IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "עוד") }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    DropdownMenuItem(text = { Text("💾 שמירה בשם…") }, onClick = {
                        moreMenu = false
                        scope.launch { if (dirty || !cur.exists()) { save(false, false); delay(2500) }; if (cur.exists()) showSaveAs = true }
                    })
                    key(linkTick) {
                        if (!Docs.isLinked(ctx, cur)) DropdownMenuItem(text = { Text("☁️ שמור ב-Drive / OneDrive") }, onClick = {
                            moreMenu = false; cloudSave.launch(cloudCreateIntent(cur))
                        }) else DropdownMenuItem(text = { Text("☁️ מקושר לענן – נשמר אוטומטית") }, onClick = { moreMenu = false })
                    }
                    DropdownMenuItem(text = { Text("📤 שתף") }, onClick = { moreMenu = false; Docs.share(ctx, cur) })
                    DropdownMenuItem(text = { Text("↗️ פתח באפליקציה אחרת") }, onClick = { moreMenu = false; Docs.openExternal(ctx, cur) })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("🗑 מחק את הקובץ", color = cs.error) }, onClick = { moreMenu = false; delAsk = true })
                }
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    addJavascriptInterface(
                        PdfBridge(
                            c, cur.name, data = { initial },
                            onOpened = { opened = true },
                            onSaved = { b64 ->
                                val ok = runCatching {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    val target = if (asCopy) Docs.unique(ctx, cur.nameWithoutExtension + " - עותק", "xlsx") else cur
                                    val tmp = File(target.parentFile, target.name + ".tmp")
                                    tmp.docWrite(bytes)
                                    if (!tmp.renameTo(target)) { target.docWrite(bytes); tmp.delete() }
                                    cur = target
                                    Docs.push(ctx, target)
                                }.isSuccess
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false
                                    if (ok) {
                                        dirty = false
                                        Toast.makeText(ctx, if (asCopy) "נשמר עותק: ${cur.nameWithoutExtension}" else "נשמר", Toast.LENGTH_SHORT).show()
                                        if (closeAfter) { closeAfter = false; onClose() }
                                    } else Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onSaveFailed = { saving = false; closeAfter = false },
                            onDirty = { dirty = it },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() },
                            onReady = { evaluateJavascript("SE.open($dark)", null) }
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/sheet_editor.html")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
    }

    if (showSaveAs) SaveAsDialog(cur, { showSaveAs = false }, {}, { f -> cur = f })

    if (delAsk) DeleteDocDialog(cur, { delAsk = false }, { delAsk = false; onClose() })
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("לשמור את השינויים?") },
        text = { Text("השינויים יישמרו בקובץ ה-Excel. אפשר גם לשמור כעותק ולהשאיר את המקור כמו שהוא.") },
        confirmButton = { TextButton({ confirm = false; save(false, true) }) { Text("שמור וסגור") } },
        dismissButton = {
            Row {
                TextButton({ confirm = false; onClose() }) { Text("סגור בלי לשמור", color = cs.error) }
                TextButton({ confirm = false }) { Text("המשך") }
            }
        }
    )
}

@Composable
fun SlideScreen(file: File, dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var cur by remember { mutableStateOf(file) }
    var dirty by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var delAsk by remember { mutableStateOf(false) }
    var closeAfter by remember { mutableStateOf(false) }
    var asCopy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var presenting by remember { mutableStateOf(false) }
    val actv = remember { var cc: Context? = ctx; while (cc is android.content.ContextWrapper && cc !is android.app.Activity) cc = cc.baseContext; cc as? android.app.Activity }
    LaunchedEffect(presenting) {
        actv?.window?.let { w -> val ic = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
            if (presenting) { ic.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; ic.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars()) } else ic.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(Unit) { onDispose { actv?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) } } }
    val web = remember { mutableStateOf<WebView?>(null) }
    val initial = remember { if (file.exists()) Base64.encodeToString(file.docBytes(), Base64.NO_WRAP) else "" }

    fun save(copy: Boolean, thenClose: Boolean) {
        if (saving) return
        saving = true; asCopy = copy; closeAfter = thenClose
        web.value?.evaluateJavascript("SL.save()", null)
    }
    fun finish() { if (dirty) confirm = true else onClose() }
    BackHandler { finish() }
    BackHandler(enabled = presenting) { web.value?.evaluateJavascript("document.getElementById('pres')._go(0)", null) }
    val scope = rememberCoroutineScope()
    var showSaveAs by remember { mutableStateOf(false) }
    var linkTick by remember { mutableStateOf(0) }
    val cloudSave = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Docs.linkTo(ctx, cur, uri) }
                Toast.makeText(ctx, if (ok) "נשמר בענן ☁️ – מעכשיו כל שמירה תתעדכן גם שם" else "השמירה בענן נכשלה", Toast.LENGTH_LONG).show()
                linkTick++
            }
        }
    }

    Column(Modifier.fillMaxSize().background(if (presenting) androidx.compose.ui.graphics.Color.Black else cs.surface).then(if (presenting) Modifier else Modifier.statusBarsPadding().navigationBarsPadding().imePadding())) {
        if (!presenting) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Column(Modifier.weight(1f)) {
                Text(cur.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    if (saving) "שומר…" else if (!opened) "טוען…" else if (dirty) "יש שינויים שלא נשמרו" else "",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
            }
            if (dirty) TextButton({ save(false, false) }) { Text("שמור") }
            Box {
                IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "עוד") }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    DropdownMenuItem(text = { Text("💾 שמירה בשם…") }, onClick = {
                        moreMenu = false
                        scope.launch { if (dirty || !cur.exists()) { save(false, false); delay(2500) }; if (cur.exists()) showSaveAs = true }
                    })
                    key(linkTick) {
                        if (!Docs.isLinked(ctx, cur)) DropdownMenuItem(text = { Text("☁️ שמור ב-Drive / OneDrive") }, onClick = {
                            moreMenu = false; cloudSave.launch(cloudCreateIntent(cur))
                        }) else DropdownMenuItem(text = { Text("☁️ מקושר לענן – נשמר אוטומטית") }, onClick = { moreMenu = false })
                    }
                    DropdownMenuItem(text = { Text("📤 שתף") }, onClick = { moreMenu = false; Docs.share(ctx, cur) })
                    DropdownMenuItem(text = { Text("↗️ פתח באפליקציה אחרת") }, onClick = { moreMenu = false; Docs.openExternal(ctx, cur) })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("🗑 מחק את הקובץ", color = cs.error) }, onClick = { moreMenu = false; delAsk = true })
                }
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    addJavascriptInterface(
                        PdfBridge(
                            c, cur.name, data = { initial },
                            onOpened = { opened = true },
                            onSaved = { b64 ->
                                val ok = runCatching {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    val target = if (asCopy) Docs.unique(ctx, cur.nameWithoutExtension + " - עותק", "pptx") else cur
                                    val tmp = File(target.parentFile, target.name + ".tmp")
                                    tmp.docWrite(bytes)
                                    if (!tmp.renameTo(target)) { target.docWrite(bytes); tmp.delete() }
                                    cur = target
                                    Docs.push(ctx, target)
                                }.isSuccess
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false
                                    if (ok) {
                                        dirty = false
                                        Toast.makeText(ctx, if (asCopy) "נשמר עותק: ${cur.nameWithoutExtension}" else "נשמר", Toast.LENGTH_SHORT).show()
                                        if (closeAfter) { closeAfter = false; onClose() }
                                    } else Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onSaveFailed = { saving = false; closeAfter = false },
                            onDirty = { dirty = it },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() },
                            onReady = { evaluateJavascript("SL.open($dark)", null) },
                            onPresent = { presenting = it }
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/slides_editor.html")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
    }

    if (showSaveAs) SaveAsDialog(cur, { showSaveAs = false }, {}, { f -> cur = f })

    if (delAsk) DeleteDocDialog(cur, { delAsk = false }, { delAsk = false; onClose() })
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("לשמור את השינויים?") },
        text = { Text("השינויים יישמרו בקובץ המצגת. אפשר גם לשמור כעותק ולהשאיר את המקור כמו שהוא.") },
        confirmButton = { TextButton({ confirm = false; save(false, true) }) { Text("שמור וסגור") } },
        dismissButton = {
            Row {
                TextButton({ confirm = false; onClose() }) { Text("סגור בלי לשמור", color = cs.error) }
                TextButton({ confirm = false }) { Text("המשך") }
            }
        }
    )
}

class PdfJobSpec(val kind: String, val name: String, val blobs: List<Pair<ByteArray, String>>, val arg: String = "")

/** Bridge for pdf_organizer.html (page organizer and the invisible merge / images-to-PDF jobs). */
internal class PdfToolsBridge(
    val data: () -> String, val blobs: List<Pair<ByteArray, String>>,
    val onReady: () -> Unit, val onOpened: () -> Unit, val onResult: (String, String) -> Unit,
    val onFail: (String) -> Unit, val onDirty: (Boolean) -> Unit, val onToast: (String) -> Unit
) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @android.webkit.JavascriptInterface fun ready() { main.post { onReady() } }
    @android.webkit.JavascriptInterface fun docData(): String = data()
    @android.webkit.JavascriptInterface fun opened() { main.post { onOpened() } }
    @android.webkit.JavascriptInterface fun fileData(i: Int): String = Base64.encodeToString(blobs[i].first, Base64.NO_WRAP)
    @android.webkit.JavascriptInterface fun fileMime(i: Int): String = blobs[i].second
    @android.webkit.JavascriptInterface fun result(kind: String, b64: String) { main.post { onResult(kind, b64) } }
    @android.webkit.JavascriptInterface fun fail(m: String) { main.post { onFail(m) } }
    @android.webkit.JavascriptInterface fun dirty(v: Boolean) { main.post { onDirty(v) } }
    @android.webkit.JavascriptInterface fun toast(m: String) { main.post { onToast(m) } }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PdfJobRunner(spec: PdfJobSpec, onResult: (String) -> Unit, onFail: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = {}, title = { Text("מעבד…") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(14.dp))
                Text(when (spec.kind) { "merge" -> "מאחד את הקבצים"; "scan" -> "מעבד את הסריקה"; "compress" -> "דוחס את ה-PDF"; else -> "יוצר PDF מהתמונות" })
            }
            AndroidView(modifier = Modifier.size(1.dp), factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    harden()
                    addJavascriptInterface(
                        PdfToolsBridge(
                            data = { "" }, blobs = spec.blobs,
                            onReady = {
                                evaluateJavascript(
                                    when (spec.kind) {
                                        "merge" -> "PT.merge(${spec.blobs.size})"
                                        "scan" -> "PT.scan(${spec.blobs.size})"
                                        "compress" -> "PT.compress('${spec.arg}')"
                                        else -> "PT.images(${spec.blobs.size})"
                                    }, null)
                            },
                            onOpened = {}, onResult = { _, b64 -> onResult(b64) }, onFail = onFail, onDirty = {}, onToast = {}
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/pdf_organizer.html")
                }
            }, onRelease = { w: WebView -> w.destroy() })
        },
        confirmButton = {}
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PdfOrganizerScreen(file: File, dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var dirty by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var closeAfter by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val web = remember { mutableStateOf<WebView?>(null) }
    val initial = remember { Base64.encodeToString(file.docBytes(), Base64.NO_WRAP) }

    fun save(thenClose: Boolean) {
        if (saving) return
        saving = true; closeAfter = thenClose
        web.value?.evaluateJavascript("PT.save()", null)
    }
    fun finish() { if (dirty) confirm = true else onClose() }
    BackHandler { finish() }

    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Column(Modifier.weight(1f)) {
                Text("ארגון עמודים · " + file.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(
                    if (saving) "שומר…" else if (!opened) "טוען…" else if (dirty) "יש שינויים שלא נשמרו" else "בחר עמודים כדי לסובב, להזיז, למחוק או לחלץ",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
            }
            if (dirty) TextButton({ save(false) }) { Text("שמור") }
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    addJavascriptInterface(
                        PdfToolsBridge(
                            data = { initial }, blobs = emptyList(),
                            onReady = { evaluateJavascript("PT.open($dark)", null) },
                            onOpened = { opened = true },
                            onResult = { kind, b64 ->
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                if (kind == "extract") {
                                    val f = Docs.unique(ctx, file.nameWithoutExtension + " - חלק", "pdf")
                                    f.docWrite(bytes)
                                    Toast.makeText(ctx, "נוצר קובץ חדש: ${f.nameWithoutExtension}", Toast.LENGTH_LONG).show()
                                } else {
                                    val tmp = File(file.parentFile, file.name + ".tmp")
                                    tmp.docWrite(bytes)
                                    if (!tmp.renameTo(file)) { file.docWrite(bytes); tmp.delete() }
                                    Docs.push(ctx, file)
                                    saving = false; dirty = false
                                    Toast.makeText(ctx, "נשמר", Toast.LENGTH_SHORT).show()
                                    if (closeAfter) { closeAfter = false; onClose() }
                                }
                            },
                            onFail = { m -> saving = false; closeAfter = false; Toast.makeText(ctx, m, Toast.LENGTH_LONG).show() },
                            onDirty = { dirty = it },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() }
                        ), "Android"
                    )
                    loadUrl("file:///android_asset/pdf_organizer.html")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("לשמור את השינויים?") },
        text = { Text("סדר העמודים והסיבובים יישמרו בקובץ הזה.") },
        confirmButton = { TextButton({ confirm = false; save(true) }) { Text("שמור וסגור") } },
        dismissButton = {
            Row {
                TextButton({ confirm = false; onClose() }) { Text("סגור בלי לשמור", color = cs.error) }
                TextButton({ confirm = false }) { Text("המשך") }
            }
        }
    )
}


@Composable
private fun TypeChip(label: String, on: Boolean, col: Color, onClick: () -> Unit) {
    val sh = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
    Text(label, Modifier.clip(sh).background(if (on) col else col.copy(alpha = 0.08f))
        .border(1.5.dp, col, sh).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        color = if (on) Color.White else col, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
}

/** File name for display: names that arrived percent-encoded (e.g. from an email attachment) are shown decoded. */
val File.shownName: String
    get() = nameWithoutExtension.let { n -> if (Regex("%[0-9A-Fa-f]{2}").containsMatchIn(n)) runCatching { android.net.Uri.decode(n) }.getOrDefault(n) else n }
