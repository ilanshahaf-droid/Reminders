package com.ilan.reminders

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Opened from the widget's ⚙️ (or long-press → settings): which info cards and app shortcuts this widget shows. */
class HubWidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        // adding the widget is never cancelled by leaving this screen: the defaults apply
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val cards0 = WidgetCfg.cards(this, id).map { it.key }
        val apps0 = WidgetCfg.apps(this, id).map { it.key }
        setContent {
            AppTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ConfigScreen(cards0, apps0,
                        onSave = { cs, ap -> WidgetCfg.save(this, id, cs, ap); HubWidget.update(this, id); finish() },
                        onCancel = { finish() })
                }
            }
        }
    }
}

private const val MAX_APPS = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigScreen(cards0: List<String>, apps0: List<String>, onSave: (List<String>, List<String>) -> Unit, onCancel: () -> Unit) {
    val cards = remember { mutableStateListOf<String>().apply { addAll(cards0) } }
    val apps = remember { mutableStateListOf<String>().apply { addAll(apps0) } }
    Scaffold(
        topBar = { TopAppBar(title = { Text("מה יופיע בווידג'ט") }) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { onSave(cards.toList(), apps.toList()) }, Modifier.weight(1f)) { Text("שמירה") }
                OutlinedButton(onClick = onCancel) { Text("ביטול") }
            }
        }
    ) { pad ->
        LazyColumn(Modifier.padding(pad).padding(horizontal = 16.dp)) {
            item {
                Text("כרטיסי מידע", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
                Text("לפי סדר הבחירה. בווידג'ט הגדול נכנסים עד 6, בבינוני 3; בשורה (4x1) הם מוצגים כמספרים.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(WidgetCfg.CARDS) { cd ->
                val pos = cards.indexOf(cd.key)
                PickRow(cd.name, cd.icon, Color(cd.color), pos, true) { if (pos >= 0) cards.remove(cd.key) else cards.add(cd.key) }
            }
            item {
                Spacer(Modifier.height(14.dp))
                Text("קיצורי אפליקציות (${apps.size}/$MAX_APPS)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("שורת אייקונים בתחתית הווידג'ט. אפליקציה מותקנת נפתחת ישירות.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(WidgetCfg.APPS) { a ->
                val pos = apps.indexOf(a.key)
                PickRow(a.name, a.icon, Color(a.color), pos, pos >= 0 || apps.size < MAX_APPS) { if (pos >= 0) apps.remove(a.key) else if (apps.size < MAX_APPS) apps.add(a.key) }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun PickRow(name: String, icon: Int, color: Color, pos: Int, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(color, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Text(name, Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 15.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .4f))
        if (pos >= 0) Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Text("${pos + 1}", color = MaterialTheme.colorScheme.onPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        } else Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape))
    }
}
