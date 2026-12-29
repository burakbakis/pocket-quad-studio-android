package com.pocketquad.studio.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
    private lateinit var webViewContainer: FrameLayout
    private var webView: WebView? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var unseenCrashReport: String? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    inner class AndroidDiagBridge {
        @JavascriptInterface
        fun openReport() {
            uiHandler.post {
                val txt = unseenCrashReport
                unseenCrashReport = null
                CrashReporter.showDialog(this@MainActivity, "Canli Log & Tani Raporu (v2.0.14)", txt)
            }
        }

        @JavascriptInterface
        fun log(msg: String?) {
            if (!msg.isNullOrBlank()) {
                CrashReporter.crumb("JS: ${msg.take(220)}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashReporter.install(applicationContext)
        unseenCrashReport = CrashReporter.consumeUnseenCrash(applicationContext)
        CrashReporter.markSessionStart(applicationContext)
        CrashReporter.crumb("MainActivity.onCreate (v2.0.14)")
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquireNetworkLocks()
        applyFullscreenImmersive()

        studio = CameraStudioModel(applicationContext)
        webBridge = LocalWebBridgeServer(applicationContext, studio, 3840)
        webBridge.onRequestPermissions = { uiHandler.post { ensureRuntimePermissions() } }
        webBridge.start()

        webViewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#060A11"))
        }
        setContentView(webViewContainer)
        mountNewWebView()
        CrashReporter.ensureHandlerTop(applicationContext)

        if (unseenCrashReport != null) {
            uiHandler.post {
                CrashReporter.showDialog(this, "Onceki Oturumda Cokme Tespit Edildi", unseenCrashReport)
            }
            uiHandler.postDelayed({ ensureRuntimePermissions() }, 2200L)
        } else {
            uiHandler.postDelayed({ ensureRuntimePermissions() }, 400L)
        }
    }

    private fun mountNewWebView() {
        val old = webView
        if (old != null) {
            try { (old.parent as? ViewGroup)?.removeView(old) } catch (_: Throwable) {}
            try { old.destroy() } catch (_: Throwable) {}
            webView = null
        }
        val wv = WebView(this).apply {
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
            addJavascriptInterface(AndroidDiagBridge(), "AndroidDiag")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    CrashReporter.crumb("WebView.onPageFinished(${url ?: ""})")
                    val hasCrash = unseenCrashReport != null || CrashReporter.hasHistory(applicationContext)
                    val js = """
                        (function(){
                          if (!window.__pqsDiagHooked && window.AndroidDiag) {
                            window.__pqsDiagHooked = true;
                            window.addEventListener('error', function(e){
                              window.AndroidDiag.log('window.error: ' + (e.message || e.error || 'unknown'));
                            });
                            window.addEventListener('unhandledrejection', function(e){
                              window.AndroidDiag.log('promiseRejection: ' + (e.reason && e.reason.message ? e.reason.message : String(e.reason || 'err')));
                            });
                            var origFetch = window.fetch;
                            if (typeof origFetch === 'function') {
                              window.fetch = function(input, init) {
                                var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                                return origFetch.apply(this, arguments).then(function(resp){
                                  if (!resp.ok || u.indexOf('/api/ble') >= 0 || u.indexOf('/api/slider') >= 0) {
                                    window.AndroidDiag.log('fetch ' + u + ' -> HTTP ' + resp.status);
                                  }
                                  return resp;
                                }).catch(function(err){
                                  window.AndroidDiag.log('fetch ERR ' + u + ': ' + (err && err.message ? err.message : err));
                                  throw err;
                                });
                              };
                            }
                            document.addEventListener('click', function(ev){
                              var b = ev.target && ev.target.closest ? ev.target.closest('button') : null;
                              if (b && b.id && b.id !== 'apkDiagPill') {
                                window.AndroidDiag.log('click #' + b.id + ' (' + (b.textContent || '').trim().slice(0,24) + ')');
                              }
                            }, true);
                          }
                          if (document.getElementById('apkDiagPill')) return;
                          var btn = document.createElement('button');
                          btn.id = 'apkDiagPill';
                          btn.type = 'button';
                          btn.textContent = ${if (hasCrash) "'v2.0.14 · ÇÖKME / LOG'" else "'v2.0.14 · CANLI LOG'"};
                          btn.style.cssText = 'position:fixed;right:10px;bottom:8px;z-index:99999;padding:5px 10px;border-radius:999px;font:700 11px/1.2 monospace;cursor:pointer;border:1px solid ${if (hasCrash) "#ef4444" else "rgba(56,189,248,.55)"};background:${if (hasCrash) "rgba(185,28,28,.94)" else "rgba(11,17,28,.88)"};color:#f8fafc;box-shadow:0 2px 8px rgba(0,0,0,.45);';
                          btn.onclick = function(){ if (window.AndroidDiag) window.AndroidDiag.openReport(); };
                          document.body && document.body.appendChild(btn);
                        })();
                    """.trimIndent()
                    view?.evaluateJavascript(js, null)
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    CrashReporter.crumb("WebView render process gone (didCrash=${detail?.didCrash()})")
                    uiHandler.post { mountNewWebView() }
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
        webView = wv
        webViewContainer.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.loadUrl("http://127.0.0.1:3840/")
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
            CrashReporter.crumb("RequestPerms: ${needed.joinToString(",")}")
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_RUNTIME_PERMS)
        } else {
            CrashReporter.crumb("All runtime permissions granted")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RUNTIME_PERMS) {
            val summary = permissions.indices.joinToString(", ") { i ->
                val p = permissions[i].substringAfterLast('.')
                val ok = grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED
                "$p=$ok"
            }
            CrashReporter.crumb("PermResult: $summary")
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val wv = webView
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            super.onBackPressed()
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireNetworkLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= 29) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "PocketQuadStudio:WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Throwable) {}
        try {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketQuadStudio:WakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Throwable) {}
    }

    private fun releaseNetworkLocks() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Throwable) {}
        wifiLock = null
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
        wakeLock = null
    }

    override fun onDestroy() {
        if (isFinishing) {
            CrashReporter.markCleanExit(applicationContext)
        }
        releaseNetworkLocks()
        if (this::webBridge.isInitialized) webBridge.stop()
        if (this::studio.isInitialized) studio.release()
        webView?.let { wv ->
            try { (wv.parent as? ViewGroup)?.removeView(wv) } catch (_: Throwable) {}
            try { wv.destroy() } catch (_: Throwable) {}
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val REQ_RUNTIME_PERMS = 1001
    }
}
