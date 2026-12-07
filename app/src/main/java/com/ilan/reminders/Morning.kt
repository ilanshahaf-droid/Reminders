package com.ilan.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** "סיכום בוקר": one notification each morning with the day's schedule, tasks and what waits for approval (home hub data). */
object Morning {
    private const val CH = "morning_v1"
    private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("morningOn", false)
    fun time(c: Context) = prefs(c).getString("morningAt", "07:00") ?: "07:00"
    fun setEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean("morningOn", on).apply(); schedule(c) }
    fun setTime(c: Context, t: String) { prefs(c).edit().putString("morningAt", t).apply(); schedule(c) }

    private fun pi(c: Context) = PendingIntent.getBroadcast(c, 4100, Intent(c, MorningReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(pi(c))
        if (!enabled(c)) return
        val (h, m) = time(c).split(":").map { it.toInt() }
        val at = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 30_000) add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c))
    }

    private val nf = java.text.NumberFormat.getIntegerInstance(Locale("he", "IL"))
    private fun money(v: Double) = "₪" + nf.format(abs(v).roundToLong())
    private fun hm(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { String.format(Locale.US, "%02d:%02d", it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }

    suspend fun post(c: Context) {
        runCatching { Hub.refresh(c) }
        val d = Hub.cached(c)
        val lines = ArrayList<String>()
        d.optJSONObject("sched")?.let { s ->
            val l = s.optJSONArray("list")
            if (s.optString("label") == "היום" && l != null && l.length() > 0) {
                val ev = (0 until minOf(l.length(), 4)).map { l.getJSONObject(it) }
                    .joinToString(" · ") { (if (it.optBoolean("all_day")) "" else hm(it.optLong("start_ms")) + " ") + it.optString("title") }
                lines += "📅 $ev"
            } else lines += "📅 אין אירועים היום"
        }
        d.optJSONObject("tasks")?.let { t ->
            val n = t.optInt("today"); val o = t.optInt("overdue")
            if (n > 0) lines += "✅ $n משימות" + (if (o > 0) " ($o באיחור)" else "") +
                (t.optJSONArray("titles")?.let { a -> if (a.length() > 0) ": " + (0 until a.length()).joinToString(", ") { a.optString(it) } else "" } ?: "")
            else lines += "✅ אין משימות להיום"
        }
        d.optJSONObject("chores")?.optInt("pending")?.takeIf { it > 0 }?.let { lines += "🧹 $it דיווחי מטלות מחכים לאישור" }
        d.optJSONObject("kupa")?.optInt("pending")?.takeIf { it > 0 }?.let { lines += "🐷 בקשה חדשה בקופה של איילה" }
        d.optJSONObject("shop")?.optInt("count")?.takeIf { it > 0 }?.let { lines += "🛒 $it פריטים ברשימת הקניות" }
        d.optJSONObject("budget")?.let { b -> val s = b.optDouble("spent"); val t = b.optDouble("total")
            if (t > 0) lines += "💰 הוצאת ${money(s)} מתוך ${money(t)} החודש" }

        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "סיכום בוקר", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 4101, Intent(Intent.ACTION_VIEW, Uri.parse(Hub.HUB_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val n = NotificationCompat.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (h < 12) "בוקר טוב, אילן" else "הסיכום שלך")
            .setContentText(lines.firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open).setAutoCancel(true)
            .build()
        runCatching { nm.notify(4100, n) }
    }
}

class MorningReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { Morning.post(app) } finally { Morning.schedule(app); pending.finish() }
        }
    }
}
