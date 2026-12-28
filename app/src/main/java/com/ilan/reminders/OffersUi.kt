package com.ilan.reminders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private val OINK = Color(0xFF222222)
private val HOLD = Color(0xFF7E57C2)
private val WARN = Color(0xFFD84315)
private val OK_GREEN = Color(0xFF2E7D32)
private val SOFT = Color(0xFFF3F0FA)
private val DAY_FULL_O = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")

private fun ms(d: LocalDate, t: LocalTime) = d.atTime(t).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
private fun durLabel(m: Int): String = when {
    m < 60 -> "$m דק׳"
    m % 60 == 0 -> if (m == 60) "שעה" else "${m / 60} שעות"
    else -> "${m / 60} שע׳ ${m % 60} דק׳"
}
private fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

private val TITLES = setOf("ד\"ר", "ד״ר", "דר", "דר'", "dr", "dr.", "הרב", "רב", "מר", "גב'", "גב׳", "גברת", "פרופ'", "פרופ׳", "פרופסור", "עו\"ד", "עו״ד")
/** "נעמה כהן - יועצת" -> "נעמה"; skips a leading title such as ד"ר */
fun firstName(full: String): String {
    val words = full.trim().split(Regex("""[\s\-–,()]+""")).filter { w -> w.any { it.isLetter() } }
    return words.firstOrNull { it.lowercase() !in TITLES } ?: full.trim()
}

