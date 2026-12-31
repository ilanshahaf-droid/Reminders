package com.ilan.reminders

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Events read straight from Google Calendar (through the same permanent connection the web viewer uses), so an event that the phone's
 * own calendar sync has not delivered still shows up in the diary. Read-only: ids are below GID_BASE (negative) and are never saved.
 */
object GoogleCal {
    const val GID_BASE = -10_000_000_000L
    @Volatile private var cache: List<Ev> = emptyList()
    @Volatile private var cacheKey = ""
    @Volatile private var cacheAt = 0L
    @Volatile var lastError = ""

    fun isGoogle(e: Ev) = e.id <= GID_BASE
    /** negative id -> (calendar id, Google event id), filled while fetching */
    private val meta = java.util.concurrent.ConcurrentHashMap<Long, Pair<String, String>>()
    private val calNames = java.util.concurrent.ConcurrentHashMap<Long, String>()
    fun calName(id: Long): String = calNames[id].orEmpty()
    @Volatile private var tokVal = ""
    @Volatile private var tokAt = 0L
    private const val API = "https://www.googleapis.com/calendar/v3"

    /** a Google access token (kept ~45 min) obtained through the Supabase edge function; null when not connected */
    private fun token(ctx: Context): String? {
        if (tokVal.isNotBlank() && System.currentTimeMillis() - tokAt < 45 * 60_000L) return tokVal
        val (base, apikey, tok) = kotlinx.coroutines.runBlocking { Sync.accessToken(ctx) } ?: run { lastError = Sync.tokenError.ifBlank { "לא מחובר ל-Supabase" }; return null }
        val r = call("POST", "$base/functions/v1/google-auth", mapOf("apikey" to apikey, "Authorization" to "Bearer $tok", "Content-Type" to "application/json"), """{"action":"refresh"}""")
        if (r.first != 200) { lastError = "אין חיבור קבוע ל-Google (${r.first})"; return null }
        tokVal = JSONObject(r.second).getString("access_token"); tokAt = System.currentTimeMillis()
        return tokVal
    }
    private fun evUrl(id: Long): String? = meta[id]?.let { "$API/calendars/${URLEncoder.encode(it.first, "UTF-8")}/events/${URLEncoder.encode(it.second, "UTF-8")}" }

