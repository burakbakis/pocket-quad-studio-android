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
import com.pocketquad.studio.protocol.DiscoveredBleCamera
import com.pocketquad.studio.protocol.DjiUdpSession
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.protocol.EdelkroneSliderBle
import com.pocketquad.studio.protocol.NetworkInterfaceHelper
import com.pocketquad.studio.protocol.SetupCodec
import com.pocketquad.studio.video.RtmpIngestManager
import com.pocketquad.studio.video.RtmpSlotListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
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
    var slotLabel: String = if (id == 3) "Seyirci" else "Cam $id",
    var name: String = if (id == 3) "Seyirci" else "Cam $id",
    var customName: String? = null,
    var deviceName: String? = null,
    var model: String = if (id == 4) "P4 PRO" else "P3",
    var isRealHardware: Boolean = false,
    var online: Boolean = false,
    var streaming: Boolean = false,
    var mac: String? = null,
    var rssi: Int? = null,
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
    @Volatile var manualDisconnect: Boolean = false,
    @Volatile var reconnecting: Boolean = false,
    @Volatile var streamingLostAtMs: Long = 0L,
    var lastUdpRetryAtMs: Long = 0L,
    var lastFullReconnectAtMs: Long = 0L,
    var lastRecHealAtMs: Long = 0L,
    var recCommandSentAtMs: Long = 0L,
    var lastStreamPauseLogMs: Long = 0L,
    val settings: CameraSettings = CameraSettings()
)

class CameraStudioModel(private val context: Context) : RtmpSlotListener {
    val configStore = StudioConfigStore(context)
    val cameras: MutableList<StudioCameraState> = (1..4).map { StudioCameraState(it) }.toMutableList()
    var selectedCameraId = 1
    var soloCameraId: Int? = null
    var syncAllControl = false
    var syncedFps = configStore.loadInt("syncedFps", 25)
    var ssid: String = configStore.loadString("ssid", "")
    var screenFormat: String = configStore.loadString("screenFormat", "16:9")
    var qualityTier: String = configStore.loadString("qualityTier", "1080p_8m")
    var sdResolution: String = configStore.loadString("sdResolution", "4k").let {
        if (it in listOf("1080p", "2.7k", "4k")) it else "4k"
    }
    var streamBitrateKbps: Int = bitrateForTier(qualityTier)
    var streamResolution: String = resForTier(qualityTier)
    var dumlEnabled: Boolean = configStore.loadBoolean("dumlEnabled", true)
    @Volatile var desiredSdRecording: Boolean = false
    var cameraPowerSave: Boolean = false
        private set
    var lockPattern: List<Int> = configStore.loadLockPattern()
    var lastSessionName: String? = configStore.loadString("lastSessionName", "").ifBlank { null }
    var takipLockPan: Boolean = false
    var takipLockTilt: Boolean = false

    var autoRejiEnabled: Boolean = false
    var autoRejiTargetSec: Int = 10
    var autoRejiMaxHoldSec: Int = 18
    var autoRejiSilenceDb: Double = -42.0
    var autoRejiMinPauseMs: Int = 320
    var autoRejiHoldElapsedSec: Double = 0.0
    private var autoRejiSilenceAccMs: Long = 0L
    var autoRejiPhase: String = "idle"
    private val autoRejiBag = mutableListOf<Int>()

    data class RejiMarker(val id: String, val label: String, val note: String, val cameraId: Int, val atMs: Long)
    data class RejiCut(val cameraId: Int, val atMs: Long)
    data class KnownBleDevice(
        var id: String,
        var name: String,
        var model: String,
        var mac: String,
        var rssi: Int = -65,
        var status: String = "offline",
        var assignedSlot: Int? = null,
        var ip: String? = null
    )

    val rejiMarkers = CopyOnWriteArrayList<RejiMarker>()
    val rejiCuts = CopyOnWriteArrayList<RejiCut>()
    val knownBleDevices = CopyOnWriteArrayList<KnownBleDevice>()
    private var rejiSessionStartMs: Long = System.currentTimeMillis()
    private var rejiSessionEndMs: Long = 0L
    private var rejiSessionDir: File? = null
    private var rejiXmlFileName: String? = null

    var demoMode = false
    var tapFocusArmed = false
    var hostIp = "127.0.0.1"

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
    var onVuEvent: ((Int, Double, Double, Double) -> Unit)? = null
    var onLogUpdated: (() -> Unit)? = null
    var onDumlEvent: ((DumlLogEntry) -> Unit)? = null
    var onToast: ((String) -> Unit)? = null
    var onCaptureBitmapRequest: ((Int) -> Bitmap?)? = null
    var onNeedCameraReconnect: ((StudioCameraState) -> Unit)? = null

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
    private val manualResolutionOverride = mutableSetOf<Int>()
    private val lastEnforce4kMs = mutableMapOf<Int, Long>()
    private val formatEnforcedSlots = mutableSetOf<Int>()
    private val main = Handler(Looper.getMainLooper())
    private var simTick = 0
    private var lastZoomTxMs = 0L
    private var lastJoyTxMs = 0L
    private var motionSentMoving = false

    // 20 Hz unified motion + telemetry/sim tick
    private val stepRunnable = object : Runnable {
        override fun run() {
            try {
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
                    val sendPan = if (motion.panLocked || !motion.ptzEnabled) 0.0 else out.panNorm
                    val sendTilt = if (motion.tiltLocked || !motion.ptzEnabled) 0.0 else out.tiltNorm
                    val sendMoving = abs(sendPan) > 0.002 || abs(sendTilt) > 0.002
                    if (sess?.ready == true) {
                        if (sendMoving) {
                            sess.setJoystick(sendPan, sendTilt)
                            motionSentMoving = true
                        } else if (motionSentMoving) {
                            sess.setJoystick(0.0, 0.0)
                            motionSentMoving = false
                        }
                    } else if (!sCam.isRealHardware) {
                        sCam.pan = wrap180(sCam.pan + sendPan * motion.panScaleDegSec * 0.05)
                        sCam.tilt = (sCam.tilt + sendTilt * motion.tiltScaleDegSec * 0.05).coerceIn(-45.0, 45.0)
                    }
                    if (!moving && motionSentMoving && sess?.ready == true) {
                        sess.setJoystick(0.0, 0.0)
                        motionSentMoving = false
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

            // Auto-Reji speech-pause camera switcher
            if (stepAutoReji(0.05)) changed = true

            // Watchdog (~3.5s): recover dropped UDP control or disconnected BLE cameras without stopping SD recording
            if (simTick % 70 == 0) {
                checkDeviceConnections()
            }

            // 1 Hz simulation counters + demo VU
            if (simTick % 20 == 0) {
                for (c in cameras) {
                    if (!c.online) continue
                    if (c.tabletRecording) { c.tabletRecSeconds += 1; changed = true }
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
                        onVuEvent?.invoke(c.id, c.audioLevel, c.audioPeak, c.audioDb)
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
                        onVuEvent?.invoke(c.id, c.audioLevel, c.audioPeak, c.audioDb)
                    }
                }
            }

                if (changed) onStateChanged?.invoke()
            } catch (t: Throwable) {
                CrashReporter.crumb("stepRunnable err: ${t.message}")
            }
            main.postDelayed(this, 50L)
        }
    }

