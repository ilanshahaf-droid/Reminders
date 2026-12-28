package com.ilan.reminders

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Meeting offers ("הצעות פגישה"): times offered to someone over WhatsApp are held in Google Calendar as tentative events
 * ("⏳ בהמתנה – name") until the person confirms one. Everything about an offer lives in the events themselves
 * (a marker line in the description), so the holds sync to every device and to the web through Google Calendar.
 */
data class OfferSlot(val evId: Long, val begin: Long, val end: Long)
data class Offer(val id: String, val name: String, val phone: String, val expiry: Long, val calId: Long, val slots: List<OfferSlot>, val title: String = "") {
    fun expired(now: Long = System.currentTimeMillis()) = expiry in 1..now
}

object Offers {
    const val PREFIX = "⏳ בהמתנה – "
    private val RX = Regex("""\[offer:([A-Za-z0-9]+)\|([^|\]]*)\|([^|\]]*)\|(\d+)(?:\|([^|\]]*))?]""")
    private const val CH = "offers"
    private const val DESC_HEAD = "הצעת פגישה שנשלחה בוואטסאפ – ממתינה לאישור (סדר יום)"

    const val DEF_TEMPLATE = "שלום {שם},\nאני פנוי לפגישה באחד המועדים הבאים:\n{מועדים}\nאשמח שתבחר/י מועד אחד{תוקף}.\nתודה, אילן"
    const val DEF_TITLE = "פגישה – {שם}"

