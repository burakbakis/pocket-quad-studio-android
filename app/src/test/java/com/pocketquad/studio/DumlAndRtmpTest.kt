package com.pocketquad.studio

import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.video.Amf0
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class DumlAndRtmpTest {

    @Test
    fun dumlRoundTripAndCrcMatch() {
        val pkt = DumlCodec.buildPacket(
            sender = DumlCodec.Subsystem.APP,
            target = DumlCodec.Subsystem.GIMBAL,
            seq = 0x1234,
            cmdType = 0x40,
            cmdSet = DumlCodec.CmdSet.GIMBAL_EXT,
            cmdId = 0x4C,
            payload = byteArrayOf(0x01, 0x00)
        )
        val frame = DumlCodec.parsePacket(pkt)
        assertNotNull(frame)
        assertEquals(DumlCodec.Subsystem.APP, frame!!.sender)
        assertEquals(DumlCodec.Subsystem.GIMBAL, frame.target)
        assertEquals(0x1234, frame.seq)
        assertEquals(DumlCodec.CmdSet.GIMBAL_EXT, frame.cmdSet)
        assertEquals(0x4C, frame.cmdId)
        assertEquals(2, frame.payload.size)

        // Corrupt one payload byte -> CRC-16 fails
        val corrupted = pkt.copyOf()
        corrupted[DumlCodec.HEADER_SIZE] = (corrupted[DumlCodec.HEADER_SIZE].toInt() xor 0xFF).toByte()
        assertNull(DumlCodec.parsePacket(corrupted))
    }

    @Test
    fun portraitConfigureStreamingDefaultsTo25p() {
        val pkt = DumlCodec.buildConfigureStreamingPacket(
            rtmpUrl = "rtmp://192.168.0.104:1935/live/cam1",
            bitrateKbps = 4000,
            fps = 25,
            resolution = "720p",
            seq = 5
        )
        val frame = DumlCodec.parsePacket(pkt)
        assertNotNull(frame)
        assertEquals(DumlCodec.CmdSet.TRANSCODER, frame!!.cmdSet)
        assertEquals(0x78, frame.cmdId)
    }

    @Test
    fun activeTrackBoxRoundTrip() {
        val payload = DumlCodec.buildTrackingBoxPayload(1, DumlCodec.TrackingBox(0.5, 0.45, 0.20, 0.30))
        assertEquals(21, payload.size)
        assertEquals(0x01, payload[0].toInt() and 0xFF)
        assertEquals(1, DumlCodec.readU16LE(payload, 3))

        // Live push format: 5 zero bytes + u16 + 4 floats
        val push = ByteArray(23)
        DumlCodec.writeFloatLE(push, 7, 0.42f)
        DumlCodec.writeFloatLE(push, 11, 0.51f)
        DumlCodec.writeFloatLE(push, 15, 0.18f)
        DumlCodec.writeFloatLE(push, 19, 0.26f)
        val parsed = DumlCodec.parseTrackingLivePush(push)
        assertNotNull(parsed)
        assertEquals(0.42, parsed!!.x, 0.01)
        assertEquals(0.51, parsed.y, 0.01)

        val cleared = DumlCodec.buildClearTrackingBoxPayload()
        assertEquals(21, cleared.size)
        assertTrue(cleared.all { it.toInt() == 0 })
    }

    @Test
    fun autoFocusAndPriorityReplyParsing() {
        val afs = DumlCodec.buildFocusModePayload(DumlCodec.FocusMode.SINGLE)
        assertEquals(0x01, afs[0].toInt() and 0xFF)

        val afc = DumlCodec.buildFocusModePayload(DumlCodec.FocusMode.CONTINUOUS)
        assertEquals(0x02, afc[0].toInt() and 0xFF)

        val setShowcase = DumlCodec.buildFocusTrackSetPayload(DumlCodec.FocusTrackMode.SHOWCASE)
        assertEquals(7, setShowcase.size)
        assertEquals(0x3B, setShowcase[2].toInt() and 0xFF)
        assertEquals(0x01, setShowcase[6].toInt() and 0xFF)

        val ackPayload = byteArrayOf(0x00, 0x00, 0x01, 0x3B, 0x00, 0x02, 0x01, 0x03)
        assertEquals(DumlCodec.FocusTrackMode.PRIORITY, DumlCodec.parseFocusTrackReply(ackPayload))
    }

    @Test
    fun subscribePayloadAndPushDecode() {
        val sub = DumlCodec.buildSubscribePayload("cam_sensor_aspect_ratio")
        assertEquals(0x02, sub[0].toInt() and 0xFF)
        assertEquals(0x02, sub[1].toInt() and 0xFF)

        val key = "cam_video_param_v2".toByteArray(Charsets.UTF_8)
        val push = ByteArray(15 + key.size + 6 + 2 + 4)
        push[0] = 0x02
        push[1] = 0x06
        DumlCodec.writeU16LE(push, 13, key.size)
        System.arraycopy(key, 0, push, 15, key.size)
        val valLenAt = 15 + key.size + 6
        DumlCodec.writeU16LE(push, valLenAt, 4)
        push[valLenAt + 2] = 0x42 // portrait mode code
        val decoded = DumlCodec.parseSubscribePush(push)
        assertNotNull(decoded)
        assertEquals("cam_video_param_v2", decoded!!.first)
        assertTrue((decoded.second[0].toInt() and 0xFF) in DumlCodec.PORTRAIT_RESOLUTION_CODES)
        assertFalse(0x00 in DumlCodec.PORTRAIT_RESOLUTION_CODES)
    }

    @Test
    fun amf0EncodeDecodeRoundTrip() {
        val buf = ByteArrayOutputStream().apply {
            write(Amf0.encodeString("connect"))
            write(Amf0.encodeNumber(1.0))
            write(Amf0.encodeObject(listOf("app" to "live", "flashVer" to "FMLE/3.0")))
        }.toByteArray()

        val values = Amf0.decodeValues(buf)
        assertEquals(3, values.size)
        assertEquals("connect", values[0])
        assertEquals(1.0, values[1] as Double, 0.0001)
        val props = values[2] as Map<*, *>
        assertEquals("live", props["app"])
        assertEquals("FMLE/3.0", props["flashVer"])
    }
}