/** full-screen form: choose times, who, how long the hold lasts, then send the WhatsApp message and hold the times */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfferEditor(cals: List<Cal>, visible: Set<Long>, defCal: Long, startDate: LocalDate, onClose: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    BackHandler { onClose() }
    val writable = remember(cals) { cals.filter { it.writable && it.id in visible }.ifEmpty { cals.filter { it.writable } } }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var mtitle by remember { mutableStateOf("") }
    var calId by remember {
        val saved = Offers.cal(ctx)
        mutableStateOf((writable.firstOrNull { it.id == saved } ?: writable.firstOrNull { it.id == defCal } ?: writable.firstOrNull { it.account.contains("@") } ?: writable.firstOrNull())?.id ?: -1L)
    }
    var calMenu by remember { mutableStateOf(false) }
    var dur by remember { mutableStateOf(Offers.dur(ctx)) }
    var durDlg by remember { mutableStateOf(false) }
    var durH by remember { mutableStateOf("0") }
    var durM by remember { mutableStateOf("0") }
    var from by remember { mutableStateOf(Offers.winFrom(ctx)) }
    var to by remember { mutableStateOf(Offers.winTo(ctx)) }
    var firstDay by remember { mutableStateOf(maxOf(startDate, LocalDate.now())) }
    val chosen = remember { mutableStateListOf<Pair<Long, Long>>() }
    // expiry: 0 none, 1 tomorrow 12:00, 2 in 24h, 3 in 48h, 4 custom
    var expMode by remember { mutableStateOf(1) }
    var expCustom by remember { mutableStateOf(0L) }
    val expiry = remember(expMode, expCustom) {
        val now = System.currentTimeMillis()
        when (expMode) {
            1 -> ms(LocalDate.now().plusDays(1), LocalTime.NOON)
            2 -> now + 24 * 3_600_000L
            3 -> now + 48 * 3_600_000L
            4 -> expCustom
            else -> 0L
        }
    }
    var tpl by remember { mutableStateOf(Offers.template(ctx)) }
    var sendAsk by remember { mutableStateOf(false) }
    var savedId by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf("") }
    var msgEdited by remember { mutableStateOf(false) }
    LaunchedEffect(name, chosen.toList(), expiry, tpl) { if (!msgEdited) msg = Offers.buildMessage(tpl, name, chosen.toList(), expiry) }
    var showTpl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    // existing calendar + other offers, to suggest free times and warn about clashes
    var evs by remember { mutableStateOf<List<Ev>>(emptyList()) }
    var offers by remember { mutableStateOf<List<Offer>>(emptyList()) }
    val days = remember(firstDay) { generateSequence(firstDay) { it.plusDays(1) }.filter { it.dayOfWeek.value % 7 <= 4 }.take(5).toList() }
    LaunchedEffect(days) {
        withContext(Dispatchers.IO) {
            val a = ms(days.first(), LocalTime.MIN); val b = ms(days.last().plusDays(1), LocalTime.MIN)
            offers = Offers.load(ctx)
            evs = CalRepo.events(ctx, a, b, visible + calId).filter { !it.allDay }
        }
    }
    fun busyWith(b: Long, e: Long): String? {
        offers.firstOrNull { o -> o.slots.any { it.begin < e && b < it.end } }?.let { return "מוצעת ל${it.name}" }
        return evs.firstOrNull { it.begin < e && b < it.end && !Offers.isHold(it.title) }?.title
    }

    val contactPick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { q ->
                if (q.moveToFirst()) { name = firstName(q.getString(0).orEmpty()); phone = q.getString(1).orEmpty() }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = Color.White) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(HOLD).statusBarsPadding().height(58.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.Default.Close, "סגירה", tint = Color.White) }
                Text("הצעת פגישה", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // ---- title (required) ----
                OutlinedTextField(mtitle, { mtitle = it }, Modifier.fillMaxWidth(), label = { Text("כותרת הפגישה (חובה)") }, singleLine = true, isError = mtitle.isBlank(),
                    supportingText = { Text("תופיע בשעות החסומות וכשם הפגישה אחרי האישור", fontSize = 12.sp) })
                // ---- who (optional) ----
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("למי (שם) (רשות)") }, singleLine = true)
                    OutlinedButton({
                        runCatching { contactPick.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
                    }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("👤 אנשי קשר") }
                }
                OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("טלפון לוואטסאפ (רשות)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    supportingText = { Text("בלי מספר: וואטסאפ ייפתח ותבחר/י צ'אט בעצמך", fontSize = 12.sp) })
                // ---- calendar + length ----
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton({ calMenu = true }, Modifier.fillMaxWidth()) { Text("יומן: " + (writable.firstOrNull { it.id == calId }?.name ?: "—"), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        DropdownMenu(calMenu, { calMenu = false }) {
                            writable.forEach { c -> DropdownMenuItem({ Text(c.name) }, { calId = c.id; calMenu = false }) }
                        }
                    }
                }
                Text("משך הפגישה", fontWeight = FontWeight.Bold, color = OINK)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 45, 60, 90).forEach { m -> FilterChip(dur == m, { dur = m; chosen.clear() }, { Text(if (m < 60) "$m דק׳" else if (m == 60) "שעה" else "שעה וחצי") }) }
                    val isCustomDur = dur !in listOf(30, 45, 60, 90)
                    FilterChip(isCustomDur, { durH = (dur / 60).toString(); durM = (dur % 60).toString(); durDlg = true }, { Text(if (isCustomDur) durLabel(dur) + " ✎" else "אחר…") })
                }
                if (durDlg) AlertDialog(
                    onDismissRequest = { durDlg = false }, title = { Text("משך פגישה מותאם") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(durH, { v -> durH = v.filter { it.isDigit() }.take(2) }, Modifier.weight(1f), singleLine = true, label = { Text("שעות") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                                OutlinedTextField(durM, { v -> durM = v.filter { it.isDigit() }.take(3) }, Modifier.weight(1f), singleLine = true, label = { Text("דקות") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            }
                            val tot = (durH.toIntOrNull() ?: 0) * 60 + (durM.toIntOrNull() ?: 0)
                            Text(if (tot in 5..720) "סה״כ: " + durLabel(tot) else "בין 5 דקות ל-12 שעות", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    confirmButton = { TextButton({
                        val v = (durH.toIntOrNull() ?: 0) * 60 + (durM.toIntOrNull() ?: 0)
                        if (v in 5..720) { dur = v; chosen.clear(); durDlg = false }
                    }) { Text("אישור") } },
                    dismissButton = { TextButton({ durDlg = false }) { Text("ביטול") } }
                )
                // ---- times ----
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("מועדים להציע", fontWeight = FontWeight.Bold, color = OINK, modifier = Modifier.weight(1f))
                    Text("בין ${hhmm(from)} ל-${hhmm(to)}", fontSize = 13.sp, color = HOLD, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        TimePickerDialog(ctx, { _, h, m ->
                            val f = h * 60 + m
                            TimePickerDialog(ctx, { _, h2, m2 -> val t = h2 * 60 + m2; if (t > f) { from = f; to = t; Offers.setWin(ctx, f, t) } }, to / 60, to % 60, true).apply { setTitle("עד שעה") }.show()
                        }, from / 60, from % 60, true).apply { setTitle("משעה") }.show()
                    }.padding(6.dp))
                }
                Text("לחיצה על שעה מסמנת אותה. שעות תפוסות מסומנות באדום.", fontSize = 12.sp, color = Color(0xFF666666))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ firstDay = firstDay.minusDays(7).let { if (it < LocalDate.now()) LocalDate.now() else it } }, enabled = firstDay > LocalDate.now()) { Text("→ קודם") }
                    Spacer(Modifier.weight(1f))
                    TextButton({ firstDay = days.last().plusDays(1) }) { Text("הבא ←") }
                }
                days.forEach { d ->
                    val slots = remember(d, dur, from, to) {
                        val out = ArrayList<Pair<Long, Long>>()
                        var m = from
                        while (m + dur <= to) { val b = ms(d, LocalTime.of(m / 60, m % 60)); out += b to b + dur * 60_000L; m += if (dur >= 60) 60 else 30 }
                        out.filter { it.first > System.currentTimeMillis() }
                    }
                    Text("יום ${DAY_FULL_O[d.dayOfWeek.value % 7]} ${d.dayOfMonth}/${d.monthValue}", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OINK)
                    if (slots.isEmpty()) Text("אין שעות בטווח", fontSize = 12.sp, color = Color.Gray)
                    else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        slots.forEach { s ->
                            val sel = chosen.any { it.first == s.first }
                            val clash = busyWith(s.first, s.second)
                            val label = Offers.slotText(s.first, s.second).substringAfter(" · ").substringBefore("–")
                            Box(
                                Modifier.clip(RoundedCornerShape(16.dp))
                                    .background(if (sel) HOLD else if (clash != null) Color(0xFFFFEBEE) else SOFT)
                                    .border(1.dp, if (sel) HOLD else if (clash != null) Color(0xFFEF9A9A) else Color(0xFFD1C4E9), RoundedCornerShape(16.dp))
                                    .clickable {
                                        if (sel) chosen.removeAll { it.first == s.first }
                                        else { chosen.add(s); if (clash != null) Toast.makeText(ctx, "שים/י לב: $clash", Toast.LENGTH_SHORT).show() }
                                    }.padding(horizontal = 12.dp, vertical = 7.dp)
                            ) { Text(label, fontSize = 14.sp, color = if (sel) Color.White else if (clash != null) WARN else OINK) }
                        }
                    }
                }
                OutlinedButton({
                    val cur = firstDay
                    DatePickerDialog(ctx, { _, y, mo, dd ->
                        val dd2 = LocalDate.of(y, mo + 1, dd)
                        TimePickerDialog(ctx, { _, h, mi -> val b = ms(dd2, LocalTime.of(h, mi)); if (chosen.none { it.first == b }) chosen.add(b to b + dur * 60_000L) }, 10, 0, true).show()
                    }, cur.year, cur.monthValue - 1, cur.dayOfMonth).show()
                }) { Text("+ מועד אחר…") }
                if (chosen.isNotEmpty()) {
                    Surface(shape = RoundedCornerShape(10.dp), color = SOFT) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("נבחרו ${chosen.size} מועדים – ייחסמו ביומן כ״בהמתנה״:", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HOLD)
                            chosen.sortedBy { it.first }.forEach { s ->
                                val clash = busyWith(s.first, s.second)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(Offers.slotText(s.first, s.second), fontSize = 14.sp, color = OINK)
                                        if (clash != null) Text("⚠ $clash", fontSize = 12.sp, color = WARN)
                                    }
                                    IconButton({ chosen.removeAll { it.first == s.first } }, Modifier.size(32.dp)) { Icon(Icons.Default.Close, "הסר", Modifier.size(18.dp)) }
                                }
                            }
                        }
                    }
                }
                // ---- expiry ----
                Text("עד מתי לשמור את השעות", fontWeight = FontWeight.Bold, color = OINK)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(expMode == 1, { expMode = 1 }, { Text("מחר 12:00") })
                    FilterChip(expMode == 2, { expMode = 2 }, { Text("24 שעות") })
                    FilterChip(expMode == 3, { expMode = 3 }, { Text("48 שעות") })
                    FilterChip(expMode == 4, {
                        val t = LocalDate.now().plusDays(1)
                        DatePickerDialog(ctx, { _, y, mo, dd ->
                            TimePickerDialog(ctx, { _, h, mi -> expCustom = ms(LocalDate.of(y, mo + 1, dd), LocalTime.of(h, mi)); expMode = 4 }, 12, 0, true).show()
                        }, t.year, t.monthValue - 1, t.dayOfMonth).show()
                    }, { Text(if (expMode == 4 && expCustom > 0) Offers.expiryText(expCustom) else "אחר…") })
                    FilterChip(expMode == 0, { expMode = 0 }, { Text("ללא תוקף") })
                }
                // ---- message ----
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ניסוח מתבנית (לשליחה בוואטסאפ, אם תבחר)", fontWeight = FontWeight.Bold, color = OINK, modifier = Modifier.weight(1f))
                    if (msgEdited) TextButton({ msgEdited = false; msg = Offers.buildMessage(tpl, name, chosen.toList(), expiry) }) { Text("↺ מהתבנית") }
                    TextButton({ showTpl = true }) { Text("✏️ תבנית") }
                }
                OutlinedTextField(msg, { msg = it; msgEdited = true }, Modifier.fillMaxWidth().heightIn(min = 150.dp),
                    textStyle = TextStyle(fontSize = 15.sp, textDirection = TextDirection.Content))
                Spacer(Modifier.height(70.dp))
            }
            Surface(shadowElevation = 8.dp, color = Color.White) {
                Button(
                    {
                        if (calId < 0) { Toast.makeText(ctx, "אין יומן שאפשר לכתוב אליו", Toast.LENGTH_LONG).show(); return@Button }
                        busy = true
                        scope.launch {
                            Offers.setCal(ctx, calId); Offers.setDur(ctx, dur)
                            val id = withContext(Dispatchers.IO) { Offers.create(ctx, name.trim(), phone, calId, chosen.toList(), expiry, mtitle.trim()) }
                            busy = false
                            if (id == null) { Toast.makeText(ctx, "לא הצלחתי לחסום את השעות ביומן", Toast.LENGTH_LONG).show(); return@launch }
                            savedId = id; sendAsk = true
                        }
                    },
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp).height(52.dp),
                    enabled = !busy && chosen.isNotEmpty() && mtitle.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF25D366))
                ) { Text(if (chosen.isEmpty()) "בחר/י לפחות מועד אחד" else if (mtitle.isBlank()) "כתוב/י כותרת לפגישה" else "שמירת ההצעה וחסימת ${chosen.size} מועדים", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
    if (sendAsk) {
        var mode by remember { mutableStateOf(0) }   // 0 template, 1 free text, 2 link to choose a time
        var freeText by remember { mutableStateOf("") }
        var tplText by remember { mutableStateOf(msg) }
        var linkText by remember { mutableStateOf(Offers.linkTemplate(ctx).replace("{שם}", name.trim())) }
        var sending by remember { mutableStateOf(false) }
        val text = when (mode) { 1 -> freeText; 2 -> linkText; else -> tplText }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("ההצעה נשמרה ✓") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("לשלוח אותה גם בוואטסאפ" + (if (name.isNotBlank()) " ל$name" else "") + "?")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(mode == 0, { mode = 0 }, label = { Text("מתבנית") })
                        FilterChip(mode == 1, { mode = 1 }, label = { Text("חופשית") })
                        FilterChip(mode == 2, { mode = 2 }, label = { Text("🔗 קישור לבחירה") })
                    }
                    if (mode == 2) Text("הנמען יקבל קישור, יבחר מועד או ״אף מועד לא מתאים״, והפגישה תתעדכן ביומן" + (if (Offers.autoConfirm(ctx)) " אוטומטית." else " אחרי שתאשר/י בהתראה."), fontSize = 12.sp, color = Color.Gray)
                    OutlinedTextField(text, { when (mode) { 1 -> freeText = it; 2 -> linkText = it; else -> tplText = it } }, Modifier.fillMaxWidth().heightIn(min = 140.dp),
                        placeholder = { Text("כתוב/י את ההודעה…") },
                        textStyle = TextStyle(fontSize = 15.sp, textDirection = TextDirection.Content))
                    if (mode == 2) Text("{קישור} יוחלף בקישור האישי.", fontSize = 12.sp, color = Color.Gray)
                    if (phone.isBlank()) Text("לא הוזן טלפון – אפשר לבחור איש קשר ולשלוח משם בהמשך מרשימת ההצעות.", fontSize = 12.sp, color = Color.Gray)
                }
            },
            confirmButton = {
                TextButton({
                    if (mode != 2) { Offers.sendWhatsApp(ctx, phone, text); sendAsk = false; onDone() }
                    else {
                        sending = true
                        scope.launch {
                            val url = savedId?.let { Offers.createLink(ctx, it, name.trim(), mtitle.trim(), chosen.toList(), expiry) }
                            sending = false
                            if (url == null) { Toast.makeText(ctx, "יצירת הקישור נכשלה: " + Offers.linkError, Toast.LENGTH_LONG).show(); return@launch }
                            Offers.sendWhatsApp(ctx, phone, if (text.contains("{קישור}")) text.replace("{קישור}", url) else text.trimEnd() + "\n" + url)
                            sendAsk = false; onDone()
                        }
                    }
                }, enabled = !sending && text.isNotBlank() && phone.isNotBlank()) { Text(if (sending) "יוצר קישור…" else "שלח בוואטסאפ", color = Color(0xFF25D366), fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton({ sendAsk = false; onDone() }, enabled = !sending) { Text("לא, רק לשמור") } }
        )
    }
    if (showTpl) TemplateDialog(tpl, onClose = { showTpl = false }) { t -> tpl = t; msgEdited = false; showTpl = false }
}