    private fun p(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    fun template(c: Context) = p(c).getString("offerTpl", null)?.takeIf { it.isNotBlank() } ?: DEF_TEMPLATE
    fun setTemplate(c: Context, t: String) = p(c).edit().putString("offerTpl", t).apply()
    fun titleTemplate(c: Context) = p(c).getString("offerTitleTpl", null)?.takeIf { it.isNotBlank() } ?: DEF_TITLE
    fun setTitleTemplate(c: Context, t: String) = p(c).edit().putString("offerTitleTpl", t).apply()
    fun winFrom(c: Context) = p(c).getInt("offerFrom", 8 * 60)
    fun winTo(c: Context) = p(c).getInt("offerTo", 16 * 60)
    fun setWin(c: Context, from: Int, to: Int) = p(c).edit().putInt("offerFrom", from).putInt("offerTo", to).apply()
    fun dur(c: Context) = p(c).getInt("offerDur", 60)
    fun setDur(c: Context, m: Int) = p(c).edit().putInt("offerDur", m).apply()
    fun cal(c: Context) = p(c).getLong("offerCal", -1L)
    fun setCal(c: Context, id: Long) = p(c).edit().putLong("offerCal", id).apply()

    fun isHold(title: String) = title.startsWith("⏳ בהמתנה")
    private fun clean(s: String) = s.replace("|", " ").replace("]", " ").replace("[", " ").trim()

    // ---------------- text ----------------
    private val DAY_SHORT = listOf("א׳", "ב׳", "ג׳", "ד׳", "ה׳", "ו׳", "ש׳")
    private fun hm(m: Long) = Instant.ofEpochMilli(m).atZone(ZoneId.systemDefault()).let { "%02d:%02d".format(it.hour, it.minute) }
    fun dayText(ms: Long): String {
        val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val today = LocalDate.now()
        val d = z.toLocalDate()
        val rel = when (d) { today -> "היום, "; today.plusDays(1) -> "מחר, "; else -> "" }
        return "${rel}יום ${DAY_SHORT[z.dayOfWeek.value % 7]} %d/%d".format(d.dayOfMonth, d.monthValue)
    }
    fun slotText(b: Long, e: Long) = "${dayText(b)} · ${hm(b)}–${hm(e)}"
    fun expiryText(ms: Long) = "${dayText(ms)} בשעה ${hm(ms)}"

    fun buildMessage(tpl: String, name: String, slots: List<Pair<Long, Long>>, expiry: Long): String {
        val list = slots.sortedBy { it.first }.joinToString("\n") { "• " + slotText(it.first, it.second) }
        var s = tpl.replace("{מועדים}", list).replace("{תוקף}", if (expiry > 0) " עד ${expiryText(expiry)}" else "")
        s = if (name.isBlank()) s.replace(" {שם}", "").replace("{שם}", "") else s.replace("{שם}", name.trim())
        return s
    }
    fun eventTitle(c: Context, name: String) = titleTemplate(c).replace("{שם}", name.trim()).trim()

    // ---------------- reading ----------------
    /** all open offers (their holds start no earlier than yesterday), newest expiry last */
    fun load(c: Context): List<Offer> = runCatching {
        val rows = ArrayList<Triple<String, Long, Array<String>>>()   // offer id, calId, [name, phone, expiry]
        val slots = HashMap<String, MutableList<OfferSlot>>()
        val from = System.currentTimeMillis() - 86_400_000L
        c.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.DESCRIPTION),
            "${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.DTSTART}>=?",
            arrayOf("%[offer:%", from.toString()), CalendarContract.Events.DTSTART + " ASC"
        )?.use { q ->
            while (q.moveToNext()) {
                val m = RX.find(q.getString(4).orEmpty()) ?: continue
                val id = m.groupValues[1]
                if (slots[id] == null) rows.add(Triple(id, q.getLong(1), arrayOf(m.groupValues[2], m.groupValues[3], m.groupValues[4], m.groupValues[5])))
                slots.getOrPut(id) { ArrayList() }.add(OfferSlot(q.getLong(0), q.getLong(2), q.getLong(3)))
            }
        }
        rows.map { (id, cal, a) -> Offer(id, a[0].ifBlank { a[3].ifBlank { "ללא שם" } }, a[1], a[2].toLongOrNull() ?: 0L, cal, slots[id].orEmpty(), a[3]) }
            .sortedBy { it.slots.minOf { s -> s.begin } }
    }.getOrDefault(emptyList())

    /** what already sits at [b, e): other offers' holds ("מוצעת ל…") and ordinary events */
    fun conflicts(c: Context, b: Long, e: Long, calIds: Set<Long>, offers: List<Offer>, exceptOffer: String? = null): List<String> {
        val out = ArrayList<String>()
        offers.filter { it.id != exceptOffer }.forEach { o -> if (o.slots.any { it.begin < e && b < it.end }) out += "מוצעת ל${o.name}" }
        val holdIds = offers.flatMap { o -> o.slots.map { it.evId } }.toSet()
        CalRepo.events(c, b - 86_400_000L, e + 86_400_000L, calIds)
            .filter { !it.allDay && it.begin < e && b < it.end && it.id !in holdIds && !isHold(it.title) }
            .forEach { out += it.title }
        return out
    }

    // ---------------- writing ----------------
    private fun desc(id: String, name: String, phone: String, expiry: Long, title: String = "") =
        "$DESC_HEAD\n" + (if (expiry > 0) "בתוקף עד ${expiryText(expiry)}\n" else "") + "[offer:$id|${clean(name)}|${clean(phone)}|$expiry" + (if (title.isNotBlank()) "|" + clean(title) else "") + "]"

    /** creates the holds; returns the offer id, or null when nothing could be written */
    fun create(c: Context, name: String, phone: String, calId: Long, slots: List<Pair<Long, Long>>, expiry: Long, title: String = ""): String? {
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        var made = 0
        slots.sortedBy { it.first }.forEach { (b, e) ->
            val v = ContentValues()
            v.put(CalendarContract.Events.CALENDAR_ID, calId)
            v.put(CalendarContract.Events.TITLE, PREFIX + listOf(name.trim(), title.trim()).filter { it.isNotEmpty() }.joinToString(" · "))
            v.put(CalendarContract.Events.DESCRIPTION, desc(id, name, phone, expiry, title))
            v.put(CalendarContract.Events.DTSTART, b)
            v.put(CalendarContract.Events.DTEND, e)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            v.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_TENTATIVE)
            v.put(CalendarContract.Events.HAS_ALARM, 0)
            if (runCatching { c.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) }.getOrNull() != null) made++
        }
        if (made == 0) return null
        schedule(c, id, expiry)
        return id
    }

    private fun del(c: Context, evId: Long) = runCatching {
        c.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, evId), null, null)
    }

    /** the person picked [slot]: it becomes a real meeting, the other held times are freed */
    fun confirm(c: Context, o: Offer, slot: OfferSlot, title: String): Boolean {
        val v = ContentValues()
        v.put(CalendarContract.Events.TITLE, title.ifBlank { eventTitle(c, o.name) })
        v.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_BUSY)
        v.put(CalendarContract.Events.DESCRIPTION, if (o.phone.isNotBlank()) "טלפון: ${o.phone}" else "")
        val rem = DS.defRem(c)
        v.put(CalendarContract.Events.HAS_ALARM, if (rem >= 0) 1 else 0)
        val ok = runCatching {
            c.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, slot.evId), v, null, null) > 0
        }.getOrDefault(false)
        if (!ok) return false
        if (rem >= 0) runCatching {
            val r = ContentValues()
            r.put(CalendarContract.Reminders.EVENT_ID, slot.evId); r.put(CalendarContract.Reminders.MINUTES, rem)
            r.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            c.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, r)
        }
        o.slots.filter { it.evId != slot.evId }.forEach { del(c, it.evId) }
        done(c, o.id)
        googleSettle(c, o.id, keepBegin = slot.begin, title = v.getAsString(CalendarContract.Events.TITLE), desc = v.getAsString(CalendarContract.Events.DESCRIPTION).orEmpty())
        return true
    }

    /** edit an open offer: details, expiry and the held times (moved, removed or added). [slots]: evId (-1 = new hold), begin, end */
    fun applyEdit(c: Context, o: Offer, name: String, phone: String, title: String, expiry: Long, slots: List<Triple<Long, Long, Long>>): Boolean {
        if (slots.isEmpty()) return false
        val ttl = PREFIX + listOf(name.trim(), title.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
        val d = desc(o.id, name, phone, expiry, title)
        val keep = slots.map { it.first }.toSet()
        o.slots.filter { it.evId !in keep }.forEach { del(c, it.evId) }
        var ok = true
        slots.sortedBy { it.second }.forEach { (ev, b, e) ->
            val v = ContentValues()
            v.put(CalendarContract.Events.TITLE, ttl)
            v.put(CalendarContract.Events.DESCRIPTION, d)
            v.put(CalendarContract.Events.DTSTART, b)
            v.put(CalendarContract.Events.DTEND, e)
            if (ev > 0) {
                if (!runCatching { c.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev), v, null, null) > 0 }.getOrDefault(false)) ok = false
            } else {
                v.put(CalendarContract.Events.CALENDAR_ID, o.calId)
                v.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                v.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_TENTATIVE)
                v.put(CalendarContract.Events.HAS_ALARM, 0)
                if (runCatching { c.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) }.getOrNull() == null) ok = false
            }
        }
        if (expiry != o.expiry) runCatching { schedule(c, o.id, expiry) }
        return ok
    }

    fun release(c: Context, o: Offer) { o.slots.forEach { del(c, it.evId) }; done(c, o.id); googleSettle(c, o.id) }
    fun releaseSlot(c: Context, o: Offer, s: OfferSlot) { del(c, s.evId); if (o.slots.size <= 1) done(c, o.id); googleSettle(c, o.id, onlyBegin = s.begin) }

    /** the phone's calendar sync can take long to reach Google, which keeps showing the old holds: apply the same change in Google directly */
    private fun googleSettle(c: Context, id: String, keepBegin: Long? = null, onlyBegin: Long? = null, title: String = "", desc: String = "") {
        val app = c.applicationContext
        Thread { runCatching { GoogleCal.settleOffer(app, id, keepBegin, onlyBegin, title, desc) } }.start()
    }

    /** moves the expiry [hours] from now (or from the old expiry if that is still ahead) */
    fun extend(c: Context, o: Offer, hours: Int) {
        val base = maxOf(System.currentTimeMillis(), o.expiry)
        val ex = base + hours * 3_600_000L
        o.slots.forEach { s ->
            runCatching {
                val v = ContentValues(); v.put(CalendarContract.Events.DESCRIPTION, desc(o.id, o.name, o.phone, ex, o.title))
                c.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, s.evId), v, null, null)
            }
        }
        unmark(c, o.id)
        schedule(c, o.id, ex)
    }

    private fun done(c: Context, id: String) {
        unlink(c, id)
        runCatching { WorkManager.getInstance(c).cancelUniqueWork("offer_$id") }
        runCatching { c.getSystemService(NotificationManager::class.java).cancel(nid(id)) }
        unmark(c, id)
    }

    // ---------------- link: the recipient picks a time on a web page ----------------
    const val LINK_BASE = "https://ilanshahaf-droid.github.io/Reminders-web/offer.html?t="
    const val DEF_LINK_TEMPLATE = "שלום {שם},\nאני פנוי לפגישה באחד המועדים שבקישור. אפשר לבחור מועד שנוח לך (או לסמן שאף מועד לא מתאים):\n{קישור}\nתודה, אילן"
    var linkError = ""
    fun linkTemplate(c: Context) = p(c).getString("offerLinkTpl", null)?.takeIf { it.isNotBlank() } ?: DEF_LINK_TEMPLATE
    fun autoConfirm(c: Context) = p(c).getBoolean("offerAuto", true)
    fun setAutoConfirm(c: Context, b: Boolean) = p(c).edit().putBoolean("offerAuto", b).apply()
    private fun links(c: Context): Map<String, String> = p(c).getStringSet("offerLinks", emptySet())!!
        .mapNotNull { e -> e.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    private fun saveLinks(c: Context, m: Map<String, String>) = p(c).edit().putStringSet("offerLinks", m.map { it.key + "=" + it.value }.toSet()).apply()
    private fun restHeaders(key: String, tok: String) = mapOf("apikey" to key, "Authorization" to "Bearer $tok", "Content-Type" to "application/json", "Prefer" to "return=minimal")

    /** stores the offer on the server and returns the personal link for the recipient (null if that failed, see [linkError]) */
    suspend fun createLink(c: Context, id: String, name: String, title: String, slots: List<Pair<Long, Long>>, expiry: Long): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val (base, key, tok) = Sync.accessToken(c) ?: run { linkError = "אין חיבור לחשבון הסנכרון"; return@runCatching null }
                val chars = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
                val rnd = java.security.SecureRandom()
                val token = (1..24).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
                val arr = org.json.JSONArray(); slots.sortedBy { it.first }.forEach { arr.put(org.json.JSONObject().put("b", it.first).put("e", it.second)) }
                val body = org.json.JSONObject().put("token", token).put("offer_id", id).put("name", name).put("title", title).put("slots", arr).put("expiry", expiry)
                val r = Sync.http("POST", "$base/rest/v1/offer_links", restHeaders(key, tok), body.toString())
                if (r.first !in 200..299) { linkError = "השרת סירב (${r.first}) " + r.second.take(100); return@runCatching null }
                saveLinks(c, links(c) + (id to token))
                LINK_BASE + token
            }.getOrElse { linkError = it.message.orEmpty(); null }
        }

    /** the link stops working as soon as the offer is settled */
    private fun unlink(c: Context, id: String) {
        val tok = links(c)[id] ?: return
        saveLinks(c, links(c) - id)
        val app = c.applicationContext
        Thread { runCatching {
            val (base, key, t) = kotlinx.coroutines.runBlocking { Sync.accessToken(app) } ?: return@runCatching
            Sync.http("DELETE", "$base/rest/v1/offer_links?token=eq.$tok", restHeaders(key, t), null)
        } }.start()
    }

    /** answers given on the web page: a chosen time confirms the meeting (or asks first, by the setting); "none" releases the holds */
    suspend fun pollLinks(c: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val m = links(c); if (m.isEmpty()) return@runCatching
            val (base, key, tok) = Sync.accessToken(c) ?: return@runCatching
            val r = Sync.http("GET", "$base/rest/v1/offer_links?select=token,offer_id,choice,note&choice=not.is.null", restHeaders(key, tok), null)
            if (r.first !in 200..299) return@runCatching
            val rows = org.json.JSONArray(r.second)
            val offers = load(c)
            val seen = p(c).getStringSet("offerLinkSeen", emptySet())!!.toMutableSet()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.getString("offer_id"); if (id !in m || id in seen) continue
                val o = offers.firstOrNull { it.id == id }
                if (o == null) { unlink(c, id); continue }
                val choice = row.getString("choice"); val note = row.optString("note")
                val extra = if (note.isNotBlank()) "\nהערה: $note" else ""
                if (choice == "none") {
                    release(c, o)
                    notifyLink(c, o, "${o.name}: אף מועד לא מתאים", "השעות שנחסמו שוחררו.$extra", false)
                    continue
                }
                val slot = o.slots.firstOrNull { it.begin.toString() == choice } ?: run { unlink(c, id); null } ?: continue
                if (autoConfirm(c)) {
                    if (confirm(c, o, slot, o.title.ifBlank { eventTitle(c, o.name) }))
                        notifyLink(c, o, "✅ הפגישה עם ${o.name} נקבעה", slotText(slot.begin, slot.end) + extra, false)
                } else {
                    seen.add(id); p(c).edit().putStringSet("offerLinkSeen", seen).putString("offerChoice_$id", choice).apply()
                    notifyLink(c, o, "${o.name} בחר/ה מועד", slotText(slot.begin, slot.end) + "\nלאשר סופית ביומן?" + extra, true)
                }
            }
        }
    }

    private fun notifyLink(c: Context, o: Offer, title: String, text: String, ask: Boolean) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(NotificationChannel(CH, "הצעות פגישה", NotificationManager.IMPORTANCE_HIGH))
        val n = nid(o.id)
        fun act(a: String, rc: Int) = PendingIntent.getBroadcast(c, n * 4 + rc, Intent(c, OfferActionReceiver::class.java).setAction(a).putExtra("offer", o.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(c, n, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("openOffers", o.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(c, CH).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
        if (ask) { b.addAction(0, "אישור הפגישה", act("confirm", 1)); b.addAction(0, "שחרור השעות", act("release", 2)) }
        runCatching { nm.notify(n, b.build()) }
    }

    // ---------------- WhatsApp ----------------
    /** Israeli numbers: 05x… -> 9725x…; other digits kept as they are */
    fun waNumber(phone: String): String {
        val d = phone.filter { it.isDigit() }
        return when {
            d.isEmpty() -> ""
            d.startsWith("00") -> d.drop(2)
            d.startsWith("0") -> "972" + d.drop(1)
            else -> d
        }
    }

    fun sendWhatsApp(c: Context, phone: String, text: String) {
        val n = waNumber(phone)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        if (n.isNotEmpty()) {
            val uri = Uri.parse("https://wa.me/$n?text=" + URLEncoder.encode(text, "UTF-8").replace("+", "%20"))
            for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b", null)) {
                val ok = runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, uri).apply { if (pkg != null) setPackage(pkg); addFlags(flags) }) }.isSuccess
                if (ok) return
            }
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            if (runCatching { c.startActivity(Intent(send).setPackage(pkg).addFlags(flags)) }.isSuccess) return
        }
        runCatching { c.startActivity(Intent.createChooser(send, "שליחת ההצעה").addFlags(flags)) }
    }

    // ---------------- reply matching ----------------
    private val DAY_WORDS = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")
    /** the held times a pasted WhatsApp reply most likely picks (by time of day, narrowed by day name / date when given) */
    fun match(text: String, offers: List<Offer>): List<Pair<Offer, OfferSlot>> {
        val t = text.replace('.', ':')
        val times = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?!\d)""").findAll(t).map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }.toSet()
        val bare = Regex("""(?:ב-?|בשעה\s*)(1[0-9]|2[0-3]|[7-9])(?![\d:/])""").findAll(t).map { it.groupValues[1].toInt() * 60 }.toSet()
        val dates = Regex("""(?<!\d)(\d{1,2})/(\d{1,2})""").findAll(t).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toSet()
        val days = DAY_WORDS.indices.filter { i -> Regex("""(?<![א-ת])(?:יום\s*)?""" + DAY_WORDS[i] + """(?![א-ת])""").containsMatchIn(t) }.toSet()
        val all = offers.flatMap { o -> o.slots.map { o to it } }
        fun info(s: OfferSlot) = Instant.ofEpochMilli(s.begin).atZone(ZoneId.systemDefault())
        var hits = all.filter { (_, s) -> val z = info(s); val m = z.hour * 60 + z.minute; m in times || (times.isEmpty() && m in bare) }
        if (hits.isEmpty() && (days.isNotEmpty() || dates.isNotEmpty())) hits = all
        if (days.isNotEmpty()) hits.filter { (_, s) -> info(s).dayOfWeek.value % 7 in days }.takeIf { it.isNotEmpty() }?.let { hits = it }
        if (dates.isNotEmpty()) hits.filter { (_, s) -> val z = info(s); (z.dayOfMonth to z.monthValue) in dates }.takeIf { it.isNotEmpty() }?.let { hits = it }
        return if (hits.size == all.size && all.size > 1) emptyList() else hits
    }

    // ---------------- expiry ----------------
    private fun nid(id: String) = 7300 + (id.hashCode() and 0xFFF)
    private fun marked(c: Context) = p(c).getStringSet("offerNotified", emptySet())!!
    private fun unmark(c: Context, id: String) = p(c).edit().putStringSet("offerNotified", marked(c) - id).apply()

    fun schedule(c: Context, id: String, expiry: Long) {
        if (expiry <= 0) return
        val delay = maxOf(0L, expiry - System.currentTimeMillis())
        runCatching {
            WorkManager.getInstance(c).enqueueUniqueWork("offer_$id", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<OfferWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
        }
    }

    /** notification for every offer whose time ran out (once per offer) */
    fun checkExpired(c: Context) {
        val now = System.currentTimeMillis()
        val seen = marked(c)
        val due = load(c).filter { it.expired(now) && it.id !in seen }
        if (due.isEmpty()) return
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "הצעות פגישה", NotificationManager.IMPORTANCE_HIGH))
        due.forEach { o ->
            val n = nid(o.id)
            fun act(a: String, rc: Int) = PendingIntent.getBroadcast(c, n * 4 + rc,
                Intent(c, OfferActionReceiver::class.java).setAction(a).putExtra("offer", o.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val open = PendingIntent.getActivity(c, n, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("openOffers", o.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val body = o.slots.joinToString("\n") { "• " + slotText(it.begin, it.end) }
            val nt = NotificationCompat.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⏳ ${o.name} לא אישר/ה את המועד")
                .setContentText("תוקף ההצעה פג. לשחרר את השעות או להאריך?")
                .setStyle(NotificationCompat.BigTextStyle().bigText("תוקף ההצעה פג. השעות עדיין חסומות:\n$body"))
                .setContentIntent(open).setAutoCancel(true)
                .addAction(0, "שחרור השעות", act("release", 1))
                .addAction(0, "הארכה ביום", act("extend", 2))
                .build()
            runCatching { nm.notify(n, nt) }
        }
        p(c).edit().putStringSet("offerNotified", seen + due.map { it.id }).apply()
    }

    fun handle(c: Context, action: String, id: String) {
        val o = load(c).firstOrNull { it.id == id } ?: return
        when (action) {
            "release" -> release(c, o)
            "extend" -> extend(c, o, 24)
            "confirm" -> {
                val ch = p(c).getString("offerChoice_$id", null)
                o.slots.firstOrNull { it.begin.toString() == ch }?.let { confirm(c, o, it, o.title.ifBlank { eventTitle(c, o.name) }) }
            }
        }
        runCatching { c.getSystemService(NotificationManager::class.java).cancel(nid(id)) }
    }
}

class OfferWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result { runCatching { Offers.checkExpired(applicationContext) }; return Result.success() }
}

class OfferActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("offer") ?: return
        val action = i.action ?: return
        val app = c.applicationContext
        val pending = goAsync()
        Thread { try { Offers.handle(app, action, id) } finally { pending.finish() } }.start()
    }
}
