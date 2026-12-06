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
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        if (callingPackage != "com.ilan.contacts") throw SecurityException("not allowed")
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
    override fun onReceive(c: Context, i: Intent) { ContactsLink.pushCalls(c) }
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
