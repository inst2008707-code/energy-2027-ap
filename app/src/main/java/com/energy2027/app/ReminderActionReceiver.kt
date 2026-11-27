package com.energy2027.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

class ReminderActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_MARK_DONE = "com.energy2027.app.ACTION_MARK_DONE"
        const val ACTION_SNOOZE = "com.energy2027.app.ACTION_SNOOZE"
        const val ACTION_FIRE_REMINDER = "com.energy2027.app.ACTION_FIRE_REMINDER"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        when (intent.action) {
            ACTION_MARK_DONE -> {
                val eventId = intent.getStringExtra("event_id") ?: return
                val notifId = intent.getIntExtra("notif_id", 0)
                prefs.edit().putBoolean("done_$eventId", true).apply()
                if (notifId != 0) nm.cancel(notifId)
                Toast.makeText(context, "عاش! تم تسجيل الإنجاز وإيقاف التذكير لهذا الموعد ✅", Toast.LENGTH_LONG).show()
            }

            ACTION_SNOOZE -> {
                val eventId = intent.getStringExtra("event_id") ?: return
                val notifId = intent.getIntExtra("notif_id", 0)
                val title = intent.getStringExtra("title") ?: "تذكير بموعد التسليم"
                val body = intent.getStringExtra("body") ?: "لا تنسَ إنهاء المطلوب قبل انتهاء الوقت!"
                val isReport = intent.getBooleanExtra("is_report", true)

                if (notifId != 0) nm.cancel(notifId)

                // إعادة التذكير بعد 3 ساعات
                val triggerAt = System.currentTimeMillis() + (3L * 60L * 60L * 1000L)
                prefs.edit().putLong("snooze_$eventId", triggerAt).apply()

                val fireIntent = Intent(context, ReminderActionReceiver::class.java).apply {
                    action = ACTION_FIRE_REMINDER
                    putExtra("event_id", eventId)
                    putExtra("title", title)
                    putExtra("body", body)
                    putExtra("is_report", isReport)
                }
                val pi = PendingIntent.getBroadcast(
                    context,
                    (eventId.hashCode() and 0x7fffffff) % 50000,
                    fireIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)

                Toast.makeText(context, "تمام، هنفكّرك تاني بعد 3 ساعات ⏳", Toast.LENGTH_LONG).show()
            }

            ACTION_FIRE_REMINDER -> {
                val eventId = intent.getStringExtra("event_id") ?: "manual"
                if (prefs.getBoolean("done_$eventId", false)) return
                val title = intent.getStringExtra("title") ?: "⏰ تذكير من منصة هندسة الطاقة"
                val body = intent.getStringExtra("body") ?: "اضغط لفتح التطبيق ومراجعة الموعد."
                val isReport = intent.getBooleanExtra("is_report", true)
                val notifId = (eventId.hashCode() and 0x7fffffff) % 40000 + 3000

                NotificationHelper.showDeadlineCheckinNotification(
                    context = context,
                    notifId = notifId,
                    eventId = eventId,
                    title = title,
                    body = body,
                    isReport = isReport
                )
            }
        }
    }
}
