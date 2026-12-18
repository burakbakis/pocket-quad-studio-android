package com.pocketquad.studio.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.protocol.SetupCodec
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.studio.SetupProfile
import com.pocketquad.studio.video.H264SurfaceView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Screen 3: Complete Single/Sync Camera Control, Cam 2 Speaker A/B/C/D list,
 * Presets, and 0x02 Setup Studio.
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class CameraControlView(
    context: Context,
    private val studio: CameraStudioModel
) : ScrollView(context) {

    private var suppressUi = false
    private var attachedSlotId = studio.selectedCameraId

    private val surfaceView = H264SurfaceView(context)
    private lateinit var slotBtns: List<Button>
    private lateinit var btnAllSync: Button
    private lateinit var btnRename: Button
    private lateinit var btnRefreshTelem: Button
    private lateinit var btnSliderPin: Button
    private lateinit var btnRec: Button
    private lateinit var btnTabRec: Button
    private lateinit var btnAudio: Button
    private lateinit var previewTitle: TextView
    private lateinit var previewHud: TextView

    private lateinit var joyReadout: TextView
    private lateinit var zoomReadout: TextView
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomBtns: List<Button>
    private lateinit var btnAfc: Button
    private lateinit var btnAfs: Button
    private lateinit var btnTapArm: Button
    private lateinit var btnTrack: Button
    private lateinit var trackModeSpinner: Spinner

    private data class SpeakerRowRefs(
        val thumb: ImageView,
        val info: TextView,
        val btnGo: Button,
        var cachedStamp: String = ""
    )
    private val speakerRows = mutableMapOf<String, SpeakerRowRefs>()

    private lateinit var presetsContainer: LinearLayout
    private lateinit var profilesContainer: LinearLayout
    private var renderedPresetsHash = 0
    private var renderedProfilesHash = 0

    // Setup Studio controls
    private lateinit var modeSpinner: Spinner
    private lateinit var resSpinner: Spinner
    private lateinit var fpsSpinner: Spinner
    private lateinit var colorSpinner: Spinner
    private lateinit var btnExpAuto: Button
    private lateinit var btnExpManual: Button
    private lateinit var autoExpGroup: LinearLayout
    private lateinit var manualExpGroup: LinearLayout
    private lateinit var shutterSpinner: Spinner
    private lateinit var manualIsoSpinner: Spinner
    private lateinit var isoMaxSpinner: Spinner
    private lateinit var evSpinner: Spinner
    private lateinit var btnWbAuto: Button
    private lateinit var btnWbCustom: Button
    private lateinit var kelvinLabel: TextView
    private lateinit var kelvinSeek: SeekBar
    private lateinit var btnAudioStereo: Button
    private lateinit var btnAudioMono: Button

    private val fpsOptions = listOf(24, 25, 30, 48, 50, 60, 120)
    private val manualIsoKeys = SetupCodec.ISO_CODES.keys.toList()
    private val isoMaxValues = SetupCodec.ISO_MAX_CODES.keys.toList()
    private val evLabels = SetupCodec.EV_STEPS.map { it.first }
    private val trackModes = listOf(
        DumlCodec.FocusTrackMode.DEFAULT,
        DumlCodec.FocusTrackMode.SHOWCASE,
        DumlCodec.FocusTrackMode.PRIORITY
    )

    init {
        setBackgroundColor(Color.parseColor("#060A11"))
        isFillViewport = true

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = context.dp(8)
            setPadding(p, p, p, p)
        }

        // Top slot bar
        outer.addView(buildSlotSelectorRow())
        outer.addView(spaceV(8))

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

        leftCol.addView(buildPreviewCard())
        leftCol.addView(spaceV(8))
        leftCol.addView(buildPtzAndFocusCard())
        leftCol.addView(spaceV(8))
        leftCol.addView(buildSpeakerPresetsCard())

        rightCol.addView(buildSetupStudioCard())
        rightCol.addView(spaceV(8))
        rightCol.addView(buildSavedPresetsCard())

        columns.addView(leftCol)
        columns.addView(rightCol)
        outer.addView(columns)
        addView(outer)

        surfaceView.onSurfaceReady = { surface ->
            studio.attachSurface(studio.selectedCameraId, surface)
            attachedSlotId = studio.selectedCameraId
        }
        refresh()
    }

    private fun buildSlotSelectorRow(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        slotBtns = (1..4).map { id ->
            context.makeUiButton("Cam $id", "#0F172A", "#1E293B", "#94A3B8", 11.5f).apply {
                setOnClickListener {
                    studio.selectedCameraId = id
                    studio.syncAllControl = false
                    reattachSurface()
                    studio.onStateChanged?.invoke()
                }
            }
        }
        slotBtns.forEachIndexed { idx, b ->
            bar.addView(b, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = context.dp(4)
            })
        }
        btnAllSync = context.makeUiButton("ALL SYNC", "#131D2E", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener {
                studio.syncAllControl = !studio.syncAllControl
                studio.onStateChanged?.invoke()
            }
        }
        bar.addView(btnAllSync, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.dp(6)
        })
        return bar
    }

    private fun buildPreviewCard(): View {
        val card = context.makeSectionCard()

        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, context.dp(6))
        }
        previewTitle = TextView(context).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        btnRename = context.makeUiButton("Ad", "#132033", "#263852", "#E2E8F0", 11f, 7, 4).apply {
            setOnClickListener { showRenameCameraDialog(context, studio, studio.selectedCameraId) }
        }
        btnRefreshTelem = context.makeUiButton("Oku", "#132033", "#263852", "#67E8F9", 11f, 7, 4).apply {
            setOnClickListener { studio.refreshCameraTelemetry(studio.selectedCameraId) }
        }
        btnSliderPin = context.makeUiButton("Slider", "#1E1B4B", "#4F46E5", "#C7D2FE", 11f, 7, 4).apply {
            setOnClickListener { studio.setSliderSlot(studio.selectedCameraId) }
        }
        hdr.addView(previewTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(btnRename, lpWrap(left = 4))
        hdr.addView(btnRefreshTelem, lpWrap(left = 4))
        hdr.addView(btnSliderPin, lpWrap(left = 4))
        card.addView(hdr)

        val frame = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.dp(205))
        }
        frame.addView(surfaceView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        previewHud = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#22D3EE"))
            background = context.makeRoundBg("#09111E", "#1E293B", 5, 1)
            setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
        }
        frame.addView(previewHud, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = context.dp(6)
            bottomMargin = context.dp(6)
        })

        surfaceView.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                val nx = (ev.x / v.width.toFloat()).toDouble().coerceIn(0.05, 0.95)
                val ny = (ev.y / v.height.toFloat()).toDouble().coerceIn(0.05, 0.95)
                val cam = studio.selectedCamera
                if (studio.tapFocusArmed) {
                    studio.tapFocus(cam.id, nx, ny)
                    studio.tapFocusArmed = false
                    refresh()
                } else {
                    studio.toggleActiveTrack(cam.id, DumlCodec.TrackingBox(nx, ny, 0.22, 0.30))
                }
            }
            true
        }
        card.addView(frame)

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(6), 0, 0)
        }
        btnRec = context.makeUiButton("REC", "#3B0D16", "#7F1D1D", "#FCA5A5", 11f).apply {
            setOnClickListener { studio.toggleRecord(studio.selectedCameraId) }
        }
        btnTabRec = context.makeUiButton("TAB ISO", "#0F172A", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener { studio.toggleTabletRecord(studio.selectedCameraId) }
        }
        btnAudio = context.makeUiButton("Ses", "#0F172A", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener { studio.toggleAudioMonitor(studio.selectedCameraId) }
        }
        actionRow.addView(btnRec, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(btnTabRec, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(5) })
        actionRow.addView(btnAudio, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(5) })
        card.addView(actionRow)
        return card
    }

    private fun buildPtzAndFocusCard(): View {
        val card = context.makeSectionCard()
        val hdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val t = context.makeSectionTitle("GIMBAL JOYSTICK, ZOOM & AF/TRACK", "#38BDF8")
        joyReadout = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#22D3EE"))
        }
        hdr.addView(t, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(joyReadout)
        card.addView(hdr)

        val split = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val joystick = JoystickPadAndroidView(context) { px, py -> studio.setJoystick(px, py) }
        split.addView(joystick, LinearLayout.LayoutParams(context.dp(146), context.dp(146)))

        val right = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(10) }
        }
        val gimbalBtns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCenter = context.makeUiButton("Merkezle", "#111C2D", "#273549", "#E2E8F0", 11f).apply {
            setOnClickListener { studio.recenter() }
        }
        val btnFlip = context.makeUiButton("180° Cevir", "#111C2D", "#273549", "#E2E8F0", 11f).apply {
            setOnClickListener { studio.flip180() }
        }
        gimbalBtns.addView(btnCenter, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        gimbalBtns.addView(btnFlip, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(5) })
        right.addView(gimbalBtns)

        zoomReadout = TextView(context).apply {
            text = "Zoom: 1.0x"
            textSize = 11f
            setTextColor(Color.parseColor("#FDE047"))
            setPadding(0, context.dp(8), 0, context.dp(2))
        }
        right.addView(zoomReadout)

        val zRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        zoomBtns = listOf(1.0, 2.0, 3.0).map { zv ->
            context.makeUiButton("${zv.toInt()}x", "#132033", "#334155", "#F8FAFC", 11f).apply {
                setOnClickListener { studio.setZoom(zv, immediate = true) }
            }
        }
        zoomBtns.forEachIndexed { idx, b ->
            zRow.addView(b, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = context.dp(4)
            })
        }
        right.addView(zRow)

        zoomSeek = SeekBar(context).apply {
            max = 200
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) studio.setZoom(1.0 + p / 100.0, immediate = false)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    studio.setZoom(1.0 + (sb?.progress ?: 0) / 100.0, immediate = true)
                }
            })
        }
        right.addView(zoomSeek)

        val afRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(6), 0, 0)
        }
        btnAfc = context.makeUiButton("AF-C", "#0E293D", "#38BDF8", "#7DD3FC", 10.5f).apply {
            setOnClickListener { studio.setFocusMode(DumlCodec.FocusMode.CONTINUOUS) }
        }
        btnAfs = context.makeUiButton("AF-S", "#111C2D", "#334155", "#CBD5E1", 10.5f).apply {
            setOnClickListener { studio.setFocusMode(DumlCodec.FocusMode.SINGLE) }
        }
        btnTapArm = context.makeUiButton("Hedef AF", "#111C2D", "#334155", "#CBD5E1", 10.5f).apply {
            setOnClickListener {
                studio.tapFocusArmed = !studio.tapFocusArmed
                refresh()
            }
        }
        btnTrack = context.makeUiButton("Track", "#111C2D", "#334155", "#CBD5E1", 10.5f).apply {
            setOnClickListener { studio.toggleActiveTrack(studio.selectedCameraId) }
        }
        afRow.addView(btnAfc, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f))
        afRow.addView(btnAfs, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f).apply { leftMargin = context.dp(4) })
        afRow.addView(btnTapArm, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(4) })
        afRow.addView(btnTrack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f).apply { leftMargin = context.dp(4) })
        right.addView(afRow)

        trackModeSpinner = Spinner(context).apply {
            adapter = context.makeUiSpinnerAdapter(listOf("Takip Modu: Varsayilan", "Takip Modu: Urun (Showcase)", "Takip Modu: Insan (Priority)"))
            background = context.makeRoundBg("#0A1220", "#25344A", 6, 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (!suppressUi) studio.setAfTrackMode(trackModes.getOrElse(pos) { DumlCodec.FocusTrackMode.DEFAULT })
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        right.addView(trackModeSpinner, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6)
        })

        split.addView(right)
        card.addView(split)
        return card
    }

    private fun buildSpeakerPresetsCard(): View {
        val card = context.makeSectionCard()
        card.addView(context.makeSectionTitle("CAM 2 KONUSMACI KONUMLARI (A / B / C / D + THUMBNAIL)", "#F59E0B"))

        val keys = listOf("A", "B", "C", "D")
        keys.forEach { key ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = context.makeRoundBg("#09111E", "#1E293B", 7, 1)
                val p = context.dp(6)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(5)
                }
            }
            val thumb = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#0F172A"))
                layoutParams = LinearLayout.LayoutParams(context.dp(68), context.dp(40))
            }
            val info = TextView(context).apply {
                textSize = 11.5f
                setTextColor(Color.WHITE)
                setPadding(context.dp(8), 0, context.dp(6), 0)
            }
            val btnGo = context.makeUiButton("Git", "#0E293D", "#38BDF8", "#7DD3FC", 11f, 10, 5).apply {
                setOnClickListener { studio.recallSpeakerPreset(key) }
            }
            val btnSet = context.makeUiButton("Set", "#3F2307", "#D97706", "#FDE68A", 11f, 10, 5).apply {
                setOnClickListener { studio.setSpeakerPreset(key) }
            }
            row.addView(thumb)
            row.addView(info, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btnGo)
            row.addView(btnSet, lpWrap(left = 4))
            speakerRows[key] = SpeakerRowRefs(thumb, info, btnGo)
            card.addView(row)
        }
        return card
    }

    private fun buildSetupStudioCard(): View {
        val card = context.makeSectionCard()
        val hdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hdr.addView(context.makeSectionTitle("SETUP STUDIO (0x02 DONANIM AYARLARI)", "#A78BFA"), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(context.makeUiButton("+ Profil", "#1E1B4B", "#6366F1", "#E0E7FF", 10.5f, 8, 3).apply {
            setOnClickListener { showSaveSetupProfileDialog() }
        })
        card.addView(hdr)

        // Saved setup profiles strip
        val profScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, context.dp(8))
        }
        profilesContainer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        profScroll.addView(profilesContainer)
        card.addView(profScroll)

        // Shooting Mode (02/E1) & Color Profile (02/42)
        modeSpinner = makeBoundSpinner(SetupCodec.SHOOTING_MODES.map { it.label }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "shootingMode", SetupCodec.SHOOTING_MODES[pos].id)
        }
        colorSpinner = makeBoundSpinner(SetupCodec.COLOR_PROFILES.map { it.label }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "colorProfile", SetupCodec.COLOR_PROFILES[pos].id)
        }
        card.addView(makeTwoFieldRow("Cekim Modu (02/E1)", modeSpinner, "Renk Profili (02/42)", colorSpinner))

        // Resolution & FPS (02/18)
        resSpinner = makeBoundSpinner(SetupCodec.RESOLUTIONS.map { it.label }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "resolutionKey", SetupCodec.RESOLUTIONS[pos].id)
        }
        fpsSpinner = makeBoundSpinner(fpsOptions.map { "${it}p" }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "fps", fpsOptions[pos])
        }
        card.addView(makeTwoFieldRow("Cozunurluk (02/18)", resSpinner, "Kare Hizi (FPS)", fpsSpinner))

        // Exposure Mode (02/1E)
        card.addView(fieldCap("Pozlama Modu (02/1E)"))
        val expRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        btnExpAuto = context.makeUiButton("Otomatik", "#0E293D", "#38BDF8", "#F8FAFC", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "exposureMode", "auto") }
        }
        btnExpManual = context.makeUiButton("Manuel (M)", "#111C2D", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "exposureMode", "manual") }
        }
        expRow.addView(btnExpAuto, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        expRow.addView(btnExpManual, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(6) })
        card.addView(expRow)

        autoExpGroup = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        isoMaxSpinner = makeBoundSpinner(isoMaxValues.map { "Max ISO $it" }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "isoMax", isoMaxValues[pos])
        }
        evSpinner = makeBoundSpinner(evLabels.map { "EV $it" }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "evLabel", evLabels[pos])
        }
        autoExpGroup.addView(makeTwoFieldRow("ISO Ust Sinir (02/8E)", isoMaxSpinner, "Pozlama Telafisi (02/2E)", evSpinner))
        card.addView(autoExpGroup)

        manualExpGroup = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        shutterSpinner = makeBoundSpinner(SetupCodec.SHUTTER_DENOMS.map { "1/$it sn" }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "shutterDenom", SetupCodec.SHUTTER_DENOMS[pos])
        }
        manualIsoSpinner = makeBoundSpinner(manualIsoKeys.map { if (it == "auto") "Auto" else "ISO $it" }) { pos ->
            studio.updateCameraSetting(studio.selectedCameraId, "manualIso", manualIsoKeys[pos])
        }
        manualExpGroup.addView(makeTwoFieldRow("Enstantane (02/28)", shutterSpinner, "Manuel ISO (02/2A)", manualIsoSpinner))
        card.addView(manualExpGroup)

        // White Balance (02/2C)
        card.addView(fieldCap("Beyaz Ayari (02/2C)"))
        val wbRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        btnWbAuto = context.makeUiButton("AWB Otomatik", "#0E293D", "#38BDF8", "#F8FAFC", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "wbMode", "auto") }
        }
        btnWbCustom = context.makeUiButton("Manuel Kelvin", "#111C2D", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "wbMode", "custom") }
        }
        wbRow.addView(btnWbAuto, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        wbRow.addView(btnWbCustom, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(6) })
        card.addView(wbRow)

        kelvinLabel = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#FDE68A"))
            setPadding(0, context.dp(4), 0, 0)
        }
        kelvinSeek = SeekBar(context).apply {
            max = 80 // 2000..10000 in 100K steps
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !suppressUi) {
                        val k = 2000 + p * 100
                        kelvinLabel.text = "Kelvin: ${k}K"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val k = 2000 + (sb?.progress ?: 36) * 100
                    studio.updateCameraSetting(studio.selectedCameraId, "wbKelvin", k)
                }
            })
        }
        card.addView(kelvinLabel)
        card.addView(kelvinSeek)

        // Audio Channel (02/8E)
        card.addView(fieldCap("Kamera Ses Kanali (02/8E)"))
        val audRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        btnAudioStereo = context.makeUiButton("Stereo (L+R)", "#0E293D", "#38BDF8", "#F8FAFC", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "audioChannel", "stereo") }
        }
        btnAudioMono = context.makeUiButton("Mono", "#111C2D", "#334155", "#CBD5E1", 11f).apply {
            setOnClickListener { studio.updateCameraSetting(studio.selectedCameraId, "audioChannel", "mono") }
        }
        audRow.addView(btnAudioStereo, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        audRow.addView(btnAudioMono, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(6) })
        card.addView(audRow)
        return card
    }

    private fun buildSavedPresetsCard(): View {
        val card = context.makeSectionCard()
        val hdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hdr.addView(context.makeSectionTitle("KAYITLI POZISYONLAR", "#67E8F9"), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(context.makeUiButton("+ Kaydet", "#0C4A6E", "#0284C7", "#E0F2FE", 10.5f, 8, 3).apply {
            setOnClickListener { showSavePresetDialog() }
        })
        card.addView(hdr)
        presetsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(presetsContainer)
        return card
    }

    private fun makeBoundSpinner(labels: List<String>, onSelect: (Int) -> Unit): Spinner = Spinner(context).apply {
        adapter = context.makeUiSpinnerAdapter(labels)
        background = context.makeRoundBg("#0A1220", "#25344A", 6, 1)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!suppressUi) onSelect(pos)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun makeTwoFieldRow(lCap: String, leftView: View, rCap: String, rightView: View): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(4), 0, context.dp(2))
        }
        val lBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = context.dp(4) }
        }
        lBox.addView(fieldCap(lCap))
        lBox.addView(leftView)

        val rBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(4) }
        }
        rBox.addView(fieldCap(rCap))
        rBox.addView(rightView)

        row.addView(lBox)
        row.addView(rBox)
        return row
    }

    private fun fieldCap(textVal: String): TextView = TextView(context).apply {
        text = textVal
        textSize = 10f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, context.dp(4), 0, context.dp(2))
    }

    private fun showSavePresetDialog() {
        val input = EditText(context).apply {
            hint = "Pozisyon adi (orn: Konuk Yakin)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#111C2D"))
            val p = context.dp(10)
            setPadding(p, p, p, p)
        }
        AlertDialog.Builder(context)
            .setTitle("Gimbal Pozisyonunu Kaydet")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                val nm = input.text.toString().trim()
                if (nm.isNotEmpty()) studio.saveCurrentPreset(nm)
            }
            .setNegativeButton("Iptal", null)
            .show()
    }

    private fun showSaveSetupProfileDialog() {
        val input = EditText(context).apply {
            hint = "Setup profil adi (orn: Stüdyo D-Log)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#111C2D"))
            val p = context.dp(10)
            setPadding(p, p, p, p)
        }
        AlertDialog.Builder(context)
            .setTitle("Setup Profili Kaydet")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                val nm = input.text.toString().trim()
                if (nm.isNotEmpty()) studio.saveCustomSetupProfile(nm)
            }
            .setNegativeButton("Iptal", null)
            .show()
    }

    fun reattachSurface() {
        attachedSlotId = studio.selectedCameraId
        studio.attachSurface(attachedSlotId, surfaceView.currentSurface())
    }

    fun capturePreviewBitmap(): Bitmap? = surfaceView.captureThumbnailBitmap()

    fun refresh() {
        suppressUi = true
        try {
            // Slot selector buttons
            for (i in 1..4) {
                val c = studio.camera(i)
                val b = slotBtns[i - 1]
                b.text = c?.name ?: "Cam $i"
                val sel = !studio.syncAllControl && studio.selectedCameraId == i
                context.stylePillButton(
                    b,
                    fillHex = when {
                        sel -> "#0E7490"
                        c?.online == true -> "#111C2D"
                        else -> "#0A101B"
                    },
                    strokeHex = when {
                        sel -> "#22D3EE"
                        c?.online == true -> "#334155"
                        else -> "#1E293B"
                    },
                    textHex = if (sel) "#FFFFFF" else if (c?.online == true) "#E2E8F0" else "#64748B"
                )
            }
            context.stylePillButton(
                btnAllSync,
                if (studio.syncAllControl) "#B45309" else "#131D2E",
                if (studio.syncAllControl) "#FACC15" else "#334155",
                if (studio.syncAllControl) "#FFFFFF" else "#CBD5E1"
            )

            if (attachedSlotId != studio.selectedCameraId && visibility == View.VISIBLE) {
                reattachSurface()
            }

            val cam = studio.selectedCamera
            if (cam.videoWidth > 0 && cam.videoHeight > 0) {
                surfaceView.updateVideoDimensions(cam.videoWidth, cam.videoHeight)
            }
            val isSliderPinned = cam.id == studio.sliderSlotId
            previewTitle.text = "${cam.name} (#${cam.id}) • ${cam.model}${if (cam.streaming) " • CANLI" else if (cam.online) " • HAZIR" else " • CEVRIMDISI"}"
            previewHud.text = String.format("PAN %.1f° · TILT %.1f° · %.1fx · PIL %%%d", cam.pan, cam.tilt, cam.zoom, cam.battery)
            context.stylePillButton(
                btnSliderPin,
                if (isSliderPinned) "#3730A3" else "#131D2E",
                if (isSliderPinned) "#818CF8" else "#334155",
                if (isSliderPinned) "#FFFFFF" else "#94A3B8"
            )
            btnSliderPin.text = if (isSliderPinned) "SLIDER ES" else "Slider Yap"

            context.stylePillButton(btnRec, if (cam.recording) "#DC2626" else "#3B0D16", if (cam.recording) "#FCA5A5" else "#7F1D1D")
            btnRec.text = if (cam.recording) "REC (${cam.recSeconds}s)" else "REC"
            context.stylePillButton(btnTabRec, if (cam.tabletRecording) "#991B1B" else "#0F172A", if (cam.tabletRecording) "#F87171" else "#334155")
            btnTabRec.text = if (cam.tabletRecording) "TAB KAYIT" else "TAB ISO"
            context.stylePillButton(btnAudio, if (cam.audioMonitored) "#065F46" else "#0F172A", if (cam.audioMonitored) "#34D399" else "#334155")
            btnAudio.text = if (cam.audioMonitored) "SES ACIK" else "SES KAPALI"

            joyReadout.text = String.format("PAN %.1f° • TILT %.1f°", cam.pan, cam.tilt)
            zoomReadout.text = String.format("Zoom: %.2fx", cam.zoom)
            zoomSeek.progress = ((cam.zoom - 1.0) * 100.0).roundToInt().coerceIn(0, 200)
            listOf(1.0, 2.0, 3.0).forEachIndexed { idx, zv ->
                val act = abs(cam.zoom - zv) < 0.12
                context.stylePillButton(zoomBtns[idx], if (act) "#B45309" else "#132033", if (act) "#FACC15" else "#334155")
            }

            val afC = cam.focusMode == DumlCodec.FocusMode.CONTINUOUS
            context.stylePillButton(btnAfc, if (afC) "#0E293D" else "#111C2D", if (afC) "#38BDF8" else "#334155")
            context.stylePillButton(btnAfs, if (!afC) "#0E293D" else "#111C2D", if (!afC) "#38BDF8" else "#334155")
            context.stylePillButton(btnTapArm, if (studio.tapFocusArmed) "#D97706" else "#111C2D", if (studio.tapFocusArmed) "#FDE047" else "#334155")
            context.stylePillButton(btnTrack, if (cam.activeTrack) "#065F46" else "#111C2D", if (cam.activeTrack) "#22C55E" else "#334155")
            btnTrack.text = if (cam.activeTrack) "Track ON" else "Track"
            val tmIdx = trackModes.indexOf(cam.afTrackMode).coerceAtLeast(0)
            if (trackModeSpinner.selectedItemPosition != tmIdx) trackModeSpinner.setSelection(tmIdx, false)

            // Cam 2 Speaker A/B/C/D list
            for ((key, refs) in speakerRows) {
                val p = studio.speakerPresets[key]
                val active = studio.activeSpeakerPreset == key
                refs.info.text = if (p != null && p.saved) {
                    String.format("%s: %.1f° / %.1f° / %.1fx", key, p.pan, p.tilt, p.zoom)
                } else {
                    "$key: Kayitli Degil"
                }
                context.stylePillButton(
                    refs.btnGo,
                    if (active) "#0284C7" else "#0E293D",
                    if (active) "#7DD3FC" else "#38BDF8"
                )
                val path = p?.thumbnailPath
                val stamp = if (path != null) "$path@${java.io.File(path).lastModified()}" else ""
                if (stamp != refs.cachedStamp) {
                    refs.cachedStamp = stamp
                    val bmp = p?.loadBitmap()
                    if (bmp != null) refs.thumb.setImageBitmap(bmp) else refs.thumb.setImageDrawable(null)
                }
            }

            // Setup Profiles rebuild only when count/ids change
            val profHash = studio.setupProfiles.map { it.id }.hashCode()
            if (profHash != renderedProfilesHash) {
                renderedProfilesHash = profHash
                rebuildSetupProfiles(studio.setupProfiles)
            }

            // Saved Presets rebuild only when list changes
            val preHash = studio.presets.hashCode()
            if (preHash != renderedPresetsHash) {
                renderedPresetsHash = preHash
                rebuildSavedPresets()
            }

            // Setup Studio values
            val s = cam.settings
            setSpin(modeSpinner, SetupCodec.SHOOTING_MODES.indexOfFirst { it.id == s.shootingMode }.coerceAtLeast(0))
            setSpin(resSpinner, SetupCodec.RESOLUTIONS.indexOfFirst { it.id == s.resolutionKey }.coerceAtLeast(0))
            setSpin(fpsSpinner, fpsOptions.indexOf(s.fps).coerceAtLeast(1))
            setSpin(colorSpinner, SetupCodec.COLOR_PROFILES.indexOfFirst { it.id == s.colorProfile }.coerceAtLeast(0))

            val isManual = s.exposureMode == "manual"
            context.stylePillButton(btnExpAuto, if (!isManual) "#0E293D" else "#111C2D", if (!isManual) "#38BDF8" else "#334155")
            context.stylePillButton(btnExpManual, if (isManual) "#0E293D" else "#111C2D", if (isManual) "#38BDF8" else "#334155")
            autoExpGroup.visibility = if (isManual) View.GONE else View.VISIBLE
            manualExpGroup.visibility = if (isManual) View.VISIBLE else View.GONE

            setSpin(shutterSpinner, SetupCodec.SHUTTER_DENOMS.indexOf(s.shutterDenom).coerceAtLeast(0))
            setSpin(manualIsoSpinner, manualIsoKeys.indexOf(s.manualIso).coerceAtLeast(0))
            setSpin(isoMaxSpinner, isoMaxValues.indexOf(s.isoMax).coerceAtLeast(0))
            setSpin(evSpinner, evLabels.indexOf(s.evLabel).coerceAtLeast(9))

            val isCustomWb = s.wbMode == "custom"
            context.stylePillButton(btnWbAuto, if (!isCustomWb) "#0E293D" else "#111C2D", if (!isCustomWb) "#38BDF8" else "#334155")
            context.stylePillButton(btnWbCustom, if (isCustomWb) "#0E293D" else "#111C2D", if (isCustomWb) "#38BDF8" else "#334155")
            kelvinLabel.text = "Kelvin: ${s.wbKelvin}K"
            if (!kelvinSeek.isPressed) kelvinSeek.progress = ((s.wbKelvin - 2000) / 100).coerceIn(0, 80)

            val isStereo = s.audioChannel == "stereo"
            context.stylePillButton(btnAudioStereo, if (isStereo) "#0E293D" else "#111C2D", if (isStereo) "#38BDF8" else "#334155")
            context.stylePillButton(btnAudioMono, if (!isStereo) "#0E293D" else "#111C2D", if (!isStereo) "#38BDF8" else "#334155")
        } finally {
            suppressUi = false
        }
    }

    private fun setSpin(sp: Spinner, pos: Int) {
        if (sp.selectedItemPosition != pos) sp.setSelection(pos, false)
    }

    private fun rebuildSetupProfiles(profiles: List<SetupProfile>) {
        profilesContainer.removeAllViews()
        profiles.forEach { prof ->
            val btn = context.makeUiButton(prof.name, "#131D2E", "#4F46E5", "#E0E7FF", 11f, 10, 5).apply {
                setOnClickListener {
                    val target = if (studio.syncAllControl) null else studio.selectedCameraId
                    studio.applySetupProfile(target, prof)
                }
            }
            profilesContainer.addView(btn, lpWrap(right = 6))
        }
    }

    private fun rebuildSavedPresets() {
        presetsContainer.removeAllViews()
        studio.presets.forEach { p ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = context.makeRoundBg("#09111E", "#1E293B", 7, 1)
                val pad = context.dp(6)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(4)
                }
            }
            val label = TextView(context).apply {
                text = String.format("%s (%.0f° / %.0f° / %.1fx)", p.name, p.pan, p.tilt, p.zoom)
                textSize = 11.5f
                setTextColor(Color.WHITE)
            }
            val goBtn = context.makeUiButton("Git", "#0E293D", "#0284C7", "#7DD3FC", 10.5f, 10, 4).apply {
                setOnClickListener { studio.recallPreset(p) }
            }
            row.addView(label, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(goBtn)
            presetsContainer.addView(row)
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
}
