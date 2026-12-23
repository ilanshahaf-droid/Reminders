package com.ilan.reminders

import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Every editor WebView only ever shows the app's own pages (file:///android_asset). It gets no file / content access of its own, no mixed content,
 * and it can never navigate away to another address (the JavaScript bridge would go with it): links to the outside open in the browser instead.
 */
fun WebView.harden() {
    settings.allowFileAccess = false            // file:///android_asset keeps working: this flag does not cover assets
    settings.allowContentAccess = false
    @Suppress("DEPRECATION") settings.allowFileAccessFromFileURLs = false
    @Suppress("DEPRECATION") settings.allowUniversalAccessFromFileURLs = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setGeolocationEnabled(false)
    webViewClient = object : WebViewClient() {
        private fun local(u: String) = u.startsWith("file:///android_asset/") || u.startsWith("blob:") || u.startsWith("data:") || u == "about:blank"
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            val u = r.url.toString()
            if (local(u)) return false
            if (r.isForMainFrame && (r.url.scheme == "http" || r.url.scheme == "https" || r.url.scheme == "mailto" || r.url.scheme == "tel"))
                runCatching { v.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return true        // never load it inside the editor
        }
    }
}
