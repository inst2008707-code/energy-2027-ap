package com.energy2027.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null

    private val appUrl = "https://energy-2027.vercel.app/"
    private val rootDownloadFolder = "Energy-2027"

    private var pendingUpdateDownloadId: Long = -1L
    private var pendingUpdateFile: File? = null
    private var updateReceiverRegistered: Boolean = false
    private val offlinePrefsKey = "offline_media_index_json"
    private val pendingOfflineDownloads = mutableMapOf<Long, JSONObject>()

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

    // طلب إذن الميكروفون وقت الحاجة لتسجيل الرسائل الصوتية داخل الدردشة
    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingWebPermissionRequest
        pendingWebPermissionRequest = null
        if (req != null) {
            if (granted) {
                try {
                    req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                } catch (_: Exception) {
                    try { req.deny() } catch (_: Exception) { }
                }
            } else {
                try { req.deny() } catch (_: Exception) { }
                Toast.makeText(
                    this,
                    "يرجى السماح بإذن الميكروفون لتسجيل الرسائل الصوتية.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // العودة من شاشة السماح بتثبيت التطبيقات المجهولة لبدء تثبيت التحديث تلقائياً
    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apkFile = pendingUpdateFile
        if (apkFile != null && apkFile.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                launchApkInstaller(apkFile)
            } else {
                Toast.makeText(
                    this,
                    "يرجى تفعيل إذن تثبيت التحديثات لإكمال التحديث.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // مستمع اكتمال تحميل ملف التحديث (APK) لفتح شاشة التثبيت تلقائياً
    private val updateDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val completedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            if (completedId == -1L) return

            // التحقق أولاً إذا كان التحميل المكتمل خاصاً بملف/فيديو أوفلاين
            val pendingOfflineMeta = pendingOfflineDownloads.remove(completedId)
            if (pendingOfflineMeta != null) {
                handleOfflineMediaDownloadComplete(completedId, pendingOfflineMeta)
                return
            }

            if (completedId != pendingUpdateDownloadId) return

            pendingUpdateDownloadId = -1L
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val query = DownloadManager.Query().setFilterById(completedId)
            var success = false
            dm.query(query)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    if (statusIdx >= 0 && cursor.getInt(statusIdx) == DownloadManager.STATUS_SUCCESSFUL) {
                        success = true
                    }
                }
            }

            val apkFile = pendingUpdateFile
            if (success && apkFile != null && apkFile.exists()) {
                installApkFile(apkFile)
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "تعذر تحميل ملف التحديث. تأكد من الاتصال بالإنترنت وحاول مجدداً.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NotificationHelper.ensureChannels(this)
        NotificationHelper.pruneExpiredNotifications(this)
        requestNeededPermissions()
        scheduleBackgroundNotifications()

        ContextCompat.registerReceiver(
            this,
            updateDownloadReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
        updateReceiverRegistered = true

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.loadsImagesAutomatically = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = if (isNetworkAvailable()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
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
                          body{font-family:sans-serif;background:#f5f7fa;color:#1e293b;display:flex;
                               align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;}
                          .box{background:#ffffff;padding:28px 22px;border-radius:16px;max-width:340px;width:100%;
                               border:1px solid #e2e8f0;box-shadow:0 6px 20px rgba(15,23,42,0.06);}
                          h2{margin:0 0 10px;color:#2b547e;}
                          p{color:#64748b;font-size:14px;margin:0 0 20px;line-height:1.6;}
                          button{background:#2b547e;color:#fff;border:none;padding:12px 24px;border-radius:10px;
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
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                runOnUiThread {
                    val origin = request.origin?.toString() ?: ""
                    val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    if (wantsAudio && origin.startsWith("https://energy-2027.vercel.app")) {
                        if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED
                        ) {
                            try {
                                request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                            } catch (_: Exception) {
                                try { request.deny() } catch (_: Exception) { }
                            }
                        } else {
                            pendingWebPermissionRequest?.let {
                                try { it.deny() } catch (_: Exception) { }
                            }
                            pendingWebPermissionRequest = request
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    } else {
                        try { request.deny() } catch (_: Exception) { }
                    }
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                if (pendingWebPermissionRequest == request) {
                    pendingWebPermissionRequest = null
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val acceptTypes = params?.acceptTypes ?: emptyArray()
                    val wantsImage = acceptTypes.any { it.contains("image", ignoreCase = true) }
                    val intent = if (wantsImage) {
                        Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                    } else {
                        params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/pdf"
                        }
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

        val targetPage = intent?.getStringExtra(NotificationHelper.EXTRA_TARGET_PAGE)
        val initialUrl = if (!targetPage.isNullOrBlank()) "$appUrl#$targetPage" else appUrl
        webView.loadUrl(initialUrl)
    }

    override fun onResume() {
        super.onResume()
        NotificationHelper.pruneExpiredNotifications(this)
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun getOfflineMediaDir(): File? {
        val dir = getExternalFilesDir("OfflineMedia")
        if (dir != null && !dir.exists()) dir.mkdirs()
        return dir
    }

    private fun loadOfflineIndexMap(): JSONObject {
        val prefs = getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(offlinePrefsKey, "{}") ?: "{}"
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    private fun saveOfflineIndexMap(obj: JSONObject) {
        val prefs = getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(offlinePrefsKey, obj.toString()).apply()
    }

    private fun handleOfflineMediaDownloadComplete(downloadId: Long, meta: JSONObject) {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        var success = false
        dm.query(DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
            if (cursor.moveToFirst()) {
                val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                if (statusIdx >= 0 && cursor.getInt(statusIdx) == DownloadManager.STATUS_SUCCESSFUL) {
                    success = true
                }
            }
        }
        val key = meta.optString("key", "")
        val title = meta.optString("title", "ملف")
        val filePath = meta.optString("filePath", "")
        val savedFile = File(filePath)

        val looksLikeErrorPage = try {
            if (savedFile.exists() && savedFile.length() in 1L..8192L) {
                val head = savedFile.inputStream().use { inp ->
                    val buf = ByteArray(128)
                    val n = inp.read(buf)
                    if (n > 0) String(buf, 0, n, Charsets.UTF_8).trimStart() else ""
                }
                head.startsWith("<!DOCTYPE", ignoreCase = true) ||
                    head.startsWith("<html", ignoreCase = true) ||
                    (head.startsWith("{") && head.contains("\"error\""))
            } else false
        } catch (_: Exception) { false }

        if (success && savedFile.exists() && savedFile.length() > 0L && !looksLikeErrorPage) {
            meta.put("sizeBytes", savedFile.length())
            meta.put("savedAt", System.currentTimeMillis())
            val index = loadOfflineIndexMap()
            index.put(key, meta)
            saveOfflineIndexMap(index)
            val safeKey = JSONObject.quote(key)
            val safeTitle = JSONObject.quote(title)
            val size = savedFile.length()
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onAndroidOfflineSaved) window.onAndroidOfflineSaved($safeKey, $safeTitle, $size);",
                    null
                )
            }
        } else {
            if (savedFile.exists()) savedFile.delete()
            val safeKey = JSONObject.quote(key)
            val safeErr = JSONObject.quote("تعذر تحميل الملف للتشغيل أوفلاين. تأكد من صلاحية الرابط والإنترنت.")
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onAndroidOfflineFailed) window.onAndroidOfflineFailed($safeKey, $safeErr);",
                    null
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val targetPage = intent.getStringExtra(NotificationHelper.EXTRA_TARGET_PAGE)
        if (!targetPage.isNullOrBlank()) {
            webView.loadUrl("$appUrl#$targetPage")
        }
    }

    override fun onDestroy() {
        pendingWebPermissionRequest?.let {
            try { it.deny() } catch (_: Exception) { }
        }
        pendingWebPermissionRequest = null
        if (updateReceiverRegistered) {
            try {
                unregisterReceiver(updateDownloadReceiver)
            } catch (_: Exception) { }
            updateReceiverRegistered = false
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun getCurrentVersionCode(): Int {
        return try {
            val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                packageManager.getPackageInfo(packageName, 0)
            }
            PackageInfoCompat.getLongVersionCode(pInfo).toInt()
        } catch (_: Exception) {
            1
        }
    }

    @Suppress("DEPRECATION")
    private fun getCurrentVersionName(): String {
        return try {
            val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                packageManager.getPackageInfo(packageName, 0)
            }
            pInfo.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    private fun installApkFile(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                this,
                "يرجى السماح بتثبيت التحديثات من هذا التطبيق ثم الرجوع.",
                Toast.LENGTH_LONG
            ).show()
            try {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                installPermissionLauncher.launch(permIntent)
            } catch (_: Exception) {
                launchApkInstaller(apkFile)
            }
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(installIntent)
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح شاشة تثبيت التحديث.", Toast.LENGTH_LONG).show()
        }
    }

    private fun scheduleBackgroundNotifications() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = PeriodicWorkRequestBuilder<NotificationWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "energy_2027_notif_poll",
            ExistingPeriodicWorkPolicy.KEEP,
            workRequest
        )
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
        fun getAppVersionCode(): Int = getCurrentVersionCode()

        @JavascriptInterface
        fun getAppVersionName(): String = getCurrentVersionName()

        @JavascriptInterface
        fun downloadAndInstallUpdate(apkUrl: String, versionName: String) {
            runOnUiThread {
                try {
                    val safeVer = sanitizeName(versionName, "new")
                    val apkFileName = "Energy-2027-v$safeVer.apk"
                    val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    if (downloadsDir != null) {
                        val targetFile = File(downloadsDir, apkFileName)
                        if (targetFile.exists()) targetFile.delete()
                        pendingUpdateFile = targetFile
                    }

                    val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
                        setTitle("تحديث تطبيق هندسة الطاقة (v$safeVer)")
                        setDescription("جاري تحميل الإصدار الجديد...")
                        setMimeType("application/vnd.android.package-archive")
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                        setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, apkFileName)
                    }

                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    pendingUpdateDownloadId = dm.enqueue(request)
                    Toast.makeText(
                        context,
                        "جاري تحميل التحديث (v$safeVer)... سيفتح التثبيت تلقائياً فور اكتمال التحميل.",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "جاري فتح رابط التحديث في المتصفح...", Toast.LENGTH_SHORT).show()
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                    } catch (_: Exception) { }
                }
            }
        }

        @Suppress("DEPRECATION")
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
                        val flatPath = "$rootDownloadFolder/${safeSubject}_${safeCategory}_$safeFile"
                        val request = DownloadManager.Request(Uri.parse(url)).apply {
                            setTitle(safeFile)
                            setDescription("$safeSubject — $safeCategory")
                            setMimeType("application/pdf")
                            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, flatPath)
                        }
                        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                        dm.enqueue(request)
                        Toast.makeText(context, "جاري الحفظ في: Downloads/$rootDownloadFolder", Toast.LENGTH_LONG).show()
                    } catch (_: Exception) {
                        Toast.makeText(context, "جاري فتح التحميل في المتصفح...", Toast.LENGTH_SHORT).show()
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: Exception) { }
                    }
                }
            }
        }

        @JavascriptInterface
        fun setPhoneAlarm(hour: Int, minute: Int, label: String) {
            runOnUiThread {
                try {
                    val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                        putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                        putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "موعد منصة هندسة الطاقة" })
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                    startActivity(alarmIntent)
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر فتح تطبيق المنبه على الهاتف.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun scheduleEventReminder(eventId: String, title: String, body: String, triggerAtMillis: Long) {
            runOnUiThread {
                try {
                    NotificationHelper.scheduleAlarmReminder(
                        context = context,
                        eventId = eventId,
                        title = title,
                        body = body,
                        triggerAtMillis = triggerAtMillis
                    )
                    Toast.makeText(context, "تم ضبط تذكير التطبيق بنجاح.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر جدولة التذكير على الهاتف.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun markEventDone(eventId: String, isCompleted: Boolean) {
            val prefs = context.getSharedPreferences(NotificationHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val set = (prefs.getStringSet(NotificationHelper.KEY_DONE_EVENTS, emptySet()) ?: emptySet()).toMutableSet()
            if (isCompleted) {
                set.add(eventId)
                NotificationHelper.cancelAlarmReminder(context, eventId)
            } else {
                set.remove(eventId)
            }
            prefs.edit().putStringSet(NotificationHelper.KEY_DONE_EVENTS, set).apply()
        }

        @JavascriptInterface
        fun downloadOfflineMedia(
            key: String,
            itemType: String,
            itemId: String,
            subjectId: String,
            subjectName: String,
            category: String,
            title: String,
            url: String,
            mimeType: String
        ) {
            runOnUiThread {
                try {
                    val dir = getOfflineMediaDir()
                    if (dir == null) {
                        Toast.makeText(context, "تعذر الوصول لذاكرة التخزين على الهاتف.", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val ext = if (itemType == "Video" || mimeType.startsWith("video/")) ".mp4" else ".pdf"
                    val safeFileName = sanitizeName("${itemType}_${itemId}", "media_${System.currentTimeMillis()}") + ext
                    val targetFile = File(dir, safeFileName)
                    if (targetFile.exists()) targetFile.delete()

                    val req = DownloadManager.Request(Uri.parse(url)).apply {
                        addRequestHeader("Referer", appUrl)
                        setTitle("حفظ أوفلاين: $title")
                        setDescription("$subjectName — $category")
                        setMimeType(mimeType.ifBlank { if (ext == ".mp4") "video/mp4" else "application/pdf" })
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                        setDestinationInExternalFilesDir(context, "OfflineMedia", safeFileName)
                    }

                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val dlId = dm.enqueue(req)

                    val meta = JSONObject().apply {
                        put("key", key)
                        put("itemType", itemType)
                        put("itemId", itemId)
                        put("subjectId", subjectId)
                        put("subjectName", subjectName)
                        put("category", category)
                        put("title", title)
                        put("mimeType", mimeType.ifBlank { if (ext == ".mp4") "video/mp4" else "application/pdf" })
                        put("filePath", targetFile.absolutePath)
                        put("storageMode", "android")
                    }
                    pendingOfflineDownloads[dlId] = meta
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر بدء التحميل أوفلاين.", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun listOfflineMediaJson(): String {
            return try {
                val index = loadOfflineIndexMap()
                val arr = JSONArray()
                val missingKeys = mutableListOf<String>()
                val keys = index.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val obj = index.optJSONObject(k) ?: continue
                    val fp = obj.optString("filePath", "")
                    val f = File(fp)
                    if (fp.isNotEmpty() && f.exists() && f.length() > 0L) {
                        obj.put("sizeBytes", f.length())
                        arr.put(obj)
                    } else {
                        missingKeys.add(k)
                    }
                }
                if (missingKeys.isNotEmpty()) {
                    missingKeys.forEach { index.remove(it) }
                    saveOfflineIndexMap(index)
                }
                arr.toString()
            } catch (_: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun openOfflineMedia(key: String) {
            runOnUiThread {
                try {
                    val index = loadOfflineIndexMap()
                    val obj = index.optJSONObject(key)
                    val fp = obj?.optString("filePath", "") ?: ""
                    val mime = obj?.optString("mimeType", "application/octet-stream") ?: "application/octet-stream"
                    val f = File(fp)
                    if (!f.exists()) {
                        Toast.makeText(context, "الملف غير موجود على الهاتف، أعد حفظه أوفلاين.", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val uri = FileProvider.getUriForFile(context, "$packageName.fileprovider", f)
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(viewIntent, "فتح الملف أوفلاين"))
                } catch (_: Exception) {
                    Toast.makeText(context, "لا يوجد مشغّل مناسب لفتح هذا الملف على الهاتف.", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun deleteOfflineMedia(key: String) {
            try {
                val index = loadOfflineIndexMap()
                val obj = index.optJSONObject(key)
                val fp = obj?.optString("filePath", "") ?: ""
                if (fp.isNotEmpty()) {
                    val f = File(fp)
                    if (f.exists()) f.delete()
                }
                index.remove(key)
                saveOfflineIndexMap(index)
            } catch (_: Exception) { }
        }

        @JavascriptInterface
        fun clearAllOfflineMedia() {
            try {
                val dir = getOfflineMediaDir()
                dir?.listFiles()?.forEach { it.delete() }
                saveOfflineIndexMap(JSONObject())
            } catch (_: Exception) { }
        }

        @Suppress("DEPRECATION")
        @JavascriptInterface
        fun saveImageFromBase64(base64Data: String, fileName: String) {
            runOnUiThread {
                try {
                    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                    val safeName = sanitizeName(fileName, "schedule-energy-2027.png")
                    val finalName = if (safeName.lowercase().endsWith(".png")) safeName else "$safeName.png"

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, finalName)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/$rootDownloadFolder")
                        }
                        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            context.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(bytes)
                            }
                            Toast.makeText(context, "تم حفظ صورة الجدول في معرض الصور ($rootDownloadFolder)", Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                    }

                    val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                    val folder = File(picturesDir, rootDownloadFolder)
                    if (!folder.exists()) folder.mkdirs()
                    val outFile = File(folder, finalName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    Toast.makeText(context, "تم حفظ صورة الجدول في: Pictures/$rootDownloadFolder", Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر حفظ صورة الجدول على الجهاز.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
