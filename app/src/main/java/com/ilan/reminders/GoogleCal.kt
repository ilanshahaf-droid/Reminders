package com.ilan.reminders

import android.content.Context
import kotlinx.coroutines.Dispatchers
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

    /** [names]: display names of the calendars the diary currently shows (only those are fetched) */
    suspend fun fetch(ctx: Context, from: Long, to: Long, names: Set<String>): List<Ev> = withContext(Dispatchers.IO) {
        val key = "$from:$to:${names.sorted()}"
        if (key == cacheKey && System.currentTimeMillis() - cacheAt < 300_000) return@withContext cache
        runCatching {
            val (base, apikey, tok) = Sync.accessToken(ctx) ?: run { lastError = "לא מחובר ל-Supabase"; return@withContext cache }
            val r = call("POST", "$base/functions/v1/google-auth", mapOf("apikey" to apikey, "Authorization" to "Bearer $tok", "Content-Type" to "application/json"), """{"action":"refresh"}""")
            if (r.first != 200) { lastError = "אין חיבור קבוע ל-Google (${r.first})"; return@withContext cache }
            val g = mapOf("Authorization" to "Bearer " + JSONObject(r.second).getString("access_token"))
            val api = "https://www.googleapis.com/calendar/v3"
            val cl = call("GET", "$api/users/me/calendarList?minAccessRole=reader", g)
            if (cl.first != 200) { lastError = "calendarList ${cl.first}"; return@withContext cache }
            val cals = JSONObject(cl.second).optJSONArray("items") ?: JSONArray()
            val lo = java.time.Instant.ofEpochMilli(from).toString(); val hi = java.time.Instant.ofEpochMilli(to).toString()
            val out = ArrayList<Ev>()
            for (i in 0 until cals.length()) {
                val c = cals.getJSONObject(i)
                val name = c.optString("summaryOverride").ifBlank { c.optString("summary") }
                if (c.optBoolean("selected", true).not() || (names.isNotEmpty() && name !in names && c.optString("summary") !in names)) continue
                val col = runCatching { android.graphics.Color.parseColor(c.optString("backgroundColor", "#4a7391")) }.getOrDefault(0xFF4A7391.toInt())
                val er = call("GET", "$api/calendars/${URLEncoder.encode(c.getString("id"), "UTF-8")}/events?singleEvents=true&orderBy=startTime&maxResults=2500&timeMin=${URLEncoder.encode(lo, "UTF-8")}&timeMax=${URLEncoder.encode(hi, "UTF-8")}", g)
                if (er.first != 200) continue
                val items = JSONObject(er.second).optJSONArray("items") ?: continue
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
                    out.add(Ev(id, 0, e.optString("summary").ifBlank { "(ללא כותרת)" }, b, f, allDay, col, e.optString("location"), e.has("recurringEventId"), false))
                }
            }
            cache = out; cacheKey = key; cacheAt = System.currentTimeMillis(); lastError = ""
            out
        }.getOrElse { lastError = it.message.orEmpty(); cache }
    }
}
