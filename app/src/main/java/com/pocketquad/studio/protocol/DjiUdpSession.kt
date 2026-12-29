package com.pocketquad.studio.protocol

import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.random.Random

/**
 * Pure Java Socket/DatagramSocket driver for DJI Osmo Pocket 3 TCP/7001 + UDP/9004 session.
 * Includes sliding-window immediate ACKs, sessionId filtering, pre-ready command queuing,
 * deadband-lifted 20Hz joystick, bounded preset slews, 04/50 heartbeat watchdog, and Setup Studio 0x02 commands.
 */
class DjiUdpSession(
    val slotId: Int,
    val ip: String,
    val port: Int = 9004,
    val tcpPokePort: Int = 7001
) {
    var onLog: ((Int, String, String, String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    var onStale: (() -> Unit)? = null
    var onTelemetry: ((Double, Double, Double) -> Unit)? = null
    var onCameraStatus: ((Boolean, Int?) -> Unit)? = null
    var onBattery: ((Int) -> Unit)? = null
    var onOrientation: ((DumlCodec.CameraOrientation) -> Unit)? = null
    var onLensState: ((DumlCodec.FocusMode?, Double?, Double?) -> Unit)? = null
    var onFocusTrack: ((DumlCodec.FocusTrackMode) -> Unit)? = null
    var onVideoParam: ((String?, Int?) -> Unit)? = null
    var onParamReadback: ((String, Any) -> Unit)? = null
    var onTracking: ((Boolean, DumlCodec.TrackingBox?) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newScheduledThreadPool(2)
    private var rxThread: Thread? = null
    private var sock: DatagramSocket? = null
    private var destAddr: InetAddress? = null
    private var loopFuture: ScheduledFuture<*>? = null
    private var trackPollFuture: ScheduledFuture<*>? = null
    private var recRetryFuture: ScheduledFuture<*>? = null
    @Volatile private var pendingRecTarget: Boolean? = null
    @Volatile private var pendingRecAcked = false
    @Volatile private var recAttempts = 0

    @Volatile var ready = false
        private set
    @Volatile var closed = false
        private set
    @Volatile private var handshakeReplySeen = false

    private var sessionId = Random.nextInt(0x1000, 0xEFFE)
    private var baseSeq = Random.nextInt(0x1000, 0xEFFF) and 0xFFF8
    private var camChannel = baseSeq
    private var udpSeq = 0
    private var dumlSeq = 0xA000
    private var cmdCounter = 0

    private var rxType2Seq = baseSeq
    private var rxType3Seq = baseSeq
    private var peerAckedTxSeq = baseSeq
    private var lastTxSeq = baseSeq
    private var seenType2 = false
    private var seenType3 = false

    @Volatile private var lastHeartbeatReplyAtMs = 0L
    @Volatile private var lastAckTxAtMs = 0L
    @Volatile private var lastAckAdvAtMs = 0L
    @Volatile private var lastRetransmitAtMs = 0L
    private var lagHighSinceMs = 0L
    private val pendingOnReady = mutableListOf<() -> Unit>()
    private val txCache = LinkedHashMap<Int, ByteArray>()
    @Volatile var lastReportedRecording: Boolean? = null
        private set

    @Volatile private var joyPan = 0.0
    @Volatile private var joyTilt = 0.0
    @Volatile private var joyNeedsNeutral = false

    private data class PresetSlew(
        val pan: Double,
        val tilt: Double,
        val startYaw: Double,
        val startedAtMs: Long,
        var lastProgressAtMs: Long,
        var yawCheckAtMs: Long,
        var yawCheckDeg: Double,
        var forceYawSign: Int = 0,
        var reversedYaw: Boolean = false,
        var bestDist: Double = 999.0
    )

    @Volatile private var presetTarget: PresetSlew? = null
    @Volatile private var latestYaw = 0.0
    @Volatile private var latestPitch = 0.0
    @Volatile private var latestVideoResCode: Int? = null
    @Volatile private var latestOrientation = DumlCodec.CameraOrientation.LANDSCAPE

    fun currentResCode(): Int? = latestVideoResCode

    private var trackId = 1
    @Volatile private var trackingActive = false
    @Volatile private var trackClearedAtMs = 0L
    private var trackPollTicks = 0
    private var tick = 0
    private var pendingRelativeZoom: Pair<Int, Int>? = null

    companion object {
        private val HANDSHAKE_TEMPLATE = hexBytes("000064006400c005140000640000019001c005140000640014006400c00514000064000101040102")
        private val APP_DEVICE_INFO = ByteArray(62).apply {
            this[1] = 0x41; this[2] = 0x50; this[3] = 0x50
            this[41] = 0x02; this[50] = 0x02; this[51] = 0x08
        }
        private val APP_PRESENCE = hexBytes("170046237c415050000000000002")
        private val GIMBAL_INIT = hexBytes("05ffffffff")
        private val GIMBAL_HEARTBEAT = hexBytes("010405")

        private fun hexBytes(hex: String): ByteArray {
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }

        fun encodeUdpHeader(pktType: Int, payloadLen: Int, sessionId: Int, seq: Int): ByteArray {
            val total = 8 + payloadLen
            val word0 = 0x8000 or (total and 0x3FFF)
            val b = ByteArray(8)
            DumlCodec.writeU16LE(b, 0, word0)
            DumlCodec.writeU16LE(b, 2, sessionId)
            DumlCodec.writeU16LE(b, 4, seq)
            b[6] = (pktType and 0xFF).toByte()
            var xor = 0
            for (i in 0 until 7) xor = xor xor (b[i].toInt() and 0xFF)
            b[7] = (xor and 0xFF).toByte()
            return b
        }

        fun encodeRoutingHeader(seq: Int, peerAck: Int, cmdCounter: Int): ByteArray {
            val b = ByteArray(12)
            DumlCodec.writeU16LE(b, 0, peerAck)
            DumlCodec.writeU16LE(b, 2, seq)
            b[8] = (cmdCounter and 0xFF).toByte()
            b[9] = 0x01
            return b
        }

        fun encodeAckPayload(rx2: Int, rx3: Int, peerAckTx: Int, lastTx: Int): ByteArray {
            val b = ByteArray(26)
            DumlCodec.writeU16LE(b, 0, rx2)
            DumlCodec.writeU16LE(b, 2, rx2)
            DumlCodec.writeU16LE(b, 8, rx3)
            DumlCodec.writeU16LE(b, 10, rx3)
            DumlCodec.writeU16LE(b, 16, peerAckTx)
            DumlCodec.writeU16LE(b, 18, lastTx)
            return b
        }
    }

    private fun runIo(block: () -> Unit) {
        if (closed || ioExec.isShutdown) return
        try {
            ioExec.execute {
                if (!closed) {
                    try { block() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun connect() {
        runIo {
            if (closed) return@runIo
            tcpPoke()
            if (closed) return@runIo

            try {
                destAddr = InetAddress.getByName(ip)
                val ds = DatagramSocket()
                ds.soTimeout = 0
                sock = ds
            } catch (err: Throwable) {
                log("UDP acilamadi: ${err.message}")
                close()
                return@runIo
            }

            rxThread = Thread({ receiveLoop() }, "dji-udp-rx-$slotId").apply {
                isDaemon = true
                start()
            }

            val hsPayload = HANDSHAKE_TEMPLATE.copyOf()
            DumlCodec.writeU16LE(hsPayload, 0, baseSeq)
            handshakeReplySeen = false
            var attempts = 0
            while (!closed && !handshakeReplySeen && attempts < 14) {
                attempts += 1
                sendRaw(0x00, hsPayload)
                Thread.sleep(250)
            }
            if (!handshakeReplySeen || closed) {
                log("UDP/9004 handshake basarisiz")
                close()
                return@runIo
            }
            log("UDP/9004 handshake OK")

            for (i in 0 until 5) {
                if (closed) return@runIo
                Thread.sleep(320)
                sendAck()
            }

            udpSeq = (camChannel + 8) and 0xFFFF
            lastTxSeq = camChannel
            peerAckedTxSeq = camChannel

            sendDumlDirect(0x00, 0x81, APP_DEVICE_INFO, 0x08, 2, 4); Thread.sleep(350); sendAck()
            sendDumlDirect(0x00, 0x88, APP_PRESENCE, 0x08, 1, 2); Thread.sleep(350); sendAck()
            sendDumlDirect(0x03, 0xDA, GIMBAL_INIT, 0x03, 0, 2); Thread.sleep(350); sendAck()

            for (attempt in 0 until 3) {
                if (closed) return@runIo
                sendDumlDirect(0x04, 0x50, GIMBAL_HEARTBEAT, 0x04, 0, 2)
                Thread.sleep(450)
                sendAck()
                if (lastHeartbeatReplyAtMs > 0L) break
            }

            if (closed) return@runIo
            ready = true
            lastHeartbeatReplyAtMs = System.currentTimeMillis()
            lagHighSinceMs = 0L
            log("UDP/9004 Session READY (PTZ, Track & Setup aktif)")
            main.post { onReady?.invoke() }

            synchronized(pendingOnReady) {
                for (action in pendingOnReady) {
                    try { action() } catch (_: Throwable) {}
                }
                pendingOnReady.clear()
            }

            loopFuture = ioExec.scheduleAtFixedRate({ controlTick() }, 50, 50, TimeUnit.MILLISECONDS)
            Thread({
                try { subscribeCameraTelemetry() } catch (_: Throwable) {}
            }, "dji-udp-sub-$slotId").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun tcpPoke() {
        var tcp: Socket? = null
        try {
            tcp = Socket()
            tcp.connect(InetSocketAddress(ip, tcpPokePort), 1200)
            val pkt = DumlCodec.buildPairingPinPacket("284ae5b8d76b3375a04a6417ad71bea3", "osmo", 0x8092)
            tcp.getOutputStream().write(pkt)
            tcp.getOutputStream().flush()
            Thread.sleep(350)
        } catch (_: Throwable) {
        } finally {
            try { tcp?.close() } catch (_: Throwable) {}
        }
    }

    private fun subscribeCameraTelemetry() {
        val keys = listOf(
            "cam_sensor_aspect_ratio" to 0x69DFL,
            "cam_video_param_v2" to 0x69E0L,
            "cam_lens_state" to 0x69E1L,
            "cam_fov" to 0x69E2L,
            "cam_expo_param" to 0x69E3L,
            "cam_image_effect" to 0x69E4L
        )
        for ((key, subId) in keys) {
            if (closed) return
            sendDuml(0x00, 0x99, DumlCodec.buildSubscribePayload(key, subId), 0x08, 1, 2)
            Thread.sleep(110)
        }
        for (pid in listOf(0x003B, 0x000F, 0x0020)) {
            if (closed) return
            sendDuml(0x02, 0x8E, SetupCodec.buildParamGetPayload(pid), 0x01, 0, 2)
            Thread.sleep(110)
        }
    }

    // MARK: - Gimbal & Recording Controls

    fun setJoystick(panNorm: Double, tiltNorm: Double) {
        presetTarget = null
        joyPan = panNorm.coerceIn(-1.0, 1.0)
        joyTilt = tiltNorm.coerceIn(-1.0, 1.0)
        if (ready && abs(joyPan) <= 0.002 && abs(joyTilt) <= 0.002) {
            runIo {
                sendJoystickValues(0.0, 0.0)
                joyNeedsNeutral = false
            }
        }
    }

    fun recenter() {
        runIo {
            presetTarget = null
            joyPan = 0.0
            joyTilt = 0.0
            joyNeedsNeutral = false
            if (ready) sendJoystickValues(0.0, 0.0)
            sendDuml(0x04, 0x4C, byteArrayOf(0xFE.toByte(), 0x08), 0x04, 0, 2, "Gimbal RECENTER")
        }
    }

    fun flip180() {
        runIo {
            presetTarget = null
            joyPan = 0.0
            joyTilt = 0.0
            joyNeedsNeutral = false
            if (ready) sendJoystickValues(0.0, 0.0)
            sendDuml(0x04, 0x4C, byteArrayOf(0xFE.toByte(), 0x09), 0x04, 0, 2, "Gimbal Flip 180")
        }
    }

    fun goToPreset(panDeg: Double, tiltDeg: Double) {
        joyPan = 0.0
        joyTilt = 0.0
        joyNeedsNeutral = false
        val now = System.currentTimeMillis()
        var normPan = ((panDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (normPan == -180.0 && panDeg > 0.0) normPan = 180.0
        presetTarget = PresetSlew(
            pan = normPan,
            tilt = tiltDeg,
            startYaw = latestYaw,
            startedAtMs = now,
            lastProgressAtMs = now,
            yawCheckAtMs = now,
            yawCheckDeg = latestYaw,
            forceYawSign = 0,
            reversedYaw = false,
            bestDist = 999.0
        )
        log(String.format("Preset slew -> PAN %.1f° TILT %.1f°", normPan, tiltDeg))
    }

    fun setGimbalSuspend(suspend: Boolean) {
        runIo {
            sendDuml(
                0x04, 0x0D,
                byteArrayOf(if (suspend) 0xF2.toByte() else 0xB5.toByte(), if (suspend) 0x7E else 0x2A),
                0x04, 0, 2,
                if (suspend) "Gimbal Power-Save Suspend" else "Gimbal Wake Resume"
            )
        }
    }

    fun setRecording(start: Boolean) {
        recRetryFuture?.cancel(false)
        recRetryFuture = null
        pendingRecTarget = start
        pendingRecAcked = false
        recAttempts = 0
        runIo {
            sendDuml(0x02, 0x02, byteArrayOf(if (start) 0x01 else 0x00), 0x01, 0, 2, if (start) "Camera REC START" else "Camera REC STOP")
        }
        recRetryFuture = ioExec.scheduleAtFixedRate({
            if (closed || pendingRecAcked || pendingRecTarget != start || recAttempts >= 12) {
                recRetryFuture?.cancel(false)
                recRetryFuture = null
                return@scheduleAtFixedRate
            }
            recAttempts += 1
            if (ready) {
                sendDumlDirect(
                    0x02, 0x02,
                    byteArrayOf(if (start) 0x01 else 0x00),
                    0x01, 0, 2,
                    if (start) "Camera REC START retry#$recAttempts" else "Camera REC STOP retry#$recAttempts"
                )
            }
        }, 250, 250, TimeUnit.MILLISECONDS)
    }

    fun setFrameRate(fps: Int) {
        val code = SetupCodec.FPS_MAP[fps] ?: 0x02
        runIo {
            val res = latestVideoResCode ?: if (latestOrientation == DumlCodec.CameraOrientation.PORTRAIT) 0x44 else 0x10
            sendDuml(0x02, 0x18, byteArrayOf(res.toByte(), code.toByte(), 0x00, 0x00, 0x00), 0x01, 0, 2, "Set FPS -> ${fps}p")
        }
    }

    fun setZoom(targetZoom: Double, prevZoom: Double = 1.0) {
        val z = targetZoom.coerceIn(1.0, 4.0)
        val pos = (z * 217.0).roundToInt()
        val delta = z - prevZoom
        runIo {
            pendingRelativeZoom = if (abs(delta) >= 0.05) {
                (if (delta > 0) 0x01 else 0x00) to (abs(delta) * 550).roundToInt()
            } else null
            sendDuml(
                0x02, 0xB8,
                byteArrayOf(0x0A, 0x4E, (pos and 0xFF).toByte(), ((pos ushr 8) and 0xFF).toByte()),
                0x01, 0, 2, String.format("Zoom %.1fx", z)
            )
        }
    }

    fun setZoomSmooth(targetZoom: Double) {
        val z = targetZoom.coerceIn(1.0, 3.0)
        val pos = (z * 217.0).roundToInt().coerceIn(217, 651)
        runIo {
            pendingRelativeZoom = null
            sendDuml(0x02, 0xB8, byteArrayOf(0x0A, 0x4E, (pos and 0xFF).toByte(), ((pos ushr 8) and 0xFF).toByte()), 0x01, 0, 0)
        }
    }

    // MARK: - Setup Studio (0x02) Commands

    fun setShootingMode(modeKey: String) = runIo {
        sendDuml(0x02, 0xE1, SetupCodec.buildShootingModePayload(modeKey), 0x01, 0, 2, "Mode -> $modeKey")
    }

    fun setVideoFormat(resKey: String, fps: Int) = runIo {
        sendDuml(0x02, 0x18, SetupCodec.buildVideoFormatPayload(resKey, fps), 0x01, 0, 2, "Format -> $resKey @ ${fps}p")
    }

    fun setExposureMode(mode: String) = runIo {
        sendDuml(0x02, 0x1E, SetupCodec.buildExposureModePayload(mode), 0x01, 0, 2, "Exposure -> $mode")
    }

    fun setManualShutter(denom: Int) = runIo {
        sendDuml(0x02, 0x28, SetupCodec.buildManualShutterPayload(denom), 0x01, 0, 2, "Shutter -> 1/$denom")
    }

    fun setManualIso(isoKey: String) = runIo {
        sendDuml(0x02, 0x2A, SetupCodec.buildManualIsoPayload(isoKey), 0x01, 0, 2, "ISO -> $isoKey")
    }

    fun setIsoMax(maxIso: Int) = runIo {
        sendDuml(0x02, 0x8E, SetupCodec.buildIsoMaxPayload(maxIso), 0x01, 0, 2, "ISO Max -> $maxIso")
    }

    fun setEvComp(evLabel: String) = runIo {
        sendDuml(0x02, 0x2E, SetupCodec.buildEvCompPayload(evLabel), 0x01, 0, 2, "EV -> $evLabel")
    }

    fun setWhiteBalance(mode: String, kelvin: Int) = runIo {
        val label = if (mode == "custom") "WB -> ${kelvin}K" else "WB -> Auto"
        sendDuml(0x02, 0x2C, SetupCodec.buildWhiteBalancePayload(mode, kelvin), 0x01, 0, 2, label)
    }

    fun setColorProfile(profileKey: String) = runIo {
        sendDuml(0x02, 0x42, SetupCodec.buildColorProfilePayload(profileKey), 0x01, 0, 2, "Color -> $profileKey")
    }

    fun setAudioChannel(channel: String) = runIo {
        sendDuml(0x02, 0x8E, SetupCodec.buildAudioChannelPayload(channel), 0x01, 0, 2, "Audio -> $channel")
    }

    fun refreshTelemetry() = runIo {
        subscribeCameraTelemetry()
    }

    fun setActiveTrack(enabled: Boolean, box: DumlCodec.TrackingBox? = null) {
        runIo {
            if (!enabled) {
                stopTrackPolling()
                trackClearedAtMs = System.currentTimeMillis()
                trackingActive = false
                sendDuml(0x02, 0xA6, DumlCodec.buildClearTrackingBoxPayload(), 0x01, 0, 2, "ActiveTrack CLEAR")
                return@runIo
            }
            presetTarget = null
            trackClearedAtMs = 0L
            trackingActive = true
            val id = trackId
            trackId = (trackId % 0xFFFF) + 1
            val target = box ?: DumlCodec.TrackingBox()
            sendDuml(
                0x02, 0xA6,
                DumlCodec.buildTrackingBoxPayload(id, target),
                0x01, 0, 2,
                "ActiveTrack SET (${(target.x * 100).roundToInt()}%, ${(target.y * 100).roundToInt()}%)"
            )
            startTrackPolling()
        }
    }

    fun setFocusMode(mode: DumlCodec.FocusMode) {
        runIo {
            sendDuml(0x02, 0x24, DumlCodec.buildFocusModePayload(mode), 0x01, 0, 2, "Focus -> ${mode.label}")
        }
    }

    fun setFocusTrackMode(trackMode: DumlCodec.FocusTrackMode) {
        runIo {
            sendDuml(0x02, 0x8E, DumlCodec.buildFocusTrackSetPayload(trackMode), 0x01, 0, 2, "AF Track -> ${trackMode.label}")
        }
    }

    fun tapFocus(x: Double, y: Double) {
        runIo {
            if (trackingActive) {
                stopTrackPolling()
                trackClearedAtMs = System.currentTimeMillis()
                trackingActive = false
                sendDuml(0x02, 0xA6, DumlCodec.buildClearTrackingBoxPayload(), 0x01, 0, 2)
                Thread.sleep(30)
            }
            if (closed) return@runIo
            sendDuml(0x02, 0x22, DumlCodec.buildTapFocusPreparePayload(), 0x01, 0, 2)
            Thread.sleep(20)
            if (closed) return@runIo
            sendDuml(0x02, 0x30, DumlCodec.buildTapFocusPointPayload(x, y), 0x01, 0, 2, "Tap Focus (${(x * 100).roundToInt()}%, ${(y * 100).roundToInt()}%)")
            Thread.sleep(35)
            if (closed) return@runIo
            sendDuml(0x02, 0x68, DumlCodec.buildTapFocusLiveHintPayload(), 0x01, 0, 2)
            Thread.sleep(25)
            if (closed) return@runIo
            sendDuml(0x02, 0x32, DumlCodec.buildTapFocusCommitPayload(x, y), 0x01, 0, 2)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        ready = false
        loopFuture?.cancel(false)
        loopFuture = null
        recRetryFuture?.cancel(false)
        recRetryFuture = null
        stopTrackPolling()
        try { sock?.close() } catch (_: Throwable) {}
        sock = null
        ioExec.shutdownNow()
    }

    // MARK: - Internals

    private fun startTrackPolling() {
        stopTrackPolling()
        trackPollTicks = 0
        trackPollFuture = ioExec.scheduleAtFixedRate({
            if (closed || !ready || !trackingActive || trackPollTicks >= 24) {
                stopTrackPolling()
                return@scheduleAtFixedRate
            }
            trackPollTicks += 1
            sendDuml(0x02, 0xA5, DumlCodec.buildPollTrackingPayload(), 0x01, 0, 2)
        }, 500, 500, TimeUnit.MILLISECONDS)
    }

    private fun stopTrackPolling() {
        trackPollFuture?.cancel(false)
        trackPollFuture = null
    }

    private fun controlTick() {
        if (!ready || closed) return
        tick += 1
        val now = System.currentTimeMillis()

        val txLag = (((lastTxSeq - peerAckedTxSeq) and 0xFFFF) / 8)
        if (txLag in 3..96 && now - lastAckAdvAtMs > 250L && now - lastRetransmitAtMs > 180L) {
            var resent = 0
            synchronized(this) {
                val ds = sock
                val addr = destAddr
                if (ds != null && addr != null && !closed) {
                    val maxSlot = minOf(3, txLag)
                    for (slot in 1..maxSlot) {
                        val unackedSeq = (peerAckedTxSeq + slot * 8) and 0xFFFF
                        val resendPkt = txCache[unackedSeq]
                        if (resendPkt != null) {
                            try {
                                ds.send(DatagramPacket(resendPkt, resendPkt.size, addr, port))
                                resent += 1
                            } catch (_: Throwable) {}
                        }
                    }
                }
            }
            if (resent > 0) lastRetransmitAtMs = now
        }
        if (txLag > 36) {
            if (lagHighSinceMs == 0L) lagHighSinceMs = now
        } else {
            lagHighSinceMs = 0L
        }
        val hbSilent = if (lastHeartbeatReplyAtMs > 0L) (now - lastHeartbeatReplyAtMs) else 0L
        if (hbSilent > 18000L || (lagHighSinceMs > 0L && now - lagHighSinceMs > 6500L)) {
            log("UDP/9004 kilitlendi (lag=$txLag, hb=${hbSilent}ms) — yenileniyor")
            close()
            main.post { onStale?.invoke() }
            return
        }

        if (tick % 4 == 0 && now - lastAckTxAtMs >= 150L) sendAck()
        if (tick % 20 == 0 && txLag < 12) {
            sendDuml(0x04, 0x50, GIMBAL_HEARTBEAT, 0x04, 0, 2)
            sendDuml(0x00, 0x88, APP_PRESENCE, 0x08, 1, 2)
        }

        val target = presetTarget
        if (target != null) {
            var shortErr = target.pan - latestYaw
            if (shortErr > 180.0) shortErr -= 360.0
            if (shortErr < -180.0) shortErr += 360.0

            var yawErr = shortErr
            if (target.forceYawSign != 0) {
                if (abs(shortErr) <= 22.0) {
                    target.forceYawSign = 0
                } else {
                    val posErr = ((target.pan - latestYaw) % 360.0 + 360.0) % 360.0
                    yawErr = if (target.forceYawSign > 0) posErr else (posErr - 360.0)
                }
            }

            val pitchErr = target.tilt - latestPitch
            val dist = hypot(yawErr, pitchErr)
            if (dist < target.bestDist - 0.6) {
                target.bestDist = dist
                target.lastProgressAtMs = now
            }

            var movedFromStart = abs(latestYaw - target.startYaw)
            if (movedFromStart > 180.0) movedFromStart = 360.0 - movedFromStart
            val warmupActive = movedFromStart < 3.0 && (now - target.startedAtMs) < 750L
            var dYaw = abs(latestYaw - target.yawCheckDeg)
            if (dYaw > 180.0) dYaw = 360.0 - dYaw
            if (warmupActive || dYaw >= 1.5 || abs(yawErr) <= 10.0) {
                target.yawCheckDeg = latestYaw
                target.yawCheckAtMs = now
            } else if (!target.reversedYaw && now - target.yawCheckAtMs >= 380L) {
                target.reversedYaw = true
                target.forceYawSign = if (yawErr >= 0.0) -1 else 1
                target.yawCheckDeg = latestYaw
                target.yawCheckAtMs = now
                target.lastProgressAtMs = now
                target.bestDist = 999.0
                log(String.format("Preset sert durus @ %.1f° -> ters acik yone donuluyor", latestYaw))
                sendJoystickValues(0.0, 0.0)
                return
            }

            val arrived = abs(yawErr) < 0.9 && abs(pitchErr) < 0.9
            val elapsed = now - target.startedAtMs
            val stalled = (target.reversedYaw || abs(yawErr) <= 6.0) && (now - target.lastProgressAtMs) > 2600L
            if (arrived || elapsed > 11000L || stalled) {
                presetTarget = null
                sendJoystickValues(0.0, 0.0)
            } else {
                val pMag = if (abs(yawErr) >= 22.0) 1.0 else maxOf(0.02, (abs(yawErr) / 22.0).pow(1.45))
                val tMag = if (abs(pitchErr) >= 14.0) 1.0 else maxOf(0.02, (abs(pitchErr) / 14.0).pow(1.45))
                val pNorm = if (abs(yawErr) < 0.9) 0.0 else sign(yawErr) * pMag
                val tNorm = if (abs(pitchErr) < 0.9) 0.0 else sign(pitchErr) * tMag
                sendJoystickValues(pNorm, tNorm, maxSpan = 523)
            }
            return
        }

        if (abs(joyPan) > 0.002 || abs(joyTilt) > 0.002) {
            sendJoystickValues(joyPan, joyTilt)
            joyNeedsNeutral = true
        } else if (joyNeedsNeutral) {
            sendJoystickValues(0.0, 0.0)
            joyNeedsNeutral = false
        }
    }

    private fun mapStick(n: Double, maxSpan: Int = 303): Int {
        val c = n.coerceIn(-1.0, 1.0)
        if (abs(c) <= 0.005) return 1024
        val span = maxSpan.coerceIn(50, 523).toDouble()
        val offset = 27.0 + abs(c) * span
        return (1024.0 + sign(c) * offset).roundToInt().coerceIn(474, 1574)
    }

    private fun sendJoystickValues(panNorm: Double, tiltNorm: Double, maxSpan: Int = 303) {
        val pitchVal = mapStick(tiltNorm, maxSpan)
        val yawVal = mapStick(panNorm, maxSpan)
        val p = byteArrayOf(0x00, 0x04, 0x00, 0x00, 0x00, 0x04, 0x00, 0x80.toByte(), 0x22, 0x00)
        DumlCodec.writeU16LE(p, 0, pitchVal)
        DumlCodec.writeU16LE(p, 4, yawVal)
        sendDuml(0x04, 0x01, p, 0x04, 0, 0)
    }

    @Synchronized
    private fun sendRaw(pktType: Int, payload: ByteArray) {
        val ds = sock ?: return
        val addr = destAddr ?: return
        if (closed) return
        val seqSent = udpSeq
        val hdr = encodeUdpHeader(pktType, payload.size, sessionId, seqSent)
        val pkt = hdr + payload
        try {
            ds.send(DatagramPacket(pkt, pkt.size, addr, port))
        } catch (_: Throwable) {
        }
        if (pktType != 0x00) lastTxSeq = seqSent and 0xFFFF
        udpSeq = (udpSeq + 8) and 0xFFFF
    }

    @Synchronized
    private fun sendAck() {
        val ds = sock ?: return
        val addr = destAddr ?: return
        if (closed) return
        lastAckTxAtMs = System.currentTimeMillis()
        val payload = encodeAckPayload(rxType2Seq, rxType3Seq, peerAckedTxSeq, lastTxSeq)
        val hdr = encodeUdpHeader(0x04, payload.size, sessionId, 0)
        val pkt = hdr + payload
        try {
            ds.send(DatagramPacket(pkt, pkt.size, addr, port))
        } catch (_: Throwable) {
        }
    }

    private fun sendDuml(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        receiverType: Int,
        receiverId: Int,
        cmdType: Int = 2,
        label: String? = null
    ) {
        if (closed || sock == null) return
        if (!ready) {
            if (!(cmdSet == 0x04 && cmdId == 0x01)) {
                synchronized(pendingOnReady) {
                    if (pendingOnReady.size < 10) {
                        pendingOnReady.add { sendDumlDirect(cmdSet, cmdId, payload, receiverType, receiverId, cmdType, label) }
                    }
                }
            }
            return
        }
        sendDumlDirect(cmdSet, cmdId, payload, receiverType, receiverId, cmdType, label)
    }

    @Synchronized
    private fun sendDumlDirect(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        receiverType: Int,
        receiverId: Int,
        cmdType: Int = 2,
        label: String? = null
    ) {
        val ds = sock ?: return
        val addr = destAddr ?: return
        if (closed) return
        cmdCounter = (cmdCounter + 1) and 0xFF
        val rt = encodeRoutingHeader(udpSeq, peerAckedTxSeq, cmdCounter)
        val target = ((receiverId and 0x07) shl 5) or (receiverType and 0x1F)
        val duml = DumlCodec.buildPacket(
            sender = DumlCodec.Subsystem.APP,
            target = target,
            seq = dumlSeq,
            cmdType = (cmdType shl 5) and 0xFF,
            cmdSet = cmdSet,
            cmdId = cmdId,
            payload = payload
        )
        dumlSeq = (dumlSeq + 1) and 0xFFFF
        val seqSent = udpSeq
        val hdr = encodeUdpHeader(0x05, rt.size + duml.size, sessionId, seqSent)
        val pkt = hdr + rt + duml
        try {
            ds.send(DatagramPacket(pkt, pkt.size, addr, port))
        } catch (_: Throwable) {
        }
        txCache[seqSent and 0xFFFF] = pkt
        while (txCache.size > 128) {
            val oldest = txCache.keys.firstOrNull() ?: break
            txCache.remove(oldest)
        }
        lastTxSeq = seqSent and 0xFFFF
        udpSeq = (udpSeq + 8) and 0xFFFF
        if (label != null) log(label, duml)
    }

    private fun receiveLoop() {
        val buf = ByteArray(2048)
        while (!closed) {
            val ds = sock ?: break
            val packet = DatagramPacket(buf, buf.size)
            try {
                ds.receive(packet)
                if (packet.length >= 8) {
                    onDatagram(packet.data.copyOf(packet.length))
                }
            } catch (_: Throwable) {
                if (closed) break
            }
        }
    }

    private fun onDatagram(data: ByteArray) {
        val pktSession = DumlCodec.readU16LE(data, 2)
        val pktType = data[6].toInt() and 0xFF
        val seq = DumlCodec.readU16LE(data, 4)

        if (pktType != 0x00 && pktSession != 0 && pktSession != sessionId) {
            return
        }

        if (data.size >= 10) {
            val ch = DumlCodec.readU16LE(data, 8)
            if (ch != 0 && pktType != 0x04) camChannel = ch
        }
        if (seq != 0) {
            if (pktType == 0x02) { rxType2Seq = seq; seenType2 = true }
            else if (pktType == 0x03) { rxType3Seq = seq; seenType3 = true }
        }
        if (pktType == 0x00) {
            handshakeReplySeen = true
            return
        }
        if (pktType == 0x01 && data.size >= 34) {
            val s2 = DumlCodec.readU16LE(data, 10)
            val s3 = DumlCodec.readU16LE(data, 18)
            val ackTx = DumlCodec.readU16LE(data, 24)
            if (!seenType2 && s2 != 0) rxType2Seq = s2
            if (!seenType3 && s3 != 0) rxType3Seq = s3
            if (ackTx != 0 && ackTx != peerAckedTxSeq) {
                val diff = (ackTx - peerAckedTxSeq) and 0xFFFF
                if (diff in 1 until 0x4000) {
                    peerAckedTxSeq = ackTx
                    lastAckAdvAtMs = System.currentTimeMillis()
                    synchronized(this) {
                        val it = txCache.keys.iterator()
                        while (it.hasNext()) {
                            val k = it.next()
                            if (((ackTx - k) and 0xFFFF) < 0x4000) it.remove()
                        }
                    }
                }
            }
        }
        if (data.size > 20) {
            for (frame in DumlCodec.scanFrames(data, 20)) {
                handleDumlFrame(frame)
            }
        }
        if (ready && pktType != 0x04 && System.currentTimeMillis() - lastAckTxAtMs >= 25L) {
            sendAck()
        }
    }

    private fun handleDumlFrame(f: DumlCodec.Frame) {
        if (f.cmdSet == 0x04 && f.cmdId == 0x50) {
            lastHeartbeatReplyAtMs = System.currentTimeMillis()
            return
        }
        if (f.cmdSet == 0x04 && f.cmdId == 0x4C && (f.cmdType and 0x80) != 0) {
            log("Gimbal 04/4C ACK", f.payload)
            return
        }
        if (f.cmdSet == 0x04 && f.cmdId == 0x05) {
            val pos = DumlCodec.parseGimbalPushPosition(f.payload) ?: return
            latestPitch = pos.pitchDeg
            latestYaw = pos.yawDeg
            main.post { onTelemetry?.invoke(pos.yawDeg, pos.pitchDeg, pos.rollDeg) }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0x02 && (f.cmdType and 0x80) != 0) {
            pendingRecAcked = true
            recRetryFuture?.cancel(false)
            recRetryFuture = null
            log("Camera REC ACK (${if (pendingRecTarget == true) "START" else "STOP"})", f.payload)
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0x80 && f.payload.isNotEmpty()) {
            val rec = (f.payload[0].toInt() and 0x80) != 0
            lastReportedRecording = rec
            if (pendingRecTarget == rec) {
                pendingRecAcked = true
                recRetryFuture?.cancel(false)
                recRetryFuture = null
            }
            val elapsed = if (f.payload.size >= 31) DumlCodec.readU16LE(f.payload, 29) else null
            main.post { onCameraStatus?.invoke(rec, elapsed) }
            return
        }
        if (f.cmdSet == 0x0D && f.cmdId == 0x02 && f.payload.size >= 33) {
            val pct = f.payload[20].toInt() and 0xFF
            if (pct <= 100) main.post { onBattery?.invoke(pct) }
            return
        }
        if (f.cmdSet == 0x00 && f.cmdId == 0x99) {
            val sub = DumlCodec.parseSubscribePush(f.payload) ?: return
            when {
                sub.first == "cam_sensor_aspect_ratio" && sub.second.isNotEmpty() -> {
                    val orient = if ((sub.second[0].toInt() and 0xFF) == 0x01) {
                        DumlCodec.CameraOrientation.PORTRAIT
                    } else {
                        DumlCodec.CameraOrientation.LANDSCAPE
                    }
                    latestOrientation = orient
                    main.post { onOrientation?.invoke(orient) }
                }
                sub.first == "cam_video_param_v2" && sub.second.size >= 2 -> {
                    val res = sub.second[0].toInt() and 0xFF
                    val fpsCode = sub.second[1].toInt() and 0xFF
                    latestVideoResCode = res
                    if (DumlCodec.PORTRAIT_RESOLUTION_CODES.contains(res)) {
                        latestOrientation = DumlCodec.CameraOrientation.PORTRAIT
                        main.post { onOrientation?.invoke(DumlCodec.CameraOrientation.PORTRAIT) }
                    }
                    val resKey = SetupCodec.findResolutionKeyByCode(res)
                    val fpsVal = SetupCodec.findFpsByCode(fpsCode)
                    main.post { onVideoParam?.invoke(resKey, fpsVal) }
                }
                sub.first == "cam_lens_state" -> {
                    val lens = DumlCodec.parseCamLensState(sub.second) ?: return
                    main.post { onLensState?.invoke(lens.first, lens.second, lens.third) }
                }
            }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0x89) {
            if (System.currentTimeMillis() - trackClearedAtMs < 1200L) return
            val box = DumlCodec.parseTrackingLivePush(f.payload) ?: return
            trackingActive = true
            main.post { onTracking?.invoke(true, box) }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0xA5) {
            if (System.currentTimeMillis() - trackClearedAtMs < 1200L) return
            val poll = DumlCodec.parseTrackingPoll(f.payload) ?: return
            if (poll.first) {
                trackingActive = true
                main.post { onTracking?.invoke(true, poll.second) }
            } else if (trackingActive) {
                trackingActive = false
                stopTrackPolling()
                main.post { onTracking?.invoke(false, null) }
            }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0x8E) {
            val ft = DumlCodec.parseFocusTrackReply(f.payload)
            if (ft != null) main.post { onFocusTrack?.invoke(ft) }
            if (f.payload.size >= 8 && (f.payload[0].toInt() and 0xFF) == 0x00 && (f.payload[2].toInt() and 0xFF) == 0x01) {
                val pid = DumlCodec.readU16LE(f.payload, 3)
                val v = f.payload[7].toInt() and 0xFF
                if (pid == 0x000F) {
                    val found = SetupCodec.ISO_MAX_CODES.entries.firstOrNull { it.value == v }?.key
                    if (found != null) main.post { onParamReadback?.invoke("isoMax", found) }
                } else if (pid == 0x0020) {
                    main.post { onParamReadback?.invoke("audioChannel", if (v == 0x01) "mono" else "stereo") }
                }
            }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0xB8 && (f.cmdType and 0x80) != 0) {
            val code = if (f.payload.isNotEmpty()) f.payload[0].toInt() and 0xFF else 0
            val rel = pendingRelativeZoom
            pendingRelativeZoom = null
            if (code != 0 && rel != null) {
                runIo {
                    sendDuml(0x02, 0xB8, byteArrayOf(0x01, 0x4A, rel.first.toByte(), 0x00), 0x01, 0, 2)
                    Thread.sleep(rel.second.coerceIn(120, 2000).toLong())
                    if (!closed) {
                        sendDuml(0x02, 0xB8, byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00), 0x01, 0, 2)
                    }
                }
            }
            return
        }
    }

    private fun log(label: String, pkt: ByteArray? = null) {
        main.post { onLog?.invoke(slotId, "UDP:$ip:$port", label, pkt?.let { DumlCodec.formatHex(it) } ?: "") }
    }
}
