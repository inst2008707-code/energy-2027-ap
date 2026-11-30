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

    fun showNotification(
        context: Context,
        notificationId: Int,
        channelId: String,
        title: String,
        body: String,
        targetPage: String = "home"
    ) {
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

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notificationId, notification)
    }

    fun scheduleAlarmReminder(
        context: Context,
        eventId: String,
        title: String,
        body: String,
        triggerAtMillis: Long
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMap = prefs.getString(KEY_SCHEDULED_REMINDERS, "{}") ?: "{}"
        val json = try { JSONObject(rawMap) } catch (_: Exception) { JSONObject() }

        val entry = JSONObject().apply {
            put("title", title)
            put("body", body)
            put("triggerAt", triggerAtMillis)
        }
        json.put(eventId, entry)
        prefs.edit().putString(KEY_SCHEDULED_REMINDERS, json.toString()).apply()

        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("event_id", eventId)
            putExtra("title", title)
            putExtra("body", body)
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
