package com.pocketquad.studio.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * DJI DUML Binary Protocol Codec verified against Osmo Pocket 3 hardware.
 * CRC-8: Poly 0x31 reflected -> 0x8C, Init 0x77.
 * CRC-16: Poly 0x1021 reflected -> 0x8408, Init 0x3692.
 */
object DumlCodec {
    const val MAGIC: Byte = 0x55
    const val VERSION = 0x01
    const val HEADER_SIZE = 11
    const val FOOTER_SIZE = 2
    const val MIN_PACKET_SIZE = 13

    object Subsystem {
        const val CAMERA = 0x01
        const val APP = 0x02
        const val GIMBAL = 0x04
        const val RC = 0x06
        const val WIFI = 0x07
        const val TRANSCODER = 0x08
    }

    object CmdSet {
        const val GENERAL = 0x00
        const val CAMERA = 0x01
        const val SETTINGS = 0x02
        const val GIMBAL_EXT = 0x04
        const val WIFI = 0x07
        const val TRANSCODER = 0x08
        const val BATTERY = 0x0D
    }

    val PORTRAIT_RESOLUTION_CODES = setOf(0x42, 0x43, 0x6C)

    data class Frame(
        val version: Int,
        val length: Int,
        val sender: Int,
        val target: Int,
        val seq: Int,
        val cmdType: Int,
        val cmdSet: Int,
        val cmdId: Int,
        val payload: ByteArray
    )

    data class GimbalPosition(
        val pitchDeg: Double,
        val rollDeg: Double,
        val yawDeg: Double
    )

    data class TrackingBox(
        var x: Double = 0.5,
        var y: Double = 0.45,
        var w: Double = 0.16,
        var h: Double = 0.24
    )

    enum class FocusMode(val wireByte: Int, val label: String) {
        CONTINUOUS(0x02, "AF-C"),
        SINGLE(0x01, "AF-S")
    }

    enum class FocusTrackMode(val wireCode: Int, val label: String) {
        DEFAULT(0x00, "Default"),
        SHOWCASE(0x01, "Showcase"),
        LOCK(0x02, "Lock"),
        PRIORITY(0x03, "Priority");

        companion object {
            fun fromWireCode(code: Int): FocusTrackMode? = values().firstOrNull { it.wireCode == code }
        }
    }

    enum class CameraOrientation(val badgeText: String) {
        LANDSCAPE("16:9"),
        PORTRAIT("9:16")
    }

    fun crc8(buf: ByteArray, offset: Int = 0, len: Int = buf.size - offset): Int {
        var crc = 0x77
        for (i in offset until (offset + len)) {
            crc = crc xor (buf[i].toInt() and 0xFF)
            for (b in 0 until 8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8C else (crc ushr 1)
            }
        }
        return crc and 0xFF
    }

    fun crc16(buf: ByteArray, offset: Int = 0, len: Int = buf.size - offset): Int {
        var crc = 0x3692
        for (i in offset until (offset + len)) {
            crc = crc xor (buf[i].toInt() and 0xFF)
            for (b in 0 until 8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8408 else (crc ushr 1)
            }
        }
        return crc and 0xFFFF
    }

