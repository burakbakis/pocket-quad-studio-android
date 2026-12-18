package com.pocketquad.studio.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.video.H264SurfaceView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Custom vertical bar gauge used symmetrically for Left Battery % and Right Audio VU meter.
 */
class VerticalBarGauge(context: Context, private val isVu: Boolean) : View(context) {
    var level: Float = if (isVu) 0f else 1f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    var peak: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    var labelText: String = if (isVu) "-∞" else "100%"
        set(value) { field = value; invalidate() }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 5, 9, 15) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(190, 51, 65, 85)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1320") }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 9f * context.resources.displayMetrics.density
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 4f || h < 12f) return
        val d = resources.displayMetrics.density
        val r = 6f * d
        canvas.drawRoundRect(0f, 0f, w, h, r, r, bgPaint)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, borderPaint)

        val pad = 4f * d
        val txtH = 11f * d
        val barL = (w - 9f * d) / 2f
        val barR = barL + 9f * d
        val barT = pad
        val barB = max(barT + 10f, h - txtH - pad)

        canvas.drawRoundRect(barL, barT, barR, barB, 2f * d, 2f * d, trackPaint)

        val fillH = (barB - barT) * level
        if (fillH > 0.5f) {
            fillPaint.color = if (isVu) {
                when {
                    level > 0.85f -> Color.parseColor("#EF4444")
                    level > 0.65f -> Color.parseColor("#EAB308")
                    else -> Color.parseColor("#22C55E")
                }
            } else {
                when {
                    level <= 0.20f -> Color.parseColor("#EF4444")
                    level <= 0.40f -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#22C55E")
                }
            }
            canvas.drawRoundRect(barL, barB - fillH, barR, barB, 2f * d, 2f * d, fillPaint)
        }

        if (isVu && peak > 0.02f) {
            val py = barB - (barB - barT) * peak
            canvas.drawRect(barL, py - 1.5f * d, barR, py + 1.5f * d, peakPaint)
        }

        textPaint.color = if ((isVu && level > 0.85f) || (!isVu && level <= 0.20f)) {
            Color.parseColor("#F87171")
        } else {
            Color.parseColor("#CBD5E1")
        }
        canvas.drawText(labelText, w / 2f, h - 3f * d, textPaint)
    }
}

/**
 * Per-camera quad/solo tile matching the unified PC layout:
 *  - Top-center: • REC + TAB ISO
 *  - Middle-left: Vertical Battery Gauge
 *  - Middle-right: Vertical Audio VU Meter + PAN/TILT HUD directly above bottom-right buttons
 *  - Cam 2 Bottom-left: Large A/B/C/D Speaker Thumbnail Buttons (Tap=Recall, Hold>=3s=Save+Screenshot)
 */
