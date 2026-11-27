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
        return try {
            val prefs = applicationContext.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val isFirstRun = !prefs.contains("last_notif_ts")
            val lastTs = prefs.getLong("last_notif_ts", 0L)

            val responseText = httpGetWithRedirects("$apiBase?action=getNotifications&since=$lastTs")
                ?: return Result.retry()

            val root = JSONObject(responseText)
            if (!root.optBoolean("success", false)) return Result.success()

            val serverTime = root.optLong("serverTime", System.currentTimeMillis())

            // 1) إشعارات الإضافات الجديدة على المنصة
            val notifs = root.optJSONArray("notifications")
            if (notifs != null && notifs.length() > 0) {
                if (isFirstRun) {
                    // أول تشغيل: نحفظ أحدث وقت دون إغراق الهاتف بإشعارات قديمة
                    var maxTs = serverTime
                    for (i in 0 until notifs.length()) {
                        val ts = notifs.getJSONObject(i).optLong("timestamp", 0L)
                        if (ts > maxTs) maxTs = ts
                    }
                    prefs.edit().putLong("last_notif_ts", maxTs).apply()
                } else {
                    var maxTs = lastTs
                    val limit = minOf(notifs.length(), 4)
                    for (i in 0 until limit) {
                        val item = notifs.getJSONObject(i)
                        val id = item.optString("id", "ntf_$i")
                        val ts = item.optLong("timestamp", 0L)
                        if (ts > maxTs) maxTs = ts
                        val title = item.optString("title", "تحديث جديد على المنصة")
                        val body = item.optString("body", "اضغط لفتح منصة هندسة الطاقة والنظم الكهربية")
                        val targetPage = item.optString("targetPage", "home")

                        val notifId = (id.hashCode() and 0x7fffffff) % 30000 + 100
                        NotificationHelper.showUpdateNotification(
                            applicationContext,
                            notifId,
                            title,
                            body,
                            targetPage
                        )
                    }
                    prefs.edit().putLong("last_notif_ts", maxTs).apply()
                }
            } else if (isFirstRun) {
                prefs.edit().putLong("last_notif_ts", serverTime).apply()
            }

            // 2) إشعارات متابعة تسليم التقارير والامتحانات القريبة ("انت عملت التقرير ده ولا لسه؟")
            val upcoming = root.optJSONArray("upcomingAssessments")
            if (upcoming != null) {
                val now = System.currentTimeMillis()
                for (i in 0 until upcoming.length()) {
                    val ev = upcoming.getJSONObject(i)
                    val evId = ev.optString("id", "")
                    if (evId.isEmpty()) continue
                    if (prefs.getBoolean("done_$evId", false)) continue

                    val evTs = ev.optLong("timestamp", 0L)
                    val diffMs = evTs - now
                    if (diffMs <= 0L) continue

                    val hoursLeft = diffMs / (1000.0 * 60.0 * 60.0)
                    val stage = when {
                        hoursLeft <= 3.0 -> 4
                        hoursLeft <= 12.0 -> 3
                        hoursLeft <= 24.0 -> 2
                        hoursLeft <= 48.0 -> 1
                        else -> 0
                    }
                    if (stage == 0) continue

                    val lastStage = prefs.getInt("stage_$evId", 0)
                    if (stage <= lastStage) continue

                    val type = ev.optString("type", "موعد")
                    val subName = ev.optString("subjectName", "مادة دراسية")
                    val scope = ev.optString("examScope", "")
                    val remainingStr = formatRemaining(diffMs)
                    val isReport = (type == "تسليم تقرير")

                    val title = if (isReport) {
                        "⏰ قرب تسليم التقرير — $subName"
                    } else {
                        "⚠️ قرب موعد $type — $subName"
                    }

                    val body = if (isReport) {
                        "انت عملت التقرير ده ولا لسه؟ متبقي $remainingStr على موعد التسليم!" +
                            if (scope.isNotEmpty()) " المطلوب: $scope" else ""
                    } else {
                        "متبقي $remainingStr على $type! هل انت جاهز؟" +
                            if (scope.isNotEmpty()) " الجزء المقرر: $scope" else ""
                    }

                    val notifId = (evId.hashCode() and 0x7fffffff) % 30000 + 50000
                    NotificationHelper.showDeadlineCheckinNotification(
                        context = applicationContext,
                        notifId = notifId,
                        eventId = evId,
                        title = title,
                        body = body,
                        isReport = isReport
                    )

                    prefs.edit().putInt("stage_$evId", stage).apply()
                }
            }

            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun formatRemaining(ms: Long): String {
        val totalHours = ms / (1000L * 60L * 60L)
        val days = totalHours / 24L
        val remHours = totalHours % 24L
        val mins = (ms % (1000L * 60L * 60L)) / (1000L * 60L)
        return when {
            days >= 1L -> "$days يوم و $remHours ساعة"
            totalHours >= 1L -> "$totalHours ساعة و $mins دقيقة"
            else -> "$mins دقيقة"
        }
    }

    private fun httpGetWithRedirects(startUrl: String): String? {
        var currentUrl = startUrl
        for (attempt in 0 until 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 15000
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrEmpty()) return null
                currentUrl = loc
                continue
            }
            if (code == HttpURLConnection.HTTP_OK) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
                val sb = StringBuilder()
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    sb.append(line)
                }
                reader.close()
                conn.disconnect()
                return sb.toString()
            }
            conn.disconnect()
            return null
        }
        return null
    }
}
