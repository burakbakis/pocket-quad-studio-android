package com.pocketquad.studio.ui

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.studio.CameraStudioModel
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    companion object {
        private const val REQ_BLE_PERMS = 1001
    }

    private lateinit var studio: CameraStudioModel
    private val main = Handler(Looper.getMainLooper())

    private lateinit var statusPill: TextView
    private lateinit var fpsBtn: Button
    private lateinit var bleBtn: Button
    private lateinit var dumlBtn: Button
    private lateinit var recAllBtn: Button
    private lateinit var demoBtn: Button

    private lateinit var workspaceLayout: LinearLayout
    private lateinit var gridLayout: LinearLayout
    private lateinit var rowTop: LinearLayout
    private lateinit var rowBottom: LinearLayout
    private lateinit var panelScroll: ScrollView
    private val tileViews = mutableListOf<CameraTileView>()

    private val targetBtns = mutableListOf<Button>()
    private lateinit var syncAllBtn: Button
    private lateinit var telemetryLbl: TextView
    private lateinit var zoomReadoutLbl: TextView
    private lateinit var zoomSlider: SeekBar
    private val zoomPills = mutableListOf<Button>()

    private lateinit var afReadoutLbl: TextView
    private val afModeBtns = mutableMapOf<DumlCodec.FocusMode, Button>()
    private lateinit var tapAfBtn: Button
    private val afTrackBtns = mutableMapOf<DumlCodec.FocusTrackMode, Button>()
    private lateinit var presetsLayout: LinearLayout

    private var refreshScheduled = false
    private var lastPresetsSig = ""
    private var lastSoloId: Int? = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        studio = CameraStudioModel(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060A12"))
        }

        root.addView(buildTopBar())

        workspaceLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        // Left: 2x2 Quad Grid (or Solo)
        gridLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rowTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowBottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        for (id in 1..4) {
            val tv = CameraTileView(this, id, studio) { openBleWithPermissionCheck() }
            tileViews.add(tv)
        }
        rowTop.addView(tileViews[0], LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) })
        rowTop.addView(tileViews[1], LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        rowBottom.addView(tileViews[2], LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) })
        rowBottom.addView(tileViews[3], LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))

        gridLayout.addView(rowTop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(8) })
        gridLayout.addView(rowBottom, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        panelScroll = ScrollView(this)
        panelScroll.addView(buildRightPanel())

        workspaceLayout.addView(gridLayout, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) })
        workspaceLayout.addView(panelScroll, LinearLayout.LayoutParams(dp(275), LinearLayout.LayoutParams.MATCH_PARENT))
        root.addView(workspaceLayout, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        studio.onStateChanged = { scheduleRefresh() }
        applyOrientationLayout()
        refreshUI()
    }

    override fun onDestroy() {
        super.onDestroy()
        studio.release()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientationLayout()
    }

    private fun applyOrientationLayout() {
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        if (isPortrait) {
            workspaceLayout.orientation = LinearLayout.VERTICAL
            gridLayout.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.3f).apply { bottomMargin = dp(8) }
            panelScroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        } else {
            workspaceLayout.orientation = LinearLayout.HORIZONTAL
            gridLayout.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) }
            panelScroll.layoutParams = LinearLayout.LayoutParams(dp(275), LinearLayout.LayoutParams.MATCH_PARENT)
        }
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0D131F"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val title = TextView(this).apply {
            text = "POCKET QUAD STUDIO"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        statusPill = TextView(this).apply {
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
            background = roundBg("#162235", 10)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }

        fpsBtn = makeTopBtn("25p ▾", "#1E293B") { showFpsPicker() }
        bleBtn = makeTopBtn("BLE Scan", "#0284C7") { openBleWithPermissionCheck() }
        dumlBtn = makeTopBtn("DUML", "#1E293B") { DumlInspectorDialog(this, studio).show() }
        recAllBtn = makeTopBtn("REC ALL", "#DC2626") { studio.toggleRecordAll() }
        demoBtn = makeTopBtn("Demo", "#1E293B") { studio.toggleDemoMode() }

        bar.addView(title)
        bar.addView(statusPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(fpsBtn, endMargin(dp(6)))
        bar.addView(bleBtn, endMargin(dp(6)))
        bar.addView(dumlBtn, endMargin(dp(6)))
        bar.addView(recAllBtn, endMargin(dp(6)))
        bar.addView(demoBtn)
        return bar
    }

    private fun buildRightPanel(): View {
        val stack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 1. Target Card
        val tCard = makeCard()
        syncAllBtn = makeTopBtn("ALL SYNC", "#1E293B") {
            studio.syncAllControl = !studio.syncAllControl
            refreshUI()
        }
        tCard.addView(makeCardHeader("ACTIVE TARGET", syncAllBtn))
        val tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (id in 1..4) {
            val b = makeTopBtn("Cam $id", "#141E2E") {
                studio.selectedCameraId = id
                refreshUI()
            }
            targetBtns.add(b)
            tabsRow.addView(b, LinearLayout.LayoutParams(0, dp(30), 1f).apply { if (id < 4) marginEnd = dp(4) })
        }
        tCard.addView(tabsRow)
        stack.addView(tCard, bottomMargin(dp(8)))

        // 2. Joystick Card
        val jCard = makeCard()
        telemetryLbl = TextView(this).apply {
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
        }
        jCard.addView(makeCardHeader("PAN / TILT JOYSTICK", telemetryLbl))

        val joyWrap = FrameLayout(this)
        val joyPad = JoystickPadAndroidView(this) { pan, tilt ->
            studio.setJoystick(pan, tilt)
        }
        joyWrap.addView(joyPad, FrameLayout.LayoutParams(dp(128), dp(128), Gravity.CENTER))
        jCard.addView(joyWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(136)))

        val jBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val resetBtn = makeTopBtn("↺ Reset Angle", "#142236") { studio.recenter() }
        val flipBtn = makeTopBtn("Flip 180°", "#142236") { studio.flip180() }
        jBtns.addView(resetBtn, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(6) })
        jBtns.addView(flipBtn, LinearLayout.LayoutParams(0, dp(32), 1f))
        jCard.addView(jBtns)
        stack.addView(jCard, bottomMargin(dp(8)))

        // 3. Zoom Card
        val zCard = makeCard()
        zoomReadoutLbl = TextView(this).apply {
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE047"))
        }
        zCard.addView(makeCardHeader("ZOOM", zoomReadoutLbl))
        val zRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (z in listOf(1, 2, 3)) {
            val b = makeTopBtn("${z}x", "#141E2E") { studio.setZoom(z.toDouble(), immediate = true) }
            b.tag = z
            zoomPills.add(b)
            zRow.addView(b, LinearLayout.LayoutParams(0, dp(30), 1f).apply { if (z < 3) marginEnd = dp(5) })
        }
        zoomSlider = SeekBar(this).apply {
            max = 20 // 1.0x .. 3.0x step 0.1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) studio.setZoom(1.0 + progress * 0.1, immediate = false)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    sb?.let { studio.setZoom(1.0 + it.progress * 0.1, immediate = true) }
                }
            })
        }
        zCard.addView(zRow, bottomMargin(dp(6)))
        zCard.addView(zoomSlider)
        stack.addView(zCard, bottomMargin(dp(8)))

        // 4. Autofocus & Track Card
        val afCard = makeCard()
        afReadoutLbl = TextView(this).apply {
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
        }
        afCard.addView(makeCardHeader("AUTOFOCUS & TRACK", afReadoutLbl))

        val afTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (mode in DumlCodec.FocusMode.values()) {
            val b = makeTopBtn(mode.label, "#141E2E") { studio.setFocusMode(mode) }
            afModeBtns[mode] = b
            afTop.addView(b, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(5) })
        }
        tapAfBtn = makeTopBtn("🎯 Tap AF", "#141E2E") {
            studio.tapFocusArmed = !studio.tapFocusArmed
            refreshUI()
        }
        afTop.addView(tapAfBtn, LinearLayout.LayoutParams(0, dp(30), 1.3f))
        afCard.addView(afTop, bottomMargin(dp(5)))

        val afSub = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val trVals = DumlCodec.FocusTrackMode.values()
        for (idx in trVals.indices) {
            val tr = trVals[idx]
            val b = makeTopBtn(tr.label, "#141E2E") { studio.setAfTrackMode(tr) }
            b.textSize = 10f
            afTrackBtns[tr] = b
            afSub.addView(b, LinearLayout.LayoutParams(0, dp(26), 1f).apply { if (idx < trVals.lastIndex) marginEnd = dp(4) })
        }
        afCard.addView(afSub)
        stack.addView(afCard, bottomMargin(dp(8)))

        // 5. Saved Positions
        val pCard = makeCard()
        val addBtn = makeTopBtn("+ Save", "#0284C7") { showSavePresetDialog() }
        pCard.addView(makeCardHeader("SAVED POSITIONS", addBtn))
        presetsLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pCard.addView(presetsLayout)
        stack.addView(pCard)

        return stack
    }

    private fun scheduleRefresh() {
        if (refreshScheduled) return
        refreshScheduled = true
        main.postDelayed({
            refreshScheduled = false
            refreshUI()
        }, 60L)
    }

    private fun refreshUI() {
        statusPill.text = "${studio.liveCount}/4 Live • ${studio.hostIp}"
        fpsBtn.text = "${studio.syncedFps}p ▾"
        recAllBtn.text = if (studio.anyRecording) "STOP ALL" else "REC ALL"
        demoBtn.background = roundBg(if (studio.demoMode) "#D97706" else "#1E293B", 6)

        tileViews.forEach { it.refresh() }

        if (lastSoloId != studio.soloCameraId) {
            lastSoloId = studio.soloCameraId
            val solo = studio.soloCameraId
            if (solo == null) {
                rowTop.visibility = View.VISIBLE
                rowBottom.visibility = View.VISIBLE
                tileViews.forEach { it.visibility = View.VISIBLE }
            } else {
                rowTop.visibility = if (solo == 1 || solo == 2) View.VISIBLE else View.GONE
                rowBottom.visibility = if (solo == 3 || solo == 4) View.VISIBLE else View.GONE
                tileViews.forEach { it.visibility = if (it.camId == solo) View.VISIBLE else View.GONE }
            }
        }

        syncAllBtn.background = roundBg(if (studio.syncAllControl) "#0E7490" else "#1E293B", 8)
        for (i in targetBtns.indices) {
            val active = (i + 1) == studio.selectedCameraId
            targetBtns[i].background = roundBg(if (active) "#0E7490" else "#141E2E", 6)
        }

        val sel = studio.selectedCamera
        telemetryLbl.text = "PAN ${sel.pan.roundToInt()}° • TILT ${sel.tilt.roundToInt()}°"
        zoomReadoutLbl.text = String.format("%.1fx (%dmm)", sel.zoom, (sel.zoom * 20).roundToInt())
        val targetProg = ((sel.zoom - 1.0) * 10.0).roundToInt().coerceIn(0, 20)
        if (zoomSlider.progress != targetProg) zoomSlider.progress = targetProg

        for (b in zoomPills) {
            val z = (b.tag as? Int) ?: 1
            val active = kotlin.math.abs(sel.zoom - z) < 0.08
            b.background = roundBg(if (active) "#EAB308" else "#141E2E", 6)
            b.setTextColor(if (active) Color.BLACK else Color.WHITE)
        }

        afReadoutLbl.text = "${sel.focusMode.label} • ${sel.afTrackMode.label}"
        for ((mode, b) in afModeBtns) {
            b.background = roundBg(if (sel.focusMode == mode) "#0E7490" else "#141E2E", 6)
        }
        tapAfBtn.background = roundBg(if (studio.tapFocusArmed) "#A16207" else "#141E2E", 6)
        tapAfBtn.setTextColor(if (studio.tapFocusArmed) Color.parseColor("#FEF08A") else Color.WHITE)

        for ((tr, b) in afTrackBtns) {
            b.background = roundBg(if (sel.afTrackMode == tr) "#15803D" else "#141E2E", 5)
            b.isEnabled = sel.focusMode != DumlCodec.FocusMode.SINGLE
            b.alpha = if (sel.focusMode == DumlCodec.FocusMode.SINGLE) 0.45f else 1f
        }

        val sig = studio.presets.joinToString("|") { "${it.id}:${it.name}:${it.pan}:${it.tilt}:${it.zoom}" }
        if (sig != lastPresetsSig) {
            lastPresetsSig = sig
            presetsLayout.removeAllViews()
            for (preset in studio.presets) {
                val b = makeTopBtn(String.format("  %s   (%d° / %d° / %.1fx)", preset.name, preset.pan.roundToInt(), preset.tilt.roundToInt(), preset.zoom), "#141E2E") {
                    studio.recallPreset(preset)
                }
                b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                presetsLayout.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(32)).apply { bottomMargin = dp(5) })
            }
        }
    }

    // MARK: - Permissions & Dialogs

    private fun openBleWithPermissionCheck() {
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
        } else {
            BleDiscoveryDialog(this, studio).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BLE_PERMS) {
            BleDiscoveryDialog(this, studio).show()
        }
    }

    private fun showFpsPicker() {
        val items = arrayOf("24p", "25p", "30p", "50p", "60p")
        val vals = intArrayOf(24, 25, 30, 50, 60)
        AlertDialog.Builder(this)
            .setTitle("Kare Hizi (FPS)")
            .setItems(items) { _, idx -> studio.syncFps(vals[idx]) }
            .setNegativeButton("Iptal", null)
            .show()
    }

    private fun showSavePresetDialog() {
        val input = EditText(this).apply { hint = "Orn: Konusmaci" }
        AlertDialog.Builder(this)
            .setTitle("Yeni Konum Kaydet")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) studio.saveCurrentPreset(text)
            }
            .setNegativeButton("Iptal", null)
            .show()
    }

    // MARK: - Helpers

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#0F1726"))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor("#1E293B"))
        }
        val p = dp(10)
        setPadding(p, p, p, p)
    }

    private fun makeCardHeader(title: String, trailing: View): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val l = TextView(this).apply {
            text = title
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
        }
        row.addView(l)
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(trailing)
        return row
    }

    private fun makeTopBtn(title: String, bgHex: String, onClick: () -> Unit): Button = Button(this).apply {
        text = title
        textSize = 11f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = roundBg(bgHex, 6)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener { onClick() }
    }

    private fun roundBg(hex: String, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun endMargin(px: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = px }
    private fun bottomMargin(px: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px }
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

private class JoystickPadAndroidView(
    context: android.content.Context,
    private val onChange: (Double, Double) -> Unit
) : FrameLayout(context) {

    private val knob = View(context)
    private val ring = View(context)

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#0A1424"))
            setStroke((2 * context.resources.displayMetrics.density).toInt(), Color.parseColor("#264060"))
        }
        ring.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke((1 * context.resources.displayMetrics.density).toInt(), Color.argb(70, 34, 211, 238))
        }
        addView(ring, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            val m = (18 * context.resources.displayMetrics.density).toInt()
            setMargins(m, m, m, m)
        })
        knob.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#22D3EE"))
        }
        val kSize = (32 * context.resources.displayMetrics.density).toInt()
        addView(knob, LayoutParams(kSize, kSize, Gravity.CENTER))
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val maxR = max(20f, (width / 2f) - (18 * resources.displayMetrics.density))
        val cx = width / 2f
        val cy = height / 2f
        return when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                var dx = ev.x - cx
                var dy = ev.y - cy
                val d = hypot(dx, dy)
                if (d > maxR) {
                    dx = (dx / d) * maxR
                    dy = (dy / d) * maxR
                }
                knob.translationX = dx
                knob.translationY = dy
                onChange((dx / maxR).toDouble(), (-dy / maxR).toDouble())
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                knob.translationX = 0f
                knob.translationY = 0f
                onChange(0.0, 0.0)
                true
            }
            else -> super.onTouchEvent(ev)
        }
    }
}
