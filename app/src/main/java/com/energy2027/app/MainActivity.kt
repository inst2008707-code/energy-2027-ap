package com.energy2027.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.AlarmClock
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val appUrl = "https://energy-2027.vercel.app/"
    private val rootDownloadFolder = "منصة هندسة الطاقة والنظم الكهربية"

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val results = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNeededPermissions()
        NotificationHelper.createChannels(this)
        scheduleBackgroundNotifications()

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.loadsImagesAutomatically = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mediaPlaybackRequiresUserGesture = false

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(WebAppInterface(this), "AndroidApp")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("https://energy-2027.vercel.app") ||
                    (url.contains("drive.google.com/file/") && url.contains("/preview")) ||
                    url.contains("youtube.com/embed/")
                ) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (_: Exception) {
                    false
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val offlineHtml = """
                        <html dir="rtl" lang="ar"><head><meta charset="UTF-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1.0">
                        <style>
                          body{font-family:sans-serif;background:#070d19;color:#f1f5f9;display:flex;
                               align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;}
                          .box{background:#111c33;padding:28px 22px;border-radius:16px;max-width:340px;width:100%;}
                          h2{margin:0 0 10px;color:#60a5fa;}
                          p{color:#94a3b8;font-size:14px;margin:0 0 20px;}
                          button{background:#1d4ed8;color:#fff;border:none;padding:12px 24px;border-radius:10px;
                                 font-size:15px;font-weight:bold;cursor:pointer;width:100%;}
                        </style></head><body>
                          <div class="box">
                            <h2>لا يوجد اتصال بالإنترنت</h2>
                            <p>تأكد من اتصالك بالشبكة ثم أعد المحاولة لفتح منصة هندسة الطاقة والنظم الكهربية.</p>
                            <button onclick="window.location.href='$appUrl'">إعادة المحاولة</button>
                          </div>
                        </body></html>
                    """.trimIndent()
                    view?.loadDataWithBaseURL(null, offlineHtml, "text/html", "UTF-8", null)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/pdf"
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        webView.loadUrl(resolveStartUrl(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val targetPage = intent.getStringExtra("open_page")
        if (!targetPage.isNullOrEmpty()) {
            webView.evaluateJavascript("if(typeof navigateTo==='function'){navigateTo('$targetPage');}", null)
        } else if (intent.data != null) {
            webView.loadUrl(intent.data.toString())
        }
    }

    private fun resolveStartUrl(intent: Intent?): String {
        val deepUri = intent?.data?.toString()
        if (!deepUri.isNullOrEmpty() && deepUri.startsWith("https://energy-2027.vercel.app")) {
            return deepUri
        }
        val page = intent?.getStringExtra("open_page")
        return if (!page.isNullOrEmpty()) "$appUrl#$page" else appUrl
    }

    private fun scheduleBackgroundNotifications() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        // فحص تلقائي كل 15 دقيقة في الخلفية للإضافات الجديدة ومواعيد التسليم
        val periodicWork = PeriodicWorkRequestBuilder<NotificationWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "EPSE_Notif_Sync",
            ExistingPeriodicWorkPolicy.KEEP,
            periodicWork
        )

        // فحص فوري عند فتح التطبيق
        val immediateWork = OneTimeWorkRequestBuilder<NotificationWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueue(immediateWork)
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    private fun sanitizeName(input: String, fallback: String): String {
        val cleaned = input.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return if (cleaned.isEmpty()) fallback else cleaned
    }

    inner class WebAppInterface(private val context: Context) {

        @JavascriptInterface
        fun downloadFile(url: String, subjectName: String, category: String, fileName: String) {
            runOnUiThread {
                val safeSubject = sanitizeName(subjectName, "مادة_عامة")
                val safeCategory = sanitizeName(category, "ملفات")
                var safeFile = sanitizeName(fileName, "document.pdf")
                if (!safeFile.lowercase().endsWith(".pdf")) {
                    safeFile += ".pdf"
                }

                val subPath = "$rootDownloadFolder/$safeSubject/$safeCategory"
                val relativePath = "$subPath/$safeFile"

                try {
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        val targetDir = File(downloadsDir, subPath)
                        if (!targetDir.exists()) targetDir.mkdirs()
                    }

                    val request = DownloadManager.Request(Uri.parse(url)).apply {
                        setTitle(safeFile)
                        setDescription("$safeSubject — $safeCategory")
                        setMimeType("application/pdf")
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, relativePath)
                    }

                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)

                    Toast.makeText(
                        context,
                        "جاري الحفظ في: Downloads/$subPath",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    try {
                        val flatPath = "EPSE/${safeSubject}_${safeCategory}_$safeFile"
                        val request = DownloadManager.Request(Uri.parse(url)).apply {
                            setTitle(safeFile)
                            setDescription("$safeSubject — $safeCategory")
                            setMimeType("application/pdf")
                            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, flatPath)
                        }
                        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                        dm.enqueue(request)
                        Toast.makeText(context, "جاري الحفظ في: Downloads/EPSE", Toast.LENGTH_LONG).show()
                    } catch (_: Exception) {
                        Toast.makeText(context, "جاري فتح التحميل في المتصفح...", Toast.LENGTH_SHORT).show()
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: Exception) { }
                    }
                }
            }
        }

        // ضبط منبه حقيقي داخل تطبيق الساعة على هاتف الطالب
        @JavascriptInterface
        fun setPhoneAlarm(hour: Int, minute: Int, message: String) {
            runOnUiThread {
                try {
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, message)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر فتح تطبيق المنبه على هذا الجهاز.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // جدولة تذكير من التطبيق نفسه (عند الضغط عليه يفتح التطبيق مباشرة)
        @JavascriptInterface
        fun scheduleEventReminder(eventId: String, title: String, body: String, triggerAtMillis: Long) {
            runOnUiThread {
                try {
                    val fireIntent = Intent(context, ReminderActionReceiver::class.java).apply {
                        action = ReminderActionReceiver.ACTION_FIRE_REMINDER
                        putExtra("event_id", eventId)
                        putExtra("title", title)
                        putExtra("body", body)
                        putExtra("is_report", title.contains("تقرير") || body.contains("تقرير"))
                    }
                    val reqCode = (eventId.hashCode() and 0x7fffffff) % 50000
                    val pi = PendingIntent.getBroadcast(
                        context,
                        reqCode,
                        fireIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
                    Toast.makeText(context, "تم ضبط التذكير بنجاح! سيفتح التطبيق عند الضغط عليه ⏰", Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر جدولة التذكير.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // مزامنة حالة إنجاز التقرير مع إشعارات الخلفية في الهاتف
        @JavascriptInterface
        fun markEventDone(eventId: String, isDone: Boolean) {
            val prefs = context.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean("done_$eventId", isDone).apply()
        }
    }
}
