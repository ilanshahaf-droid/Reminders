package com.ilan.reminders

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.view.WindowManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** "Share" a WhatsApp voice message (or any audio) to סדר יום -> on-device Hebrew transcription. */
class TranscribeActivity : androidx.fragment.app.FragmentActivity() {
    companion object { @Volatile var visible = false }
    private var showId by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        take(intent)
        setContent { AppTheme { TranscribeScreen(showId, onShown = { showId = null }, onFinish = { finish() }) } }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
    override fun onResume() { super.onResume(); visible = true }
    override fun onPause() { super.onPause(); visible = false }

    private fun take(i: Intent?) {
        if (i == null) return
        Transcripts.load(this)
        i.getLongExtra("show", 0L).takeIf { it > 0 }?.let { showId = it; i.removeExtra("show") }
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val reply = i.getStringExtra("replyKey").orEmpty(); i.removeExtra("replyKey")
        i.action = Intent.ACTION_MAIN
        val ref = runCatching { referrer?.host }.getOrNull()
        val source = when (ref) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            null, "", packageName -> ""
            else -> runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(ref, 0)).toString() }.getOrDefault("")
        }
        addAll(this, uris, source, reply) { first -> if (first != null) showId = first }
    }
}

private fun addAll(c: Context, uris: List<Uri>, source: String, reply: String = "", done: (Long?) -> Unit) {
    val app = c.applicationContext
    Thread {
        val added = uris.mapNotNull { Transcripts.add(app, it, source, reply) }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (added.isEmpty()) Toast.makeText(app, "אי אפשר לקרוא את קובץ השמע", Toast.LENGTH_SHORT).show()
            Transcripts.kick(app)
            done(added.firstOrNull()?.id)
        }
    }.start()
}

/** Records the microphone to an AAC file (cache) so it can go through the same transcription queue as a shared voice message. */
private object Rec {
    private var mr: MediaRecorder? = null
    var file: File? = null
    fun start(c: Context): Boolean = runCatching {
        val dir = File(c.cacheDir, "rec").also { it.mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "rec_${System.currentTimeMillis()}.m4a")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioSamplingRate(16000); r.setAudioChannels(1); r.setAudioEncodingBitRate(48000)
        r.setOutputFile(f.path)
        r.prepare(); r.start()
        mr = r; file = f; true
    }.getOrDefault(false)
    /** Returns the recorded file, or null when nothing usable was recorded. */
    fun stop(keep: Boolean): File? {
        val r = mr; val f = file; mr = null; file = null
        val ok = r != null && runCatching { r.stop() }.isSuccess
        runCatching { r?.release() }
        if (!keep || !ok || f == null || f.length() < 2000) { f?.delete(); return null }
        return f
    }
}

