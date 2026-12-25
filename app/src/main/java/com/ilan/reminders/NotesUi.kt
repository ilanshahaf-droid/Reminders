package com.ilan.reminders

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.asImageBitmap
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The app has two parts: reminders (Root) and notes. Notes open over the reminders, which stay alive underneath. */
@Composable
fun Home() {
    var screen by rememberSaveable { mutableStateOf("diary") }
    val startCtx = LocalContext.current
    // the widget "+" button asks for a new reminder: show the reminders screen, not the diary the app normally starts on
    val wantNewReminder = remember { (startCtx as? android.app.Activity)?.intent?.getBooleanExtra("new", false) == true }
    LaunchedEffect(Unit) { if (wantNewReminder) screen = "tasks" }
    LaunchedEffect(Unit) {
        if (PendingOpen.task == null && PendingOpen.noteId == null && PendingOpen.file == null && PendingOpen.scanBlobs == null && PendingShare.text == null && PendingOpen.evText == null &&
            startCtx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).getBoolean("startToday", false)) TodayView.open = true
    }
    if ((PendingShare.text != null || PendingOpen.newNote) && screen != "notes") screen = "notes"
    if (PendingOpen.evId != null && screen != "diary") screen = "diary"
    if (PendingOpen.evText != null && screen != "diary") screen = "diary"
    if (PendingOpen.offers != null && screen != "diary") screen = "diary"
    if (PendingOpen.noteId != null && screen != "notes") screen = "notes"
    if (PendingOpen.task != null && screen != "tasks") screen = "tasks"
    if (PendingOpen.taskFilter != null && screen != "tasks") screen = "tasks"
    if ((PendingOpen.file != null || PendingOpen.template != null || PendingOpen.scanBlobs != null) && screen != "docs") screen = "docs"
    Box(Modifier.fillMaxSize()) {
        Root(onOpenNotes = { screen = "notes" }, onOpenDocs = { screen = "docs" }, onOpenDiary = { screen = "diary" })
        androidx.compose.animation.AnimatedVisibility(screen == "notes", enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)), exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) { NotesHost(onReminders = { screen = "tasks" }, onDocs = { screen = "docs" }, onDiary = { screen = "diary" }) }
        androidx.compose.animation.AnimatedVisibility(screen == "docs", enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)), exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) { DocsHost(onReminders = { screen = "tasks" }, onNotes = { screen = "notes" }, onDiary = { screen = "diary" }) }
        androidx.compose.animation.AnimatedVisibility(screen == "diary", enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)), exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) { DiaryHost(onReminders = { screen = "tasks" }, onNotes = { screen = "notes" }, onDocs = { screen = "docs" }, onTask = { PendingOpen.task = it; screen = "tasks" }) }
        if (TodayView.open) TodayScreen(
            onTask = { PendingOpen.task = it; screen = "tasks" },
            onNote = { PendingOpen.noteId = it.id; screen = "notes" },
            onDoc = { PendingOpen.file = it; screen = "docs" },
            onSearch = { GlobalSearch.open = true },
            onCalendar = { CalendarView.open = true }
        )
        if (CalendarView.open) CalendarScreen(onTask = { PendingOpen.task = it; screen = "tasks" })
        if (GlobalSearch.open) GlobalSearchScreen(
            onTask = { PendingOpen.task = it; screen = "tasks" },
            onNote = { PendingOpen.noteId = it.id; screen = "notes" },
            onDoc = { PendingOpen.file = it; screen = "docs" },
            onEvent = { PendingOpen.evBegin = it.begin; PendingOpen.evId = it.id; screen = "diary" }
        )
    }
}

