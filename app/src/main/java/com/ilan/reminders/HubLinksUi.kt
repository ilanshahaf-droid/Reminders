package com.ilan.reminders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Settings: which installed app the "מסך בית" widget opens for each of the web apps. */
@Composable
fun HubLinksDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val all = remember { Hub.launchables(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf<Hub.WebApp?>(null) }
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClick = onClose) { Text("סגירה") } },
        title = { Text("פתיחת אפליקציות ממסך הבית") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("לכל אפליקציה במסך הבית ובווידג'ט: איזו אפליקציה מותקנת תיפתח. \"אוטומטי\" מחפש אפליקציה מותקנת בשם המתאים.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                key(tick) {
                    Hub.WEB_APPS.forEach { app ->
                        val ch = Hub.choice(ctx, app.key)
                        val found = Hub.targetPkg(ctx, app)
                        val label = when {
                            ch == "browser" -> "דפדפן"
                            found != null -> (all.firstOrNull { it.pkg == found }?.label ?: found) + if (ch.isBlank()) " (אוטומטי)" else ""
                            else -> "לא נמצאה אפליקציה – דפדפן"
                        }
                        Row(Modifier.fillMaxWidth().clickable { picking = app }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(app.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Text(label, style = MaterialTheme.typography.bodySmall, color = if (found == null && ch != "browser") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider()
                    }
                }
            }
        })
    picking?.let { app ->
        AlertDialog(onDismissRequest = { picking = null }, confirmButton = { TextButton(onClick = { picking = null }) { Text("ביטול") } },
            title = { Text("לפתוח את \"${app.name}\" עם") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item { Text("אוטומטי", Modifier.fillMaxWidth().clickable { Hub.setChoice(ctx, app.key, ""); picking = null; tick++ }.padding(vertical = 10.dp), fontWeight = FontWeight.Bold) }
                    item { Text("דפדפן", Modifier.fillMaxWidth().clickable { Hub.setChoice(ctx, app.key, "browser"); picking = null; tick++ }.padding(vertical = 10.dp)) }
                    item { HorizontalDivider() }
                    items(all) { l ->
                        Text(l.label, Modifier.fillMaxWidth().clickable { Hub.setChoice(ctx, app.key, l.pkg); picking = null; tick++ }.padding(vertical = 10.dp))
                    }
                }
            })
    }
}
