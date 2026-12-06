package com.ilan.reminders.wear

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.NumberPicker
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TaskStore.load(this)
        WatchData.load(this)
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { WatchRoot() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // ask the phone for a fresh list every time the app opens
        WatchBridge.send(this, "/tasks/request", "{}")
    }
}

/** Simple navigation between the watch screens. */
private sealed class Nav {
    object Home : Nav()
    object Agenda : Nav()
    object Notes : Nav()
    object Calls : Nav()
    data class EventView(val e: WatchEvent) : Nav()
    data class NoteView(val n: WatchNote) : Nav()
    data class Menu(val t: WatchTask) : Nav()
    data class Snooze(val t: WatchTask) : Nav()
    data class SetTime(val t: WatchTask) : Nav()
    data class Choose(val title: String) : Nav()
    data class NewTime(val title: String) : Nav()
}

private fun toast(c: Context, msg: String) = Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()

private fun sendAction(c: Context, id: Long, action: String, minutes: Int = 0) =
    WatchBridge.send(c, "/reminder/action", JSONObject().put("id", id).put("action", action).put("minutes", minutes).toString())

private fun sendCreate(c: Context, title: String, at: Long) =
    WatchBridge.send(c, "/reminder/create", JSONObject().put("title", title).put("at", at).toString())

private fun atOf(date: LocalDate, h: Int, m: Int) =
    date.atTime(h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

@Composable
private fun Pill(text: String, bg: Color = Color(0xFF2A2A36), fg: Color = Color.White, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(bg).clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
private fun Screen(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 34.dp, bottom = 34.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content
        )
    }
}

@Composable
private fun WatchRoot() {
    val ctx = LocalContext.current
    var nav by remember { mutableStateOf<Nav>(Nav.Home) }
    BackHandler(nav != Nav.Home) { nav = Nav.Home }

    var voiceMode by remember { mutableStateOf("task") }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val txt = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!txt.isNullOrBlank()) when (voiceMode) {
            "note" -> { WatchBridge.send(ctx, "/note/create", JSONObject().put("text", txt).toString()); toast(ctx, "הפתק נשמר בטלפון") }
            "event" -> { WatchBridge.send(ctx, "/event/create", JSONObject().put("text", txt).toString()); toast(ctx, "האירוע נשלח לטלפון") }
            else -> nav = Nav.Choose(txt)
        }
    }
    fun startSpeech(mode: String = "task") {
        voiceMode = mode
        try {
            speech.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, when (mode) { "note" -> "מה לרשום?"; "event" -> "איזה אירוע?"; else -> "מה להזכיר?" })
            )
        } catch (e: Exception) {
            toast(ctx, "אין הכתבה קולית בשעון")
        }
    }

    when (val n = nav) {
        Nav.Home -> TaskListScreen(onOpen = { nav = Nav.Menu(it) }, onNew = { startSpeech() }, onAgenda = { nav = Nav.Agenda }, onNotes = { nav = Nav.Notes },
            onCalls = { nav = Nav.Calls })
        Nav.Calls -> CallsScreen { nav = Nav.Home }
        Nav.Agenda -> AgendaScreen(onOpen = { nav = Nav.EventView(it) }, onNew = { startSpeech("event") }, onBack = { nav = Nav.Home })
        is Nav.EventView -> EventScreen(n.e) { nav = Nav.Agenda }
        Nav.Notes -> NotesScreen(onOpen = { nav = Nav.NoteView(it) }, onNew = { startSpeech("note") }, onBack = { nav = Nav.Home })
        is Nav.NoteView -> NoteScreen(n.n) { nav = Nav.Notes }
        is Nav.Menu -> MenuScreen(n.t, onSnooze = { nav = Nav.Snooze(n.t) }, onSetTime = { nav = Nav.SetTime(n.t) }, onDone = { nav = Nav.Home })
        is Nav.Snooze -> SnoozeScreen(n.t) { nav = Nav.Home }
        is Nav.SetTime -> TimeScreen(n.t.title, n.t.at.takeIf { it > 0 } ?: (System.currentTimeMillis() + 3_600_000)) { at ->
            WatchBridge.send(ctx, "/reminder/settime", JSONObject().put("id", n.t.id).put("at", at).toString())
            toast(ctx, "השעה עודכנה")
            nav = Nav.Home
        }
        is Nav.Choose -> ChooseScreen(n.title, onCustom = { nav = Nav.NewTime(n.title) }, onDone = { nav = Nav.Home })
        is Nav.NewTime -> TimeScreen(n.title, System.currentTimeMillis() + 3_600_000) { at ->
            sendCreate(ctx, n.title, at)
            toast(ctx, "התזכורת נוצרה")
            nav = Nav.Home
        }
    }
}

