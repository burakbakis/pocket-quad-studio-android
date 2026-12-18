package com.pocketquad.studio.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.video.H264SurfaceView
import kotlin.math.roundToInt

/**
 * Screen 2: Slider & Timed A <-> B Motion Studio (default synced with Cam 4 + Edelkrone SliderONE V2 BLE).
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class SliderMotionView(
    context: Context,
    private val studio: CameraStudioModel,
    private val onRequestBlePermissionScan: (() -> Unit)
) : ScrollView(context) {

    private var suppressUi = false
    private var attachedSlotId = studio.sliderSlotId
    private var mezoArmTarget: Int? = null // 1 = picking F1, 2 = picking F2

    private val surfaceView = H264SurfaceView(context)
    private lateinit var slotSpinner: Spinner
    private lateinit var slotAdapter: android.widget.ArrayAdapter<String>
    private val slotLabels = mutableListOf("Cam 1", "Cam 2", "Cam 3", "Cam 4")
    private lateinit var previewStatusBadge: TextView
    private lateinit var previewAngleBadge: TextView
    private lateinit var camRecBtn: Button

    private lateinit var zoomLabel: TextView
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomBtns: List<Button>

    private lateinit var phaseLabel: TextView
    private lateinit var motionProgress: ProgressBar
    private lateinit var btnStartMotion: Button
    private lateinit var btnStopMotion: Button

    private lateinit var inAPan: EditText
    private lateinit var inATilt: EditText
    private lateinit var inAZoom: EditText
    private lateinit var inASlide: EditText

    private lateinit var inBPan: EditText
    private lateinit var inBTilt: EditText
    private lateinit var inBZoom: EditText
    private lateinit var inBSlide: EditText

    private lateinit var inDurSec: EditText
    private lateinit var easingSpinner: Spinner
    private lateinit var loopSpinner: Spinner
    private lateinit var chkAlignA: CheckBox
    private lateinit var chkAutoRec: CheckBox

    private lateinit var bleStatusLabel: TextView
    private lateinit var bleBtnScan: Button
    private lateinit var bleBtnConnect: Button
    private lateinit var bleBtnDisconnect: Button
    private lateinit var bleBtnDemo: Button
    private lateinit var railPosLabel: TextView
    private lateinit var railSeek: SeekBar
    private lateinit var speedLabel: TextView
    private lateinit var speedSeek: SeekBar
    private lateinit var chkSliderSync: CheckBox

    private lateinit var f1CoordsLabel: TextView
    private lateinit var f2CoordsLabel: TextView
    private lateinit var btnPickF1: Button
    private lateinit var btnPickF2: Button
    private lateinit var chkMezoSync: CheckBox
    private lateinit var mezoTrigLabel: TextView
    private lateinit var mezoTrigSeek: SeekBar

    private val easingKeys = listOf("quintic", "sine", "linear", "ease_in", "ease_out")
    private val easingLabels = listOf("Quintic S-Egrisi (En Yumusak)", "Sinusoidal", "Dogrusal (Linear)", "Ease-In", "Ease-Out")
    private val loopKeys = listOf("once", "pingpong")
    private val loopLabels = listOf("Tek Yon (A -> B)", "Pinpon (A <-> B)")

    init {
        setBackgroundColor(Color.parseColor("#060A11"))
        isFillViewport = true

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = context.dp(8)
            setPadding(p, p, p, p)
        }

        val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val twoColumn = widthDp >= 720

        val columns = LinearLayout(context).apply {
            orientation = if (twoColumn) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }

        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (twoColumn) {
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.95f).apply { rightMargin = context.dp(8) }
            } else {
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(8) }
            }
        }
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (twoColumn) {
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.05f)
            } else {
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
        }

        leftCol.addView(buildCameraPreviewCard())
        leftCol.addView(spaceV(8))
        leftCol.addView(buildSliderBleCard())

        rightCol.addView(buildMotionTransportCard())
        rightCol.addView(spaceV(8))
        rightCol.addView(buildMezopanCard())
        rightCol.addView(spaceV(8))
        rightCol.addView(buildReadySetupsCard())

        columns.addView(leftCol)
        columns.addView(rightCol)
        outer.addView(columns)
        addView(outer)

        wireSurface()
        refresh()
    }

    private fun buildCameraPreviewCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("ESLI KAMERA ONIZLEME & MINI GIMBAL", "#38BDF8"))

        // Header row: slot selector + rename + rec
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, context.dp(6))
        }
        slotAdapter = context.makeUiSpinnerAdapter(slotLabels)
        slotSpinner = Spinner(context).apply {
            adapter = slotAdapter
            background = context.makeRoundBg("#0A1220", "#25344A", 6, 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (suppressUi) return
                    val newSlot = pos + 1
                    if (newSlot != studio.sliderSlotId) {
                        studio.setSliderSlot(newSlot)
                        reattachSurface()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        val renameBtn = context.makeUiButton("Ad", "#132033", "#263852", "#E2E8F0", 11f, 8, 5).apply {
            setOnClickListener { showRenameCameraDialog(context, studio, studio.sliderSlotId) }
        }
        previewStatusBadge = TextView(context).apply {
            textSize = 10.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(context.dp(6), 0, context.dp(6), 0)
        }
        camRecBtn = context.makeUiButton("REC", "#3B0D16", "#7F1D1D", "#FCA5A5", 11f, 9, 5).apply {
            setOnClickListener { studio.toggleRecord(studio.sliderSlotId) }
        }

        hdr.addView(slotSpinner, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(renameBtn, lpWrap(left = 4))
        hdr.addView(previewStatusBadge)
        hdr.addView(camRecBtn, lpWrap(left = 4))
        card.addView(hdr)

        // Video frame
        val frame = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.dp(200))
        }
        frame.addView(surfaceView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        previewAngleBadge = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#22D3EE"))
            background = context.makeRoundBg("#09111E", "#1E293B", 5, 1)
            setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
        }
        frame.addView(previewAngleBadge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = context.dp(6)
            bottomMargin = context.dp(6)
        })

        surfaceView.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                val nx = (ev.x / v.width.toFloat()).toDouble().coerceIn(0.05, 0.95)
                val ny = (ev.y / v.height.toFloat()).toDouble().coerceIn(0.05, 0.95)
                when (mezoArmTarget) {
                    1 -> {
                        studio.mezoF1 = nx to ny
                        mezoArmTarget = null
                        studio.pullMezopan(1)
                        refresh()
                    }
                    2 -> {
                        studio.mezoF2 = nx to ny
                        mezoArmTarget = null
                        studio.pullMezopan(2)
                        refresh()
                    }
                    else -> studio.tapFocus(studio.sliderSlotId, nx, ny)
                }
            }
            true
        }
        card.addView(frame)

        // Mini Joystick + Zoom row
        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8), 0, 0)
        }
        val joy = JoystickPadAndroidView(context) { px, py ->
            studio.setJoystick(px, py, studio.sliderSlotId)
        }
        ctrlRow.addView(joy, LinearLayout.LayoutParams(context.dp(108), context.dp(108)))

        val rightMini = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(10) }
        }
        val quickRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCenter = context.makeUiButton("Merkezle", "#111C2D", "#273549", "#E2E8F0", 11f).apply {
            setOnClickListener { studio.recenter(studio.sliderSlotId) }
        }
        val btnFlip = context.makeUiButton("180°", "#111C2D", "#273549", "#E2E8F0", 11f).apply {
            setOnClickListener { studio.flip180(studio.sliderSlotId) }
        }
        val btnAf = context.makeUiButton("AF Tek", "#111C2D", "#273549", "#67E8F9", 11f).apply {
            setOnClickListener { studio.tapFocus(studio.sliderSlotId, 0.5, 0.5) }
        }
        quickRow.addView(btnCenter, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        quickRow.addView(btnFlip, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f).apply { leftMargin = context.dp(4) })
        quickRow.addView(btnAf, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f).apply { leftMargin = context.dp(4) })
        rightMini.addView(quickRow)

        zoomLabel = TextView(context).apply {
            text = "Zoom: 1.0x"
            textSize = 11f
            setTextColor(Color.parseColor("#FDE047"))
            setPadding(0, context.dp(6), 0, context.dp(2))
        }
        rightMini.addView(zoomLabel)

        val zBtnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val z1 = context.makeUiButton("1x", "#132033", "#334155", "#F8FAFC", 11f)
        val z2 = context.makeUiButton("2x", "#132033", "#334155", "#F8FAFC", 11f)
        val z3 = context.makeUiButton("3x", "#132033", "#334155", "#F8FAFC", 11f)
        zoomBtns = listOf(z1, z2, z3)
        listOf(1.0, 2.0, 3.0).forEachIndexed { idx, zVal ->
            zoomBtns[idx].setOnClickListener { studio.setZoom(zVal, studio.sliderSlotId, immediate = true) }
            zBtnRow.addView(zoomBtns[idx], LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = context.dp(4)
            })
        }
        rightMini.addView(zBtnRow)

        zoomSeek = SeekBar(context).apply {
            max = 200
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) {
                        studio.setZoom(1.0 + p / 100.0, studio.sliderSlotId, immediate = false)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    studio.setZoom(1.0 + (sb?.progress ?: 0) / 100.0, studio.sliderSlotId, immediate = true)
                }
            })
        }
        rightMini.addView(zoomSeek)
        ctrlRow.addView(rightMini)
        card.addView(ctrlRow)
        return card
    }

    private fun buildSliderBleCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("EDELKRONE SLIDERONE V2 (BLE MOTOR)", "#34D399"))

        bleStatusLabel = TextView(context).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, context.dp(6))
        }
        card.addView(bleStatusLabel)

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        bleBtnScan = context.makeUiButton("Tara", "#0E293D", "#0284C7", "#7DD3FC", 11f).apply {
            setOnClickListener {
                onRequestBlePermissionScan()
                studio.sliderBle.scan(3500L) { refresh() }
            }
        }
        bleBtnConnect = context.makeUiButton("Baglan", "#064E3B", "#10B981", "#A7F3D0", 11f).apply {
            setOnClickListener {
                onRequestBlePermissionScan()
                studio.sliderBle.connect()
            }
        }
        bleBtnDisconnect = context.makeUiButton("Kes", "#33171D", "#991B1B", "#FCA5A5", 11f).apply {
            setOnClickListener { studio.sliderBle.disconnect() }
        }
        bleBtnDemo = context.makeUiButton("Demo", "#1E1B4B", "#4F46E5", "#C7D2FE", 11f).apply {
            setOnClickListener { studio.sliderBle.setDemoMode(!studio.sliderBle.state.isSimulator || !studio.sliderBle.state.connected) }
        }
        btnRow.addView(bleBtnScan, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(bleBtnConnect, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(4) })
        btnRow.addView(bleBtnDisconnect, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f).apply { leftMargin = context.dp(4) })
        btnRow.addView(bleBtnDemo, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f).apply { leftMargin = context.dp(4) })
        card.addView(btnRow)

        railPosLabel = TextView(context).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#6EE7B7"))
            setPadding(0, context.dp(8), 0, context.dp(2))
        }
        card.addView(railPosLabel)

        railSeek = SeekBar(context).apply {
            max = 150
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) {
                        railPosLabel.text = String.format("Ray Konumu: %.1f / %.0f cm", p / 10.0, studio.sliderBle.state.railLengthCm)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    studio.sliderBle.moveTo((sb?.progress ?: 0) / 10.0)
                }
            })
        }
        card.addView(railSeek)

        val jogRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(4), 0, context.dp(4))
        }
        val btnLeft = context.makeUiButton("< Sol (Basili Tut)", "#111C2D", "#273549", "#F8FAFC", 11f).apply {
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { studio.sliderBle.jog(-1); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { studio.sliderBle.jog(0); true }
                    else -> false
                }
            }
        }
        val btnStop = context.makeUiButton("Dur", "#7F1D1D", "#EF4444", "#FFFFFF", 11f).apply {
            setOnClickListener { studio.sliderBle.stop() }
        }
        val btnRight = context.makeUiButton("Sag > (Basili Tut)", "#111C2D", "#273549", "#F8FAFC", 11f).apply {
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { studio.sliderBle.jog(1); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { studio.sliderBle.jog(0); true }
                    else -> false
                }
            }
        }
        jogRow.addView(btnLeft, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
        jogRow.addView(btnStop, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f).apply { leftMargin = context.dp(4) })
        jogRow.addView(btnRight, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f).apply { leftMargin = context.dp(4) })
        card.addView(jogRow)

        speedLabel = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        card.addView(speedLabel)
        speedSeek = SeekBar(context).apply {
            max = 90
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) {
                        studio.sliderBle.state.speedPct = 10 + p
                        speedLabel.text = "Jog Hizi: ${studio.sliderBle.state.speedPct}%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        card.addView(speedSeek)

        chkSliderSync = CheckBox(context).apply {
            text = "A <-> B Hareketi ile Otomatik Senkronize Et"
            textSize = 11.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setOnCheckedChangeListener { _, checked ->
                if (!suppressUi) studio.sliderBle.state.syncWithMotion = checked
            }
        }
        card.addView(chkSliderSync)
        return card
    }

    private fun buildMotionTransportCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("A <-> B ZAMANLI KAMERA + SLIDER HAREKETI", "#FACC15"))

        val transportRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnGoA = context.makeUiButton("A'ya Git", "#132033", "#38BDF8", "#7DD3FC", 11.5f).apply {
            setOnClickListener { studio.goToMotionPoint("A") }
        }
        btnStartMotion = context.makeUiButton("BASLAT", "#14532D", "#22C55E", "#DCFCE7", 12f).apply {
            setOnClickListener { studio.startMotion() }
        }
        btnStopMotion = context.makeUiButton("DURDUR", "#7F1D1D", "#EF4444", "#FFFFFF", 12f).apply {
            setOnClickListener { studio.stopMotion() }
        }
        val btnGoB = context.makeUiButton("B'ye Git", "#132033", "#F59E0B", "#FDE68A", 11.5f).apply {
            setOnClickListener { studio.goToMotionPoint("B") }
        }
        transportRow.addView(btnGoA, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f))
        transportRow.addView(btnStartMotion, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.3f).apply { leftMargin = context.dp(4) })
        transportRow.addView(btnStopMotion, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f).apply { leftMargin = context.dp(4) })
        transportRow.addView(btnGoB, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f).apply { leftMargin = context.dp(4) })
        card.addView(transportRow)

        phaseLabel = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, context.dp(6), 0, context.dp(2))
        }
        motionProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        card.addView(phaseLabel)
        card.addView(motionProgress)

        // Point A Row
        card.addView(buildPointHeader("NOKTA A (Baslangic)", "#38BDF8", "Su Ani A Al", {
            studio.captureMotionPoint("A")
        }, "A <-> B", {
            studio.motion.swapPoints()
            refresh()
        }))
        inAPan = context.makeNumInput("-25.0")
        inATilt = context.makeNumInput("0.0")
        inAZoom = context.makeNumInput("1.0")
        inASlide = context.makeNumInput("1.0")
        card.addView(buildPointInputRow(inAPan, inATilt, inAZoom, inASlide) {
            inAPan.text.toString().toDoubleOrNull()?.let { studio.motion.pointA.pan = it }
            inATilt.text.toString().toDoubleOrNull()?.let { studio.motion.pointA.tilt = it }
            inAZoom.text.toString().toDoubleOrNull()?.let { studio.motion.pointA.zoom = it.coerceIn(1.0, 3.0) }
            inASlide.text.toString().toDoubleOrNull()?.let { studio.motion.pointA.slideCm = it.coerceIn(0.0, 15.0) }
        })

        // Point B Row
        card.addView(buildPointHeader("NOKTA B (Bitis)", "#F59E0B", "Su Ani B Al", {
            studio.captureMotionPoint("B")
        }))
        inBPan = context.makeNumInput("25.0")
        inBTilt = context.makeNumInput("0.0")
        inBZoom = context.makeNumInput("1.0")
        inBSlide = context.makeNumInput("11.0")
        card.addView(buildPointInputRow(inBPan, inBTilt, inBZoom, inBSlide) {
            inBPan.text.toString().toDoubleOrNull()?.let { studio.motion.pointB.pan = it }
            inBTilt.text.toString().toDoubleOrNull()?.let { studio.motion.pointB.tilt = it }
            inBZoom.text.toString().toDoubleOrNull()?.let { studio.motion.pointB.zoom = it.coerceIn(1.0, 3.0) }
            inBSlide.text.toString().toDoubleOrNull()?.let { studio.motion.pointB.slideCm = it.coerceIn(0.0, 15.0) }
        })

        // Timing & Curve Row
        val cfgRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8), 0, 0)
        }
        val durLbl = TextView(context).apply { text = "Sure(sn):"; textSize = 11f; setTextColor(Color.parseColor("#CBD5E1")) }
        inDurSec = context.makeNumInput("15.0").apply {
            addTextChangedListener(simpleAfter {
                if (!suppressUi) text.toString().toDoubleOrNull()?.let { studio.motion.durationSec = it.coerceIn(1.0, 300.0) }
            })
        }
        easingSpinner = Spinner(context).apply {
            adapter = context.makeUiSpinnerAdapter(easingLabels)
            background = context.makeRoundBg("#0A1220", "#25344A", 6, 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (!suppressUi) studio.motion.easing = easingKeys.getOrElse(pos) { "quintic" }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        loopSpinner = Spinner(context).apply {
            adapter = context.makeUiSpinnerAdapter(loopLabels)
            background = context.makeRoundBg("#0A1220", "#25344A", 6, 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (!suppressUi) studio.motion.loopMode = loopKeys.getOrElse(pos) { "once" }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        cfgRow.addView(durLbl)
        cfgRow.addView(inDurSec, LinearLayout.LayoutParams(context.dp(56), LayoutParams.WRAP_CONTENT).apply { leftMargin = context.dp(4) })
        cfgRow.addView(easingSpinner, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.1f).apply { leftMargin = context.dp(6) })
        cfgRow.addView(loopSpinner, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f).apply { leftMargin = context.dp(6) })
        card.addView(cfgRow)

        val chkRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, context.dp(4), 0, 0) }
        chkAlignA = CheckBox(context).apply {
            text = "Once A'ya Hizala"; textSize = 11f; setTextColor(Color.parseColor("#E2E8F0"))
            setOnCheckedChangeListener { _, b -> if (!suppressUi) studio.motion.alignBeforeStart = b }
        }
        chkAutoRec = CheckBox(context).apply {
            text = "Baslarken REC"; textSize = 11f; setTextColor(Color.parseColor("#FCA5A5"))
            setOnCheckedChangeListener { _, b -> if (!suppressUi) studio.motion.autoRecord = b }
        }
        chkRow.addView(chkAlignA, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        chkRow.addView(chkAutoRec, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        card.addView(chkRow)
        return card
    }

    private fun buildMezopanCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("MEZOPAN (F1 <-> F2 NETLIK KAYDIRMA)", "#A78BFA"))

        val fRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        btnPickF1 = context.makeUiButton("F1 Ekrandan Sec", "#1E1B4B", "#6366F1", "#E0E7FF", 11f).apply {
            setOnClickListener { mezoArmTarget = if (mezoArmTarget == 1) null else 1; refresh() }
        }
        val btnFocusF1 = context.makeUiButton("F1'e Cek", "#132033", "#38BDF8", "#7DD3FC", 11f).apply {
            setOnClickListener { studio.pullMezopan(1) }
        }
        btnPickF2 = context.makeUiButton("F2 Ekrandan Sec", "#1E1B4B", "#8B5CF6", "#EDE9FE", 11f).apply {
            setOnClickListener { mezoArmTarget = if (mezoArmTarget == 2) null else 2; refresh() }
        }
        val btnFocusF2 = context.makeUiButton("F2'ye Cek", "#132033", "#F59E0B", "#FDE68A", 11f).apply {
            setOnClickListener { studio.pullMezopan(2) }
        }
        fRow.addView(btnPickF1, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        fRow.addView(btnFocusF1, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f).apply { leftMargin = context.dp(4) })
        fRow.addView(btnPickF2, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(6) })
        fRow.addView(btnFocusF2, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f).apply { leftMargin = context.dp(4) })
        card.addView(fRow)

        val lblRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, context.dp(4), 0, context.dp(4)) }
        f1CoordsLabel = TextView(context).apply { textSize = 10.5f; typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#A5B4FC")) }
        f2CoordsLabel = TextView(context).apply { textSize = 10.5f; typeface = Typeface.MONOSPACE; setTextColor(Color.parseColor("#DDD6FE")) }
        lblRow.addView(f1CoordsLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        lblRow.addView(f2CoordsLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        card.addView(lblRow)

        val syncRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chkMezoSync = CheckBox(context).apply {
            text = "Motion ile F1->F2"; textSize = 11f; setTextColor(Color.parseColor("#E2E8F0"))
            setOnCheckedChangeListener { _, b -> if (!suppressUi) studio.mezoSyncWithMotion = b }
        }
        mezoTrigLabel = TextView(context).apply { textSize = 11f; setTextColor(Color.parseColor("#CBD5E1")) }
        mezoTrigSeek = SeekBar(context).apply {
            max = 80
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) {
                        studio.mezoTriggerPct = 10 + p
                        mezoTrigLabel.text = "Tetik: %${studio.mezoTriggerPct}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        syncRow.addView(chkMezoSync)
        syncRow.addView(mezoTrigLabel, lpWrap(left = 8))
        syncRow.addView(mezoTrigSeek, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(6) })
        card.addView(syncRow)
        return card
    }

    private fun buildReadySetupsCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("HAZIR HAREKET SETUPLARI", "#67E8F9"))
        studio.motion.builtinSetups.forEach { setup ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = context.makeRoundBg("#09111E", "#1E293B", 7, 1)
                val p = context.dp(7)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(5)
                }
            }
            val title = TextView(context).apply {
                text = setup.name
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            }
            val btnLoad = context.makeUiButton("Yukle", "#111C2D", "#334155", "#E2E8F0", 11f, 8, 4).apply {
                setOnClickListener { studio.applyMotionSetup(setup, autoStart = false) }
            }
            val btnRun = context.makeUiButton("Calistir", "#0C4A6E", "#0284C7", "#E0F2FE", 11f, 8, 4).apply {
                setOnClickListener { studio.applyMotionSetup(setup, autoStart = true) }
            }
            row.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btnLoad, lpWrap(left = 6))
            row.addView(btnRun, lpWrap(left = 4))
            card.addView(row)
        }
        return card
    }

    private fun buildPointHeader(
        title: String,
        colorHex: String,
        btnText: String,
        onCapture: () -> Unit,
        extraText: String? = null,
        onExtra: (() -> Unit)? = null
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8), 0, context.dp(3))
        }
        val lbl = TextView(context).apply {
            text = title
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(colorHex))
        }
        row.addView(lbl, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (extraText != null && onExtra != null) {
            row.addView(context.makeUiButton(extraText, "#132033", "#334155", "#CBD5E1", 10.5f, 7, 3).apply {
                setOnClickListener { onExtra() }
            }, lpWrap(right = 4))
        }
        row.addView(context.makeUiButton(btnText, "#0E293D", colorHex, "#F8FAFC", 10.5f, 8, 3).apply {
            setOnClickListener { onCapture() }
        })
        return row
    }

    private fun buildPointInputRow(
        panEt: EditText,
        tiltEt: EditText,
        zoomEt: EditText,
        slideEt: EditText,
        onCommit: () -> Unit
    ): View {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val fields = listOf("Pan°" to panEt, "Tilt°" to tiltEt, "Zoom" to zoomEt, "Ray cm" to slideEt)
        fields.forEachIndexed { idx, (caption, et) ->
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) leftMargin = context.dp(4)
                }
            }
            val cap = TextView(context).apply { text = caption; textSize = 9.5f; setTextColor(Color.parseColor("#64748B")) }
            et.addTextChangedListener(simpleAfter { if (!suppressUi) onCommit() })
            box.addView(cap)
            box.addView(et)
            row.addView(box)
        }
        return row
    }

    private fun wireSurface() {
        surfaceView.onSurfaceReady = { surface ->
            studio.attachSurface(studio.sliderSlotId, surface)
            attachedSlotId = studio.sliderSlotId
        }
    }

    fun reattachSurface() {
        attachedSlotId = studio.sliderSlotId
        studio.attachSurface(attachedSlotId, surfaceView.currentSurface())
    }

    fun capturePreviewBitmap(): Bitmap? = surfaceView.captureThumbnailBitmap()

    fun refresh() {
        suppressUi = true
        try {
            // Update slot names only when changed (avoid Spinner relayout churn)
            var labelsChanged = false
            for (i in 1..4) {
                val c = studio.camera(i)
                val nextLabel = "${c?.name ?: "Cam $i"} (#$i)"
                if (slotLabels[i - 1] != nextLabel) {
                    slotLabels[i - 1] = nextLabel
                    labelsChanged = true
                }
            }
            if (labelsChanged) slotAdapter.notifyDataSetChanged()
            if (slotSpinner.selectedItemPosition != studio.sliderSlotId - 1) {
                slotSpinner.setSelection(studio.sliderSlotId - 1, false)
            }
            if (attachedSlotId != studio.sliderSlotId && visibility == View.VISIBLE) {
                reattachSurface()
            }

            val cam = studio.camera(studio.sliderSlotId)
            if (cam != null && cam.videoWidth > 0 && cam.videoHeight > 0) {
                surfaceView.updateVideoDimensions(cam.videoWidth, cam.videoHeight)
            }
            val online = cam?.online == true
            previewStatusBadge.text = when {
                cam?.streaming == true -> "CANLI"
                online -> "HAZIR"
                else -> "CEVRIMDISI"
            }
            previewStatusBadge.setTextColor(Color.parseColor(if (cam?.streaming == true) "#4ADE80" else if (online) "#38BDF8" else "#64748B"))
            previewAngleBadge.text = String.format("PAN %.1f° · TILT %.1f° · %.1fx", cam?.pan ?: 0.0, cam?.tilt ?: 0.0, cam?.zoom ?: 1.0)
            context.stylePillButton(
                camRecBtn,
                if (cam?.recording == true) "#DC2626" else "#3B0D16",
                if (cam?.recording == true) "#FCA5A5" else "#7F1D1D",
                if (cam?.recording == true) "#FFFFFF" else "#FCA5A5"
            )
            camRecBtn.text = if (cam?.recording == true) "REC ON" else "REC"

            val z = cam?.zoom ?: 1.0
            zoomLabel.text = String.format("Zoom: %.2fx", z)
            zoomSeek.progress = ((z - 1.0) * 100.0).roundToInt().coerceIn(0, 200)
            val zoomPresets = listOf(1.0, 2.0, 3.0)
            zoomBtns.forEachIndexed { idx, btn ->
                val active = kotlin.math.abs(z - zoomPresets[idx]) < 0.12
                context.stylePillButton(btn, if (active) "#B45309" else "#132033", if (active) "#FACC15" else "#334155")
            }

            // Motion state
            val m = studio.motion
            val running = m.phase != "idle"
            val phaseTr = when (m.phase) {
                "aligning_a" -> "A'ya Hizalaniyor..."
                "running_ab" -> "A -> B Hareket Halinde"
                "running_ba" -> "B -> A Donuyor"
                else -> "Hazir"
            }
            phaseLabel.text = String.format("%s · %d%% (%.1f / %.1fs)", phaseTr, (m.progress * 100).roundToInt(), m.elapsedSec, m.durationSec)
            motionProgress.progress = (m.progress * 100).roundToInt().coerceIn(0, 100)
            btnStartMotion.isEnabled = !running
            btnStopMotion.isEnabled = running

            syncEt(inAPan, String.format("%.1f", m.pointA.pan))
            syncEt(inATilt, String.format("%.1f", m.pointA.tilt))
            syncEt(inAZoom, String.format("%.1f", m.pointA.zoom))
            syncEt(inASlide, String.format("%.1f", m.pointA.slideCm))
            syncEt(inBPan, String.format("%.1f", m.pointB.pan))
            syncEt(inBTilt, String.format("%.1f", m.pointB.tilt))
            syncEt(inBZoom, String.format("%.1f", m.pointB.zoom))
            syncEt(inBSlide, String.format("%.1f", m.pointB.slideCm))
            syncEt(inDurSec, String.format("%.1f", m.durationSec))

            val eIdx = easingKeys.indexOf(m.easing).coerceAtLeast(0)
            if (easingSpinner.selectedItemPosition != eIdx) easingSpinner.setSelection(eIdx, false)
            val lIdx = loopKeys.indexOf(m.loopMode).coerceAtLeast(0)
            if (loopSpinner.selectedItemPosition != lIdx) loopSpinner.setSelection(lIdx, false)
            chkAlignA.isChecked = m.alignBeforeStart
            chkAutoRec.isChecked = m.autoRecord

            // Slider BLE state
            val sb = studio.sliderBle.state
            bleStatusLabel.text = when {
                sb.error != null -> "Hata: ${sb.error}"
                sb.connecting -> "Edelkrone baglaniyor..."
                sb.connected -> "${sb.name} (${sb.firmware ?: "v?"}) • Pil %${sb.battery}${if (sb.moving) " • HAREKET" else ""}"
                else -> "Bagli Degil (${sb.scanned.size} bulundu)"
            }
            bleStatusLabel.setTextColor(Color.parseColor(when {
                sb.error != null -> "#FCA5A5"
                sb.connected -> "#4ADE80"
                else -> "#94A3B8"
            }))
            railPosLabel.text = String.format("Ray Konumu: %.1f / %.0f cm", sb.slideCm, sb.railLengthCm)
            if (!railSeek.isPressed) {
                railSeek.max = (sb.railLengthCm * 10).roundToInt().coerceAtLeast(10)
                railSeek.progress = (sb.slideCm * 10).roundToInt().coerceIn(0, railSeek.max)
            }
            speedLabel.text = "Jog Hizi: ${sb.speedPct}%"
            if (!speedSeek.isPressed) speedSeek.progress = (sb.speedPct - 10).coerceIn(0, 90)
            chkSliderSync.isChecked = sb.syncWithMotion

            // Mezopan
            f1CoordsLabel.text = String.format("F1: (%d%%, %d%%)", (studio.mezoF1.first * 100).roundToInt(), (studio.mezoF1.second * 100).roundToInt())
            f2CoordsLabel.text = String.format("F2: (%d%%, %d%%)", (studio.mezoF2.first * 100).roundToInt(), (studio.mezoF2.second * 100).roundToInt())
            context.stylePillButton(btnPickF1, if (mezoArmTarget == 1) "#D97706" else "#1E1B4B", if (mezoArmTarget == 1) "#FCD34D" else "#6366F1")
            btnPickF1.text = if (mezoArmTarget == 1) "Ekrana Dokunun -> F1" else "F1 Ekrandan Sec"
            context.stylePillButton(btnPickF2, if (mezoArmTarget == 2) "#D97706" else "#1E1B4B", if (mezoArmTarget == 2) "#FCD34D" else "#8B5CF6")
            btnPickF2.text = if (mezoArmTarget == 2) "Ekrana Dokunun -> F2" else "F2 Ekrandan Sec"
            chkMezoSync.isChecked = studio.mezoSyncWithMotion
            mezoTrigLabel.text = "Tetik: %${studio.mezoTriggerPct}"
            if (!mezoTrigSeek.isPressed) mezoTrigSeek.progress = (studio.mezoTriggerPct - 10).coerceIn(0, 80)
        } finally {
            suppressUi = false
        }
    }

    private fun syncEt(et: EditText, textVal: String) {
        if (!et.hasFocus() && et.text.toString() != textVal) {
            et.setText(textVal)
        }
    }

    private fun lpWrap(left: Int = 0, right: Int = 0) =
        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.dp(left)
            rightMargin = context.dp(right)
        }

    private fun spaceV(hDp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.dp(hDp))
    }

    private fun simpleAfter(block: () -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { block() }
    }
}
