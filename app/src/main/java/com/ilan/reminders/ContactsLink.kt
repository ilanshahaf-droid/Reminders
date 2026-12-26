package com.ilan.reminders

import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Open reminders for "אנשי הקשר שלי" (its contact page shows the ones that mention the contact). content://com.ilan.reminders.tasks/open */
class OpenTasksProvider : ContentProvider() {
    private companion object {
        /** SHA-256 of the signing certificate of com.ilan.contacts */
        const val CONTACTS_CERT = "DBC1FE549971E0B4C1FCD67480B84B7D7A68E1B1A9A6FE053AE69CA1D791E0CD"
    }
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    /** the caller must be "אנשי הקשר שלי": package name AND its signing certificate (pinned SHA-256) */
    private fun checkCaller() {
        val pkg = callingPackage ?: throw SecurityException("not allowed")
        if (pkg != "com.ilan.contacts") throw SecurityException("not allowed")
        val pm = context!!.packageManager
        val certs = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                ?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES).signatures.map { it.toByteArray() }
        }.getOrDefault(emptyList())
        val ok = certs.any { java.security.MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02X".format(b) } == CONTACTS_CERT }
        if (!ok) throw SecurityException("not allowed")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        checkCaller()
        val c = context!!.applicationContext
        if (uri.pathSegments.firstOrNull() == "supa") {      // Supabase sign-in shared with "אנשי הקשר שלי"
            val cur = MatrixCursor(arrayOf("url", "key", "token"))
            runBlocking { Sync.accessToken(c) }?.let { (u, k, t) -> cur.addRow(arrayOf(u, k, t)) }
            return cur
        }
        val cur = MatrixCursor(arrayOf("id", "title", "notes", "at"))
        val list = runCatching { runBlocking { AppDb.get(c).dao().active() } }.getOrDefault(emptyList())
        list.filter { !it.done && it.deletedAt == 0L }.sortedBy { if (it.triggerAt > 0) it.triggerAt else Long.MAX_VALUE }
            .forEach { cur.addRow(arrayOf(it.id, it.title, it.notes, it.triggerAt)) }
        return cur
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/** "אנשי הקשר שלי" says the list of calls to return changed -> refresh it on the watch */
class CallsChangedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // Android 14+: the sender package is known; anybody but "אנשי הקשר שלי" is ignored
        if (android.os.Build.VERSION.SDK_INT >= 34) { val from = sentFromPackage; if (from != null && from != "com.ilan.contacts" && from != c.packageName) return }
        ContactsLink.pushCalls(c)
    }
}

object ContactsLink {
    private val INFO = Uri.parse("content://com.ilan.contacts.info")

    /** missed calls not yet returned (from "אנשי הקשר שלי") -> watch data item "/calls" */
    fun pushCalls(c: Context) {
        val app = c.applicationContext
        Thread {
            runCatching {
                val arr = JSONArray()
                app.contentResolver.query(Uri.withAppendedPath(INFO, "pending"), null, null, null, null)?.use { q ->
                    while (q.moveToNext()) arr.put(JSONObject().put("num", q.getString(0)).put("name", q.getString(1))
                        .put("count", q.getInt(2)).put("at", q.getLong(3)))
                }
                val req = PutDataMapRequest.create("/calls").apply {
                    dataMap.putString("json", arr.toString()); dataMap.putLong("ts", System.currentTimeMillis())
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(app).putDataItem(req)
            }
        }.start()
    }

    /** "טופל" on the watch */
    fun handled(c: Context, number: String) {
        val app = c.applicationContext
        Thread {
            runCatching { app.contentResolver.insert(Uri.withAppendedPath(INFO, "handled"), ContentValues().apply { put("n", number) }) }
            Thread.sleep(800); pushCalls(app)
        }.start()
    }
}