@Composable
private fun TemplateDialog(cur: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    val ctx = LocalContext.current
    var t by remember { mutableStateOf(cur) }
    var title by remember { mutableStateOf(Offers.titleTemplate(ctx)) }
    AlertDialog(
        onDismissRequest = onClose, title = { Text("תבנית ההודעה") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("אפשר לשנות הכול. המילים בסוגריים מוחלפות אוטומטית:\n{שם} – שם האדם\n{מועדים} – רשימת השעות שבחרת\n{תוקף} – ״עד מחר בשעה 12:00״ (ריק אם אין תוקף)", fontSize = 13.sp)
                OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp), textStyle = TextStyle(fontSize = 14.sp, textDirection = TextDirection.Content))
                Text("כותרת הפגישה ביומן אחרי אישור:", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true)
                var auto by remember { mutableStateOf(Offers.autoConfirm(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("קישור לבחירת מועד", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(if (auto) "אישור אוטומטי: כשהנמען בוחר מועד, הפגישה נקבעת ביומן ללא שאלה." else "אישור ידני: תקבל/י התראה עם כפתור אישור לפני שהפגישה נקבעת.", fontSize = 12.sp, color = Color.Gray)
                    }
                    Switch(auto, { auto = it; Offers.setAutoConfirm(ctx, it) })
                }
                TextButton({ t = Offers.DEF_TEMPLATE; title = Offers.DEF_TITLE }) { Text("↺ חזרה לברירת המחדל") }
            }
        },
        confirmButton = { TextButton({ Offers.setTemplate(ctx, t); Offers.setTitleTemplate(ctx, title); onSave(t) }) { Text("שמירה") } },
        dismissButton = { TextButton(onClose) { Text("ביטול") } }
    )
}

