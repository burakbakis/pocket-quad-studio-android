package com.pocketquad.studio.ui

import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.video.H264SurfaceView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Per-camera quad/solo tile with hardware TextureView video, HUD top/bottom bars,
 * and a middle touchOverlay layer strictly below HUD controls (zero button/gesture interference).
 */
class CameraTileView(
    context: Context,
    val camId: Int,
    private val studio: CameraStudioModel,
    private val onConnectTap: () -> Unit
) : FrameLayout(context) {

    private val surfaceView = H264SurfaceView(context)
    private val touchOverlay = FrameLayout(context)
    private val trackBoxView = View(context)
    private val dragBoxView = View(context)
    private val focusReticleView = View(context)

    private val placeholderLabel = TextView(context)
    private val offlineLayout = LinearLayout(context)

    private val topHud = LinearLayout(context)
    private val nameLabel = TextView(context)
    private val orientBtn = makeHudButton(context, "16:9")
    private val fpsLabel = TextView(context)
    private val zoomLabel = TextView(context)
    private val recBadge = TextView(context)
    private val batLabel = TextView(context)
    private val closeBtn = makeHudButton(context, "✕")

    private val bottomHud = LinearLayout(context)
    private val recBtn = makeHudButton(context, "• REC")
    private val isoBtn = makeHudButton(context, "TAB ISO")
    private val angleBtn = makeHudButton(context, "↺")
    private val afBtn = makeHudButton(context, "AF-C")
    private val trackBtn = makeHudButton(context, "Track")
    private val soloBtn = makeHudButton(context, "Solo")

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

        // 3. Dedicated Touch + Track/Focus Overlay Layer (strictly BELOW HUD buttons)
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

        // 4. Offline view
        offlineLayout.orientation = LinearLayout.VERTICAL
        offlineLayout.gravity = Gravity.CENTER
        val offText = TextView(context).apply {
            text = "Cam $camId Cevrimdisi"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(8))
        }
        val connBtn = Button(context).apply {
            text = "Kamera Bagla"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundBg("#0284C7", 7)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onConnectTap() }
        }
        offlineLayout.addView(offText)
        offlineLayout.addView(connBtn)
        addView(offlineLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 5. Top HUD Bar
        topHud.orientation = LinearLayout.HORIZONTAL
        topHud.gravity = Gravity.CENTER_VERTICAL
        topHud.setBackgroundColor(Color.argb(170, 5, 9, 15))
        topHud.setPadding(dp(6), dp(3), dp(6), dp(3))

        nameLabel.textSize = 11f
        nameLabel.setTypeface(null, Typeface.BOLD)
        nameLabel.setTextColor(Color.WHITE)
        nameLabel.maxLines = 1

        fpsLabel.textSize = 10f
        fpsLabel.setTextColor(Color.parseColor("#CBD5E1"))
        fpsLabel.setPadding(dp(4), 0, dp(4), 0)

        zoomLabel.textSize = 10f
        zoomLabel.setTextColor(Color.parseColor("#FDE047"))
        zoomLabel.setPadding(dp(2), 0, dp(4), 0)

        recBadge.text = " ● REC "
        recBadge.textSize = 10f
        recBadge.setTypeface(null, Typeface.BOLD)
        recBadge.setTextColor(Color.WHITE)
        recBadge.background = roundBg("#DC2626", 4)
        recBadge.visibility = View.GONE

        batLabel.textSize = 10f
        batLabel.setTextColor(Color.WHITE)
        batLabel.setPadding(dp(5), 0, dp(5), 0)

        orientBtn.setOnClickListener { studio.toggleOrientationOverride(camId) }
        closeBtn.setOnClickListener { studio.disconnectCamera(camId) }

        val topSpacer = View(context)
        topHud.addView(nameLabel)
        topHud.addView(orientBtn, marginParams(dp(4)))
        topHud.addView(fpsLabel)
        topHud.addView(zoomLabel)
        topHud.addView(topSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        topHud.addView(recBadge)
        topHud.addView(batLabel)
        topHud.addView(closeBtn)
        addView(topHud, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // 6. Bottom HUD Bar
        bottomHud.orientation = LinearLayout.HORIZONTAL
        bottomHud.gravity = Gravity.CENTER_VERTICAL
        bottomHud.setBackgroundColor(Color.argb(180, 5, 9, 15))
        bottomHud.setPadding(dp(6), dp(4), dp(6), dp(4))

        recBtn.setOnClickListener { studio.toggleRecord(camId) }
        isoBtn.setOnClickListener { studio.toggleTabletRecord(camId) }
        angleBtn.setOnClickListener { studio.recenter(camId) }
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

        val botSpacer = View(context)
        bottomHud.addView(recBtn, marginParams(dp(3)))
        bottomHud.addView(isoBtn, marginParams(dp(3)))
        bottomHud.addView(angleBtn, marginParams(dp(3)))
        bottomHud.addView(botSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        bottomHud.addView(afBtn, marginParams(dp(3)))
        bottomHud.addView(trackBtn, marginParams(dp(3)))
        bottomHud.addView(soloBtn)
        addView(bottomHud, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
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
        surfaceView.visibility = if (cam.online && cam.streaming) View.VISIBLE else View.INVISIBLE
        placeholderLabel.visibility = if (cam.online && !cam.streaming) View.VISIBLE else View.GONE

        if (!cam.online) {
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
            if (cam.orientation == DumlCodec.CameraOrientation.PORTRAIT) "#7C3AED" else "#1E293B",
            4
        )
        fpsLabel.text = "${cam.targetFps}p"
        zoomLabel.text = String.format("%.1fx", cam.zoom)
        recBadge.visibility = if (cam.recording) View.VISIBLE else View.GONE
        batLabel.text = "${cam.battery}%"
        batLabel.setTextColor(if (cam.battery <= 35) Color.parseColor("#F87171") else Color.WHITE)

        recBtn.text = if (cam.recording) "■ STOP" else "• REC"
        recBtn.background = roundBg(if (cam.recording) "#DC2626" else "#1E293B", 5)

        isoBtn.text = if (cam.tabletRecording) "■ ISO" else "TAB ISO"
        isoBtn.background = roundBg(if (cam.tabletRecording) "#EA580C" else "#1E293B", 5)

        afBtn.text = if (studio.tapFocusArmed) "🎯 AF" else cam.focusMode.label
        afBtn.background = roundBg(if (studio.tapFocusArmed) "#A16207" else "#1E293B", 5)

        trackBtn.text = if (cam.activeTrack) "Track ✕" else "Track"
        trackBtn.background = roundBg(if (cam.activeTrack) "#15803D" else "#1E293B", 5)

        soloBtn.text = if (isSolo) "Quad" else "Solo"
        soloBtn.background = roundBg(if (isSolo) "#0284C7" else "#1E293B", 5)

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
