package com.pocketquad.studio.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.pocketquad.studio.protocol.DjiBleProvisioner
import com.pocketquad.studio.protocol.DjiUdpSession
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.protocol.EdelkroneSliderBle
import com.pocketquad.studio.protocol.NetworkInterfaceHelper
import com.pocketquad.studio.protocol.SetupCodec
import com.pocketquad.studio.video.RtmpIngestManager
import com.pocketquad.studio.video.RtmpSlotListener
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

data class GimbalPreset(
    val id: String,
    val name: String,
    val pan: Double,
    val tilt: Double,
    val zoom: Double
)

data class DumlLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val tsMs: Long = System.currentTimeMillis(),
    val slotId: Int?,
    val transport: String,
    val label: String,
    val hex: String
)

data class CameraFocusPoint(
    val x: Double,
    val y: Double,
    val timestampMs: Long = System.currentTimeMillis()
)

data class StudioCameraState(
    val id: Int,
    var slotLabel: String = "Cam $id",
    var name: String = "Cam $id",
    var customName: String? = null,
    var deviceName: String? = null,
    var model: String = if (id == 4) "P4 PRO" else "P3",
    var isRealHardware: Boolean = false,
    var online: Boolean = false,
    var streaming: Boolean = false,
    var ip: String? = null,
    var rtmpUrl: String? = null,
    var pan: Double = 0.0,
    var tilt: Double = 0.0,
    var roll: Double = 0.0,
    var zoom: Double = 1.0,
    var targetFps: Int = 25,
    var liveFps: Int = 25,
    var battery: Int = 100,
    var recording: Boolean = false,
    var recSeconds: Int = 0,
    var tabletRecording: Boolean = false,
    var tabletRecBytes: Long = 0L,
    var tabletRecSeconds: Int = 0,
    var orientation: DumlCodec.CameraOrientation = DumlCodec.CameraOrientation.LANDSCAPE,
    var sensorOrientation: DumlCodec.CameraOrientation? = null,
    var streamOrientation: DumlCodec.CameraOrientation? = null,
    var videoWidth: Int = 0,
    var videoHeight: Int = 0,
    var activeTrack: Boolean = false,
    var trackBox: DumlCodec.TrackingBox = DumlCodec.TrackingBox(),
    var focusMode: DumlCodec.FocusMode = DumlCodec.FocusMode.CONTINUOUS,
    var afTrackMode: DumlCodec.FocusTrackMode = DumlCodec.FocusTrackMode.DEFAULT,
    var focusPoint: CameraFocusPoint? = null,
    var audioLevel: Double = 0.0,
    var audioPeak: Double = 0.0,
    var audioDb: Double = -60.0,
    var audioMonitored: Boolean = false,
    var lastAudioAtMs: Long = 0L,
    val settings: CameraSettings = CameraSettings()
)

class CameraStudioModel(private val context: Context) : RtmpSlotListener {
    val configStore = StudioConfigStore(context)
    val cameras: MutableList<StudioCameraState> = (1..4).map { StudioCameraState(it) }.toMutableList()
    var selectedCameraId = 1
    var soloCameraId: Int? = null
    var syncAllControl = false
    var syncedFps = 25
    var demoMode = false
    var tapFocusArmed = false
    var hostIp = "0.0.0.0"

    var sliderSlotId: Int = configStore.loadSliderSlotId()
    val cameraNames: MutableMap<Int, String> = configStore.loadCameraNames()
    val speakerPresets: MutableMap<String, SpeakerPreset> = configStore.loadSpeakerPresets()
    var activeSpeakerPreset: String? = null

    val presets = mutableListOf(
        GimbalPreset("wide", "Wide", -10.0, -2.0, 1.0),
        GimbalPreset("podium", "Podium", 18.0, 8.0, 2.0),
        GimbalPreset("closeup", "Close-Up", 13.0, 5.0, 2.0)
    )
    val setupProfiles: MutableList<SetupProfile> =
        (configStore.builtinSetupProfiles() + configStore.loadSavedSetupProfiles()).toMutableList()

    val dumlLog: MutableList<DumlLogEntry> = java.util.concurrent.CopyOnWriteArrayList()

    private var lastHostIpCheckMs = 0L

    var onStateChanged: (() -> Unit)? = null
    var onVuUpdated: ((Int) -> Unit)? = null
    var onLogUpdated: (() -> Unit)? = null
    var onCaptureBitmapRequest: ((Int) -> Bitmap?)? = null

    val ble = DjiBleProvisioner(context)
    val rtmp = RtmpIngestManager(context, basePort = 1935)
    val sliderBle = EdelkroneSliderBle(context)
    val motion = MotionEngine()

    var mezoF1 = 0.32 to 0.52
    var mezoF2 = 0.68 to 0.52
    var mezoSyncWithMotion = false
    var mezoTriggerPct = 50
    private var mezoSyncFiredDir: String? = null

    private val udpSessions = mutableMapOf<Int, DjiUdpSession>()
    private val main = Handler(Looper.getMainLooper())
    private var simTick = 0
    private var lastZoomTxMs = 0L
    private var lastJoyTxMs = 0L
    private var motionSentMoving = false

