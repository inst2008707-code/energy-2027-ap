package com.energy2027.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

object NotificationHelper {

    const val CHANNEL_UPDATES = "epse_updates_channel"
    const val CHANNEL_DEADLINES = "epse_deadlines_channel"
    const val PREFS_NAME = "epse_app_prefs"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val updatesChannel = NotificationChannel(
                CHANNEL_UPDATES,
                "تحديثات وإضافات المنصة",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "إشعارات فورية عند إضافة محاضرات أو ملفات أو مواعيد أو برامج جديدة"
                enableVibration(true)
            }

            val deadlinesChannel = NotificationChannel(
                CHANNEL_DEADLINES,
                "تنبيهات التقارير والامتحانات",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تذكيرات متابعة التقارير والامتحانات القريبة"
                enableVibration(true)
            }

            nm.createNotificationChannel(updatesChannel)
            nm.createNotificationChannel(deadlinesChannel)
        }
    }

    fun showUpdateNotification(context: Context, notifId: Int, title: String, body: String, targetPage: String) {
        createChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_page", targetPage)
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId, builder.build())
    }

    fun showDeadlineCheckinNotification(
        context: Context,
        notifId: Int,
        eventId: String,
        title: String,
        body: String,
        isReport: Boolean
    ) {
        createChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_page", "schedule")
        }
        val contentPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // زر 1: أيوة خلصته
        val doneIntent = Intent(context, ReminderActionReceiver::class.java).apply {
            action = ReminderActionReceiver.ACTION_MARK_DONE
            putExtra("event_id", eventId)
            putExtra("notif_id", notifId)
        }
        val donePi = PendingIntent.getBroadcast(
            context,
            notifId + 10000,
            doneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // زر 2: لسه، فكّرني بعد 3 ساعات
        val snoozeIntent = Intent(context, ReminderActionReceiver::class.java).apply {
            action = ReminderActionReceiver.ACTION_SNOOZE
            putExtra("event_id", eventId)
            putExtra("notif_id", notifId)
            putExtra("title", title)
            putExtra("body", body)
            putExtra("is_report", isReport)
        }
        val snoozePi = PendingIntent.getBroadcast(
            context,
            notifId + 20000,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_DEADLINES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(0, if (isReport) "✅ أيوة خلصته" else "✅ جاهز", donePi)
            .addAction(0, "⏳ لسه، فكّرني تاني", snoozePi)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId, builder.build())
    }
}
