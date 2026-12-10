package com.pocketquad.studio.studio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.pocketquad.studio.protocol.DjiBleProvisioner
import com.pocketquad.studio.protocol.DjiUdpSession
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.protocol.NetworkInterfaceHelper
import com.pocketquad.studio.video.RtmpIngestManager
import com.pocketquad.studio.video.RtmpSlotListener
import java.util.UUID
import kotlin.math.cos
import kotlin.math.round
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
    val slotLabel: String = "Cam $id",
    var name: String = "Cam $id",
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
    var focusPoint: CameraFocusPoint? = null
)

class CameraStudioModel(private val context: Context) : RtmpSlotListener {
    val cameras: MutableList<StudioCameraState> = (1..4).map { StudioCameraState(it) }.toMutableList()
    var selectedCameraId = 1
    var soloCameraId: Int? = null
    var syncAllControl = false
    var syncedFps = 25
    var demoMode = false
    var tapFocusArmed = false
    var hostIp = "0.0.0.0"

    val presets = mutableListOf(
        GimbalPreset("wide", "Wide", -10.0, -2.0, 1.0),
        GimbalPreset("podium", "Podium", 18.0, 8.0, 2.0),
        GimbalPreset("closeup", "Close-Up", 13.0, 5.0, 2.0)
    )
    val dumlLog = mutableListOf<DumlLogEntry>()

    var onStateChanged: (() -> Unit)? = null
    var onLogUpdated: (() -> Unit)? = null

    val ble = DjiBleProvisioner(context)
    val rtmp = RtmpIngestManager(context, basePort = 1935)

    private val udpSessions = mutableMapOf<Int, DjiUdpSession>()
    private val main = Handler(Looper.getMainLooper())
    private var simTick = 0
    private var lastZoomTxMs = 0L
    private var lastJoyTxMs = 0L

    private val simRunnable = object : Runnable {
        override fun run() {
            simTick += 1
            var changed = false
            for (c in cameras) {
                if (c.online && !c.isRealHardware) {
                    if (c.recording) {
                        c.recSeconds += 1
                        changed = true
                    }
                    if (c.activeTrack) {
                        val t = (simTick + c.id) * 0.4
                        c.trackBox.x = (0.5 + sin(t) * 0.08).coerceIn(0.2, 0.8)
                        c.trackBox.y = (0.45 + cos(t * 0.8) * 0.05).coerceIn(0.25, 0.75)
                        changed = true
                    }
                }
            }
            if (changed) onStateChanged?.invoke()
            main.postDelayed(this, 1000L)
        }
    }

    init {
        rtmp.listener = this
        ble.onDumlLog = { label, pkt ->
            log(null, "BLE", label, DumlCodec.formatHex(pkt))
        }
        refreshHostIp()
        main.postDelayed(simRunnable, 1000L)
    }

    fun release() {
        main.removeCallbacks(simRunnable)
        rtmp.stopAll()
        udpSessions.values.forEach { it.close() }
        udpSessions.clear()
    }

    fun refreshHostIp() {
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
        dumlLog.add(0, DumlLogEntry(slotId = slotId, transport = transport, label = label, hex = hex))
        if (dumlLog.size > 60) dumlLog.subList(60, dumlLog.size).clear()
        onLogUpdated?.invoke()
    }

    fun attachSurface(slotId: Int, surface: Surface?) {
        rtmp.attachSurface(slotId, surface)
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
                    c.name = names[i]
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
            }
        }
        onStateChanged?.invoke()
    }

    fun connectRealCamera(slotId: Int, name: String, model: String, manualIp: String?) {
        refreshHostIp()
        rtmp.ensureListener(slotId)
        val c = camera(slotId) ?: return
        c.online = true
        c.isRealHardware = true
        c.name = name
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
        udpSessions.remove(slotId)?.close()
        rtmp.stopLocalRecording(slotId, null)
        val c = camera(slotId) ?: return
        c.online = false
        c.isRealHardware = false
        c.streaming = false
        c.recording = false
        c.tabletRecording = false
        c.activeTrack = false
        c.ip = null
        if (soloCameraId == slotId) soloCameraId = null
        onStateChanged?.invoke()
    }

    private fun ensureUdpSession(slotId: Int, ip: String) {
        val existing = udpSessions[slotId]
        if (existing != null && existing.ip == ip) return
        existing?.close()

        val sess = DjiUdpSession(slotId, ip)
        sess.onLog = { sId, transport, label, hex -> log(sId, transport, label, hex) }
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

    // MARK: - Actions

    fun setJoystick(panNorm: Double, tiltNorm: Double) {
        val now = System.currentTimeMillis()
        val neutral = kotlin.math.abs(panNorm) <= 0.02 && kotlin.math.abs(tiltNorm) <= 0.02
        if (!neutral && (now - lastJoyTxMs) < 45L) return
        lastJoyTxMs = now

        var simMoved = false
        for (c in targetCameras()) {
            if (c.isRealHardware) {
                udpSessions[c.id]?.setJoystick(panNorm, tiltNorm)
            } else {
                c.pan = (c.pan + panNorm * 2.5).coerceIn(-160.0, 160.0)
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

    override fun onRtmpLog(slotId: Int, message: String) {
        log(slotId, "RTMP", message)
    }
}
