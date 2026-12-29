package com.ilan.reminders

import android.Manifest
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class MainActivity : androidx.fragment.app.FragmentActivity() {
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("newNote", false)) { intent.removeExtra("newNote"); PendingOpen.newNote = true }
        takeEvent(this, intent)
        takeTranscript(this, intent)
        takeShare(this, intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runCatching { Backup.schedule(this) }
        if (intent.getBooleanExtra("newNote", false)) { intent.removeExtra("newNote"); PendingOpen.newNote = true }
        takeEvent(this, intent)
        takeTranscript(this, intent)
        takeShare(this, intent)
        setContent { AppTheme { Home() } }
        // while the app is on screen: pull web changes right away and then every 15 seconds
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    if (Sync.configured(this@MainActivity)) { Sync.syncNow(this@MainActivity); runCatching { Offers.pollLinks(this@MainActivity) } }
                    delay(15_000)
                }
            }
        }
    }
}

/** Text received through the system "Share" menu; shown as a new note. */
object PendingShare { var text by mutableStateOf<String?>(null) }

/** A transcribed voice message sent from the transcription screen: open it as a note, a new reminder or a new event. */
private fun takeTranscript(c: Context, i: Intent) {
    when (i.action) {
        "com.ilan.reminders.NEW_NOTE" -> { i.action = Intent.ACTION_MAIN; PendingOpen.newNote = true }
        "com.ilan.reminders.NEW_EVENT" -> { i.action = Intent.ACTION_MAIN; PendingOpen.evText = "" }
        "com.ilan.reminders.NEW_TASK" -> { i.action = Intent.ACTION_MAIN; PendingOpen.task = newTask(c) }
    }
    val noteId = i.getLongExtra("trNote", Long.MIN_VALUE)
    if (noteId != Long.MIN_VALUE) { i.removeExtra("trNote"); PendingOpen.noteId = noteId }
    i.getStringExtra("trTask")?.let { text ->
        i.removeExtra("trTask")
        val defTime = runCatching { java.time.LocalTime.parse(c.getSharedPreferences("app", Context.MODE_PRIVATE).getString("defTime", "") ?: "") }
            .getOrDefault(java.time.LocalTime.of(9, 0))
        val v = VoiceParse.parse(text, ZonedDateTime.now(), defTime)
        val base = newTask(c)
        PendingOpen.task = base.copy(title = Transcripts.shortTitle(v.title.ifBlank { text }), notes = text,
            triggerAt = v.at?.toInstant()?.toEpochMilli() ?: base.triggerAt)
    }
    i.getStringExtra("trEvent")?.let { i.removeExtra("trEvent"); PendingOpen.evText = it }
    takeGallery(c, i)
}

