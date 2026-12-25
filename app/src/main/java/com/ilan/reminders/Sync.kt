package com.ilan.reminders

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Two-way sync with Supabase: the phone is the master of alarms, the web page can view and edit. */
object Sync {
    fun prefs(c: Context) = c.getSharedPreferences("sync", Context.MODE_PRIVATE)

    fun save(c: Context, url: String, key: String, email: String, pass: String) {
        prefs(c).edit()
            .putString("url", url.trim().trimEnd('/')).putString("key", key.trim())
            .putString("email", email.trim()).putString("pass", Secure.enc(pass)).apply()
        ensurePeriodic(c)
    }

    /** Background pull every 15 minutes (the minimum WorkManager allows). */
    fun ensurePeriodic(c: Context) {
        if (!configured(c)) return
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(c.applicationContext)
            .enqueueUniquePeriodicWork("cloud_sync", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Deleted tasks are remembered until the cloud copy has been marked as deleted. */
    fun markDeleted(c: Context, id: Long) {
        val p = prefs(c)
        val set = (p.getStringSet("pendingDel", emptySet()) ?: emptySet()).toMutableSet()
        set.add(id.toString())
        p.edit().putStringSet("pendingDel", set).apply()
        schedulePush(c)
    }
    /** A task restored from the recycle bin must not be marked as deleted in the cloud any more. */
    fun unmarkDeleted(c: Context, id: Long) {
        val p = prefs(c)
        val set = (p.getStringSet("pendingDel", emptySet()) ?: emptySet()).toMutableSet()
        set.remove(id.toString())
        p.edit().putStringSet("pendingDel", set).apply()
    }
    private fun pendingDeleted(c: Context): Set<Long> =
        (prefs(c).getStringSet("pendingDel", emptySet()) ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()

    private val mutex = Mutex()

    fun configured(c: Context): Boolean {
        val p = prefs(c)
        fun has(k: String) = !p.getString(k, "").isNullOrBlank()
        return has("url") && has("key") && (has("refresh") || (has("email") && has("pass")))
    }

    fun signedInWithGoogle(c: Context) = !prefs(c).getString("refresh", "").isNullOrBlank()
    fun signOut(c: Context) { prefs(c).edit().remove("refresh").remove("account").apply() }

    private fun b64url(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    /** Opens Google sign-in through Supabase (PKCE). The browser returns to com.ilan.reminders://auth?code=... */
    fun startGoogle(c: Context, url: String, key: String) {
        save(c, url, key, prefs(c).getString("email", "") ?: "", Secure.get(prefs(c), "pass"))
        val verifier = b64url(java.security.SecureRandom().let { r -> ByteArray(48).also { r.nextBytes(it) } })
        val challenge = b64url(java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        prefs(c).edit().putString("verifier", verifier).apply()
        val base = prefs(c).getString("url", "")!!
        val u = "$base/auth/v1/authorize?provider=google&redirect_to=" + java.net.URLEncoder.encode("com.ilan.reminders://auth", "UTF-8") +
            "&code_challenge=$challenge&code_challenge_method=s256"
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        c.startActivity(i)
    }

    /** Called when the browser comes back with the one-time code. */
    suspend fun finishGoogle(c: Context, code: String): String = withContext(Dispatchers.IO) { mutex.withLock {
        val p = prefs(c)
        try {
            val verifier = p.getString("verifier", "") ?: ""
            if (verifier.isBlank()) error("בקשת ההתחברות לא נמצאה, נסה שוב")
            val r = http(
                "POST", p.getString("url", "") + "/auth/v1/token?grant_type=pkce",
                mapOf("apikey" to (p.getString("key", "") ?: ""), "Content-Type" to "application/json"),
                JSONObject().put("auth_code", code).put("code_verifier", verifier).toString()
            )
            if (r.first !in 200..299) error("התחברות עם Google נכשלה (${r.first}) ${r.second.take(120)}")
            val j = JSONObject(r.second)
            p.edit().putString("refresh", Secure.enc(j.getString("refresh_token"))).remove("verifier")
                .putString("account", j.optJSONObject("user")?.optString("email") ?: "").apply()
            ensurePeriodic(c)
            "ok"
        } catch (e: Exception) { "❌ " + (e.message ?: e.javaClass.simpleName) }
    } }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** Debounced background push after a change. Does nothing until the sync details are filled in. */
    fun schedulePush(c: Context) {
        if (!configured(c)) return
        val app = c.applicationContext
        job?.cancel()
        job = scope.launch {
            delay(3000)
            syncNow(app)
        }
    }

    fun http(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    internal fun fromJson(r: JSONObject) = Task(
        id = r.getLong("id"), title = r.optString("title"), notes = r.optString("notes"),
        categoryId = r.optLong("category_id"), triggerAt = r.optLong("trigger_at"),
        repeat = r.optString("repeat_mode", "NONE"), days = r.optInt("days"), times = r.optString("times"),
        sound = r.optString("sound"), vibration = r.optString("vibration", "STRONG"),
        done = r.optBoolean("done"), fired = r.optBoolean("fired"), snoozeUntil = r.optLong("snooze_until"),
        slots = r.optString("slots"), updatedAt = r.optLong("updated_at"),
        alertMode = r.optString("alert_mode", "ONCE"), important = r.optBoolean("important", false),
        every = r.optInt("every_n", 1).coerceAtLeast(1), anchor = r.optLong("anchor", 0), listName = r.optString("list_name", ""), docs = r.optString("docs", ""),
        location = r.optString("location", ""), travelMin = r.optInt("travel_min", 0)
    )

    internal fun toJson(it: Task) = JSONObject().put("id", it.id).put("title", it.title).put("notes", it.notes)
        .put("category_id", it.categoryId).put("trigger_at", it.triggerAt)
        .put("repeat_mode", it.repeat).put("days", it.days).put("times", it.times)
        .put("slots", it.slots).put("sound", it.sound).put("vibration", it.vibration)
        .put("done", it.done).put("fired", it.fired).put("snooze_until", it.snoozeUntil)
        .put("updated_at", it.updatedAt).put("deleted", false)
        .put("alert_mode", it.alertMode).put("important", it.important)
        .put("every_n", it.every).put("anchor", it.anchor).put("list_name", it.listName).put("docs", it.docs)
        .put("location", it.location).put("travel_min", it.travelMin)

    /** Notes deleted for good on the phone; the cloud copy is marked deleted on the next sync. */
    fun markNotePurged(c: Context, id: Long) {
        val p = prefs(c)
        p.edit().putStringSet("notesPurge", (p.getStringSet("notesPurge", emptySet()) ?: emptySet()) + id.toString()).apply()
    }

    internal fun noteFromJson(r: JSONObject) = Note(
        id = r.getLong("id"), title = r.optString("title"), html = r.optString("html"), plain = r.optString("plain"),
        color = r.optString("color"), pinned = r.optBoolean("pinned", false), categoryId = r.optLong("category_id"),
        createdAt = r.optLong("created_at"), updatedAt = r.optLong("updated_at"), deletedAt = r.optLong("deleted_at"),
        locked = r.optBoolean("locked", false)
    )

    internal fun noteToJson(n: Note) = JSONObject().put("id", n.id).put("title", n.title).put("html", n.html)
        .put("plain", n.plain).put("color", n.color).put("pinned", n.pinned).put("category_id", n.categoryId)
        .put("created_at", n.createdAt).put("updated_at", n.updatedAt).put("deleted_at", n.deletedAt).put("locked", n.locked).put("deleted", false)

    /** Two-way note sync. Returns null when fine, otherwise a short message (the notes table may not exist yet). */
    private suspend fun syncNotes(c: Context, base: String, h: Map<String, String>): String? {
        val p = prefs(c)
        val dao = AppDb.get(c).notes()
        val rr = http("GET", "$base/rest/v1/rem_notes?select=*", h, null)
        if (rr.first == 404 || (rr.first == 400 && rr.second.contains("rem_notes"))) return "טבלת הפתקים חסרה בענן (צריך להריץ את קובץ ה-SQL)"
        if (rr.first !in 200..299) return "פתקים: ${rr.first} ${rr.second.take(100)}"
        val remote = JSONArray(rr.second)
        val purging = (p.getStringSet("notesPurge", emptySet()) ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()
        val local = dao.allNow().associateBy { it.id }
        val remoteUpdated = HashMap<Long, Long>()
        var changed = false
        for (i in 0 until remote.length()) {
            val r = remote.getJSONObject(i)
            val id = r.getLong("id")
            if (id in purging) continue
            val ru = r.optLong("updated_at")
            remoteUpdated[id] = ru
            val l = local[id]
            if (r.optBoolean("deleted", false)) {
                if (l != null) { dao.delete(id); changed = true }
            } else if (l == null || ru > l.updatedAt) {
                dao.upsert(noteFromJson(r)); changed = true
            }
        }
        val out = JSONArray()
        dao.allNow().forEach { n ->
            val ru = remoteUpdated[n.id]
            if (ru == null || n.updatedAt > ru) out.put(noteToJson(n))
        }
        if (out.length() > 0) {
            val r = http("POST", "$base/rest/v1/rem_notes?on_conflict=id", h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), out.toString())
            if (r.first !in 200..299) return "פתקים: ${r.first} ${r.second.take(100)}"
        }
        if (purging.isNotEmpty()) {
            val r = http("PATCH", "$base/rest/v1/rem_notes?id=in.(${purging.joinToString(",")})", h + ("Prefer" to "return=minimal"),
                JSONObject().put("deleted", true).put("updated_at", System.currentTimeMillis()).toString())
            if (r.first !in 200..299) return "פתקים: ${r.first} ${r.second.take(100)}"
            p.edit().putStringSet("notesPurge", emptySet()).apply()
        }
        return null
    }

    /** A document deleted or renamed on the phone; the cloud copy is marked deleted on the next sync. */
    fun markDocGone(c: Context, name: String) {
        val p = prefs(c)
        p.edit().putStringSet("docsGone", (p.getStringSet("docsGone", emptySet()) ?: emptySet()) + name).apply()
        schedulePush(c)
    }

    fun unmarkDocGone(c: Context, name: String) {
        val p = prefs(c)
        p.edit().putStringSet("docsGone", (p.getStringSet("docsGone", emptySet()) ?: emptySet()) - name).apply()
    }

    private fun q(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** One-way mirror of the phone's diary events (next ~4 months, last month) to rem_events for the web page. */
    private fun syncDiary(c: Context, base: String, h: Map<String, String>): String? {
        if (!CalRepo.hasRead(c)) return null
        val p = prefs(c)
        val zone = java.time.ZoneId.systemDefault()
        val cals = CalRepo.calendars(c)
        val all = cals.map { it.id }.toSet()
        val vis = c.getSharedPreferences("app", Context.MODE_PRIVATE).getStringSet("diaryVis", null)?.mapNotNull { it.toLongOrNull() }?.toSet()?.intersect(all) ?: all
        val today = java.time.LocalDate.now()
        val from = today.minusDays(31).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.plusDays(125).atStartOfDay(zone).toInstant().toEpochMilli()
        val names = cals.associate { it.id to it.name }
        val evs = CalRepo.events(c, from, to, vis).distinctBy { "${it.id}:${it.begin}" }
        val rows = JSONArray()
        evs.forEach { e ->
            rows.put(JSONObject().put("key", "${e.id}:${e.begin}").put("title", e.title).put("start_ms", e.begin).put("end_ms", maxOf(e.end, e.begin))
                .put("all_day", e.allDay).put("color", e.color).put("location", e.location).put("cal", names[e.calId].orEmpty()).put("rep", e.repeat).put("docs", DocLinks.eventRaw(c, e.id)).put("travel_min", EventNotify.travelMin(c, e.id)))
        }
        // diary display settings (event text colour, today colour) travel as one hidden row so the web viewer matches the phone
        DS.load(c)
        rows.put(JSONObject().put("key", "__ds").put("title", "").put("start_ms", 4102444800000L).put("end_ms", 4102444800000L).put("all_day", false).put("color", 0)
            .put("location", JSONObject().put("t", if (DS.evText != 0) String.format("#%06x", DS.evText and 0xFFFFFF) else "").put("d", String.format("#%06x", DS.today and 0xFFFFFF)).put("b", String.format("#%06x", DS.bar and 0xFFFFFF))
                .put("c", JSONObject().also { o -> cals.forEach { k -> o.put(k.name, String.format("#%06x", k.color and 0xFFFFFF)) } }).toString()).put("cal", "").put("rep", false).put("docs", "").put("travel_min", 0))
        // voice-message transcripts (latest 40 finished ones) travel as one hidden row for the web viewer
        runCatching {
            Transcripts.load(c)
            val arr = JSONArray()
            Transcripts.items.filter { it.status == "done" && it.text.isNotBlank() }.sortedByDescending { it.createdAt }.take(40).forEach { t ->
                arr.put(JSONObject().put("id", t.id).put("n", t.name).put("s", t.source).put("at", t.createdAt).put("d", t.durationMs).put("txt", t.text.take(30000)))
            }
            rows.put(JSONObject().put("key", "__tr").put("title", "").put("start_ms", 4102444800000L).put("end_ms", 4102444800000L).put("all_day", false).put("color", 0)
                .put("location", arr.toString()).put("cal", "").put("rep", false).put("docs", "").put("travel_min", 0))
        }
        val hash = rows.toString().hashCode().toString() + ":" + today.toEpochDay()
        if (p.getString("diaryHash", "") == hash) return null
        val chk = http("GET", "$base/rest/v1/rem_events?select=key&start_ms=gte.$from", h, null)
        if (chk.first == 404 || (chk.first == 400 && chk.second.contains("rem_events"))) return "טבלת היומן חסרה בענן (צריך להריץ את diary.sql)"
        if (chk.first !in 200..299) return "יומן: ${chk.first} ${chk.second.take(100)}"
        val old = JSONArray(chk.second).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("key") } }
        var i = 0
        while (i < rows.length()) {
            val part = JSONArray(); for (k in i until minOf(i + 300, rows.length())) part.put(rows.get(k))
            var r = http("POST", "$base/rest/v1/rem_events?on_conflict=user_id,key", h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), part.toString())
            if (r.first == 400 && r.second.contains("travel_min")) {
                for (k in 0 until part.length()) part.getJSONObject(k).remove("travel_min")
                r = http("POST", "$base/rest/v1/rem_events?on_conflict=user_id,key", h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), part.toString())
            }
            if (r.first == 400 && r.second.contains("docs")) {
                // the SQL update that adds the docs column was not run yet: sync the diary without it
                for (k in 0 until part.length()) part.getJSONObject(k).remove("docs")
                r = http("POST", "$base/rest/v1/rem_events?on_conflict=user_id,key", h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), part.toString())
            }
            if (r.first !in 200..299) return "יומן: ${r.first} ${r.second.take(100)}"
            i += 300
        }
        val keep = evs.map { "${it.id}:${it.begin}" }.toHashSet().also { it.add("__ds"); it.add("__tr") }
        old.filter { it !in keep && !it.startsWith("__up_") }.chunked(40).forEach { ch ->
            val list = ch.joinToString(",") { "\"" + it + "\"" }
            val r = http("DELETE", "$base/rest/v1/rem_events?key=in.(" + q(list) + ")", h, null)
            if (r.first !in 200..299) return "יומן: ${r.first} ${r.second.take(100)}"
        }
        http("DELETE", "$base/rest/v1/rem_events?start_ms=lt.$from", h, null)
        p.edit().putString("diaryHash", hash).apply()
        return null
    }

    /** Voice files uploaded from the web page (hidden rows key=__up_*, audio as base64 in docs): queue them for transcription, then remove the row. */
    private fun syncUploads(c: Context, base: String, h: Map<String, String>): String? {
        val r = http("GET", "$base/rest/v1/rem_events?select=key,title,docs&key=like.__up_*&limit=5", h, null)
        if (r.first !in 200..299) return null
        val arr = JSONArray(r.second); if (arr.length() == 0) return null
        var added = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val bytes = runCatching { android.util.Base64.decode(o.optString("docs"), android.util.Base64.DEFAULT) }.getOrNull() ?: continue
            if (bytes.isNotEmpty()) {
                val ext = o.optString("title").substringAfterLast('.', "m4a").filter { it.isLetterOrDigit() }.take(5).ifEmpty { "m4a" }
                val f = java.io.File(c.cacheDir, "web_${System.currentTimeMillis()}_$i.$ext")
                f.writeBytes(bytes)
                if (Transcripts.add(c, android.net.Uri.fromFile(f), "אתר") != null) added++
                f.delete()
            }
            http("DELETE", "$base/rest/v1/rem_events?key=eq." + q(o.getString("key")), h, null)
        }
        if (added > 0) Transcripts.kick(c)
        return null
    }

    /** Two-way document sync (Word / PDF files, up to ~6 MB each, stored as base64 in rem_docs). */
    private fun syncDocs(c: Context, base: String, h: Map<String, String>): String? {
        val p = prefs(c)
        val rr = http("GET", "$base/rest/v1/rem_docs?select=name,size,updated_at,deleted", h, null)
        if (rr.first == 404 || (rr.first == 400 && rr.second.contains("rem_docs"))) return "טבלת המסמכים חסרה בענן (צריך להריץ את docs.sql)"
        if (rr.first !in 200..299) return "מסמכים: ${rr.first} ${rr.second.take(100)}"
        val remote = JSONArray(rr.second)
        val gone = (p.getStringSet("docsGone", emptySet()) ?: emptySet()).toSet()
        val local = Docs.list(c).associateBy { it.name }
        val dir = Docs.dir(c)
        val remoteMap = HashMap<String, Long>()
        val remoteDeleted = HashSet<String>()
        var downloaded = 0
        for (i in 0 until remote.length()) {
            val r = remote.getJSONObject(i)
            val name = r.getString("name"); val ru = r.optLong("updated_at")
            remoteMap[name] = ru
            val del = r.optBoolean("deleted", false)
            if (del) remoteDeleted.add(name)
            val l = local[name]
            if (name in gone) continue
            if (del) {
                if (l != null && l.lastModified() <= ru + 2000) { l.delete(); Docs.setFav(c, name, false); Docs.unlink(c, name); downloaded++ }
            } else if (l == null || ru > l.lastModified() + 2000) {
                val g = http("GET", "$base/rest/v1/rem_docs?select=data&name=eq.${q(name)}", h, null)
                if (g.first !in 200..299) return "מסמכים: ${g.first} ${g.second.take(100)}"
                val arr = JSONArray(g.second)
                if (arr.length() == 0) continue
                val bytes = android.util.Base64.decode(arr.getJSONObject(0).getString("data"), android.util.Base64.DEFAULT)
                val f = java.io.File(dir, name)
                val tmp = java.io.File(dir, "$name.part"); tmp.docWrite(bytes)
                if (!tmp.renameTo(f)) { f.docWrite(bytes); tmp.delete() }
                f.setLastModified(ru); downloaded++
            }
        }
        val tooBig = ArrayList<String>(); val bigAll = HashSet<String>()
        val hiddenBig = (p.getStringSet("hiddenBig", emptySet()) ?: emptySet()).toSet()
        for ((name, f) in Docs.list(c).associateBy { it.name }) {
            if (name in gone) continue
            val ru = remoteMap[name]
            if (ru != null && f.lastModified() <= ru + 2000) continue
            if (name in remoteDeleted && ru != null && f.lastModified() <= ru) continue
            if (f.length() > 6L * 1024 * 1024) { bigAll.add(name); if (name in hiddenBig) continue; tooBig.add("${f.nameWithoutExtension} (${"%.1f".format(f.length() / 1048576.0)}MB)"); continue }
            val bytes = f.docBytes(); val mod = f.lastModified()
            val row = JSONObject().put("name", name).put("size", bytes.size).put("updated_at", mod).put("deleted", false)
                .put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            val r = http("POST", "$base/rest/v1/rem_docs?on_conflict=user_id,name", h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), JSONArray().put(row).toString())
            if (r.first !in 200..299) return "מסמכים: ${r.first} ${r.second.take(100)}"
        }
        for (name in gone) {
            if (name in local.keys && java.io.File(dir, name).exists()) continue   // came back (renamed back / restored)
            if (name in remoteMap) {
                val r = http("PATCH", "$base/rest/v1/rem_docs?name=eq.${q(name)}", h + ("Prefer" to "return=minimal"),
                    JSONObject().put("deleted", true).put("data", "").put("size", 0).put("updated_at", System.currentTimeMillis()).toString())
                if (r.first !in 200..299) return "מסמכים: ${r.first} ${r.second.take(100)}"
            }
        }
        p.edit().putStringSet("docsGone", emptySet()).putStringSet("bigDocs", bigAll).apply()
        if (downloaded > 0) p.edit().putLong("docsChangedAt", System.currentTimeMillis()).apply()
        return if (tooBig.isEmpty()) null else if (tooBig.size == 1) "המסמך ${tooBig[0]} גדול מ-6MB ולא סונכרן" else "${tooBig.size} מסמכים גדולים מ-6MB לא סונכרנו: ${tooBig.joinToString(", ")}"
    }

