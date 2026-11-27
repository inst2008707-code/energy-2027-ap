package com.energy2027.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val appUrl = "https://energy-2027.vercel.app/"
    private val rootDownloadFolder = "Energy-2027"

    // منتقي الملفات لرفع ملفات PDF من الموبايل (لوحة الأدمن)
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val results = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
    }

    // طلب أذونات الإشعارات (أندرويد 13+) أو التخزين (أندرويد 9 وأقل)
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNeededPermissions()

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

        // ربط الجسر البرمجي مع app.js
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
                          body{font-family:sans-serif;background:#0b1120;color:#f1f5f9;display:flex;
                               align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;}
                          .box{background:#1e293b;padding:28px 22px;border-radius:16px;max-width:340px;width:100%;}
                          h2{margin:0 0 10px;color:#60a5fa;}
                          p{color:#94a3b8;font-size:14px;margin:0 0 20px;}
                          button{background:#2563eb;color:#fff;border:none;padding:12px 24px;border-radius:10px;
                                 font-size:15px;font-weight:bold;cursor:pointer;width:100%;}
                        </style></head><body>
                          <div class="box">
                            <h2>لا يوجد اتصال بالإنترنت</h2>
                            <p>تأكد من اتصالك بالشبكة ثم أعد المحاولة لفتح منصة Energy 2027.</p>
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

        webView.loadUrl(appUrl)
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
    }
}