private fun uriExtra(i: Intent, key: String): Uri? =
    if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(key, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(key)

/** From גלריה+: a screenshot → new diary event (text read on the phone), photos → new reminder with them as a PDF */
private fun takeGallery(c: Context, i: Intent) {
    val app = c.applicationContext
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    uriExtra(i, "evImage")?.let { u ->
        i.removeExtra("evImage")
        android.widget.Toast.makeText(app, "קורא את הטקסט מהתמונה…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val text = GalleryLink.ocr(app, u)
            main.post {
                if (text.isBlank()) android.widget.Toast.makeText(app, "לא נמצא טקסט בתמונה — אפשר למלא ידנית", android.widget.Toast.LENGTH_LONG).show()
                PendingOpen.evDesc = text.ifBlank { null }
                PendingOpen.evText = GalleryLink.bestSnippet(text)
            }
        }.start()
    }
    val imgs: List<Uri> = (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra("taskImages", Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>("taskImages")).orEmpty()
    if (imgs.isNotEmpty()) {
        i.removeExtra("taskImages")
        val title = i.getStringExtra("taskTitle").orEmpty().ifBlank { "תמונה מהגלריה" }
        i.removeExtra("taskTitle")
        Thread {
            val f = GalleryLink.imagesToPdf(app, imgs, title)
            val base = newTask(app)
            main.post {
                PendingOpen.task = base.copy(title = title, docs = if (f != null) DocLinks.encode(listOf(DocLink("doc", f.name))) else "")
                if (f == null) android.widget.Toast.makeText(app, "לא הצלחתי לצרף את התמונות", android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }
}

/** A Word / PDF file opened from another app ("Open with" or Share). */
private fun takeEvent(c: Context, i: Intent) {
    i.getStringExtra("openOffers")?.let { i.removeExtra("openOffers"); PendingOpen.offers = it }
    i.getStringExtra("openFilter")?.let { f ->
        i.removeExtra("openFilter")
        PendingOpen.taskFilter = if (f == "overdue") OVERDUE else TODAY
    }
    val tid = i.getLongExtra("openTask", Long.MIN_VALUE)
    if (tid != Long.MIN_VALUE) {
        i.removeExtra("openTask")
        val app = c.applicationContext
        // tapping the reminder: stop the sound and vibration at once (the reminder itself stays, to be edited)
        Thread { runCatching { Notifier.noteHandled(app, tid); Notifier.dismissReminder(app, tid) } }.start()
        Thread {
            val t = runCatching { kotlinx.coroutines.runBlocking { AppDb.get(app).dao().get(tid) } }.getOrNull()
            if (t != null) android.os.Handler(android.os.Looper.getMainLooper()).post { PendingOpen.task = t }
        }.start()
    }
    val id = i.getLongExtra("evId", Long.MIN_VALUE)
    if (id == Long.MIN_VALUE) return
    PendingOpen.evBegin = i.getLongExtra("evBegin", 0L); PendingOpen.evId = id
    runCatching { NotificationManagerCompat.from(c).cancel(i.getIntExtra("evNid", 0)) }
    i.removeExtra("evId"); i.removeExtra("evBegin"); i.removeExtra("evNid")
}

object PendingOpen {
    var evId by mutableStateOf<Long?>(null)
    var evBegin by mutableStateOf(0L)
    var editEvId by mutableStateOf<Long?>(null)     // meeting offer confirmed with "edit details": open that event straight in the full editor
    var file by mutableStateOf<java.io.File?>(null)
    var noteId by mutableStateOf<Long?>(null)
    var task by mutableStateOf<Task?>(null)
    var newNote by mutableStateOf(false)   // quick-note widget
    var template by mutableStateOf<String?>(null)   // HTML for a new Word document (note exported to Word)
    var evText by mutableStateOf<String?>(null)     // transcribed voice message -> new diary event
    var scanBlobs by mutableStateOf<List<ByteArray>?>(null)   // images shared from the gallery -> straight into the scan editor
    var taskFilter by mutableStateOf<Long?>(null)   // home hub / widget: open the reminder list on "today" or "overdue"
    var offers by mutableStateOf<String?>(null)     // expired-offer notification: open the meeting offers list ("" = no highlight)
    var evDesc by mutableStateOf<String?>(null)     // full text read from a screenshot (גלריה+) → description of the new event
    var evAttach by mutableStateOf<List<Uri>?>(null) // pictures / documents shared to "אירוע חדש ביומן" → attachments of a new event
}

private fun takeShare(ctx: Context, i: Intent?) {
    if (i == null) return
    // Share → "אירוע חדש ביומן · סדר יום": the shared pictures / documents become attachments of a new diary event
    if ((i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE) && i.component?.className?.endsWith(".ShareToEvent") == true) {
        val uris: List<Uri> = if (i.action == Intent.ACTION_SEND_MULTIPLE)
            (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty()
        else listOfNotNull(if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        val subj = i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        i.action = Intent.ACTION_MAIN
        val app = ctx.applicationContext
        Thread {
            // copy now: the permission to read a shared file ends with the sharing session
            val dir = java.io.File(app.cacheDir, "share-event").apply { mkdirs() }
            val files = uris.mapNotNull { u ->
                runCatching {
                    val name = EventAtt.nameOf(app, u).replace('/', '_')
                    val f = java.io.File(dir, System.currentTimeMillis().toString() + "_" + name)
                    app.contentResolver.openInputStream(u)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                    Uri.fromFile(f)
                }.getOrNull()
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (files.isEmpty()) android.widget.Toast.makeText(app, "לא הצלחתי לקרוא את הקובץ", android.widget.Toast.LENGTH_SHORT).show()
                else { PendingOpen.evAttach = files; PendingOpen.evText = ""; if (subj.isNotBlank()) PendingOpen.evDesc = subj }
            }
        }.start()
        return
    }
    if ((i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE) && i.type?.startsWith("image/") == true) {
        val uris: List<Uri> = if (i.action == Intent.ACTION_SEND_MULTIPLE)
            (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty()
        else listOfNotNull(if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        i.action = Intent.ACTION_MAIN
        val app = ctx.applicationContext
        Thread {
            val blobs = uris.mapNotNull { u -> runCatching { app.contentResolver.openInputStream(u)!!.use { it.readBytes() } }.getOrNull() }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (blobs.isNotEmpty()) PendingOpen.scanBlobs = blobs
                else android.widget.Toast.makeText(app, "לא נמצאו תמונות", android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
        return
    }
    val fileUri: Uri? = when (i.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND ->
            if (i.type?.startsWith("text/") == true) null
            else if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }
    if (fileUri != null) {
        i.action = Intent.ACTION_MAIN
        val app = ctx.applicationContext
        val refPkg = runCatching { (ctx as? android.app.Activity)?.referrer?.host }.getOrNull()
        val label = when (refPkg) {
            null, "", app.packageName -> ""
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            "com.google.android.gm" -> "Gmail"
            else -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(refPkg, 0)).toString() }.getOrDefault("")
        }
        Thread {
            val f = Docs.import(app, fileUri)
            if (f != null && label.isNotBlank()) Docs.setSource(app, f.name, label)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (f != null) PendingOpen.file = f
                else android.widget.Toast.makeText(app, "אי אפשר לפתוח את הקובץ הזה", android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
        return
    }
    if (i.action != Intent.ACTION_SEND) return
    val t = i.getStringExtra(Intent.EXTRA_TEXT)
    val subj = i.getStringExtra(Intent.EXTRA_SUBJECT)
    val all = listOfNotNull(subj?.takeIf { it.isNotBlank() && t?.contains(it) != true }, t).joinToString("\n")
    if (all.isNotBlank()) PendingShare.text = all
    i.action = Intent.ACTION_MAIN
}

private val BUCKETS = listOf("באיחור", "היום", "מחר", "השבוע", "בהמשך", "הושלמו")
private val SEED = listOf("אישי" to 0xFF6366F1, "עבודה" to 0xFF0EA5E9, "משפחה" to 0xFFF59E0B, "בריאות" to 0xFF10B981)

private fun bucket(t: Task, now: Long): Int {
    if (t.done) return 5
    if (t.alertMode == "NONE") return 6   // list-only reminders have no time: no "overdue", no day groups
    if ((t.repeat == "NONE" || (t.repeat == "LIST" && t.fired)) && t.triggerAt < now) return 0
    val today = LocalDate.now()
    val d = Instant.ofEpochMilli(t.triggerAt).atZone(ZoneId.systemDefault()).toLocalDate()
    return when {
        d <= today -> 1
        d == today.plusDays(1) -> 2
        d < today.plusDays(7) -> 3
        else -> 4
    }
}

private const val NO_ALERT = -1L
private const val TODAY = -2L
private const val IMPORTANT = -3L
private const val RECURRING = -4L
private const val OVERDUE = -5L   // opened from the home hub: only overdue reminders
private val Task.isRecurring get() = alertMode != "NONE" && repeat != "NONE"

/** Default time for new reminders: the "defTime" setting (HH:mm), today or tomorrow if already past; otherwise the next full hour. */
fun defaultTriggerAt(c: Context): Long {
    val p = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    val dt = p.getString("defTime", "") ?: ""
    val parsed = runCatching { java.time.LocalTime.parse(dt) }.getOrNull()
    val now = ZonedDateTime.now()
    if (parsed == null) return now.plusHours(1).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
    var z = now.with(parsed).withSecond(0).withNano(0)
    if (!z.isAfter(now)) z = z.plusDays(1)
    return z.toInstant().toEpochMilli()
}

fun defaultCategory(c: Context): Long = c.getSharedPreferences("app", Context.MODE_PRIVATE).getLong("defCat", 0L)

internal fun newTask(c: Context, noAlert: Boolean = false): Task {
    val vib = c.getSharedPreferences("app", Context.MODE_PRIVATE).getString("defVibration", "STRONG") ?: "STRONG"
    return Task(title = "", triggerAt = defaultTriggerAt(c), vibration = vib, categoryId = defaultCategory(c),
        alertMode = if (noAlert) "NONE" else "ONCE")
}

private fun fullScreenOk(c: Context) =
    android.os.Build.VERSION.SDK_INT < 34 || c.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()

private fun batteryOk(c: Context) =
    c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Root(onOpenNotes: () -> Unit = {}, onOpenDocs: () -> Unit = {}, onOpenDiary: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val dao = remember { AppDb.get(ctx).dao() }
    val allTasks by dao.all().collectAsState(initial = emptyList())
    val tasks = remember(allTasks) { allTasks.filter { it.deletedAt == 0L } }
    val trash = remember(allTasks) { allTasks.filter { it.deletedAt > 0L } }
    var showTrash by remember { mutableStateOf(false) }
    var showNewList by remember { mutableStateOf(false) }
    var renameList by remember { mutableStateOf<String?>(null) }
    var deleteList by remember { mutableStateOf<String?>(null) }
    var showMove by remember { mutableStateOf(false) }
    var listFilter by remember { mutableStateOf<String?>(null) }
    val lists = remember(tasks) { tasks.filter { it.alertMode == "NONE" }.map { it.listName.trim() }.filter { it.isNotEmpty() }.distinct().sorted() }
    val categories by dao.categories().collectAsState(initial = emptyList())
    var editor by remember { mutableStateOf<Task?>(null) }
    var filter by remember { mutableStateOf<Long?>(null) }
    PendingOpen.taskFilter?.let { filter = it; PendingOpen.taskFilter = null }
    var showSettings by remember { mutableStateOf(false) }
    var showCats by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    var bigAsk by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var showBulkSchedule by remember { mutableStateOf(false) }
    var showBulkCat by remember { mutableStateOf(false) }
    var showBulkDelete by remember { mutableStateOf(false) }
    var showDone by remember {
        mutableStateOf(ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("showDone", false))
    }
    var showClearDone by remember { mutableStateOf(false) }
    var syncStatus by remember { mutableStateOf(Sync.prefs(ctx).getString("status", "") ?: "") }
    DisposableEffect(Unit) {
        val p = Sync.prefs(ctx)
        val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, k ->
            if (k == "status") syncStatus = sp.getString("status", "") ?: ""
        }
        p.registerOnSharedPreferenceChangeListener(l)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(l) }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    var exportText by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val ok = runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(exportText.toByteArray(Charsets.UTF_8)) } }.isSuccess
            android.widget.Toast.makeText(ctx, if (ok) "הרשימה נשמרה" else "השמירה נכשלה", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) {
            val defTime = runCatching { java.time.LocalTime.parse(ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString("defTime", "") ?: "") }
                .getOrDefault(java.time.LocalTime.of(9, 0))
            val v = VoiceParse.parse(text, ZonedDateTime.now(), defTime)
            val base = newTask(ctx)
            editor = base.copy(title = v.title, triggerAt = v.at?.toInstant()?.toEpochMilli() ?: base.triggerAt)
        }
    }
    fun startVoice() {
        runCatching {
            voiceLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            )
        }
    }
    var lockDlg by remember { mutableStateOf(DbCrypto.isLocked(ctx)) }
    var lockSure by remember { mutableStateOf(false) }
    if (lockDlg) AlertDialog(onDismissRequest = {}, title = { Text("המסד המוצפן לא נפתח") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("מפתח ההצפנה של התזכורות והפתקים אינו זמין (למשל אחרי איפוס מכשיר, שינוי נעילת מסך או תקלה זמנית). לא נמחק ולא שונה דבר.")
            Text("עד שתחליט: האפליקציה פועלת על מסד זמני ריק, והסנכרון והגיבוי נעצרו כדי לא לדרוס נתונים תקינים.")
            Text("אם תתחיל מחדש, נתונים שלא סונכרנו ולא גובו עלולים לא לחזור. הקובץ הישן יישמר ולא יימחק.", fontWeight = FontWeight.Bold)
            TextButton({ lockDlg = false }) { Text("השאר נעול והמשך כרגע") }
        } },
        confirmButton = { TextButton({ AppDb.drop(); (ctx as? Activity)?.recreate() }) { Text("נסה שוב") } },
        dismissButton = { TextButton({ lockSure = true }) { Text("התחל מסד ריק…") } })
    if (lockSure) AlertDialog(onDismissRequest = { lockSure = false }, title = { Text("להתחיל מסד ריק?") },
        text = { Text("הקובץ הישן יישמר בצד. נתונים שלא סונכרנו ולא גובו לא יופיעו באפליקציה. אחרי זה אפשר לשחזר מגיבוי או מהסנכרון.") },
        confirmButton = { TextButton({ lockSure = false; lockDlg = false; DbCrypto.confirmReset(ctx); (ctx as? Activity)?.recreate() }) { Text("כן, התחל מסד ריק") } },
        dismissButton = { TextButton({ lockSure = false }) { Text("ביטול") } })
    var backupWarn by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val ap = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (DbCrypto.state(ctx) == "encrypted" && System.currentTimeMillis() - ap.getLong("backupWarnAt", 0L) > 24L * 3600_000) {
            val last = Backup.autoLast(ctx); val days = (System.currentTimeMillis() - last) / 86_400_000L
            val msg = when { Backup.autoFolder(ctx) == null -> "לא הוגדרה תיקיית גיבוי אוטומטי."; last == 0L -> "עוד לא בוצע גיבוי אוטומטי."; days >= 3 -> "הגיבוי האוטומטי האחרון היה לפני $days ימים."; else -> null }
            if (msg != null) { backupWarn = msg; ap.edit().putLong("backupWarnAt", System.currentTimeMillis()).apply() }
        }
    }
    backupWarn?.let { m -> AlertDialog(onDismissRequest = { backupWarn = null }, title = { Text("אין גיבוי עדכני") },
        text = { Text(m + " אם המפתח המוצפן יאבד, נתונים שלא סונכרנו לא יחזרו. הגדרות ← גיבוי: בחר תיקייה והגדר סיסמה.") },
        confirmButton = { TextButton({ backupWarn = null }) { Text("הבנתי") } }) }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        val act = ctx as? Activity
        if (act?.intent?.getBooleanExtra("new", false) == true) {
            act.intent.removeExtra("new")
            editor = newTask(ctx)
        }
        if (act?.intent?.action == "com.ilan.reminders.VOICE") {
            act.intent.action = Intent.ACTION_MAIN   // so a rotation or return to the app does not start it again
            startVoice()
        }
        val p = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (!p.getBoolean("seeded", false)) {
            SEED.forEach { (n, c) -> dao.addCategory(Category(name = n, color = c)) }
            p.edit().putBoolean("seeded", true).apply()
        }
        Reminders.purgeExpired(ctx)
        Sync.schedulePush(ctx)
        WearBridge.pushList(ctx)
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val pendTask = PendingOpen.task
    LaunchedEffect(pendTask) { if (pendTask != null) { PendingOpen.task = null; editor = pendTask } }
    BackHandler(enabled = editor != null || selected.isNotEmpty() || searching) {
        when {
            editor != null -> editor = null
            selected.isNotEmpty() -> selected = emptySet()
            else -> { searching = false; query = "" }
        }
    }
    val healthy = remember(tick) { NotificationManagerCompat.from(ctx).areNotificationsEnabled() && batteryOk(ctx) && fullScreenOk(ctx) }
    // Android may reset the full-screen permission after an update; ask once per launch and jump straight to the right settings screen
    var fsPrompt by remember { mutableStateOf(!fullScreenOk(ctx)) }
    if (fsPrompt) AlertDialog(
        onDismissRequest = { fsPrompt = false },
        title = { Text("הרשאת התראה במסך מלא כבויה") },
        text = { Text("בלעדיה התזכורות לא יקפצו מעל מסך הנעילה. אנדרואיד מאפס לפעמים את ההרשאה אחרי עדכון. אפשר להפעיל אותה בלחיצה אחת.") },
        confirmButton = {
            TextButton({
                fsPrompt = false
                runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).setData(Uri.parse("package:${ctx.packageName}"))) }
            }) { Text("פתח הגדרות") }
        },
        dismissButton = { TextButton({ fsPrompt = false }) { Text("לא עכשיו") } }
    )

    Box(Modifier.fillMaxSize().background(appBackground())) {
        val e = editor
        if (e != null) {
            Editor(
                initial = e, categories = categories, lists = lists,
                onManageCategories = { showCats = true },
                onBack = { editor = null },
                onSave = { t -> editor = null; scope.launch { Reminders.save(ctx, t) } },
                onDelete = if (e.id != 0L) ({ editor = null; scope.launch { Reminders.delete(ctx, e) } }) else null
            )
        } else {
            val now = System.currentTimeMillis()
            val q = query.trim()
            // "ללא התראה" (filter == -1) is a separate list; "הכל" and the categories hold only reminders with an alert
            val shown = tasks.filter {
                val inList = if (q.isNotEmpty()) true
                else if (filter == NO_ALERT) it.alertMode == "NONE"
                else if (filter == IMPORTANT) it.important
                else if (filter == TODAY) it.alertMode != "NONE" && bucket(it, now) <= 1
                else if (filter == OVERDUE) it.alertMode != "NONE" && bucket(it, now) == 0
                else if (filter == RECURRING) it.isRecurring
                else it.alertMode != "NONE" && !it.isRecurring && (filter == null || it.categoryId == filter)
                (showDone || !it.done) && inList &&
                    (q.isEmpty() || it.title.contains(q, true) || it.notes.contains(q, true))
            }
            val groups = shown.groupBy { bucket(it, now) }.toSortedMap()
            val hasGeneral = tasks.any { it.alertMode == "NONE" && it.listName.isBlank() }
            val lf = listFilter?.takeIf { if (it.isEmpty()) hasGeneral else it in lists }   // selected sub-list (null = all)
            val catById = categories.associateBy { it.id }
            val openNewTask = {
                editor = newTask(ctx, filter == NO_ALERT)
                    .copy(important = filter == IMPORTANT, listName = if (filter == NO_ALERT) (lf ?: "") else "")
            }
            Scaffold(containerColor = Color.Transparent) { pad ->
                Box(Modifier.padding(pad).fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
                        if (selected.isEmpty()) item(key = "tabs") { TabSwitch("tasks", onReminders = {}, onNotes = onOpenNotes, onDocs = onOpenDocs, onDiary = onOpenDiary) }
                        if (selected.isNotEmpty()) item {
                            SelectionBar(
                                selected.size, onClose = { selected = emptySet() },
                                onSchedule = { showBulkSchedule = true }, onCategory = { showBulkCat = true },
                                onDelete = { showBulkDelete = true },
                                onMove = if (tasks.any { it.id in selected && it.alertMode == "NONE" }) ({ showMove = true }) else null
                            )
                        } else item {
                            Row(
                                Modifier.padding(start = 16.dp, end = 24.dp, top = 12.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("תזכורות", style = MaterialTheme.typography.headlineLarge)
                                    val n = shown.count { !it.done }
                                    Text(
                                        if (filter == NO_ALERT) (if (n == 0) "הרשימה ריקה" else "$n פריטים ברשימה ללא התראה")
                                        else if (filter == IMPORTANT) (if (n == 0) "אין תזכורות חשובות" else "$n תזכורות חשובות")
                                        else if (filter == TODAY) (if (n == 0) "אין תזכורות להיום" else "$n תזכורות להיום")
                                        else if (filter == OVERDUE) (if (n == 0) "אין תזכורות באיחור" else "$n תזכורות באיחור")
                                        else if (filter == RECURRING) (if (n == 0) "אין תזכורות חוזרות" else "$n תזכורות חוזרות")
                                        else if (n == 0) "אין תזכורות פעילות" else "$n תזכורות פעילות",
                                        style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant
                                    )
                                    if (Sync.configured(ctx)) {
                                        val syncError = syncStatus.startsWith("❌")
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                                .clickable { if (syncStatus.contains("6MB")) bigAsk = true else showSync = true }
                                                .padding(vertical = 3.dp)
                                                .semantics(mergeDescendants = true) {
                                                    contentDescription = "מצב סנכרון: " + syncStatus.trimStart { !it.isLetterOrDigit() }
                                                }
                                        ) {
                                            Icon(
                                                if (syncError) Icons.Default.Warning else Icons.Default.CheckCircle, null,
                                                Modifier.size(16.dp), tint = if (syncError) cs.error else cs.primary
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                syncStatus.trimStart { !it.isLetterOrDigit() },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (syncError) cs.error else cs.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                Surface(shape = RoundedCornerShape(28.dp), color = cs.surface, shadowElevation = 2.dp) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton({ GlobalSearch.open = true }, Modifier.size(48.dp)) {
                                            Icon(Icons.Default.Search, "חיפוש בכל האפליקציה")
                                        }
                                        Box {
                                            IconButton({ showSettings = true }, Modifier.size(48.dp)) {
                                                Icon(
                                                    if (healthy) AppIcons.Settings else Icons.Default.Warning,
                                                    if (healthy) "הגדרות" else "הגדרות — יש בעיה בהרשאות ההתראות",
                                                    tint = if (healthy) cs.onSurface else cs.error
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (searching) item {
                            OutlinedTextField(
                                query, { query = it }, placeholder = { Text("חיפוש תזכורות") }, singleLine = true,
                                shape = RoundedCornerShape(24.dp),
                                leadingIcon = { Icon(Icons.Default.Search, null) },
                                trailingIcon = {
                                    if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "נקה חיפוש") }
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                        item {
                            val live = tasks.filter { !it.done }
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SummaryTile("היום", live.count { it.alertMode != "NONE" && bucket(it, now) <= 1 }, AppIcons.DateRange, filter == TODAY, Modifier.weight(1f)) {
                                    filter = if (filter == TODAY) null else TODAY
                                }
                                SummaryTile("חוזרות", live.count { it.isRecurring }, AppIcons.Repeat, filter == RECURRING, Modifier.weight(1.15f)) {
                                    filter = if (filter == RECURRING) null else RECURRING
                                }
                                SummaryTile("חשוב", live.count { it.important }, AppIcons.Star, filter == IMPORTANT, Modifier.weight(0.95f)) {
                                    filter = if (filter == IMPORTANT) null else IMPORTANT
                                }
                                SummaryTile("ללא התראה", live.count { it.alertMode == "NONE" }, AppIcons.List, filter == NO_ALERT, Modifier.weight(1.55f)) {
                                    filter = if (filter == NO_ALERT) null else NO_ALERT
                                }
                            }
                        }
                        item {
                            FilterRow {
                                item { FilterChip(filter == null, { filter = null }, label = { Text("הכל") }) }
                                items(categories, key = { it.id }) { c ->
                                    FilterChip(filter == c.id, { filter = c.id }, label = { Text(c.name) }, leadingIcon = { Dot(c.color) })
                                }
                            }
                        }
                        if (filter == NO_ALERT) item {
                            FilterRow {
                                item { FilterChip(lf == null, { listFilter = null }, label = { Text("כל הרשימות") }) }
                                if (hasGeneral && lists.isNotEmpty()) item { FilterChip(lf == "", { listFilter = "" }, label = { Text("כללי") }) }
                                items(lists, key = { "ln$it" }) { n -> FilterChip(lf == n, { listFilter = n }, label = { Text(n) }) }
                                item {
                                    AssistChip(
                                        { showNewList = true }, label = { Text("רשימה חדשה") },
                                        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) }
                                    )
                                }
                            }
                        }
                        val listEmpty = filter == NO_ALERT && lf != null && shown.none { it.listName.trim() == lf }
                        if (shown.isEmpty() || listEmpty) {
                            item {
                                Column(
                                    Modifier.fillParentMaxWidth().padding(horizontal = 32.dp).padding(top = 64.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        when (filter) {
                                            TODAY -> AppIcons.DateRange
                                            RECURRING -> AppIcons.Repeat
                                            IMPORTANT -> AppIcons.Star
                                            NO_ALERT -> AppIcons.List
                                            else -> Icons.Default.CheckCircle
                                        },
                                        null, Modifier.size(48.dp), tint = cs.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                    Text(
                                        when {
                                            q.isNotEmpty() -> "לא נמצאו תוצאות"
                                            filter == TODAY -> "אין תזכורות להיום"
                                            filter == RECURRING -> "אין תזכורות חוזרות"
                                            filter == IMPORTANT -> "אין תזכורות חשובות"
                                            filter == OVERDUE -> "אין תזכורות באיחור"
                                            filter == NO_ALERT -> "הרשימה ריקה"
                                            else -> "אין תזכורות כאן"
                                        },
                                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center
                                    )
                                    Text(
                                        if (q.isNotEmpty()) "נסה מילת חיפוש אחרת, או נקה את החיפוש"
                                        else "אפשר להוסיף תזכורת חדשה בלחיצה אחת",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurfaceVariant, textAlign = TextAlign.Center
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    if (q.isNotEmpty()) {
                                        OutlinedButton({ query = ""; searching = false }) {
                                            Icon(Icons.Default.Close, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("נקה חיפוש")
                                        }
                                    } else {
                                        Button(openNewTask) {
                                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (filter == NO_ALERT) "הוסף פריט" else "הוסף תזכורת")
                                        }
                                    }
                                }
                            }
                        }
                        if (filter == NO_ALERT) {
                            val byList = shown.groupBy { it.listName.trim() }.filterKeys { lf == null || it == lf }
                            val names = byList.keys.filter { it.isNotEmpty() }.sorted() + (if (byList.containsKey("")) listOf("") else emptyList())
                            for (name in names) {
                                val rows = byList[name] ?: continue
                                if (names.size > 1 || name.isNotEmpty() || lf != null) item(key = "l$name") {
                                    ListHeader(
                                        if (name.isEmpty()) "כללי" else name, rows.count { !it.done }, editable = name.isNotEmpty(),
                                        onAdd = { editor = newTask(ctx, true).copy(listName = name) },
                                        onRename = { renameList = name }, onDelete = { deleteList = name },
                                        onShare = {
                                            val label = if (name.isEmpty()) "כללי" else name
                                            ctx.startActivity(Intent.createChooser(
                                                Intent(Intent.ACTION_SEND).setType("text/plain")
                                                    .putExtra(Intent.EXTRA_SUBJECT, label)
                                                    .putExtra(Intent.EXTRA_TEXT, listAsText(label, rows)), null))
                                        },
                                        onSave = {
                                            val label = if (name.isEmpty()) "כללי" else name
                                            exportText = listAsText(label, rows)
                                            exportLauncher.launch("$label.txt")
                                        }
                                    )
                                }
                                items(rows.sortedWith(compareByDescending<Task> { it.important }.thenBy { it.triggerAt }), key = { it.id }) { t ->
                                    TaskCard(
                                        t, catById[t.categoryId], overdue = false, selected = t.id in selected,
                                        onClick = {
                                            if (selected.isNotEmpty()) selected = if (t.id in selected) selected - t.id else selected + t.id
                                            else editor = t
                                        },
                                        onLongClick = { selected = selected + t.id },
                                        onToggle = { scope.launch { Reminders.setDone(ctx, t, !t.done) } }
                                    )
                                }
                            }
                        } else for ((k, list) in groups) {
                            if (k != 6) item(key = "h$k") {
                                val hc = if (k == 0) cs.error else if (k == 1) cs.primary else cs.onSurfaceVariant
                                Row(Modifier.padding(horizontal = 28.dp).padding(top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        BUCKETS[k] + " · " + list.size, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = hc
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Box(Modifier.weight(1f).height(1.dp).background(hc.copy(alpha = 0.30f)))
                                }
                            }
                            items(list.sortedWith(compareByDescending<Task> { it.important }.thenBy { it.triggerAt }), key = { it.id }) { t ->
                                TaskCard(
                                    t, catById[t.categoryId], overdue = k == 0, selected = t.id in selected,
                                    onClick = {
                                        if (selected.isNotEmpty()) selected = if (t.id in selected) selected - t.id else selected + t.id
                                        else editor = t
                                    },
                                    onLongClick = { selected = selected + t.id },
                                    onToggle = { scope.launch { Reminders.setDone(ctx, t, !t.done) } }
                                )
                            }
                        }
                    }

                    Row(
                        Modifier.align(Alignment.BottomCenter)
                            .padding(horizontal = 20.dp, vertical = 16.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // primary action: open the form; voice input is the separate round button beside it
                        Surface(
                            onClick = openNewTask,
                            shape = RoundedCornerShape(32.dp), color = cs.primary, shadowElevation = 10.dp,
                            modifier = Modifier.weight(1f).height(60.dp)
                        ) {
                            Row(
                                Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.Add, null, tint = cs.onPrimary)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (filter == NO_ALERT) "הוסף פריט לרשימה" else "הוסף תזכורת",
                                    style = MaterialTheme.typography.titleMedium, color = cs.onPrimary
                                )
                            }
                        }
                        Surface(
                            onClick = { startVoice() },
                            shape = CircleShape, color = cs.surface, shadowElevation = 10.dp,
                            modifier = Modifier.size(60.dp)
                                .semantics(mergeDescendants = true) { contentDescription = "הוספה קולית" }
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(AppIcons.Mic, null, Modifier.size(28.dp), tint = cs.primary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMove) {
        val sel = tasks.filter { it.id in selected && it.alertMode == "NONE" }
        MoveToListDialog(lists, sel.size, onDismiss = { showMove = false }) { target ->
            showMove = false; selected = emptySet()
            scope.launch { sel.forEach { dao.upsert(it.copy(listName = target).touch()) }; Sync.schedulePush(ctx) }
        }
    }
    if (showNewList) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewList = false },
            title = { Text("רשימה חדשה") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("למשל: קניות") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    showNewList = false
                    editor = newTask(ctx, true).copy(listName = name.trim())
                }) { Text("צור והוסף פריט") }
            },
            dismissButton = { TextButton({ showNewList = false }) { Text("ביטול") } }
        )
    }
    renameList?.let { old ->
        var name by remember { mutableStateOf(old) }
        AlertDialog(
            onDismissRequest = { renameList = null },
            title = { Text("שינוי שם הרשימה") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    renameList = null
                    val n = name.trim()
                    scope.launch {
                        tasks.filter { it.alertMode == "NONE" && it.listName.trim() == old }.forEach { dao.upsert(it.copy(listName = n).touch()) }
                        Sync.schedulePush(ctx)
                    }
                }) { Text("שמור") }
            },
            dismissButton = { TextButton({ renameList = null }) { Text("ביטול") } }
        )
    }
    deleteList?.let { name ->
        val n = tasks.count { it.alertMode == "NONE" && it.listName.trim() == name }
        AlertDialog(
            onDismissRequest = { deleteList = null },
            title = { Text("למחוק את הרשימה \"$name\" ואת $n הפריטים שבה?") },
            text = { Text("הפריטים יעברו לסל המיחזור למשך 30 יום.") },
            confirmButton = {
                TextButton({
                    deleteList = null
                    scope.launch { tasks.filter { it.alertMode == "NONE" && it.listName.trim() == name }.forEach { Reminders.delete(ctx, it) } }
                }) { Text("מחק", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleteList = null }) { Text("ביטול") } }
        )
    }
    if (showSettings) SettingsDialog(tick, categories, top = {
        SettingsGroup("📋 תפריט ראשי") {
            val doneCount = tasks.count { it.done }
            @Composable fun Item(t: String, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, f: () -> Unit) =
                TextButton({ showSettings = false; f() }, Modifier.fillMaxWidth(), enabled = enabled) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (icon != null) Icon(icon, null, Modifier.size(22.dp))
                        else Spacer(Modifier.width(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(t)
                    }
                }
            Item("היום שלי", icon = AppIcons.Home) { TodayView.open = true }
            Item("לוח שנה (תזכורות + יומן)", icon = AppIcons.DateRange) { CalendarView.open = true }
            Item((if (showDone) "הסתר" else "הצג") + " משימות שהושלמו ($doneCount)", icon = Icons.Default.Check) {
                showDone = !showDone
                ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("showDone", showDone).apply()
            }
            Item("נקה משימות שהושלמו", doneCount > 0, Icons.Default.Delete) { showClearDone = true }
            Item("סל מיחזור (${trash.size})", icon = AppIcons.Refresh) { showTrash = true }
            Item("קטגוריות", icon = AppIcons.List) { showCats = true }
            Item("סנכרן עכשיו", icon = AppIcons.Refresh) { scope.launch { Toast.makeText(ctx, Sync.syncNow(ctx), Toast.LENGTH_LONG).show() } }
            Item("סנכרון לענן", icon = AppIcons.Settings) { showSync = true }
        }
    }) { showSettings = false }
    if (showTrash) TrashDialog(
        trash, onDismiss = { showTrash = false },
        onRestore = { t -> scope.launch { Reminders.restore(ctx, t) } },
        onPurge = { t -> scope.launch { Reminders.purge(ctx, t) } },
        onEmpty = { scope.launch { trash.forEach { Reminders.purge(ctx, it) } }; showTrash = false }
    )
    if (showSync) SyncDialog { showSync = false }
    if (bigAsk) AlertDialog(
        onDismissRequest = { bigAsk = false },
        title = { Text("מסמך גדול מדי לסנכרון") },
        text = { Text("מסמכים גדולים מ-6MB נשארים רק בטלפון ולא מגובים בענן. להמשיך להציג את ההערה הזו?") },
        confirmButton = { TextButton({ bigAsk = false }) { Text("השאר") } },
        dismissButton = {
            Row {
                TextButton({ bigAsk = false; showSync = true }) { Text("הגדרות סנכרון") }
                TextButton({ bigAsk = false; Sync.hideBigNote(ctx) }) { Text("הסתר את ההערה") }
            }
        }
    )
    if (showBulkSchedule) {
        val sel = tasks.filter { it.id in selected }
        val init = if (sel.isNotEmpty() && sel.all { it.repeat == "SCHEDULE" } && sel.map { it.schedule() }.distinct().size == 1)
            sel[0].schedule() else emptyMap()
        BulkScheduleDialog(sel.size, init, onDismiss = { showBulkSchedule = false }, onApply = { m ->
            showBulkSchedule = false; selected = emptySet()
            scope.launch {
                sel.forEach {
                    Reminders.save(ctx, it.copy(
                        repeat = "SCHEDULE", slots = encodeSchedule(m), times = "",
                        days = m.keys.fold(0) { a, d -> a or (1 shl d) }
                    ))
                }
            }
        })
    }
    if (showBulkCat) {
        AlertDialog(
            onDismissRequest = { showBulkCat = false },
            title = { Text("קטגוריה ל-${selected.size} תזכורות") },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val choose = { id: Long ->
                        val sel = tasks.filter { it.id in selected }
                        showBulkCat = false; selected = emptySet()
                        scope.launch { sel.forEach { dao.upsert(it.copy(categoryId = id).touch()) }; Sync.schedulePush(ctx) }
                        Unit
                    }
                    FilterChip(false, { choose(0L) }, label = { Text("ללא") })
                    categories.forEach { c -> FilterChip(false, { choose(c.id) }, label = { Text(c.name) }, leadingIcon = { Dot(c.color) }) }
                }
            },
            confirmButton = { TextButton({ showBulkCat = false }) { Text("סגור") } }
        )
    }
    if (showClearDone) {
        AlertDialog(
            onDismissRequest = { showClearDone = false },
            title = { Text("למחוק את כל המשימות שהושלמו (${tasks.count { it.done }})?") },
            confirmButton = {
                TextButton({
                    val done = tasks.filter { it.done }
                    showClearDone = false
                    scope.launch { done.forEach { Reminders.delete(ctx, it) }; Sync.schedulePush(ctx) }
                }) { Text("מחק", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ showClearDone = false }) { Text("ביטול") } }
        )
    }
    if (showBulkDelete) {
        AlertDialog(
            onDismissRequest = { showBulkDelete = false },
            title = { Text("למחוק ${selected.size} תזכורות?") },
            confirmButton = {
                TextButton({
                    val sel = tasks.filter { it.id in selected }
                    showBulkDelete = false; selected = emptySet()
                    scope.launch { sel.forEach { Reminders.delete(ctx, it) } }
                }) { Text("מחק", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ showBulkDelete = false }) { Text("ביטול") } }
        )
    }
    if (showCats) CategoriesDialog(
        categories,
        onAdd = { n, c -> scope.launch { dao.addCategory(Category(name = n, color = c)); Sync.schedulePush(ctx) } },
        onDelete = { c ->
            scope.launch {
                dao.clearCategory(c.id); dao.deleteCategory(c.id)
                if (filter == c.id) filter = null
                Sync.schedulePush(ctx)
            }
        },
        onDismiss = { showCats = false }
    )
}

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onSchedule: () -> Unit, onCategory: () -> Unit, onDelete: () -> Unit, onMove: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp), color = cs.primaryContainer,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.Default.Close, "בטל בחירה") }
                Text("$count נבחרו", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onDelete) { Icon(Icons.Default.Delete, "מחק", tint = cs.error) }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onMove != null) AssistChip(onMove, label = { Text("העבר לרשימה") }, leadingIcon = { Icon(AppIcons.List, null, Modifier.size(18.dp)) })
                AssistChip(onCategory, label = { Text("קטגוריה") }, leadingIcon = { Icon(AppIcons.List, null, Modifier.size(18.dp)) })
                AssistChip(onSchedule, label = { Text("ימים ושעות") }, leadingIcon = { Icon(AppIcons.DateRange, null, Modifier.size(18.dp)) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCard(
    t: Task, cat: Category?, overdue: Boolean, selected: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, onToggle: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(28.dp)
    Surface(
        shape = shape,
        color = if (selected) cs.primaryContainer else cs.surface,
        shadowElevation = 3.dp,
        border = androidx.compose.foundation.BorderStroke(0.6.dp, cs.outline.copy(alpha = 0.35f)),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp).fillMaxWidth()
            .clip(shape).combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 20.dp), verticalAlignment = Alignment.Top) {
            if (t.repeat == "NONE") {
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .background(if (t.done) cs.primary else Color.Transparent)
                        .border(2.dp, if (t.done) cs.primary else cs.outline, CircleShape)
                        .clickable(onClick = onToggle)
                        .semantics { contentDescription = if (t.done) "בטל סימון כהושלם: ${t.title}" else "סמן כהושלם: ${t.title}" },
                    contentAlignment = Alignment.Center
                ) { if (t.done) Icon(Icons.Default.Check, null, tint = cs.onPrimary, modifier = Modifier.size(22.dp)) }
            } else {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).border(2.dp, cs.outline, CircleShape)
                        .semantics { contentDescription = "תזכורת חוזרת" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppIcons.Repeat, null, Modifier.size(20.dp), tint = cs.primary)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (t.important) {
                        Icon(AppIcons.Star, "חשוב", Modifier.size(20.dp), tint = Color(0xFFF59E0B))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        t.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                        textDecoration = if (t.done) TextDecoration.LineThrough else null,
                        color = if (t.done) cs.onSurfaceVariant else cs.onSurface
                    )
                }
                if (t.alertMode != "NONE") Text(
                    (if (t.repeat != "NONE" && !(t.repeat == "LIST" && t.fired)) "הבא: " else "") + whenText(t.triggerAt),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (overdue) cs.error else cs.onSurfaceVariant
                )
                if (!t.done && t.snoozeUntil > System.currentTimeMillis()) {
                    val z = java.time.Instant.ofEpochMilli(t.snoozeUntil).atZone(java.time.ZoneId.systemDefault())
                    Text("(במצב נודניק · נדחה ל-%02d:%02d)".format(z.hour, z.minute),
                        style = MaterialTheme.typography.bodyMedium, color = cs.tertiary, fontWeight = FontWeight.Bold)
                }
                if (t.repeat != "NONE" && t.alertMode != "NONE") {
                    // the circled repeat icon is the single "recurring" marker; this line only adds the schedule
                    var recOpen by remember { mutableStateOf(false) }
                    val rec = recurrenceText(t)
                    if (rec.isNotBlank()) {
                        val multi = rec.contains('\n')
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = multi) { recOpen = !recOpen }
                                .padding(vertical = 4.dp)
                                .semantics {
                                    if (multi) stateDescription = if (recOpen) "פירוט החזרה פתוח" else "פירוט החזרה סגור"
                                }
                        ) {
                            Text(
                                if (recOpen || !multi) rec else rec.substringBefore('\n'),
                                style = MaterialTheme.typography.bodyMedium, color = cs.primary
                            )
                            if (multi) Icon(
                                if (recOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                if (recOpen) "סגור את פירוט החזרה" else "הצג את כל החזרות",
                                Modifier.size(20.dp), tint = cs.primary
                            )
                        }
                    }
                }
                if (t.notes.isNotBlank()) {
                    Text(
                        t.notes, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                if (t.docs.isNotBlank()) DocLinkChips(remember(t.docs) { DocLinks.parse(t.docs) }, Modifier.padding(top = 6.dp))
            }
            if (cat != null) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(cat.color).copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Dot(cat.color, 8)
                    Spacer(Modifier.width(6.dp))
                    Text(cat.name, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** A collapsible settings category: tap the header to open / close it. */
@Composable
fun SettingsGroup(title: String, startOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    val cs = MaterialTheme.colorScheme
    // the title may start with an emoji (kept in the callers): it is shown as a line icon instead
    val sp = title.indexOf(' ')
    val lead = if (sp > 0) title.substring(0, sp) else ""
    val icon = when (lead) {
        "📋" -> AppIcons.List; "🎨" -> AppIcons.Settings; "🔔" -> AppIcons.Notifications; "🏠" -> AppIcons.Home
        "🔒" -> AppIcons.Lock; "💾" -> AppIcons.Refresh; "🛠" -> AppIcons.Build; else -> null
    }
    val label = if (icon != null) title.substring(sp + 1) else title
    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { open = !open }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) { Icon(icon, null, Modifier.size(24.dp), tint = cs.primary); Spacer(Modifier.width(14.dp)) }
                Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 18.sp)
                Icon(if (open) AppIcons.ChevronDown else AppIcons.ChevronLeft, null, Modifier.size(24.dp), tint = cs.primary)
            }
            if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

