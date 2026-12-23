package com.ilan.reminders

import android.app.KeyguardManager
import android.content.Context

/** What may be shown while the phone is locked / on the home-screen widgets. Defaults protect the content. */
object Privacy {
    private fun p(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    /** reminder / event notifications and the full-screen alert show only a generic text while the phone is locked (default: on) */
    fun hideOnLock(c: Context) = p(c).getBoolean("hideOnLock", true)
    fun setHideOnLock(c: Context, v: Boolean) = p(c).edit().putBoolean("hideOnLock", v).apply()
    /** the task list widget shows "n tasks" instead of the titles (default: off, the widget is useless without titles) */
    fun hideInWidgets(c: Context) = p(c).getBoolean("hideInWidgets", false)
    fun setHideInWidgets(c: Context, v: Boolean) { p(c).edit().putBoolean("hideInWidgets", v).apply(); runCatching { kotlinx.coroutines.runBlocking { ReminderWidget.refreshNow(c) } } }
    fun locked(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    /** true when the content must not be shown right now */
    fun hideNow(c: Context) = hideOnLock(c) && locked(c)
}