    init {
        val savedDir = configStore.loadString("recordingsDir", "")
        if (savedDir.isNotBlank()) {
            val norm = savedDir.replace('\\', '/').trimEnd('/')
            if (android.os.Build.VERSION.SDK_INT >= 29 && norm.endsWith("/Movies/PocketQuadStudio")) {
                val dlDir = com.pocketquad.studio.video.RtmpIngestManager.defaultRecordingsRoot(context)
                rtmp.setRecordingsDir(dlDir.absolutePath)
                saveStudioPrefs()
            } else {
                rtmp.setRecordingsDir(savedDir)
            }
        }
        loadKnownBleDevices()
        for (c in cameras) {
            val savedName = cameraNames[c.id]?.trim()
            if (!savedName.isNullOrEmpty()) {
                c.customName = savedName
                c.slotLabel = savedName
                c.name = savedName
            }
            rtmp.ensureListener(c.id)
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
        CrashReporter.crumb("[$transport${if (slotId != null) ":K$slotId" else ""}] $label${if (hex.isNotBlank()) " ${hex.take(48)}" else ""}")
        if (!dumlEnabled) return
        val entry = DumlLogEntry(slotId = slotId, transport = transport, label = label, hex = hex)
        main.post {
            dumlLog.add(0, entry)
            if (dumlLog.size > 60) {
                while (dumlLog.size > 60) dumlLog.removeAt(dumlLog.size - 1)
            }
            onLogUpdated?.invoke()
            onDumlEvent?.invoke(entry)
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
            c.slotLabel = if (slotId == 3) "Seyirci" else "Cam $slotId"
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

    fun resolveSdResolutionKey(format: String = screenFormat, sdRes: String = sdResolution): String {
        val tier = if (sdRes in listOf("1080p", "2.7k", "4k")) sdRes else "4k"
        return when (tier) {
            "1080p" -> if (format == "9:16") "1080p_9_16" else "1080p_16_9"
            "2.7k" -> if (format == "9:16") "2.7k_9_16" else "2.7k_16_9"
            else -> if (format == "9:16") "3k_9_16" else "4k_16_9"
        }
    }

    fun maxSdResolutionKey(): String = resolveSdResolutionKey(screenFormat, sdResolution)

    fun connectRealCamera(slotId: Int, name: String, model: String, manualIp: String?) {
        CrashReporter.crumb("connectRealCamera(slot=$slotId, ip=$manualIp)")
        refreshHostIp()
        rtmp.ensureListener(slotId)
        val c = camera(slotId) ?: return
        manualResolutionOverride.remove(slotId)
        formatEnforcedSlots.remove(slotId)
        c.manualDisconnect = false
        c.reconnecting = false
        c.streamingLostAtMs = 0L
        c.lastFullReconnectAtMs = System.currentTimeMillis()
        c.online = true
        c.isRealHardware = true
        c.deviceName = name
        c.name = c.customName ?: name
        c.model = model
        c.rtmpUrl = rtmp.rtmpUrl(hostIp, slotId)
        c.targetFps = syncedFps
        c.liveFps = syncedFps
        if (!c.recording) {
            c.settings.shootingMode = "video"
            c.settings.resolutionKey = maxSdResolutionKey()
        }
        c.settings.fps = syncedFps
        val cleanIp = manualIp?.trim()
        if (!cleanIp.isNullOrEmpty()) c.ip = cleanIp
        selectedCameraId = slotId
        if (!c.ip.isNullOrEmpty()) ensureUdpSession(slotId, c.ip!!)
        onStateChanged?.invoke()
    }

    fun disconnectCamera(slotId: Int) {
        CrashReporter.crumb("disconnectCamera($slotId)")
        manualResolutionOverride.remove(slotId)
        lastEnforce4kMs.remove(slotId)
        formatEnforcedSlots.remove(slotId)
        udpSessions.remove(slotId)?.close()
        rtmp.stopLocalRecording(slotId, null)
        rtmp.setAudioMonitored(slotId, false)
        val c = camera(slotId) ?: return
        c.manualDisconnect = true
        c.reconnecting = false
        c.streamingLostAtMs = 0L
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

    private fun checkDeviceConnections() {
        val now = System.currentTimeMillis()
        for (c in cameras) {
            if (!c.online || !c.isRealHardware || c.manualDisconnect) continue
            val sess = udpSessions[c.id]
            // Non-destructive UDP/9004 recovery never stops active SD recording
            if (!c.ip.isNullOrBlank() && (sess == null || sess.closed)) {
                if (now - c.lastUdpRetryAtMs >= 3500L) {
                    c.lastUdpRetryAtMs = now
                    log(c.id, "UDP:WATCHDOG", "${c.name} UDP kontrolu koptu — SD kayit korunarak yeniden baglaniliyor (${c.ip})")
                    ensureUdpSession(c.id, c.ip!!)
                }
            }
            val streamLostLong = !c.streaming && c.streamingLostAtMs > 0L && (now - c.streamingLostAtMs >= 8500L)
            val udpDownLong = sess == null || !sess.ready
            if (streamLostLong || (!c.streaming && udpDownLong)) {
                // CRITICAL: Never send BLE PrepareStage1 / ConnectToWiFi / ConfigureStreaming while SD card
                // recording is active — Pocket 3 stops/splits its SD recording when livestream provisioning runs!
                if (desiredSdRecording || c.recording) {
                    c.reconnecting = false
                    if (now - c.lastStreamPauseLogMs >= 45000L) {
                        c.lastStreamPauseLogMs = now
                        log(c.id, "SD-PROTECT", "K${c.id} canli akis koptu — SD kaydi kesmemek icin BLE sifirlama devre disi")
                    }
                    continue
                }
                if (!c.mac.isNullOrBlank() && !c.reconnecting && onNeedCameraReconnect != null) {
                    if (now - c.lastFullReconnectAtMs >= 18000L) {
                        c.lastFullReconnectAtMs = now
                        c.reconnecting = true
                        onStateChanged?.invoke()
                        onNeedCameraReconnect?.invoke(c)
                    }
                }
            }
        }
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
                if (desiredSdRecording && !rec && !it.manualDisconnect) {
                    val now = System.currentTimeMillis()
                    if (now - it.recCommandSentAtMs >= 3000L && now - it.lastRecHealAtMs >= 3000L) {
                        it.lastRecHealAtMs = now
                        it.recCommandSentAtMs = now
                        log(slotId, "SYNC-REC", "K$slotId kayit kapali gorundu — yeniden baslatiliyor")
                        sess.setRecording(true)
                    }
                }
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
        sess.onReady = {
            val targetRes = maxSdResolutionKey()
            camera(slotId)?.let { c ->
                c.reconnecting = false
                // Do not send setShootingMode / setVideoFormat while desiredSdRecording or active recording:
                // sending 02/E1 or 02/18 interrupts/splits active Pocket 3 SD recording.
                if (!desiredSdRecording && !c.recording) {
                    c.settings.shootingMode = "video"
                    if (!manualResolutionOverride.contains(slotId)) {
                        c.settings.resolutionKey = targetRes
                    }
                    c.settings.fps = syncedFps
                    sess.setShootingMode(c.settings.shootingMode)
                    sess.setVideoFormat(c.settings.resolutionKey, syncedFps)
                    log(slotId, "SD-INIT", "Cam $slotId -> ${c.settings.resolutionKey} @ ${syncedFps}p")
                }
                if (desiredSdRecording && !c.manualDisconnect) {
                    main.postDelayed({
                        if (c.online && desiredSdRecording && !sess.closed && !c.manualDisconnect &&
                            sess.lastReportedRecording == false && !c.recording
                        ) {
                            c.recCommandSentAtMs = System.currentTimeMillis()
                            log(slotId, "SYNC-REC", "Cam $slotId UDP hazir (telemetri rec=kapali) — kayda aliniyor")
                            sess.setRecording(true)
                            c.recording = true
                            onStateChanged?.invoke()
                        }
                    }, 1800L)
                }
            }
            onStateChanged?.invoke()
        }
        sess.onVideoParam = { resKey, fpsVal ->
            camera(slotId)?.let { c ->
                val targetRes = maxSdResolutionKey()
                if (!formatEnforcedSlots.contains(slotId) && !manualResolutionOverride.contains(slotId) &&
                    !desiredSdRecording && resKey != null && resKey != targetRes && !c.recording
                ) {
                    formatEnforcedSlots.add(slotId)
                    lastEnforce4kMs[slotId] = System.currentTimeMillis()
                    c.settings.resolutionKey = targetRes
                    sess.setVideoFormat(targetRes, c.settings.fps)
                    log(slotId, "SD-LOCK", "Cam $slotId ($resKey -> $targetRes)")
                } else {
                    if (resKey != null) c.settings.resolutionKey = resKey
                }
                if (fpsVal != null) c.settings.fps = fpsVal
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
        setSpeakerPreset(slotKey, null, null, null, null)
    }

    fun setSpeakerPreset(
        slotKey: String,
        panOverride: Double? = null,
        tiltOverride: Double? = null,
        zoomOverride: Double? = null,
        thumbnailDataUrl: String? = null
    ) {
        CrashReporter.crumb("setSpeakerPreset($slotKey)")
        val key = if (slotKey.uppercase() in listOf("A", "B", "C", "D")) slotKey.uppercase() else "A"
        val cam2 = camera(2) ?: return
        val thumbPath = if (!thumbnailDataUrl.isNullOrBlank() && thumbnailDataUrl.startsWith("data:image/")) {
            configStore.saveSpeakerThumbnailDataUrl(key, thumbnailDataUrl) ?: speakerPresets[key]?.thumbnailPath
        } else {
            val rtmpBmp = rtmp.latestJpeg(2)?.let { jpg ->
                try { android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.size) } catch (_: Throwable) { null }
            }
            val liveBmp = onCaptureBitmapRequest?.invoke(2) ?: rtmpBmp ?: renderFallbackSnapshot(cam2)
            configStore.saveSpeakerThumbnail(key, liveBmp) ?: speakerPresets[key]?.thumbnailPath
        }
        val preset = SpeakerPreset(
            key = key,
            pan = round((panOverride ?: cam2.pan) * 10.0) / 10.0,
            tilt = round((tiltOverride ?: cam2.tilt) * 10.0) / 10.0,
            zoom = round((zoomOverride ?: cam2.zoom) * 10.0) / 10.0,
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
            val targetPan = if (takipLockPan) cam2.pan else preset.pan
            val targetTilt = if (takipLockTilt) cam2.tilt else preset.tilt
            val prevZoom = cam2.zoom
            cam2.zoom = preset.zoom
            if (cam2.isRealHardware) {
                udpSessions[2]?.goToPreset(targetPan, targetTilt)
                udpSessions[2]?.setZoom(preset.zoom, prevZoom)
            } else {
                cam2.pan = targetPan
                cam2.tilt = targetTilt
            }
        }
        log(2, "CAM2:PRESET", "Cam 2 -> Konusmaci $key (${preset.pan}° / ${preset.tilt}° / ${preset.zoom}x)")
        onStateChanged?.invoke()
    }

    fun setTakipLock(pan: Boolean? = null, tilt: Boolean? = null) {
        if (pan != null) takipLockPan = pan
        if (tilt != null) takipLockTilt = tilt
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
            val lockRay = (c.id == sliderSlotId)
            val isTakip = (c.id == 2)
            val effPan = if ((lockRay && motion.panLocked) || (isTakip && takipLockPan)) 0.0 else panNorm
            val effTilt = if ((lockRay && motion.tiltLocked) || (isTakip && takipLockTilt)) 0.0 else tiltNorm
            if (c.isRealHardware) {
                udpSessions[c.id]?.setJoystick(effPan, effTilt)
            } else {
                c.pan = wrap180(c.pan + effPan * 2.5)
                c.tilt = (c.tilt + effTilt * 1.8).coerceIn(-45.0, 45.0)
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

    fun toggleRecord(cameraId: Int, force: Boolean? = null, fromPatternLock: Boolean = false) {
        CrashReporter.crumb("toggleRecord($cameraId, $force, lock=$fromPatternLock)")
        val c = camera(cameraId) ?: return
        if (!c.online) return
        val next = force ?: !c.recording
        if (c.recording && !next && !fromPatternLock) {
            log(cameraId, "LOCK", "K$cameraId SD kayit kilitli — durdurmak icin Desen Kilidi gerekli")
            onStateChanged?.invoke()
            return
        }
        if (next) {
            val targetRes = maxSdResolutionKey()
            val sess = if (c.isRealHardware) udpSessions[c.id] else null
            val needsFormatSwitch = c.isRealHardware &&
                (c.settings.shootingMode != "video" || c.settings.resolutionKey != targetRes)
            c.settings.shootingMode = "video"
            c.settings.resolutionKey = targetRes
            if (needsFormatSwitch && sess != null) {
                sess.setShootingMode("video")
                sess.setVideoFormat(targetRes, syncedFps)
                c.recording = true
                c.recSeconds = 0
                c.recCommandSentAtMs = System.currentTimeMillis()
                onStateChanged?.invoke()
                main.postDelayed({ sess.setRecording(true) }, 1050L)
                return
            }
        }
        c.recording = next
        if (next) c.recSeconds = 0
        c.recCommandSentAtMs = System.currentTimeMillis()
        if (c.isRealHardware) udpSessions[c.id]?.setRecording(next)
        onStateChanged?.invoke()
    }

    private fun fireRecordSync(slotIds: List<Int>, start: Boolean) {
        if (slotIds.isEmpty()) return
        val realSessions = mutableListOf<DjiUdpSession>()
        val nowMs = System.currentTimeMillis()
        for (id in slotIds) {
            val c = camera(id) ?: continue
            if (!c.online) continue
            c.recording = start
            if (start) c.recSeconds = 0
            c.recCommandSentAtMs = nowMs
            if (c.isRealHardware) {
                val sess = udpSessions[id]
                if (sess != null) realSessions.add(sess)
                else log(id, "REC-WARN", "K$id UDP oturumu henuz hazir degil")
            }
        }
        if (realSessions.isNotEmpty()) {
            val gate = java.util.concurrent.CountDownLatch(1)
            for (sess in realSessions) {
                Thread({
                    try { gate.await(50, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
                    sess.setRecording(start)
                }, "sync-rec-${sess.slotId}").start()
            }
            gate.countDown()
        }
        val act = if (start) "ESZAMANLI BASLAT" else "ESZAMANLI DURDUR"
        CrashReporter.crumb("SYNC-REC $act slots=${slotIds.joinToString(",")}")
        log(null, "SYNC-REC", "$act -> K${slotIds.joinToString(", K")}")
        onStateChanged?.invoke()
    }

    fun toggleRecordAll(forceState: Boolean? = null, fromPatternLock: Boolean = false) {
        val online = cameras.filter { it.online }
        if (online.isEmpty()) return
        val start = forceState ?: online.any { !it.recording }
        if (!start && !fromPatternLock) {
            log(null, "LOCK", "Kamera SD kayitlari kilitli — durdurmak icin Desen Kilidini acin")
            onStateChanged?.invoke()
            return
        }
        desiredSdRecording = start
        if (start) {
            val targetRes = maxSdResolutionKey()
            var needWaitForFormat = false
            val targets = online.filter { !it.recording }
            if (targets.isEmpty()) return
            for (c in targets) {
                val sess = if (c.isRealHardware) udpSessions[c.id] else null
                val wrongRes = c.settings.shootingMode != "video" || c.settings.resolutionKey != targetRes
                c.settings.shootingMode = "video"
                c.settings.resolutionKey = targetRes
                if (c.isRealHardware && sess != null && wrongRes) {
                    needWaitForFormat = true
                    sess.setShootingMode("video")
                    sess.setVideoFormat(targetRes, syncedFps)
                }
            }
            val ids = targets.map { it.id }
            if (needWaitForFormat) {
                log(null, "SD-SYNC", "Kameralar ${sdResolution.uppercase()} ($targetRes) moduna aliniyor, senkron kayit basliyor...")
                onStateChanged?.invoke()
                main.postDelayed({ fireRecordSync(ids, true) }, 1050L)
            } else {
                fireRecordSync(ids, true)
            }
        } else {
            val recIds = online.filter { it.recording }.map { it.id }
            fireRecordSync(recIds, false)
        }
    }

    fun lockStopAll() {
        desiredSdRecording = false
        val recIds = cameras.filter { it.online && it.recording }.map { it.id }
        if (recIds.isNotEmpty()) {
            fireRecordSync(recIds, false)
        }
        if (cameras.any { it.online && it.tabletRecording }) {
            togglePcRecordAll()
        }
        log(null, "LOCK", "Desen kilidi acildi — Tum kayitlar eszamanli durduruldu")
        onStateChanged?.invoke()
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
                if (c.isRealHardware) udpSessions[c.id]?.setVideoFormat(c.settings.resolutionKey, valid)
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
                    manualResolutionOverride.add(c.id)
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
        CrashReporter.crumb("onStreamState(slot=$slotId, active=$active, ip=$peerIp, ${width}x${height})")
        val c = camera(slotId) ?: return
        if (!peerIp.isNullOrEmpty() && c.ip == null) {
            c.ip = peerIp
            c.isRealHardware = true
            ensureUdpSession(slotId, peerIp)
        }
        if (active) {
            c.streamingLostAtMs = 0L
            c.reconnecting = false
        } else if (c.streaming || c.streamingLostAtMs == 0L) {
            c.streamingLostAtMs = System.currentTimeMillis()
        }
        c.streaming = active
        if (active && !c.online) c.online = true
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
        onVuEvent?.invoke(slotId, level, peak, db)
    }

    override fun onRtmpLog(slotId: Int, message: String) {
        log(slotId, "RTMP", message)
    }

    // MARK: - Unified 7-Screen Extensions (ISO, Reji XML, Auto-Reji, PowerSave, MAC Slots, Snapshot JSON)

    fun selectCamera(slotId: Int, fromAutoReji: Boolean = false) {
        if (slotId in 1..4 && selectedCameraId != slotId) {
            selectedCameraId = slotId
            rejiCuts.add(RejiCut(slotId, System.currentTimeMillis()))
            if (autoRejiEnabled) {
                autoRejiHoldElapsedSec = 0.0
                autoRejiSilenceAccMs = 0L
                autoRejiPhase = if (onlineAutoRejiIds().size >= 2) "holding" else "waiting_cams"
            }
            if (fromAutoReji) log(slotId, "AUTO-REJİ", "Otomatik Geçiş -> K$slotId")
            onStateChanged?.invoke()
        }
    }

    fun setCameraPowerSave(enabled: Boolean) {
        cameraPowerSave = enabled
        for (c in cameras) {
            if (c.online && c.isRealHardware) {
                udpSessions[c.id]?.setGimbalSuspend(enabled)
            }
        }
        log(null, "STUDIO", if (enabled) "Güç Tasarrufu AÇIK (OLED uyku)" else "Güç Tasarrufu KAPALI")
        onStateChanged?.invoke()
    }

    fun setFormatAndQuality(screenFormatArg: String? = null, qualityTierArg: String? = null, sdResolutionArg: String? = null) {
        CrashReporter.crumb("formatAndQuality(fmt=$screenFormatArg, q=$qualityTierArg, sd=$sdResolutionArg)")
        if (screenFormatArg == "9:16" || screenFormatArg == "16:9") {
            screenFormat = screenFormatArg
        }
        if (sdResolutionArg in listOf("1080p", "2.7k", "4k")) {
            sdResolution = sdResolutionArg!!
        }
        if (!qualityTierArg.isNullOrBlank()) {
            qualityTier = qualityTierArg
            streamBitrateKbps = bitrateForTier(qualityTierArg)
            streamResolution = resForTier(qualityTierArg)
        }
        val resKey = maxSdResolutionKey()
        for (c in cameras) {
            manualResolutionOverride.remove(c.id)
            formatEnforcedSlots.remove(c.id)
            if (!c.recording) {
                c.settings.shootingMode = "video"
                c.settings.resolutionKey = resKey
                if (c.online && c.isRealHardware) {
                    udpSessions[c.id]?.setShootingMode("video")
                    udpSessions[c.id]?.setVideoFormat(resKey, syncedFps)
                }
            }
        }
        saveStudioPrefs()
        val sdLabel = when (sdResolution) {
            "1080p" -> "1080p"
            "2.7k" -> "2.7K"
            else -> if (screenFormat == "16:9") "4K" else "3K"
        }
        log(null, "STUDIO", "Format/Kalite -> $screenFormat • SD:$sdLabel ($resKey) • ISO $streamResolution ${streamBitrateKbps / 1000} MB")
        onStateChanged?.invoke()
    }

    fun setAutoReji(enabled: Boolean? = null, targetSec: Int? = null, maxHoldSec: Int? = null) {
        val prev = autoRejiEnabled
        if (enabled != null) autoRejiEnabled = enabled
        if (targetSec != null) autoRejiTargetSec = targetSec.coerceIn(2, 60)
        if (maxHoldSec != null) autoRejiMaxHoldSec = maxHoldSec.coerceIn(autoRejiTargetSec + 1, 90)
        if (autoRejiEnabled && !prev) {
            autoRejiHoldElapsedSec = 0.0
            autoRejiSilenceAccMs = 0L
            autoRejiBag.clear()
            autoRejiPhase = if (onlineAutoRejiIds().size >= 2) "holding" else "waiting_cams"
            log(null, "AUTO-REJİ", "Otomatik Reji AÇIK (${autoRejiTargetSec}s hedef)")
        } else if (!autoRejiEnabled && prev) {
            autoRejiHoldElapsedSec = 0.0
            autoRejiSilenceAccMs = 0L
            autoRejiPhase = "idle"
            log(null, "AUTO-REJİ", "Otomatik Reji KAPALI")
        }
        onStateChanged?.invoke()
    }

    private fun onlineAutoRejiIds(): List<Int> = cameras.filter { it.online && it.id != 3 }.map { it.id }

    private fun stepAutoReji(dt: Double): Boolean {
        if (!autoRejiEnabled) return false
        val onlineIds = onlineAutoRejiIds()
        if (onlineIds.size < 2) {
            val ch = autoRejiPhase != "waiting_cams"
            autoRejiPhase = "waiting_cams"
            autoRejiHoldElapsedSec = 0.0
            autoRejiSilenceAccMs = 0L
            return ch
        }
        val prevPhase = autoRejiPhase
        val prevSecInt = (autoRejiHoldElapsedSec * 2.0).toInt()
        autoRejiHoldElapsedSec += dt
        if (autoRejiHoldElapsedSec < autoRejiTargetSec) {
            autoRejiPhase = "holding"
            autoRejiSilenceAccMs = 0L
            return prevPhase != autoRejiPhase || prevSecInt != (autoRejiHoldElapsedSec * 2.0).toInt()
        }
        val activeCam = camera(selectedCameraId)
        val speechDb = activeCam?.audioDb ?: -60.0
        if (speechDb <= autoRejiSilenceDb) autoRejiSilenceAccMs += (dt * 1000.0).toLong() else autoRejiSilenceAccMs = 0L
        if (autoRejiSilenceAccMs >= autoRejiMinPauseMs || autoRejiHoldElapsedSec >= autoRejiMaxHoldSec) {
            val candidates = onlineIds.filter { it != selectedCameraId }
            var bag = autoRejiBag.filter { it in candidates }.toMutableList()
            if (bag.isEmpty()) bag = candidates.shuffled().toMutableList()
            val nextId = bag.removeAt(0)
            autoRejiBag.clear()
            autoRejiBag.addAll(bag)
            selectCamera(nextId, fromAutoReji = true)
            return true
        }
        autoRejiPhase = "armed_pause"
        return prevPhase != "armed_pause" || prevSecInt != (autoRejiHoldElapsedSec * 2.0).toInt()
    }

    fun togglePcRecordAll() {
        val online = cameras.filter { it.online }
        if (online.isEmpty()) return
        val anyIso = online.any { it.tabletRecording }
        if (!anyIso) {
            val stamp = SimpleDateFormat("yyyy_MM_dd_HHmm", Locale.US).format(Date())
            val sessName = "iso_kayit_$stamp"
            val sessDir = File(rtmp.recordingsDir, sessName).apply { mkdirs() }
            rejiSessionDir = sessDir
            rejiSessionStartMs = System.currentTimeMillis()
            rejiSessionEndMs = 0L
            rejiXmlFileName = "reji_$stamp.xml"
            rejiCuts.clear()
            rejiCuts.add(RejiCut(selectedCameraId, rejiSessionStartMs))
            rejiMarkers.clear()
            lastSessionName = sessName
            saveStudioPrefs()
            for (c in online) {
                rtmp.startLocalRecording(c.id, "K${c.id}_${c.name}", sessDir) { file ->
                    c.tabletRecording = (file != null)
                    c.tabletRecBytes = 0L
                    c.tabletRecSeconds = 0
                    onStateChanged?.invoke()
                }
            }
            log(null, "ISO-REC", "ISO Oturumu baslatildi: $sessName")
        } else {
            rejiSessionEndMs = System.currentTimeMillis()
            for (c in online) {
                if (c.tabletRecording) {
                    rtmp.stopLocalRecording(c.id) {
                        c.tabletRecording = false
                        onStateChanged?.invoke()
                    }
                }
            }
            val xmlOut = exportRejiXml(rejiSessionDir?.absolutePath)
            log(null, "ISO-REC", "ISO Kayit & Reji XML kaydedildi: ${xmlOut.optString("filePath", lastSessionName ?: "")}")
        }
        onStateChanged?.invoke()
    }

    fun addRejiMarker(label: String = "Marker", note: String = "", cameraId: Int? = null): RejiMarker {
        val cid = cameraId ?: selectedCameraId
        val m = RejiMarker(UUID.randomUUID().toString(), label, note, cid, System.currentTimeMillis())
        rejiMarkers.add(m)
        onStateChanged?.invoke()
        return m
    }

    fun exportRejiXml(targetDirPath: String? = null): JSONObject {
        val dir = if (!targetDirPath.isNullOrBlank()) File(targetDirPath) else (rejiSessionDir ?: rtmp.recordingsDir)
        val fileName = rejiXmlFileName ?: "reji_${SimpleDateFormat("yyyy_MM_dd_HHmm", Locale.US).format(Date())}.xml"
        val fps = syncedFps
        val w = if (screenFormat == "9:16") 1080 else 1920
        val h = if (screenFormat == "9:16") 1920 else 1080
        val startMs = rejiSessionStartMs
        val endMs = if (rejiSessionEndMs > startMs) rejiSessionEndMs else System.currentTimeMillis()
        val totalFrames = maxOf(fps * 5L, ((endMs - startMs) * fps) / 1000L)
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE xmeml>\n<xmeml version=\"4\">\n<sequence id=\"quad-reji\">\n")
        sb.append("<name>${lastSessionName ?: "PocketQuadReji"}</name>\n")
        sb.append("<duration>$totalFrames</duration>\n<rate><timebase>$fps</timebase><ntsc>FALSE</ntsc></rate>\n")
        sb.append("<media><video><format><samplecharacteristics><width>$w</width><height>$h</height></samplecharacteristics></format>\n<track>\n")
        val cuts = if (rejiCuts.isEmpty()) listOf(RejiCut(selectedCameraId, startMs)) else rejiCuts.toList()
        for (i in cuts.indices) {
            val cut = cuts[i]
            val nextAt = if (i + 1 < cuts.size) cuts[i + 1].atMs else endMs
            val sF = maxOf(0L, ((cut.atMs - startMs) * fps) / 1000L)
            val eF = maxOf(sF + 1L, ((nextAt - startMs) * fps) / 1000L)
            sb.append("<clipitem id=\"cut-$i\"><name>${if (cut.cameraId == 3) "SEYİRCİ (K3)" else "K${cut.cameraId}"}</name><start>$sF</start><end>$eF</end><in>$sF</in><out>$eF</out></clipitem>\n")
        }
        sb.append("</track></video></media>\n")
        for (m in rejiMarkers) {
            val f = maxOf(0L, ((m.atMs - startMs) * fps) / 1000L)
            sb.append("<marker><name>${m.label}</name><comment>${m.note}</comment><in>$f</in><out>$f</out></marker>\n")
        }
        sb.append("</sequence>\n</xmeml>\n")
        val saved = com.pocketquad.studio.video.RtmpIngestManager.writePublicXml(
            context = context,
            dir = dir,
            fileName = fileName,
            xmlContent = sb.toString(),
            fallbackSubdir = lastSessionName ?: "RejiXML"
        )
        if (saved == null) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "XML yazilamadi")
            }
        }
        log(null, "REJI-XML", "XML kaydedildi -> ${saved.absolutePath}")
        return JSONObject().apply {
            put("ok", true)
            put("filePath", saved.absolutePath)
            put("fileName", fileName)
        }
    }

    fun syncCameraSettingsFrom(sourceCamId: Int): Boolean {
        val src = camera(sourceCamId) ?: return false
        val s = src.settings
        for (c in cameras) {
            if (c.id == src.id) continue
            c.settings.shootingMode = s.shootingMode
            c.settings.resolutionKey = s.resolutionKey
            c.settings.fps = s.fps
            c.settings.exposureMode = s.exposureMode
            c.settings.shutterDenom = s.shutterDenom
            c.settings.manualIso = s.manualIso
            c.settings.isoMax = s.isoMax
            c.settings.evLabel = s.evLabel
            c.settings.wbMode = s.wbMode
            c.settings.wbKelvin = s.wbKelvin
            c.settings.colorProfile = s.colorProfile
            c.settings.audioChannel = s.audioChannel
            if (c.online && c.isRealHardware) {
                udpSessions[c.id]?.let { sess ->
                    sess.setShootingMode(s.shootingMode)
                    sess.setVideoFormat(s.resolutionKey, s.fps)
                    sess.setExposureMode(s.exposureMode)
                    sess.setWhiteBalance(s.wbMode, s.wbKelvin)
                    sess.setColorProfile(s.colorProfile)
                    sess.setAudioChannel(s.audioChannel)
                }
            }
        }
        onStateChanged?.invoke()
        return true
    }

    fun markBleScanResult(found: List<DiscoveredBleCamera>) {
        for (d in found) {
            val mac = d.address.uppercase()
            val ex = knownBleDevices.firstOrNull { it.mac.equals(mac, ignoreCase = true) }
            if (ex != null) {
                ex.name = d.name
                ex.model = d.model
                ex.rssi = d.rssi
                if (ex.status == "offline") ex.status = "ready"
            } else {
                knownBleDevices.add(KnownBleDevice(id = mac, name = d.name, model = d.model, mac = mac, rssi = d.rssi, status = "ready"))
            }
        }
        persistKnownBleDevices()
        onStateChanged?.invoke()
    }

    fun setKnownDeviceSlot(mac: String?, slotId: Int?): Boolean {
        val cleanMac = mac?.trim()?.uppercase() ?: return false
        if (cleanMac.isBlank()) return false
        for (d in knownBleDevices) {
            if (slotId != null && d.assignedSlot == slotId && !d.mac.equals(cleanMac, ignoreCase = true)) {
                d.assignedSlot = null
            }
        }
        val target = knownBleDevices.firstOrNull { it.mac.equals(cleanMac, ignoreCase = true) }
        if (target != null) {
            target.assignedSlot = slotId
        } else {
            knownBleDevices.add(KnownBleDevice(id = cleanMac, name = "OsmoPocket3", model = "P3", mac = cleanMac, assignedSlot = slotId))
        }
        persistKnownBleDevices()
        onStateChanged?.invoke()
        return true
    }

    fun slotForMac(mac: String?): Int? {
        if (mac.isNullOrBlank()) return null
        return knownBleDevices.firstOrNull { it.mac.equals(mac, ignoreCase = true) }?.assignedSlot
    }

    private fun loadKnownBleDevices() {
        try {
            val arr = JSONArray(configStore.loadKnownBleDevicesJson())
            knownBleDevices.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mac = o.optString("mac", "").uppercase()
                if (mac.isBlank()) continue
                val slot = if (o.has("assignedSlot") && !o.isNull("assignedSlot")) o.optInt("assignedSlot") else null
                knownBleDevices.add(
                    KnownBleDevice(
                        id = o.optString("id", mac),
                        name = o.optString("name", "OsmoPocket3"),
                        model = o.optString("model", "P3"),
                        mac = mac,
                        rssi = o.optInt("rssi", -65),
                        status = "offline",
                        assignedSlot = slot
                    )
                )
            }
        } catch (_: Throwable) {}
    }

    private fun persistKnownBleDevices() {
        val arr = JSONArray()
        for (d in knownBleDevices) {
            arr.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("model", d.model)
                put("mac", d.mac)
                put("rssi", d.rssi)
                put("assignedSlot", d.assignedSlot ?: JSONObject.NULL)
            })
        }
        configStore.saveKnownBleDevicesJson(arr.toString())
    }

    fun saveStudioPrefs() {
        configStore.saveStudioPrefs(ssid, syncedFps, screenFormat, qualityTier, sdResolution, dumlEnabled, rtmp.recordingsDir.absolutePath, lastSessionName)
    }

    fun resetSystem() {
        desiredSdRecording = false
        manualResolutionOverride.clear()
        lastEnforce4kMs.clear()
        formatEnforcedSlots.clear()
        for (c in cameras) {
            if (c.online) disconnectCamera(c.id)
        }
        demoMode = false
        cameraPowerSave = false
        sliderBle.disconnect()
        onStateChanged?.invoke()
    }

    fun lookupIpByMac(mac: String?): String? {
        if (mac.isNullOrBlank()) return null
        val norm = mac.lowercase().replace(":", "").replace("-", "")
        return try {
            val lines = File("/proc/net/arp").readLines()
            for (line in lines) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 4) {
                    val lineMac = parts[3].lowercase().replace(":", "").replace("-", "")
                    if (lineMac == norm || (norm.length >= 8 && lineMac.startsWith(norm.take(8)))) {
                        return parts[0]
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun probePocket3IpOnSubnet(hostIpVal: String, excludedIps: Set<String> = emptySet()): String? {
        CrashReporter.crumb("probeSubnet(host=$hostIpVal, excl=${excludedIps.joinToString(",")})")
        if (!NetworkInterfaceHelper.isValidIpv4(hostIpVal)) return null
        val dot = hostIpVal.lastIndexOf('.')
        if (dot <= 0) return null
        val prefix = hostIpVal.substring(0, dot)
        val selfOctet = hostIpVal.substring(dot + 1).toIntOrNull()
        val foundIp = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val exec = java.util.concurrent.Executors.newFixedThreadPool(32)
        val latch = java.util.concurrent.CountDownLatch(254)
        for (i in 1..254) {
            val candidate = "$prefix.$i"
            if (i == selfOctet || candidate in excludedIps) {
                latch.countDown()
                continue
            }
            exec.execute {
                try {
                    if (foundIp.get() == null) {
                        java.net.Socket().use { s ->
                            s.connect(java.net.InetSocketAddress(candidate, 7001), 350)
                            foundIp.compareAndSet(null, candidate)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
        }
        try { latch.await(1800, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
        exec.shutdownNow()
        val found = foundIp.get()
        CrashReporter.crumb("probeSubnet result=${found ?: "null"}")
        return found
    }

    fun toSnapshotJson(): JSONObject {
        val root = JSONObject()
        root.put("ssid", ssid)
        root.put("hostIp", hostIp)
        root.put("liveCount", liveCount)
        root.put("totalSlots", cameras.size)
        root.put("demoMode", demoMode)
        root.put("selectedCameraId", selectedCameraId)
        root.put("soloCameraId", soloCameraId ?: JSONObject.NULL)
        root.put("syncAllControl", syncAllControl)
        root.put("syncedFps", syncedFps)
        root.put("screenFormat", screenFormat)
        root.put("sdResolution", sdResolution)
        root.put("qualityTier", qualityTier)
        root.put("streamBitrateKbps", streamBitrateKbps)
        root.put("streamResolution", streamResolution)
        root.put("dumlEnabled", dumlEnabled)
        root.put("cameraPowerSave", cameraPowerSave)
        root.put("lockPattern", JSONArray(lockPattern))
        root.put("lastSessionName", lastSessionName ?: JSONObject.NULL)
        root.put("rejiMarkersCount", rejiMarkers.size)
        root.put("autoReji", JSONObject().apply {
            put("enabled", autoRejiEnabled)
            put("targetSec", autoRejiTargetSec)
            put("maxHoldSec", autoRejiMaxHoldSec)
            put("silenceDb", autoRejiSilenceDb)
            put("holdElapsedSec", round(autoRejiHoldElapsedSec * 10.0) / 10.0)
            put("phase", autoRejiPhase)
        })
        root.put("anyRecording", anyRecording)
        root.put("anyPcRecording", cameras.any { it.online && it.tabletRecording })
        root.put("recordingsDir", rtmp.recordingsDir.absolutePath)

        val camArr = JSONArray()
        for (c in cameras) {
            val co = JSONObject()
            co.put("id", c.id)
            co.put("slotLabel", c.slotLabel)
            co.put("name", c.name)
            co.put("customName", c.customName ?: JSONObject.NULL)
            co.put("deviceName", c.deviceName ?: JSONObject.NULL)
            co.put("model", c.model)
            co.put("driver", if (c.isRealHardware) "dji_wifi" else "simulator")
            co.put("online", c.online)
            co.put("streaming", c.streaming)
            co.put("reconnecting", c.reconnecting)
            co.put("mac", c.mac ?: JSONObject.NULL)
            co.put("rssi", c.rssi ?: JSONObject.NULL)
            co.put("ip", c.ip ?: JSONObject.NULL)
            co.put("rtmpUrl", c.rtmpUrl ?: JSONObject.NULL)
            co.put("pan", c.pan)
            co.put("tilt", c.tilt)
            co.put("roll", c.roll)
            co.put("zoom", c.zoom)
            co.put("targetFps", c.targetFps)
            co.put("liveFps", c.liveFps)
            co.put("battery", c.battery)
            co.put("recording", c.recording)
            co.put("recSeconds", c.recSeconds)
            co.put("pcRecording", c.tabletRecording)
            co.put("pcBytes", c.tabletRecBytes)
            co.put("pcSeconds", c.tabletRecSeconds)
            co.put("orientation", if (c.orientation == DumlCodec.CameraOrientation.PORTRAIT) "portrait" else "landscape")
            co.put("activeTrack", c.activeTrack)
            co.put("trackBox", JSONObject().apply {
                put("x", c.trackBox.x); put("y", c.trackBox.y); put("w", c.trackBox.w); put("h", c.trackBox.h)
            })
            co.put("focusMode", if (c.focusMode == DumlCodec.FocusMode.SINGLE) "af-s" else "af-c")
            co.put("afTrackMode", when (c.afTrackMode) {
                DumlCodec.FocusTrackMode.PRIORITY -> "face"
                DumlCodec.FocusTrackMode.SHOWCASE -> "showcase"
                DumlCodec.FocusTrackMode.LOCK -> "lock"
                else -> "default"
            })
            co.put("audioLevel", c.audioLevel)
            co.put("audioPeak", c.audioPeak)
            co.put("audioDb", c.audioDb)
            co.put("audioMonitored", c.audioMonitored)
            co.put("udpDiag", JSONObject().apply { put("ready", udpSessions[c.id]?.ready == true) })
            co.put("settings", JSONObject().apply {
                put("shootingMode", c.settings.shootingMode)
                put("resolutionKey", c.settings.resolutionKey)
                put("fps", c.settings.fps)
                put("exposureMode", c.settings.exposureMode)
                put("shutterDenom", c.settings.shutterDenom)
                put("manualIso", c.settings.manualIso)
                put("isoMax", c.settings.isoMax)
                put("evLabel", c.settings.evLabel)
                put("wbMode", c.settings.wbMode)
                put("wbKelvin", c.settings.wbKelvin)
                put("colorProfile", c.settings.colorProfile)
                put("audioChannel", c.settings.audioChannel)
            })
            camArr.put(co)
        }
        root.put("cameras", camArr)

        val knownArr = JSONArray()
        for (d in knownBleDevices) {
            val matchedCam = cameras.firstOrNull { !it.mac.isNullOrBlank() && it.mac.equals(d.mac, ignoreCase = true) }
            val slot = matchedCam?.id ?: d.assignedSlot
            val stStr = if (matchedCam?.online == true) {
                if (matchedCam.streaming) "streaming" else "connected"
            } else d.status
            knownArr.put(JSONObject().apply {
                put("id", d.id); put("name", d.name); put("model", d.model); put("mac", d.mac)
                put("rssi", d.rssi); put("status", stStr); put("assignedSlot", slot ?: JSONObject.NULL)
                put("slotId", slot ?: JSONObject.NULL)
                put("online", matchedCam?.online == true)
                put("streaming", matchedCam?.streaming == true)
                put("ip", matchedCam?.ip ?: (d.ip ?: JSONObject.NULL))
            })
        }
        root.put("knownBleDevices", knownArr)

        root.put("sliderSlotId", sliderSlotId)
        root.put("activeSpeakerPreset", activeSpeakerPreset ?: JSONObject.NULL)
        root.put("takipLock", JSONObject().apply { put("pan", takipLockPan); put("tilt", takipLockTilt) })

        val spObj = JSONObject()
        for ((k, p) in speakerPresets) {
            spObj.put(k, JSONObject().apply {
                put("label", p.key); put("pan", p.pan); put("tilt", p.tilt); put("zoom", p.zoom); put("saved", p.saved)
                put("thumbnail", configStore.loadSpeakerThumbnailDataUrl(p.thumbnailPath) ?: JSONObject.NULL)
            })
        }
        root.put("speakerPresets", spObj)

        root.put("motion", JSONObject().apply {
            put("phase", motion.phase); put("progress", motion.progress); put("elapsedSec", motion.elapsedSec)
            put("durationSec", motion.durationSec); put("easing", motion.easing); put("loopMode", motion.loopMode)
            put("ptzEnabled", motion.ptzEnabled); put("panLocked", motion.panLocked); put("tiltLocked", motion.tiltLocked)
            put("gotoLabel", motion.gotoLabel)
            put("pointA", JSONObject().apply {
                put("pan", motion.pointA.pan); put("tilt", motion.pointA.tilt); put("zoom", motion.pointA.zoom); put("slideCm", motion.pointA.slideCm)
            })
            put("pointB", JSONObject().apply {
                put("pan", motion.pointB.pan); put("tilt", motion.pointB.tilt); put("zoom", motion.pointB.zoom); put("slideCm", motion.pointB.slideCm)
            })
        })

        val ss = sliderBle.state
        root.put("slider", JSONObject().apply {
            put("connected", ss.connected)
            put("driver", if (!ss.isSimulator && ss.connected) "real" else "sim")
            put("name", ss.name)
            put("mac", ss.mac ?: JSONObject.NULL)
            put("battery", ss.battery)
            put("moving", ss.moving)
            put("slideCm", ss.slideCm)
            put("positionCm", ss.slideCm)
            put("railLengthCm", ss.railLengthCm)
            put("syncWithMotion", ss.syncWithMotion)
            put("reconnecting", ss.reconnecting)
            put("reconnectAttempt", ss.reconnectAttempt)
            val sArr = JSONArray()
            for (sd in ss.scanned) {
                sArr.put(JSONObject().apply {
                    put("name", sd.name); put("id", sd.mac); put("mac", sd.mac); put("rssi", sd.rssi)
                })
            }
            put("scannedDevices", sArr)
        })

        val logArr = JSONArray()
        for (e in dumlLog.take(40)) {
            logArr.put(JSONObject().apply {
                put("ts", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(e.tsMs)))
                put("slotId", e.slotId ?: "-")
                put("transport", e.transport)
                put("label", e.label)
                put("hex", e.hex)
            })
        }
        root.put("dumlLog", logArr)
        return root
    }

    companion object {
        fun bitrateForTier(tier: String): Int = when (tier) {
            "480p_2m" -> 2000
            "720p_3m" -> 3000
            "720p_4m" -> 4000
            "1080p_6m" -> 6000
            "1080p_10m" -> 10000
            else -> 8000
        }

        fun resForTier(tier: String): String = when {
            tier.startsWith("480p") -> "480p"
            tier.startsWith("720p") -> "720p"
            else -> "1080p"
        }
    }
}
