package com.pocketquad.studio.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.studio.CrashReporter
import kotlin.math.abs

/**
 * Pocket Quad Studio — Android Tablet Edition (Galaxy Tab A 2016 / Android 8.1.0+).
 * Unified 3-Screen Console:
 *  0) Quad Studio (default): Full-width 2x2 grid + Solo Over-Video Floating PTZ HUD
 *  1) Slider & Motion: Cam 4 (default) + Edelkrone SliderONE V2 BLE + A<->B + Mezopan
 *  2) Kamera Kontrol & Setup: PTZ, AF/Track, Cam 2 A/B/C/D thumbnails, 0x02 Setup Studio
 */
@SuppressLint("SetTextI18n")
class MainActivity : AppCompatActivity() {

    private lateinit var studio: CameraStudioModel
    private val tileViews = mutableListOf<CameraTileView>()

    private var activeScreen = 0 // 0 = Quad, 1 = Slider, 2 = Control
    private var suppressTopUi = false

    private lateinit var networkBadge: TextView
    private lateinit var tabQuadBtn: Button
    private lateinit var tabSliderBtn: Button
    private lateinit var tabControlBtn: Button
    private lateinit var fpsSpinner: Spinner
    private lateinit var audioMasterBtn: Button
    private lateinit var recAllBtn: Button
    private lateinit var demoBtn: Button

    private lateinit var quadContainer: FrameLayout
    private lateinit var quadRowTop: LinearLayout
    private lateinit var quadRowBot: LinearLayout
    private lateinit var soloHudOverlay: LinearLayout
    private lateinit var soloHudTitle: TextView
    private lateinit var soloZoomBtns: List<Button>

    private lateinit var sliderMotionView: SliderMotionView
    private lateinit var cameraControlView: CameraControlView

    private val uiHandler = Handler(Looper.getMainLooper())
    private var refreshScheduled = false
    private var lastRefreshAtMs = 0L
    private val refreshRunnable = Runnable {
        refreshScheduled = false
        lastRefreshAtMs = System.currentTimeMillis()
        refreshAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashReporter.install(applicationContext)
        CrashReporter.crumb("MainActivity.onCreate")
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        studio = CameraStudioModel(applicationContext)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060A11"))
        }

        root.addView(buildTopbar())

        val bodyFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        quadContainer = buildQuadContainer()
        sliderMotionView = SliderMotionView(this, studio) { ensureBlePermissions() }
        cameraControlView = CameraControlView(this, studio)

        bodyFrame.addView(quadContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        bodyFrame.addView(sliderMotionView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        bodyFrame.addView(cameraControlView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(bodyFrame)

        setContentView(root)

        studio.onStateChanged = { scheduleRefresh() }
        studio.onVuUpdated = { slotId ->
            runOnUiThread {
                if (activeScreen == 0 && slotId in 1..tileViews.size) {
                    tileViews[slotId - 1].refreshVu()
                }
            }
        }
        studio.onCaptureBitmapRequest = { slotId ->
            val fromTile = if (slotId in 1..tileViews.size) tileViews[slotId - 1].captureThumbnailBitmap() else null
            fromTile ?: when {
                activeScreen == 1 && slotId == studio.sliderSlotId -> sliderMotionView.capturePreviewBitmap()
                activeScreen == 2 && slotId == studio.selectedCameraId -> cameraControlView.capturePreviewBitmap()
                else -> null
            }
        }

        switchScreen(0)

        // Show previous crash report immediately if the app crashed last time
        CrashReporter.consumeUnseenCrash(this)?.let { crashText ->
            uiHandler.post {
                CrashReporter.showDialog(this, "Onceki Oturumda Cokme Tespit Edildi", crashText)
            }
        }

        // One-time prompt to pin Pocket Quad icon onto the tablet Home Screen
        val prefs = getSharedPreferences("pqs_prefs", MODE_PRIVATE)
        if (!prefs.getBoolean("home_shortcut_prompted", false)) {
            prefs.edit().putBoolean("home_shortcut_prompted", true).apply()
            uiHandler.postDelayed({ requestPinHomeShortcut(this, manual = false) }, 900L)
        }
    }

    private fun scheduleRefresh(immediate: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post { scheduleRefresh(immediate) }
            return
        }
        if (immediate) {
            uiHandler.removeCallbacks(refreshRunnable)
            refreshScheduled = false
            lastRefreshAtMs = System.currentTimeMillis()
            refreshAll()
            return
        }
        if (refreshScheduled) return
        val elapsed = System.currentTimeMillis() - lastRefreshAtMs
        val delay = if (elapsed >= 90L) 0L else (90L - elapsed)
        refreshScheduled = true
        uiHandler.postDelayed(refreshRunnable, delay)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(refreshRunnable)
        super.onDestroy()
        studio.release()
    }

    private fun buildTopbar(): View {
        val barWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0A101B"))
            setPadding(dp(8), dp(5), dp(8), dp(5))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        }

        val brandDot = View(this).apply {
            background = makeRoundBg("#22D3EE", "#22D3EE", 5, 0)
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(6) }
        }
        val brand = TextView(this).apply {
            text = "POCKET QUAD"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        networkBadge = TextView(this).apply {
            text = "0/4 • 0.0.0.0"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            background = makeRoundBg("#111A2B", "#1E293B", 6, 1)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }

        barWrap.addView(brandDot)
        barWrap.addView(brand)
        barWrap.addView(networkBadge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })

