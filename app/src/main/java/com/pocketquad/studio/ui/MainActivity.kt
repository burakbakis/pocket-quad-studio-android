package com.pocketquad.studio.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pocketquad.studio.bridge.LocalWebBridgeServer
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.studio.CrashReporter

/**
 * Pocket Quad Studio — Android Tablet Standalone Host (7-Screen Unified WebView + Native BLE/UDP/RTMP Engine).
 * Runs http://127.0.0.1:3840 locally on the tablet (Xiaomi Pad 8 / Android 8.1.0+) with zero PC required.
 */
@SuppressLint("SetJavaScriptEnabled")
class MainActivity : AppCompatActivity() {

    private lateinit var studio: CameraStudioModel
    private lateinit var webBridge: LocalWebBridgeServer
    private lateinit var webView: WebView
    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashReporter.install(applicationContext)
        CrashReporter.crumb("MainActivity.onCreate")
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyFullscreenImmersive()

        studio = CameraStudioModel(applicationContext)
        webBridge = LocalWebBridgeServer(applicationContext, studio, 3840)
        webBridge.onRequestPermissions = { uiHandler.post { ensureRuntimePermissions() } }
        webBridge.start()

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#060A11"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    CrashReporter.crumb("WebView render process gone (didCrash=${detail?.didCrash()})")
                    uiHandler.postDelayed({
                        try { view?.loadUrl("http://127.0.0.1:3840/") } catch (_: Throwable) {}
                    }, 350L)
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                    if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        CrashReporter.crumb("WebViewErr: ${cm.message()}")
                    }
                    return super.onConsoleMessage(cm)
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("http://127.0.0.1:3840/")

        CrashReporter.consumeUnseenCrash(this)?.let { crashText ->
            uiHandler.post {
                CrashReporter.showDialog(this, "Onceki Oturumda Cokme Tespit Edildi", crashText)
            }
        }

        uiHandler.postDelayed({ ensureRuntimePermissions() }, 400L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreenImmersive()
    }

    @Suppress("DEPRECATION")
    private fun applyFullscreenImmersive() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    private fun ensureRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT in 26..29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.READ_MEDIA_VIDEO)
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_RUNTIME_PERMS)
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (this::webBridge.isInitialized) webBridge.stop()
        if (this::studio.isInitialized) studio.release()
        if (this::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val REQ_RUNTIME_PERMS = 1001
    }
}
