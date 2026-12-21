package com.ilan.reminders

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Hebrew-capable text recognition of a picture through the Gemini API (the key is the user's own, kept in the app prefs) */
object GeminiOcr {
    var lastError = ""
    fun key(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE).getString("geminiKey", "").orEmpty()
    fun setKey(c: Context, k: String) { c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("geminiKey", k.trim()).apply() }

    /** the transcribed text, or null (see [lastError]) */
    suspend fun transcribe(c: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val key = key(c); if (key.isBlank()) { lastError = "חסר מפתח Gemini"; return@runCatching null }
            val src = c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: run { lastError = "לא ניתן לקרוא את התמונה"; return@runCatching null }
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(src, 0, src.size, o)
            var sample = 1; while (maxOf(o.outWidth, o.outHeight) / sample > 2600) sample *= 2
            var bmp = android.graphics.BitmapFactory.decodeByteArray(src, 0, src.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                ?: run { lastError = "קובץ התמונה לא נתמך"; return@runCatching null }
            val ex = runCatching { c.contentResolver.openInputStream(uri)?.use { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) } }.getOrNull() ?: 1
            val deg = when (ex) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            if (deg != 0f) bmp = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(deg) }, true)
            val bo = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, bo)
            val prompt = "תמלל במדויק את כל הטקסט שמופיע בתמונה, בשפה שבה הוא כתוב (בעיקר עברית). שמור על סדר הקריאה, על פסקאות ועל רשימות. אל תוסיף הסברים, כותרות או הערות משלך ואל תתרגם – החזר רק את הטקסט. אם אין בתמונה טקסט, החזר: [אין טקסט]"
            val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)))))))
                .put("generationConfig", JSONObject().put("temperature", 0))
            val con = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent").openConnection() as HttpURLConnection
            try {
                con.requestMethod = "POST"; con.connectTimeout = 15000; con.readTimeout = 90000; con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json"); con.setRequestProperty("x-goog-api-key", key)
                con.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = con.responseCode
                val txt = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val msg = runCatching { JSONObject(txt).getJSONObject("error").optString("message") }.getOrDefault("").take(160)
                    lastError = if (code == 402) "בעיית חיוב בחשבון גוגל – $msg" else when (code) { 400, 403 -> "המפתח לא תקין או לא מורשה ($code)"; 429 -> "חרגת ממגבלת השימוש, נסה שוב בעוד דקה"; else -> "שגיאה $code $msg" }
                    return@runCatching null
                }
                val parts = JSONObject(txt).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val sb = StringBuilder(); for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
                sb.toString().trim().ifBlank { lastError = "לא זוהה טקסט"; null }
            } finally { con.disconnect() }
        }.getOrElse { lastError = it.message.orEmpty(); null }
    }
}