        // Middle 3-Screen Navigation Tabs
        val scrollActions = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(8)
            }
        }
        val rightStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }

        tabQuadBtn = makeUiButton("Quad", "#0E7490", "#22D3EE", "#FFFFFF", 11.5f, 11, 5).apply {
            setOnClickListener { switchScreen(0) }
        }
        tabSliderBtn = makeUiButton("Slider", "#111C2D", "#273549", "#CBD5E1", 11.5f, 11, 5).apply {
            setOnClickListener { switchScreen(1) }
        }
        tabControlBtn = makeUiButton("Kontrol", "#111C2D", "#273549", "#CBD5E1", 11.5f, 11, 5).apply {
            setOnClickListener { switchScreen(2) }
        }

        val fpsValues = listOf(25, 30, 60)
        fpsSpinner = Spinner(this).apply {
            adapter = makeUiSpinnerAdapter(listOf("25p", "30p", "60p"))
            background = makeRoundBg("#111C2D", "#273549", 6, 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (!suppressTopUi) studio.syncFps(fpsValues[pos])
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        audioMasterBtn = makeUiButton("Ses", "#111C2D", "#273549", "#CBD5E1", 11f, 9, 5).apply {
            setOnClickListener { studio.toggleAllAudioMonitor() }
        }
        val bleBtn = makeUiButton("BLE", "#0E293D", "#0284C7", "#7DD3FC", 11f, 10, 5).apply {
            setOnClickListener { openBleWithPermissionCheck() }
        }
        val dumlBtn = makeUiButton("DUML", "#111C2D", "#273549", "#CBD5E1", 11f, 9, 5).apply {
            setOnClickListener { DumlInspectorDialog(this@MainActivity, studio).show() }
        }
        recAllBtn = makeUiButton("REC ALL", "#3B0D16", "#7F1D1D", "#FCA5A5", 11f, 10, 5).apply {
            setOnClickListener { CrashReporter.crumb("Tap REC ALL"); studio.toggleRecordAll() }
        }
        demoBtn = makeUiButton("Demo", "#1E1B4B", "#4F46E5", "#C7D2FE", 11f, 10, 5).apply {
            setOnClickListener { CrashReporter.crumb("Tap Demo"); studio.toggleDemoMode() }
        }
        val shortcutBtn = makeUiButton("+Kisayol", "#0F172A", "#334155", "#7DD3FC", 10.5f, 9, 5).apply {
            setOnClickListener { requestPinHomeShortcut(this@MainActivity, manual = true) }
        }

        rightStrip.addView(tabQuadBtn)
        rightStrip.addView(tabSliderBtn, topMarginStart(4))
        rightStrip.addView(tabControlBtn, topMarginStart(4))
        rightStrip.addView(fpsSpinner, topMarginStart(8))
        rightStrip.addView(audioMasterBtn, topMarginStart(5))
        rightStrip.addView(bleBtn, topMarginStart(5))
        rightStrip.addView(dumlBtn, topMarginStart(4))
        rightStrip.addView(recAllBtn, topMarginStart(4))
        rightStrip.addView(demoBtn, topMarginStart(4))
        rightStrip.addView(shortcutBtn, topMarginStart(4))

        scrollActions.addView(rightStrip)
        barWrap.addView(scrollActions)
        return barWrap
    }

    private fun buildQuadContainer(): FrameLayout {
        val frame = FrameLayout(this)

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(4)
            setPadding(p, p, p, p)
        }
        quadRowTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quadRowBot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        for (id in 1..4) {
            val tile = CameraTileView(
                context = this,
                camId = id,
                studio = studio,
                onConnectTap = {
                    studio.selectedCameraId = id
                    openBleWithPermissionCheck()
                },
                onOpenSlider = {
                    studio.setSliderSlot(id)
                    switchScreen(1)
                },
                onOpenControl = { slotId ->
                    studio.selectedCameraId = slotId
                    studio.syncAllControl = false
                    switchScreen(2)
                },
                onRenameTap = { slotId ->
                    showRenameCameraDialog(this, studio, slotId)
                }
            )
            tileViews.add(tile)
        }

        val cellLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            val m = dp(3)
            setMargins(m, m, m, m)
        }
        quadRowTop.addView(tileViews[0], cellLp)
        quadRowTop.addView(tileViews[1], cellLp)
        quadRowBot.addView(tileViews[2], cellLp)
        quadRowBot.addView(tileViews[3], cellLp)

        val rowLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        grid.addView(quadRowTop, rowLp)
        grid.addView(quadRowBot, rowLp)
        frame.addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Solo Over-Video Translucent Floating PTZ HUD
        soloHudOverlay = buildSoloFloatingHud()
        frame.addView(soloHudOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(40)
            bottomMargin = dp(48)
        })

        return frame
    }

    private fun buildSoloFloatingHud(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundBg("#CC070D17", "#38BDF8", 12, 1)
            val p = dp(9)
            setPadding(p, p, p, p)
            visibility = View.GONE
        }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        soloHudTitle = TextView(this).apply {
            text = "PTZ"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#22D3EE"))
        }
        val closeBtn = makeUiButton("X", "#1E293B", "#475569", "#FFFFFF", 10f, 8, 2).apply {
            setOnClickListener {
                studio.soloCameraId = null
                refreshAll()
            }
        }
        hdr.addView(soloHudTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(closeBtn, topMarginStart(8))
        box.addView(hdr)

        val joy = JoystickPadAndroidView(this) { px, py ->
            val targetId = studio.soloCameraId ?: studio.selectedCameraId
            studio.setJoystick(px, py, targetId)
        }
        box.addView(joy, LinearLayout.LayoutParams(dp(136), dp(136)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        val gRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(4))
        }
        val cBtn = makeUiButton("Merkez", "#111C2D", "#273549", "#E2E8F0", 10.5f, 8, 4).apply {
            setOnClickListener {
                val id = studio.soloCameraId ?: studio.selectedCameraId
                studio.recenter(id)
            }
        }
        val fBtn = makeUiButton("180°", "#111C2D", "#273549", "#E2E8F0", 10.5f, 8, 4).apply {
            setOnClickListener {
                val id = studio.soloCameraId ?: studio.selectedCameraId
                studio.flip180(id)
            }
        }
        gRow.addView(cBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        gRow.addView(fBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f).apply { leftMargin = dp(4) })
        box.addView(gRow)

        val zRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        soloZoomBtns = listOf(1.0, 2.0, 3.0).map { zv ->
            makeUiButton("${zv.toInt()}x", "#132033", "#334155", "#F8FAFC", 10.5f, 8, 4).apply {
                setOnClickListener {
                    val id = studio.soloCameraId ?: studio.selectedCameraId
                    studio.setZoom(zv, id, immediate = true)
                }
            }
        }
        soloZoomBtns.forEachIndexed { idx, b ->
            zRow.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = dp(4)
            })
        }
        box.addView(zRow)
        return box
    }

    private fun switchScreen(screenIdx: Int) {
        CrashReporter.crumb("SwitchScreen -> $screenIdx")
        activeScreen = screenIdx
        quadContainer.visibility = if (screenIdx == 0) View.VISIBLE else View.GONE
        sliderMotionView.visibility = if (screenIdx == 1) View.VISIBLE else View.GONE
        cameraControlView.visibility = if (screenIdx == 2) View.VISIBLE else View.GONE

        when (screenIdx) {
            0 -> tileViews.forEach { it.reattachSurface() }
            1 -> sliderMotionView.reattachSurface()
            2 -> cameraControlView.reattachSurface()
        }
        scheduleRefresh(immediate = true)
    }

    private fun refreshAll() {
        suppressTopUi = true
        try {
            studio.refreshHostIp()
            networkBadge.text = "${studio.liveCount}/4 • ${studio.hostIp}"

            stylePillButton(tabQuadBtn, if (activeScreen == 0) "#0E7490" else "#111C2D", if (activeScreen == 0) "#22D3EE" else "#273549")
            stylePillButton(tabSliderBtn, if (activeScreen == 1) "#3730A3" else "#111C2D", if (activeScreen == 1) "#818CF8" else "#273549")
            stylePillButton(tabControlBtn, if (activeScreen == 2) "#0E7490" else "#111C2D", if (activeScreen == 2) "#22D3EE" else "#273549")

            val fpsIdx = when (studio.syncedFps) { 30 -> 1; 60 -> 2; else -> 0 }
            if (fpsSpinner.selectedItemPosition != fpsIdx) fpsSpinner.setSelection(fpsIdx, false)

            val monCnt = studio.monitoredCount
            audioMasterBtn.text = if (monCnt > 0) "Ses ($monCnt)" else "Ses"
            stylePillButton(
                audioMasterBtn,
                if (monCnt > 0) "#065F46" else "#111C2D",
                if (monCnt > 0) "#34D399" else "#273549",
                if (monCnt > 0) "#FFFFFF" else "#CBD5E1"
            )

            stylePillButton(
                recAllBtn,
                if (studio.anyRecording) "#DC2626" else "#3B0D16",
                if (studio.anyRecording) "#FCA5A5" else "#7F1D1D",
                "#FFFFFF"
            )
            stylePillButton(
                demoBtn,
                if (studio.demoMode) "#4F46E5" else "#1E1B4B",
                if (studio.demoMode) "#A5B4FC" else "#4F46E5"
            )
            demoBtn.text = if (studio.demoMode) "Demo ON" else "Demo"
        } finally {
            suppressTopUi = false
        }

        when (activeScreen) {
            0 -> {
                val solo = studio.soloCameraId
                quadRowTop.visibility = if (solo == null || solo in 1..2) View.VISIBLE else View.GONE
                quadRowBot.visibility = if (solo == null || solo in 3..4) View.VISIBLE else View.GONE
                tileViews.forEachIndexed { idx, tile ->
                    val id = idx + 1
                    tile.visibility = if (solo == null || solo == id) View.VISIBLE else View.GONE
                    tile.refresh()
                }
                if (solo != null) {
                    val sCam = studio.camera(solo)
                    soloHudOverlay.visibility = View.VISIBLE
                    soloHudTitle.text = String.format("%s • %.0f°/%.0f°", sCam?.name ?: "Cam $solo", sCam?.pan ?: 0.0, sCam?.tilt ?: 0.0)
                    val z = sCam?.zoom ?: 1.0
                    listOf(1.0, 2.0, 3.0).forEachIndexed { idx, zv ->
                        val act = abs(z - zv) < 0.12
                        stylePillButton(soloZoomBtns[idx], if (act) "#B45309" else "#132033", if (act) "#FACC15" else "#334155")
                    }
                } else {
                    soloHudOverlay.visibility = View.GONE
                }
            }
            1 -> sliderMotionView.refresh()
            2 -> cameraControlView.refresh()
        }
    }

    private fun openBleWithPermissionCheck() {
        if (ensureBlePermissions()) {
            BleDiscoveryDialog(this, studio).show()
        }
    }

    private fun ensureBlePermissions(): Boolean {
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
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_BLE_PERMS)
            return false
        }
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BLE_PERMS && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            if (activeScreen == 0 || activeScreen == 2) {
                BleDiscoveryDialog(this, studio).show()
            }
        }
    }

    private fun topMarginStart(marginDp: Int) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(marginDp)
        }

    companion object {
        private const val REQ_BLE_PERMS = 1001
    }
}