    /** full Google event (description, guests, organizer ...) or null */
    suspend fun details(ctx: Context, id: Long): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val t = token(ctx) ?: return@withContext null; val u = evUrl(id) ?: return@withContext null
            val r = call("GET", u, mapOf("Authorization" to "Bearer $t"))
            if (r.first == 200) {
                val j = JSONObject(r.second)
                if (j.optJSONObject("reminders")?.optBoolean("useDefault", true) != false) {
                    val cr = call("GET", "$API/users/me/calendarList/${URLEncoder.encode(meta[id]!!.first, "UTF-8")}", mapOf("Authorization" to "Bearer $t"))
                    if (cr.first == 200) JSONObject(cr.second).optJSONArray("defaultReminders")?.let { j.put("_defRem", it) }
                }
                j
            } else { lastError = "קריאה ${r.first}"; null }
        }.getOrNull()
    }
    suspend fun patch(ctx: Context, id: Long, body: JSONObject): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val t = token(ctx) ?: return@withContext false; val u = evUrl(id) ?: return@withContext false
            val r = call("PATCH", "$u?sendUpdates=none", mapOf("Authorization" to "Bearer $t", "Content-Type" to "application/json"), body.toString())
            if (r.first in 200..299) { cacheAt = 0; true } else { lastError = "עדכון ${r.first}: " + runCatching { JSONObject(r.second).getJSONObject("error").optString("message") }.getOrDefault(r.second.take(120)); false }
        }.getOrElse { lastError = it.message.orEmpty(); false }
    }
    suspend fun delete(ctx: Context, id: Long): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val t = token(ctx) ?: return@withContext false; val u = evUrl(id) ?: return@withContext false
            val r = call("DELETE", "$u?sendUpdates=none", mapOf("Authorization" to "Bearer $t"))
            if (r.first in 200..299 || r.first == 410) { cacheAt = 0; true } else { lastError = "מחיקה ${r.first}"; false }
        }.getOrElse { lastError = it.message.orEmpty(); false }
    }


    /** offer holds ("[offer:ID|…]" in the description) in Google: keep+rename the confirmed one, delete the others (or only the one starting at [onlyBegin]) */
    fun settleOffer(ctx: Context, offerId: String, keepBegin: Long?, onlyBegin: Long?, title: String, desc: String) {
        val t = token(ctx) ?: return
        val g = mapOf("Authorization" to "Bearer $t")
        val api = "https://www.googleapis.com/calendar/v3"
        val cl = call("GET", "$api/users/me/calendarList?minAccessRole=writer", g)
        if (cl.first != 200) return
        val cals = JSONObject(cl.second).optJSONArray("items") ?: return
        val lo = java.time.Instant.ofEpochMilli(System.currentTimeMillis() - 2 * 86_400_000L).toString()
        val hi = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 400 * 86_400_000L).toString()
        for (i in 0 until cals.length()) {
            val cid = URLEncoder.encode(cals.getJSONObject(i).getString("id"), "UTF-8")
            val er = call("GET", "$api/calendars/$cid/events?singleEvents=true&maxResults=250&q=${URLEncoder.encode(offerId, "UTF-8")}&timeMin=${URLEncoder.encode(lo, "UTF-8")}&timeMax=${URLEncoder.encode(hi, "UTF-8")}", g)
            if (er.first != 200) continue
            val items = JSONObject(er.second).optJSONArray("items") ?: continue
            for (k in 0 until items.length()) {
                val e = items.getJSONObject(k)
                if (!e.optString("description").contains("[offer:$offerId|")) continue
                val begin = runCatching { java.time.OffsetDateTime.parse(e.getJSONObject("start").getString("dateTime")).toInstant().toEpochMilli() }.getOrDefault(0L)
                val url = "$api/calendars/$cid/events/${URLEncoder.encode(e.getString("id"), "UTF-8")}"
                val keep = keepBegin != null && kotlin.math.abs(begin - keepBegin) < 60_000L
                when {
                    keepBegin != null && keep -> call("PATCH", url, g + ("Content-Type" to "application/json"),
                        JSONObject().put("summary", title).put("description", desc).put("transparency", "opaque").toString())
                    keepBegin != null -> call("DELETE", "$url?sendUpdates=none", g)
                    onlyBegin != null -> if (kotlin.math.abs(begin - onlyBegin) < 60_000L) call("DELETE", "$url?sendUpdates=none", g)
                    else -> call("DELETE", "$url?sendUpdates=none", g)
                }
            }
        }
        cacheAt = 0
    }


    /** apply an edit (title != null) or a deletion (title == null) of a synced event in Google right away; the phone's own sync can lag for a long time and Google keeps showing the old copy */
    fun mirror(ctx: Context, syncId: String, title: String?, begin: Long, end: Long, allDay: Boolean, loc: String, desc: String) {
        val app = ctx.applicationContext
        Thread { runCatching {
            val t = token(app) ?: return@runCatching
            val g = mapOf("Authorization" to "Bearer $t")
            val cl = call("GET", "$API/users/me/calendarList?minAccessRole=writer", g)
            if (cl.first != 200) return@runCatching
            val cals = JSONObject(cl.second).optJSONArray("items") ?: return@runCatching
            val zone = java.time.ZoneId.systemDefault()
            val fmt = java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME
            for (i in 0 until cals.length()) {
                val url = "$API/calendars/${URLEncoder.encode(cals.getJSONObject(i).getString("id"), "UTF-8")}/events/${URLEncoder.encode(syncId, "UTF-8")}"
                val r = if (title == null) call("DELETE", "$url?sendUpdates=none", g) else {
                    val b = JSONObject().put("summary", title).put("location", loc).put("description", desc)
                    if (allDay) {
                        val d1 = java.time.Instant.ofEpochMilli(begin).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                        val d2 = java.time.Instant.ofEpochMilli(end).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                        b.put("start", JSONObject().put("date", d1.toString())).put("end", JSONObject().put("date", d2.toString()))
                    } else {
                        b.put("start", JSONObject().put("dateTime", java.time.Instant.ofEpochMilli(begin).atZone(zone).format(fmt)).put("timeZone", zone.id))
                        b.put("end", JSONObject().put("dateTime", java.time.Instant.ofEpochMilli(end).atZone(zone).format(fmt)).put("timeZone", zone.id))
                    }
                    call("PATCH", "$url?sendUpdates=none", g + ("Content-Type" to "application/json"), b.toString())
                }
                if (r.first in 200..299) break
            }
            cacheAt = 0
        } }.start()
    }

    /** Copies hidden right after a delete, until Google's own list no longer returns them (key = title|begin) */
    private val gone = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val goneSeries = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>() // title -> (fromBegin, until)
    fun hideDeleted(title: String, begin: Long, series: Boolean, fromBegin: Long = 0L) {
        val until = System.currentTimeMillis() + 20 * 60_000L
        if (series) goneSeries[title.trim()] = fromBegin to until else gone[title.trim() + "|" + begin] = until
    }
    fun isHidden(title: String, begin: Long, repeat: Boolean): Boolean {
        val now = System.currentTimeMillis()
        gone.entries.removeIf { it.value < now }; goneSeries.entries.removeIf { it.value.second < now }
        if (gone.containsKey(title.trim() + "|" + begin)) return true
        return repeat && goneSeries[title.trim()]?.let { begin >= it.first } == true
    }

    /** Google contacts + "other contacts" (people you wrote to in Gmail) through the People API; needs the contacts scopes in the stored grant */
    @Volatile var peopleDenied = false
    private var peopleWarm = 0L
    fun searchPeople(ctx: Context, q: String): List<Pair<String, String>> {
        val t = token(ctx) ?: return emptyList()
        val g = mapOf("Authorization" to "Bearer $t")
        val out = LinkedHashMap<String, String>()
        fun run(kind: String, query: String) {
            val r = call("GET", "https://people.googleapis.com/v1/$kind?query=" + URLEncoder.encode(query, "UTF-8") + "&readMask=names,emailAddresses&pageSize=10", g)
            if (r.first == 403 || r.first == 401) { peopleDenied = true; return }
            if (r.first != 200) return
            peopleDenied = false
            val arr = JSONObject(r.second).optJSONArray("results") ?: return
            for (i in 0 until arr.length()) {
                val pr = arr.getJSONObject(i).optJSONObject("person") ?: continue
                val name = pr.optJSONArray("names")?.optJSONObject(0)?.optString("displayName").orEmpty()
                val em = pr.optJSONArray("emailAddresses") ?: continue
                for (k in 0 until em.length()) { val m = em.getJSONObject(k).optString("value").trim(); if (m.contains("@")) out.putIfAbsent(m.lowercase(), name) }
            }
        }
        // Google asks for an empty "warm-up" search once before the first real one
        if (System.currentTimeMillis() - peopleWarm > 30 * 60_000L) { run("people:searchContacts", ""); run("otherContacts:search", ""); peopleWarm = System.currentTimeMillis(); out.clear() }
        run("people:searchContacts", q); run("otherContacts:search", q)
        return out.entries.map { it.key to it.value }
    }

    /** Deletes the Google copy of a locally deleted event and WAITS for the answer (call off the main thread).
     *  scope 0 = whole event, 1 = one occurrence (at [instanceBegin]), 2 = shorten the series with [newRule] (RRULE without the prefix). */
    fun deleteBySyncId(ctx: Context, syncId: String, scope: Int, instanceBegin: Long, allDay: Boolean, newRule: String?): Boolean {
        val t = token(ctx) ?: run { lastError = Sync.tokenError.ifBlank { "לא מחובר" }; return false }
        val g = mapOf("Authorization" to "Bearer $t")
        val cl = call("GET", "$API/users/me/calendarList?minAccessRole=writer", g)
        if (cl.first != 200) { lastError = "רשימת יומנים ${cl.first}"; return false }
        val cals = JSONObject(cl.second).optJSONArray("items") ?: return false
        val id = if (scope == 1) syncId + "_" + (if (allDay) java.time.format.DateTimeFormatter.BASIC_ISO_DATE.format(java.time.Instant.ofEpochMilli(instanceBegin).atZone(java.time.ZoneOffset.UTC).toLocalDate())
            else java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").format(java.time.Instant.ofEpochMilli(instanceBegin).atZone(java.time.ZoneOffset.UTC))) else syncId
        var last = 0
        for (i in 0 until cals.length()) {
            val url = "$API/calendars/${URLEncoder.encode(cals.getJSONObject(i).getString("id"), "UTF-8")}/events/${URLEncoder.encode(id, "UTF-8")}"
            val r = if (scope == 2 && newRule != null)
                call("PATCH", "$url?sendUpdates=none", g + ("Content-Type" to "application/json"), JSONObject().put("recurrence", org.json.JSONArray().put("RRULE:$newRule")).toString())
            else call("DELETE", "$url?sendUpdates=none", g)
            last = r.first
            if (r.first in 200..299 || r.first == 410) { cacheAt = 0; return true }
        }
        // not found anywhere = it never existed in Google (local-only event)
        if (last == 404) { cacheAt = 0; return true }
        lastError = "מחיקה בגוגל $last"; return false
    }

    private fun call(method: String, url: String, headers: Map<String, String>, body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 8000; c.readTimeout = 12000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to txt
        } finally { c.disconnect() }
    }


    // ---- on-disk cache: the diary paints Google events instantly from the last fetch, then refreshes in the background ----
    private fun evToJson(e: Ev): JSONObject = JSONObject().put("id", e.id).put("t", e.title).put("b", e.begin).put("e", e.end).put("a", e.allDay).put("c", e.color)
        .put("l", e.location).put("r", e.repeat).put("mc", meta[e.id]?.first.orEmpty()).put("mg", meta[e.id]?.second.orEmpty()).put("cn", calNames[e.id].orEmpty())
    private fun persist(ctx: Context, evs: List<Ev>) {
        runCatching {
            val arr = JSONArray(); evs.forEach { arr.put(evToJson(it)) }
            ctx.getSharedPreferences("gcal", Context.MODE_PRIVATE).edit().putString("evs", arr.toString()).apply()
        }
    }
    /** last fetched Google events overlapping [from,to] (empty if none yet) */
    fun cachedFor(ctx: Context, from: Long, to: Long): List<Ev> {
        if (cache.isEmpty()) runCatching {
            val arr = JSONArray(ctx.getSharedPreferences("gcal", Context.MODE_PRIVATE).getString("evs", "[]"))
            val l = ArrayList<Ev>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ev = Ev(o.getLong("id"), 0, o.getString("t"), o.getLong("b"), o.getLong("e"), o.getBoolean("a"), o.getInt("c"), o.getString("l"), o.getBoolean("r"), false)
                meta[ev.id] = o.getString("mc") to o.getString("mg"); calNames[ev.id] = o.optString("cn")
                l.add(ev)
            }
            cache = l
        }
        return cache.filter { it.end >= from && it.begin <= to }
    }

    /** [names]: display names of the calendars the diary currently shows (only those are fetched) */
    suspend fun fetch(ctx: Context, from: Long, to: Long, names: Set<String>): List<Ev> = withContext(Dispatchers.IO) {
        val key = "$from:$to:${names.sorted()}"
        if (key == cacheKey && System.currentTimeMillis() - cacheAt < 300_000) return@withContext cache
        runCatching {
            val (base, apikey, tok) = Sync.accessToken(ctx) ?: run { lastError = Sync.tokenError.ifBlank { "לא מחובר ל-Supabase" }; return@withContext cache }
            val r = call("POST", "$base/functions/v1/google-auth", mapOf("apikey" to apikey, "Authorization" to "Bearer $tok", "Content-Type" to "application/json"), """{"action":"refresh"}""")
            if (r.first != 200) { lastError = "אין חיבור קבוע ל-Google (${r.first})"; return@withContext cache }
            val g = mapOf("Authorization" to "Bearer " + JSONObject(r.second).getString("access_token"))
            val api = "https://www.googleapis.com/calendar/v3"
            val cl = call("GET", "$api/users/me/calendarList?minAccessRole=reader", g)
            if (cl.first != 200) { lastError = "calendarList ${cl.first}"; return@withContext cache }
            val cals = JSONObject(cl.second).optJSONArray("items") ?: JSONArray()
            val lo = java.time.Instant.ofEpochMilli(from).toString(); val hi = java.time.Instant.ofEpochMilli(to).toString()
            val out = java.util.Collections.synchronizedList(ArrayList<Ev>())
            kotlinx.coroutines.coroutineScope {
                (0 until cals.length()).map { i ->
                    async(Dispatchers.IO) {
                        runCatching {
                val c = cals.getJSONObject(i)
                val name = c.optString("summaryOverride").ifBlank { c.optString("summary") }
                if (c.optBoolean("selected", true).not() || (names.isNotEmpty() && name !in names && c.optString("summary") !in names)) return@runCatching
                val col = runCatching { android.graphics.Color.parseColor(c.optString("backgroundColor", "#4a7391")) }.getOrDefault(0xFF4A7391.toInt())
                val er = call("GET", "$api/calendars/${URLEncoder.encode(c.getString("id"), "UTF-8")}/events?singleEvents=true&orderBy=startTime&maxResults=2500&timeMin=${URLEncoder.encode(lo, "UTF-8")}&timeMax=${URLEncoder.encode(hi, "UTF-8")}", g)
                if (er.first != 200) return@runCatching
                val items = JSONObject(er.second).optJSONArray("items") ?: return@runCatching
                for (k in 0 until items.length()) {
                    val e = items.getJSONObject(k)
                    if (e.optString("status") == "cancelled") continue
                    val me = e.optJSONArray("attendees")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optBoolean("self") } }
                    if (me?.optString("responseStatus") == "declined") continue
                    val s = e.optJSONObject("start") ?: continue; val en = e.optJSONObject("end") ?: continue
                    val allDay = s.has("date")
                    val b = if (allDay) LocalDate.parse(s.getString("date")).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() else java.time.OffsetDateTime.parse(s.getString("dateTime")).toInstant().toEpochMilli()
                    val f = if (allDay) LocalDate.parse(en.getString("date")).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() else java.time.OffsetDateTime.parse(en.getString("dateTime")).toInstant().toEpochMilli()
                    val id = GID_BASE - (e.getString("id").hashCode().toLong() and 0x7fffffffL)
                    meta[id] = c.getString("id") to e.getString("id"); calNames[id] = name
                    out.add(Ev(id, 0, e.optString("summary").ifBlank { "(ללא כותרת)" }, b, f, allDay, col, e.optString("location"), e.has("recurringEventId"), false))
                }
                        }
                    }
                }.awaitAll()
            }
            val outL = out.toList(); persist(ctx, outL)
            cache = outL; cacheKey = key; cacheAt = System.currentTimeMillis(); lastError = ""
            out
        }.getOrElse { lastError = it.message.orEmpty(); cache }
    }
}
