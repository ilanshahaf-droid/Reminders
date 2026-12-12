package com.ilan.reminders

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Data behind the "מסך בית" widget: the same numbers as the home hub page
 * (https://ilanshahaf-droid.github.io/home-hub/). Read-only.
 * "My Budget" uses the app's own sign-in (Sync); "Down to the bone" has its own Google sign-in kept here.
 */
object Hub {
    private const val GH = "https://ilanshahaf-droid.github.io/"
    const val HUB_URL = GH + "home-hub/"
    const val MY_APPS_PAGE = GH + "My-apps/"
    /** Ilan's own Android apps that the hub may open (anything else is refused) */
    val MY_APPS = setOf("com.ilan.contacts", "com.ilan.messages", "com.ilan.vault", "com.ilan.btmanager", "com.ilan.carlauncher", "com.ilan.timeout", "com.ilan.reminders")
    private const val DOWN_URL = "https://btbqngxgxsvbcocxxdhk.supabase.co"
    private const val DOWN_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImJ0YnFuZ3hneHN2YmNvY3h4ZGhrIiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTAwNzAwOTUsImV4cCI6MjEwNTY0NjA5NX0.Lf2BYf77Xtkp6zWyuDx8TF9BM9ceEIAG6IFVw3Viso8"
    private const val REDIRECT = "com.ilan.reminders://auth/hub"
    val APP_URL = mapOf(
        "budget" to GH + "My-budget-new/", "shop" to GH + "House-manager/", "chores" to GH + "Family-work/",
        "hetzi" to GH + "Hetzi-hetzi/", "kupa" to GH + "Ayala-save-money/"
    )

    /** The web apps the widget opens: key, display name, address, names the installed app may have on the phone */
    data class WebApp(val key: String, val name: String, val url: String, val labels: List<String>)
    val WEB_APPS = listOf(
        WebApp("hub", "מסך בית", GH + "home-hub/", listOf("מסך בית")),
        WebApp("budget", "תקציב", GH + "My-budget-new/", listOf("מנהל התקציב", "התקציב")),
        WebApp("shop", "קניות (משק בית)", GH + "House-manager/", listOf("Buy the way", "משק בית", "מה יש במקרר")),
        WebApp("chores", "מטלות הבית", GH + "Family-work/", listOf("מטלות")),
        WebApp("hetzi", "חצי חצי", GH + "Hetzi-hetzi/", listOf("חצי חצי")),
        WebApp("kupa", "הקופה שלנו", GH + "Ayala-save-money/", listOf("הקופה", "דמי כיס")),
        // the rest of the home hub's buttons
        WebApp("memories", "הזכרונות שלנו", GH + "Vacation-album/", listOf("הזכרונות", "אלבום החופשות")),
        WebApp("whereto", "לאן יוצאים", GH + "Where-to-go/", listOf("לאן יוצאים")),
        WebApp("consent", "טופס הסכמה להורים", GH + "My-Forms/consent/", listOf("הסכמה")),
        WebApp("forms", "ממלא טפסים", GH + "My-Forms/", listOf("ממלא טפסים", "טפסים", "משלים החתמות")),
        WebApp("haifa", "מדריך חיפה", GH + "Haifa-guide/", listOf("מדריך חיפה", "Haifa")),
        WebApp("health", "בריאות בפשטות", GH + "Be-Healthy/", listOf("בריאות בפשטות", "בריאות")),
        WebApp("stream", "מה יש לצפות?", GH + "streaming-app/", listOf("מה יש לצפות", "מה לצפות")),
        WebApp("games", "ערב משחקים משפחתי", GH + "Family-games/", listOf("ערב משחקים", "משחקים")),
        WebApp("bone", "עד העצם", GH + "Down-to-the-bone/", listOf("עד העצם")),
        WebApp("hart", "חרטטן!", GH + "Shit-me-not/", listOf("חרטטן")),
        WebApp("kenlo", "כן · לא · אולי", GH + "Ken-lo-ulai/", listOf("כן · לא · אולי", "כן לא אולי")),
        WebApp("couple", "כמה אנחנו מכירים?", GH + "couple-game/", listOf("כמה אנחנו", "מכירים")),
        WebApp("english", "מילון בדרך", GH + "English-learning/", listOf("מילון בדרך", "אנגלית")),
        WebApp("contactsweb", "אנשי הקשר – רשת", GH + "Contacts-web/", listOf("אנשי הקשר – גרסת רשת")),
        WebApp("vaultweb", "הכספת – רשת", GH + "My-vault/", listOf("הכספת שלי – רשת"))
    )
    /** the longest matching address wins (My-Forms/consent/ before My-Forms/) */
    fun webAppFor(url: String) = WEB_APPS.filter { url.startsWith(it.url) }.maxByOrNull { it.url.length }

    data class Launchable(val pkg: String, val label: String)
    /** every app on the phone's home screen / app drawer (installed web apps included) */
    fun launchables(c: Context): List<Launchable> = runCatching {
        val pm = c.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { Launchable(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg }.sortedBy { it.label }
    }.getOrDefault(emptyList())

    /** "" = automatic, "browser" = always the browser, otherwise a package chosen in settings */
    fun choice(c: Context, key: String) = prefs(c).getString("open_$key", "") ?: ""
    fun setChoice(c: Context, key: String, v: String) { prefs(c).edit().putString("open_$key", v).apply(); HubWidget.updateAll(c) }

    /** which installed app opens this web app; null = none found (browser) */
    fun targetPkg(c: Context, app: WebApp): String? {
        val ch = choice(c, app.key)
        if (ch == "browser") return null
        val all = launchables(c)
        if (ch.isNotBlank() && all.any { it.pkg == ch }) return ch
        // 1. an app registered for this address range (Chrome WebAPK)
        runCatching {
            val pm = c.packageManager
            fun handlers(u: String) = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE),
                android.content.pm.PackageManager.MATCH_ALL)
            val browsers = handlers("https://example.com/").map { it.activityInfo.packageName }.toSet()
            handlers(app.url).map { it.activityInfo.packageName }.firstOrNull { it !in browsers && it != c.packageName }
        }.getOrNull()?.let { return it }
        // 2. an installed app with the web app's name (works for Chrome and Samsung Internet installs)
        val norm = { x: String -> x.replace("'", "").replace("׳", "").trim() }
        // most specific name first; an exact name beats a partial one
        for (lb in app.labels) {
            val n = norm(lb)
            all.firstOrNull { norm(it.label).equals(n, ignoreCase = true) && it.pkg != c.packageName }?.let { return it.pkg }
            all.firstOrNull { norm(it.label).contains(n, ignoreCase = true) && it.pkg != c.packageName }?.let { return it.pkg }
        }
        return null
    }

    /** Opens one of Ilan's web apps in its installed app instead of a browser tab; no installed app -> the browser. */
    fun webIntent(c: Context, url: String, name: String? = null): Intent {
        val plain = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // an app this list doesn't know yet: look for it by the name the home hub gave it
        val app = webAppFor(url) ?: name?.takeIf { it.isNotBlank() && url.startsWith(GH) }
            ?.let { WebApp("x_" + Uri.parse(url).pathSegments.firstOrNull(), it, url, listOf(it)) } ?: return plain
        val pkg = runCatching { targetPkg(c, app) }.getOrNull() ?: return plain
        return c.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) ?: plain
    }

    fun prefs(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE)
    fun downSignedIn(c: Context) = !prefs(c).getString("downRefresh", "").isNullOrBlank()
    fun cached(c: Context): JSONObject = runCatching { JSONObject(prefs(c).getString("data", "{}")!!) }.getOrDefault(JSONObject())

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun refreshAsync(c: Context) { val app = c.applicationContext; scope.launch { refresh(app) } }

    private fun b64url(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    /** Google sign-in URL for "Down to the bone" (PKCE). The verifier is kept until the browser comes back. */
    fun downLoginUrl(c: Context): String {
        val p = prefs(c)
        val verifier = p.getString("downVerifier", null) ?: b64url(java.security.SecureRandom().let { r -> ByteArray(48).also { r.nextBytes(it) } })
            .also { p.edit().putString("downVerifier", it).apply() }
        val challenge = b64url(java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        return "$DOWN_URL/auth/v1/authorize?provider=google&redirect_to=" + java.net.URLEncoder.encode(REDIRECT, "UTF-8") +
            "&code_challenge=$challenge&code_challenge_method=s256&prompt=select_account"
    }

    suspend fun finishDown(c: Context, code: String): String = withContext(Dispatchers.IO) {
        val p = prefs(c)
        try {
            val verifier = p.getString("downVerifier", "") ?: ""
            if (verifier.isBlank()) error("בקשת ההתחברות לא נמצאה, נסה שוב")
            val r = http("POST", "$DOWN_URL/auth/v1/token?grant_type=pkce", DOWN_KEY, null,
                JSONObject().put("auth_code", code).put("code_verifier", verifier).toString())
            if (r.first !in 200..299) error("ההתחברות נכשלה (${r.first})")
            val j = JSONObject(r.second)
            p.edit().putString("downRefresh", j.getString("refresh_token")).remove("downVerifier")
                .putString("downAccount", j.optJSONObject("user")?.optString("email") ?: "").apply()
            refresh(c)
            "ok"
        } catch (e: Exception) { "❌ " + (e.message ?: e.javaClass.simpleName) }
    }

    private fun downToken(c: Context): String? {
        val p = prefs(c)
        val refresh = p.getString("downRefresh", "") ?: ""
        if (refresh.isBlank()) return null
        val r = http("POST", "$DOWN_URL/auth/v1/token?grant_type=refresh_token", DOWN_KEY, null, JSONObject().put("refresh_token", refresh).toString())
        if (r.first == 400 || r.first == 401) { p.edit().remove("downRefresh").apply(); return null }
        if (r.first !in 200..299) return null
        val j = JSONObject(r.second)
        j.optString("refresh_token").takeIf { it.isNotBlank() }?.let { p.edit().putString("downRefresh", it).apply() }
        return j.getString("access_token")
    }

    private fun http(method: String, url: String, key: String, token: String?, body: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method; conn.connectTimeout = 15000; conn.readTimeout = 30000
            conn.setRequestProperty("apikey", key)
            conn.setRequestProperty("Authorization", "Bearer " + (token ?: key))
            conn.setRequestProperty("Content-Type", "application/json")
            if (body != null) { conn.doOutput = true; conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally { conn.disconnect() }
    }

    private fun dayStart(plusDays: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0); add(Calendar.DAY_OF_MONTH, plusDays)
    }.timeInMillis

    private fun jwtSub(token: String): String = runCatching {
        JSONObject(String(android.util.Base64.decode(token.split(".")[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING))).optString("sub")
    }.getOrDefault("")

    private fun norm(s: String) = s.trim().replace("-", "–").replace(Regex("\\s+"), " ")

    /** Fetch everything, keep it as JSON in prefs, redraw the widgets. Sections that fail keep their last value. */
    suspend fun refresh(c: Context) = withContext(Dispatchers.IO) { mutex.withLock {
        val out = cached(c)
        val now = System.currentTimeMillis(); val t0 = dayStart(); val t1 = dayStart(1); val t2 = dayStart(2)
        // tasks: straight from the phone's own database
        runCatching {
            // same rule as the app's "היום" filter: overdue one-time reminders + anything due today (lists without alerts excluded)
            val live = AppDb.get(c).dao().active().filter { it.alertMode != "NONE" }
            val over = live.filter { (it.repeat == "NONE" || (it.repeat == "LIST" && it.fired)) && it.triggerAt < now }
            val todayN = live.count { it in over || it.triggerAt < t1 }
            out.put("tasks", JSONObject().put("today", todayN).put("overdue", over.size)
                .put("titles", JSONArray(live.filter { it in over || it.triggerAt < t1 }.sortedBy { it.triggerAt }.take(4).map { it.title })))
        }
        val b = runCatching { Sync.accessToken(c) }.getOrNull()
        if (b != null) {
            val (base, key, tok) = b
            runCatching {
                val r = http("GET", "$base/rest/v1/rem_events?select=title,start_ms,end_ms,all_day,key&end_ms=gte.$t0&start_ms=lt.$t2&order=start_ms&limit=200", key, tok, null)
                if (r.first in 200..299) {
                    val a = JSONArray(r.second); val today = JSONArray(); val tom = JSONArray()
                    for (i in 0 until a.length()) {
                        val e = a.getJSONObject(i)
                        if (e.optString("key") == "__ds" || e.optString("title").isBlank()) continue
                        val s = e.optLong("start_ms"); val en = e.optLong("end_ms"); val all = e.optBoolean("all_day")
                        if (s < t1 && (all || en > now)) today.put(e)
                        if (s >= t1 || (all && en > t1 && s < t2)) tom.put(e)
                    }
                    val useToday = today.length() > 0
                    out.put("sched", JSONObject().put("label", if (useToday) "היום" else "מחר").put("list", if (useToday) today else tom))
                }
            }
            runCatching {
                val r = http("GET", "$base/rest/v1/budget_data?select=data&order=updated_at.desc&limit=1", key, tok, null)
                if (r.first in 200..299) {
                    val st = JSONArray(r.second).optJSONObject(0)?.optJSONObject("data") ?: JSONObject()
                    val cal = Calendar.getInstance()
                    val m = String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
                    val manual = st.optJSONArray("manual") ?: JSONArray(); val spendee = st.optJSONArray("spendee") ?: JSONArray()
                    fun isExp(x: JSONObject) = x.optString("type").lowercase() == "expense"
                    var splitK = false
                    for (i in 0 until manual.length()) { val x = manual.optJSONObject(i) ?: continue
                        if (x.optString("source") == "קיבוץ" && isExp(x) && x.optString("date").take(7) == m) { splitK = true; break } }
                    val ao = st.optJSONObject("amountOverrides") ?: JSONObject()
                    var spent = 0.0
                    fun addRow(x: JSONObject) {
                        if (!isExp(x) || x.optString("date").take(7) != m) return
                        val k = listOf(x.optString("date"), norm(x.optString("type")), String.format(Locale.US, "%.2f", x.optDouble("amount", 0.0)), norm(x.optString("wallet")), norm(x.optString("note"))).joinToString("|")
                        val o = if (ao.has(k)) ao.optDouble(k, Double.NaN) else Double.NaN
                        spent += abs(if (!o.isNaN()) o else x.optDouble("amount", 0.0))
                    }
                    for (i in 0 until spendee.length()) { val x = spendee.optJSONObject(i) ?: continue
                        if (isExp(x) && norm(x.optString("category")) == "הוצאות קיבוץ" && splitK) continue; addRow(x) }
                    for (i in 0 until manual.length()) manual.optJSONObject(i)?.let { addRow(it) }
                    var total = 0.0
                    st.optJSONObject("settings")?.optJSONObject("budgets")?.let { bg -> bg.keys().forEach { total += bg.optDouble(it, 0.0).let { v -> if (v.isNaN()) 0.0 else v } } }
                    out.put("budget", JSONObject().put("spent", spent).put("total", total))
                }
            }
            runCatching {
                // the same row and list Buy the way opens: the household's row if you're in one, else your own main list
                val r = http("GET", "$base/rest/v1/user_data?select=payload,owner_id,household_id&kind=eq.shopping_lists", key, tok, null)
                if (r.first in 200..299) {
                    val a = JSONArray(r.second); val me = jwtSub(tok)
                    val rows = (0 until a.length()).map { a.getJSONObject(it) }
                    val hid = runCatching {
                        val h = http("GET", "$base/rest/v1/household_members?select=household_id&user_id=eq.$me", key, tok, null)
                        if (h.first in 200..299) JSONArray(h.second).optJSONObject(0)?.optString("household_id")?.takeIf { it.isNotBlank() && it != "null" } else null
                    }.getOrNull()
                    fun noHh(x: JSONObject) = x.isNull("household_id") || x.optString("household_id").isBlank()
                    val own = rows.filter { it.optString("owner_id") == me }
                    val row = (if (hid != null) rows.firstOrNull { it.optString("household_id") == hid } else null)
                        ?: own.firstOrNull { noHh(it) && it.optJSONObject("payload")?.has("main") == true }
                        ?: own.firstOrNull { noHh(it) } ?: own.firstOrNull() ?: rows.firstOrNull()
                    val lists = row?.optJSONObject("payload") ?: JSONObject()
                    val main = lists.optJSONObject("main") ?: lists.keys().asSequence().firstOrNull()?.let { lists.optJSONObject(it) } ?: JSONObject()
                    fun strs(k: String) = main.optJSONArray(k)?.let { j -> (0 until j.length()).map { j.optString(it) } } ?: emptyList()
                    val items = strs("items"); val bought = strs("bought").toSet(); val inList = items.toSet()
                    val open = items.filter { it !in bought }
                    // Buy the way's "current round" (its list card shows bought/total of it)
                    val round = LinkedHashSet<String>()
                    val closed = main.optBoolean("roundClosed", false)
                    if (!main.has("round") || (open.isNotEmpty() && closed)) round.addAll(open)
                    else { round.addAll(strs("round").filter { it in inList }); round.addAll(open) }
                    val done = round.count { it in bought }
                    out.put("shop", JSONObject().put("count", open.size).put("total", if (open.isEmpty()) 0 else round.size).put("done", if (open.isEmpty()) 0 else done))
                }
            }
        }
        val dt = runCatching { downToken(c) }.getOrNull()
        if (dt != null) {
            runCatching {
                val r = http("GET", "$DOWN_URL/rest/v1/ch_reports?select=id&status=eq.pending&limit=100", DOWN_KEY, dt, null)
                if (r.first in 200..299) out.put("chores", JSONObject().put("pending", JSONArray(r.second).length()))
            }
            runCatching {
                val r = http("GET", "$DOWN_URL/rest/v1/hetzi_entries?select=type,payer,amount,split&limit=20000", DOWN_KEY, dt, null)
                if (r.first in 200..299) {
                    val a = JSONArray(r.second); var bal = 0.0
                    for (i in 0 until a.length()) {
                        val e = a.getJSONObject(i); val amt = e.optDouble("amount", 0.0); val type = e.optString("type"); val payer = e.optString("payer")
                        val split = if (e.isNull("split")) "" else e.optString("split")
                        val sh = if (type != "transfer" && (split == "a" || split == "b")) (if (split == "a") 1.0 else 0.0) else 0.5
                        when (type) {
                            "expense" -> bal += (if (payer == "a") amt else 0.0) - amt * sh
                            "income" -> bal += amt * sh - (if (payer == "a") amt else 0.0)
                            "transfer" -> bal += if (payer == "a") amt else -amt
                        }
                    }
                    out.put("hetzi", JSONObject().put("bal", bal))
                }
            }
            runCatching {
                val r = http("POST", "$DOWN_URL/rest/v1/rpc/kupa_get", DOWN_KEY, dt, "{}")
                if (r.first in 200..299) {
                    val d = JSONObject(r.second); val tx = d.optJSONArray("tx") ?: JSONArray(); val req = d.optJSONArray("requests") ?: JSONArray()
                    var transfers = 0.0; var sum = 0.0
                    for (i in 0 until tx.length()) { val t = tx.optJSONObject(i) ?: continue; val a = t.optDouble("amount", 0.0)
                        if (t.optString("type") == "transfer") transfers += a else if (t.optString("pot") != "bonus") sum += a }
                    out.put("kupa", JSONObject().put("balance", sum + transfers).put("pending", (0 until req.length()).count { req.optJSONObject(it)?.optString("status") == "pending" }))
                }
            }
        }
        out.put("at", now)
        prefs(c).edit().putString("data", out.toString()).apply()
        HubWidget.updateAll(c)
    } }
}

/** What each widget shows: chosen info cards and app shortcuts (per widget, changeable from the widget's ⚙️). */
object WidgetCfg {
    data class Card(val key: String, val name: String, val icon: Int, val tile: Int, val dot: Int, val color: Int)
    val CARDS = listOf(
        Card("tasks", "משימות להיום", R.drawable.hub_ic_checklist, R.drawable.hub_tile_tasks, R.drawable.hub_dot_tasks, 0xFF4F46E5.toInt()),
        Card("budget", "תקציב החודש", R.drawable.hub_ic_wallet, R.drawable.hub_tile_budget, R.drawable.hub_dot_budget, 0xFF16A34A.toInt()),
        Card("shop", "רשימת קניות", R.drawable.hub_ic_cart, R.drawable.hub_tile_shop, R.drawable.hub_dot_shop, 0xFFF97316.toInt()),
        Card("chores", "מטלות לאישור", R.drawable.hub_ic_bucket, R.drawable.hub_tile_chores, R.drawable.hub_dot_chores, 0xFF0D9488.toInt()),
        Card("hetzi", "חצי חצי", R.drawable.hub_ic_scale, R.drawable.hub_tile_hetzi, R.drawable.hub_dot_hetzi, 0xFFDB2777.toInt()),
        Card("kupa", "הקופה של איילה", R.drawable.hub_ic_pig, R.drawable.hub_tile_kupa, R.drawable.hub_dot_kupa, 0xFFD97706.toInt())
    )
    private const val GH = "https://ilanshahaf-droid.github.io/"
    data class App(val key: String, val name: String, val icon: Int, val color: Int, val url: String? = null, val pkg: String? = null)
    val APPS = listOf(
        App("hub", "מסך בית", R.drawable.hub_ic_home, 0xFF4F46E5.toInt(), GH + "home-hub/"),
        App("myapps", "האפליקציות שלי", R.drawable.hub_ic_grid, 0xFF0EA5E9.toInt(), GH + "My-apps/"),
        App("reminders", "סדר יום", R.drawable.hub_ic_checklist, 0xFF4F46E5.toInt(), pkg = "com.ilan.reminders"),
        App("contacts", "אנשי הקשר", R.drawable.hub_ic_book, 0xFF0284C7.toInt(), GH + "Contacts-web/", "com.ilan.contacts"),
        App("messages", "ההודעות", R.drawable.hub_ic_msg, 0xFF16A34A.toInt(), pkg = "com.ilan.messages"),
        App("vault", "הכספת", R.drawable.hub_ic_lock, 0xFF334155.toInt(), GH + "My-vault/", "com.ilan.vault"),
        App("bt", "הבלוטות׳", R.drawable.hub_ic_bt, 0xFF2563EB.toInt(), pkg = "com.ilan.btmanager"),
        App("car", "מצב נהיגה", R.drawable.hub_ic_car, 0xFFDC2626.toInt(), pkg = "com.ilan.carlauncher"),
        App("timeout", "פסק זמן", R.drawable.hub_ic_moon, 0xFF7C3AED.toInt(), pkg = "com.ilan.timeout"),
        App("budget", "תקציב", R.drawable.hub_ic_wallet, 0xFF16A34A.toInt(), GH + "My-budget-new/"),
        App("shop", "משק בית", R.drawable.hub_ic_cart, 0xFFF97316.toInt(), GH + "House-manager/"),
        App("hetzi", "חצי חצי", R.drawable.hub_ic_scale, 0xFFDB2777.toInt(), GH + "Hetzi-hetzi/"),
        App("kupa", "הקופה", R.drawable.hub_ic_pig, 0xFFD97706.toInt(), GH + "Ayala-save-money/"),
        App("chores", "מטלות", R.drawable.hub_ic_bucket, 0xFF0D9488.toInt(), GH + "Family-work/"),
        App("memories", "הזכרונות", R.drawable.hub_ic_photo, 0xFF9333EA.toInt(), GH + "Vacation-album/"),
        App("whereto", "לאן יוצאים", R.drawable.hub_ic_trees, 0xFF65A30D.toInt(), GH + "Where-to-go/"),
        App("forms", "ממלא טפסים", R.drawable.hub_ic_file, 0xFF2563EB.toInt(), GH + "My-Forms/"),
        App("consent", "הסכמת הורים", R.drawable.hub_ic_sign, 0xFF0891B2.toInt(), GH + "My-Forms/consent/"),
        App("haifa", "מדריך חיפה", R.drawable.hub_ic_pin, 0xFF0891B2.toInt(), GH + "Haifa-guide/"),
        App("health", "בריאות בפשטות", R.drawable.hub_ic_heartbeat, 0xFFE11D48.toInt(), GH + "Be-Healthy/"),
        App("stream", "מה לצפות?", R.drawable.hub_ic_tv, 0xFF475569.toInt(), GH + "streaming-app/"),
        App("games", "משחקים", R.drawable.hub_ic_dice, 0xFF7C3AED.toInt(), GH + "Family-games/"),
        App("bone", "עד העצם", R.drawable.hub_ic_cards, 0xFFB45309.toInt(), GH + "Down-to-the-bone/"),
        App("hart", "חרטטן!", R.drawable.hub_ic_tongue, 0xFFEA580C.toInt(), GH + "Shit-me-not/"),
        App("kenlo", "כן·לא·אולי", R.drawable.hub_ic_heart, 0xFFE11D48.toInt(), GH + "Ken-lo-ulai/"),
        App("couple", "כמה מכירים?", R.drawable.hub_ic_hearts, 0xFFDB2777.toInt(), GH + "couple-game/"),
        App("english", "מילון בדרך", R.drawable.hub_ic_lang, 0xFF0D9488.toInt(), GH + "English-learning/")
    )
    private fun p(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE)

    // ---------- work / home: a widget can show a different set during work hours ----------
    /** day = Calendar.SUNDAY..SATURDAY, from/to = minutes after midnight */
    data class Rule(val day: Int, val from: Int, val to: Int, val label: String)
    val DEFAULT_RULES = listOf(
        Rule(Calendar.MONDAY, 16 * 60, 19 * 60, "ק.ש.ר · מערך הפרחים"),
        Rule(Calendar.WEDNESDAY, 9 * 60, 18 * 60, "מערך הפרחים"),
        Rule(Calendar.THURSDAY, 9 * 60, 14 * 60, "מערך הכפרי"))
    fun rules(c: Context): List<Rule> {
        val v = p(c).getString("work_rules", null) ?: return DEFAULT_RULES
        return v.split(";").mapNotNull { r -> r.split("|").takeIf { it.size == 4 }?.let {
            Rule(it[0].toIntOrNull() ?: return@let null, it[1].toIntOrNull() ?: 0, it[2].toIntOrNull() ?: 0, it[3]) } }
    }
    fun saveRules(c: Context, l: List<Rule>) =
        p(c).edit().putString("work_rules", l.joinToString(";") { "${it.day}|${it.from}|${it.to}|${it.label.replace("|", " ").replace(";", " ")}" }).apply()

    fun ctxOn(c: Context, id: Int) = p(c).getBoolean("w${id}_ctx", false)
    fun anyCtx(c: Context, ids: List<Int>) = ids.any { ctxOn(c, it) }

    private fun mins(cal: Calendar) = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    fun activeRule(c: Context, now: Long = System.currentTimeMillis()): Rule? {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val d = cal.get(Calendar.DAY_OF_WEEK); val m = mins(cal)
        return rules(c).firstOrNull { it.day == d && m >= it.from && m < it.to }
    }
    /** manual choice from the widget: "work" / "home" until the end of the day */
    fun isWork(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        val until = p(c).getLong("ctx_manual_until", 0)
        if (until > now) return p(c).getString("ctx_manual", "") == "work"
        return activeRule(c, now) != null
    }
    fun toggleManual(c: Context) {
        val work = !isWork(c)
        val end = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        // back to what the schedule says = no manual choice needed
        if (work == (activeRule(c) != null)) p(c).edit().remove("ctx_manual").remove("ctx_manual_until").apply()
        else p(c).edit().putString("ctx_manual", if (work) "work" else "home").putLong("ctx_manual_until", end).apply()
    }
    fun manual(c: Context) = p(c).getLong("ctx_manual_until", 0) > System.currentTimeMillis()

    /** next moment the work/home state can change (rule start/end, or midnight) */
    fun nextBoundary(c: Context, now: Long = System.currentTimeMillis()): Long {
        var best = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 5) }.timeInMillis
        for (dd in 0..7) for (r in rules(c)) for (m in listOf(r.from, r.to)) {
            val t = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, dd)
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 5); set(Calendar.MILLISECOND, 0) }
            if (t.get(Calendar.DAY_OF_WEEK) != r.day) continue
            val at = t.timeInMillis + m * 60_000L
            if (at > now + 1000 && at < best) best = at
        }
        return best
    }

    private fun setKey(c: Context, id: Int, base: String) = if (ctxOn(c, id) && isWork(c)) "w${id}_w$base" else "w${id}_$base"
    const val DEF_HOME_APPS = "contacts,messages,forms,memories,myapps"
    const val DEF_WORK_APPS = "forms,consent,contacts,messages,timeout"
    const val DEF_WORK_CARDS = "tasks"

    fun cards(c: Context, id: Int): List<Card> {
        val k = setKey(c, id, "cards")
        val v = p(c).getString(k, null) ?: (if (k.contains("_wcards")) DEF_WORK_CARDS else return CARDS)
        return v.split(",").mapNotNull { key -> CARDS.firstOrNull { it.key == key } }
    }
    fun apps(c: Context, id: Int): List<App> {
        val k = setKey(c, id, "apps")
        val v = p(c).getString(k, null) ?: (if (k.contains("_wapps")) DEF_WORK_APPS else DEF_HOME_APPS)
        return v.split(",").mapNotNull { key -> APPS.firstOrNull { it.key == key } }
    }
    /** for the settings screen: one of the two sets, regardless of the time */
    fun setFor(c: Context, id: Int, work: Boolean): Pair<List<String>, List<String>> {
        val pre = if (work) "w${id}_w" else "w${id}_"
        val cs = p(c).getString(pre + "cards", null) ?: if (work) DEF_WORK_CARDS else CARDS.joinToString(",") { it.key }
        val ap = p(c).getString(pre + "apps", null) ?: if (work) DEF_WORK_APPS else DEF_HOME_APPS
        return cs.split(",").filter { it.isNotBlank() } to ap.split(",").filter { it.isNotBlank() }
    }
    fun save(c: Context, id: Int, cards: List<String>, apps: List<String>) =
        p(c).edit().putString("w${id}_cards", cards.joinToString(",")).putString("w${id}_apps", apps.joinToString(",")).apply()
    fun saveAll(c: Context, id: Int, ctx: Boolean, home: Pair<List<String>, List<String>>, work: Pair<List<String>, List<String>>) =
        p(c).edit().putBoolean("w${id}_ctx", ctx)
            .putString("w${id}_cards", home.first.joinToString(",")).putString("w${id}_apps", home.second.joinToString(","))
            .putString("w${id}_wcards", work.first.joinToString(",")).putString("w${id}_wapps", work.second.joinToString(",")).apply()

    /** open an app shortcut: the installed app, else its web app, else the downloads page */
    fun launch(c: Context, a: App): Intent {
        if (a.pkg == c.packageName) return Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        a.pkg?.let { pk -> c.packageManager.getLaunchIntentForPackage(pk)?.let { return it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) } }
        return Hub.webIntent(c, a.url ?: (GH + "My-apps/"), a.name)
    }
}