@Composable
fun TabSwitch(current: String, onReminders: () -> Unit, onNotes: () -> Unit, onDocs: () -> Unit, hPad: Dp = 6.dp, onDiary: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val cur = androidx.compose.ui.platform.LocalDensity.current
    // the top tab bar keeps its size regardless of the text-size setting
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(cur.density, cur.fontScale / ThemePrefs.scale)) {
    // segmented control: one rounded track, the selected tab is a filled, raised pill
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = hPad, end = hPad, top = 8.dp, bottom = 8.dp),
        shape = RoundedCornerShape(28.dp), color = cs.primary.copy(alpha = 0.10f), shadowElevation = 0.dp
    ) {
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple("tasks", AppIcons.Notifications, "תזכורות"), Triple("notes", AppIcons.Edit, "פתקים"), Triple("docs", AppIcons.Doc, "מסמכים"), Triple("diary", AppIcons.DateRange, "יומן")).forEach { (key, icon, label) ->
                val sel = current == key
                Surface(
                    onClick = { if (!sel) when (key) { "notes" -> onNotes(); "docs" -> onDocs(); "diary" -> onDiary(); else -> onReminders() } },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = if (sel) cs.primary else Color.Transparent,
                    shadowElevation = if (sel) 4.dp else 0.dp
                ) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = if (sel) cs.onPrimary else cs.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            label, style = MaterialTheme.typography.labelLarge, fontSize = 15.sp, maxLines = 1, softWrap = false,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            color = if (sel) cs.onPrimary else cs.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotesHost(onReminders: () -> Unit, onDocs: () -> Unit = {}, onDiary: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = appDark()
    val scope = rememberCoroutineScope()
    val db = remember { AppDb.get(ctx) }
    val all by db.notes().all().collectAsState(initial = emptyList())
    val categories by db.dao().categories().collectAsState(initial = emptyList())
    val notes = remember(all) { all.filter { it.deletedAt == 0L } }
    val trash = remember(all) { all.filter { it.deletedAt > 0L } }
    var editing by remember { mutableStateOf<Note?>(null) }
    var tplDlg by remember { mutableStateOf(false) }
    LaunchedEffect(PendingOpen.newNote) { if (PendingOpen.newNote) { PendingOpen.newNote = false; editing = newNote(ctx) } }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var catFilter by remember { mutableStateOf<Long?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    var cardMenu by remember { mutableStateOf<Long?>(null) }
    val np = remember { ctx.getSharedPreferences("app", Context.MODE_PRIVATE) }
    var sortBy by remember { mutableStateOf(np.getString("noteSort", "modified") ?: "modified") }
    var cols by remember { mutableStateOf(np.getInt("noteCols", 2)) }
    var pinTop by remember { mutableStateOf(np.getBoolean("notePinTop", true)) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var selMode by remember { mutableStateOf(false) }
    fun clearSel() { selected = emptySet(); selMode = false }
    var showSort by remember { mutableStateOf(false) }
    var showView by remember { mutableStateOf(false) }
    var showCats by remember { mutableStateOf(false) }
    var selColorMenu by remember { mutableStateOf(false) }
    var selCatMenu by remember { mutableStateOf(false) }
    var syncStatus by remember { mutableStateOf(Sync.prefs(ctx).getString("status", "") ?: "") }
    DisposableEffect(Unit) {
        val p = Sync.prefs(ctx)
        val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, k ->
            if (k == "status") syncStatus = sp.getString("status", "") ?: ""
        }
        p.registerOnSharedPreferenceChangeListener(l)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(l) }
    }
    LaunchedEffect(Unit) { Notes.purgeExpired(ctx) }
    val pendNote = PendingOpen.noteId
    LaunchedEffect(pendNote, all) {
        if (pendNote != null) {
            val n = all.firstOrNull { it.id == pendNote }
            if (n != null) { PendingOpen.noteId = null; if (n.locked) authenticate(ctx) { editing = n } else editing = n }
        }
    }
    val voiceNote = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == android.app.Activity.RESULT_OK && !text.isNullOrBlank()) {
            val esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            editing = newNote(ctx).copy(html = esc, plain = text)
        }
    }
    var ocrKeyDlg by remember { mutableStateOf(false) }
    var ocrBusy by remember { mutableStateOf(false) }
    var ocrConfirm by remember { mutableStateOf<Uri?>(null) }
    val ocrPick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) ocrConfirm = uri
    }
    val ocrGo: (Uri) -> Unit = { uri ->
        run {
            ocrBusy = true
            scope.launch {
                val text = GeminiOcr.transcribe(ctx, uri)
                ocrBusy = false
                if (text != null) {
                    val esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")
                    editing = newNote(ctx).copy(html = esc, plain = text)
                } else android.widget.Toast.makeText(ctx, "התמלול נכשל: " + GeminiOcr.lastError, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    ocrConfirm?.let { u ->
        AlertDialog(onDismissRequest = { ocrConfirm = null }, title = { Text("שליחת התמונה ל-Gemini") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("מה יישלח: התמונה שבחרת, כקובץ JPEG בגודל מוקטן.")
                val thumb = remember(u) { runCatching { ctx.contentResolver.openInputStream(u)?.use { ins ->
                    android.graphics.BitmapFactory.decodeStream(ins, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap() } }.getOrNull() }
                if (thumb != null) androidx.compose.foundation.Image(thumb, null, Modifier.fillMaxWidth().heightIn(max = 160.dp))
                Text("לאן: לשרתי Google (generativelanguage.googleapis.com), עם המפתח האישי שלך. התוכן יכול להישמר ולשמש את גוגל לפי תנאי המפתח שלך.", fontSize = 13.sp)
                Text("המפתח עצמו נשמר מוצפן במכשיר בלבד ולא נשלח לשום מקום אחר. שום דבר לא נשלח בלי אישור זה.", fontSize = 13.sp)
            } },
            confirmButton = { TextButton({ ocrConfirm = null; ocrGo(u) }) { Text("שלח ותמלל") } },
            dismissButton = { TextButton({ ocrConfirm = null }) { Text("ביטול") } })
    }
    if (ocrBusy) AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("מתמלל…") },
        text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(14.dp)); Text("זה לוקח כמה שניות") } })
    if (ocrKeyDlg) {
        var k by remember { mutableStateOf(GeminiOcr.key(ctx)) }
        AlertDialog(onDismissRequest = { ocrKeyDlg = false },
            title = { Text("מפתח Gemini לתמלול") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("מפתח חינמי מ-aistudio.google.com/apikey (ללא כרטיס אשראי). המפתח נשמר רק במכשיר.", fontSize = 13.sp)
                OutlinedTextField(k, { k = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("מפתח API") })
                Text("שימו לב: במסלול החינמי גוגל עשויה להשתמש בתוכן לשיפור המוצרים שלה – לא מומלץ לתמלל חומר רגיש.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } },
            confirmButton = { TextButton({ GeminiOcr.setKey(ctx, k); ocrKeyDlg = false; if (k.isNotBlank()) ocrPick.launch("image/*") }) { Text(if (k.isBlank()) "שמור" else "שמור ובחר תמונה") } },
            dismissButton = { TextButton({ ocrKeyDlg = false }) { Text("ביטול") } })
    }
    val shared = PendingShare.text
    LaunchedEffect(shared) {
        if (shared != null) {
            PendingShare.text = null
            val esc = shared.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")
            editing = newNote(ctx).copy(html = esc, plain = shared)
        }
    }
    BackHandler(enabled = editing == null && (selMode || selected.isNotEmpty())) { clearSel() }
    BackHandler(enabled = editing == null && !selMode && selected.isEmpty()) {
        if (searching) { searching = false; query = "" } else onReminders()
    }

    Box(Modifier.fillMaxSize().background(appBackground())) {
        val e = editing
        if (e != null) {
            NoteEditorScreen(e, categories, dark, onClose = { editing = null })
        } else {
            val q = query.trim()
            val shown = notes.filter {
                (catFilter == null || it.categoryId == catFilter) &&
                    (q.isEmpty() || it.title.contains(q, true) || (!it.locked && it.plain.contains(q, true)))
            }
            val sorted = when (sortBy) {
                "created" -> shown.sortedByDescending { it.createdAt }
                "title" -> shown.sortedBy { it.title.ifBlank { it.plain }.lowercase() }
                else -> shown.sortedByDescending { it.updatedAt }
            }
            val pinned = if (pinTop) sorted.filter { it.pinned } else emptyList()
            val others = if (pinTop) sorted.filter { !it.pinned } else sorted
            val selNotes = notes.filter { it.id in selected }
            val card: @Composable (Note) -> Unit = { n ->
                NoteCard(n, categories.firstOrNull { it.id == n.categoryId }, dark, false, {},
                    onClick = {
                        if (selMode || selected.isNotEmpty()) { selected = if (n.id in selected) selected - n.id else selected + n.id }
                        else if (n.locked) authenticate(ctx) { editing = n }
                        else { editing = n }
                    },
                    onLong = { selMode = true; selected = selected + n.id },
                    onPin = {}, onShare = {}, onDelete = {}, selected = n.id in selected)
            }
            val catById = categories.associateBy { it.id }
            Scaffold(containerColor = Color.Transparent) { pad ->
                Box(Modifier.padding(pad).fillMaxSize()) {
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Fixed(cols),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 160.dp),
                        verticalItemSpacing = 10.dp,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "head") {
                            Column {
                                if (selMode || selected.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)) {
                                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton({ clearSel() }) { Text("ביטול") }
                                        Text("נבחרו ${selected.size}", Modifier.weight(1f), fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                        TextButton({ selected = notes.map { it.id }.toSet() }) { Text("בחירת הכל") }
                                    }
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)) {
                                        @Composable fun Act(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
                                            Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp).widthIn(min = 56.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally) {
                                                icon()
                                                Spacer(Modifier.height(3.dp))
                                                Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false, color = cs.onBackground)
                                            }
                                        }
                                        Act(if (selNotes.isNotEmpty() && selNotes.all { it.pinned }) "בטל הצמדה" else "הצמד", {
                                            val pin = !selNotes.all { it.pinned }
                                            scope.launch { selNotes.forEach { Notes.save(ctx, it.copy(pinned = pin)) } }
                                            clearSel()
                                        }) { Icon(AppIcons.Star, null, Modifier.size(24.dp), tint = cs.onBackground) }
                                        Box {
                                            Act("צבע", { selColorMenu = true }) {
                                                Box(Modifier.size(24.dp).clip(CircleShape)
                                                    .background(androidx.compose.ui.graphics.Brush.sweepGradient(listOf(Color(0xFFF28B82), Color(0xFFFDD663), Color(0xFF81C995), Color(0xFF8AB4F8), Color(0xFFF28B82))))
                                                    .border(1.dp, cs.outline, CircleShape))
                                            }
                                            DropdownMenu(expanded = selColorMenu, onDismissRequest = { selColorMenu = false }) {
                                                Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    (listOf("" to null as Color?) + NOTE_COLORS.map { it.first to noteColor(it.first, dark) }).forEach { (key, c) ->
                                                        Box(
                                                            Modifier.size(30.dp).clip(CircleShape).background(c ?: cs.surface).border(1.dp, cs.outline, CircleShape)
                                                                .clickable {
                                                                    selColorMenu = false
                                                                    scope.launch { selNotes.forEach { Notes.save(ctx, it.copy(color = key)) } }
                                                                    clearSel()
                                                                }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (categories.isNotEmpty()) Box {
                                            Act("קטגוריה", { selCatMenu = true }) { Icon(AppIcons.List, null, Modifier.size(24.dp), tint = cs.onBackground) }
                                            DropdownMenu(expanded = selCatMenu, onDismissRequest = { selCatMenu = false }) {
                                                DropdownMenuItem(text = { Text("ללא קטגוריה") }, onClick = {
                                                    selCatMenu = false; scope.launch { selNotes.forEach { Notes.save(ctx, it.copy(categoryId = 0)) } }; clearSel()
                                                })
                                                categories.forEach { c ->
                                                    DropdownMenuItem(text = { Text(c.name) }, onClick = {
                                                        selCatMenu = false; scope.launch { selNotes.forEach { Notes.save(ctx, it.copy(categoryId = c.id)) } }; clearSel()
                                                    })
                                                }
                                            }
                                        }
                                        Act("שיתוף", shareAct@{
                                            val first = selNotes.firstOrNull() ?: return@shareAct
                                            shareNote(ctx, first.copy(
                                                title = "פתקים", plain = selNotes.filter { !it.locked }.joinToString("\n\n———\n\n") { it.asText() }, html = ""
                                            ))
                                        }) { Icon(ShareVec, null, Modifier.size(24.dp), tint = cs.onBackground) }
                                        Act("מחיקה", {
                                            scope.launch { selNotes.forEach { Notes.trash(ctx, it) } }
                                            clearSel()
                                        }) { Icon(Icons.Default.Delete, null, Modifier.size(24.dp), tint = cs.error) }
                                    }
                                }
                                TabSwitch("notes", onReminders = onReminders, onNotes = {}, onDocs = onDocs, hPad = 6.dp, onDiary = onDiary)
                                Row(Modifier.padding(start = 0.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("פתקים", style = MaterialTheme.typography.headlineLarge)
                                        Text(
                                            if (notes.isEmpty()) "אין פתקים עדיין" else "${notes.size} פתקים",
                                            style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant
                                        )
                                        if (Sync.configured(ctx) && syncStatus.contains("⚠")) Text(
                                            syncStatus.substringAfter("· "), style = MaterialTheme.typography.bodySmall, color = cs.error
                                        )
                                    }
                                    Surface(shape = RoundedCornerShape(28.dp), color = cs.surface, shadowElevation = 2.dp) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton({
                                                val ok = runCatching {
                                                    voiceNote.launch(
                                                        Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
                                                            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "דבר – הפתק ייווצר מהתמלול")
                                                    )
                                                }.isSuccess
                                                if (!ok) Toast.makeText(ctx, "הקלטה קולית לא זמינה", Toast.LENGTH_SHORT).show()
                                            }) { Icon(AppIcons.Mic, "הקלטה") }
                                            IconButton({ searching = !searching; if (!searching) query = "" }, Modifier.size(48.dp)) { Icon(Icons.Default.Search, "חיפוש") }
                                            Box {
                                                IconButton({ menuOpen = true }, Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, "תפריט") }
                                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                                    DropdownMenuItem(text = { Text("חיפוש בכל האפליקציה") }, leadingIcon = { Icon(Icons.Default.Search, null) }, onClick = { menuOpen = false; GlobalSearch.open = true })
                                                    DropdownMenuItem(text = { Text("תמלל תמונה לפתק") }, onClick = { menuOpen = false; if (GeminiOcr.key(ctx).isBlank()) ocrKeyDlg = true else ocrPick.launch("image/*") })
                                                    if (GeminiOcr.key(ctx).isNotBlank()) DropdownMenuItem(text = { Text("מפתח Gemini") }, onClick = { menuOpen = false; ocrKeyDlg = true })
                                                    DropdownMenuItem(text = { Text("בחר") }, onClick = { menuOpen = false; selMode = true })
                                                    DropdownMenuItem(text = { Text("הצג") }, onClick = { menuOpen = false; showView = true })
                                                    DropdownMenuItem(text = { Text("מיין") }, onClick = { menuOpen = false; showSort = true })
                                                    DropdownMenuItem(
                                                        text = { Text((if (pinTop) "✓ " else "") + "הצמד מועדפים למעלה") },
                                                        onClick = { pinTop = !pinTop; np.edit().putBoolean("notePinTop", pinTop).apply(); menuOpen = false }
                                                    )
                                                    DropdownMenuItem(text = { Text("נהל קטגוריות") }, onClick = { menuOpen = false; showCats = true })
                                                    DropdownMenuItem(
                                                        text = { Text("סל מחזור (${trash.size})") },
                                                        onClick = { menuOpen = false; showTrash = true }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                if (searching) OutlinedTextField(
                                    query, { query = it }, singleLine = true, placeholder = { Text("חיפוש בפתקים") },
                                    shape = RoundedCornerShape(24.dp),
                                    leadingIcon = { Icon(Icons.Default.Search, null) },
                                    trailingIcon = {
                                        if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "נקה חיפוש") }
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                                )
                                if (categories.isNotEmpty()) {
                                    val filterState = rememberLazyListState()
                                    Box(Modifier.padding(top = 8.dp)) {
                                        LazyRow(
                                            state = filterState,
                                            // trailing room so the last chip can scroll clear of the hint button
                                            contentPadding = PaddingValues(end = 40.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            item { FilterChip(catFilter == null, { catFilter = null }, label = { Text("הכל") }) }
                                            items(categories, key = { it.id }) { c ->
                                                FilterChip(catFilter == c.id, { catFilter = if (catFilter == c.id) null else c.id }, label = { Text(c.name) })
                                            }
                                        }
                                        // scroll hint: in RTL more chips wait on the left (the end side)
                                        if (filterState.canScrollForward) Surface(
                                            onClick = { scope.launch { filterState.animateScrollBy(240f) } },
                                            shape = CircleShape, color = cs.surface.copy(alpha = 0.92f), shadowElevation = 3.dp,
                                            modifier = Modifier.align(Alignment.CenterEnd).size(32.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.KeyboardArrowLeft, "עוד קטגוריות", Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                        if (pinned.isNotEmpty()) item(span = StaggeredGridItemSpan.FullLine, key = "pinH") {
                            Text("מוצמדים", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.onSurfaceVariant)
                        }
                        items(pinned, key = { it.id }) { n -> card(n) }
                        if (pinned.isNotEmpty() && others.isNotEmpty()) item(span = StaggeredGridItemSpan.FullLine, key = "othH") {
                            Text("אחרים", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.onSurfaceVariant)
                        }
                        items(others, key = { it.id }) { n -> card(n) }
                        if (shown.isEmpty()) item(span = StaggeredGridItemSpan.FullLine, key = "none") {
                            Column(
                                Modifier.fillMaxWidth().padding(top = 56.dp, start = 24.dp, end = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(AppIcons.Edit, null, Modifier.size(44.dp), tint = cs.onSurfaceVariant.copy(alpha = 0.6f))
                                if (notes.isEmpty()) {
                                    Text("אין פתקים עדיין", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                    Text("צור את הפתק הראשון שלך", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                                    Button({ tplDlg = true }) {
                                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("פתק חדש")
                                    }
                                } else {
                                    Text("לא נמצאו פתקים", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                    Text("נסה חיפוש אחר או נקה את הסינון", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                                    OutlinedButton({ query = ""; searching = false; catFilter = null }) { Text("ניקוי סינון") }
                                }
                            }
                        }
                    }
                    if (tplDlg) AlertDialog(
                        onDismissRequest = { tplDlg = false }, title = { Text("פתק חדש") },
                        text = {
                            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                                items(NOTE_TEMPLATES, key = { it.first }) { t ->
                                    Text(t.first, Modifier.fillMaxWidth().clickable {
                                        tplDlg = false
                                        val plainT = android.text.Html.fromHtml(t.third, android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()
                                        editing = newNote(ctx).copy(categoryId = catFilter ?: 0L, title = t.second, html = t.third, plain = plainT)
                                    }.padding(vertical = 14.dp), fontSize = 17.sp)
                                }
                            }
                        },
                        confirmButton = {}, dismissButton = { TextButton({ tplDlg = false }) { Text("ביטול") } }
                    )
                    Surface(
                        onClick = { tplDlg = true },
                        shape = RoundedCornerShape(32.dp), color = cs.primary, shadowElevation = 10.dp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 28.dp, vertical = 16.dp).fillMaxWidth().height(60.dp)
                    ) {
                        Row(
                            Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Default.Add, null, tint = cs.onPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text("פתק חדש", style = MaterialTheme.typography.titleMedium, color = cs.onPrimary)
                        }
                    }
                }
            }
        }
    }

    if (showSort) AlertDialog(
        onDismissRequest = { showSort = false }, title = { Text("מיון") },
        text = {
            Column {
                listOf("modified" to "עודכן לאחרונה", "created" to "נוצר לאחרונה", "title" to "כותרת (א-ב)").forEach { (k, label) ->
                    TextButton({ sortBy = k; np.edit().putString("noteSort", k).apply(); showSort = false }, Modifier.fillMaxWidth()) {
                        Text((if (sortBy == k) "● " else "○ ") + label, Modifier.fillMaxWidth(), color = cs.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton({ showSort = false }) { Text("סגור") } }
    )
    if (showView) AlertDialog(
        onDismissRequest = { showView = false }, title = { Text("תצוגה") },
        text = {
            Column {
                listOf(2 to "רשת (שתי עמודות)", 1 to "רשימה (עמודה אחת)", 3 to "רשת צפופה (שלוש עמודות)").forEach { (k, label) ->
                    TextButton({ cols = k; np.edit().putInt("noteCols", k).apply(); showView = false }, Modifier.fillMaxWidth()) {
                        Text((if (cols == k) "● " else "○ ") + label, Modifier.fillMaxWidth(), color = cs.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton({ showView = false }) { Text("סגור") } }
    )
    if (showCats) CategoriesDialog(
        categories,
        onAdd = { n, c -> scope.launch { db.dao().addCategory(Category(name = n, color = c)); Sync.schedulePush(ctx) } },
        onDelete = { c ->
            scope.launch {
                db.dao().clearCategory(c.id); db.dao().deleteCategory(c.id)
                if (catFilter == c.id) catFilter = null
                Sync.schedulePush(ctx)
            }
        },
        onDismiss = { showCats = false }
    )
    if (showTrash) AlertDialog(
        onDismissRequest = { showTrash = false },
        title = { Text("סל מחזור") },
        text = {
            if (trash.isEmpty()) Text("הסל ריק. פתקים שנמחקו נשמרים כאן 30 יום.")
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                trash.forEach { n ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            n.title.ifBlank { n.plain.lineSequence().firstOrNull() ?: "פתק ריק" },
                            Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        TextButton({ scope.launch { Notes.restore(ctx, n) } }) { Text("שחזר") }
                        TextButton({ scope.launch { Notes.purge(ctx, n) } }) { Text("מחק", color = cs.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ showTrash = false }) { Text("סגור") } }
    )
}

/** Biometric / device-credential check before a locked note is opened. */
fun authenticate(ctx: Context, onOk: () -> Unit) {
    val act = ctx as? androidx.fragment.app.FragmentActivity
    if (act == null) { onOk(); return }
    val auth = androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
    if (androidx.biometric.BiometricManager.from(act).canAuthenticate(auth) != androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) {
        Toast.makeText(act, "הגדר נעילת מסך או טביעת אצבע בטלפון כדי לפתוח פתקים נעולים", Toast.LENGTH_LONG).show()
        return
    }
    val prompt = androidx.biometric.BiometricPrompt(
        act, androidx.core.content.ContextCompat.getMainExecutor(act),
        object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) { onOk() }
        }
    )
    prompt.authenticate(
        androidx.biometric.BiometricPrompt.PromptInfo.Builder()
            .setTitle("פתק נעול").setSubtitle("אמת זהות כדי להמשיך").setAllowedAuthenticators(auth).build()
    )
}

private fun shareNote(ctx: Context, n: Note) {
    ctx.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, n.title.ifBlank { "פתק" })
                .putExtra(Intent.EXTRA_TEXT, n.asText()), null
        )
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    n: Note, cat: Category?, dark: Boolean, menu: Boolean, onMenuDismiss: () -> Unit,
    onClick: () -> Unit, onLong: () -> Unit, onPin: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit,
    selected: Boolean = false
) {
    val cs = MaterialTheme.colorScheme
    // subtle tint only: the note color is blended into the surface instead of filling the card
    val tint = noteColor(n.color, dark)
    val bg = if (tint == null) cs.surface else androidx.compose.ui.graphics.lerp(cs.surface, tint, if (dark) 0.55f else 0.45f)
    Box {
        Surface(
            shape = RoundedCornerShape(18.dp), color = bg, shadowElevation = 2.dp,
            border = if (selected) androidx.compose.foundation.BorderStroke(3.dp, cs.primary) else null,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = onClick, onLongClick = onLong)
        ) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                // category strip on the start edge (right in RTL)
                if (cat != null) Box(Modifier.width(5.dp).fillMaxHeight().background(Color(cat.color)))
                Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (selected) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = cs.primary)
                        Text("נבחר", fontSize = 13.sp, color = cs.primary)
                    }
                    // title row: category chip sits next to the title, not at the bottom
                    if (n.title.isNotBlank() || cat != null || n.pinned) Row(
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (n.title.isNotBlank()) Text(
                            n.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis
                        ) else Spacer(Modifier.weight(1f))
                        if (n.pinned) Icon(AppIcons.Star, "מוצמד", Modifier.size(16.dp), tint = cs.primary)
                        if (cat != null) Surface(shape = RoundedCornerShape(50), color = Color(cat.color).copy(alpha = 0.18f)) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(cat.color)))
                                Text(cat.name, fontSize = 11.sp, maxLines = 1, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                    if (n.locked) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(AppIcons.Lock, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        Text("פתק נעול", color = cs.onSurfaceVariant)
                    }
                    // preview: 3-4 lines with generous line height, enough to recognize the note
                    else if (n.plain.isNotBlank()) Text(
                        n.plain.trim(), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                        color = cs.onSurface.copy(alpha = 0.85f),
                        maxLines = if (n.title.isNotBlank()) 3 else 4, overflow = TextOverflow.Ellipsis
                    )
                    if (!n.locked && n.title.isBlank() && n.plain.isBlank()) Text("פתק ריק", color = cs.onSurfaceVariant)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = onMenuDismiss) {
            DropdownMenuItem(text = { Text(if (n.pinned) "בטל הצמדה" else "הצמד") }, onClick = onPin)
            DropdownMenuItem(text = { Text("שתף כטקסט") }, onClick = onShare)
            DropdownMenuItem(text = { Text("מחק", color = cs.error) }, onClick = onDelete)
        }
    }
}

/** What the page inside the WebView can call. */
internal class EditorBridge(
    val ctx: android.content.Context, val onReady: () -> Unit, val onChanged: (String, String) -> Unit, val onToast: (String) -> Unit = {},
    val docData: () -> String = { "" }, val onDocOpened: () -> Unit = {}, val onDocSaved: (String) -> Unit = {},
    val onOpenDoc: (String) -> Unit = {}, val onAct: (String) -> Unit = {}
) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun ready() { main.post { onReady() } }
    @JavascriptInterface fun getBar(): String = ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).getString("noteBar", "") ?: ""
    @JavascriptInterface fun saveBar(v: String) { ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).edit().putString("noteBar", v).apply() }
    @JavascriptInterface fun docData(): String = docData.invoke()
    @JavascriptInterface fun docOpened() { main.post { onDocOpened() } }
    @JavascriptInterface fun docSaved(b64: String) { onDocSaved(b64) }
    @JavascriptInterface fun openDoc(n: String) { main.post { onOpenDoc(n) } }
    @JavascriptInterface fun toast(m: String) { main.post { onToast(m) } }
    @JavascriptInterface fun act(a: String) { main.post { onAct(a) } }
    @JavascriptInterface fun changed(html: String, text: String) { main.post { onChanged(html, text) } }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NoteEditorScreen(note: Note, categories: List<Category>, dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val isNew = remember { note.isBlank() }
    var title by remember { mutableStateOf(note.title) }
    var html by remember { mutableStateOf(note.html) }
    var plain by remember { mutableStateOf(note.plain) }
    var color by remember { mutableStateOf(note.color) }
    var pinned by remember { mutableStateOf(note.pinned) }
    var locked by remember { mutableStateOf(note.locked) }
    var catId by remember { mutableStateOf(note.categoryId) }
    var colorMenu by remember { mutableStateOf(false) }
    var catMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val reader = rememberSpeechReader()
    val web = remember { mutableStateOf<WebView?>(null) }
    val titleFocus = remember { FocusRequester() }
    val bg = noteColor(color, dark) ?: cs.surface
    val swatches: List<Pair<String, Color?>> =
        listOf<Pair<String, Color?>>("" to null) + NOTE_COLORS.map { it.first to noteColor(it.first, dark) }

    fun current() = note.copy(title = title, html = html, plain = plain, color = color, pinned = pinned, categoryId = catId, locked = locked)
    fun dirty() = title != note.title || html != note.html || plain != note.plain || color != note.color ||
        pinned != note.pinned || catId != note.categoryId || locked != note.locked

    // keep what was written even if the app is closed while typing
    LaunchedEffect(title, html, plain, color, pinned, catId, locked) {
        delay(800)
        val n = current()
        if (dirty() && (!n.isBlank() || !isNew)) Notes.save(ctx, n)
    }
    if (isNew) LaunchedEffect(Unit) {
        delay(250)
        runCatching { titleFocus.requestFocus() }
    }

    fun finish() {
        web.value?.evaluateJavascript("NE.flush()", null)
        scope.launch {
            delay(200)
            val n = current()
            if (dirty() && (!n.isBlank() || !isNew)) Notes.save(ctx, n)
            onClose()
        }
    }
    var reminder by remember { mutableStateOf<Task?>(null) }
    var finding by remember { mutableStateOf(false) }
    var snipDlg by remember { mutableStateOf(false) }
    var linkDlg by remember { mutableStateOf(false) }
    var findQ by remember { mutableStateOf("") }
    var full by remember { mutableStateOf(false) }
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == android.app.Activity.RESULT_OK && !text.isNullOrBlank())
            web.value?.evaluateJavascript("NE.insert(${JSONObject.quote(text + " ")})", null)
    }
    fun dictate() {
        val ok = runCatching {
            voiceLauncher.launch(
                Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            )
        }.isSuccess
        if (!ok) Toast.makeText(ctx, "הקלדה קולית לא זמינה", Toast.LENGTH_SHORT).show()
    }
    var fileCb by remember { mutableStateOf<android.webkit.ValueCallback<Array<Uri>>?>(null) }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }
    BackHandler(enabled = reminder == null && full) { full = false }
    BackHandler(enabled = reminder == null && !full) { finish() }

    var exportText by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val ok = runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(exportText.toByteArray(Charsets.UTF_8)) } }.isSuccess
            Toast.makeText(ctx, if (ok) "הפתק נשמר" else "השמירה נכשלה", Toast.LENGTH_SHORT).show()
        }
    }

    reminder?.let { rt ->
        Editor(
            initial = rt, categories = categories,
            onManageCategories = {},
            onBack = { reminder = null },
            onSave = { t ->
                reminder = null
                scope.launch { Reminders.save(ctx, t) }
                Toast.makeText(ctx, "התזכורת נוצרה", Toast.LENGTH_SHORT).show()
            },
            onDelete = null
        )
        return
    }

    Column(Modifier.fillMaxSize().background(bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (full) TextButton({ full = false }) { Text("יציאה ממסך מלא") }
            else IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Spacer(Modifier.weight(1f))
            if (!full) IconButton({ dictate() }) { Icon(AppIcons.Mic, "הכתבה") }
            IconButton({ pinned = !pinned }) { Icon(AppIcons.Star, if (pinned) "בטל הצמדה" else "הצמד", Modifier.size(22.dp).alpha(if (pinned) 1f else 0.35f), tint = if (pinned) cs.primary else cs.onSurface) }
            Box {
                IconButton({ colorMenu = true }) {
                        Box(Modifier.size(22.dp).clip(CircleShape)
                            .background(noteColor(color, dark) ?: cs.surface)
                            .border(1.5.dp, cs.outline, CircleShape))
                    }
                DropdownMenu(expanded = colorMenu, onDismissRequest = { colorMenu = false }) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        swatches.chunked(5).forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                rowItems.forEach { (key, c) ->
                                    Box(
                                        Modifier.size(36.dp).clip(CircleShape).background(c ?: cs.surface)
                                            .border(if (key == color) 3.dp else 1.dp, if (key == color) cs.primary else cs.outline, CircleShape)
                                            .clickable { color = key; colorMenu = false }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (categories.isNotEmpty()) Box {
                TextButton({ catMenu = true }) {
                    val cn = categories.firstOrNull { it.id == catId }?.name
                    if (cn != null) Text(cn, fontSize = 16.sp, color = cs.onSurface)
                    else Icon(AppIcons.List, "קטגוריה", Modifier.size(22.dp), tint = cs.onSurface)
                }
                DropdownMenu(expanded = catMenu, onDismissRequest = { catMenu = false }) {
                    DropdownMenuItem(text = { Text("ללא קטגוריה") }, onClick = { catId = 0; catMenu = false })
                    categories.forEach { c -> DropdownMenuItem(text = { Text(c.name) }, onClick = { catId = c.id; catMenu = false }) }
                }
            }
            Box {
                IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "עוד") }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (locked) "בטל נעילה" else "נעל פתק") },
                        onClick = {
                            moreMenu = false
                            if (locked) authenticate(ctx) { locked = false } else locked = true
                        }
                    )
                    DropdownMenuItem(text = { Text(if (reader.state != 0) "עצור הקראה" else "הקרא את הפתק") }, onClick = {
                        moreMenu = false
                        if (reader.state != 0) reader.stop()
                        else web.value?.evaluateJavascript("NE.hasCaret()") { has ->
                            // from the cursor when one is placed in the text, otherwise the whole note with its title
                            web.value?.evaluateJavascript("NE.fromCaret()") { r ->
                                val body = runCatching { org.json.JSONTokener(r).nextValue() as? String }.getOrNull() ?: plain
                                reader.start(if (has == "true" || title.isBlank()) body else title.trim() + ".\n" + body)
                            }
                        }
                    })
                    DropdownMenuItem(text = { Text("חיפוש בפתק") }, onClick = { moreMenu = false; finding = true })
                    DropdownMenuItem(text = { Text("קטעי טקסט") }, onClick = { moreMenu = false; snipDlg = true })
                    DropdownMenuItem(text = { Text("קישור למסמך") }, onClick = { moreMenu = false; linkDlg = true })
                    DropdownMenuItem(text = { Text("ייצוא ל-PDF") }, onClick = {
                        moreMenu = false
                        web.value?.let { w ->
                            val nm = Docs.clean(title.ifBlank { plain.lineSequence().firstOrNull().orEmpty().take(30) }.ifBlank { "פתק" })
                            val out = Docs.unique(ctx, nm, "pdf")
                            android.print.PdfPrinter().print(w.createPrintDocumentAdapter(nm), out) { ok ->
                                Handler(Looper.getMainLooper()).post {
                                    Toast.makeText(ctx, if (ok) "נוצר PDF: ${out.nameWithoutExtension} (בלשונית מסמכים)" else "הייצוא נכשל", Toast.LENGTH_LONG).show()
                                    if (!ok) out.delete()
                                }
                            }
                        }
                    })
                    DropdownMenuItem(text = { Text("ייצוא ל-Word") }, onClick = {
                        moreMenu = false
                        scope.launch {
                            if (!current().isBlank()) Notes.save(ctx, current())
                            val esc = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                            PendingOpen.template = (if (title.isNotBlank()) "<h1>$esc</h1>" else "") + html.ifBlank { plain.replace("\n", "<br>") }
                            onClose()
                        }
                    })
                    DropdownMenuItem(text = { Text("מסך מלא") }, onClick = { moreMenu = false; full = true })
                    DropdownMenuItem(text = { Text("הדפס") }, onClick = {
                        moreMenu = false
                        val wv = web.value
                        if (wv != null) {
                            val pm = ctx.getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
                            pm.print(title.ifBlank { "פתק" }, wv.createPrintDocumentAdapter(title.ifBlank { "פתק" }), null)
                        }
                    })
                    DropdownMenuItem(text = { Text("הוסף תזכורת לפתק") }, onClick = {
                        moreMenu = false
                        val n = current()
                        reminder = newTask(ctx).copy(title = n.title.ifBlank { n.plain.lineSequence().firstOrNull().orEmpty().take(80) }, notes = n.plain.take(1000))
                    })
                    DropdownMenuItem(text = { Text("שתף כטקסט") }, onClick = { moreMenu = false; shareNote(ctx, current()) })
                    DropdownMenuItem(text = { Text("שמור כקובץ טקסט") }, onClick = {
                        moreMenu = false
                        exportText = current().asText()
                        exportLauncher.launch((title.ifBlank { "פתק" }) + ".txt")
                    })
                    DropdownMenuItem(text = { Text("מחק", color = cs.error) }, onClick = {
                        moreMenu = false
                        scope.launch {
                            if (!isNew || !current().isBlank()) Notes.trash(ctx, current())
                            onClose()
                        }
                    })
                }
            }
        }
        ReadAloudBar(reader)
        if (linkDlg) {
            val files = remember { Docs.list(ctx) }
            AlertDialog(
                onDismissRequest = { linkDlg = false }, title = { Text("קישור למסמך") },
                text = {
                    if (files.isEmpty()) Text("אין מסמכים")
                    else LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(files, key = { it.name }) { f ->
                            Text("📄 " + f.nameWithoutExtension, Modifier.fillMaxWidth().clickable {
                                linkDlg = false
                                val esc = f.name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                                val href = java.net.URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
                                val h = "<a href=\"doc://$href\">📄 ${f.nameWithoutExtension.replace("&", "&amp;").replace("<", "&lt;")}</a>&nbsp;"
                                web.value?.evaluateJavascript("NE.insertHtml(${JSONObject.quote(h)})", null)
                            }.padding(vertical = 12.dp))
                        }
                    }
                },
                confirmButton = {}, dismissButton = { TextButton({ linkDlg = false }) { Text("ביטול") } }
            )
        }
        if (snipDlg) SnippetsDialog(onInsert = { t -> web.value?.evaluateJavascript("NE.insert(${JSONObject.quote(t + " ")})", null) }, onDismiss = { snipDlg = false })
        if (finding && !full) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                findQ, { findQ = it; web.value?.findAllAsync(it) }, singleLine = true, placeholder = { Text("חיפוש בפתק") },
                modifier = Modifier.weight(1f)
            )
            IconButton({ web.value?.findNext(false) }) { Icon(Icons.Default.KeyboardArrowUp, "הקודם") }
            IconButton({ web.value?.findNext(true) }) { Icon(Icons.Default.KeyboardArrowDown, "הבא") }
            IconButton({ finding = false; findQ = ""; web.value?.clearMatches() }) { Icon(Icons.Default.Close, "סגור חיפוש") }
        }
        if (!full) TextField(
            title, { title = it }, singleLine = false, maxLines = 3,
            placeholder = { Text("כותרת", style = MaterialTheme.typography.headlineSmall, color = cs.onSurfaceVariant) },
            textStyle = MaterialTheme.typography.headlineSmall,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(titleFocus)
        )
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    harden()
                    settings.domStorageEnabled = true
                    addJavascriptInterface(
                        EditorBridge(
                            c,
                            onReady = {
                                evaluateJavascript("NE.scale(${ThemePrefs.scale}); NE.load(${JSONObject.quote(html)}, $dark)", null)
                            },
                            onChanged = { h, t -> html = h; plain = t },
                            onToast = { m -> Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show() },
                            onOpenDoc = { n ->
                                val f = Docs.list(ctx).firstOrNull { it.name == n }
                                if (f == null) Toast.makeText(ctx, "המסמך לא נמצא", Toast.LENGTH_SHORT).show()
                                else {
                                    web.value?.evaluateJavascript("NE.flush()", null)
                                    scope.launch {
                                        delay(200)
                                        val n2 = current()
                                        if (dirty() && (!n2.isBlank() || !isNew)) Notes.save(ctx, n2)
                                        PendingOpen.file = f
                                        onClose()
                                    }
                                }
                            }
                        ), "Android"
                    )
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onShowFileChooser(
                            w: WebView?, cb: android.webkit.ValueCallback<Array<Uri>>?, p: FileChooserParams?
                        ): Boolean {
                            fileCb?.onReceiveValue(null)
                            fileCb = cb
                            val ok = runCatching { fileLauncher.launch(p!!.createIntent()) }.isSuccess
                            if (!ok) { cb?.onReceiveValue(null); fileCb = null }
                            return ok
                        }
                    }
                    loadUrl("file:///android_asset/note_editor.html")
                    web.value = this
                }
            },
            onRelease = { it.destroy() }
        )
    }
}

