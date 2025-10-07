package com.electrolyte.fixr

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.webkit.*
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null
    private var cameraVideoUri: Uri? = null

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.any { !it }) {
                Toast.makeText(
                    this,
                    "Permission denied. File uploads may not work properly.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val results: Array<Uri>? = when {
                result.resultCode == Activity.RESULT_OK && result.data?.data != null -> {
                    arrayOf(result.data!!.data!!)
                }
                result.resultCode == Activity.RESULT_OK && cameraImageUri != null -> {
                    arrayOf(cameraImageUri!!)
                }
                result.resultCode == Activity.RESULT_OK && cameraVideoUri != null -> {
                    arrayOf(cameraVideoUri!!)
                }
                else -> null
            }
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
            cameraImageUri = null
            cameraVideoUri = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)

        requestRequiredPermissions()
        setupWebView()
        handleAuthIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuthIntent(intent)
    }

    private fun requestRequiredPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.CAMERA
            )
        } else {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.CAMERA
            )
        }

        val toRequest = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

        if (toRequest.isNotEmpty()) {
            requestPermissionsLauncher.launch(toRequest)
        }
    }

    private fun handleAuthIntent(intent: Intent) {
        intent.data?.let { uri ->
            val hash = uri.fragment
            hash?.let {
                val escapedHash = it.replace("'", "\\'")
                val js = """
                localStorage.setItem('gToken', '$escapedHash');
                location.reload();
            """
                webView.evaluateJavascript(js, null)
            }
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun setupWebView() {
        webView.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                userAgentString = "com.electrolyte.fixr"

                loadWithOverviewMode = false
                useWideViewPort = false
                textZoom = 100

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

                javaScriptCanOpenWindowsAutomatically = true
            }

            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
                    setAcceptThirdPartyCookies(webView, true)
            }

            // Handle file chooser, photo & video capture
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback

                    val contentSelectionIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    }

                    val cameraPhotoIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).also { intent ->
                        val photoFile = File.createTempFile("IMG_", ".jpg", cacheDir).apply {
                            deleteOnExit()
                        }
                        cameraImageUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "${applicationContext.packageName}.provider",
                            photoFile
                        )
                        intent.putExtra(MediaStore.EXTRA_OUTPUT, cameraImageUri)
                    }

                    val cameraVideoIntent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).also { intent ->
                        val videoFile = File.createTempFile("VID_", ".mp4", cacheDir).apply {
                            deleteOnExit()
                        }
                        cameraVideoUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "${applicationContext.packageName}.provider",
                            videoFile
                        )
                        intent.putExtra(MediaStore.EXTRA_OUTPUT, cameraVideoUri)
                        intent.putExtra(MediaStore.EXTRA_DURATION_LIMIT, 30)
                        intent.putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
                    }

                    val chooserIntent = Intent(Intent.ACTION_CHOOSER).apply {
                        putExtra(Intent.EXTRA_INTENT, contentSelectionIntent)
                        putExtra(Intent.EXTRA_TITLE, "Select, capture photo, or record video")
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraPhotoIntent, cameraVideoIntent))
                    }

                    return try {
                        fileChooserLauncher.launch(chooserIntent)
                        true
                    } catch (e: ActivityNotFoundException) {
                        Toast.makeText(this@MainActivity, "No app found to open chooser", Toast.LENGTH_SHORT).show()
                        false
                    }
                }
            }

            // Handle AR / Play Store / external links
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val url = request?.url?.toString() ?: return false
                    val host = Uri.parse(url).host ?: return false

                    return if (host.endsWith("showstage.in")) {
                        // Stay inside WebView
                        false
                    } else {
                        // Open all other links externally
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            startActivity(intent)
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(this@MainActivity, "No app found to open this link", Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                }
            }


            // Ensure viewport meta tag is set
            evaluateJavascript(
                "if(document.querySelector('meta[name=viewport]')==null) {" +
                        "var m = document.createElement('meta');" +
                        "m.name='viewport';" +
                        "m.content='width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no';" +
                        "document.head.appendChild(m);" +
                        "}",
                null
            )

            loadUrl("https://fixr-dev.vercel.app")
        }
    }
}