    /** The user chose to stop showing the "document too big" note for the files that are too big right now. */
    fun hideBigNote(c: Context) {
        val p = prefs(c)
        val big = p.getStringSet("bigDocs", emptySet()) ?: emptySet()
        val hidden = (p.getStringSet("hiddenBig", emptySet()) ?: emptySet()) + big
        val parts = (p.getString("status", "") ?: "").split(" · ").filterNot { it.removePrefix("⚠ ").contains("6MB") }.toMutableList()
        if (parts.size > 1 && !parts[1].startsWith("⚠")) parts[1] = "⚠ " + parts[1]
        p.edit().putStringSet("hiddenBig", hidden.toSet()).putString("status", parts.joinToString(" · ")).apply()
    }
    fun showBigNote(c: Context) { prefs(c).edit().remove("hiddenBig").apply() }

    /** a fresh Supabase access token for "אנשי הקשר שלי" (its web version uses the same project and sign-in); null if not signed in */
    @Volatile var tokenError = ""
    suspend fun accessToken(c: Context): Triple<String, String, String>? = withContext(Dispatchers.IO) { mutex.withLock {
        runCatching {
            tokenError = ""
            if (!configured(c)) { tokenError = "הסנכרון לענן לא מוגדר באפליקציה"; return@withLock null }
            val p = prefs(c)
            val base = p.getString("url", "")!!
            val key = p.getString("key", "")!!
            val refresh = Secure.get(p, "refresh")
            val hdr = mapOf("apikey" to key, "Content-Type" to "application/json")
            var viaRefresh = refresh.isNotBlank()
            var login = if (viaRefresh) http("POST", "$base/auth/v1/token?grant_type=refresh_token", hdr, JSONObject().put("refresh_token", refresh).toString())
                else Pair(0, "")
            // a refresh token can be spent by another app that shares the account: fall back to the saved password
            if (!viaRefresh || login.first !in 200..299) {
                val pw = Secure.get(p, "pass")
                if (pw.isNotBlank()) {
                    viaRefresh = false
                    login = http("POST", "$base/auth/v1/token?grant_type=password", hdr, JSONObject().put("email", p.getString("email", "")).put("password", pw).toString())
                }
            }
            if (login.first !in 200..299) { tokenError = "ההתחברות ל-Supabase נכשלה (קוד ${login.first}) – היכנס מחדש בהגדרות סנכרון לענן"; return@withLock null }
            val lj = JSONObject(login.second)
            lj.optString("refresh_token").takeIf { it.isNotBlank() }?.let { p.edit().putString("refresh", Secure.enc(it)).apply() }
            Triple(base, key, lj.getString("access_token"))
        }.getOrElse { tokenError = "שגיאת רשת בהתחברות: " + (it.message ?: "").take(80); null }
    } }