/** name, default title, html (checklists use the editor's `ul.cl`) */
val NOTE_TEMPLATES: List<Triple<String, String, String>> = listOf(
    Triple("📝 פתק ריק", "", ""),
    Triple("🎓 סיכום הדרכה", "סיכום הדרכה", "<p><b>תאריך ומקום:</b> </p><p><b>משתתפים:</b> </p><p><b>נושאים שעלו:</b></p><ul><li></li></ul><p><b>מסקנות והמלצות:</b></p><ul><li></li></ul><p><b>משימות להמשך:</b></p><ul class=\"cl\"><li></li></ul>"),
    Triple("👥 סיכום ישיבה", "סיכום ישיבה", "<p><b>תאריך:</b> </p><p><b>משתתפים:</b> </p><p><b>סדר יום:</b></p><ul><li></li></ul><p><b>החלטות:</b></p><ul><li></li></ul><p><b>משימות ואחראים:</b></p><ul class=\"cl\"><li></li></ul>"),
    Triple("👁 פתק תצפית / אבחון", "תצפית", "<p><b>שם / גורם:</b> </p><p><b>תאריך ושעה:</b> </p><p><b>הקשר:</b> </p><p><b>מה נצפה:</b></p><ul><li></li></ul><p><b>פרשנות / אבחון ראשוני:</b> </p><p><b>המלצות להמשך:</b></p><ul class=\"cl\"><li></li></ul>"),
    Triple("✅ רשימת משימות", "משימות", "<ul class=\"cl\"><li></li><li></li><li></li></ul>"),
    Triple("📅 יומן יומי", "יומן יומי", "<p><b>מה תכננתי להיום:</b></p><ul class=\"cl\"><li></li></ul><p><b>מה קרה בפועל:</b> </p><p><b>מה למדתי / שמתי לב:</b> </p><p><b>למחר:</b></p><ul class=\"cl\"><li></li></ul>")
)

/** the standard outlined "share" icon (same as in Gallery+) */
private val ShareVec: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("share", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = androidx.compose.ui.graphics.vector.addPathNodes("M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92c0-1.61-1.31-2.92-2.92-2.92zM18 4c.55 0 1 .45 1 1s-.45 1-1 1-1-.45-1-1 .45-1 1-1zM6 13c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 1zm12 7.02c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 1z"),
        fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black)).build()
}
