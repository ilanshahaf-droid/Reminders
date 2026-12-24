package com.ilan.reminders

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A file-type icon like a file manager's: a sheet of paper with a folded corner and a coloured badge (W Word, X Excel, P PowerPoint, PDF). */
@Composable
fun DocTypeIcon(ext: String, size: Dp = 40.dp) {
    val e = ext.lowercase()
    val (badge, letter) = when (e) {
        "docx", "doc" -> Color(0xFF2B6CE4) to "W"
        "xlsx", "xls", "csv" -> Color(0xFF1E8E4E) to "X"
        "pptx", "ppt" -> Color(0xFFD9541E) to "P"
        "pdf" -> Color(0xFFD93B30) to "PDF"
        "txt" -> Color(0xFF6B7280) to "T"
        else -> Color(0xFF6B7280) to "?"
    }
    val paper = Color(0xFFF4F5F7); val edge = Color(0xFFB8BDC7)
    Box(Modifier.size(size)) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width * 0.78f; val h = this.size.height; val x0 = this.size.width * 0.11f; val f = w * 0.30f
            val page = Path().apply {
                moveTo(x0, 2f); lineTo(x0 + w - f, 2f); lineTo(x0 + w, f + 2f); lineTo(x0 + w, h - 2f); lineTo(x0, h - 2f); close()
            }
            drawPath(page, paper); drawPath(page, edge, style = Stroke(width = 2.5f))
            val fold = Path().apply { moveTo(x0 + w - f, 2f); lineTo(x0 + w - f, f + 2f); lineTo(x0 + w, f + 2f) }
            drawPath(fold, edge, style = Stroke(width = 2.5f))
            // a few grey "text" lines on the sheet
            for (i in 0 until 3) { val y = h * (0.40f + i * 0.13f); drawLine(Color(0xFFD5D9E0), Offset(x0 + w * 0.2f, y), Offset(x0 + w * 0.8f, y), strokeWidth = 3f) }
        }
        if (e == "pdf") {
            Box(Modifier.align(Alignment.BottomStart).background(Color.White, RoundedCornerShape(2.dp)).border(1.5.dp, badge, RoundedCornerShape(2.dp)).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
                Text(letter, color = badge, fontSize = (size.value * 0.26f).sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            }
        } else {
            Box(Modifier.align(Alignment.BottomStart).size(size * 0.5f).background(badge, RoundedCornerShape(size * 0.1f)), contentAlignment = Alignment.Center) {
                Text(letter, color = Color.White, fontSize = (size.value * 0.30f).sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