    // 20 Hz unified motion + telemetry/sim tick
    private val stepRunnable = object : Runnable {
        override fun run() {
            simTick += 1
            var changed = false

            // Step timed A->B motion engine (synced with Cam 4 + SliderONE)
            if (motion.phase != "idle") {
                val sCam = camera(sliderSlotId)
                val curPan = sCam?.pan ?: 0.0
                val curTilt = sCam?.tilt ?: 0.0
                val out = motion.step(curPan, curTilt, 0.05)

                if (out.beginRunAb && sliderBle.state.connected && sliderBle.state.syncWithMotion) {
                    sliderBle.moveAB(motion.pointA.slideCm, motion.pointB.slideCm, motion.durationSec, motion.easing)
                }
                if (out.beginRunAb && mezoSyncWithMotion) {
                    mezoSyncFiredDir = null
                    pullMezopan(1)
                }
                if (out.completed && motion.autoRecord && sCam?.recording == true) {
                    toggleRecord(sCam.id, false)
                }

                if (sCam != null && sCam.online) {
                    val sess = if (sCam.isRealHardware) udpSessions[sCam.id] else null
                    if (out.zoomCmd != null) {
                        sCam.zoom = (round(out.zoomCmd * 100.0) / 100.0)
                        if (sess?.ready == true) sess.setZoomSmooth(sCam.zoom)
                    }
                    val moving = abs(out.panNorm) > 0.002 || abs(out.tiltNorm) > 0.002
                    if (sess?.ready == true) {
                        if (moving) {
                            sess.setJoystick(out.panNorm, out.tiltNorm)
                            motionSentMoving = true
                        } else if (motionSentMoving) {
                            sess.setJoystick(0.0, 0.0)
                            motionSentMoving = false
                        }
                    } else if (!sCam.isRealHardware) {
                        sCam.pan = wrap180(sCam.pan + out.panNorm * motion.panScaleDegSec * 0.05)
                        sCam.tilt = (sCam.tilt + out.tiltNorm * motion.tiltScaleDegSec * 0.05).coerceIn(-45.0, 45.0)
                    }
                }

                if (mezoSyncWithMotion && motion.phase == "running_ab" &&
                    motion.progress * 100.0 >= mezoTriggerPct && mezoSyncFiredDir != "forward"
                ) {
                    mezoSyncFiredDir = "forward"
                    pullMezopan(2)
                }
                if (simTick % 2 == 0) changed = true
            }

            // 1 Hz simulation counters + demo VU
            if (simTick % 20 == 0) {
                for (c in cameras) {
                    if (!c.online) continue
                    if (!c.isRealHardware) {
                        if (c.recording) { c.recSeconds += 1; changed = true }
                        if (c.activeTrack) {
                            val t = (simTick / 20 + c.id) * 0.4
                            c.trackBox.x = (0.5 + sin(t) * 0.08).coerceIn(0.2, 0.8)
                            c.trackBox.y = (0.45 + cos(t * 0.8) * 0.05).coerceIn(0.25, 0.75)
                            changed = true
                        }
                    } else if (c.audioLevel > 0.005 && System.currentTimeMillis() - c.lastAudioAtMs > 500L) {
                        c.audioLevel *= 0.6
                        c.audioPeak *= 0.75
                        if (c.audioLevel < 0.01) { c.audioLevel = 0.0; c.audioDb = -60.0 }
                        onVuUpdated?.invoke(c.id)
                    }
                }
            }
            if (demoMode && simTick % 4 == 0) {
                for (c in cameras) {
                    if (c.online && !c.isRealHardware) {
                        val t = simTick * 0.14
                        val raw = if (sin(t * 0.5 + c.id * 1.9) > -0.2) (0.32 + 0.35 * abs(sin(t * 2.1 + c.id))) else 0.05
                        c.audioLevel = raw.coerceIn(0.0, 1.0)
                        c.audioPeak = maxOf(c.audioLevel, c.audioPeak * 0.9)
                        c.audioDb = -54.0 + c.audioLevel * 54.0
                        onVuUpdated?.invoke(c.id)
                    }
                }
            }

            if (changed) onStateChanged?.invoke()
            main.postDelayed(this, 50L)
        }
    }

    init {
        for (c in cameras) {
            val savedName = cameraNames[c.id]?.trim()
            if (!savedName.isNullOrEmpty()) {
                c.customName = savedName
                c.slotLabel = savedName
                c.name = savedName
            }
        }
        rtmp.listener = this
        ble.onDumlLog = { label, pkt -> log(null, "BLE", label, DumlCodec.formatHex(pkt)) }
        sliderBle.onStateChanged = { onStateChanged?.invoke() }
        sliderBle.onLog = { t, l -> log(sliderSlotId, t, l) }
        refreshHostIp()
        main.postDelayed(stepRunnable, 50L)
    }

    fun release() {
        main.removeCallbacks(stepRunnable)
        motion.stop()
        sliderBle.destroy()
        rtmp.stopAll()
        udpSessions.values.forEach { it.close() }
        udpSessions.clear()
    }

