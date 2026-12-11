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
                val r = http("GET", "$base/rest/v1/user_data?select=payload,owner_id&kind=eq.shopping_lists", key, tok, null)
                if (r.first in 200..299) {
                    val a = JSONArray(r.second); val me = jwtSub(tok)
                    var row: JSONObject? = null
                    for (i in 0 until a.length()) if (a.getJSONObject(i).optString("owner_id") == me) row = a.getJSONObject(i)
                    if (row == null && a.length() > 0) row = a.getJSONObject(0)
                    val lists = row?.optJSONObject("payload") ?: JSONObject()
                    val main = lists.optJSONObject("main") ?: lists.keys().asSequence().firstOrNull()?.let { lists.optJSONObject(it) } ?: JSONObject()
                    val items = main.optJSONArray("items") ?: JSONArray(); val bought = main.optJSONArray("bought") ?: JSONArray()
                    val bs = (0 until bought.length()).map { bought.optString(it) }.toSet()
                    out.put("shop", JSONObject().put("count", (0 until items.length()).count { items.optString(it) !in bs }))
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

/** Three entries in the widget picker (4x3, 4x2, 4x1); all resizable, the layout follows the actual size. */
open class HubWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        ids.forEach { render(c, m, it) }
        Hub.refreshAsync(c)
    }

    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = render(c, m, id)

    override fun onReceive(c: Context, intent: Intent) {
        super.onReceive(c, intent)
        if (intent.action == ACTION_REFRESH) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch { try { updateAll(c, spinning = true); Hub.refresh(c) } finally { pending.finish() } }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.ilan.reminders.HUB_REFRESH"
        private val nf = NumberFormat.getIntegerInstance(Locale("he", "IL"))
        private fun money(v: Double) = "₪" + nf.format(abs(v).roundToLong())
        private fun hm(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { String.format(Locale.US, "%02d:%02d", it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }

        fun updateAll(c: Context, spinning: Boolean = false) {
            val m = AppWidgetManager.getInstance(c)
            for (k in listOf(HubWidget::class.java, HubWidgetMid::class.java, HubWidgetRow::class.java))
                m.getAppWidgetIds(ComponentName(c, k)).forEach { render(c, m, it, spinning) }
        }

        fun anyPlaced(c: Context): Boolean {
            val m = AppWidgetManager.getInstance(c)
            return listOf(HubWidget::class.java, HubWidgetMid::class.java, HubWidgetRow::class.java).any { m.getAppWidgetIds(ComponentName(c, it)).isNotEmpty() }
        }

        /** 4x1: the next event plus small counters in one line */
        private fun renderRow(c: Context, m: AppWidgetManager, id: Int, spinning: Boolean) {
            val d = Hub.cached(c)
            val rv = RemoteViews(c.packageName, R.layout.hub_widget_row)
            val imm = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            fun web(code: Int, url: String) = PendingIntent.getActivity(c, code, Hub.webIntent(c, url), imm)
            val w = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300)
            // next event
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
            rv.setOnClickPendingIntent(R.id.hubr_ev, PendingIntent.getActivity(c, 310, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), imm))
            // counters
            val warn = 0xFFD97706.toInt()
            val t = d.optJSONObject("tasks"); val ov = t?.optInt("overdue") ?: 0
            rv.setTextViewText(R.id.hubr_n_tasks, t?.optInt("today")?.toString() ?: "—")
            if (ov > 0) rv.setTextColor(R.id.hubr_n_tasks, warn)
            rv.setOnClickPendingIntent(R.id.hubr_tasks, PendingIntent.getActivity(c, 311, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("openFilter", if (ov > 0) "overdue" else "today"), imm))
            rv.setTextViewText(R.id.hubr_n_shop, d.optJSONObject("shop")?.optInt("count")?.toString() ?: "—")
            rv.setOnClickPendingIntent(R.id.hubr_shop, web(312, Hub.APP_URL["shop"]!!))
            val ch = d.optJSONObject("chores")?.optInt("pending")
            rv.setTextViewText(R.id.hubr_n_chores, ch?.toString() ?: "—")
            if ((ch ?: 0) > 0) rv.setTextColor(R.id.hubr_n_chores, warn)
            rv.setOnClickPendingIntent(R.id.hubr_chores, web(313, Hub.APP_URL["chores"]!!))
            val b = d.optJSONObject("budget")
            rv.setTextViewText(R.id.hubr_n_budget, b?.let { val tot = it.optDouble("total"); if (tot > 0) (it.optDouble("spent") / tot * 100).roundToLong().toString() + "%" else money(it.optDouble("spent")) } ?: "—")
            rv.setOnClickPendingIntent(R.id.hubr_budget, web(314, Hub.APP_URL["budget"]!!))
            // narrow widget: keep the event, tasks and shopping
            rv.setViewVisibility(R.id.hubr_budget, if (w >= 290) View.VISIBLE else View.GONE)
            rv.setViewVisibility(R.id.hubr_chores, if (w >= 240 && Hub.downSignedIn(c)) View.VISIBLE else View.GONE)
            rv.setOnClickPendingIntent(R.id.hubr_refresh, PendingIntent.getBroadcast(c, 315, Intent(c, HubWidget::class.java).setAction(ACTION_REFRESH), imm))
            m.updateAppWidget(id, rv)
        }

        private fun render(c: Context, m: AppWidgetManager, id: Int, spinning: Boolean = false) {
            val o0 = m.getAppWidgetOptions(id)
            val h0 = o0.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: o0.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 250)
            if (h0 < 105) { renderRow(c, m, id, spinning); return }
            val d = Hub.cached(c)
            val rv = RemoteViews(c.packageName, R.layout.hub_widget)
            val imm = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            fun web(code: Int, url: String) = PendingIntent.getActivity(c, code, Hub.webIntent(c, url), imm)
            val openApp = PendingIntent.getActivity(c, 300, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), imm)

            // size: hide the events and the second row when the widget is small
            val o = m.getAppWidgetOptions(id)
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 250)
            val downOn = Hub.downSignedIn(c)
            val showRow2 = h >= 190 && downOn
            val evSlots = when { h >= 330 -> 3; h >= 280 -> 2; h >= 240 -> 1; else -> 0 }

            // header
            val cal = Calendar.getInstance()
            val dateTxt = java.text.SimpleDateFormat("EEEE, d בMMMM", Locale("he", "IL")).format(cal.time)
            val at = d.optLong("at", 0)
            rv.setTextViewText(R.id.hub_sub, if (spinning) "$dateTxt · מתעדכן…" else if (at > 0) "$dateTxt · עודכן ${hm(at)}" else dateTxt)
            rv.setOnClickPendingIntent(R.id.hub_header, web(301, Hub.HUB_URL))
            rv.setOnClickPendingIntent(R.id.hub_refresh, PendingIntent.getBroadcast(c, 302,
                Intent(c, HubWidget::class.java).setAction(ACTION_REFRESH), imm))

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

            // tiles
            val warn = 0xFFD97706.toInt(); val bad = 0xFFDC2626.toInt()
            fun tile(k: String, tileId: Int, numId: Int, labId: Int, click: PendingIntent, fill: (JSONObject) -> Triple<String, String, Int?>) {
                val x = d.optJSONObject(k)
                val (n, l, col) = if (x == null) Triple("—", "", null) else fill(x)
                rv.setTextViewText(numId, n); rv.setTextViewText(labId, l)
                if (col != null) rv.setTextColor(labId, col)
                rv.setOnClickPendingIntent(tileId, click)
            }
            val ovN = d.optJSONObject("tasks")?.optInt("overdue") ?: 0
            val openTasks = PendingIntent.getActivity(c, 309, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("openFilter", if (ovN > 0) "overdue" else "today"), imm)
            tile("tasks", R.id.hub_t_tasks, R.id.hub_n_tasks, R.id.hub_l_tasks, openTasks) {
                val ov = it.optInt("overdue"); Triple(it.optInt("today").toString(), if (ov > 0) "$ov באיחור" else "משימות היום", if (ov > 0) warn else null) }
            tile("budget", R.id.hub_t_budget, R.id.hub_n_budget, R.id.hub_l_budget, web(303, Hub.APP_URL["budget"]!!)) {
                val s = it.optDouble("spent"); val t = it.optDouble("total")
                if (t > 0) { val pc = (s / t * 100).roundToLong(); Triple(money(s), "$pc% מהתקציב", if (pc > 100) bad else if (pc > 85) warn else null) }
                else Triple(money(s), "הוצאות החודש", null) }
            tile("shop", R.id.hub_t_shop, R.id.hub_n_shop, R.id.hub_l_shop, web(304, Hub.APP_URL["shop"]!!)) {
                Triple(it.optInt("count").toString(), "חסרים בקניות", null) }
            tile("chores", R.id.hub_t_chores, R.id.hub_n_chores, R.id.hub_l_chores, web(305, Hub.APP_URL["chores"]!!)) {
                val p = it.optInt("pending"); Triple(p.toString(), if (p > 0) "מטלות לאישור" else "מטלות · הכול אושר", if (p > 0) warn else null) }
            tile("hetzi", R.id.hub_t_hetzi, R.id.hub_n_hetzi, R.id.hub_l_hetzi, web(306, Hub.APP_URL["hetzi"]!!)) {
                val bal = it.optDouble("bal"); Triple(money(bal), if (abs(bal) < 0.5) "חצי חצי · מאוזן" else if (bal > 0) "קרן חייבת לך" else "אתה חייב לקרן", null) }
            tile("kupa", R.id.hub_t_kupa, R.id.hub_n_kupa, R.id.hub_l_kupa, web(307, Hub.APP_URL["kupa"]!!)) {
                val p = it.optInt("pending"); Triple(money(it.optDouble("balance")), if (p > 0) "בקשה חדשה" else "הקופה של איילה", if (p > 0) warn else null) }

            rv.setViewVisibility(R.id.hub_row2, if (showRow2) View.VISIBLE else View.GONE)
            rv.setViewVisibility(R.id.hub_login, if (!downOn && h >= 190) View.VISIBLE else View.GONE)
            if (!downOn) rv.setOnClickPendingIntent(R.id.hub_login, web(308, Hub.downLoginUrl(c)))
            m.updateAppWidget(id, rv)
        }
    }
}

class HubWidgetMid : HubWidget()
class HubWidgetRow : HubWidget()