/** one cell of the status card at the top of the settings */
@Composable
private fun StatusCell(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, bad: Boolean, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(28.dp), tint = if (bad) cs.error else cs.primary)
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1)
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (bad) cs.error else cs.onSurface, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsDialog(tick: Int, categories: List<Category>, top: @Composable ColumnScope.() -> Unit = {}, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val notifOk = remember(tick) { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }
    val battOk = remember(tick) { batteryOk(ctx) }
    val fsOk = remember(tick) { fullScreenOk(ctx) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("הגדרות · v" + (runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val prefs = remember { ctx.getSharedPreferences("app", Context.MODE_PRIVATE) }
                var snooze by remember { mutableIntStateOf(prefs.getInt("snoozeMin", 10)) }
                var showWlog by remember { mutableStateOf(false) }
                run {
                    val enc = DbCrypto.state(ctx) == "encrypted"
                    val last = Backup.autoLast(ctx)
                    val days = (System.currentTimeMillis() - last) / 86_400_000L
                    val backupTxt = if (last == 0L) "לא הוגדר" else if (days == 0L) "היום" else if (days == 1L) "אתמול" else "לפני $days ימים"
                    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(vertical = 14.dp, horizontal = 6.dp)) {
                            StatusCell(AppIcons.Refresh, "סנכרון", if (Sync.configured(ctx)) "מוגדר" else "לא מוגדר", !Sync.configured(ctx), Modifier.weight(1f))
                            StatusCell(if (last == 0L || days >= 3) AppIcons.Warning else AppIcons.Refresh, "גיבוי אחרון", backupTxt, last == 0L || days >= 3, Modifier.weight(1f))
                            StatusCell(AppIcons.Lock, "הצפנה", if (enc) "מוצפן" else "לא תקין", !enc, Modifier.weight(1f))
                        }
                    }
                }
                top()
                SettingsGroup("🎨 מראה ותצוגה") {
                    val appCtx = LocalContext.current
                    Text("גודל טקסט (לא משפיע על סרגל הלשוניות העליון)", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
                        Button({ ThemePrefs.scale = (Math.round((ThemePrefs.scale - 0.05f) * 20f) / 20f).coerceAtLeast(0.7f); ThemePrefs.save(appCtx) }, enabled = ThemePrefs.scale > 0.71f) { Text("−", fontSize = 20.sp) }
                        Text("${Math.round(ThemePrefs.scale * 100)}%", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Button({ ThemePrefs.scale = (Math.round((ThemePrefs.scale + 0.05f) * 20f) / 20f).coerceAtMost(2f); ThemePrefs.save(appCtx) }, enabled = ThemePrefs.scale < 1.99f) { Text("+", fontSize = 20.sp) }
                        TextButton({ ThemePrefs.scale = 1f; ThemePrefs.save(appCtx) }) { Text("איפוס") }
                    }
                    Text("צבע ראשי", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ACCENTS.forEach { (k, a) ->
                            FilterChip(ThemePrefs.accent == k, { ThemePrefs.accent = k; ThemePrefs.save(appCtx) },
                                label = { Text(a[0] as String) },
                                leadingIcon = { Box(Modifier.size(12.dp).clip(CircleShape).background(Color(a[1] as Long))) })
                        }
                    }
                    Text("מצב תצוגה", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("system" to "לפי המכשיר", "light" to "בהיר", "dark" to "כהה").forEach { (k, l) ->
                            FilterChip(ThemePrefs.mode == k, { ThemePrefs.mode = k; ThemePrefs.save(appCtx) }, label = { Text(l) })
                        }
                    }
                    var startToday by remember { mutableStateOf(prefs.getBoolean("startToday", false)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("לפתוח במסך \"היום שלי\"", Modifier.weight(1f))
                        Switch(startToday, { startToday = it; prefs.edit().putBoolean("startToday", it).apply() })
                    }
                }
                SettingsGroup("🔔 התראות וצלצול") {
                    Text("משך הצלצול והרטט", fontWeight = FontWeight.Bold)
                    Text("צלצול בטלפון (חוזר עד שנסגר, עד המשך שנבחר)", style = MaterialTheme.typography.bodySmall)
                    DurationField(prefs, "ringSec")
                    Text("רטט בטלפון", style = MaterialTheme.typography.bodySmall)
                    DurationField(prefs, "vibSec")
                    Text("רטט בשעון", style = MaterialTheme.typography.bodySmall)
                    DurationField(prefs, "wvibSec")
                    Text("נודניק (בדקות)")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 15, 30, 60).forEach { m ->
                            FilterChip(snooze == m, { snooze = m; prefs.edit().putInt("snoozeMin", m).apply() }, label = { Text("$m") })
                        }
                    }
                    Text("התראה חוזרת עד לטיפול (דקות)")
                    var nag by remember { mutableIntStateOf(prefs.getInt("nagMin", 0)) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 2, 5, 10, 15).forEach { m ->
                            FilterChip(nag == m, { nag = m; prefs.edit().putInt("nagMin", m).apply() }, label = { Text(if (m == 0) "כבוי" else "$m") })
                        }
                    }
                    Text("כשפעילה, ההתראה תופיע שוב כל כמה דקות עד שתלחץ על \"הושלמה\" או \"נודניק\" (עד 12 פעמים).", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("ברירת מחדל להתראות חדשות", fontWeight = FontWeight.Bold)
                    var defTime by remember { mutableStateOf(prefs.getString("defTime", "") ?: "") }
                    var pickDefTime by remember { mutableStateOf(false) }
                    if (pickDefTime) TimeWheelDialog(defTime.ifEmpty { "09:00" }, onDismiss = { pickDefTime = false }) {
                        defTime = it; prefs.edit().putString("defTime", it).apply(); pickDefTime = false
                    }
                    Text("שעה לתזכורת חדשה", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(defTime.isEmpty(), { defTime = ""; prefs.edit().putString("defTime", "").apply() }, label = { Text("השעה העגולה הבאה") })
                        FilterChip(defTime.isNotEmpty(), { pickDefTime = true }, label = { Text(if (defTime.isEmpty()) "שעה קבועה…" else defTime) })
                    }
                    var defCat by remember { mutableLongStateOf(prefs.getLong("defCat", 0L)) }
                    Text("קטגוריה לתזכורת חדשה", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(defCat == 0L, { defCat = 0L; prefs.edit().putLong("defCat", 0L).apply() }, label = { Text("ללא") })
                        categories.forEach { c ->
                            FilterChip(defCat == c.id, { defCat = c.id; prefs.edit().putLong("defCat", c.id).apply() },
                                label = { Text(c.name) }, leadingIcon = { Dot(c.color) })
                        }
                    }
                    var defSound by remember { mutableStateOf(prefs.getString("defSound", "") ?: "") }
                    var defVib by remember { mutableStateOf(prefs.getString("defVibration", "STRONG") ?: "STRONG") }
                    val soundPick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
                        if (r.resultCode == Activity.RESULT_OK) {
                            @Suppress("DEPRECATION")
                            val uri = r.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                            defSound = uri?.toString() ?: "silent"
                            prefs.edit().putString("defSound", defSound).apply()
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("צליל", style = MaterialTheme.typography.bodySmall)
                            Text(soundLabel(ctx, defSound).replace("ברירת מחדל של האפליקציה", "ברירת המחדל של המכשיר"))
                        }
                        if (defSound != "silent") TextButton({
                            val uri = if (defSound.isBlank()) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) else Uri.parse(defSound)
                            runCatching { RingtoneManager.getRingtone(ctx, uri).play() }
                        }) { Text("נגן") }
                        TextButton({
                            val cur: Uri? = when (defSound) {
                                "" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                                "silent" -> null
                                else -> Uri.parse(defSound)
                            }
                            soundPick.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION or RingtoneManager.TYPE_ALARM)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, cur)
                            })
                        }) { Text("שנה") }
                    }
                    Text("רטט", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VIBRATIONS.forEach { (k, label) ->
                            FilterChip(defVib == k, {
                                defVib = k; prefs.edit().putString("defVibration", k).apply(); previewVibration(ctx, k)
                            }, label = { Text(label) })
                        }
                    }
                    Text("הצליל חל על תזכורות ללא צליל משלהן; הרטט חל על תזכורות חדשות.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (notifOk) Icons.Default.CheckCircle else Icons.Default.Warning, null,
                            Modifier.size(20.dp),
                            tint = if (notifOk) cs.primary else cs.error
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("התראות מופעלות")
                    }
                    if (!notifOk) Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                    }) { Text("פתח הגדרות התראות") }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (fsOk) Icons.Default.CheckCircle else Icons.Default.Warning, null,
                            Modifier.size(20.dp),
                            tint = if (fsOk) cs.primary else cs.error
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("התראה במסך מלא (מעל מסך הנעילה)")
                    }
                    if (!fsOk) Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                            .setData(Uri.parse("package:${ctx.packageName}")))
                    }) { Text("אפשר התראה במסך מלא") }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (battOk) Icons.Default.CheckCircle else Icons.Default.Warning, null,
                            Modifier.size(20.dp),
                            tint = if (battOk) cs.primary else cs.error
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("סוללה: ללא הגבלה")
                    }
                    if (!battOk) Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${ctx.packageName}")))
                    }) { Text("אפשר ללא הגבלה") }

                    Text("בסמסונג: הגדרות ← סוללה ← הגבלות שימוש ברקע, והוצא את האפליקציה מ-Sleeping apps ו-Deep sleeping apps.")
                }
                SettingsGroup("🏠 מסך בית וסיכום בוקר") {
                    var hubLinks by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().clickable { hubLinks = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("מסך בית – פתיחת אפליקציות")
                            Text("איזו אפליקציה מותקנת נפתחת מכל כפתור במסך הבית ובווידג'ט", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (hubLinks) HubLinksDialog { hubLinks = false }
                    HorizontalDivider()
                    var morningOn by remember { mutableStateOf(Morning.enabled(ctx)) }
                    var morningAt by remember { mutableStateOf(Morning.time(ctx)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("סיכום בוקר")
                            Text("התראה כל בוקר: הלו״ז, המשימות ומה מחכה לאישור", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(morningOn, { morningOn = it; Morning.setEnabled(ctx, it) })
                    }
                    if (morningOn) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("06:30", "07:00", "07:30", "08:00", "08:30").forEach { t ->
                            FilterChip(morningAt == t, { morningAt = t; Morning.setTime(ctx, t) }, label = { Text(t) })
                        }
                    }
                }
                SettingsGroup("🔒 פרטיות והצפנה") {
                    run {
                        val cp = ctx.getSharedPreferences("crash", Context.MODE_PRIVATE)
                        var crash by remember { mutableStateOf(cp.getString("last", null)) }
                        crash?.let { txt ->
                            Text("הקריסה האחרונה", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                            Text(txt.take(700), fontSize = 11.sp, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({ (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("crash", txt)); Toast.makeText(ctx, "הועתק", Toast.LENGTH_SHORT).show() }) { Text("העתק") }
                                TextButton({ cp.edit().remove("last").apply(); crash = null }) { Text("נקה") }
                            }
                        }
                        HorizontalDivider()
                    }
                    run {
                        val st = DbCrypto.state(ctx)
                        Text(when {
                            st == "encrypted" -> "מסד הנתונים (תזכורות ופתקים) מוצפן במכשיר"
                            st == "locked" -> "המסד המוצפן לא נפתח (המפתח אינו זמין). לא שונה דבר בקבצים; הסנכרון והגיבוי נעצרו עד להחלטה."
                            st == "unreadable-reset" -> "מפתח ההצפנה אבד (איפוס מכשיר או שינוי נעילת מסך). לפי בקשתך נפתח מסד חדש; הקובץ הישן נשמר (" + (ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString("dbUnreadableFile", "") ?: "") + "). הנתונים יחזרו מהסנכרון או מהגיבוי."
                            st.startsWith("failed") -> "הצפנת המסד נכשלה, והנתונים נשארו כמו שהיו ולא אבדו: " + st.removePrefix("failed: ")
                            else -> "מסד הנתונים: בדיקה בהפעלה הבאה"
                        }, style = MaterialTheme.typography.bodySmall, color = if (st == "encrypted") LocalContentColor.current else MaterialTheme.colorScheme.error)
                    }
                    run {
                        val ds = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString("docEncState", "") ?: ""
                        Text(when {
                            ds == "encrypted" -> "המסמכים (Word, PDF, גיליונות, מצגות) מוצפנים במכשיר"
                            ds.startsWith("partial") -> "חלק מהמסמכים עוד לא הוצפנו (" + ds.substringAfter(":") + "). הם נשארו תקינים ויוצפנו בהפעלה הבאה."
                            else -> "המסמכים: בדיקת הצפנה בהפעלה הבאה"
                        }, style = MaterialTheme.typography.bodySmall, color = if (ds == "encrypted") LocalContentColor.current else MaterialTheme.colorScheme.error)
                    }
                    Text("פרטיות", fontWeight = FontWeight.Bold)
                    var hideLock by remember { mutableStateOf(Privacy.hideOnLock(ctx)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("הסתר תוכן במסך נעילה")
                            Text("התראות ומסך התזכורת המלא יציגו רק \"יש לך תזכורת\" עד שהמכשיר נפתח", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(hideLock, { hideLock = it; Privacy.setHideOnLock(ctx, it) })
                    }
                    var hideW by remember { mutableStateOf(Privacy.hideInWidgets(ctx)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("הסתר כותרות בווידג'ט")
                            Text("הווידג'ט יציג \"תזכורת\" במקום כותרת המשימה", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(hideW, { hideW = it; Privacy.setHideInWidgets(ctx, it) })
                    }
                }
                SettingsGroup("💾 גיבוי ושחזור") {
                    val scopeB = rememberCoroutineScope()
                    var bkHasPw by remember { mutableStateOf(Backup.hasPassword(ctx)) }
                    var pwDlg by remember { mutableStateOf(false) }
                    var restoreUri by remember { mutableStateOf<Uri?>(null) }
                    var restoreAsk by remember { mutableStateOf(false) }
                    val bkSave = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u ->
                        if (u != null) scopeB.launch { Toast.makeText(ctx, Backup.export(ctx, u), Toast.LENGTH_LONG).show() }
                    }
                    val bkLoad = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
                        if (u != null) scopeB.launch {
                            val r = Backup.restore(ctx, u)
                            if (r == Backup.NEED_PW) { restoreUri = u; restoreAsk = true } else Toast.makeText(ctx, r, Toast.LENGTH_LONG).show()
                        }
                    }
                    Text("קובץ אחד עם התזכורות, הפתקים והמסמכים. אפשר לשמור אותו ב-Drive או ב-OneDrive דרך בורר הקבצים.", style = MaterialTheme.typography.bodySmall)
                    if (bkHasPw) Text("הגיבויים מוצפנים בסיסמה שלך. בלי הסיסמה אי אפשר לשחזר אותם.", style = MaterialTheme.typography.bodySmall)
                    else Text("הגיבוי כרגע לא מוגן: כל מי שיש לו גישה לקובץ או לתיקייה (למשל ב-Drive) יכול לקרוא את התזכורות, הפתקים והמסמכים. מומלץ להגדיר סיסמת גיבוי.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { pwDlg = true }) {
                        Icon(AppIcons.Lock, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (bkHasPw) "שינוי / הסרת סיסמת גיבוי" else "הגדרת סיסמת גיבוי")
                    }
                    if (pwDlg) {
                        var p1 by remember { mutableStateOf("") }
                        var p2 by remember { mutableStateOf("") }
                        val ok = p1.length >= 6 && p1 == p2
                        AlertDialog(onDismissRequest = { pwDlg = false }, title = { Text("סיסמת גיבוי") },
                            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("הסיסמה מצפינה את הגיבוי (גם את הגיבוי היומי בתיקייה). היא נשמרת במכשיר בצורה מוצפנת כדי שהגיבוי היומי ירוץ לבד.", fontSize = 13.sp)
                                Text("אם תשכח אותה, גיבוי מוצפן לא ניתן לשחזור. רשום אותה במקום בטוח. גיבויים ישנים נשארים עם הסיסמה שהייתה בזמן יצירתם.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                                OutlinedTextField(p1, { p1 = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("סיסמה חדשה (לפחות 6 תווים)") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                                OutlinedTextField(p2, { p2 = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("הקלד שוב") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                            } },
                            confirmButton = { TextButton(enabled = ok, onClick = { Backup.setPassword(ctx, p1); bkHasPw = true; pwDlg = false
                                if (Backup.autoFolder(ctx) != null) scopeB.launch { Toast.makeText(ctx, Backup.runAuto(ctx), Toast.LENGTH_LONG).show() } }) { Text("שמור") } },
                            dismissButton = { Row { if (bkHasPw) TextButton({ Backup.setPassword(ctx, null); bkHasPw = false; pwDlg = false }) { Text("הסר סיסמה") }; TextButton({ pwDlg = false }) { Text("ביטול") } } })
                    }
                    if (restoreAsk && restoreUri != null) {
                        var rp by remember { mutableStateOf("") }
                        AlertDialog(onDismissRequest = { restoreAsk = false }, title = { Text("גיבוי מוצפן") },
                            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("הקלד את הסיסמה שהייתה בזמן יצירת הגיבוי.", fontSize = 13.sp)
                                OutlinedTextField(rp, { rp = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("סיסמה") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                            } },
                            confirmButton = { TextButton(enabled = rp.isNotEmpty(), onClick = { val u = restoreUri!!; restoreAsk = false
                                scopeB.launch { val r = Backup.restore(ctx, u, rp); if (r == Backup.NEED_PW) { Toast.makeText(ctx, Backup.BAD_PW, Toast.LENGTH_LONG).show(); restoreAsk = true } else Toast.makeText(ctx, r, Toast.LENGTH_LONG).show() } }) { Text("שחזר") } },
                            dismissButton = { TextButton({ restoreAsk = false }) { Text("ביטול") } })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            bkSave.launch("סדר יום גיבוי " + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + Backup.ext(ctx))
                        }) { Text("גיבוי") }
                        OutlinedButton(onClick = { bkLoad.launch(arrayOf("*/*")) }) {
                            Icon(AppIcons.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("שחזור")
                        }
                    }
                    var autoDir by remember { mutableStateOf(Backup.autoFolder(ctx)) }
                    var autoAt by remember { mutableLongStateOf(Backup.autoLast(ctx)) }
                    val pickDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
                        if (u != null) { Backup.setAutoFolder(ctx, u); autoDir = u }
                    }
                    Text("גיבוי יומי אוטומטי", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        if (autoDir == null) "בחר תיקייה (למשל בתוך Drive) והאפליקציה תגבה אליה בכל יום (נשמרים 7 הימים האחרונים)."
                        else "פעיל. גיבוי אחרון: " + (if (autoAt == 0L) "עדיין לא בוצע" else java.text.SimpleDateFormat("d/M/yyyy HH:mm", java.util.Locale.US).format(java.util.Date(autoAt))),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickDir.launch(null) }) { Text(if (autoDir == null) "בחירת תיקייה" else "החלפת תיקייה") }
                        if (autoDir != null) {
                            OutlinedButton(onClick = { scopeB.launch { Toast.makeText(ctx, Backup.runAuto(ctx), Toast.LENGTH_LONG).show(); autoAt = Backup.autoLast(ctx) } }) { Text("גבה עכשיו") }
                            TextButton(onClick = { Backup.setAutoFolder(ctx, null); autoDir = null }) { Text("כבה") }
                        }
                    }
                }
                SettingsGroup("🛠 כלים ואבחון") {
                    TextButton({ ctx.startActivity(Intent(ctx, TranscribeActivity::class.java)) }) {
                        Icon(AppIcons.Mic, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("תמלול הודעות קוליות (מודל, תמלולים אחרונים)")
                    }
                    TextButton({ showWlog = true }) { Text("יומן פעולות מהשעון (לאבחון)") }
                    if (showWlog) AlertDialog(
                        onDismissRequest = { showWlog = false },
                        confirmButton = { TextButton({ showWlog = false }) { Text("סגור") } },
                        dismissButton = {
                            TextButton({
                                val txt = ctx.getSharedPreferences("wlog", Context.MODE_PRIVATE).getString("log", "") ?: ""
                                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("log", txt))
                                Toast.makeText(ctx, "היומן הועתק", Toast.LENGTH_SHORT).show()
                            }) { Text("העתק") }
                        },
                        title = { Text("פעולות שהתקבלו מהשעון") },
                        text = { Text(ctx.getSharedPreferences("wlog", Context.MODE_PRIVATE).getString("log", "")!!.ifBlank { "עוד לא התקבלו פעולות" }, modifier = Modifier.verticalScroll(rememberScrollState())) }
                    )
                    HorizontalDivider()
                    CalDiag()
                    HorizontalDivider()
                    OutlinedButton(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:${ctx.packageName}")))
                    }) { Text("פרטי האפליקציה") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("סגור") } }
    )
}