    fun refreshHostIp(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && hostIp.contains(".") && (now - lastHostIpCheckMs) < 3000L) return
        lastHostIpCheckMs = now
        hostIp = NetworkInterfaceHelper.localWiFiIPv4(context) ?: "Wi-Fi IP Yok"
    }

    val liveCount: Int get() = cameras.count { it.online }
    val anyRecording: Boolean get() = cameras.any { it.online && it.recording }
    val selectedCamera: StudioCameraState get() = cameras.firstOrNull { it.id == selectedCameraId } ?: cameras[0]
    fun camera(id: Int): StudioCameraState? = cameras.firstOrNull { it.id == id }

    private fun targetCameras(cameraId: Int? = null): List<StudioCameraState> {
        if (syncAllControl) return cameras.filter { it.online }
        val target = camera(cameraId ?: selectedCameraId)
        return if (target != null && target.online) listOf(target) else emptyList()
    }

    fun log(slotId: Int?, transport: String, label: String, hex: String = "") {
        main.post {
            dumlLog.add(0, DumlLogEntry(slotId = slotId, transport = transport, label = label, hex = hex))
            if (dumlLog.size > 60) {
                while (dumlLog.size > 60) dumlLog.removeAt(dumlLog.size - 1)
            }
            onLogUpdated?.invoke()
        }
    }

    fun attachSurface(slotId: Int, surface: Surface?) {
        rtmp.attachSurface(slotId, surface)
    }

    fun renameCamera(slotId: Int, rawName: String) {
        val c = camera(slotId) ?: return
        val clean = rawName.trim().take(28)
        if (clean.isNotEmpty()) {
            cameraNames[slotId] = clean
            c.customName = clean
            c.slotLabel = clean
            c.name = clean
        } else {
            cameraNames.remove(slotId)
            c.customName = null
            c.slotLabel = "Cam $slotId"
            c.name = c.deviceName ?: c.slotLabel
        }
        configStore.saveCameraNames(cameraNames)
        log(slotId, "STUDIO", "Cam $slotId Adi -> \"${c.name}\"")
        onStateChanged?.invoke()
    }

    fun setSliderSlot(slotId: Int) {
        if (slotId in 1..4) {
            sliderSlotId = slotId
            configStore.saveSliderSlotId(slotId)
            onStateChanged?.invoke()
        }
    }

    fun toggleDemoMode() {
        demoMode = !demoMode
        val names = listOf("WebOsmo2", "OsmoPocket3-A", "OsmoPocket3-B", "Webosmo")
        val models = listOf("P4 PRO", "P3", "P3", "P4 PRO")
        val bats = listOf(86, 40, 62, 97)
        for (i in cameras.indices) {
            val c = cameras[i]
            if (demoMode) {
                if (!c.isRealHardware) {
                    c.online = true
                    c.deviceName = names[i]
                    c.name = c.customName ?: names[i]
                    c.model = models[i]
                    c.battery = bats[i]
                    c.ip = "192.168.0.${211 + i}"
                    if (i == 1) c.orientation = DumlCodec.CameraOrientation.PORTRAIT
                }
            } else if (!c.isRealHardware) {
                c.online = false
                c.recording = false
                c.activeTrack = false
                c.orientation = DumlCodec.CameraOrientation.LANDSCAPE
                c.name = c.customName ?: c.slotLabel
            }
        }
        if (!demoMode) motion.stop()
        sliderBle.setDemoMode(demoMode)
        onStateChanged?.invoke()
    }

    fun connectRealCamera(slotId: Int, name: String, model: String, manualIp: String?) {
        refreshHostIp()
        rtmp.ensureListener(slotId)
        val c = camera(slotId) ?: return
        c.online = true
        c.isRealHardware = true
        c.deviceName = name
        c.name = c.customName ?: name
        c.model = model
        c.rtmpUrl = rtmp.rtmpUrl(hostIp, slotId)
        c.targetFps = syncedFps
        c.liveFps = syncedFps
        val cleanIp = manualIp?.trim()
        if (!cleanIp.isNullOrEmpty()) c.ip = cleanIp
        selectedCameraId = slotId
        if (!c.ip.isNullOrEmpty()) ensureUdpSession(slotId, c.ip!!)
        onStateChanged?.invoke()
    }

    fun disconnectCamera(slotId: Int) {
        CrashReporter.crumb("disconnectCamera($slotId)")
        udpSessions.remove(slotId)?.close()
        rtmp.stopLocalRecording(slotId, null)
        rtmp.setAudioMonitored(slotId, false)
        val c = camera(slotId) ?: return
        c.online = false
        c.isRealHardware = false
        c.streaming = false
        c.recording = false
        c.tabletRecording = false
        c.activeTrack = false
        c.audioMonitored = false
        c.ip = null
        if (soloCameraId == slotId) soloCameraId = null
        onStateChanged?.invoke()
    }

    private fun ensureUdpSession(slotId: Int, ip: String) {
        val existing = udpSessions[slotId]
        if (existing != null && !existing.closed && existing.ip == ip) return
        existing?.close()

        val sess = DjiUdpSession(slotId, ip)
        sess.onLog = { sId, transport, label, hex -> log(sId, transport, label, hex) }
        sess.onStale = {
            if (udpSessions[slotId] === sess) udpSessions.remove(slotId)
            val cam = camera(slotId)
            if (cam != null && cam.online && cam.isRealHardware && !cam.ip.isNullOrEmpty()) {
                main.postDelayed({
                    val cNow = camera(slotId)
                    if (cNow != null && cNow.online && cNow.isRealHardware && !cNow.ip.isNullOrEmpty()) {
                        ensureUdpSession(slotId, cNow.ip!!)
                    }
                }, 250L)
            }
        }
        sess.onTelemetry = { pan, tilt, roll ->
            camera(slotId)?.let { it.pan = pan; it.tilt = tilt; it.roll = roll }
            onStateChanged?.invoke()
        }
        sess.onCameraStatus = { rec, elapsed ->
            camera(slotId)?.let {
                it.recording = rec
                if (elapsed != null) it.recSeconds = elapsed
            }
            onStateChanged?.invoke()
        }
        sess.onBattery = { pct ->
            camera(slotId)?.let { it.battery = pct }
            onStateChanged?.invoke()
        }
        sess.onOrientation = { orient ->
            camera(slotId)?.let {
                it.sensorOrientation = orient
                it.orientation = effectiveOrientation(it)
            }
            onStateChanged?.invoke()
        }
        sess.onLensState = { mode, fx, fy ->
            camera(slotId)?.let {
                if (mode != null) it.focusMode = mode
                if (fx != null && fy != null) it.focusPoint = CameraFocusPoint(fx, fy)
            }
            onStateChanged?.invoke()
        }
        sess.onFocusTrack = { trackMode ->
            camera(slotId)?.let { it.afTrackMode = trackMode }
            onStateChanged?.invoke()
        }
        sess.onVideoParam = { resKey, fpsVal ->
            camera(slotId)?.let {
                if (resKey != null) it.settings.resolutionKey = resKey
                if (fpsVal != null) it.settings.fps = fpsVal
            }
            onStateChanged?.invoke()
        }
        sess.onParamReadback = { key, value ->
            camera(slotId)?.let {
                if (key == "isoMax" && value is Int) it.settings.isoMax = value
                if (key == "audioChannel" && value is String) it.settings.audioChannel = value
            }
            onStateChanged?.invoke()
        }
        sess.onTracking = { active, box ->
            camera(slotId)?.let {
                it.activeTrack = active
                if (box != null) it.trackBox = box
            }
            onStateChanged?.invoke()
        }
        udpSessions[slotId] = sess
        sess.connect()
    }

    private fun effectiveOrientation(st: StudioCameraState): DumlCodec.CameraOrientation {
        if (st.streamOrientation == DumlCodec.CameraOrientation.PORTRAIT) return DumlCodec.CameraOrientation.PORTRAIT
        if (st.sensorOrientation == DumlCodec.CameraOrientation.PORTRAIT) return DumlCodec.CameraOrientation.PORTRAIT
        if (st.streamOrientation == DumlCodec.CameraOrientation.LANDSCAPE) return DumlCodec.CameraOrientation.LANDSCAPE
        if (st.sensorOrientation == DumlCodec.CameraOrientation.LANDSCAPE) return DumlCodec.CameraOrientation.LANDSCAPE
        return st.orientation
    }

    // MARK: - Audio Monitor

    fun toggleAudioMonitor(slotId: Int) {
        val c = camera(slotId) ?: return
        c.audioMonitored = !c.audioMonitored
        rtmp.setAudioMonitored(slotId, c.audioMonitored)
        onStateChanged?.invoke()
    }

    fun toggleAllAudioMonitor() {
        val anyOn = cameras.any { it.online && it.audioMonitored }
        for (c in cameras) {
            c.audioMonitored = !anyOn && c.online
            rtmp.setAudioMonitored(c.id, c.audioMonitored)
        }
        onStateChanged?.invoke()
    }

    val monitoredCount: Int get() = cameras.count { it.online && it.audioMonitored }

    // MARK: - Cam 2 Speaker Presets (A / B / C / D + Screenshot Thumbnail)

    private fun renderFallbackSnapshot(cam: StudioCameraState): Bitmap {
        val bmp = Bitmap.createBitmap(144, 84, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(Color.parseColor("#0D1B2A"))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22D3EE")
            textSize = 14f
        }
        cv.drawText(String.format("%.0f° / %.0f°", cam.pan, cam.tilt), 14f, 44f, p)
        p.color = Color.parseColor("#FDE047")
        p.textSize = 12f
        cv.drawText(String.format("%.1fx", cam.zoom), 14f, 64f, p)
        return bmp
    }

    fun setSpeakerPreset(slotKey: String) {
        CrashReporter.crumb("setSpeakerPreset($slotKey)")
        val key = if (slotKey.uppercase() in listOf("A", "B", "C", "D")) slotKey.uppercase() else "A"
        val cam2 = camera(2) ?: return
        val liveBmp = onCaptureBitmapRequest?.invoke(2) ?: renderFallbackSnapshot(cam2)
        val thumbPath = configStore.saveSpeakerThumbnail(key, liveBmp) ?: speakerPresets[key]?.thumbnailPath
        val preset = SpeakerPreset(
            key = key,
            pan = round(cam2.pan * 10.0) / 10.0,
            tilt = round(cam2.tilt * 10.0) / 10.0,
            zoom = round(cam2.zoom * 10.0) / 10.0,
            saved = true,
            thumbnailPath = thumbPath
        )
        speakerPresets[key] = preset
        activeSpeakerPreset = key
        configStore.saveSpeakerPresets(speakerPresets)
        log(2, "CAM2:PRESET", "Konusmaci $key Kaydedildi (${preset.pan}° / ${preset.tilt}° / ${preset.zoom}x)")
        onStateChanged?.invoke()
    }

    fun recallSpeakerPreset(slotKey: String) {
        CrashReporter.crumb("recallSpeakerPreset($slotKey)")
        val key = slotKey.uppercase()
        val preset = speakerPresets[key] ?: return
        val cam2 = camera(2) ?: return
        activeSpeakerPreset = key
        if (cam2.online) {
            val prevZoom = cam2.zoom
            cam2.zoom = preset.zoom
            if (cam2.isRealHardware) {
                udpSessions[2]?.goToPreset(preset.pan, preset.tilt)
                udpSessions[2]?.setZoom(preset.zoom, prevZoom)
            } else {
                cam2.pan = preset.pan
                cam2.tilt = preset.tilt
            }
        }
        log(2, "CAM2:PRESET", "Cam 2 -> Konusmaci $key (${preset.pan}° / ${preset.tilt}° / ${preset.zoom}x)")
        onStateChanged?.invoke()
    }

    // MARK: - Gimbal, AF, Track & Record

    fun setJoystick(panNorm: Double, tiltNorm: Double, explicitCamId: Int? = null) {
        val now = System.currentTimeMillis()
        val neutral = abs(panNorm) <= 0.002 && abs(tiltNorm) <= 0.002
        if (!neutral && (now - lastJoyTxMs) < 45L) return
        lastJoyTxMs = now

        var simMoved = false
        for (c in targetCameras(explicitCamId)) {
            if (c.isRealHardware) {
                udpSessions[c.id]?.setJoystick(panNorm, tiltNorm)
            } else {
                c.pan = wrap180(c.pan + panNorm * 2.5)
                c.tilt = (c.tilt + tiltNorm * 1.8).coerceIn(-45.0, 45.0)
                simMoved = true
            }
        }
        if (simMoved) onStateChanged?.invoke()
    }

    fun recenter(cameraId: Int? = null) {
        for (c in targetCameras(cameraId)) {
            if (c.isRealHardware) udpSessions[c.id]?.recenter()
            else { c.pan = 0.0; c.tilt = 0.0 }
        }
        onStateChanged?.invoke()
    }

    fun flip180(cameraId: Int? = null) {
        for (c in targetCameras(cameraId)) {
            if (c.isRealHardware) udpSessions[c.id]?.flip180()
            else c.pan = if (c.pan >= 0) c.pan - 180 else c.pan + 180
        }
        onStateChanged?.invoke()
    }

    fun setZoom(zoom: Double, cameraId: Int? = null, immediate: Boolean = true) {
        val clamped = round(zoom.coerceIn(1.0, 3.0) * 10.0) / 10.0
        val now = System.currentTimeMillis()
        val allowTx = immediate || (now - lastZoomTxMs) >= 110L
        if (allowTx) lastZoomTxMs = now

        for (c in targetCameras(cameraId)) {
            val prev = c.zoom
            c.zoom = clamped
            if (allowTx && c.isRealHardware) udpSessions[c.id]?.setZoom(clamped, prev)
        }
        onStateChanged?.invoke()
    }

    fun toggleRecord(cameraId: Int, force: Boolean? = null) {
        CrashReporter.crumb("toggleRecord($cameraId, $force)")
        val c = camera(cameraId) ?: return
        if (!c.online) return
        val next = force ?: !c.recording
        c.recording = next
        if (next) c.recSeconds = 0
        if (c.isRealHardware) udpSessions[c.id]?.setRecording(next)
        onStateChanged?.invoke()
    }

    fun toggleRecordAll() {
        val online = cameras.filter { it.online }
        val start = online.any { !it.recording }
        online.forEach { toggleRecord(it.id, start) }
    }

    fun toggleTabletRecord(cameraId: Int) {
        CrashReporter.crumb("toggleTabletRecord($cameraId)")
        val c = camera(cameraId) ?: return
        if (!c.online) return
        if (!c.tabletRecording) {
            rtmp.startLocalRecording(cameraId, c.name) { file ->
                c.tabletRecording = (file != null)
                c.tabletRecBytes = 0L
                c.tabletRecSeconds = 0
                if (file == null) log(cameraId, "TAB-ISO", "Canli H.264 akisi bekleniyor")
                onStateChanged?.invoke()
            }
        } else {
            rtmp.stopLocalRecording(cameraId) { saved ->
                c.tabletRecording = false
                if (saved != null) log(cameraId, "TAB-ISO", "Kaydedildi: ${saved.name}")
                onStateChanged?.invoke()
            }
        }
    }

    fun syncFps(fps: Int) {
        val valid = if (fps in listOf(24, 25, 30, 50, 60)) fps else 25
        syncedFps = valid
        for (c in cameras) {
            c.targetFps = valid
            c.settings.fps = valid
            if (c.online) {
                c.liveFps = valid
                if (c.isRealHardware) udpSessions[c.id]?.setFrameRate(valid)
            }
        }
        onStateChanged?.invoke()
    }

    fun toggleActiveTrack(cameraId: Int, boxCoords: DumlCodec.TrackingBox? = null) {
        val c = camera(cameraId) ?: return
        if (!c.online) return
        if (boxCoords != null) {
            c.activeTrack = true
            c.trackBox = DumlCodec.TrackingBox(
                x = boxCoords.x.coerceIn(0.08, 0.92),
                y = boxCoords.y.coerceIn(0.08, 0.92),
                w = boxCoords.w.coerceIn(0.06, 0.85),
                h = boxCoords.h.coerceIn(0.06, 0.85)
            )
        } else {
            c.activeTrack = !c.activeTrack
        }
        if (c.isRealHardware) {
            udpSessions[c.id]?.setActiveTrack(c.activeTrack, if (c.activeTrack) c.trackBox else null)
        }
        onStateChanged?.invoke()
    }

    fun setFocusMode(mode: DumlCodec.FocusMode, cameraId: Int? = null) {
        for (c in targetCameras(cameraId)) {
            c.focusMode = mode
            if (c.isRealHardware) udpSessions[c.id]?.setFocusMode(mode)
        }
        onStateChanged?.invoke()
    }

    fun setAfTrackMode(trackMode: DumlCodec.FocusTrackMode, cameraId: Int? = null) {
        for (c in targetCameras(cameraId)) {
            val switched = c.focusMode != DumlCodec.FocusMode.CONTINUOUS
            c.focusMode = DumlCodec.FocusMode.CONTINUOUS
            c.afTrackMode = trackMode
            if (c.isRealHardware) {
                if (switched) udpSessions[c.id]?.setFocusMode(DumlCodec.FocusMode.CONTINUOUS)
                udpSessions[c.id]?.setFocusTrackMode(trackMode)
            }
        }
        onStateChanged?.invoke()
    }

    fun tapFocus(cameraId: Int, x: Double, y: Double) {
        val c = camera(cameraId) ?: return
        if (!c.online) return
        val cx = x.coerceIn(0.02, 0.98)
        val cy = y.coerceIn(0.02, 0.98)
        c.activeTrack = false
        c.focusPoint = CameraFocusPoint(cx, cy)
        if (c.isRealHardware) udpSessions[c.id]?.tapFocus(cx, cy)
        onStateChanged?.invoke()
    }

    fun toggleOrientationOverride(cameraId: Int) {
        val c = camera(cameraId) ?: return
        val next = if (c.orientation == DumlCodec.CameraOrientation.PORTRAIT) {
            DumlCodec.CameraOrientation.LANDSCAPE
        } else {
            DumlCodec.CameraOrientation.PORTRAIT
        }
        c.sensorOrientation = next
        c.orientation = next
        onStateChanged?.invoke()
    }

    fun recallPreset(preset: GimbalPreset, cameraId: Int? = null) {
        for (c in targetCameras(cameraId)) {
            val prevZoom = c.zoom
            c.zoom = preset.zoom
            if (c.isRealHardware) {
                udpSessions[c.id]?.goToPreset(preset.pan, preset.tilt)
                udpSessions[c.id]?.setZoom(preset.zoom, prevZoom)
            } else {
                c.pan = preset.pan
                c.tilt = preset.tilt
            }
        }
        onStateChanged?.invoke()
    }

    fun saveCurrentPreset(name: String) {
        val sel = selectedCamera
        presets.add(GimbalPreset(UUID.randomUUID().toString(), name, round(sel.pan), round(sel.tilt), sel.zoom))
        onStateChanged?.invoke()
    }

    // MARK: - Setup Studio (0x02 Settings & Profiles)

    fun updateCameraSetting(cameraId: Int?, key: String, value: Any) {
        val list = targetCameras(cameraId).ifEmpty { listOfNotNull(camera(cameraId ?: selectedCameraId)) }
        for (c in list) {
            val st = c.settings
            val sess = if (c.online && c.isRealHardware) udpSessions[c.id] else null
            when (key) {
                "shootingMode" -> { st.shootingMode = value.toString(); sess?.setShootingMode(st.shootingMode) }
                "resolutionKey" -> {
                    st.resolutionKey = value.toString()
                    val resInfo = SetupCodec.RESOLUTIONS.firstOrNull { it.id == st.resolutionKey }
                    if (resInfo?.orientation == "portrait") {
                        c.sensorOrientation = DumlCodec.CameraOrientation.PORTRAIT
                        c.orientation = DumlCodec.CameraOrientation.PORTRAIT
                    } else if (resInfo?.orientation == "landscape") {
                        c.sensorOrientation = DumlCodec.CameraOrientation.LANDSCAPE
                        c.orientation = DumlCodec.CameraOrientation.LANDSCAPE
                    }
                    sess?.setVideoFormat(st.resolutionKey, st.fps)
                }
                "fps" -> {
                    val fps = (value as? Int) ?: value.toString().toIntOrNull() ?: 25
                    st.fps = fps; c.targetFps = fps; c.liveFps = fps
                    sess?.setVideoFormat(st.resolutionKey, fps)
                }
                "exposureMode" -> { st.exposureMode = value.toString(); sess?.setExposureMode(st.exposureMode) }
                "shutterDenom" -> {
                    val d = (value as? Int) ?: value.toString().toIntOrNull() ?: 50
                    st.shutterDenom = d
                    if (st.exposureMode != "manual") { st.exposureMode = "manual"; sess?.setExposureMode("manual") }
                    sess?.setManualShutter(d)
                }
                "manualIso" -> {
                    st.manualIso = value.toString()
                    if (st.exposureMode != "manual") { st.exposureMode = "manual"; sess?.setExposureMode("manual") }
                    sess?.setManualIso(st.manualIso)
                }
                "isoMax" -> {
                    val m = (value as? Int) ?: value.toString().toIntOrNull() ?: 1600
                    st.isoMax = m
                    sess?.setIsoMax(m)
                }
                "evLabel" -> { st.evLabel = value.toString(); sess?.setEvComp(st.evLabel) }
                "wbMode" -> { st.wbMode = value.toString(); sess?.setWhiteBalance(st.wbMode, st.wbKelvin) }
                "wbKelvin" -> {
                    val k = ((value as? Int) ?: value.toString().toIntOrNull() ?: 5600).coerceIn(2000, 10000)
                    st.wbKelvin = k; st.wbMode = "custom"
                    sess?.setWhiteBalance("custom", k)
                }
                "colorProfile" -> { st.colorProfile = value.toString(); sess?.setColorProfile(st.colorProfile) }
                "audioChannel" -> { st.audioChannel = value.toString(); sess?.setAudioChannel(st.audioChannel) }
            }
            if (sess == null) log(c.id, "SETUP", "Cam ${c.id}: $key = $value")
        }
        onStateChanged?.invoke()
    }

    fun applySetupProfile(cameraId: Int?, profile: SetupProfile) {
        val s = profile.settings
        updateCameraSetting(cameraId, "shootingMode", s.shootingMode)
        updateCameraSetting(cameraId, "resolutionKey", s.resolutionKey)
        updateCameraSetting(cameraId, "fps", s.fps)
        updateCameraSetting(cameraId, "colorProfile", s.colorProfile)
        updateCameraSetting(cameraId, "exposureMode", s.exposureMode)
        if (s.exposureMode == "manual") {
            updateCameraSetting(cameraId, "shutterDenom", s.shutterDenom)
            updateCameraSetting(cameraId, "manualIso", s.manualIso)
        } else {
            updateCameraSetting(cameraId, "isoMax", s.isoMax)
            updateCameraSetting(cameraId, "evLabel", s.evLabel)
        }
        updateCameraSetting(cameraId, "wbMode", s.wbMode)
        if (s.wbMode == "custom") updateCameraSetting(cameraId, "wbKelvin", s.wbKelvin)
        updateCameraSetting(cameraId, "audioChannel", s.audioChannel)
    }

    fun saveCustomSetupProfile(name: String) {
        val st = selectedCamera.settings
        val prof = SetupProfile(
            id = "custom-${System.currentTimeMillis()}",
            name = name.trim(),
            desc = "Özel Tablet Profili",
            builtin = false,
            settings = st.copy()
        )
        setupProfiles.add(prof)
        configStore.saveCustomSetupProfiles(setupProfiles)
        onStateChanged?.invoke()
    }

    fun refreshCameraTelemetry(cameraId: Int) {
        udpSessions[cameraId]?.refreshTelemetry()
    }

    // MARK: - Slider & Timed Motion Controls (Default Cam 4)

    fun captureMotionPoint(which: String) {
        val c = camera(sliderSlotId) ?: return
        val pt = if (which == "B") motion.pointB else motion.pointA
        pt.pan = round(c.pan * 10.0) / 10.0
        pt.tilt = round(c.tilt * 10.0) / 10.0
        pt.zoom = round(c.zoom * 10.0) / 10.0
        if (sliderBle.state.connected) {
            pt.slideCm = round(sliderBle.state.slideCm * 10.0) / 10.0
        }
        log(sliderSlotId, "SLIDER", "Nokta $which Alindi: ${pt.pan}° / ${pt.tilt}° / ${pt.zoom}x · Ray ${pt.slideCm}cm")
        onStateChanged?.invoke()
    }

    fun goToMotionPoint(which: String) {
        val c = camera(sliderSlotId)
        val pt = if (which == "B") motion.pointB else motion.pointA
        if (c != null && c.online) {
            val prevZoom = c.zoom
            c.zoom = pt.zoom
            if (c.isRealHardware) {
                udpSessions[c.id]?.goToPreset(pt.pan, pt.tilt)
                udpSessions[c.id]?.setZoom(pt.zoom, prevZoom)
            } else {
                c.pan = pt.pan
                c.tilt = pt.tilt
            }
        }
        if (sliderBle.state.connected && sliderBle.state.syncWithMotion) {
            sliderBle.moveTo(pt.slideCm)
        }
        onStateChanged?.invoke()
    }

    fun startMotion() {
        CrashReporter.crumb("startMotion(slot=$sliderSlotId)")
        val c = camera(sliderSlotId)
        val hasCam = c != null && c.online
        val hasSlider = sliderBle.state.connected && sliderBle.state.syncWithMotion
        if (!hasCam && !hasSlider) return
        val phase = motion.start(c?.pan ?: 0.0, c?.tilt ?: 0.0)
        if (phase == "aligning_a" && hasSlider) {
            sliderBle.moveTo(motion.pointA.slideCm)
        } else if (phase == "running_ab") {
            if (hasSlider) {
                sliderBle.moveAB(motion.pointA.slideCm, motion.pointB.slideCm, motion.durationSec, motion.easing)
            }
            if (mezoSyncWithMotion) { mezoSyncFiredDir = null; pullMezopan(1) }
            if (motion.autoRecord && c != null && !c.recording) toggleRecord(c.id, true)
        }
        onStateChanged?.invoke()
    }

    fun stopMotion() {
        motion.stop()
        val c = camera(sliderSlotId)
        if (c?.isRealHardware == true) udpSessions[c.id]?.setJoystick(0.0, 0.0)
        motionSentMoving = false
        if (sliderBle.state.connected) sliderBle.stop()
        onStateChanged?.invoke()
    }

    fun applyMotionSetup(setup: MotionEngine.ReadySetup, autoStart: Boolean = false) {
        val c = camera(sliderSlotId)
        val cp = c?.pan ?: 0.0
        val ct = c?.tilt ?: 0.0
        when (setup.mode) {
            "relative_center" -> {
                val half = setup.deltaPan / 2.0
                motion.pointA = MotionEngine.MotionPoint(wrap180(cp - half), ct, setup.pointA.zoom, setup.pointA.slideCm)
                motion.pointB = MotionEngine.MotionPoint(wrap180(cp + half), ct, setup.pointB.zoom, setup.pointB.slideCm)
            }
            "keep_angle_zoom" -> {
                motion.pointA = MotionEngine.MotionPoint(cp, ct, setup.pointA.zoom, setup.pointA.slideCm)
                motion.pointB = MotionEngine.MotionPoint(cp, ct, setup.pointB.zoom, setup.pointB.slideCm)
            }
            else -> {
                motion.pointA = setup.pointA.copy()
                motion.pointB = setup.pointB.copy()
            }
        }
        motion.durationSec = setup.durationSec
        motion.easing = setup.easing
        motion.loopMode = setup.loopMode
        if (autoStart) startMotion() else onStateChanged?.invoke()
    }

    fun pullMezopan(target: Int) {
        val pt = if (target == 2) mezoF2 else mezoF1
        tapFocus(sliderSlotId, pt.first, pt.second)
    }

    private fun wrap180(deg: Double): Double {
        var d = (deg + 180.0) % 360.0
        if (d < 0) d += 360.0
        return d - 180.0
    }

    // MARK: - RtmpSlotListener

    override fun onStreamState(slotId: Int, active: Boolean, peerIp: String?, width: Int, height: Int) {
        val c = camera(slotId) ?: return
        if (!peerIp.isNullOrEmpty() && c.ip == null) {
            c.ip = peerIp
            c.isRealHardware = true
            ensureUdpSession(slotId, peerIp)
        }
        c.streaming = active
        if (width > 0 && height > 0) {
            c.videoWidth = width
            c.videoHeight = height
            c.streamOrientation = if (height > width) DumlCodec.CameraOrientation.PORTRAIT else DumlCodec.CameraOrientation.LANDSCAPE
            c.orientation = effectiveOrientation(c)
        }
        onStateChanged?.invoke()
    }

    override fun onRecordingProgress(slotId: Int, bytes: Long, elapsedSec: Int) {
        camera(slotId)?.let {
            it.tabletRecBytes = bytes
            it.tabletRecSeconds = elapsedSec
        }
        onStateChanged?.invoke()
    }

    override fun onAudioLevel(slotId: Int, level: Double, peak: Double, db: Double) {
        camera(slotId)?.let {
            it.audioLevel = level
            it.audioPeak = peak
            it.audioDb = db
            it.lastAudioAtMs = System.currentTimeMillis()
        }
        onVuUpdated?.invoke(slotId)
    }

    override fun onRtmpLog(slotId: Int, message: String) {
        log(slotId, "RTMP", message)
    }
}