class CameraTileView(
    context: Context,
    val camId: Int,
    private val studio: CameraStudioModel,
    private val onConnectTap: () -> Unit,
    private val onOpenSlider: () -> Unit,
    private val onOpenControl: (Int) -> Unit,
    private val onRenameTap: (Int) -> Unit
) : FrameLayout(context) {

    private val surfaceView = H264SurfaceView(context)
    private val touchOverlay = FrameLayout(context)
    private val trackBoxView = View(context)
    private val dragBoxView = View(context)
    private val focusReticleView = View(context)

    private val placeholderLabel = TextView(context)
    private val offlineLayout = LinearLayout(context)
    private val offlineNameLabel = TextView(context)

    // Top Bar (3 zones: left, center REC/ISO, right)
    private val topHud = FrameLayout(context)
    private val nameLabel = TextView(context)
    private val orientBtn = makeHudButton(context, "16:9")
    private val fpsLabel = TextView(context)
    private val zoomLabel = TextView(context)
    private val sliderBadge = TextView(context)
    private val recBtn = makeHudButton(context, "• REC")
    private val isoBtn = makeHudButton(context, "TAB ISO")
    private val recBadge = TextView(context)
    private val ctrlJumpBtn = makeHudButton(context, "🎛")
    private val angleBtn = makeHudButton(context, "↺")
    private val closeBtn = makeHudButton(context, "✕")

    // Middle Symmetrical Gauges + Track Banner + Angle HUD
    private val batGauge = VerticalBarGauge(context, isVu = false)
    private val vuGauge = VerticalBarGauge(context, isVu = true)
    private val angleHud = TextView(context)
    private val middleRightCol = LinearLayout(context)

    // Bottom Bar
    private val bottomHud = LinearLayout(context)
    private val speakerButtons = linkedMapOf<String, FrameLayout>()
    private val speakerThumbs = linkedMapOf<String, ImageView>()
    private val speakerProgress = linkedMapOf<String, View>()
    private val speakerBadges = linkedMapOf<String, TextView>()
    private val sliderJumpBtn = makeHudButton(context, "🎞 Slider")
    private val audioBtn = makeHudButton(context, "🔇")
    private val afBtn = makeHudButton(context, "AF-C")
    private val trackBtn = makeHudButton(context, "Track")
    private val soloBtn = makeHudButton(context, "Solo")

    private val uiHandler = Handler(Looper.getMainLooper())
    private var holdingKey: String? = null
    private var holdCompleted = false
    private var holdStartedAtMs = 0L
    private var holdAnimRunnable: Runnable? = null

    private val cachedThumbStamps = mutableMapOf<String, String>()
    private val cachedThumbBitmaps = mutableMapOf<String, Bitmap>()
    private var lastMiddleBottomMargin = -1
    private var lastSpeakerW = -1
    private var lastSpeakerH = -1

    private val bgDrawable = GradientDrawable().apply {
        setColor(Color.parseColor("#060A12"))
        cornerRadius = dp(8).toFloat()
        setStroke(dp(2), Color.parseColor("#243247"))
    }

    private var downX = 0f
    private var downY = 0f
    private var draggingTrack = false

    init {
        background = bgDrawable
        clipChildren = true

        // 1. Hardware Video TextureView
        surfaceView.onSurfaceReady = { surf ->
            studio.attachSurface(camId, surf)
        }
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 2. Placeholder / Real telemetry standby label
        placeholderLabel.gravity = Gravity.CENTER
        placeholderLabel.textSize = 11f
        placeholderLabel.setTextColor(Color.parseColor("#22D3EE"))
        placeholderLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        addView(placeholderLabel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 3. Dedicated Touch + Track/Focus Overlay Layer
        trackBoxView.background = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), Color.parseColor("#22C55E"))
            cornerRadius = dp(4).toFloat()
        }
        trackBoxView.visibility = View.GONE
        touchOverlay.addView(trackBoxView, LayoutParams(60, 80))

        dragBoxView.background = GradientDrawable().apply {
            setColor(Color.argb(40, 34, 197, 94))
            setStroke(dp(2), Color.parseColor("#4ADE80"))
            cornerRadius = dp(4).toFloat()
        }
        dragBoxView.visibility = View.GONE
        touchOverlay.addView(dragBoxView, LayoutParams(0, 0))

        focusReticleView.background = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), Color.parseColor("#FACC15"))
            cornerRadius = dp(6).toFloat()
        }
        focusReticleView.visibility = View.GONE
        touchOverlay.addView(focusReticleView, LayoutParams(dp(38), dp(38)))

        touchOverlay.setOnTouchListener { _, ev -> handleFeedTouch(ev) }
        addView(touchOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 4. Offline view (supports clicking name to rename even offline)
        offlineLayout.orientation = LinearLayout.VERTICAL
        offlineLayout.gravity = Gravity.CENTER
        offlineNameLabel.text = "Cam $camId Cevrimdisi"
        offlineNameLabel.textSize = 13f
        offlineNameLabel.setTypeface(null, Typeface.BOLD)
        offlineNameLabel.setTextColor(Color.parseColor("#CBD5E1"))
        offlineNameLabel.setPadding(dp(8), dp(4), dp(8), dp(8))
        offlineNameLabel.setOnClickListener { onRenameTap(camId) }

        val connBtn = Button(context).apply {
            text = "Kamera Bagla"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundBg("#0284C7", 7)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onConnectTap() }
        }
        offlineLayout.addView(offlineNameLabel)
        offlineLayout.addView(connBtn)
        addView(offlineLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 5. Top HUD Bar (Left info, Center REC/TAB ISO, Right controls)
        topHud.setBackgroundColor(Color.argb(175, 5, 9, 15))
        topHud.setPadding(dp(6), dp(3), dp(6), dp(3))

        val topLeft = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameLabel.textSize = 11f
        nameLabel.setTypeface(null, Typeface.BOLD)
        nameLabel.setTextColor(Color.WHITE)
        nameLabel.maxLines = 1
        nameLabel.setOnClickListener { onRenameTap(camId) }
        val renameBtn = makeHudButton(context, "✎").apply { setOnClickListener { onRenameTap(camId) } }

        fpsLabel.textSize = 10f
        fpsLabel.setTextColor(Color.parseColor("#CBD5E1"))
        fpsLabel.setPadding(dp(4), 0, dp(3), 0)

        zoomLabel.textSize = 10f
        zoomLabel.setTextColor(Color.parseColor("#FDE047"))
        zoomLabel.setPadding(dp(2), 0, dp(3), 0)

        sliderBadge.text = "SLIDER"
        sliderBadge.textSize = 9f
        sliderBadge.setTypeface(null, Typeface.BOLD)
        sliderBadge.setTextColor(Color.parseColor("#7DD3FC"))
        sliderBadge.background = roundBg("#0E4A6E", 4)
        sliderBadge.setPadding(dp(4), dp(1), dp(4), dp(1))

        orientBtn.setOnClickListener { studio.toggleOrientationOverride(camId) }
        topLeft.addView(nameLabel)
        topLeft.addView(renameBtn, marginParams(dp(3)))
        topLeft.addView(orientBtn, marginParams(dp(3)))
        topLeft.addView(fpsLabel)
        topLeft.addView(zoomLabel)
        topLeft.addView(sliderBadge)

        val topCenter = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        recBtn.setOnClickListener { studio.toggleRecord(camId) }
        isoBtn.setOnClickListener { studio.toggleTabletRecord(camId) }
        topCenter.addView(recBtn, marginParams(dp(4)))
        topCenter.addView(isoBtn)

        val topRight = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recBadge.text = " ● REC "
        recBadge.textSize = 9f
        recBadge.setTypeface(null, Typeface.BOLD)
        recBadge.setTextColor(Color.WHITE)
        recBadge.background = roundBg("#DC2626", 4)
        recBadge.visibility = View.GONE

        ctrlJumpBtn.setOnClickListener { onOpenControl(camId) }
        angleBtn.setOnClickListener { studio.recenter(camId) }
        closeBtn.setOnClickListener { studio.disconnectCamera(camId) }
        topRight.addView(recBadge, marginParams(dp(3)))
        topRight.addView(ctrlJumpBtn, marginParams(dp(3)))
        topRight.addView(angleBtn, marginParams(dp(3)))
        topRight.addView(closeBtn)

        topHud.addView(topLeft, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
        topHud.addView(topCenter, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        topHud.addView(topRight, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        addView(topHud, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // 6. Symmetrical Vertical Battery (Left) & Audio VU + PAN/TILT HUD (Right, above bottom-right buttons)
        addView(batGauge, LayoutParams(dp(26), dp(96), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(6)
        })

        middleRightCol.orientation = LinearLayout.VERTICAL
        middleRightCol.gravity = Gravity.END
        angleHud.text = "PAN 0° TILT 0°"
        angleHud.textSize = 10f
        angleHud.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        angleHud.setTextColor(Color.parseColor("#E2E8F0"))
        angleHud.background = GradientDrawable().apply {
            setColor(Color.argb(195, 7, 11, 18))
            setStroke(dp(1), Color.argb(210, 51, 65, 85))
            cornerRadius = dp(5).toFloat()
        }
        angleHud.setPadding(dp(6), dp(2), dp(6), dp(2))

        middleRightCol.addView(vuGauge, LinearLayout.LayoutParams(dp(26), dp(88)).apply { bottomMargin = dp(5) })
        middleRightCol.addView(angleHud, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(middleRightCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply {
            rightMargin = dp(6)
            bottomMargin = dp(48)
        })

        // 7. Bottom HUD Bar (Cam 2 A/B/C/D Thumbnails on Left, Action Buttons on Right)
        bottomHud.orientation = LinearLayout.HORIZONTAL
        bottomHud.gravity = Gravity.CENTER_VERTICAL
        bottomHud.setBackgroundColor(Color.argb(185, 5, 9, 15))
        bottomHud.setPadding(dp(6), dp(4), dp(6), dp(4))

        if (camId == 2) {
            for (key in listOf("A", "B", "C", "D")) {
                val holder = buildSpeakerThumbButton(key)
                speakerButtons[key] = holder
                bottomHud.addView(holder, LinearLayout.LayoutParams(dp(58), dp(34)).apply { marginEnd = dp(4) })
            }
        } else {
            for (preset in studio.presets.take(3)) {
                val pBtn = makeHudButton(context, preset.name).apply {
                    setOnClickListener { studio.recallPreset(preset, camId) }
                }
                bottomHud.addView(pBtn, marginParams(dp(3)))
            }
        }

        val botSpacer = View(context)
        sliderJumpBtn.background = roundBg("#0E7490", 5)
        sliderJumpBtn.setOnClickListener { onOpenSlider() }
        audioBtn.setOnClickListener { studio.toggleAudioMonitor(camId) }
        afBtn.setOnClickListener {
            studio.selectedCameraId = camId
            studio.tapFocusArmed = !studio.tapFocusArmed
            studio.onStateChanged?.invoke()
        }
        trackBtn.setOnClickListener {
            studio.tapFocusArmed = false
            studio.toggleActiveTrack(camId)
        }
        soloBtn.setOnClickListener {
            studio.soloCameraId = if (studio.soloCameraId == camId) null else camId
            studio.onStateChanged?.invoke()
        }

        bottomHud.addView(botSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        bottomHud.addView(sliderJumpBtn, marginParams(dp(3)))
        bottomHud.addView(audioBtn, marginParams(dp(3)))
        bottomHud.addView(afBtn, marginParams(dp(3)))
        bottomHud.addView(trackBtn, marginParams(dp(3)))
        bottomHud.addView(soloBtn)
        addView(bottomHud, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun buildSpeakerThumbButton(key: String): FrameLayout {
        val btn = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#132033"))
                setStroke(dp(2), Color.parseColor("#334155"))
                cornerRadius = dp(6).toFloat()
            }
            clipChildren = true
            isClickable = true
        }
        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val progFill = View(context).apply {
            setBackgroundColor(Color.argb(155, 245, 158, 11))
            visibility = View.GONE
        }
        val badge = TextView(context).apply {
            text = key
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = roundBg("#B0070B12", 4)
            setPadding(dp(6), dp(1), dp(6), dp(1))
        }
        btn.addView(thumb, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        btn.addView(progFill, LayoutParams(0, LayoutParams.MATCH_PARENT, Gravity.START))
        btn.addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        speakerThumbs[key] = thumb
        speakerProgress[key] = progFill
        speakerBadges[key] = badge

        btn.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    startSpeakerHold(key)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    finishSpeakerHold(key, canceled = false)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    finishSpeakerHold(key, canceled = true)
                    true
                }
                else -> false
            }
        }
        return btn
    }

    private fun startSpeakerHold(key: String) {
        cancelSpeakerHoldOnly()
        holdingKey = key
        holdCompleted = false
        holdStartedAtMs = System.currentTimeMillis()
        val fill = speakerProgress[key]
        val parentW = max(1, speakerButtons[key]?.width ?: dp(58))
        fill?.visibility = View.VISIBLE

        val ticker = object : Runnable {
            override fun run() {
                if (holdingKey != key) return
                val elapsed = System.currentTimeMillis() - holdStartedAtMs
                val frac = (elapsed / 3000.0).coerceIn(0.0, 1.0)
                fill?.let {
                    val lp = it.layoutParams
                    lp.width = (parentW * frac).roundToInt()
                    it.layoutParams = lp
                }
                if (elapsed >= 3000L) {
                    holdCompleted = true
                    fill?.visibility = View.GONE
                    studio.setSpeakerPreset(key)
                    return
                }
                uiHandler.postDelayed(this, 40L)
            }
        }
        holdAnimRunnable = ticker
        uiHandler.post(ticker)
    }

    private fun finishSpeakerHold(key: String, canceled: Boolean) {
        val wasCompleted = holdCompleted && holdingKey == key
        val sameKey = holdingKey == key
        cancelSpeakerHoldOnly()
        if (!canceled && sameKey && !wasCompleted) {
            studio.recallSpeakerPreset(key)
        }
    }

    private fun cancelSpeakerHoldOnly() {
        holdingKey?.let { k -> speakerProgress[k]?.visibility = View.GONE }
        holdAnimRunnable?.let { uiHandler.removeCallbacks(it) }
        holdAnimRunnable = null
        holdingKey = null
        holdCompleted = false
    }

    fun captureThumbnailBitmap(): Bitmap? = surfaceView.captureThumbnailBitmap(144, 84)

    fun reattachSurface() {
        surfaceView.currentSurface()?.let { studio.attachSurface(camId, it) }
    }

    fun refreshVu() {
        val cam = studio.camera(camId) ?: return
        vuGauge.level = cam.audioLevel.toFloat()
        vuGauge.peak = cam.audioPeak.toFloat()
        vuGauge.labelText = if (cam.audioDb <= -58.0) "-∞" else "${cam.audioDb.roundToInt()}"
    }

    fun refresh() {
        val cam = studio.camera(camId) ?: return
        val selected = studio.selectedCameraId == camId
        val isSolo = studio.soloCameraId == camId

        val borderColor = when {
            cam.online && cam.recording -> "#EF4444"
            selected -> "#22D3EE"
            cam.online && cam.orientation == DumlCodec.CameraOrientation.PORTRAIT -> "#A78BFA"
            else -> "#243247"
        }
        bgDrawable.setStroke(dp(if (selected || cam.recording) 2 else 1), Color.parseColor(borderColor))

        offlineLayout.visibility = if (cam.online) View.GONE else View.VISIBLE
        topHud.visibility = if (cam.online) View.VISIBLE else View.GONE
        bottomHud.visibility = if (cam.online) View.VISIBLE else View.GONE
        batGauge.visibility = if (cam.online) View.VISIBLE else View.GONE
        middleRightCol.visibility = if (cam.online) View.VISIBLE else View.GONE
        surfaceView.visibility = if (cam.online && cam.streaming) View.VISIBLE else View.INVISIBLE
        placeholderLabel.visibility = if (cam.online && !cam.streaming) View.VISIBLE else View.GONE

        if (!cam.online) {
            offlineNameLabel.text = "${cam.slotLabel} (Cevrimdisi)"
            trackBoxView.visibility = View.GONE
            focusReticleView.visibility = View.GONE
            return
        }

        if (cam.videoWidth > 0 && cam.videoHeight > 0) {
            surfaceView.updateVideoDimensions(cam.videoWidth, cam.videoHeight)
        }

        val orientMode = if (cam.orientation == DumlCodec.CameraOrientation.PORTRAIT) "9:16 DIKEY" else "16:9 YATAY"
        placeholderLabel.text = "${if (cam.isRealHardware) "REAL" else "SIM"} • ${cam.name}\n$orientMode\n${cam.rtmpUrl ?: ""}"

        nameLabel.text = cam.name
        orientBtn.text = cam.orientation.badgeText
        orientBtn.background = roundBg(
            if (cam.orientation == DumlCodec.CameraOrientation.PORTRAIT) "#7C3AED" else "#1E293B", 4
        )
        fpsLabel.text = "${cam.targetFps}p"
        zoomLabel.text = String.format("%.1fx", cam.zoom)
        val isSliderCam = camId == studio.sliderSlotId
        sliderBadge.visibility = if (isSliderCam) View.VISIBLE else View.GONE
        sliderJumpBtn.visibility = if (isSliderCam) View.VISIBLE else View.GONE

        recBadge.visibility = if (cam.recording) View.VISIBLE else View.GONE

        batGauge.level = (cam.battery / 100f).coerceIn(0f, 1f)
        batGauge.labelText = "${cam.battery}%"
        refreshVu()
        angleHud.text = String.format("PAN %+.0f° TILT %+.0f°", cam.pan, cam.tilt)

        // Avoid shifting middleRightCol over Solo HUD (only relayout when changed)
        val targetBottom = dp(if (camId == 2 && isSolo) 62 else 48)
        if (targetBottom != lastMiddleBottomMargin) {
            lastMiddleBottomMargin = targetBottom
            val mrLp = middleRightCol.layoutParams as LayoutParams
            mrLp.bottomMargin = targetBottom
            middleRightCol.layoutParams = mrLp
        }

        recBtn.text = if (cam.recording) "■ STOP" else "• REC"
        recBtn.background = roundBg(if (cam.recording) "#DC2626" else "#1E293B", 5)

        isoBtn.text = if (cam.tabletRecording) "■ ISO" else "TAB ISO"
        isoBtn.background = roundBg(if (cam.tabletRecording) "#EA580C" else "#1E293B", 5)

        audioBtn.text = if (cam.audioMonitored) "🔊" else "🔇"
        audioBtn.background = roundBg(if (cam.audioMonitored) "#0E7490" else "#1E293B", 5)

        afBtn.text = if (studio.tapFocusArmed) "🎯 AF" else cam.focusMode.label
        afBtn.background = roundBg(if (studio.tapFocusArmed) "#A16207" else "#1E293B", 5)

        trackBtn.text = if (cam.activeTrack) "Track ✕" else "Track"
        trackBtn.background = roundBg(if (cam.activeTrack) "#15803D" else "#1E293B", 5)

        soloBtn.text = if (isSolo) "Quad" else "Solo"
        soloBtn.background = roundBg(if (isSolo) "#0284C7" else "#1E293B", 5)

        if (camId == 2) {
            val spW = dp(if (isSolo) 76 else 58)
            val spH = dp(if (isSolo) 44 else 34)
            val resizeBtns = (spW != lastSpeakerW || spH != lastSpeakerH)
            lastSpeakerW = spW
            lastSpeakerH = spH
            for (k in listOf("A", "B", "C", "D")) {
                val p = studio.speakerPresets[k]
                val btn = speakerButtons[k] ?: continue
                if (resizeBtns) {
                    val lp = btn.layoutParams
                    if (lp.width != spW || lp.height != spH) {
                        lp.width = spW; lp.height = spH; btn.layoutParams = lp
                    }
                }
                val isActive = studio.activeSpeakerPreset == k
                (btn.background as? GradientDrawable)?.setStroke(
                    dp(2),
                    Color.parseColor(if (isActive) "#22D3EE" else if (p?.saved == true) "#38BDF8" else "#334155")
                )
                val img = speakerThumbs[k]
                if (img != null) {
                    val path = p?.thumbnailPath
                    val stamp = if (path != null) "$path@${java.io.File(path).lastModified()}" else ""
                    if (stamp != cachedThumbStamps[k]) {
                        cachedThumbStamps[k] = stamp
                        val bmp = p?.loadBitmap()
                        if (bmp != null) {
                            cachedThumbBitmaps[k] = bmp
                            img.setImageBitmap(bmp)
                            img.visibility = View.VISIBLE
                        } else {
                            cachedThumbBitmaps.remove(k)
                            img.setImageDrawable(null)
                            img.visibility = View.GONE
                        }
                    } else if (cachedThumbBitmaps[k] != null && img.visibility != View.VISIBLE) {
                        img.visibility = View.VISIBLE
                    }
                }
                speakerBadges[k]?.background = roundBg(if (isActive) "#0284C7" else "#B0070B12", 4)
            }
        }

        updateOverlays(cam)
    }

    private fun videoContentRect(): RectF {
        val cam = studio.camera(camId)
        val w = max(1f, width.toFloat())
        val h = max(1f, height.toFloat())
        val aspect = if (cam != null && cam.videoWidth > 0 && cam.videoHeight > 0) {
            cam.videoWidth.toFloat() / cam.videoHeight.toFloat()
        } else if (cam?.orientation == DumlCodec.CameraOrientation.PORTRAIT) {
            9f / 16f
        } else {
            16f / 9f
        }
        val tileAspect = w / h
        return if (tileAspect > aspect) {
            val rw = h * aspect
            val left = (w - rw) / 2f
            RectF(left, 0f, left + rw, h)
        } else {
            val rh = w / aspect
            val top = (h - rh) / 2f
            RectF(0f, top, w, top + rh)
        }
    }

    private fun updateOverlays(cam: com.pocketquad.studio.studio.StudioCameraState) {
        val vp = videoContentRect()
        if (cam.activeTrack) {
            trackBoxView.visibility = View.VISIBLE
            val bw = max(dp(24).toFloat(), cam.trackBox.w.toFloat() * vp.width())
            val bh = max(dp(24).toFloat(), cam.trackBox.h.toFloat() * vp.height())
            val lp = trackBoxView.layoutParams as LayoutParams
            lp.width = bw.toInt()
            lp.height = bh.toInt()
            lp.leftMargin = (vp.left + cam.trackBox.x.toFloat() * vp.width() - bw / 2f).toInt()
            lp.topMargin = (vp.top + cam.trackBox.y.toFloat() * vp.height() - bh / 2f).toInt()
            trackBoxView.layoutParams = lp
        } else {
            trackBoxView.visibility = View.GONE
        }

        val fp = cam.focusPoint
        if (fp != null && (System.currentTimeMillis() - fp.timestampMs) < 3500L) {
            focusReticleView.visibility = View.VISIBLE
            val size = dp(38)
            val lp = focusReticleView.layoutParams as LayoutParams
            lp.leftMargin = (vp.left + fp.x.toFloat() * vp.width() - size / 2f).toInt()
            lp.topMargin = (vp.top + fp.y.toFloat() * vp.height() - size / 2f).toInt()
            focusReticleView.layoutParams = lp
        } else {
            focusReticleView.visibility = View.GONE
        }
    }

    private fun handleFeedTouch(ev: MotionEvent): Boolean {
        val cam = studio.camera(camId) ?: return false
        if (!cam.online) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                draggingTrack = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!cam.activeTrack) return true
                if (hypot(ev.x - downX, ev.y - downY) >= dp(12)) {
                    draggingTrack = true
                    dragBoxView.visibility = View.VISIBLE
                    val lp = dragBoxView.layoutParams as LayoutParams
                    lp.leftMargin = min(downX, ev.x).toInt()
                    lp.topMargin = min(downY, ev.y).toInt()
                    lp.width = abs(ev.x - downX).toInt()
                    lp.height = abs(ev.y - downY).toInt()
                    dragBoxView.layoutParams = lp
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragBoxView.visibility = View.GONE
                val vp = videoContentRect()
                val nx1 = ((downX - vp.left) / max(1f, vp.width())).toDouble().coerceIn(0.02, 0.98)
                val ny1 = ((downY - vp.top) / max(1f, vp.height())).toDouble().coerceIn(0.02, 0.98)
                val nx2 = ((ev.x - vp.left) / max(1f, vp.width())).toDouble().coerceIn(0.02, 0.98)
                val ny2 = ((ev.y - vp.top) / max(1f, vp.height())).toDouble().coerceIn(0.02, 0.98)

                if (cam.activeTrack) {
                    if (draggingTrack) {
                        val box = DumlCodec.TrackingBox(
                            x = (nx1 + nx2) / 2.0,
                            y = (ny1 + ny2) / 2.0,
                            w = max(0.08, abs(nx2 - nx1)),
                            h = max(0.08, abs(ny2 - ny1))
                        )
                        studio.toggleActiveTrack(camId, box)
                    } else {
                        studio.toggleActiveTrack(camId, DumlCodec.TrackingBox(nx2, ny2))
                    }
                    draggingTrack = false
                    return true
                }

                studio.selectedCameraId = camId
                if (studio.tapFocusArmed) {
                    studio.tapFocus(camId, nx2, ny2)
                } else {
                    studio.onStateChanged?.invoke()
                }
                return true
            }
        }
        return false
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundBg(hex: String, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun marginParams(endDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = endDp
        }

    private fun makeHudButton(context: Context, title: String): Button = Button(context).apply {
        text = title
        textSize = 10f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        val padH = (6 * context.resources.displayMetrics.density).toInt()
        val padV = (3 * context.resources.displayMetrics.density).toInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#1E293B"))
            cornerRadius = (5 * context.resources.displayMetrics.density)
        }
    }
}
