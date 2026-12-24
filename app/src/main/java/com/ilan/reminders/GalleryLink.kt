package com.ilan.reminders

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.widget.Toast
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** Links with "גלריה+" (com.ilan.gallery): photos of a day/event, photos → reminder / event, OCR of screenshots. */
object GalleryLink {
    const val PKG = "com.ilan.gallery"

    fun installed(c: Context) = runCatching { c.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    /** Opens גלריה+ on the photos taken between [start] and [end] */
    fun openRange(c: Context, start: Long, end: Long, title: String) {
        runCatching {
            c.startActivity(Intent("com.ilan.gallery.SHOW_RANGE").setPackage(PKG)
                .putExtra("start", start).putExtra("end", end).putExtra("title", title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Toast.makeText(c, "צריך לעדכן את גלריה+ לגרסה האחרונה", Toast.LENGTH_LONG).show() }
    }

    private fun decode(c: Context, uri: Uri, max: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            val k = max.toFloat() / maxOf(info.size.width, info.size.height)
            if (k < 1f) d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()

    /** Photos → one PDF (a page per photo, A4) in the Documents tab */
    fun imagesToPdf(c: Context, uris: List<Uri>, title: String): File? = runCatching {
        val pdf = PdfDocument()
        var n = 0
        for (u in uris) {
            val bmp = decode(c, u, 2000) ?: continue
            val pw = 595; val ph = 842   // A4 in points
            val k = minOf((pw - 40f) / bmp.width, (ph - 40f) / bmp.height)
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, ++n).create())
            val w = bmp.width * k; val h = bmp.height * k
            page.canvas.drawBitmap(bmp, null, android.graphics.RectF((pw - w) / 2, (ph - h) / 2, (pw + w) / 2, (ph + h) / 2),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            pdf.finishPage(page); bmp.recycle()
        }
        if (n == 0) { pdf.close(); return null }
        val f = Docs.unique(c, title, "pdf")
        f.outputStream().use { pdf.writeTo(it) }
        pdf.close()
        DocCrypt.encryptInPlace(f)
        Docs.setSource(c, f.name, "גלריה+")
        f
    }.getOrNull()

    /** Hebrew + English text of a photo (Tesseract, on the phone) */
    fun ocr(c: Context, uri: Uri): String = runCatching {
        val bmp = decode(c, uri, 2200) ?: return ""
        val api = TessBaseAPI()
        try {
            if (!api.init(Ocr.dataPath(c), "heb+eng")) return ""
            api.setImage(bmp)
            api.getUTF8Text().orEmpty().trim()
        } finally { runCatching { api.recycle() }; bmp.recycle() }
    }.getOrDefault("")

    private val DAY_WORDS = listOf("מחר", "מחרתיים", "היום", "הערב", "ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת", "בשעה", "פגישה", "נפגש", "נקבע")
    private val DATE_RX = Regex("""\b\d{1,2}[./]\d{1,2}([./]\d{2,4})?\b""")

    /** The part of a chat screenshot that talks about the date/time — the rest is message times and noise */
    fun bestSnippet(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""
        fun score(l: String) = DAY_WORDS.count { l.contains(it) } * 2 + (if (DATE_RX.containsMatchIn(l)) 3 else 0) +
            (if (Regex("""ב-?\s?\d{1,2}(:\d{2})?""").containsMatchIn(l)) 1 else 0)
        val i = lines.indices.maxByOrNull { score(lines[it]) } ?: 0
        if (score(lines[i]) == 0) return lines.first()
        return listOfNotNull(lines[i], lines.getOrNull(i + 1)?.takeIf { score(it) > 0 }).joinToString(" ")
    }
}