/** One compact summary chip: icon + count + label in a single 44dp row. */
@Composable
private fun SummaryTile(label: String, count: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.height(44.dp).semantics {
            contentDescription = "$label: $count"
            stateDescription = if (selected) "מסנן פעיל" else "מסנן כבוי"
        },
        shape = RoundedCornerShape(50),
        color = if (selected) cs.primaryContainer else cs.surface,
        shadowElevation = if (selected) 2.dp else 1.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) cs.primary else cs.outline.copy(alpha = 0.35f))
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, null, Modifier.size(16.dp), tint = if (selected) cs.primary else cs.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text("$count", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (selected) cs.primary else cs.onSurface)
            Spacer(Modifier.width(4.dp))
            Text(
                label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant
            )
        }
    }
}

/** A horizontally scrolling filter row; while more chips are hidden past the edge, a fade + chevron hint at scrolling. */
@Composable
private fun FilterRow(content: LazyListScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    val state = rememberLazyListState()
    val canScroll by remember { derivedStateOf { state.canScrollForward } }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(Modifier.fillMaxWidth()) {
        LazyRow(
            state = state,
            modifier = Modifier.padding(vertical = 6.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
        if (canScroll) {
            // more chips lie toward the physical left in RTL, toward the right in LTR
            val edge = if (rtl) Alignment.CenterStart else Alignment.CenterEnd
            Box(
                Modifier.align(edge).width(56.dp).height(44.dp).background(
                    Brush.horizontalGradient(
                        if (rtl) listOf(cs.background.copy(alpha = 0.95f), Color.Transparent)
                        else listOf(Color.Transparent, cs.background.copy(alpha = 0.95f))
                    )
                ),
                contentAlignment = edge
            ) {
                Surface(
                    shape = CircleShape, color = cs.surface, shadowElevation = 2.dp,
                    modifier = Modifier.padding(horizontal = 4.dp).size(28.dp)
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            if (rtl) Icons.Default.KeyboardArrowLeft else Icons.Default.KeyboardArrowRight,
                            "יש עוד מסננים — גלול כדי לראות אותם",
                            Modifier.size(20.dp), tint = cs.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashDialog(
    trash: List<Task>, onDismiss: () -> Unit, onRestore: (Task) -> Unit, onPurge: (Task) -> Unit, onEmpty: () -> Unit
) {
    val now = System.currentTimeMillis()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("סל מיחזור") },
        text = {
            if (trash.isEmpty()) Text("הסל ריק. תזכורות שנמחקו נשמרות כאן 30 יום.")
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("נשמרות 30 יום ואז נמחקות סופית.", style = MaterialTheme.typography.bodySmall)
                trash.sortedByDescending { it.deletedAt }.forEach { t ->
                    val left = (30 - (now - t.deletedAt) / 86_400_000L).coerceAtLeast(0)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.title.ifBlank { "(ללא כותרת)" }, maxLines = 2)
                            Text("יימחק בעוד $left ימים", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton({ onRestore(t) }) { Text("שחזר") }
                        TextButton({ onPurge(t) }) { Text("מחק", color = MaterialTheme.colorScheme.error) }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("סגור") } },
        dismissButton = if (trash.isNotEmpty()) ({ TextButton(onEmpty) { Text("רוקן סל", color = MaterialTheme.colorScheme.error) } }) else null
    )
}

/** A list as plain text: the title, then one line per item. */
private fun listAsText(title: String, rows: List<Task>): String {
    val sb = StringBuilder(title).append('\n')
    rows.sortedWith(compareByDescending<Task> { it.important }.thenBy { it.triggerAt }).forEach { t ->
        sb.append(if (t.done) "☑ " else "☐ ").append(if (t.important) "⭐ " else "").append(t.title).append('\n')
        if (t.notes.isNotBlank()) t.notes.lines().forEach { sb.append("    ").append(it).append('\n') }
    }
    return sb.toString()
}

@Composable
private fun ListHeader(
    name: String, count: Int, editable: Boolean, onAdd: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
    onShare: () -> Unit, onSave: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 28.dp).padding(top = 16.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
        Text("  $count", color = cs.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        TextButton(onAdd) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("פריט")
        }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "אפשרויות הרשימה") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("שתף כטקסט") }, onClick = { menu = false; onShare() })
                DropdownMenuItem(text = { Text("שמור כקובץ טקסט") }, onClick = { menu = false; onSave() })
                if (editable) {
                    DropdownMenuItem(text = { Text("שנה שם") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("מחק רשימה", color = cs.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoveToListDialog(lists: List<String>, count: Int, onDismiss: () -> Unit, onMove: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("העבר $count פריטים לרשימה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip({ onMove("") }, label = { Text("כללי") })
                    lists.forEach { n -> AssistChip({ onMove(n) }, label = { Text(n) }) }
                }
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("או רשימה חדשה") })
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onMove(name.trim()) }) { Text("העבר לרשימה חדשה") } },
        dismissButton = { TextButton(onDismiss) { Text("ביטול") } }
    )
}


/** Diagnostic: lists every calendar event the phone holds on a date (all calendars, even hidden ones) and whether the diary query returns it. */
@Composable
private fun CalDiag() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var day by remember { mutableStateOf("15/12") }
    var out by remember { mutableStateOf("") }
    Text("אבחון יומן", fontWeight = FontWeight.Bold)
    Text("מציג את כל האירועים שהטלפון מחזיק בתאריך מסוים, גם ביומנים מוסתרים, ואם הם מוצגים ביומן סדר יום", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(day, { day = it }, Modifier.fillMaxWidth(), label = { Text("תאריך (יום/חודש)") }, singleLine = true)
    Button({
        out = runCatching {
            val p = day.trim().split("/", ".")
            val z = java.time.ZoneId.systemDefault()
            val y = java.time.LocalDate.now().year
            var d = java.time.LocalDate.of(y, p[1].trim().toInt(), p[0].trim().toInt())
            if (d.isBefore(java.time.LocalDate.now().minusMonths(2))) d = d.plusYears(1)
            val a = d.atStartOfDay(z).toInstant().toEpochMilli(); val b = d.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
            val cals = CalRepo.calendars(ctx).associateBy { it.id }
            val shown = CalRepo.events(ctx, a, b, cals.keys).map { it.id }.toSet()
            val sb = StringBuilder()
            // raw Instances (no calendar filter) so events of any calendar show up
            val ub = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
            android.content.ContentUris.appendId(ub, a); android.content.ContentUris.appendId(ub, b)
            val ids = LinkedHashSet<Long>()
            ctx.contentResolver.query(ub.build(), arrayOf(android.provider.CalendarContract.Instances.EVENT_ID), null, null, null)?.use { q -> while (q.moveToNext()) ids.add(q.getLong(0)) }
            val E = android.provider.CalendarContract.Events.CONTENT_URI
            ctx.contentResolver.query(E, arrayOf("_id", "title", "calendar_id", "dtstart", "deleted", "eventStatus", "selfAttendeeStatus", "calendar_displayName", "account_name", "visible", "organizer"),
                "(dtstart>=? AND dtstart<?) OR (rrule IS NOT NULL AND dtstart<?)", arrayOf(a.toString(), b.toString(), b.toString()), "dtstart ASC")?.use { q ->
                while (q.moveToNext()) {
                    val id = q.getLong(0)
                    val st = q.getLong(3)
                    // a repeating event only counts when the system says it falls on this day; one-off events are listed by their start
                    if (id !in ids && st !in a until b) continue
                    if (q.getString(8).orEmpty().contains("samsungbirthday")) continue
                    sb.append("• ").append(q.getString(1).orEmpty().ifBlank { "(ללא כותרת)" }).append(" · ").append(java.time.Instant.ofEpochMilli(st).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace("T", " ")).append("\n  יומן: ").append(q.getString(7)).append(" (").append(q.getString(8)).append(") מזהה ").append(q.getLong(2))
                        .append(" · נראה במערכת: ").append(q.getInt(9)).append(" · נמחק: ").append(q.getInt(4)).append(" · סטטוס: ").append(q.getInt(5)).append(" · תגובתי: ").append(q.getInt(6))
                        .append("\n  בשאילתת המערכת: ").append(if (id in ids) "כן" else "לא").append(" · מוצג בסדר יום: ").append(if (id in shown) "כן" else "לא").append(" · מארגן: ").append(q.getString(10).orEmpty()).append("\n")
                }
            }
            if (sb.isEmpty()) "לא נמצאו אירועים בטלפון בתאריך $d" else sb.toString()
        }.getOrElse { "שגיאה: ${it.message}" }
    }) { Text("בדוק") }
    OutlinedButton({
        out = runCatching {
            val accs = LinkedHashSet<android.accounts.Account>()
            ctx.contentResolver.query(android.provider.CalendarContract.Calendars.CONTENT_URI, arrayOf("account_name", "account_type"), null, null, null)?.use { q ->
                while (q.moveToNext()) if (q.getString(1) == "com.google") accs.add(android.accounts.Account(q.getString(0), "com.google"))
            }
            val sb = StringBuilder()
            accs.forEach { a ->
                var on = android.content.ContentResolver.getSyncAutomatically(a, "com.android.calendar")
                if (!on) runCatching { android.content.ContentResolver.setSyncAutomatically(a, "com.android.calendar", true); on = android.content.ContentResolver.getSyncAutomatically(a, "com.android.calendar") }
                val master = android.content.ContentResolver.getMasterSyncAutomatically()
                val b = android.os.Bundle().apply { putBoolean(android.content.ContentResolver.SYNC_EXTRAS_MANUAL, true); putBoolean(android.content.ContentResolver.SYNC_EXTRAS_EXPEDITED, true) }
                android.content.ContentResolver.requestSync(a, "com.android.calendar", b)
                sb.append("בקשת סנכרון נשלחה: ${a.name} · סנכרון יומן אוטומטי: ${if (on) "פעיל (הופעל עכשיו אם היה כבוי)" else "כבוי – יש להפעיל ידנית בהגדרות המכשיר ← חשבונות"} · סנכרון כללי: ${if (master) "פעיל" else "כבוי"}\n")
            }
            if (accs.isEmpty()) "לא נמצא חשבון גוגל במכשיר" else sb.toString() + "המתן דקה ובדוק שוב."
        }.getOrElse { "שגיאה: ${it.message}" }
    }) {
        Icon(AppIcons.Refresh, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("הפעל סנכרון יומן ובקש סנכרון")
    }
    if (out.isNotBlank()) SelectionContainer { Text(out, style = MaterialTheme.typography.bodySmall) }
}

/** Minutes + seconds entry for an alert duration kept (in seconds, 5 s – 60 min) in the app prefs. */
@Composable
private fun DurationField(prefs: android.content.SharedPreferences, key: String) {
    val total = prefs.getInt(key, 600)
    var m by remember { mutableStateOf((total / 60).toString()) }
    var sec by remember { mutableStateOf((total % 60).toString()) }
    fun save() {
        val v = ((m.toIntOrNull() ?: 0) * 60 + (sec.toIntOrNull() ?: 0)).coerceIn(5, 3600)
        prefs.edit().putInt(key, v).apply()
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(m, { m = it.filter(Char::isDigit).take(2); save() }, label = { Text("דקות") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), modifier = Modifier.weight(1f))
        OutlinedTextField(sec, { sec = it.filter(Char::isDigit).take(2); save() }, label = { Text("שניות") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), modifier = Modifier.weight(1f))
    }
}
