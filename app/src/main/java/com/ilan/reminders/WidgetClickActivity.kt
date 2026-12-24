package com.ilan.reminders

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Invisible trampoline for taps inside the task-list widget: a tap on the circle completes the reminder, a tap on the row opens the app. */
class WidgetClickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra("id", -1L)
        if (intent.getStringExtra("op") == "done" && id > 0) {
            sendBroadcast(Intent(this, ActionReceiver::class.java).setAction("DONE").putExtra("id", id))
        } else {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