/** missed calls not called back yet: tap = dial (through the phone), "טופל" = remove from the list */
@Composable
private fun CallsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { WatchBridge.send(ctx, "/calls/request", "{}") }
    val calls = WatchData.calls.value
    Screen {
        item { Text("להחזיר שיחה", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        if (calls.isEmpty()) item { Text("אין שיחות שמחכות 🎉", color = Color.Gray, fontSize = 14.sp) }
        items(calls, key = { it.num }) { c ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF1E1E26)).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(c.name.ifBlank { c.num }, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val z = Instant.ofEpochMilli(c.at).atZone(ZoneId.systemDefault())
                Text((if (c.count > 1) "${c.count} שיחות · " else "") + "%02d:%02d".format(z.hour, z.minute), color = Color(0xFFFF8A8A), fontSize = 13.sp)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF1FA463)).clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + c.num)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            .onFailure { toast(ctx, "אין חייגן בשעון") }
                    }.padding(horizontal = 14.dp, vertical = 6.dp)) { Text("חייג", color = Color.White, fontSize = 13.sp) }
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF3A3A46)).clickable {
                        WatchBridge.send(ctx, "/calls/handled", JSONObject().put("num", c.num).toString())
                        WatchData.calls.value = WatchData.calls.value.filterNot { it.num == c.num }
                    }.padding(horizontal = 14.dp, vertical = 6.dp)) { Text("טופל", color = Color.White, fontSize = 13.sp) }
                }
            }
        }
        item { Pill("חזרה") { onBack() } }
    }
}