/** Three entries in the widget picker (4x3, 4x2, 4x1); all resizable, the layout follows the actual size. */
open class HubWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        ids.forEach { render(c, m, it) }
        Hub.refreshAsync(c)
    }

    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = render(c, m, id)

    override fun onReceive(c: Context, intent: Intent) {
        super.onReceive(c, intent)
        if (intent.action == ACTION_CTX_TOGGLE) { WidgetCfg.toggleManual(c); updateAll(c); return }
        if (intent.action == ACTION_CTX_TICK) { updateAll(c); return }
        if (intent.action == ACTION_REFRESH) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch { try { updateAll(c, spinning = true); Hub.refresh(c) } finally { pending.finish() } }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.ilan.reminders.HUB_REFRESH"
        const val ACTION_CTX_TOGGLE = "com.ilan.reminders.HUB_CTX_TOGGLE"
        const val ACTION_CTX_TICK = "com.ilan.reminders.HUB_CTX_TICK"
        private val nf = NumberFormat.getIntegerInstance(Locale("he", "IL"))
        private fun money(v: Double) = "₪" + nf.format(abs(v).roundToLong())
        private fun hm(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { String.format(Locale.US, "%02d:%02d", it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
        private val KINDS = listOf(HubWidget::class.java, HubWidgetMid::class.java, HubWidgetRow::class.java)
        private const val IMM = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        fun updateAll(c: Context, spinning: Boolean = false) {
            val m = AppWidgetManager.getInstance(c)
            val ids = KINDS.flatMap { k -> m.getAppWidgetIds(ComponentName(c, k)).toList() }
            ids.forEach { render(c, m, it, spinning) }
            scheduleTick(c, WidgetCfg.anyCtx(c, ids))
        }

        /** wakes the widgets when work hours start / end, so they switch by themselves */
        private fun scheduleTick(c: Context, on: Boolean) {
            val am = c.getSystemService(android.app.AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(c, 309, Intent(c, HubWidget::class.java).setAction(ACTION_CTX_TICK), IMM)
            if (!on) { am.cancel(pi); return }
            runCatching { am.set(android.app.AlarmManager.RTC, WidgetCfg.nextBoundary(c), pi) }
        }
        private fun toggleIntent(c: Context) =
            PendingIntent.getBroadcast(c, 310, Intent(c, HubWidget::class.java).setAction(ACTION_CTX_TOGGLE), IMM)
        /** "💼 עבודה · " / "🏠 בית · " shown on widgets that switch by work hours */
        private fun ctxTag(c: Context, id: Int): String {
            if (!WidgetCfg.ctxOn(c, id)) return ""
            return (if (WidgetCfg.isWork(c)) "💼 עבודה" else "🏠 בית") + (if (WidgetCfg.manual(c)) " (ידני)" else "") + " · "
        }
        fun update(c: Context, id: Int) = render(c, AppWidgetManager.getInstance(c), id)
        fun anyPlaced(c: Context): Boolean {
            val m = AppWidgetManager.getInstance(c)
            return KINDS.any { m.getAppWidgetIds(ComponentName(c, it)).isNotEmpty() }
        }

        /** number, small line, colour of the small line, click */
        private data class CardVal(val num: String, val lab: String, val labColor: Int?, val click: PendingIntent)
        private fun cardVal(c: Context, d: JSONObject, k: String, rc: Int): CardVal {
            val warn = 0xFFD97706.toInt(); val bad = 0xFFDC2626.toInt()
            fun web(key: String) = PendingIntent.getActivity(c, rc, Hub.webIntent(c, Hub.APP_URL[key]!!), IMM)
            val x = d.optJSONObject(k)
            return when (k) {
                "tasks" -> {
                    val ov = x?.optInt("overdue") ?: 0
                    val click = PendingIntent.getActivity(c, rc, Intent(c, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("openFilter", if (ov > 0) "overdue" else "today"), IMM)
                    if (x == null) CardVal("—", "משימות היום", null, click)
                    else CardVal(x.optInt("today").toString(), if (ov > 0) "$ov באיחור" else "משימות היום", if (ov > 0) warn else null, click)
                }
                "budget" -> {
                    if (x == null) CardVal("—", "תקציב", null, web(k)) else {
                        val s = x.optDouble("spent"); val t = x.optDouble("total")
                        if (t > 0) { val pc = (s / t * 100).roundToLong(); CardVal(money(s), "$pc% מהתקציב", if (pc > 100) bad else if (pc > 85) warn else null, web(k)) }
                        else CardVal(money(s), "הוצאות החודש", null, web(k))
                    }
                }
                "shop" -> if (x == null) CardVal("—", "קניות", null, web(k)) else {
                    val n = x.optInt("count"); val tot = if (x.has("total")) x.optInt("total") else n
                    CardVal("\u2066" + x.optInt("done") + "/" + tot + "\u2069", if (n > 0) "נשארו $n לקנות" else "הכול נקנה", null, web(k))
                }
                "chores" -> {
                    if (!Hub.downSignedIn(c)) CardVal("—", "צריך להתחבר", warn, PendingIntent.getActivity(c, rc, Intent(Intent.ACTION_VIEW, Uri.parse(Hub.downLoginUrl(c))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMM))
                    else { val p = x?.optInt("pending") ?: 0; CardVal(x?.let { p.toString() } ?: "—", if (p > 0) "מטלות לאישור" else "מטלות · הכול אושר", if (p > 0) warn else null, web(k)) }
                }
                "hetzi" -> {
                    if (!Hub.downSignedIn(c)) CardVal("—", "צריך להתחבר", warn, PendingIntent.getActivity(c, rc, Intent(Intent.ACTION_VIEW, Uri.parse(Hub.downLoginUrl(c))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMM))
                    else { val bal = x?.optDouble("bal") ?: 0.0; CardVal(x?.let { money(bal) } ?: "—", if (abs(bal) < 0.5) "חצי חצי · מאוזן" else if (bal > 0) "קרן חייבת לך" else "אתה חייב לקרן", null, web(k)) }
                }
                else -> {   // kupa
                    if (!Hub.downSignedIn(c)) CardVal("—", "צריך להתחבר", warn, PendingIntent.getActivity(c, rc, Intent(Intent.ACTION_VIEW, Uri.parse(Hub.downLoginUrl(c))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMM))
                    else { val p = x?.optInt("pending") ?: 0; CardVal(x?.let { money(it.optDouble("balance")) } ?: "—", if (p > 0) "בקשה חדשה" else "הקופה של איילה", if (p > 0) warn else null, web(k)) }
                }
            }
        }
        private fun cfgIntent(c: Context, id: Int) = PendingIntent.getActivity(c, 20000 + id, Intent(c, HubWidgetConfigActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK), IMM)
        private fun appIntent(c: Context, a: WidgetCfg.App, rc: Int) = PendingIntent.getActivity(c, rc, WidgetCfg.launch(c, a), IMM)

        /** 4x1: the next event plus the chosen cards (as numbers) and apps (as icons) in one line */
        private fun renderRow(c: Context, m: AppWidgetManager, id: Int, spinning: Boolean) {
            val d = Hub.cached(c)
            val rv = RemoteViews(c.packageName, R.layout.hub_widget_row)
            val w = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300)
            val sched = d.optJSONObject("sched"); val list = sched?.optJSONArray("list") ?: JSONArray()
            val now = System.currentTimeMillis()
            var next: JSONObject? = null
            for (i in 0 until list.length()) { val e = list.getJSONObject(i); if (e.optBoolean("all_day") || e.optLong("end_ms") > now) { next = e; break } }
            val lbl = sched?.optString("label") ?: ""
            if (next != null) {
                rv.setTextViewText(R.id.hubr_evwhen, (if (lbl == "מחר") "מחר · " else "") + (if (next.optBoolean("all_day")) "כל היום" else hm(next.optLong("start_ms"))))
                rv.setTextViewText(R.id.hubr_evtitle, next.optString("title"))
            } else {
                rv.setTextViewText(R.id.hubr_evwhen, if (spinning) "מתעדכן…" else "הלו״ז")
                rv.setTextViewText(R.id.hubr_evtitle, if (sched == null) "פתח את סדר יום" else "אין אירועים " + (if (lbl == "היום") "נוספים היום" else "מחר"))
            }
            rv.setOnClickPendingIntent(R.id.hubr_ev, PendingIntent.getActivity(c, 10000 + id, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), IMM))
            if (WidgetCfg.ctxOn(c, id)) {
                rv.setTextViewText(R.id.hubr_evwhen, (if (WidgetCfg.isWork(c)) "💼 " else "🏠 ") + (next?.let { (if (lbl == "מחר") "מחר · " else "") + (if (it.optBoolean("all_day")) "כל היום" else hm(it.optLong("start_ms"))) } ?: "הלו״ז"))
                rv.setOnClickPendingIntent(R.id.hubr_evwhen, toggleIntent(c))
            }
            rv.setOnClickPendingIntent(R.id.hubr_home, PendingIntent.getActivity(c, 11000 + id, Hub.webIntent(c, Hub.HUB_URL), IMM))
            // slots: chosen cards first, then chosen apps; as many as the width allows
            val slots = listOf(
                listOf(R.id.hubr_s1, R.id.hubr_sb1, R.id.hubr_si1, R.id.hubr_sn1), listOf(R.id.hubr_s2, R.id.hubr_sb2, R.id.hubr_si2, R.id.hubr_sn2),
                listOf(R.id.hubr_s3, R.id.hubr_sb3, R.id.hubr_si3, R.id.hubr_sn3), listOf(R.id.hubr_s4, R.id.hubr_sb4, R.id.hubr_si4, R.id.hubr_sn4),
                listOf(R.id.hubr_s5, R.id.hubr_sb5, R.id.hubr_si5, R.id.hubr_sn5), listOf(R.id.hubr_s6, R.id.hubr_sb6, R.id.hubr_si6, R.id.hubr_sn6))
            val fit = ((w - 110) / 50).coerceIn(1, slots.size)
            val items = WidgetCfg.cards(c, id).map { it as Any } + WidgetCfg.apps(c, id)
            slots.forEachIndexed { i, (box, bg, ic, tx) ->
                val it0 = if (i < fit) items.getOrNull(i) else null
                rv.setViewVisibility(box, if (it0 != null) View.VISIBLE else View.GONE)
                when (it0) {
                    is WidgetCfg.Card -> {
                        val v = cardVal(c, d, it0.key, 12000 + id * 10 + i)
                        rv.setInt(bg, "setColorFilter", it0.color); rv.setImageViewResource(ic, it0.icon)
                        rv.setTextViewText(tx, v.num); rv.setTextColor(tx, v.labColor ?: c.getColor(R.color.widget_text))
                        rv.setOnClickPendingIntent(box, v.click)
                    }
                    is WidgetCfg.App -> {
                        rv.setInt(bg, "setColorFilter", it0.color); rv.setImageViewResource(ic, it0.icon)
                        rv.setTextViewText(tx, it0.name); rv.setTextColor(tx, c.getColor(R.color.widget_sub))
                        rv.setOnClickPendingIntent(box, appIntent(c, it0, 12000 + id * 10 + i))
                    }
                }
            }
            m.updateAppWidget(id, rv)
        }

        private fun render(c: Context, m: AppWidgetManager, id: Int, spinning: Boolean = false) {
            val o = m.getAppWidgetOptions(id)
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 250)
            if (h < 105) { renderRow(c, m, id, spinning); return }
            val d = Hub.cached(c)
            val rv = RemoteViews(c.packageName, R.layout.hub_widget)
            val openApp = PendingIntent.getActivity(c, 13000 + id, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), IMM)
            val cards = WidgetCfg.cards(c, id); val apps = WidgetCfg.apps(c, id)

            // what fits: first card row, apps, second card row, then events
            var avail = h - 16 - 52
            val row1 = cards.isNotEmpty() && avail >= 78; if (row1) avail -= 84
            val appsRow = apps.isNotEmpty() && avail >= 58; if (appsRow) avail -= 62
            val row2 = cards.size > 3 && avail >= 78; if (row2) avail -= 84
            val evSlots = if (avail >= 52) ((avail - 20) / 34).coerceIn(0, 3) else 0

            // header
            val dateTxt = java.text.SimpleDateFormat("EEEE, d בMMMM", Locale("he", "IL")).format(Calendar.getInstance().time)
            val at = d.optLong("at", 0)
            val tag = ctxTag(c, id)
            rv.setTextViewText(R.id.hub_sub, tag + if (spinning) "$dateTxt · מתעדכן…" else if (at > 0) "$dateTxt · עודכן ${hm(at)}" else dateTxt)
            val hubOpen = PendingIntent.getActivity(c, 14000 + id, Hub.webIntent(c, Hub.HUB_URL), IMM)
            rv.setOnClickPendingIntent(R.id.hub_header, hubOpen)
            rv.setOnClickPendingIntent(R.id.hub_home, hubOpen)
            rv.setOnClickPendingIntent(R.id.hub_cfg, cfgIntent(c, id))
            // tap on "💼 עבודה / 🏠 בית" switches by hand until midnight
            if (tag.isNotEmpty()) rv.setOnClickPendingIntent(R.id.hub_sub, toggleIntent(c))
            rv.setOnClickPendingIntent(R.id.hub_refresh, PendingIntent.getBroadcast(c, 302, Intent(c, HubWidget::class.java).setAction(ACTION_REFRESH), IMM))

            // events
            val sched = d.optJSONObject("sched"); val list = sched?.optJSONArray("list") ?: JSONArray()
            val evIds = listOf(Triple(R.id.hub_ev1, R.id.hub_evt1, R.id.hub_evh1), Triple(R.id.hub_ev2, R.id.hub_evt2, R.id.hub_evh2), Triple(R.id.hub_ev3, R.id.hub_evt3, R.id.hub_evh3))
            rv.setViewVisibility(R.id.hub_events, if (evSlots > 0 && sched != null) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.hub_evlabel, if (list.length() == 0) "אין אירועים " + (if (sched?.optString("label") == "היום") "נוספים היום" else "מחר") else "הלו״ז · " + (sched?.optString("label") ?: ""))
            evIds.forEachIndexed { i, (row, t, hh) ->
                val e = if (i < evSlots) list.optJSONObject(i) else null
                rv.setViewVisibility(row, if (e != null) View.VISIBLE else View.GONE)
                if (e != null) {
                    rv.setTextViewText(t, e.optString("title"))
                    rv.setTextViewText(hh, if (e.optBoolean("all_day")) "כל היום" else hm(e.optLong("start_ms")) + "–" + hm(e.optLong("end_ms")))
                    rv.setOnClickPendingIntent(row, openApp)
                }
            }

            // cards
            val cardIds = listOf(
                listOf(R.id.hub_c1, R.id.hub_cd1, R.id.hub_ci1, R.id.hub_cn1, R.id.hub_cl1), listOf(R.id.hub_c2, R.id.hub_cd2, R.id.hub_ci2, R.id.hub_cn2, R.id.hub_cl2),
                listOf(R.id.hub_c3, R.id.hub_cd3, R.id.hub_ci3, R.id.hub_cn3, R.id.hub_cl3), listOf(R.id.hub_c4, R.id.hub_cd4, R.id.hub_ci4, R.id.hub_cn4, R.id.hub_cl4),
                listOf(R.id.hub_c5, R.id.hub_cd5, R.id.hub_ci5, R.id.hub_cn5, R.id.hub_cl5), listOf(R.id.hub_c6, R.id.hub_cd6, R.id.hub_ci6, R.id.hub_cn6, R.id.hub_cl6))
            cardIds.forEachIndexed { i, ids ->
                val (box, dot, ic, num, lab) = ids
                val cd = cards.getOrNull(i)
                val shown = cd != null && ((i < 3 && row1) || (i >= 3 && row2))
                rv.setViewVisibility(box, if (shown) View.VISIBLE else View.INVISIBLE)
                if (cd != null && shown) {
                    val v = cardVal(c, d, cd.key, 15000 + id * 10 + i)
                    rv.setInt(box, "setBackgroundResource", cd.tile); rv.setInt(dot, "setBackgroundResource", cd.dot); rv.setImageViewResource(ic, cd.icon)
                    rv.setTextViewText(num, v.num); rv.setTextViewText(lab, v.lab)
                    rv.setTextColor(lab, v.labColor ?: c.getColor(R.color.widget_sub))
                    rv.setOnClickPendingIntent(box, v.click)
                }
            }
            rv.setViewVisibility(R.id.hub_row1, if (row1) View.VISIBLE else View.GONE)
            rv.setViewVisibility(R.id.hub_row2, if (row2) View.VISIBLE else View.GONE)

            // app shortcuts
            val appIds = listOf(
                listOf(R.id.hub_a1, R.id.hub_ab1, R.id.hub_ai1, R.id.hub_al1), listOf(R.id.hub_a2, R.id.hub_ab2, R.id.hub_ai2, R.id.hub_al2),
                listOf(R.id.hub_a3, R.id.hub_ab3, R.id.hub_ai3, R.id.hub_al3), listOf(R.id.hub_a4, R.id.hub_ab4, R.id.hub_ai4, R.id.hub_al4),
                listOf(R.id.hub_a5, R.id.hub_ab5, R.id.hub_ai5, R.id.hub_al5))
            rv.setViewVisibility(R.id.hub_apps, if (appsRow) View.VISIBLE else View.GONE)
            appIds.forEachIndexed { i, (box, bg, ic, lab) ->
                val a = apps.getOrNull(i)
                rv.setViewVisibility(box, if (a != null) View.VISIBLE else View.INVISIBLE)
                if (a != null) {
                    rv.setInt(bg, "setColorFilter", a.color); rv.setImageViewResource(ic, a.icon); rv.setTextViewText(lab, a.name)
                    rv.setOnClickPendingIntent(box, appIntent(c, a, 16000 + id * 10 + i))
                }
            }

            val downOn = Hub.downSignedIn(c)
            val needsDown = cards.any { it.key in setOf("chores", "hetzi", "kupa") }
            rv.setViewVisibility(R.id.hub_login, if (!downOn && needsDown && avail >= 30 && evSlots == 0) View.VISIBLE else View.GONE)
            if (!downOn) rv.setOnClickPendingIntent(R.id.hub_login, PendingIntent.getActivity(c, 308, Intent(Intent.ACTION_VIEW, Uri.parse(Hub.downLoginUrl(c))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMM))
            m.updateAppWidget(id, rv)
        }
    }
}

class HubWidgetMid : HubWidget()
class HubWidgetRow : HubWidget()
