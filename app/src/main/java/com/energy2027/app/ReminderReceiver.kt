package com.energy2027.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val eventId = intent.getStringExtra("event_id") ?: return
        val title = intent.getStringExtra("title") ?: "تذكير من منصة هندسة الطاقة"
        val body = intent.getStringExtra("body") ?: "لديك موعد دراسي قريب."

        val prefs = context.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val doneSet = prefs.getStringSet(NotificationHelper.KEY_DONE_EVENTS, emptySet()) ?: emptySet()

        if (!doneSet.contains(eventId)) {
            NotificationHelper.showNotification(
                context = context,
                notificationId = eventId.hashCode(),
                channelId = NotificationHelper.CHANNEL_REMINDERS,
                title = title,
                body = body,
                targetPage = "schedule"
            )
        }

        NotificationHelper.cancelAlarmReminder(context, eventId)
    }
}
