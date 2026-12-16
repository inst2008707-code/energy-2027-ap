package com.energy2027.app

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class NotificationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    private val apiBase = "https://script.google.com/macros/s/AKfycbweDiY7uinVooKWMujU-5MoOqJy8ZK06cxNHZ28LGw0mZd-AQDmVKY084gPZBWPSliU/exec"

    override fun doWork(): Result {
        // حذف أي إشعارات انتهى وقتها من شريط الإشعارات أولاً
        NotificationHelper.pruneExpiredNotifications(applicationContext)

        return try {
            val prefs = applicationContext.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val lastSeen = prefs.getLong(NotificationHelper.KEY_LAST_NOTIF_TS, 0L)
            val requestUrl = "$apiBase?action=getNotifications&since=$lastSeen"

            val responseText = fetchFollowingRedirects(requestUrl) ?: return Result.retry()
            val json = JSONObject(responseText)
            if (!json.optBoolean("success", false)) return Result.success()

            val nowMs = System.currentTimeMillis()

            // إلغاء أي إشعارات منتهية الصلاحية أبلغ عنها السيرفر
            val expiredIds = json.optJSONArray("expiredNotifIds")
            if (expiredIds != null) {
                for (i in 0 until expiredIds.length()) {
                    val expId = expiredIds.optString(i, "")
                    if (expId.isNotEmpty()) {
                        NotificationHelper.cancelNotification(applicationContext, expId.hashCode())
                    }
                }
            }

            // إلغاء تذكيرات المواعيد التي انتهى وقتها
            val passedAssessments = json.optJSONArray("passedAssessmentIds")
            if (passedAssessments != null) {
                for (i in 0 until passedAssessments.length()) {
                    val evId = passedAssessments.optString(i, "")
                    if (evId.isNotEmpty()) {
                        NotificationHelper.cancelNotification(applicationContext, "${evId}_48h".hashCode())
                        NotificationHelper.cancelNotification(applicationContext, evId.hashCode())
                    }
                }
            }

            var maxTs = lastSeen
            val notifs = json.optJSONArray("notifications")
            if (notifs != null) {
                if (lastSeen == 0L) {
                    for (i in 0 until notifs.length()) {
                        val n = notifs.optJSONObject(i) ?: continue
                        val ts = n.optLong("timestamp", 0L)
                        if (ts > maxTs) maxTs = ts
                    }
                    if (maxTs == 0L) maxTs = nowMs
                } else {
                    for (i in 0 until notifs.length()) {
                        val n = notifs.optJSONObject(i) ?: continue
                        val id = n.optString("id", "ntf_$i")
                        val title = n.optString("title", "إشعار جديد")
                        val body = n.optString("body", "")
                        val target = n.optString("targetPage", "home")
                        val ts = n.optLong("timestamp", 0L)
                        val expMs = n.optLong("expiresAtMs", 0L)
                        if (ts > maxTs) maxTs = ts
                        if (expMs > 0L && nowMs >= expMs) continue

                        NotificationHelper.showNotification(
                            context = applicationContext,
                            notificationId = id.hashCode(),
                            channelId = NotificationHelper.CHANNEL_UPDATES,
                            title = title,
                            body = body,
                            targetPage = target,
                            expiresAtMs = expMs
                        )
                    }
                }
            }

            // فحص المواعيد القريبة خلال 48 ساعة وتنبيه الطالب إذا لم يُنجزها
            val doneSet = prefs.getStringSet(NotificationHelper.KEY_DONE_EVENTS, emptySet()) ?: emptySet()
            val shownAssessments = (prefs.getStringSet(NotificationHelper.KEY_SHOWN_ASSESSMENTS, emptySet()) ?: emptySet()).toMutableSet()
            val assessments = json.optJSONArray("upcomingAssessments")
            val limit48h = nowMs + (48L * 60L * 60L * 1000L)

            if (assessments != null) {
                for (i in 0 until assessments.length()) {
                    val ev = assessments.optJSONObject(i) ?: continue
                    val evId = ev.optString("id", "")
                    val evTs = ev.optLong("timestamp", 0L)
                    if (evId.isEmpty() || doneSet.contains(evId)) continue
                    if (evTs <= nowMs || evTs > limit48h) continue

                    val alertKey = "${evId}_48h"
                    if (shownAssessments.contains(alertKey)) continue

                    val evType = ev.optString("type", "موعد")
                    val subName = ev.optString("subjectName", "مادة دراسية")
                    val evDate = ev.optString("date", "")
                    val evTime = ev.optString("time", "")
                    val scope = ev.optString("examScope", "")

                    val title = "تذكير قريب: $evType — $subName"
                    val body = if (evType == "تسليم تقرير") {
                        "هل أنجزت هذا التقرير؟ موعد التسليم $evDate الساعة $evTime. $scope".trim()
                    } else {
                        "موعد $evType يوم $evDate الساعة $evTime. $scope".trim()
                    }

                    NotificationHelper.showNotification(
                        context = applicationContext,
                        notificationId = alertKey.hashCode(),
                        channelId = NotificationHelper.CHANNEL_REMINDERS,
                        title = title,
                        body = body,
                        targetPage = "schedule",
                        expiresAtMs = evTs
                    )
                    shownAssessments.add(alertKey)
                }
            }

            prefs.edit()
                .putLong(NotificationHelper.KEY_LAST_NOTIF_TS, maxTs)
                .putStringSet(NotificationHelper.KEY_SHOWN_ASSESSMENTS, shownAssessments)
                .apply()

            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun fetchFollowingRedirects(startUrl: String): String? {
        var currentUrl = startUrl
        for (hop in 0 until 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return null
                currentUrl = loc
                continue
            }
            if (code == HttpURLConnection.HTTP_OK) {
                val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                conn.disconnect()
                return text
            }
            conn.disconnect()
            return null
        }
        return null
    }
}
