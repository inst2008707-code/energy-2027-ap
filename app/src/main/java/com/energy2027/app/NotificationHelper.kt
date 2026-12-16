package com.energy2027.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

object NotificationHelper {

    const val CHANNEL_UPDATES = "energy_updates_channel"
    const val CHANNEL_REMINDERS = "energy_reminders_channel"
    const val PREFS_NAME = "energy_2027_prefs"
    const val KEY_LAST_NOTIF_TS = "last_notif_ts"
    const val KEY_DONE_EVENTS = "done_events_set"
    const val KEY_SHOWN_ASSESSMENTS = "shown_assessments_set"
    const val KEY_SCHEDULED_REMINDERS = "scheduled_reminders_json"
    const val KEY_ACTIVE_NOTIF_EXPIRIES = "active_notif_expiries_json"
    const val EXTRA_TARGET_PAGE = "extra_target_page"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val updatesChannel = NotificationChannel(
                CHANNEL_UPDATES,
                "إشعارات وتحديثات المنصة",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "الإعلانات والملفات والمواعيد الجديدة من منصة هندسة الطاقة"
            }

            val remindersChannel = NotificationChannel(
                CHANNEL_REMINDERS,
                "تذكيرات الامتحانات والتقارير",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيهات ومنبهات المواعيد والتقارير القريبة"
            }

            nm.createNotificationChannel(updatesChannel)
            nm.createNotificationChannel(remindersChannel)
        }
    }

    fun cancelNotification(context: Context, notificationId: Int) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(notificationId)
        } catch (_: Exception) { }
    }

    fun pruneExpiredNotifications(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_ACTIVE_NOTIF_EXPIRIES, "{}") ?: "{}"
            val json = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
            val nowMs = System.currentTimeMillis()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val expiredKeys = mutableListOf<String>()

            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val expMs = json.optLong(k, 0L)
                if (expMs > 0L && nowMs >= expMs) {
                    val nid = k.toIntOrNull()
                    if (nid != null) {
                        try { nm.cancel(nid) } catch (_: Exception) { }
                    }
                    expiredKeys.add(k)
                }
            }

            if (expiredKeys.isNotEmpty()) {
                expiredKeys.forEach { json.remove(it) }
                prefs.edit().putString(KEY_ACTIVE_NOTIF_EXPIRIES, json.toString()).apply()
            }
        } catch (_: Exception) { }
    }

    fun showNotification(
        context: Context,
        notificationId: Int,
        channelId: String,
        title: String,
        body: String,
        targetPage: String = "home",
        expiresAtMs: Long = 0L
    ) {
        val nowMs = System.currentTimeMillis()
        if (expiresAtMs > 0L && nowMs >= expiresAtMs) {
            cancelNotification(context, notificationId)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TARGET_PAGE, targetPage)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_energy)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        // إخفاء تلقائي من نظام أندرويد عند انتهاء وقت التنبيه
        if (expiresAtMs > nowMs) {
            builder.setTimeoutAfter(expiresAtMs - nowMs)
            try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val raw = prefs.getString(KEY_ACTIVE_NOTIF_EXPIRIES, "{}") ?: "{}"
                val json = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                json.put(notificationId.toString(), expiresAtMs)
                prefs.edit().putString(KEY_ACTIVE_NOTIF_EXPIRIES, json.toString()).apply()
            } catch (_: Exception) { }
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notificationId, builder.build())
    }

    fun scheduleAlarmReminder(
        context: Context,
        eventId: String,
        title: String,
        body: String,
        triggerAtMillis: Long,
        expiresAtMs: Long = 0L
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMap = prefs.getString(KEY_SCHEDULED_REMINDERS, "{}") ?: "{}"
        val json = try { JSONObject(rawMap) } catch (_: Exception) { JSONObject() }

        val entry = JSONObject().apply {
            put("title", title)
            put("body", body)
            put("triggerAt", triggerAtMillis)
            put("expiresAt", expiresAtMs)
        }
        json.put(eventId, entry)
        prefs.edit().putString(KEY_SCHEDULED_REMINDERS, json.toString()).apply()

        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("event_id", eventId)
            putExtra("title", title)
            putExtra("body", body)
            putExtra("expires_at", expiresAtMs)
        }

        val reqCode = eventId.hashCode()
        val pi = PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val safeTrigger = maxOf(triggerAtMillis, System.currentTimeMillis() + 5_000L)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeTrigger, pi)
    }

    fun cancelAlarmReminder(context: Context, eventId: String) {
        val intent = Intent(context, ReminderReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context,
            eventId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi)

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMap = prefs.getString(KEY_SCHEDULED_REMINDERS, "{}") ?: "{}"
        val json = try { JSONObject(rawMap) } catch (_: Exception) { JSONObject() }
        json.remove(eventId)
        prefs.edit().putString(KEY_SCHEDULED_REMINDERS, json.toString()).apply()
    }
}