    fun buildPacket(
        sender: Int = Subsystem.APP,
        target: Int,
        seq: Int = 1,
        cmdType: Int = 0x40,
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray = ByteArray(0)
    ): ByteArray {
        val totalLen = MIN_PACKET_SIZE + payload.size
        require(totalLen <= 1023) { "DUML packet too large: $totalLen" }
        val buf = ByteArray(totalLen)
        buf[0] = MAGIC
        buf[1] = (totalLen and 0xFF).toByte()
        buf[2] = (((VERSION and 0x3F) shl 2) or ((totalLen ushr 8) and 0x03)).toByte()
        buf[3] = crc8(buf, 0, 3).toByte()
        buf[4] = (sender and 0xFF).toByte()
        buf[5] = (target and 0xFF).toByte()
        buf[6] = (seq and 0xFF).toByte()
        buf[7] = ((seq ushr 8) and 0xFF).toByte()
        buf[8] = (cmdType and 0xFF).toByte()
        buf[9] = (cmdSet and 0xFF).toByte()
        buf[10] = (cmdId and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, buf, HEADER_SIZE, payload.size)
        }
        val c16 = crc16(buf, 0, totalLen - FOOTER_SIZE)
        buf[totalLen - 2] = (c16 and 0xFF).toByte()
        buf[totalLen - 1] = ((c16 ushr 8) and 0xFF).toByte()
        return buf
    }

    fun parsePacket(buf: ByteArray, offset: Int = 0): Frame? {
        val avail = buf.size - offset
        if (avail < MIN_PACKET_SIZE || buf[offset] != MAGIC) return null
        val len = (buf[offset + 1].toInt() and 0xFF) or ((buf[offset + 2].toInt() and 0x03) shl 8)
        val ver = (buf[offset + 2].toInt() ushr 2) and 0x3F
        if (len < MIN_PACKET_SIZE || avail < len) return null
        if ((buf[offset + 3].toInt() and 0xFF) != crc8(buf, offset, 3)) return null
        val expected16 = crc16(buf, offset, len - FOOTER_SIZE)
        val actual16 = (buf[offset + len - 2].toInt() and 0xFF) or ((buf[offset + len - 1].toInt() and 0xFF) shl 8)
        if (actual16 != expected16) return null

        val seq = (buf[offset + 6].toInt() and 0xFF) or ((buf[offset + 7].toInt() and 0xFF) shl 8)
        val payload = buf.copyOfRange(offset + HEADER_SIZE, offset + len - FOOTER_SIZE)
        return Frame(
            version = ver,
            length = len,
            sender = buf[offset + 4].toInt() and 0xFF,
            target = buf[offset + 5].toInt() and 0xFF,
            seq = seq,
            cmdType = buf[offset + 8].toInt() and 0xFF,
            cmdSet = buf[offset + 9].toInt() and 0xFF,
            cmdId = buf[offset + 10].toInt() and 0xFF,
            payload = payload
        )
    }

    fun scanFrames(buf: ByteArray, offset: Int = 0): List<Frame> {
        val out = mutableListOf<Frame>()
        var i = offset
        while (i + MIN_PACKET_SIZE <= buf.size) {
            if (buf[i] == MAGIC) {
                val frame = parsePacket(buf, i)
                if (frame != null) {
                    out.add(frame)
                    i += frame.length
                    continue
                }
            }
            i += 1
        }
        return out
    }

    // MARK: - BLE Provisioning Builders

    fun buildPairingPinPacket(identifier: String = "001749319286102", pin: String = "5160", seq: Int = 1): ByteArray {
        val idBytes = identifier.toByteArray(Charsets.UTF_8)
        val pinBytes = pin.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + idBytes.size + pinBytes.size)
        payload[0] = (idBytes.size and 0xFF).toByte()
        System.arraycopy(idBytes, 0, payload, 1, idBytes.size)
        payload[1 + idBytes.size] = (pinBytes.size and 0xFF).toByte()
        System.arraycopy(pinBytes, 0, payload, 2 + idBytes.size, pinBytes.size)
        return buildPacket(target = Subsystem.WIFI, seq = seq, cmdSet = CmdSet.WIFI, cmdId = 0x45, payload = payload)
    }

    fun buildWifiConnectPacket(ssid: String, password: String, seq: Int = 1): ByteArray {
        val ssidBytes = ssid.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + ssidBytes.size + passBytes.size)
        payload[0] = (ssidBytes.size and 0xFF).toByte()
        System.arraycopy(ssidBytes, 0, payload, 1, ssidBytes.size)
        payload[1 + ssidBytes.size] = (passBytes.size and 0xFF).toByte()
        System.arraycopy(passBytes, 0, payload, 2 + ssidBytes.size, passBytes.size)
        return buildPacket(target = Subsystem.WIFI, seq = seq, cmdSet = CmdSet.WIFI, cmdId = 0x47, payload = payload)
    }

    fun buildPrepareStreamStage1Packet(stage: Int = 0x1A, seq: Int = 1): ByteArray =
        buildPacket(target = Subsystem.TRANSCODER, seq = seq, cmdSet = CmdSet.SETTINGS, cmdId = 0xE1, payload = byteArrayOf(stage.toByte()))

    fun buildPrepareStreamStage2Packet(seq: Int = 1): ByteArray =
        buildPacket(target = Subsystem.TRANSCODER, seq = seq, cmdSet = CmdSet.SETTINGS, cmdId = 0x8E, payload = byteArrayOf(0x00, 0x01, 0x1C, 0x00))

    fun buildConfigureStreamingPacket(
        rtmpUrl: String,
        bitrateKbps: Int = 4000,
        fps: Int = 25,
        resolution: String = "720p",
        seq: Int = 1
    ): ByteArray {
        val urlBytes = rtmpUrl.toByteArray(Charsets.UTF_8)
        val resCode = when (resolution) {
            "1080p" -> 0x0A
            "480p" -> 0x47
            else -> 0x04
        }
        val fpsCode = if (fps >= 30) 0x03 else 0x02
        val payload = ByteArray(14 + urlBytes.size)
        payload[0] = 0x00
        payload[1] = 0x2A
        payload[2] = 0x00
        payload[3] = resCode.toByte()
        writeU16LE(payload, 4, bitrateKbps)
        payload[6] = 0x02
        payload[7] = 0x00
        payload[8] = fpsCode.toByte()
        writeU16LE(payload, 12, urlBytes.size)
        System.arraycopy(urlBytes, 0, payload, 14, urlBytes.size)
        return buildPacket(target = Subsystem.TRANSCODER, seq = seq, cmdSet = CmdSet.TRANSCODER, cmdId = 0x78, payload = payload)
    }

    fun buildStartLiveStreamPacket(seq: Int = 1): ByteArray =
        buildPacket(
            target = Subsystem.TRANSCODER,
            seq = seq,
            cmdSet = CmdSet.SETTINGS,
            cmdId = 0x8E,
            payload = byteArrayOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x01)
        )

    fun buildStopLiveStreamPacket(seq: Int = 1): ByteArray =
        buildPacket(
            target = Subsystem.TRANSCODER,
            seq = seq,
            cmdSet = CmdSet.SETTINGS,
            cmdId = 0x8E,
            payload = byteArrayOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x00)
        )

    // MARK: - Telemetry Subscriptions, ActiveTrack, AutoFocus

    fun buildSubscribePayload(key: String, subId: Long = 0x69DF): ByteArray {
        val nb = key.toByteArray(Charsets.UTF_8)
        val p = ByteArray(15 + nb.size + 4)
        p[0] = 0x02
        p[1] = 0x02
        writeU32LE(p, 4, subId)
        writeU16LE(p, 11, nb.size + 6)
        writeU16LE(p, 13, nb.size)
        System.arraycopy(nb, 0, p, 15, nb.size)
        return p
    }

    fun parseSubscribePush(payload: ByteArray): Pair<String, ByteArray>? {
        if (payload.size < 24 || (payload[0].toInt() and 0xFF) != 0x02 || (payload[1].toInt() and 0xFF) != 0x06) return null
        val nameLen = readU16LE(payload, 13)
        if (nameLen <= 0 || nameLen >= 80 || 15 + nameLen + 8 > payload.size) return null
        val name = String(payload, 15, nameLen, Charsets.UTF_8)
        if (name.isEmpty()) return null
        val valLenAt = 15 + nameLen + 6
        val valLen = readU16LE(payload, valLenAt)
        val valAt = valLenAt + 2
        if (valAt + valLen > payload.size) return null
        return name to payload.copyOfRange(valAt, valAt + valLen)
    }

    fun buildTrackingBoxPayload(id: Int = 1, box: TrackingBox): ByteArray {
        val p = ByteArray(21)
        p[0] = 0x01
        writeU16LE(p, 3, id)
        writeFloatLE(p, 5, box.x.coerceIn(0.0, 1.0).toFloat())
        writeFloatLE(p, 9, box.y.coerceIn(0.0, 1.0).toFloat())
        writeFloatLE(p, 13, box.w.coerceIn(0.05, 0.95).toFloat())
        writeFloatLE(p, 17, box.h.coerceIn(0.05, 0.95).toFloat())
        return p
    }

    fun buildClearTrackingBoxPayload(): ByteArray = ByteArray(21)

    fun buildPollTrackingPayload(): ByteArray = byteArrayOf(0x00)

    fun parseTrackingLivePush(payload: ByteArray): TrackingBox? {
        if (payload.size < 23) return null
        for (i in 0 until 5) {
            if (payload[i].toInt() != 0) return null
        }
        return parseBoxFloats(payload, 7, 0.02)
    }

    fun parseTrackingPoll(payload: ByteArray): Pair<Boolean, TrackingBox?>? {
        if (payload.size < 4 || payload[0].toInt() != 0 || payload[2].toInt() != 0 || payload[3].toInt() != 0) return null
        return when (payload[1].toInt() and 0xFF) {
            0x00 -> false to null
            0x01 -> {
                val box = if (payload.size >= 20) parseBoxFloats(payload, 4, 0.02) else null
                true to box
            }
            else -> null
        }
    }

    fun buildFocusModePayload(mode: FocusMode): ByteArray = byteArrayOf(mode.wireByte.toByte())

    fun buildFocusTrackSetPayload(trackMode: FocusTrackMode): ByteArray =
        byteArrayOf(0x01, 0x01, 0x3B, 0x00, 0x02, 0x01, trackMode.wireCode.toByte())

    fun buildFocusTrackGetPayload(): ByteArray = byteArrayOf(0x00, 0x01, 0x3B, 0x00)

    fun parseFocusTrackReply(payload: ByteArray): FocusTrackMode? {
        if (payload.size < 8 ||
            (payload[0].toInt() and 0xFF) != 0x00 ||
            (payload[1].toInt() and 0xFF) != 0x00 ||
            (payload[2].toInt() and 0xFF) != 0x01 ||
            readU16LE(payload, 3) != 0x003B ||
            (payload[5].toInt() and 0xFF) != 0x02 ||
            (payload[6].toInt() and 0xFF) != 0x01
        ) return null
        return FocusTrackMode.fromWireCode(payload[7].toInt() and 0xFF)
    }

    fun parseCamLensState(value: ByteArray): Triple<FocusMode?, Double?, Double?>? {
        if (value.isEmpty()) return null
        val b = value[0].toInt() and 0xFF
        val mode = when (b) {
            0x01, 0xB1 -> FocusMode.SINGLE
            0x02, 0xB2 -> FocusMode.CONTINUOUS
            else -> null
        }
        var fx: Double? = null
        var fy: Double? = null
        if (value.size >= 9) {
            val rx = readFloatLE(value, 1)
            val ry = readFloatLE(value, 5)
            if (rx != null && ry != null && rx in 0.0..1.0 && ry in 0.0..1.0) {
                fx = rx
                fy = ry
            }
        }
        if (mode == null && fx == null) return null
        return Triple(mode, fx, fy)
    }

    fun buildTapFocusPreparePayload(): ByteArray = byteArrayOf(0x02)

    fun buildTapFocusPointPayload(x: Double, y: Double): ByteArray {
        val p = ByteArray(21)
        writeFloatLE(p, 0, x.coerceIn(0.0, 1.0).toFloat())
        writeFloatLE(p, 4, y.coerceIn(0.0, 1.0).toFloat())
        return p
    }

    fun buildTapFocusLiveHintPayload(): ByteArray = byteArrayOf(0x08)

    fun buildTapFocusCommitPayload(x: Double, y: Double): ByteArray {
        val p = ByteArray(20)
        p[0] = 0x00; p[1] = 0x02; p[2] = 0x01; p[3] = 0x00
        writeFloatLE(p, 4, x.coerceIn(0.0, 1.0).toFloat())
        writeFloatLE(p, 8, y.coerceIn(0.0, 1.0).toFloat())
        return p
    }

    fun parseGimbalPushPosition(payload: ByteArray): GimbalPosition? {
        if (payload.size < 6) return null
        val pitchRaw = if (payload.size >= 22) -readI16LE(payload, 20) else readI16LE(payload, 0)
        val rollRaw = readI16LE(payload, 2)
        val yawRaw = readI16LE(payload, 4)
        return GimbalPosition(
            pitchDeg = pitchRaw / 10.0,
            rollDeg = rollRaw / 10.0,
            yawDeg = yawRaw / 10.0
        )
    }

    fun formatHex(data: ByteArray): String =
        data.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) }

    // MARK: - Little Endian Helpers

    private fun parseBoxFloats(data: ByteArray, offset: Int, minSize: Double): TrackingBox? {
        if (offset + 16 > data.size) return null
        val x = readFloatLE(data, offset) ?: return null
        val y = readFloatLE(data, offset + 4) ?: return null
        val w = readFloatLE(data, offset + 8) ?: return null
        val h = readFloatLE(data, offset + 12) ?: return null
        if (x !in 0.0..1.0 || y !in 0.0..1.0 || w !in minSize..1.0 || h !in minSize..1.0) return null
        return TrackingBox(x, y, w, h)
    }

    fun readU16LE(d: ByteArray, i: Int): Int =
        (d[i].toInt() and 0xFF) or ((d[i + 1].toInt() and 0xFF) shl 8)

    fun readI16LE(d: ByteArray, i: Int): Int =
        readU16LE(d, i).toShort().toInt()

    fun writeU16LE(d: ByteArray, i: Int, v: Int) {
        d[i] = (v and 0xFF).toByte()
        d[i + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    fun writeU32LE(d: ByteArray, i: Int, v: Long) {
        d[i] = (v and 0xFF).toByte()
        d[i + 1] = ((v ushr 8) and 0xFF).toByte()
        d[i + 2] = ((v ushr 16) and 0xFF).toByte()
        d[i + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    fun writeFloatLE(d: ByteArray, i: Int, value: Float) {
        val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value)
        val arr = bb.array()
        System.arraycopy(arr, 0, d, i, 4)
    }

    fun readFloatLE(d: ByteArray, i: Int): Double? {
        if (i + 4 > d.size) return null
        val f = ByteBuffer.wrap(d, i, 4).order(ByteOrder.LITTLE_ENDIAN).float
        return if (f.isFinite()) f.toDouble() else null
    }
}