private val HM = DateTimeFormatter.ofPattern("d.M · HH:mm")
private fun fmtDur(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
private fun mb(b: Long) = "${(b + 500_000) / 1_000_000}MB"

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TranscribeScreen(showId: Long?, onShown: () -> Unit, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val items = Transcripts.items
    // immutable copies of every card's data: a card can never show half-old values of an item that is being changed by the service thread
    val rev = Transcripts.rev
    val snaps = items.map { x -> x to Snap(x.status, x.text, x.durationMs, x.diag, x.error) }
    // coming back to the screen: force a fresh read of everything
    val lifeOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifeOwner) {
        val ob = androidx.lifecycle.LifecycleEventObserver { _, ev -> if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) Transcripts.refresh() }
        lifeOwner.lifecycle.addObserver(ob); onDispose { lifeOwner.lifecycle.removeObserver(ob) }
    }
    var open by remember { mutableStateOf<Long?>(null) }
    var showModels by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(showId) { if (showId != null) { open = showId; onShown() } }
    // the newest item opens by itself when nothing is open yet
    LaunchedEffect(items.firstOrNull()?.id) { if (open == null) open = items.firstOrNull()?.id }
    // refresh download progress / finish downloads while the screen is open
    LaunchedEffect(Unit) {
        while (true) {
            WModels.all.forEach { WModels.poll(ctx, it) }
            tick++; Transcripts.refresh()
            delay(700)
        }
    }
    val ready = remember(tick) { WModels.usable(ctx) }
    // whenever the screen opens or the model becomes ready: run whatever is waiting in the queue
    LaunchedEffect(ready != null) { if (ready != null) Transcripts.kick(ctx) }
    var recSince by remember { mutableStateOf(0L) }          // 0 = not recording
    var recSecs by remember { mutableIntStateOf(0) }
    fun beginRec() {
        if (Rec.start(ctx)) { recSince = System.currentTimeMillis(); recSecs = 0 }
        else Toast.makeText(ctx, "אי אפשר להתחיל הקלטה", Toast.LENGTH_SHORT).show()
    }
    fun endRec(keep: Boolean) {
        val f = Rec.stop(keep); recSince = 0L
        if (f != null) addAll(ctx, listOf(Uri.fromFile(f)), "הקלטה") { if (it != null) open = it }
        else if (keep) Toast.makeText(ctx, "ההקלטה קצרה מדי", Toast.LENGTH_SHORT).show()
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) beginRec() else Toast.makeText(ctx, "צריך הרשאת מיקרופון כדי להקליט", Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(recSince) { while (recSince > 0L) { recSecs = ((System.currentTimeMillis() - recSince) / 1000).toInt(); delay(500) } }
    // keep the screen on while recording (the microphone is not available to the app once the screen is off), and never leave a recorder running
    DisposableEffect(recSince > 0L) {
        val w = (ctx as? Activity)?.window
        if (recSince > 0L) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(Unit) { onDispose { if (Rec.file != null) Rec.stop(true)?.let { f -> addAll(ctx.applicationContext, listOf(Uri.fromFile(f)), "הקלטה") {} } } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { us ->
        if (us.isNotEmpty()) addAll(ctx, us, "") { if (it != null) open = it }
    }

    Box(Modifier.fillMaxSize().background(appBackground())) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onFinish) { Text("✕", fontSize = 20.sp) }
                Text("🎙️ תמלול הודעות קוליות", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton({
                    if (recSince > 0L) return@TextButton
                    if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) beginRec() else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text("🎤", fontSize = 20.sp) }
                TextButton({ pick.launch("audio/*") }) { Text("📂", fontSize = 20.sp) }
                TextButton({ showModels = true }) { Text("⚙️", fontSize = 20.sp) }
            }
            if (!WhisperNative.available) {
                Card(Modifier.padding(12.dp).fillMaxWidth()) { Text("מנוע התמלול לא נטען במכשיר הזה.", Modifier.padding(16.dp)) }
            } else if (ready == null) {
                ModelCard(tick, compact = false)
            }
            if (recSince > 0L) {
                Card(Modifier.padding(12.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = cs.errorContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("🔴 מקליט  %d:%02d".format(recSecs / 60, recSecs % 60), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("המסך יישאר דלוק בזמן ההקלטה. בסיום לחץ על \"עצור ותמלל\".", fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ endRec(true) }) { Text("עצור ותמלל") }
                            OutlinedButton({ endRec(false) }) { Text("בטל") }
                        }
                    }
                }
            }
            Transcripts.kickError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = cs.error) }
            if (items.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("אין עדיין תמלולים", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("בוואטסאפ: לחיצה ארוכה על הודעה קולית ← שיתוף ← \"תמלול · סדר יום\".\nאפשר גם לבחור קובץ שמע בכפתור 📂 למעלה.",
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(snaps, key = { x -> x.first.id }) { (item, snap) ->
                    ItemCard(item, snap, expanded = open == item.id, modelReady = ready != null,
                        onToggle = { open = if (open == item.id) null else item.id }, onFinish = onFinish)
                }
            }
        }
    }
    if (showModels) ModalBottomSheet(onDismissRequest = { showModels = false }) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Text("מודל התמלול", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("המודל של ivrit.ai לעברית רץ בטלפון עצמו: ההקלטות לא נשלחות לשום מקום. ההורדה חד-פעמית ונשמרת גם בעדכוני האפליקציה.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            ModelCard(tick, compact = true)
            Spacer(Modifier.height(10.dp))
            Text("מנוע: " + remember { runCatching { WhisperNative.systemInfo() }.getOrDefault("לא נטען") },
                style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            val logTxt = remember(tick) { Transcripts.logText(ctx) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("יומן אבחון", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton({
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", logTxt))
                    Toast.makeText(ctx, "הועתק", Toast.LENGTH_SHORT).show()
                }) { Text("העתק") }
            }
            Text(logTxt.ifBlank { "(ריק)" }, Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModelCard(tick: Int, compact: Boolean) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var sel by remember { mutableStateOf(WModels.selectedKey(ctx)) }
    var confirmDel by remember { mutableStateOf<WModels.Model?>(null) }
    Card(Modifier.padding(if (compact) 0.dp else 12.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = cs.primaryContainer.copy(alpha = 0.55f))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!compact) {
                Text("הורדה חד-פעמית של מודל העברית", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("התמלול נעשה בטלפון עצמו, בלי אינטרנט. כדאי להוריד ב-Wi-Fi. הודעות שתשתף בינתיים ימתינו בתור ויתומללו כשההורדה תסתיים.",
                    style = MaterialTheme.typography.bodySmall)
            }
            WModels.all.forEach { m ->
                val pr = remember(tick) { WModels.progress(ctx, m) }
                val have = remember(tick) { WModels.isReady(ctx, m) }
                Surface(shape = RoundedCornerShape(14.dp), color = cs.surface, modifier = Modifier.fillMaxWidth().clickable {
                    sel = m.key; WModels.select(ctx, m.key)
                }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(sel == m.key, { sel = m.key; WModels.select(ctx, m.key) })
                            Column(Modifier.weight(1f)) {
                                Text("${m.label} · ${mb(m.size)}", fontWeight = FontWeight.Bold)
                                Text(m.desc, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            if (have) Text("✓ מותקן", color = cs.primary, fontWeight = FontWeight.Bold)
                        }
                        when {
                            WModels.verifying == m.key -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("בודק את הקובץ…", style = MaterialTheme.typography.bodySmall) }
                            pr != null -> {
                                val frac = if (pr.third > 0) pr.second.toFloat() / pr.third else 0f
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(when (pr.first) {
                                        DownloadManager.STATUS_PENDING -> "ממתין להורדה…"
                                        DownloadManager.STATUS_PAUSED -> "מושהה (ממתין ל-Wi-Fi / רשת) · ${mb(pr.second)} מתוך ${mb(pr.third)}"
                                        else -> "מוריד ${mb(pr.second)} מתוך ${mb(pr.third)} · ${(frac * 100).toInt()}%"
                                    }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton({ WModels.cancelDownload(ctx, m) }) { Text("ביטול") }
                                }
                            }
                            have -> Row { Spacer(Modifier.weight(1f)); TextButton({ confirmDel = m }) { Text("מחק מהטלפון") } }
                            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({ sel = m.key; WModels.select(ctx, m.key); WModels.startDownload(ctx, m, wifiOnly = true) }) { Text("הורד ב-Wi-Fi") }
                                OutlinedButton({ sel = m.key; WModels.select(ctx, m.key); WModels.startDownload(ctx, m, wifiOnly = false) }) { Text("הורד עכשיו") }
                            }
                        }
                    }
                }
            }
            WModels.lastError?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
    confirmDel?.let { m ->
        AlertDialog(onDismissRequest = { confirmDel = null },
            title = { Text("למחוק את המודל?") },
            text = { Text("יתפנו ${mb(m.size)}. כדי לתמלל שוב תצטרך להוריד אותו מחדש.") },
            confirmButton = { TextButton({ WModels.delete(ctx, m); confirmDel = null }) { Text("מחק") } },
            dismissButton = { TextButton({ confirmDel = null }) { Text("ביטול") } })
    }
}

private data class Snap(val status: String, val text: String, val dur: Long, val diag: String, val error: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemCard(item: Transcripts.Item, s: Snap, expanded: Boolean, modelReady: Boolean, onToggle: () -> Unit, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var text by remember(item.id, s.status, s.text) { mutableStateOf(s.text) }
    val edited = remember(item.id) { arrayOfNulls<String>(1) } // what the user actually typed (null = untouched)
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var confirmDel by remember { mutableStateOf(false) }
    DisposableEffect(item.id) { onDispose { player?.release(); player = null } }
    fun go(extra: Intent.() -> Unit) {
        if (text != item.text) Transcripts.update(ctx, item, text)
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).apply(extra))
        onFinish()
    }
    val head = listOfNotNull(item.source.takeIf { s -> s.isNotBlank() }, Instant.ofEpochMilli(item.createdAt).atZone(ZoneId.systemDefault()).format(HM),
        s.dur.takeIf { d -> d > 0 }?.let { d -> fmtDur(d) }).joinToString(" · ")

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = cs.surface)) {
        Column(Modifier.clickable(onClick = onToggle).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(head, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Text(when (s.status) {
                    "queued" -> if (modelReady) "⏳ בתור" else "⏳ ממתין למודל"
                    "running" -> "🎧 מתמלל"
                    "error" -> "⚠️ נכשל"
                    "cancelled" -> "⏹ בוטל"
                    else -> ""
                }, style = MaterialTheme.typography.labelLarge, color = cs.primary)
            }
            when (s.status) {
                "running" -> {
                    val p = Transcripts.progress
                    if (p > 0) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${Transcripts.phase} ${if (p > 0) "$p%" else ""}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ Transcripts.cancelRunning() }) { Text("עצור") }
                    }
                }
                "queued" -> Text("⏳ ממתין בתור…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                "error", "cancelled" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.error.ifBlank { "התמלול הופסק" }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = cs.error)
                    TextButton({ Transcripts.retry(ctx, item) }) { Text("נסה שוב") }
                }
                "done" -> if (!expanded) Text(s.text.ifBlank { "(לא זוהה דיבור)" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (expanded) {
                if (s.diag.isNotBlank()) Text(s.diag, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                if (s.status == "done" && s.text.isBlank()) TextButton({ Transcripts.retry(ctx, item) }) { Text("🔁 לא זוהה דיבור — נסה לתמלל שוב") }
                if (s.status == "done") OutlinedTextField(text, { v -> text = v; edited[0] = v }, Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 27.sp), minLines = 3,
                    placeholder = { Text("(לא זוהה דיבור)") })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AssistChip({
                        val pl = player
                        if (pl != null) { pl.release(); player = null }
                        else runCatching {
                            player = MediaPlayer().apply { setDataSource(item.path); setOnCompletionListener { mp -> mp.release(); player = null }; prepare(); start() }
                        }.onFailure { Toast.makeText(ctx, "אי אפשר לנגן", Toast.LENGTH_SHORT).show() }
                    }, label = { Text(if (player != null) "⏹ עצור" else "▶ השמע") })
                    if (s.status == "done" && text.isNotBlank()) {
                        AssistChip({
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("תמלול", text))
                            Toast.makeText(ctx, "הועתק", Toast.LENGTH_SHORT).show()
                        }, label = { Text("📋 העתק") })
                        AssistChip({
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "שיתוף התמלול"))
                        }, label = { Text("↗ שתף") })
                        AssistChip({
                            scope.launch {
                                val n = newNote(ctx)
                                val title = "הודעה קולית" + (if (item.source.isNotBlank()) " · ${item.source}" else "") + " · " +
                                    Instant.ofEpochMilli(item.createdAt).atZone(ZoneId.systemDefault()).format(HM)
                                val html = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")
                                Notes.save(ctx, n.copy(title = title, html = html, plain = text))
                                go { putExtra("trNote", n.id) }
                            }
                        }, label = { Text("📝 שמור כפתק") })
                        AssistChip({ go { putExtra("trTask", text) } }, label = { Text("⏰ תזכורת") })
                        AssistChip({ go { putExtra("trEvent", text) } }, label = { Text("📅 אירוע ביומן") })
                    }
                    AssistChip({ confirmDel = true }, label = { Text("🗑 מחק") })
                }
            }
        }
    }
    if (confirmDel) AlertDialog(onDismissRequest = { confirmDel = false },
        title = { Text("למחוק את התמלול?") }, text = { Text("ההקלטה והטקסט יימחקו מהרשימה.") },
        confirmButton = { TextButton({ confirmDel = false; Transcripts.remove(ctx, item) }) { Text("מחק") } },
        dismissButton = { TextButton({ confirmDel = false }) { Text("ביטול") } })
    // keep edits even if the screen is closed without pressing a button
    // (only real edits are saved: an old, blank copy of the text must never overwrite a transcript that finished meanwhile)
    DisposableEffect(item.id) { onDispose { edited[0]?.let { e -> if (e != item.text && item.status == "done") Transcripts.update(ctx, item, e) } } }
}
