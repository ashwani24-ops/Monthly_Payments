package com.ashwani.monthlypayments

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/** Daily alarms; also re-arms them after reboot, app update or clock change. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Reminders.ACTION_DAILY -> Reminders.notifyDue(context)
            Reminders.ACTION_MIDNIGHT -> {
                Backup.maybeAuto(context)
                Reminders.refreshActive(context)
            }
        }
        Widget.update(context)
        Reminders.reschedule(context)
    }
}

/** Buttons on a reminder notification. Not exported: only this app can send these. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val key = intent.getStringExtra("key") ?: return
        val nm = context.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            Reminders.ACTION_PAID -> {
                val name = Store.markPaid(context, id, key)
                nm.cancel(Reminders.TAG, Reminders.notifId(id, key))
                Reminders.refreshActive(context)
                Widget.update(context)
                MainActivity.reloadIfOpen()
                if (name != null) Toast.makeText(context, "$name marked as paid", Toast.LENGTH_SHORT).show()
            }
            Reminders.ACTION_SNOOZE -> {
                nm.cancel(Reminders.TAG, Reminders.notifId(id, key))
                Reminders.refreshActive(context)
                Reminders.snooze(context, id, key)
                Toast.makeText(context, "I’ll remind you in 1 hour", Toast.LENGTH_SHORT).show()
            }
            Reminders.ACTION_SNOOZE_FIRE -> Reminders.notifyOne(context, id, key)
        }
    }
}
