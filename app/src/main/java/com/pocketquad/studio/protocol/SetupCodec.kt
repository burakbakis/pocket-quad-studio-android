package com.pocketquad.studio.protocol

import kotlin.math.roundToInt

/**
 * Hardware-verified DJI Osmo Pocket 3 Setup Studio builders & parsers (0x02 / 0x00:99).
 */
object SetupCodec {

    data class OptionItem(val id: String, val code: Int, val label: String, val orientation: String? = null)

    val SHOOTING_MODES = listOf(
        OptionItem("video", 0x01, "Video"),
        OptionItem("slowmo", 0x00, "Slow Motion"),
        OptionItem("lowlight", 0x28, "Low-Light Video"),
        OptionItem("timelapse", 0x02, "Timelapse"),
        OptionItem("hyperlapse", 0x0A, "Hyperlapse"),
        OptionItem("motionlapse", 0x18, "Motionlapse"),
        OptionItem("panorama", 0x0C, "Panorama"),
        OptionItem("photo", 0x05, "Photo")
    )

    val RESOLUTIONS = listOf(
        OptionItem("1080p_16_9", 0x0A, "1080p (16:9)", "landscape"),
        OptionItem("2.7k_16_9", 0x2D, "2.7K (16:9)", "landscape"),
        OptionItem("4k_16_9", 0x10, "4K (16:9)", "landscape"),
        OptionItem("1080p_9_16", 0x42, "1080p Dikey (9:16)", "portrait"),
        OptionItem("2.7k_9_16", 0x43, "2.7K Dikey (9:16)", "portrait"),
        OptionItem("3k_9_16", 0x44, "3K Dikey (9:16)", "portrait"),
        OptionItem("1080p_1_1", 0x69, "1080p Kare (1:1)", "square"),
        OptionItem("3k_1_1", 0x6B, "3K Kare (1:1)", "square"),
        OptionItem("4k_1_1", 0x6A, "4K Kare (1:1)", "square")
    )

    val FPS_MAP = mapOf(
        24 to 0x01, 25 to 0x02, 30 to 0x03, 48 to 0x04,
        50 to 0x05, 60 to 0x06, 120 to 0x07, 240 to 0x08
    )

    val ISO_CODES = mapOf(
        "auto" to 0x00, "50" to 0x02, "100" to 0x03, "200" to 0x04,
        "400" to 0x05, "800" to 0x06, "1600" to 0x07, "3200" to 0x08, "6400" to 0x09
    )

    val ISO_MAX_CODES = mapOf(
        100 to 0x01, 200 to 0x02, 400 to 0x03, 800 to 0x04,
        1600 to 0x05, 3200 to 0x06, 6400 to 0x07
    )

    val COLOR_PROFILES = listOf(
        OptionItem("normal", 0x00, "Normal (8-bit)"),
        OptionItem("hlg", 0x3C, "HLG (10-bit HDR)"),
        OptionItem("dlog_m", 0x3D, "D-Log M (10-bit)")
    )

    val SHUTTER_DENOMS = listOf(25, 30, 50, 60, 100, 120, 200, 250, 500, 1000, 2000, 4000, 8000)

    val EV_STEPS = listOf(
        "-3.0" to 0x07, "-2.7" to 0x08, "-2.3" to 0x09, "-2.0" to 0x0A,
        "-1.7" to 0x0B, "-1.3" to 0x0C, "-1.0" to 0x0D, "-0.7" to 0x0E,
        "-0.3" to 0x0F, "0.0" to 0x10, "+0.3" to 0x11, "+0.7" to 0x12,
        "+1.0" to 0x13, "+1.3" to 0x14, "+1.7" to 0x15, "+2.0" to 0x16,
        "+2.3" to 0x17, "+2.7" to 0x18, "+3.0" to 0x19
    )

    fun buildShootingModePayload(modeKey: String): ByteArray {
        val code = SHOOTING_MODES.firstOrNull { it.id == modeKey }?.code ?: 0x01
        return byteArrayOf(code.toByte())
    }

    fun buildVideoFormatPayload(resKey: String, fps: Int): ByteArray {
        val resCode = RESOLUTIONS.firstOrNull { it.id == resKey }?.code ?: 0x0A
        val fpsCode = FPS_MAP[fps] ?: 0x02
        return byteArrayOf(resCode.toByte(), fpsCode.toByte(), 0x00, 0x00, 0x00)
    }

    fun buildExposureModePayload(mode: String): ByteArray =
        if (mode == "manual") byteArrayOf(0x04, 0x00) else byteArrayOf(0x01, 0x00)

    fun buildManualShutterPayload(denom: Int): ByteArray {
        val d = denom.coerceIn(1, 8000)
        val encoded = 0x8000 or (d and 0x7FFF)
        val b = byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x40)
        DumlCodec.writeU16LE(b, 1, encoded)
        return b
    }

    fun buildManualIsoPayload(isoKey: String): ByteArray {
        val code = ISO_CODES[isoKey] ?: 0x00
        return byteArrayOf(code.toByte())
    }

    fun buildIsoMaxPayload(maxIso: Int): ByteArray {
        val code = ISO_MAX_CODES[maxIso] ?: 0x05
        return byteArrayOf(0x01, 0x01, 0x0F, 0x00, 0x02, 0x01, code.toByte())
    }

    fun buildEvCompPayload(evLabel: String): ByteArray {
        val code = EV_STEPS.firstOrNull { it.first == evLabel.trim() }?.second ?: 0x10
        return byteArrayOf(code.toByte())
    }

    fun buildWhiteBalancePayload(mode: String, kelvin: Int): ByteArray {
        if (mode != "custom") return ByteArray(5)
        val k100 = (kelvin / 100.0).roundToInt().coerceIn(20, 100)
        return byteArrayOf(0x06, (k100 and 0xFF).toByte(), 0x00, 0x00, 0x00)
    }

    fun buildColorProfilePayload(profileKey: String): ByteArray {
        val code = COLOR_PROFILES.firstOrNull { it.id == profileKey }?.code ?: 0x00
        return byteArrayOf(code.toByte())
    }

    fun buildAudioChannelPayload(channel: String): ByteArray {
        val code = if (channel == "mono") 0x01 else 0x02
        return byteArrayOf(0x01, 0x01, 0x20, 0x00, 0x02, 0x01, code.toByte())
    }

    fun buildParamGetPayload(pid: Int): ByteArray {
        val b = byteArrayOf(0x00, 0x01, 0x00, 0x00)
        DumlCodec.writeU16LE(b, 2, pid and 0xFFFF)
        return b
    }

    fun findResolutionKeyByCode(code: Int): String? =
        RESOLUTIONS.firstOrNull { it.code == (code and 0xFF) }?.id

    fun findFpsByCode(code: Int): Int? =
        FPS_MAP.entries.firstOrNull { it.value == (code and 0xFF) }?.key
}