/** open offers: confirm the time that was picked, extend, resend or free the held times */
@Composable
fun OffersScreen(focus: String?, cals: List<Cal>, onNew: () -> Unit, onClose: () -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler { onClose() }
    var tick by remember { mutableStateOf(0) }
    var offers by remember { mutableStateOf<List<Offer>?>(null) }
    LaunchedEffect(tick) { offers = withContext(Dispatchers.IO) { Offers.load(ctx) } }
    var confirmAsk by remember { mutableStateOf<Pair<Offer, OfferSlot>?>(null) }
    var editAsk by remember { mutableStateOf<Offer?>(null) }
    var releaseAsk by remember { mutableStateOf<Offer?>(null) }
    var pasted by remember { mutableStateOf<List<Pair<Offer, OfferSlot>>?>(null) }
    fun changed() { tick++; onChanged() }
    fun io(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { block() }; changed() }

    Surface(Modifier.fillMaxSize(), color = Color(0xFFF7F7FA)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(HOLD).statusBarsPadding().height(58.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.Default.Close, "סגירה", tint = Color.White) }
                Text("הצעות פגישה", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onNew) { Text("+ הצעה חדשה", color = Color.White, fontWeight = FontWeight.Bold) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val list = offers
                if (list != null && list.isNotEmpty()) OutlinedButton({
                    val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                    if (text.isBlank()) Toast.makeText(ctx, "העתק/י קודם את התשובה מוואטסאפ (לחיצה ארוכה ← העתקה)", Toast.LENGTH_LONG).show()
                    else {
                        val m = Offers.match(text, list)
                        if (m.isEmpty()) Toast.makeText(ctx, "לא זיהיתי בתשובה שעה מהשעות שהוצעו – אשר/י ידנית", Toast.LENGTH_LONG).show()
                        else if (m.size == 1) confirmAsk = m[0] else pasted = m
                    }
                }, Modifier.fillMaxWidth()) { Text("📋 הדבקת תשובה מוואטסאפ") }
                when {
                    list == null -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("⏳", fontSize = 44.sp)
                        Text("אין הצעות פתוחות", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = OINK)
                        Text("כשתציע/י שעות למישהו הן יופיעו כאן עד שיאשרו", fontSize = 14.sp, color = Color.Gray)
                        Spacer(Modifier.height(14.dp))
                        Button(onNew, colors = ButtonDefaults.buttonColors(containerColor = HOLD)) { Text("הצעת פגישה חדשה") }
                    }
                    else -> list.forEach { o -> OfferCard(o, o.id == focus,
                        onConfirm = { s -> confirmAsk = o to s },
                        onReleaseSlot = { s -> io { Offers.releaseSlot(ctx, o, s) } },
                        onEdit = { editAsk = o },
                        onExtend = { io { Offers.extend(ctx, o, 24) }; Toast.makeText(ctx, "התוקף הוארך ביום", Toast.LENGTH_SHORT).show() },
                        onResend = { Offers.sendWhatsApp(ctx, o.phone, Offers.buildMessage(Offers.template(ctx), if (o.name == o.title) "" else o.name, o.slots.map { it.begin to it.end }, o.expiry)) },
                        onRelease = { releaseAsk = o }) }
                }
            }
        }
    }
    editAsk?.let { o ->
        var en by remember(o.id) { mutableStateOf(if (o.name == o.title) "" else o.name) }
        var ep by remember(o.id) { mutableStateOf(o.phone) }
        var et by remember(o.id) { mutableStateOf(o.title) }
        var eExp by remember(o.id) { mutableStateOf(o.expiry) }
        val eSlots = remember(o.id) { mutableStateListOf<Triple<Long, Long, Long>>().also { l -> o.slots.sortedBy { it.begin }.forEach { l.add(Triple(it.evId, it.begin, it.end)) } } }
        val zn = ZoneId.systemDefault()
        fun pickDay(cur: Long, then: (Long) -> Unit) {
            val d = java.time.Instant.ofEpochMilli(cur).atZone(zn).toLocalDate()
            DatePickerDialog(ctx, { _, y, mo, dd -> then(ms(LocalDate.of(y, mo + 1, dd), java.time.Instant.ofEpochMilli(cur).atZone(zn).toLocalTime())) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
        }
        fun pickTime(cur: Long, then: (Long) -> Unit) {
            val z = java.time.Instant.ofEpochMilli(cur).atZone(zn)
            TimePickerDialog(ctx, { _, h, mi -> then(ms(z.toLocalDate(), LocalTime.of(h, mi))) }, z.hour, z.minute, true).show()
        }
        fun tm(x: Long) = java.time.Instant.ofEpochMilli(x).atZone(zn).let { "%02d:%02d".format(it.hour, it.minute) }
        AlertDialog(
            onDismissRequest = { editAsk = null }, title = { Text("עריכת הצעה") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(et, { et = it }, Modifier.fillMaxWidth(), label = { Text("כותרת הפגישה (חובה)") }, singleLine = true, isError = et.isBlank())
                    OutlinedTextField(en, { en = it }, Modifier.fillMaxWidth(), label = { Text("למי (שם) (רשות)") }, singleLine = true)
                    OutlinedTextField(ep, { ep = it }, Modifier.fillMaxWidth(), label = { Text("טלפון לוואטסאפ (רשות)") }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
                    Text("מועדים מוצעים", fontWeight = FontWeight.Bold, color = OINK)
                    eSlots.forEachIndexed { i, (ev, b, e) ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SOFT).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton({ pickDay(b) { nb -> val len = e - b; eSlots[i] = Triple(ev, nb, nb + len) } }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text(Offers.dayText(b), fontSize = 13.sp, maxLines = 1) }
                                if (eSlots.size > 1) IconButton({ eSlots.removeAt(i) }, Modifier.size(36.dp)) { Icon(Icons.Default.Close, "הסרת המועד", Modifier.size(18.dp), tint = Color.Gray) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton({ pickTime(b) { nb -> val len = e - b; eSlots[i] = Triple(ev, nb, nb + len) } }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("התחלה " + tm(b), fontSize = 13.sp) }
                                OutlinedButton({ pickTime(e) { ne -> if (ne > b) eSlots[i] = Triple(ev, b, ne) else Toast.makeText(ctx, "הסיום חייב להיות אחרי ההתחלה", Toast.LENGTH_SHORT).show() } }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("סיום " + tm(e), fontSize = 13.sp) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(30, 45, 60, 90).forEach { m -> TextButton({ eSlots[i] = Triple(ev, b, b + m * 60_000L) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                    Text(if (m < 60) "$m דק׳" else if (m == 60) "שעה" else "שעה וחצי", fontSize = 12.sp, fontWeight = if ((e - b) / 60_000L == m.toLong()) FontWeight.Bold else FontWeight.Normal) } }
                            }
                        }
                    }
                    OutlinedButton({
                        val last = eSlots.maxByOrNull { it.second }!!
                        val nb = last.second + 86_400_000L
                        eSlots.add(Triple(-1L, nb, nb + (last.third - last.second)))
                    }, Modifier.fillMaxWidth()) { Text("＋ הוספת מועד") }
                    Text("תוקף ההצעה", fontWeight = FontWeight.Bold, color = OINK)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton({
                            val base = if (eExp > 0) eExp else System.currentTimeMillis() + 86_400_000L
                            pickDay(base) { d -> pickTime(d) { t -> eExp = t } }
                        }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text(if (eExp > 0) "עד " + Offers.expiryText(eExp) else "ללא תוקף – בחר/י", fontSize = 13.sp) }
                        if (eExp > 0) TextButton({ eExp = 0L }) { Text("ללא תוקף") }
                    }
                }
            },
            confirmButton = { TextButton({
                val n = en.trim(); val ph = ep.trim(); val t = et.trim(); val sl = eSlots.toList(); val ex = eExp; editAsk = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Offers.applyEdit(ctx, o, n, ph, t, ex, sl) }
                    Toast.makeText(ctx, if (ok) "ההצעה עודכנה" else "חלק מהשינויים לא נשמרו ביומן", Toast.LENGTH_SHORT).show()
                    changed()
                }
            }, enabled = et.isNotBlank()) { Text("שמירה") } },
            dismissButton = { TextButton({ editAsk = null }) { Text("ביטול") } }
        )
    }
    confirmAsk?.let { (o, s) ->
        var title by remember(o.id, s.evId) { mutableStateOf(o.title.ifBlank { Offers.eventTitle(ctx, o.name) }) }
        AlertDialog(
            onDismissRequest = { confirmAsk = null },
            title = { Text("✅ אישור מועד") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${o.name} – ${Offers.slotText(s.begin, s.end)}", fontWeight = FontWeight.Bold)
                    if (o.slots.size > 1) Text("שאר ${o.slots.size - 1} המועדים שהצעת ישתחררו ביומן.", fontSize = 13.sp)
                    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("כותרת הפגישה") }, singleLine = true)
                    Text("יומן: " + (cals.firstOrNull { it.id == o.calId }?.name ?: ""), fontSize = 12.sp, color = Color.Gray)
                    OutlinedButton({
                        // confirm this time, then open the event in the full editor (place, guests, reminders, description ...)
                        val t = title; confirmAsk = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Offers.confirm(ctx, o, s, t) }
                            Toast.makeText(ctx, if (ok) "הפגישה נקבעה – אפשר לערוך את פרטיה" else "לא הצלחתי לעדכן את היומן", Toast.LENGTH_SHORT).show()
                            changed()
                            if (ok) { PendingOpen.evBegin = s.begin; PendingOpen.editEvId = s.evId; onClose() }
                        }
                    }, Modifier.fillMaxWidth()) { Text("קביעה ועריכת פרטי האירוע…") }
                }
            },
            confirmButton = {
                TextButton({
                    val t = title; confirmAsk = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Offers.confirm(ctx, o, s, t) }
                        Toast.makeText(ctx, if (ok) "הפגישה נקבעה ביומן" else "לא הצלחתי לעדכן את היומן", Toast.LENGTH_SHORT).show()
                        changed()
                    }
                }) { Text("קביעת הפגישה") }
            },
            dismissButton = { TextButton({ confirmAsk = null }) { Text("ביטול") } }
        )
    }
    pasted?.let { m ->
        AlertDialog(onDismissRequest = { pasted = null }, title = { Text("איזה מועד נבחר?") },
            text = {
                Column {
                    m.forEach { (o, s) ->
                        Text("${o.name} · ${Offers.slotText(s.begin, s.end)}", Modifier.fillMaxWidth().clickable { pasted = null; confirmAsk = o to s }.padding(vertical = 10.dp), fontSize = 15.sp)
                    }
                }
            },
            confirmButton = { TextButton({ pasted = null }) { Text("ביטול") } })
    }
    releaseAsk?.let { o ->
        AlertDialog(onDismissRequest = { releaseAsk = null }, title = { Text("שחרור השעות") },
            text = { Text("למחוק מהיומן את ${o.slots.size} המועדים שהוצעו ל${o.name}?") },
            confirmButton = { TextButton({ releaseAsk = null; io { Offers.release(ctx, o) } }) { Text("שחרור", color = WARN) } },
            dismissButton = { TextButton({ releaseAsk = null }) { Text("ביטול") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfferCard(o: Offer, focused: Boolean, onEdit: () -> Unit, onConfirm: (OfferSlot) -> Unit, onReleaseSlot: (OfferSlot) -> Unit, onExtend: () -> Unit, onResend: () -> Unit, onRelease: () -> Unit) {
    val expired = o.expired()
    Surface(shape = RoundedCornerShape(12.dp), color = Color.White, shadowElevation = 2.dp,
        border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) HOLD else Color(0xFFE3E0EC))) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(o.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = OINK, modifier = Modifier.weight(1f))
                Text(
                    when { o.expiry <= 0 -> "ללא תוקף"; expired -> "פג תוקף"; else -> "עד " + Offers.expiryText(o.expiry) },
                    fontSize = 12.sp, color = if (expired) Color.White else HOLD,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (expired) WARN else SOFT).padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            if (o.phone.isNotBlank()) Text("📱 ${o.phone}", fontSize = 13.sp, color = Color.Gray)
            o.slots.forEach { s ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(SOFT).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Offers.slotText(s.begin, s.end), fontSize = 15.sp, color = OINK, modifier = Modifier.weight(1f))
                    TextButton({ onConfirm(s) }) { Text("✅ אושר", color = OK_GREEN, fontWeight = FontWeight.Bold) }
                    if (o.slots.size > 1) IconButton({ onReleaseSlot(s) }, Modifier.size(36.dp)) { Icon(Icons.Default.Close, "שחרור המועד", Modifier.size(18.dp), tint = Color.Gray) }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onEdit, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("✏️ עריכה", maxLines = 1, softWrap = false) }
                TextButton(onResend, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("📤 שליחה שוב", maxLines = 1, softWrap = false) }
                TextButton(onExtend, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("⏱ +יום", maxLines = 1, softWrap = false) }
                TextButton(onRelease, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("שחרור הכול", color = WARN, maxLines = 1, softWrap = false) }
            }
        }
    }
}
