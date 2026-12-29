package com.ilan.reminders

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Plain-text files: UTF-8 (with or without BOM) or, when the bytes are not valid UTF-8, Windows-1255 (Hebrew). */
object Txt {
    fun decode(b: ByteArray): String {
        var s = 0
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) s = 3
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b, s, b.size - s)).toString()
        } catch (_: Exception) { String(b, java.nio.charset.Charset.forName("windows-1255")) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TxtScreen(file: File, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var text by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(17) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(file) { text = withContext(Dispatchers.IO) { runCatching { Txt.decode(file.docBytes()) }.getOrDefault("") } }

    fun save() {
        val t = text ?: return
        runCatching { file.docWrite(t.toByteArray(Charsets.UTF_8)) }
            .onSuccess { dirty = false; Toast.makeText(ctx, "נשמר", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "השמירה נכשלה", Toast.LENGTH_SHORT).show() }
    }
    fun finish() { if (dirty) confirm = true else onClose() }
    BackHandler { finish() }

    val style = TextStyle(fontSize = size.sp, lineHeight = (size * 1.55f).sp, textDirection = TextDirection.Content, color = cs.onSurface)
    Column(Modifier.fillMaxSize().background(cs.surface).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ finish() }) { Icon(Icons.Default.Check, "סיום") }
            Column(Modifier.weight(1f)) {
                Text(file.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(if (text == null) "טוען…" else if (dirty) "יש שינויים שלא נשמרו" else "קובץ טקסט", fontSize = 12.sp, color = cs.onSurfaceVariant)
            }
            if (dirty) TextButton({ save() }) { Text("שמור") }
            TextButton({ if (size > 11) size -= 2 }) { Text("A-") }
            TextButton({ if (size < 40) size += 2 }) { Text("A+") }
            TextButton({ edit = !edit }) { Text(if (edit) "📖 קריאה" else "✏️ עריכה") }
            TextButton({ Docs.share(ctx, file) }) { Text("📤") }
        }
        HorizontalDivider()
        val t = text
        if (t != null) {
            if (edit) {
                TextField(
                    value = t, onValueChange = { text = it; dirty = true }, textStyle = style,
                    modifier = Modifier.fillMaxSize(),
                    colors = TextFieldDefaults.colors(focusedContainerColor = cs.surface, unfocusedContainerColor = cs.surface, focusedIndicatorColor = cs.surface, unfocusedIndicatorColor = cs.surface)
                )
            } else {
                val lines = remember(t) { t.split('\n') }
                SelectionContainer {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                        items(lines) { l -> Text(l.trimEnd('\r').ifEmpty { " " }, Modifier.fillMaxWidth(), style = style) }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("שינויים שלא נשמרו") },
        text = { Text("לשמור לפני היציאה?") },
        confirmButton = { TextButton({ confirm = false; save(); onClose() }) { Text("שמור ויצא") } },
        dismissButton = { Row { TextButton({ confirm = false }) { Text("ביטול") }; TextButton({ confirm = false; onClose() }) { Text("יציאה בלי לשמור") } } }
    )
}
