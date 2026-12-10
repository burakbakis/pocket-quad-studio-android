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
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Pure Java Socket/DatagramSocket driver for DJI Osmo Pocket 3 TCP/7001 + UDP/9004 session.
 */
class DjiUdpSession(
    val slotId: Int,
    val ip: String,
    val port: Int = 9004,
    val tcpPokePort: Int = 7001
) {
    var onLog: ((Int, String, String, String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    var onTelemetry: ((Double, Double, Double) -> Unit)? = null
    var onCameraStatus: ((Boolean, Int?) -> Unit)? = null
    var onBattery: ((Int) -> Unit)? = null
    var onOrientation: ((DumlCodec.CameraOrientation) -> Unit)? = null
    var onLensState: ((DumlCodec.FocusMode?, Double?, Double?) -> Unit)? = null
    var onFocusTrack: ((DumlCodec.FocusTrackMode) -> Unit)? = null
    var onTracking: ((Boolean, DumlCodec.TrackingBox?) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadScheduledExecutor()
    private var rxThread: Thread? = null
    private var sock: DatagramSocket? = null
    private var destAddr: InetAddress? = null
    private var loopFuture: ScheduledFuture<*>? = null
    private var trackPollFuture: ScheduledFuture<*>? = null

    @Volatile private var ready = false
    @Volatile private var closed = false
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

    @Volatile private var joyPan = 0.0
    @Volatile private var joyTilt = 0.0
    @Volatile private var joyNeedsNeutral = false
    @Volatile private var presetTarget: Pair<Double, Double>? = null
    @Volatile private var latestYaw = 0.0
    @Volatile private var latestPitch = 0.0
    @Volatile private var latestVideoResCode: Int? = null
    @Volatile private var latestOrientation = DumlCodec.CameraOrientation.LANDSCAPE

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

    fun connect() {
        ioExec.execute {
            if (closed) return@execute
            tcpPoke()
            if (closed) return@execute

            try {
                destAddr = InetAddress.getByName(ip)
                val ds = DatagramSocket()
                ds.soTimeout = 0
                sock = ds
            } catch (err: Throwable) {
                log("UDP acilamadi: ${err.message}")
                close()
                return@execute
            }

            rxThread = Thread({ receiveLoop() }, "dji-udp-rx-$slotId").apply {
                isDaemon = true
                start()
            }

            val hsPayload = HANDSHAKE_TEMPLATE.copyOf()
            DumlCodec.writeU16LE(hsPayload, 0, baseSeq)
            handshakeReplySeen = false
            var attempts = 0
            while (!closed && !handshakeReplySeen && attempts < 12) {
                attempts += 1
                sendRaw(0x00, hsPayload)
                Thread.sleep(250)
            }
            if (!handshakeReplySeen || closed) {
                log("UDP/9004 handshake basarisiz")
                close()
                return@execute
            }
            log("UDP/9004 handshake OK")

            for (i in 0 until 4) {
                if (closed) return@execute
                Thread.sleep(220)
                sendAck()
            }

            udpSeq = (camChannel + 8) and 0xFFFF
            lastTxSeq = camChannel
            peerAckedTxSeq = camChannel

            sendDuml(0x00, 0x81, APP_DEVICE_INFO, 0x08, 2, 4); Thread.sleep(250); sendAck()
            sendDuml(0x00, 0x88, APP_PRESENCE, 0x08, 1, 2); Thread.sleep(250); sendAck()
            sendDuml(0x03, 0xDA, GIMBAL_INIT, 0x03, 0, 2); Thread.sleep(250); sendAck()
            sendDuml(0x04, 0x50, GIMBAL_HEARTBEAT, 0x04, 0, 2); Thread.sleep(350); sendAck()

            if (closed) return@execute
            ready = true
            log("UDP/9004 Session READY (PTZ, Track & AF aktif)")
            main.post { onReady?.invoke() }

            loopFuture = ioExec.scheduleAtFixedRate({ controlTick() }, 50, 50, TimeUnit.MILLISECONDS)
            subscribeCameraTelemetry()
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
            "cam_fov" to 0x69E2L
        )
        for ((key, subId) in keys) {
            if (closed) return
            sendDuml(0x00, 0x99, DumlCodec.buildSubscribePayload(key, subId), 0x08, 1, 2)
            Thread.sleep(45)
        }
        if (!closed) {
            sendDuml(0x02, 0x8E, DumlCodec.buildFocusTrackGetPayload(), 0x01, 0, 2)
        }
    }

    // MARK: - Controls

    fun setJoystick(panNorm: Double, tiltNorm: Double) {
        joyPan = panNorm.coerceIn(-1.0, 1.0)
        joyTilt = tiltNorm.coerceIn(-1.0, 1.0)
        if (ready && abs(joyPan) <= 0.02 && abs(joyTilt) <= 0.02) {
            ioExec.execute {
                sendJoystickValues(0.0, 0.0)
                joyNeedsNeutral = false
            }
        }
    }

    fun recenter() {
        ioExec.execute {
            presetTarget = null
            sendDuml(0x04, 0x4C, byteArrayOf(0xFE.toByte(), 0x08), 0x04, 0, 2, "Gimbal RECENTER")
        }
    }

    fun flip180() {
        ioExec.execute {
            presetTarget = null
            sendDuml(0x04, 0x4C, byteArrayOf(0xFE.toByte(), 0x09), 0x04, 0, 2, "Gimbal Flip 180")
        }
    }

    fun goToPreset(panDeg: Double, tiltDeg: Double) {
        presetTarget = panDeg to tiltDeg
    }

    fun setRecording(start: Boolean) {
        ioExec.execute {
            sendDuml(0x02, 0x02, byteArrayOf(if (start) 0x01 else 0x00), 0x01, 0, 2, if (start) "Camera REC START" else "Camera REC STOP")
        }
    }

    fun setFrameRate(fps: Int) {
        val code = when (fps) {
            24 -> 0x01; 25 -> 0x02; 30 -> 0x03; 48 -> 0x04; 50 -> 0x05; 60 -> 0x06; else -> 0x02
        }
        ioExec.execute {
            val res = latestVideoResCode ?: if (latestOrientation == DumlCodec.CameraOrientation.PORTRAIT) 0x42 else 0x0A
            sendDuml(0x02, 0x18, byteArrayOf(res.toByte(), code.toByte(), 0x00, 0x00, 0x00), 0x01, 0, 2, "Set FPS -> ${fps}p")
        }
    }

    fun setZoom(targetZoom: Double, prevZoom: Double = 1.0) {
        val z = targetZoom.coerceIn(1.0, 4.0)
        val pos = (z * 217.0).roundToInt()
        val delta = z - prevZoom
        ioExec.execute {
            pendingRelativeZoom = if (abs(delta) >= 0.05) {
                (if (delta > 0) 0x01 else 0x00) to (abs(delta) * 550).roundToInt()
            } else null
            sendDuml(
                0x02,
                0xB8,
                byteArrayOf(0x0A, 0x4E, (pos and 0xFF).toByte(), ((pos ushr 8) and 0xFF).toByte()),
                0x01,
                0,
                2,
                String.format("Zoom %.1fx", z)
            )
        }
    }

    fun setActiveTrack(enabled: Boolean, box: DumlCodec.TrackingBox? = null) {
        ioExec.execute {
            if (!enabled) {
                stopTrackPolling()
                trackClearedAtMs = System.currentTimeMillis()
                trackingActive = false
                sendDuml(0x02, 0xA6, DumlCodec.buildClearTrackingBoxPayload(), 0x01, 0, 2, "ActiveTrack CLEAR")
                return@execute
            }
            presetTarget = null
            trackClearedAtMs = 0L
            trackingActive = true
            val id = trackId
            trackId = (trackId % 0xFFFF) + 1
            val target = box ?: DumlCodec.TrackingBox()
            sendDuml(
                0x02,
                0xA6,
                DumlCodec.buildTrackingBoxPayload(id, target),
                0x01,
                0,
                2,
                "ActiveTrack SET (${(target.x * 100).roundToInt()}%, ${(target.y * 100).roundToInt()}%)"
            )
            startTrackPolling()
        }
    }

    fun setFocusMode(mode: DumlCodec.FocusMode) {
        ioExec.execute {
            sendDuml(0x02, 0x24, DumlCodec.buildFocusModePayload(mode), 0x01, 0, 2, "Focus -> ${mode.label}")
        }
    }

    fun setFocusTrackMode(trackMode: DumlCodec.FocusTrackMode) {
        ioExec.execute {
            sendDuml(0x02, 0x8E, DumlCodec.buildFocusTrackSetPayload(trackMode), 0x01, 0, 2, "AF Track -> ${trackMode.label}")
        }
    }

    fun tapFocus(x: Double, y: Double) {
        ioExec.execute {
            if (trackingActive) {
                stopTrackPolling()
                trackClearedAtMs = System.currentTimeMillis()
                trackingActive = false
                sendDuml(0x02, 0xA6, DumlCodec.buildClearTrackingBoxPayload(), 0x01, 0, 2)
                Thread.sleep(30)
            }
            if (closed) return@execute
            sendDuml(0x02, 0x22, DumlCodec.buildTapFocusPreparePayload(), 0x01, 0, 2)
            Thread.sleep(20)
            if (closed) return@execute
            sendDuml(0x02, 0x30, DumlCodec.buildTapFocusPointPayload(x, y), 0x01, 0, 2, "Tap Focus (${(x * 100).roundToInt()}%, ${(y * 100).roundToInt()}%)")
            Thread.sleep(35)
            if (closed) return@execute
            sendDuml(0x02, 0x68, DumlCodec.buildTapFocusLiveHintPayload(), 0x01, 0, 2)
            Thread.sleep(25)
            if (closed) return@execute
            sendDuml(0x02, 0x32, DumlCodec.buildTapFocusCommitPayload(x, y), 0x01, 0, 2)
        }
    }

    fun close() {
        closed = true
        ready = false
        loopFuture?.cancel(false)
        loopFuture = null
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
        if (tick % 4 == 0) sendAck()
        if (tick % 20 == 0) {
            sendDuml(0x04, 0x50, GIMBAL_HEARTBEAT, 0x04, 0, 2)
            sendDuml(0x00, 0x88, APP_PRESENCE, 0x08, 1, 2)
        }
        val target = presetTarget
        if (target != null) {
            var yawErr = target.first - latestYaw
            if (yawErr > 180) yawErr -= 360
            if (yawErr < -180) yawErr += 360
            val pitchErr = target.second - latestPitch
            if (abs(yawErr) < 1.5 && abs(pitchErr) < 1.5) {
                presetTarget = null
                sendJoystickValues(0.0, 0.0)
            } else {
                sendJoystickValues((yawErr / 25.0).coerceIn(-0.8, 0.8), (pitchErr / 20.0).coerceIn(-0.8, 0.8))
            }
            return
        }
        if (abs(joyPan) > 0.02 || abs(joyTilt) > 0.02) {
            sendJoystickValues(joyPan, joyTilt)
            joyNeedsNeutral = true
        } else if (joyNeedsNeutral) {
            sendJoystickValues(0.0, 0.0)
            joyNeedsNeutral = false
        }
    }

    private fun sendJoystickValues(panNorm: Double, tiltNorm: Double) {
        val pitchVal = (1024 + tiltNorm * 330).roundToInt().coerceIn(474, 1574)
        val yawVal = (1024 + panNorm * 330).roundToInt().coerceIn(474, 1574)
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
        val payload = encodeAckPayload(rxType2Seq, rxType3Seq, peerAckedTxSeq, lastTxSeq)
        val hdr = encodeUdpHeader(0x04, payload.size, sessionId, 0)
        val pkt = hdr + payload
        try {
            ds.send(DatagramPacket(pkt, pkt.size, addr, port))
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun sendDuml(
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
        val pktType = data[6].toInt() and 0xFF
        val seq = DumlCodec.readU16LE(data, 4)
        if (data.size >= 10) {
            val ch = DumlCodec.readU16LE(data, 8)
            if (ch != 0) camChannel = ch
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
            if (ackTx != 0) peerAckedTxSeq = ackTx
        }
        if (data.size > 20) {
            for (frame in DumlCodec.scanFrames(data, 20)) {
                handleDumlFrame(frame)
            }
        }
    }

    private fun handleDumlFrame(f: DumlCodec.Frame) {
        if (f.cmdSet == 0x04 && f.cmdId == 0x05) {
            val pos = DumlCodec.parseGimbalPushPosition(f.payload) ?: return
            latestPitch = pos.pitchDeg
            latestYaw = pos.yawDeg
            main.post { onTelemetry?.invoke(pos.yawDeg, pos.pitchDeg, pos.rollDeg) }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0x80 && f.payload.isNotEmpty()) {
            val rec = (f.payload[0].toInt() and 0x80) != 0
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
                    latestVideoResCode = res
                    if (DumlCodec.PORTRAIT_RESOLUTION_CODES.contains(res)) {
                        latestOrientation = DumlCodec.CameraOrientation.PORTRAIT
                        main.post { onOrientation?.invoke(DumlCodec.CameraOrientation.PORTRAIT) }
                    }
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
            val mode = DumlCodec.parseFocusTrackReply(f.payload) ?: return
            main.post { onFocusTrack?.invoke(mode) }
            return
        }
        if (f.cmdSet == 0x02 && f.cmdId == 0xB8 && (f.cmdType and 0x80) != 0) {
            val code = f.payload.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
            val rel = pendingRelativeZoom
            pendingRelativeZoom = null
            if (code != 0x00 && rel != null) {
                sendDuml(0x02, 0xB8, byteArrayOf(0x01, 0x4A, rel.first.toByte(), 0x00), 0x01, 0, 2)
                ioExec.schedule({
                    if (!closed) {
                        sendDuml(0x02, 0xB8, byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00), 0x01, 0, 2)
                    }
                }, rel.second.coerceIn(120, 2000).toLong(), TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun log(label: String, pkt: ByteArray? = null) {
        val hex = pkt?.let { DumlCodec.formatHex(it) } ?: ""
        main.post { onLog?.invoke(slotId, "UDP:$ip:$port", label, hex) }
    }
}