@Composable
private fun TaskListScreen(onOpen: (WatchTask) -> Unit, onNew: () -> Unit, onAgenda: () -> Unit, onNotes: () -> Unit, onCalls: () -> Unit) {
    val ctx = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val tasks = TaskStore.tasks.value
    Screen {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("תזכורות v50", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (tasks.isEmpty()) "אין תזכורות פעילות" else "${tasks.size} תזכורות פעילות",
                    color = Color.Gray, fontSize = 13.sp
                )
            }
        }
        item { Pill("＋ תזכורת חדשה (הכתבה)", Color(0xFF6D4AFF)) { onNew() } }
        val calls = WatchData.calls.value
        if (calls.isNotEmpty()) item { Pill("📞 להחזיר שיחה · ${calls.size}", Color(0xFF8A2A2A)) { onCalls() } }
        item { Pill("📅 יומן", Color(0xFF2F4A60)) { onAgenda() } }
        item { Pill("📝 פתקים", Color(0xFF4A4A2F)) { onNotes() } }
        items(tasks, key = { it.id }) { t ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF1E1E26)).clickable { onOpen(t) }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    t.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Text(
                    t.whenText, fontSize = 14.sp,
                    color = if (t.overdue) Color(0xFFFF6B6B) else Color(0xFFB8BBC9)
                )
                if (t.snoozeUntil > System.currentTimeMillis()) {
                    val z = Instant.ofEpochMilli(t.snoozeUntil).atZone(ZoneId.systemDefault())
                    Text(
                        "(במצב נודניק · נדחה ל-%02d:%02d)".format(z.hour, z.minute),
                        color = Color(0xFFFFC857), fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                if (t.rec.isNotBlank()) {
                    Text(
                        "↻ " + t.rec, color = Color(0xFFB3A6FF), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        item {
            Button(onClick = {
                ctx.startActivity(
                    Intent(ctx, ReminderActivity::class.java)
                        .putExtra("id", 999L).putExtra("title", "בדיקה")
                        .putExtra("notes", "").putExtra("time", "08:00")
                )
            }) { Text("בדיקת מסך", fontSize = 13.sp) }
        }
    }
}

@Composable
private fun MenuScreen(t: WatchTask, onSnooze: () -> Unit, onSetTime: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val snoozed = t.snoozeUntil > System.currentTimeMillis()
    Screen {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Text(t.whenText, color = Color(0xFFB8BBC9), fontSize = 13.sp)
                if (snoozed) {
                    val z = Instant.ofEpochMilli(t.snoozeUntil).atZone(ZoneId.systemDefault())
                    Text("(במצב נודניק עד %02d:%02d)".format(z.hour, z.minute), color = Color(0xFFB8A6FF), fontSize = 13.sp)
                }
            }
        }
        item { Pill("✓ הושלמה", Color(0xFF6D4AFF)) { sendAction(ctx, t.id, "DONE"); toast(ctx, "התזכורת הושלמה"); onDone() } }
        if (snoozed) item { Pill("✖ בטל נודניק", Color(0xFF3A3358)) { sendAction(ctx, t.id, "CANCEL_SNOOZE"); toast(ctx, "הנודניק בוטל"); onDone() } }
        item { Pill(if (snoozed) "⏱ נודניק מחדש" else "⏱ נודניק") { onSnooze() } }
        if (t.rec.isBlank()) item { Pill("🕒 שנה שעה") { onSetTime() } }
        item {
            Pill(if (confirm) "לחץ שוב למחיקה" else "🗑 מחק", Color(0xFF5A2A2A), Color(0xFFFF9B9B)) {
                if (!confirm) confirm = true
                else {
                    WatchBridge.send(ctx, "/reminder/delete", JSONObject().put("id", t.id).toString())
                    toast(ctx, "נמחקה")
                    onDone()
                }
            }
        }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onDone() } }
    }
}

@Composable
private fun SnoozeScreen(t: WatchTask, onDone: () -> Unit) {
    val ctx = LocalContext.current
    Screen {
        item { Text("נודניק לכמה דקות?", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        items((5..60 step 5).toList().chunked(3)) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { m ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(50)).background(Color(0xFF2A2A36))
                            .clickable {
                                sendAction(ctx, t.id, "SNOOZE", m)
                                toast(ctx, "נדחה ל-$m דק׳")
                                onDone()
                            }.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) { Text("$m", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onDone() } }
    }
}

private fun hm(ms: Long): String {
    val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()); return "%02d:%02d".format(z.hour, z.minute)
}

