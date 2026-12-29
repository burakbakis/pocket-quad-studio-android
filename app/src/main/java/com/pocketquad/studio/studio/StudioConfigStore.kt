package com.pocketquad.studio.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

data class SpeakerPreset(
    val key: String,
    var pan: Double,
    var tilt: Double,
    var zoom: Double,
    var saved: Boolean = false,
    var thumbnailPath: String? = null
) {
    fun loadBitmap(): Bitmap? = thumbnailPath?.let { p ->
        val f = File(p)
        if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }
}

data class CameraSettings(
    var shootingMode: String = "video",
    var resolutionKey: String = "4k_16_9",
    var fps: Int = 25,
    var exposureMode: String = "auto",
    var shutterDenom: Int = 50,
    var manualIso: String = "auto",
    var isoMax: Int = 1600,
    var evLabel: String = "0.0",
    var wbMode: String = "auto",
    var wbKelvin: Int = 5600,
    var colorProfile: String = "normal",
    var audioChannel: String = "stereo"
)

data class SetupProfile(
    val id: String,
    val name: String,
    val desc: String,
    val builtin: Boolean,
    val settings: CameraSettings
)

class StudioConfigStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("pocket_quad_studio_cfg", Context.MODE_PRIVATE)

    fun loadSliderSlotId(): Int = prefs.getInt("sliderSlotId", 4).coerceIn(1, 4)

    fun saveSliderSlotId(slotId: Int) {
        prefs.edit().putInt("sliderSlotId", slotId.coerceIn(1, 4)).apply()
    }

    fun loadString(key: String, defVal: String): String = prefs.getString(key, defVal) ?: defVal
    fun loadInt(key: String, defVal: Int): Int = prefs.getInt(key, defVal)
    fun loadBoolean(key: String, defVal: Boolean): Boolean = prefs.getBoolean(key, defVal)

    fun saveStudioPrefs(
        ssid: String,
        syncedFps: Int,
        screenFormat: String,
        qualityTier: String,
        sdResolution: String,
        dumlEnabled: Boolean,
        recordingsDir: String?,
        lastSessionName: String?
    ) {
        prefs.edit().apply {
            putString("ssid", ssid)
            putInt("syncedFps", syncedFps)
            putString("screenFormat", screenFormat)
            putString("qualityTier", qualityTier)
            putString("sdResolution", sdResolution)
            putBoolean("dumlEnabled", dumlEnabled)
            if (!recordingsDir.isNullOrBlank()) putString("recordingsDir", recordingsDir)
            if (!lastSessionName.isNullOrBlank()) putString("lastSessionName", lastSessionName)
        }.apply()
    }

    fun loadLockPattern(): List<Int> {
        val raw = prefs.getString("lockPatternJson", null) ?: return listOf(1, 2, 3, 4)
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<Int>()
            for (i in 0 until arr.length()) {
                val n = arr.optInt(i)
                if (n in 1..4) out.add(n)
            }
            if (out.size >= 4) out else listOf(1, 2, 3, 4)
        } catch (_: Throwable) {
            listOf(1, 2, 3, 4)
        }
    }

    fun saveLockPattern(pattern: List<Int>) {
        val arr = JSONArray()
        pattern.forEach { arr.put(it) }
        prefs.edit().putString("lockPatternJson", arr.toString()).apply()
    }

    fun loadKnownBleDevicesJson(): String = prefs.getString("knownBleDevicesJson", "[]") ?: "[]"

    fun saveKnownBleDevicesJson(jsonStr: String) {
        prefs.edit().putString("knownBleDevicesJson", jsonStr).apply()
    }

    fun loadCameraNames(): MutableMap<Int, String> {
        val out = mutableMapOf<Int, String>()
        val raw = prefs.getString("cameraNamesJson", null) ?: return out
        try {
            val obj = JSONObject(raw)
            for (k in obj.keys()) {
                val id = k.toIntOrNull() ?: continue
                val nm = obj.optString(k, "").trim()
                if (nm.isNotEmpty()) out[id] = nm
            }
        } catch (_: Throwable) {}
        return out
    }

    fun saveCameraNames(names: Map<Int, String>) {
        val obj = JSONObject()
        for ((k, v) in names) {
            if (v.isNotBlank()) obj.put(k.toString(), v)
        }
        prefs.edit().putString("cameraNamesJson", obj.toString()).apply()
    }

    fun loadSpeakerPresets(): MutableMap<String, SpeakerPreset> {
        val defaults = linkedMapOf(
            "A" to SpeakerPreset("A", -35.0, 0.0, 1.5, false, null),
            "B" to SpeakerPreset("B", -12.0, 0.0, 1.5, false, null),
            "C" to SpeakerPreset("C", 12.0, 0.0, 1.5, false, null),
            "D" to SpeakerPreset("D", 35.0, 0.0, 1.5, false, null)
        )
        val raw = prefs.getString("speakerPresetsJson", null) ?: return defaults
        try {
            val obj = JSONObject(raw)
            for (k in listOf("A", "B", "C", "D")) {
                val item = obj.optJSONObject(k) ?: continue
                defaults[k] = SpeakerPreset(
                    key = k,
                    pan = item.optDouble("pan", defaults[k]!!.pan),
                    tilt = item.optDouble("tilt", defaults[k]!!.tilt),
                    zoom = item.optDouble("zoom", defaults[k]!!.zoom),
                    saved = item.optBoolean("saved", false),
                    thumbnailPath = item.optString("thumbnailPath", "").ifBlank { null }
                )
            }
        } catch (_: Throwable) {}
        return defaults
    }

    fun saveSpeakerThumbnail(slotKey: String, bmp: Bitmap): String? {
        return try {
            val dir = File(context.filesDir, "speaker_thumbs").apply { mkdirs() }
            val file = File(dir, "speaker_${slotKey.uppercase()}.jpg")
            val scaled = Bitmap.createScaledBitmap(bmp, 144, 84, true)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            file.writeBytes(baos.toByteArray())
            file.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    fun saveSpeakerThumbnailDataUrl(slotKey: String, dataUrl: String): String? {
        return try {
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return null
            val b64 = dataUrl.substring(comma + 1)
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            val dir = File(context.filesDir, "speaker_thumbs").apply { mkdirs() }
            val file = File(dir, "speaker_${slotKey.uppercase()}.jpg")
            file.writeBytes(bytes)
            file.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    fun loadSpeakerThumbnailDataUrl(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return try {
            val f = File(path)
            if (!f.exists()) return null
            val b64 = android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (_: Throwable) {
            null
        }
    }

    fun saveSpeakerPresets(map: Map<String, SpeakerPreset>) {
        val obj = JSONObject()
        for ((k, p) in map) {
            val item = JSONObject().apply {
                put("pan", p.pan)
                put("tilt", p.tilt)
                put("zoom", p.zoom)
                put("saved", p.saved)
                put("thumbnailPath", p.thumbnailPath ?: "")
            }
            obj.put(k, item)
        }
        prefs.edit().putString("speakerPresetsJson", obj.toString()).apply()
    }

    fun builtinSetupProfiles(): List<SetupProfile> = listOf(
        SetupProfile(
            "cinema-25p-dlog",
            "Sinema 25p (D-Log M · 1/50 · 5600K)",
            "10-bit D-Log M, 1/50 shutter, 5600K",
            true,
            CameraSettings(fps = 25, colorProfile = "dlog_m", exposureMode = "manual", shutterDenom = 50, manualIso = "100", wbMode = "custom", wbKelvin = 5600)
        ),
        SetupProfile(
            "studio-interview-25p",
            "Röportaj / Stüdyo (Normal · Auto EV 0)",
            "Normal renk, Stereo ses, Auto EV 0",
            true,
            CameraSettings(fps = 25, colorProfile = "normal", exposureMode = "auto", evLabel = "0.0", isoMax = 1600)
        ),
        SetupProfile(
            "reels-portrait-25p",
            "Dikey Sosyal Medya (9:16 · 1080p · 25p)",
            "Instagram/Reels/Shorts dikey 9:16",
            true,
            CameraSettings(resolutionKey = "1080p_9_16", fps = 25, colorProfile = "normal")
        ),
        SetupProfile(
            "lowlight-25p",
            "Düşük Işık / Gece (ISO Max 3200)",
            "Low-Light modu & yüksek ISO",
            true,
            CameraSettings(shootingMode = "lowlight", fps = 25, isoMax = 3200, evLabel = "+0.3")
        )
    )

    fun loadSavedSetupProfiles(): MutableList<SetupProfile> {
        val out = mutableListOf<SetupProfile>()
        val raw = prefs.getString("savedSetupProfilesJson", null) ?: return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val s = o.optJSONObject("settings") ?: JSONObject()
                out.add(
                    SetupProfile(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        desc = o.optString("desc", "Özel Profil"),
                        builtin = false,
                        settings = CameraSettings(
                            shootingMode = s.optString("shootingMode", "video"),
                            resolutionKey = s.optString("resolutionKey", "1080p_16_9"),
                            fps = s.optInt("fps", 25),
                            exposureMode = s.optString("exposureMode", "auto"),
                            shutterDenom = s.optInt("shutterDenom", 50),
                            manualIso = s.optString("manualIso", "auto"),
                            isoMax = s.optInt("isoMax", 1600),
                            evLabel = s.optString("evLabel", "0.0"),
                            wbMode = s.optString("wbMode", "auto"),
                            wbKelvin = s.optInt("wbKelvin", 5600),
                            colorProfile = s.optString("colorProfile", "normal"),
                            audioChannel = s.optString("audioChannel", "stereo")
                        )
                    )
                )
            }
        } catch (_: Throwable) {}
        return out
    }

    fun saveCustomSetupProfiles(list: List<SetupProfile>) {
        val arr = JSONArray()
        for (p in list.filter { !it.builtin }) {
            val s = JSONObject().apply {
                put("shootingMode", p.settings.shootingMode)
                put("resolutionKey", p.settings.resolutionKey)
                put("fps", p.settings.fps)
                put("exposureMode", p.settings.exposureMode)
                put("shutterDenom", p.settings.shutterDenom)
                put("manualIso", p.settings.manualIso)
                put("isoMax", p.settings.isoMax)
                put("evLabel", p.settings.evLabel)
                put("wbMode", p.settings.wbMode)
                put("wbKelvin", p.settings.wbKelvin)
                put("colorProfile", p.settings.colorProfile)
                put("audioChannel", p.settings.audioChannel)
            }
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("desc", p.desc)
                put("settings", s)
            })
        }
        prefs.edit().putString("savedSetupProfilesJson", arr.toString()).apply()
    }
}
