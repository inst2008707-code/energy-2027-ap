package com.energy2027.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val rawMap = prefs.getString(NotificationHelper.KEY_SCHEDULED_REMINDERS, "{}") ?: "{}"
        val json = try { JSONObject(rawMap) } catch (_: Exception) { return }
        val now = System.currentTimeMillis()

        val keys = json.keys()
        while (keys.hasNext()) {
            val eventId = keys.next()
            val obj = json.optJSONObject(eventId) ?: continue
            val triggerAt = obj.optLong("triggerAt", 0L)
            if (triggerAt > now) {
                NotificationHelper.scheduleAlarmReminder(
                    context = context,
                    eventId = eventId,
                    title = obj.optString("title", "تذكير موعد"),
                    body = obj.optString("body", ""),
                    triggerAtMillis = triggerAt
                )
            }
        }
    }
}