@Composable
private fun AgendaScreen(onOpen: (WatchEvent) -> Unit, onNew: () -> Unit, onBack: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val now = System.currentTimeMillis()
    val byDay = WatchData.events.value.groupBy { Instant.ofEpochMilli(if (it.allDay) it.begin else it.begin).atZone(if (it.allDay) ZoneId.of("UTC") else zone).toLocalDate() }.toSortedMap()
    Screen {
        item { Text("📅 יומן", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        item { Pill("🎤 אירוע חדש בקול", Color(0xFF2F4A60)) { onNew() } }
        if (byDay.isEmpty()) item { Text("אין אירועים בימים הקרובים", color = Color.Gray, fontSize = 14.sp) }
        byDay.forEach { (d, list) ->
            item { Text(dayText(d), color = Color(0xFFB9B2FF), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp)) }
            items(list.sortedWith(compareBy({ !it.allDay }, { it.begin })), key = { "${it.id}_${it.begin}" }) { e ->
                val past = !e.allDay && e.end < now
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1E1E26)).clickable { onOpen(e) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(if (e.allDay) "כל היום" else "${hm(e.begin)}–${hm(e.end)}", fontSize = 13.sp,
                        color = if (past) Color(0xFF707080) else Color(0xFFFFC857), fontWeight = FontWeight.SemiBold)
                    Text(e.title, color = if (past) Color(0xFF9A9AAA) else Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (e.loc.isNotBlank()) Text(e.loc, color = Color(0xFFB8BBC9), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onBack() } }
    }
}

@Composable
private fun EventScreen(e: WatchEvent, onBack: () -> Unit) {
    Screen {
        item { Text(e.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
        item {
            Text(if (e.allDay) "כל היום" else "${hm(e.begin)}–${hm(e.end)}", color = Color(0xFFFFC857), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        if (e.rep) item { Text("↻ אירוע חוזר", color = Color(0xFFB3A6FF), fontSize = 13.sp) }
        if (e.loc.isNotBlank()) item { Text("📍 " + e.loc, color = Color(0xFFB8BBC9), fontSize = 14.sp, textAlign = TextAlign.Center) }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onBack() } }
    }
}

@Composable
private fun NotesScreen(onOpen: (WatchNote) -> Unit, onNew: () -> Unit, onBack: () -> Unit) {
    val notes = WatchData.notes.value
    Screen {
        item { Text("📝 פתקים", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        item { Pill("🎤 פתק חדש בהכתבה", Color(0xFF4A4A2F)) { onNew() } }
        if (notes.isEmpty()) item { Text("אין פתקים", color = Color.Gray, fontSize = 14.sp) }
        items(notes, key = { it.id }) { n ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1E1E26)).clickable { onOpen(n) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text((if (n.pinned) "📌 " else "") + n.heading, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = if (n.title.isNotBlank()) n.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty() else ""
                if (sub.isNotBlank()) Text(sub, color = Color(0xFFB8BBC9), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onBack() } }
    }
}

@Composable
private fun NoteScreen(n: WatchNote, onBack: () -> Unit) {
    Screen {
        if (n.title.isNotBlank()) item { Text(n.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
        item { Text(n.text.ifBlank { "(ריק)" }, color = Color(0xFFE0E0EA), fontSize = 15.sp) }
        item { Pill("← חזרה", Color(0xFF1E1E26)) { onBack() } }
    }
}

private val LETTERS = listOf("א", "ב", "ג", "ד", "ה", "ו", "ש")

private fun dayText(d: LocalDate): String {
    val today = LocalDate.now()
    return when (d) {
        today -> "היום"
        today.plusDays(1) -> "מחר"
        else -> "${LETTERS[d.dayOfWeek.value % 7]}׳ ${d.dayOfMonth}/${d.monthValue}"
    }
}

/** Small pill for the header row. */
@Composable
private fun Mini(text: String, modifier: Modifier, on: Boolean, bg: Color? = null, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp).clip(RoundedCornerShape(50))
            .background(bg ?: if (on) Color(0xFF6D4AFF) else Color(0xFF2A2A36)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

/** Month grid sized for the watch (Sunday on the right). */
@Composable
private fun WatchCalendar(sel: LocalDate, onPick: (LocalDate) -> Unit) {
    var ym by remember { mutableStateOf(java.time.YearMonth.from(sel)) }
    val today = LocalDate.now()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(30.dp).clickable { ym = ym.minusMonths(1) }, contentAlignment = Alignment.Center) {
                Text("▶", color = Color(0xFFB3A6FF), fontSize = 16.sp)
            }
            Text(
                ym.format(java.time.format.DateTimeFormatter.ofPattern("LLL yyyy", java.util.Locale("he"))),
                Modifier.weight(3f), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
            )
            Box(Modifier.weight(1f).height(30.dp).clickable { ym = ym.plusMonths(1) }, contentAlignment = Alignment.Center) {
                Text("◀", color = Color(0xFFB3A6FF), fontSize = 16.sp)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            LETTERS.forEach { l -> Text(l, Modifier.weight(1f), color = Color.Gray, fontSize = 11.sp, textAlign = TextAlign.Center) }
        }
        val first = ym.atDay(1).dayOfWeek.value % 7
        val rows = (first + ym.lengthOfMonth() + 6) / 7
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth()) {
                for (c in 0 until 7) {
                    val n = r * 7 + c - first + 1
                    if (n < 1 || n > ym.lengthOfMonth()) Box(Modifier.weight(1f).height(30.dp))
                    else {
                        val d = ym.atDay(n)
                        val on = d == sel
                        Box(
                            Modifier.weight(1f).height(30.dp).padding(1.dp).clip(RoundedCornerShape(50))
                                .background(if (on) Color(0xFF6D4AFF) else Color.Transparent).clickable { onPick(d) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("$n", color = if (d == today && !on) Color(0xFFB3A6FF) else Color.White, fontSize = 13.sp,
                                fontWeight = if (on || d == today) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}

/** Date + time in one fixed screen: header = [date] [time] [OK]; below it a calendar or hour:minute wheels. */
@Composable
private fun TimeScreen(title: String, initial: Long, onOk: (Long) -> Unit) {
    val z = Instant.ofEpochMilli(initial).atZone(ZoneId.systemDefault())
    var hour by remember { mutableIntStateOf(z.hour) }
    var minute by remember { mutableIntStateOf(z.minute) }
    var date by remember { mutableStateOf(z.toLocalDate()) }
    var calendar by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().background(Color.Black).padding(start = 22.dp, end = 22.dp, top = 26.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Mini(dayText(date), Modifier.weight(1.5f), calendar) { calendar = true }
            Mini("%02d:%02d".format(hour, minute), Modifier.weight(1.1f), !calendar) { calendar = false }
            Mini("✓", Modifier.weight(0.7f), true, Color(0xFF2E9E5B)) { onOk(atOf(date, hour, minute)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
            if (calendar) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WatchCalendar(date) { date = it; calendar = false }
                }
            } else {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        Wheel(hour, 0, 23) { hour = it }
                        Text(":", color = Color.White, fontSize = 26.sp)
                        Wheel(minute, 0, 59) { minute = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun Wheel(value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    AndroidView(
        modifier = Modifier.width(76.dp).height(100.dp),
        factory = { c ->
            NumberPicker(c).apply {
                wrapSelectorWheel = true
                setFormatter { "%02d".format(it) }
                (getChildAt(0) as? android.widget.EditText)?.filters = arrayOf<android.text.InputFilter>()
            }
        },
        update = { np ->
            np.setOnValueChangedListener(null)
            np.minValue = min; np.maxValue = max
            np.value = value
            if (Build.VERSION.SDK_INT >= 29) {
                np.textColor = Color.White.toArgb()
                np.textSize = 22f * np.resources.displayMetrics.scaledDensity
            }
            np.setOnValueChangedListener { _, _, v -> onChange(v) }
        }
    )
}

/** After dictating a title: when should it ring? */
@Composable
private fun ChooseScreen(title: String, onCustom: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    fun create(at: Long) { sendCreate(ctx, title, at); toast(ctx, "התזכורת נוצרה"); onDone() }
    val now = System.currentTimeMillis() / 60_000 * 60_000
    val today = LocalDate.now()
    Screen {
        item {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        item { Text("מתי להזכיר?", color = Color.Gray, fontSize = 13.sp) }
        item { Pill("בעוד 5 דק׳") { create(now + 5 * 60_000L) } }
        item { Pill("בעוד 15 דק׳") { create(now + 15 * 60_000L) } }
        item { Pill("בעוד שעה") { create(now + 60 * 60_000L) } }
        item { Pill("הערב 20:00") { create(atOf(today, 20, 0).let { if (it < now) atOf(today.plusDays(1), 20, 0) else it }) } }
        item { Pill("מחר 08:00") { create(atOf(today.plusDays(1), 8, 0)) } }
        item { Pill("🕒 בחר שעה", Color(0xFF6D4AFF)) { onCustom() } }
        item { Pill("ביטול", Color(0xFF1E1E26)) { onDone() } }
    }
}