    suspend fun syncNow(c: Context): String = withContext(Dispatchers.IO) { mutex.withLock {
        val p = prefs(c)
        val status = try {
            if (DbCrypto.isLocked(c)) return@withLock "המסד המוצפן נעול – הסנכרון נעצר עד שתחליט מה לעשות"
            if (!configured(c)) return@withLock "חסרים פרטי חיבור"
            val base = p.getString("url", "")!!
            val key = p.getString("key", "")!!
            val refresh = Secure.get(p, "refresh")
            val login = if (refresh.isNotBlank()) http(
                "POST", "$base/auth/v1/token?grant_type=refresh_token",
                mapOf("apikey" to key, "Content-Type" to "application/json"),
                JSONObject().put("refresh_token", refresh).toString()
            ) else http(
                "POST", "$base/auth/v1/token?grant_type=password",
                mapOf("apikey" to key, "Content-Type" to "application/json"),
                JSONObject().put("email", p.getString("email", "")).put("password", Secure.get(p, "pass")).toString()
            )
            if (login.first !in 200..299) {
                if (refresh.isNotBlank()) {
                    if (login.first in 400..401) p.edit().remove("refresh").apply()
                    error("ההתחברות פגה. התחבר שוב עם Google")
                }
                error("התחברות נכשלה (${login.first}). בדוק אימייל וסיסמה")
            }
            val lj = JSONObject(login.second)
            if (refresh.isNotBlank()) lj.optString("refresh_token").takeIf { it.isNotBlank() }?.let { p.edit().putString("refresh", Secure.enc(it)).apply() }
            val token = lj.getString("access_token")
            val h = mapOf("apikey" to key, "Authorization" to "Bearer $token", "Content-Type" to "application/json")
            val dao = AppDb.get(c).dao()

            fun upsert(table: String, arr: JSONArray) {
                if (arr.length() == 0) return
                val hh = h + ("Prefer" to "resolution=merge-duplicates,return=minimal")
                var r = http("POST", "$base/rest/v1/$table?on_conflict=id", hh, arr.toString())
                for (col in listOf("list_name", "every_n", "anchor", "important", "alert_mode", "docs", "travel_min", "location")) {
                    if (r.first == 400 && r.second.contains(col)) {
                        // the SQL update that adds this column was not run yet: sync without it
                        for (i in 0 until arr.length()) arr.getJSONObject(i).remove(col)
                        r = http("POST", "$base/rest/v1/$table?on_conflict=id", hh, arr.toString())
                    }
                }
                if (r.first !in 200..299) error("$table: ${r.first} ${r.second.take(160)}")
            }

            // 1) pull: what changed on the web since the phone last touched each task
            val rr = http("GET", "$base/rest/v1/rem_tasks?select=*", h, null)
            if (rr.first !in 200..299) error("rem_tasks: ${rr.first} ${rr.second.take(160)}")
            val remote = JSONArray(rr.second)
            val pending = pendingDeleted(c)
            val local0 = dao.allNow().associateBy { it.id }
            val remoteUpdated = HashMap<Long, Long>()
            val remoteDeleted = HashSet<Long>()
            var changed = false
            for (i in 0 until remote.length()) {
                val r = remote.getJSONObject(i)
                val id = r.getLong("id")
                if (id in pending) continue
                val ru = r.optLong("updated_at")
                remoteUpdated[id] = ru
                val deleted = r.optBoolean("deleted", false)
                if (deleted) remoteDeleted.add(id)
                val l = local0[id]
                if (deleted) {
                    if (l != null && l.deletedAt == 0L && ru > l.updatedAt) { Reminders.deleteLocal(c, l); changed = true }
                } else if (l == null || ru > l.updatedAt) {
                    Reminders.applyRemote(c, fromJson(r)); changed = true
                }
            }

            // 2) push: everything the phone has that is not older than the cloud copy
            val tasks = dao.allNow().filter { it.deletedAt == 0L }   // the recycle bin stays on the phone
            val cats = dao.categoriesNow()
            val taskArr = JSONArray()
            tasks.forEach { t ->
                val ru = remoteUpdated[t.id]
                if (ru == null || t.updatedAt >= ru) taskArr.put(toJson(t))
            }
            upsert("rem_tasks", taskArr)
            if (pending.isNotEmpty()) {
                val r = http("PATCH", "$base/rest/v1/rem_tasks?id=in.(${pending.joinToString(",")})", h + ("Prefer" to "return=minimal"),
                    JSONObject().put("deleted", true).put("updated_at", System.currentTimeMillis()).toString())
                if (r.first !in 200..299) error("rem_tasks delete: ${r.first} ${r.second.take(160)}")
                val left = (p.getStringSet("pendingDel", emptySet()) ?: emptySet()) - pending.map { it.toString() }.toSet()
                p.edit().putStringSet("pendingDel", left).apply()
            }

            // categories stay phone-managed (mirrored one way)
            val catArr = JSONArray()
            cats.forEach { catArr.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)) }
            upsert("rem_categories", catArr)
            val filter = if (cats.isEmpty()) "id=gt.0" else "id=not.in.(${cats.joinToString(",") { it.id.toString() }})"
            val d = http("DELETE", "$base/rest/v1/rem_categories?$filter", h, null)
            if (d.first !in 200..299) error("rem_categories delete: ${d.first} ${d.second.take(160)}")

            if (changed) {
                ReminderWidget.refreshNow(c)
                WearBridge.pushList(c)
            }
            // notes never make the reminders sync fail: a problem is only shown next to the status
            val notesMsg = try { syncNotes(c, base, h) } catch (e: Exception) { "פתקים: " + (e.message ?: e.javaClass.simpleName) }
            val docsMsg = try { syncDocs(c, base, h) } catch (e: Exception) { "מסמכים: " + (e.message ?: e.javaClass.simpleName) }
            val diaryMsg = try { syncDiary(c, base, h) } catch (e: Exception) { "יומן: " + (e.message ?: e.javaClass.simpleName) }
            val upMsg = try { syncUploads(c, base, h) } catch (e: Exception) { "העלאות: " + (e.message ?: e.javaClass.simpleName) }
            val warn = listOfNotNull(notesMsg, docsMsg, diaryMsg, upMsg).joinToString(" · ")
            "✅ סונכרן ב-" + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) + (if (warn.isNotEmpty()) " · ⚠ $warn" else "")
        } catch (e: Exception) {
            "❌ " + (e.message ?: e.javaClass.simpleName)
        }
        p.edit().putString("status", status).apply()
        status
    } }
}

class SyncWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        if (Sync.configured(applicationContext)) { Sync.syncNow(applicationContext); runCatching { Offers.pollLinks(applicationContext) } }
        // keep the "מסך בית" widget fresh (only when one is on the home screen)
        runCatching {
            if (HubWidget.anyPlaced(applicationContext)) Hub.refresh(applicationContext)
        }
        return Result.success()
    }
}
