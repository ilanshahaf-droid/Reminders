package com.ilan.reminders

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Receives com.ilan.reminders://auth?code=... after Google sign-in and finishes the login; com.ilan.reminders://open just opens the app. */
class AuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        // com.ilan.reminders://open (from the home hub page): just bring the app up, no sign-in handling
        if (intent?.data?.host == "open") {
            // com.ilan.reminders://open/app/<package>: the home hub opens one of Ilan's other apps through here
            val path = intent?.data?.path ?: ""
            // com.ilan.reminders://open/web?u=<address>: open one of Ilan's web apps in its installed app
            if (path == "/web") {
                val u = intent?.data?.getQueryParameter("u") ?: ""
                if (u.startsWith("https://ilanshahaf-droid.github.io/")) startActivity(Hub.webIntent(this, u, intent?.data?.getQueryParameter("n")))
                finish(); return
            }
            if (path.startsWith("/app/")) {
                val pkg = path.removePrefix("/app/").trim('/')
                val launch = if (pkg in Hub.MY_APPS) packageManager.getLaunchIntentForPackage(pkg) else null
                if (launch != null) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Hub.MY_APPS_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish(); return
            }
            // com.ilan.reminders://open/tasks or /overdue opens the reminder list with that filter
            val f = when (intent?.data?.path) { "/tasks" -> "today"; "/overdue" -> "overdue"; else -> null }
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply { if (f != null) putExtra("openFilter", f) })
            finish(); return
        }
        val data = intent?.data
        val code = data?.getQueryParameter("code")
        val err = data?.getQueryParameter("error_description") ?: data?.getQueryParameter("error")
        // com.ilan.reminders://auth/hub?code=... : Google sign-in for the "מסך בית" widget (Down to the bone project)
        if (data?.path == "/hub") {
            CoroutineScope(Dispatchers.Main).launch {
                val msg = if (code != null) withContext(Dispatchers.IO) { Hub.finishDown(app, code) } else "❌ " + (err ?: "ההתחברות בוטלה")
                Toast.makeText(app, if (msg == "ok") "הווידג'ט מסך בית מחובר" else msg, Toast.LENGTH_LONG).show()
            }
            finish(); return
        }
        CoroutineScope(Dispatchers.Main).launch {
            val msg = when {
                code != null -> {
                    val r = withContext(Dispatchers.IO) { Sync.finishGoogle(app, code) }
                    if (r == "ok") withContext(Dispatchers.IO) { Sync.syncNow(app) } else r
                }
                else -> "❌ " + (err ?: "ההתחברות בוטלה")
            }
            Toast.makeText(app, if (msg.startsWith("❌")) msg else "התחברת עם Google · $msg", Toast.LENGTH_LONG).show()
        }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
