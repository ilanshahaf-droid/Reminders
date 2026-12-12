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
        val home0 = WidgetCfg.setFor(this, id, work = false)
        val work0 = WidgetCfg.setFor(this, id, work = true)
        val ctx0 = WidgetCfg.ctxOn(this, id)
        val rules0 = WidgetCfg.rules(this)
        setContent {
            AppTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ConfigScreen(ctx0, home0, work0, rules0,
                        onSave = { ctx, h, w, r ->
                            WidgetCfg.saveAll(this, id, ctx, h, w); WidgetCfg.saveRules(this, r)
                            HubWidget.updateAll(this); finish()
                        },
                        onCancel = { finish() })
                }
            }
        }
    }
}

private const val MAX_APPS = 5

private val DAYS = listOf(java.util.Calendar.SUNDAY to "א׳", java.util.Calendar.MONDAY to "ב׳", java.util.Calendar.TUESDAY to "ג׳",
    java.util.Calendar.WEDNESDAY to "ד׳", java.util.Calendar.THURSDAY to "ה׳", java.util.Calendar.FRIDAY to "ו׳", java.util.Calendar.SATURDAY to "ש׳")
private fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigScreen(
    ctx0: Boolean, home0: Pair<List<String>, List<String>>, work0: Pair<List<String>, List<String>>, rules0: List<WidgetCfg.Rule>,
    onSave: (Boolean, Pair<List<String>, List<String>>, Pair<List<String>, List<String>>, List<WidgetCfg.Rule>) -> Unit,
    onCancel: () -> Unit
) {
    var ctx by remember { mutableStateOf(ctx0) }
    var tab by remember { mutableStateOf(0) }          // 0 home set, 1 work set
    val hCards = remember { mutableStateListOf<String>().apply { addAll(home0.first) } }
    val hApps = remember { mutableStateListOf<String>().apply { addAll(home0.second) } }
    val wCards = remember { mutableStateListOf<String>().apply { addAll(work0.first) } }
    val wApps = remember { mutableStateListOf<String>().apply { addAll(work0.second) } }
    val rules = remember { mutableStateListOf<WidgetCfg.Rule>().apply { addAll(rules0) } }
    val cards = if (ctx && tab == 1) wCards else hCards
    val apps = if (ctx && tab == 1) wApps else hApps
    Scaffold(
        topBar = { TopAppBar(title = { Text("מה יופיע בווידג'ט") }) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { onSave(ctx, hCards.toList() to hApps.toList(), wCards.toList() to wApps.toList(), rules.toList()) }, Modifier.weight(1f)) { Text("שמירה") }
                OutlinedButton(onClick = onCancel) { Text("ביטול") }
            }
        }
    ) { pad ->
        LazyColumn(Modifier.padding(pad).padding(horizontal = 16.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(top = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("משתנה לפי עבודה / בית", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Text("בשעות העבודה הווידג'ט מציג סט אחר של כרטיסים וקיצורים, ומתחלף לבד. הקשה על \"💼 עבודה / 🏠 בית\" בראש הווידג'ט מחליפה ידנית עד חצות.",
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = ctx, onCheckedChange = { ctx = it })
                        }
                        if (ctx) {
                            Spacer(Modifier.height(10.dp))
                            Text("שעות העבודה", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            rules.forEachIndexed { i, r -> RuleRow(r, onChange = { rules[i] = it }, onDelete = { rules.removeAt(i) }) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { rules.add(WidgetCfg.Rule(java.util.Calendar.SUNDAY, 9 * 60, 14 * 60, "עבודה")) }) { Text("＋ שעות") }
                                TextButton(onClick = { rules.clear(); rules.addAll(WidgetCfg.DEFAULT_RULES) }) { Text("איפוס ללו״ז שלי") }
                            }
                        }
                    }
                }
                if (ctx) {
                    Spacer(Modifier.height(10.dp))
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("🏠 בבית") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("💼 בעבודה") })
                    }
                }
                Text("כרטיסי מידע", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(top = 10.dp))
                Text("לפי סדר הבחירה. בווידג'ט הגדול נכנסים עד 6, בבינוני 3; בשורה (4x1) הם מוצגים כמספרים.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(WidgetCfg.CARDS, key = { "c" + it.key + tab }) { cd ->
                val pos = cards.indexOf(cd.key)
                PickRow(cd.name, cd.icon, Color(cd.color), pos, true) { if (pos >= 0) cards.remove(cd.key) else cards.add(cd.key) }
            }
            item {
                Spacer(Modifier.height(14.dp))
                Text("קיצורי אפליקציות (${apps.size}/$MAX_APPS)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("שורת אייקונים בתחתית הווידג'ט. אפליקציה מותקנת נפתחת ישירות.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(WidgetCfg.APPS, key = { "a" + it.key + tab }) { a ->
                val pos = apps.indexOf(a.key)
                PickRow(a.name, a.icon, Color(a.color), pos, pos >= 0 || apps.size < MAX_APPS) { if (pos >= 0) apps.remove(a.key) else if (apps.size < MAX_APPS) apps.add(a.key) }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun Step(s: String, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) =
    Box(Modifier.size(30.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Text(s, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold) }

@Composable
private fun RuleRow(r: WidgetCfg.Rule, onChange: (WidgetCfg.Rule) -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        val dayName = DAYS.firstOrNull { it.first == r.day }?.second ?: "?"
        AssistChip(onClick = {
            val i = DAYS.indexOfFirst { it.first == r.day }
            onChange(r.copy(day = DAYS[(i + 1) % DAYS.size].first))
        }, label = { Text("יום $dayName") })
        Spacer(Modifier.width(4.dp))
        Step("−") { onChange(r.copy(from = (r.from - 30).coerceAtLeast(0))) }
        Text(hhmm(r.from), fontSize = 14.sp)
        Step("+") { onChange(r.copy(from = (r.from + 30).coerceAtMost(r.to - 30))) }
        Text("–")
        Step("−") { onChange(r.copy(to = (r.to - 30).coerceAtLeast(r.from + 30))) }
        Text(hhmm(r.to), fontSize = 14.sp)
        Step("+") { onChange(r.copy(to = (r.to + 30).coerceAtMost(24 * 60))) }
        Spacer(Modifier.weight(1f))
        Step("✕", MaterialTheme.colorScheme.error, onDelete)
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
