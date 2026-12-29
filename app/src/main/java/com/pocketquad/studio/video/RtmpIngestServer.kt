package com.pocketquad.studio.video

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import com.pocketquad.studio.studio.CrashReporter
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Minimal pure-Kotlin AMF0 encoder/decoder for RTMP handshake & publish.
 */
object Amf0 {
    fun decodeValues(data: ByteArray): List<Any?> {
        val out = mutableListOf<Any?>()
        var idx = 0
        while (idx < data.size) {
            val pair = readValue(data, idx) ?: break
            out.add(pair.first)
            idx = pair.second
        }
        return out
    }

    private fun readValue(d: ByteArray, start: Int): Pair<Any?, Int>? {
        if (start >= d.size) return null
        val marker = d[start].toInt() and 0xFF
        var idx = start + 1
        return when (marker) {
            0x00 -> {
                if (idx + 8 > d.size) return null
                var bits = 0L
                for (i in 0 until 8) {
                    bits = (bits shl 8) or (d[idx + i].toLong() and 0xFF)
                }
                java.lang.Double.longBitsToDouble(bits) to (idx + 8)
            }
            0x01 -> {
                if (idx >= d.size) return null
                (d[idx].toInt() != 0) to (idx + 1)
            }
            0x02 -> {
                if (idx + 2 > d.size) return null
                val len = ((d[idx].toInt() and 0xFF) shl 8) or (d[idx + 1].toInt() and 0xFF)
                idx += 2
                if (idx + len > d.size) return null
                String(d, idx, len, Charsets.UTF_8) to (idx + len)
            }
            0x03 -> {
                val map = mutableMapOf<String, Any?>()
                while (idx + 3 <= d.size) {
                    val len = ((d[idx].toInt() and 0xFF) shl 8) or (d[idx + 1].toInt() and 0xFF)
                    idx += 2
                    if (len == 0 && idx < d.size && (d[idx].toInt() and 0xFF) == 0x09) {
                        idx += 1
                        break
                    }
                    if (idx + len > d.size) break
                    val key = String(d, idx, len, Charsets.UTF_8)
                    idx += len
                    val valPair = readValue(d, idx) ?: break
                    map[key] = valPair.first
                    idx = valPair.second
                }
                map to idx
            }
            0x05, 0x06 -> null to idx
            0x08 -> {
                if (idx + 4 > d.size) return null
                idx += 4
                val map = mutableMapOf<String, Any?>()
                while (idx + 3 <= d.size) {
                    val len = ((d[idx].toInt() and 0xFF) shl 8) or (d[idx + 1].toInt() and 0xFF)
                    idx += 2
                    if (len == 0 && idx < d.size && (d[idx].toInt() and 0xFF) == 0x09) {
                        idx += 1
                        break
                    }
                    if (idx + len > d.size) break
                    val key = String(d, idx, len, Charsets.UTF_8)
                    idx += len
                    val valPair = readValue(d, idx) ?: break
                    map[key] = valPair.first
                    idx = valPair.second
                }
                map to idx
            }
            else -> null
        }
    }

    fun encodeString(s: String): ByteArray {
        val utf = s.toByteArray(Charsets.UTF_8)
        val out = ByteArray(3 + utf.size)
        out[0] = 0x02
        out[1] = ((utf.size ushr 8) and 0xFF).toByte()
        out[2] = (utf.size and 0xFF).toByte()
        System.arraycopy(utf, 0, out, 3, utf.size)
        return out
    }

    fun encodeNumber(n: Double): ByteArray {
        val out = ByteArray(9)
        out[0] = 0x00
        var bits = java.lang.Double.doubleToRawLongBits(n)
        for (i in 8 downTo 1) {
            out[i] = (bits and 0xFF).toByte()
            bits = bits ushr 8
        }
        return out
    }

    fun encodeNull(): ByteArray = byteArrayOf(0x05)

    fun encodeObject(pairs: List<Pair<String, Any?>>): ByteArray {
        val baos = ByteArrayOutputStream()
        baos.write(0x03)
        for ((k, v) in pairs) {
            val kf = k.toByteArray(Charsets.UTF_8)
            baos.write((kf.size ushr 8) and 0xFF)
            baos.write(kf.size and 0xFF)
            baos.write(kf)
            when (v) {
                is String -> baos.write(encodeString(v))
                is Number -> baos.write(encodeNumber(v.toDouble()))
                else -> baos.write(encodeNull())
            }
        }
        baos.write(0x00); baos.write(0x00); baos.write(0x09)
        return baos.toByteArray()
    }
}

interface RtmpSlotListener {
    fun onStreamState(slotId: Int, active: Boolean, peerIp: String?, width: Int, height: Int)
    fun onRecordingProgress(slotId: Int, bytes: Long, elapsedSec: Int)
    fun onAudioLevel(slotId: Int, level: Double, peak: Double, db: Double)
    fun onRtmpLog(slotId: Int, message: String)
}

/**
 * Embedded pure-Kotlin RTMP TCP Server (1935..1938) + hardware MediaCodec H.264 decoder
 * + live AAC audio VU meter & multi-slot AudioTrack monitoring + MP4 recording for Android 8.1.0+.
 */
class RtmpIngestManager(private val context: Context, private val basePort: Int = 1935) {
    var listener: RtmpSlotListener? = null
    private val slots = mutableMapOf<Int, RtmpSlotServer>()

    var recordingsDir: File = defaultRecordingsRoot(context)
        private set

    fun setRecordingsDir(path: String): File {
        val candidate = File(path.trim())
        if (relativeDownloadsSubpath(candidate) != null || isDirWritable(candidate)) {
            recordingsDir = candidate
        }
        return recordingsDir
    }

    fun portForSlot(slotId: Int): Int = basePort + maxOf(0, slotId - 1)

    fun rtmpUrl(hostIp: String, slotId: Int): String = "rtmp://$hostIp:${portForSlot(slotId)}/live/cam$slotId"

    @Synchronized
    fun ensureListener(slotId: Int): RtmpSlotServer {
        return slots.getOrPut(slotId) {
            RtmpSlotServer(context, slotId, portForSlot(slotId)) { listener }.apply { start() }
        }
    }

    fun attachSurface(slotId: Int, surface: Surface?) {
        ensureListener(slotId).attachSurface(surface)
    }

    fun waitNextJpeg(slotId: Int, lastSeq: Long, timeoutMs: Long = 1500L): Pair<Long, ByteArray?> {
        return slots[slotId]?.waitNextJpeg(lastSeq, timeoutMs) ?: (lastSeq to null)
    }

    fun latestJpeg(slotId: Int): ByteArray? = slots[slotId]?.latestJpegBytes()

    fun setAudioMonitored(slotId: Int, monitored: Boolean) {
        slots[slotId]?.setAudioMonitored(monitored)
    }

    fun startLocalRecording(slotId: Int, cameraName: String, targetDir: File? = null, completion: (File?) -> Unit) {
        ensureListener(slotId).startRecording(cameraName, targetDir ?: recordingsDir, completion)
    }

    fun stopLocalRecording(slotId: Int, completion: ((File?) -> Unit)? = null) {
        slots[slotId]?.stopRecording(completion) ?: completion?.invoke(null)
    }

    @Synchronized
    fun stopAll() {
        slots.values.forEach { it.stop() }
        slots.clear()
    }

    companion object {
        fun isDirWritable(dir: File?): Boolean {
            if (dir == null) return false
            return try {
                dir.mkdirs()
                if (!dir.exists() || !dir.isDirectory) return false
                val probe = File(dir, ".pqs_write_test.xml")
                probe.writeText("<ok/>")
                probe.delete()
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun relativeDownloadsSubpath(dir: File?): String? {
            if (dir == null || Build.VERSION.SDK_INT < 29) return null
            val extRoot = Environment.getExternalStorageDirectory().absolutePath.replace('\\', '/').trimEnd('/')
            val abs = dir.absolutePath.replace('\\', '/').trimEnd('/')
            if (!abs.startsWith("$extRoot/")) return null
            val rel = abs.substring(extRoot.length + 1).trimEnd('/')
            return if (rel == "Download" || rel.startsWith("Download/") || rel == "Documents" || rel.startsWith("Documents/")) rel else null
        }

        fun insertMediaStoreDownload(
            context: Context,
            relPath: String,
            fileName: String,
            mimeType: String,
            isPending: Boolean
        ): Uri? {
            if (Build.VERSION.SDK_INT < 29) return null
            return try {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                    if (isPending) put(MediaStore.Downloads.IS_PENDING, 1)
                }
                context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            } catch (_: Throwable) {
                null
            }
        }

        fun writePublicXml(
            context: Context,
            dir: File,
            fileName: String,
            xmlContent: String,
            fallbackSubdir: String
        ): File? {
            val relPath = relativeDownloadsSubpath(dir)
            if (Build.VERSION.SDK_INT >= 29 && relPath != null) {
                val uri = insertMediaStoreDownload(context, relPath, fileName, "text/xml", isPending = false)
                if (uri != null) {
                    try {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                            os.write(xmlContent.toByteArray(Charsets.UTF_8))
                            os.flush()
                        }
                        return File(dir, fileName)
                    } catch (_: Throwable) {
                        try { context.contentResolver.delete(uri, null, null) } catch (_: Throwable) {}
                    }
                }
            }
            val directFile = File(dir, fileName)
            try {
                dir.mkdirs()
                directFile.writeText(xmlContent)
                return directFile
            } catch (_: Throwable) {
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val dlRel = "${Environment.DIRECTORY_DOWNLOADS}/PocketQuadStudio/$fallbackSubdir".trimEnd('/')
                val uri = insertMediaStoreDownload(context, dlRel, fileName, "text/xml", isPending = false)
                if (uri != null) {
                    try {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                            os.write(xmlContent.toByteArray(Charsets.UTF_8))
                            os.flush()
                        }
                        return File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PocketQuadStudio/$fallbackSubdir/$fileName")
                    } catch (_: Throwable) {}
                }
            }
            return try {
                val appDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, fallbackSubdir).apply { mkdirs() }
                File(appDir, fileName).apply { writeText(xmlContent) }
            } catch (_: Throwable) {
                null
            }
        }

        fun defaultRecordingsRoot(context: Context): File {
            if (Build.VERSION.SDK_INT >= 29) {
                return File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PocketQuadStudio")
            }
            val publicDownloads = try {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PocketQuadStudio")
            } catch (_: Throwable) {
                null
            }
            if (isDirWritable(publicDownloads)) {
                return publicDownloads!!
            }
            return File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "PocketQuadStudio").apply { mkdirs() }
        }
    }
}

class RtmpSlotServer(
    private val context: Context,
    val slotId: Int,
    val port: Int,
    private val listenerProvider: () -> RtmpSlotListener?
) {
    private val main = Handler(Looper.getMainLooper())
    private var serverSock: ServerSocket? = null
    private var serverThread: Thread? = null
    @Volatile private var stopped = false

    private var activeClient: Socket? = null
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private val mjpegReaderLock = Any()
    private var mjpegThread: HandlerThread? = null
    private var mjpegHandler: Handler? = null
    private var mjpegReader: ImageReader? = null
    private var mjpegReaderW = 0
    private var mjpegReaderH = 0
    private val jpegLock = Object()
    private var latestJpeg: ByteArray? = null
    private var latestJpegSeq = 0L
    private var lastJpegEncodeMs = 0L
    private var spsAnnexB: ByteArray? = null
    private var ppsAnnexB: ByteArray? = null
    private var naluLenSize = 4
    private var videoWidth = 0
    private var videoHeight = 0
    private var streamActive = false
    private var peerIp: String? = null
    private var waitingKeyframeAfterReset = true
    @Volatile private var loggedFirstKeyFrame = false
    @Volatile private var loggedFirstVideoOut = false
    @Volatile private var loggedFirstJpeg = false
    @Volatile private var loggedFirstAudio = false

    // Live AAC audio decoder + VU + AudioTrack monitor
    @Volatile private var audioMonitored = false
    private val audioLock = Any()
    private var audioCodec: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var audioSampleRate = 48000
    private var audioChannelCount = 2
    private var lastAudioAsc: ByteArray? = null
    private var audioPeakHold = 0.0
    private var lastVuPostMs = 0L

    // MediaMuxer MP4 recording
    private val muxLock = Any()
    private var muxer: MediaMuxer? = null
    private var muxPfd: ParcelFileDescriptor? = null
    private var muxMediaUri: Uri? = null
    private var muxTrackIdx = -1
    private var muxStarted = false
    private var recFile: File? = null
    private var recStartMs = 0L
    private var recBasePtsUs = -1L
    private var lastMuxPtsUs = -1L
    private var recBytes = 0L
    private var lastRecNotifyMs = 0L

    private data class ChunkState(
        var timestamp: Long = 0L,
        var timestampDelta: Long = 0L,
        var hasExtendedTs: Boolean = false,
        var msgLength: Int = 0,
        var msgType: Int = 0,
        var msgStreamId: Int = 0,
        val buffer: ByteArrayOutputStream = ByteArrayOutputStream()
    )

    fun start() {
        if (serverThread != null) return
        stopped = false
        serverThread = Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                serverSock = ss
                emitLog("RTMP port $port dinlemede")
                while (!stopped) {
                    val client = ss.accept()
                    Thread({ handleClient(client) }, "rtmp-client-$slotId").apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (e: Throwable) {
                if (!stopped) emitLog("RTMP listener hata: ${e.message}")
            }
        }, "rtmp-accept-$slotId").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopped = true
        stopRecording(null)
        try { activeClient?.close() } catch (_: Throwable) {}
        try { serverSock?.close() } catch (_: Throwable) {}
        releaseCodec()
        releaseAudioDecoder()
    }

    fun setAudioMonitored(enabled: Boolean) {
        audioMonitored = enabled
        synchronized(audioLock) {
            val at = audioTrack ?: return
            if (at.state != AudioTrack.STATE_INITIALIZED) return
            try {
                if (!enabled) { at.pause(); at.flush() } else { at.play() }
            } catch (_: Throwable) {}
        }
    }

    @Synchronized
    fun attachSurface(newSurface: Surface?) {
        if (surface === newSurface) return
        surface = newSurface
        val existingCodec = codec
        if (newSurface != null && existingCodec != null && Build.VERSION.SDK_INT >= 23) {
            try {
                existingCodec.setOutputSurface(newSurface)
                return
            } catch (_: Throwable) {
            }
        }
        releaseCodec()
        if (newSurface != null && spsAnnexB != null && ppsAnnexB != null) {
            configureCodec(spsAnnexB!!, ppsAnnexB!!)
        }
    }

    fun startRecording(cameraName: String, targetDir: File? = null, completion: (File?) -> Unit) {
        Thread({
            synchronized(muxLock) {
                val sps = spsAnnexB
                val pps = ppsAnnexB
                if (sps == null || pps == null) {
                    main.post { completion(null) }
                    return@synchronized
                }
                val dir = targetDir ?: RtmpIngestManager.defaultRecordingsRoot(context)
                val safe = cameraName.replace(Regex("[^A-Za-z0-9_-]"), "_")
                val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
                val fileName = "${safe}_$stamp.mp4"
                val out = File(dir, fileName)

                try {
                    val fmt = MediaFormat.createVideoFormat("video/avc", maxOf(640, videoWidth), maxOf(360, videoHeight))
                    fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                    fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                    val relPath = RtmpIngestManager.relativeDownloadsSubpath(dir)
                    val m: MediaMuxer
                    var pfd: ParcelFileDescriptor? = null
                    var mediaUri: Uri? = null
                    if (Build.VERSION.SDK_INT >= 29 && relPath != null) {
                        val uri = RtmpIngestManager.insertMediaStoreDownload(context, relPath, fileName, "video/mp4", isPending = true)
                        pfd = if (uri != null) context.contentResolver.openFileDescriptor(uri, "rw") else null
                        if (uri != null && pfd != null) {
                            mediaUri = uri
                            m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        } else {
                            try { pfd?.close() } catch (_: Throwable) {}
                            pfd = null
                            dir.mkdirs()
                            if (out.exists()) out.delete()
                            m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        }
                    } else {
                        dir.mkdirs()
                        if (out.exists()) out.delete()
                        m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    }
                    val track = m.addTrack(fmt)
                    m.start()
                    muxer = m
                    muxPfd = pfd
                    muxMediaUri = mediaUri
                    muxTrackIdx = track
                    muxStarted = false
                    recFile = out
                    recStartMs = System.currentTimeMillis()
                    recBasePtsUs = -1L
                    lastMuxPtsUs = -1L
                    recBytes = 0L
                    lastRecNotifyMs = 0L
                    main.post { completion(out) }
                } catch (e: Throwable) {
                    emitLog("MP4 kayit acilamadi: ${e.message}")
                    main.post { completion(null) }
                }
            }
        }, "mp4-start-$slotId").start()
    }

    fun stopRecording(completion: ((File?) -> Unit)?) {
        Thread({
            synchronized(muxLock) {
                val f = recFile
                val m = muxer
                val pfd = muxPfd
                val uri = muxMediaUri
                muxer = null
                muxPfd = null
                muxMediaUri = null
                muxTrackIdx = -1
                muxStarted = false
                recFile = null
                if (m != null) {
                    try { m.stop() } catch (_: Throwable) {}
                    try { m.release() } catch (_: Throwable) {}
                }
                try { pfd?.close() } catch (_: Throwable) {}
                if (uri != null && Build.VERSION.SDK_INT >= 29) {
                    try {
                        val cv = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                        context.contentResolver.update(uri, cv, null, null)
                    } catch (_: Throwable) {}
                }
                main.post { completion?.invoke(f) }
            }
        }, "mp4-stop-$slotId").start()
    }

    private class CountingInputStream(private val inner: InputStream) : InputStream() {
        @Volatile var count: Long = 0L
        override fun read(): Int {
            val b = inner.read()
            if (b >= 0) count += 1L
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = inner.read(b, off, len)
            if (n > 0) count += n.toLong()
            return n
        }
        override fun close() = inner.close()
    }

    private fun handleClient(sock: Socket) {
        val prev = activeClient
        activeClient = sock
        try { prev?.close() } catch (_: Throwable) {}
        sock.tcpNoDelay = true
        sock.soTimeout = 15000
        peerIp = sock.inetAddress?.hostAddress?.removePrefix("::ffff:")
        loggedFirstKeyFrame = false
        loggedFirstVideoOut = false
        loggedFirstJpeg = false
        loggedFirstAudio = false
        CrashReporter.crumb("RTMP($slotId) TCP baglandi: ${peerIp ?: "?"}")
        emitLog("RTMP TCP baglandi: ${peerIp ?: "kamera"}")

        var peerWinAckSize = 2500000L
        var nextAckBytes = 1250000L

        try {
            val inp = CountingInputStream(sock.getInputStream())
            val out = sock.getOutputStream()

            // C0 + C1
            val c0 = inp.read()
            if (c0 != 3) throw EOFException("Bad RTMP version $c0")
            val c1 = readExact(inp, 1536)
            out.write(0x03)
            out.write(ByteArray(1536))
            out.write(c1)
            out.flush()
            // C2
            readExact(inp, 1536)

            var inChunkSize = 128
            val states = mutableMapOf<Int, ChunkState>()

            while (!stopped) {
                if (inp.count >= nextAckBytes) {
                    val seq32 = (inp.count and 0xFFFFFFFFL).toInt()
                    val ackPayload = byteArrayOf(
                        ((seq32 ushr 24) and 0xFF).toByte(),
                        ((seq32 ushr 16) and 0xFF).toByte(),
                        ((seq32 ushr 8) and 0xFF).toByte(),
                        (seq32 and 0xFF).toByte()
                    )
                    sendChunk(2, 3, 0, ackPayload, out)
                    nextAckBytes = inp.count + maxOf(262144L, peerWinAckSize / 2L)
                }
                val b0 = inp.read()
                if (b0 < 0) break
                val fmt = (b0 ushr 6) and 0x03
                var csid = b0 and 0x3F
                if (csid == 0) {
                    val b1 = inp.read(); if (b1 < 0) break
                    csid = 64 + b1
                } else if (csid == 1) {
                    val b1 = inp.read(); val b2 = inp.read()
                    if (b1 < 0 || b2 < 0) break
                    csid = 64 + b1 + b2 * 256
                }

                val st = states.getOrPut(csid) { ChunkState() }
                var rawTs = 0L
                when (fmt) {
                    0 -> {
                        val h = readExact(inp, 11)
                        rawTs = ((h[0].toLong() and 0xFF) shl 16) or ((h[1].toLong() and 0xFF) shl 8) or (h[2].toLong() and 0xFF)
                        st.msgLength = ((h[3].toInt() and 0xFF) shl 16) or ((h[4].toInt() and 0xFF) shl 8) or (h[5].toInt() and 0xFF)
                        st.msgType = h[6].toInt() and 0xFF
                        st.msgStreamId = (h[7].toInt() and 0xFF) or ((h[8].toInt() and 0xFF) shl 8) or ((h[9].toInt() and 0xFF) shl 16) or ((h[10].toInt() and 0xFF) shl 24)
                    }
                    1 -> {
                        val h = readExact(inp, 7)
                        rawTs = ((h[0].toLong() and 0xFF) shl 16) or ((h[1].toLong() and 0xFF) shl 8) or (h[2].toLong() and 0xFF)
                        st.msgLength = ((h[3].toInt() and 0xFF) shl 16) or ((h[4].toInt() and 0xFF) shl 8) or (h[5].toInt() and 0xFF)
                        st.msgType = h[6].toInt() and 0xFF
                    }
                    2 -> {
                        val h = readExact(inp, 3)
                        rawTs = ((h[0].toLong() and 0xFF) shl 16) or ((h[1].toLong() and 0xFF) shl 8) or (h[2].toLong() and 0xFF)
                    }
                }

                if (fmt < 3) st.hasExtendedTs = (rawTs == 0xFFFFFFL)
                var actualTs = rawTs
                if (st.hasExtendedTs) {
                    val ext = readExact(inp, 4)
                    actualTs = ((ext[0].toLong() and 0xFF) shl 24) or ((ext[1].toLong() and 0xFF) shl 16) or ((ext[2].toLong() and 0xFF) shl 8) or (ext[3].toLong() and 0xFF)
                }

                when (fmt) {
                    0 -> st.timestamp = actualTs
                    1, 2 -> {
                        st.timestampDelta = actualTs
                        st.timestamp += actualTs
                    }
                    else -> if (st.buffer.size() == 0) st.timestamp += st.timestampDelta
                }

                val remaining = st.msgLength - st.buffer.size()
                if (remaining < 0) break
                val toRead = minOf(inChunkSize, remaining)
                val chunk = readExact(inp, toRead)
                st.buffer.write(chunk)

                if (st.buffer.size() >= st.msgLength) {
                    val payload = st.buffer.toByteArray()
                    st.buffer.reset()
                    when (st.msgType) {
                        1 -> if (payload.size >= 4) {
                            val sz = ((payload[0].toInt() and 0xFF) shl 24) or ((payload[1].toInt() and 0xFF) shl 16) or ((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
                            if (sz in 1..65536) inChunkSize = sz
                        }
                        4 -> if (payload.size >= 6) {
                            val ev = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                            if (ev == 6) {
                                // Respond to RTMP PingRequest (6) with PingResponse (7)
                                val pong = byteArrayOf(0x00, 0x07, payload[2], payload[3], payload[4], payload[5])
                                sendChunk(2, 4, 0, pong, out)
                            }
                        }
                        5 -> if (payload.size >= 4) {
                            val win = ((payload[0].toLong() and 0xFF) shl 24) or ((payload[1].toLong() and 0xFF) shl 16) or ((payload[2].toLong() and 0xFF) shl 8) or (payload[3].toLong() and 0xFF)
                            if (win in 65536L..16000000L) peerWinAckSize = win
                        }
                        17, 20 -> {
                            val cmdBytes = if (st.msgType == 17 && payload.isNotEmpty()) payload.copyOfRange(1, payload.size) else payload
                            handleCommand(cmdBytes, st.msgStreamId, out)
                        }
                        9 -> handleVideoTag(payload, st.timestamp)
                        8 -> handleAudioTag(payload, st.timestamp)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { sock.close() } catch (_: Throwable) {}
            if (activeClient === sock) {
                activeClient = null
                releaseAudioDecoder()
                if (streamActive) {
                    streamActive = false
                    main.post { listenerProvider()?.onStreamState(slotId, false, peerIp, videoWidth, videoHeight) }
                }
            }
        }
    }

    private fun handleCommand(cmdBytes: ByteArray, streamId: Int, out: OutputStream) {
        val vals = Amf0.decodeValues(cmdBytes)
        val cmd = vals.firstOrNull() as? String ?: return
        val txId = (vals.getOrNull(1) as? Number)?.toDouble() ?: 0.0
        emitLog("RTMP cmd: $cmd")

        when (cmd) {
            "connect" -> {
                val win = byteArrayOf(0x00, 0x26, 0x25, 0xA0.toByte())
                sendChunk(2, 5, 0, win, out)
                sendChunk(2, 6, 0, win + byteArrayOf(0x02), out)
                val resp = Amf0.encodeString("_result") +
                    Amf0.encodeNumber(txId) +
                    Amf0.encodeObject(listOf("fmsVer" to "FMS/3,5,7,7009", "capabilities" to 31)) +
                    Amf0.encodeObject(listOf("level" to "status", "code" to "NetConnection.Connect.Success", "description" to "Connection succeeded.", "objectEncoding" to 0))
                sendChunk(3, 20, 0, resp, out)
            }
            "FCPublish" -> {
                sendChunk(3, 20, 0, Amf0.encodeString("_result") + Amf0.encodeNumber(txId) + Amf0.encodeNull(), out)
                val onFc = Amf0.encodeString("onFCPublish") + Amf0.encodeNumber(0.0) + Amf0.encodeNull() +
                    Amf0.encodeObject(listOf("level" to "status", "code" to "NetStream.Publish.Start", "description" to "FCPublish"))
                sendChunk(3, 20, 0, onFc, out)
            }
            "releaseStream", "FCUnpublish" -> {
                sendChunk(3, 20, 0, Amf0.encodeString("_result") + Amf0.encodeNumber(txId) + Amf0.encodeNull(), out)
            }
            "createStream" -> {
                val resp = Amf0.encodeString("_result") + Amf0.encodeNumber(txId) + Amf0.encodeNull() + Amf0.encodeNumber(1.0)
                sendChunk(3, 20, 0, resp, out)
            }
            "publish" -> {
                val sid = if (streamId == 0) 1 else streamId
                val begin = byteArrayOf(0x00, 0x00, ((sid ushr 24) and 0xFF).toByte(), ((sid ushr 16) and 0xFF).toByte(), ((sid ushr 8) and 0xFF).toByte(), (sid and 0xFF).toByte())
                sendChunk(2, 4, 0, begin, out)
                val status = Amf0.encodeString("onStatus") + Amf0.encodeNumber(0.0) + Amf0.encodeNull() +
                    Amf0.encodeObject(listOf("level" to "status", "code" to "NetStream.Publish.Start", "description" to "Start publishing"))
                sendChunk(5, 20, sid, status, out)
            }
        }
    }

    private fun sendChunk(csid: Int, msgType: Int, streamId: Int, payload: ByteArray, out: OutputStream) {
        val hdr = ByteArray(12)
        hdr[0] = (csid and 0x3F).toByte()
        hdr[4] = ((payload.size ushr 16) and 0xFF).toByte()
        hdr[5] = ((payload.size ushr 8) and 0xFF).toByte()
        hdr[6] = (payload.size and 0xFF).toByte()
        hdr[7] = (msgType and 0xFF).toByte()
        hdr[8] = (streamId and 0xFF).toByte()
        hdr[9] = ((streamId ushr 8) and 0xFF).toByte()
        hdr[10] = ((streamId ushr 16) and 0xFF).toByte()
        hdr[11] = ((streamId ushr 24) and 0xFF).toByte()

        val baos = ByteArrayOutputStream()
        baos.write(hdr)
        var off = 0
        while (off < payload.size) {
            if (off > 0) baos.write(0xC0 or (csid and 0x3F))
            val end = minOf(off + 128, payload.size)
            baos.write(payload, off, end - off)
            off = end
        }
        out.write(baos.toByteArray())
        out.flush()
    }

    private fun handleVideoTag(payload: ByteArray, tsMs: Long) {
        if (payload.size < 5) return
        val codecId = payload[0].toInt() and 0x0F
        if (codecId != 7) return // AVC / H.264
        val packetType = payload[1].toInt() and 0xFF

        if (packetType == 0x00) {
            parseAvcDecoderConfig(payload, 5)
            return
        }

        if (packetType == 0x01) {
            val sps = spsAnnexB ?: return
            val pps = ppsAnnexB ?: return
            val ctsMs = ((payload[2].toInt() and 0xFF) shl 16) or ((payload[3].toInt() and 0xFF) shl 8) or (payload[4].toInt() and 0xFF)
            val signedCts = if ((ctsMs and 0x800000) != 0) ctsMs or -0x1000000 else ctsMs
            val ptsUs = (tsMs + signedCts) * 1000L

            val converted = avccToAnnexB(payload, 5, naluLenSize) ?: return
            val annexB = converted.first
            val isKey = converted.second

            if (!streamActive) {
                streamActive = true
                main.post { listenerProvider()?.onStreamState(slotId, true, peerIp, videoWidth, videoHeight) }
            }
            if (isKey && !loggedFirstKeyFrame) {
                loggedFirstKeyFrame = true
                CrashReporter.crumb("RTMP($slotId) FirstKeyFrame len=${annexB.size}")
            }

            feedDecoder(annexB, ptsUs, isKey, sps, pps)
            writeMuxerSample(annexB, ptsUs, isKey)
        }
    }

    private fun handleAudioTag(payload: ByteArray, tsMs: Long) {
        if (payload.size < 2) return
        val soundFormat = (payload[0].toInt() ushr 4) and 0x0F
        if (soundFormat != 10) return // AAC only
        val aacType = payload[1].toInt() and 0xFF
        if (aacType == 0) {
            val asc = payload.copyOfRange(2, payload.size)
            configureAudioDecoder(asc)
        } else if (aacType == 1 && payload.size > 2) {
            val frame = payload.copyOfRange(2, payload.size)
            decodeAudioFrame(frame, tsMs * 1000L)
        }
    }

    private fun configureAudioDecoder(asc: ByteArray) {
        if (asc.size < 2) return
        val srRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
        val srIdx = ((asc[0].toInt() and 0x07) shl 1) or ((asc[1].toInt() ushr 7) and 0x01)
        val sr = if (srIdx in srRates.indices) srRates[srIdx] else 48000
        val ch = ((asc[1].toInt() ushr 3) and 0x0F).coerceIn(1, 2)

        synchronized(audioLock) {
            if (audioCodec != null && lastAudioAsc != null && asc.contentEquals(lastAudioAsc!!)) {
                return
            }
            releaseAudioDecoderLocked()
            lastAudioAsc = asc.copyOf()
            audioSampleRate = sr
            audioChannelCount = ch
            try {
                CrashReporter.crumb("RTMP($slotId) AudioConfig ${sr}Hz ${ch}ch")
                val fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", sr, ch)
                fmt.setInteger(MediaFormat.KEY_IS_ADTS, 0)
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                val mc = try {
                    MediaCodec.createByCodecName("c2.android.aac.decoder")
                } catch (_: Throwable) {
                    MediaCodec.createDecoderByType("audio/mp4a-latm")
                }
                mc.configure(fmt, null, null, 0)
                mc.start()
                audioCodec = mc

                val chMask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                val minBuf = maxOf(4096, AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT))
                val at = if (Build.VERSION.SDK_INT >= 23) {
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(chMask)
                                .build()
                        )
                        .setBufferSizeInBytes(minBuf * 2)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                } else {
                    @Suppress("DEPRECATION")
                    AudioTrack(AudioManager.STREAM_MUSIC, sr, chMask, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2, AudioTrack.MODE_STREAM)
                }
                if (audioMonitored) at.play()
                audioTrack = at
                CrashReporter.crumb("RTMP($slotId) AudioReady ${sr}Hz ${ch}ch")
            } catch (e: Throwable) {
                emitLog("AAC decoder acilamadi: ${e.message}")
                CrashReporter.crumb("RTMP($slotId) AudioErr: ${e.message}")
                releaseAudioDecoderLocked()
            }
        }
    }

    private fun releaseAudioDecoder() {
        synchronized(audioLock) { releaseAudioDecoderLocked() }
    }

    private fun releaseAudioDecoderLocked() {
        try { audioCodec?.stop() } catch (_: Throwable) {}
        try { audioCodec?.release() } catch (_: Throwable) {}
        audioCodec = null
        try { audioTrack?.stop() } catch (_: Throwable) {}
        try { audioTrack?.release() } catch (_: Throwable) {}
        audioTrack = null
        lastAudioAsc = null
    }

    private fun decodeAudioFrame(aac: ByteArray, ptsUs: Long) {
        val pcmChunk: ByteArray?
        synchronized(audioLock) {
            val mc = audioCodec ?: return
            try {
                val inIdx = mc.dequeueInputBuffer(2000L)
                if (inIdx >= 0) {
                    val ib = mc.getInputBuffer(inIdx)
                    if (ib != null) {
                        ib.clear()
                        ib.put(aac)
                        mc.queueInputBuffer(inIdx, 0, aac.size, maxOf(0L, ptsUs), 0)
                    }
                }
                val info = MediaCodec.BufferInfo()
                var captured: ByteArray? = null
                while (true) {
                    val outIdx = mc.dequeueOutputBuffer(info, 0L)
                    if (outIdx >= 0) {
                        val ob = mc.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 0) {
                            val bytes = ByteArray(info.size)
                            ob.position(info.offset)
                            ob.get(bytes)
                            if (audioMonitored) {
                                audioTrack?.let { at ->
                                    if (at.state == AudioTrack.STATE_INITIALIZED) {
                                        if (at.playState != AudioTrack.PLAYSTATE_PLAYING) at.play()
                                        at.write(bytes, 0, bytes.size, AudioTrack.WRITE_NON_BLOCKING)
                                    }
                                }
                            }
                            captured = bytes
                        }
                        mc.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }
                pcmChunk = captured
            } catch (_: Throwable) {
                releaseAudioDecoderLocked()
                return
            }
        }
        if (pcmChunk != null && pcmChunk.size >= 4) {
            if (!loggedFirstAudio) {
                loggedFirstAudio = true
                CrashReporter.crumb("RTMP($slotId) FirstAudioFrame bytes=${pcmChunk.size}")
            }
            val now = System.currentTimeMillis()
            if (now - lastVuPostMs >= 80L) {
                lastVuPostMs = now
                var sumSq = 0.0
                val nSamples = pcmChunk.size / 2
                var i = 0
                while (i + 1 < pcmChunk.size) {
                    val s = ((pcmChunk[i + 1].toInt() shl 8) or (pcmChunk[i].toInt() and 0xFF)).toShort().toDouble() / 32768.0
                    sumSq += s * s
                    i += 2
                }
                val rms = sqrt(sumSq / max(1, nSamples))
                val db = if (rms > 1e-4) (20.0 * log10(rms)).coerceIn(-60.0, 0.0) else -60.0
                val level = ((db + 54.0) / 54.0).coerceIn(0.0, 1.0)
                audioPeakHold = maxOf(level, audioPeakHold * 0.88)
                val pk = audioPeakHold
                main.post { listenerProvider()?.onAudioLevel(slotId, level, pk, db) }
            }
        }
    }

    private fun parseAvcDecoderConfig(cfg: ByteArray, start: Int) {
        if (start + 7 > cfg.size) return
        naluLenSize = (cfg[start + 4].toInt() and 0x03) + 1
        val numSps = cfg[start + 5].toInt() and 0x1F
        var off = start + 6
        val spsBaos = ByteArrayOutputStream()
        for (i in 0 until numSps) {
            if (off + 2 > cfg.size) return
            val len = ((cfg[off].toInt() and 0xFF) shl 8) or (cfg[off + 1].toInt() and 0xFF)
            off += 2
            if (off + len > cfg.size) return
            spsBaos.write(byteArrayOf(0x00, 0x00, 0x00, 0x01))
            spsBaos.write(cfg, off, len)
            off += len
        }
        if (off >= cfg.size) return
        val numPps = cfg[off].toInt() and 0xFF
        off += 1
        val ppsBaos = ByteArrayOutputStream()
        for (i in 0 until numPps) {
            if (off + 2 > cfg.size) return
            val len = ((cfg[off].toInt() and 0xFF) shl 8) or (cfg[off + 1].toInt() and 0xFF)
            off += 2
            if (off + len > cfg.size) return
            ppsBaos.write(byteArrayOf(0x00, 0x00, 0x00, 0x01))
            ppsBaos.write(cfg, off, len)
            off += len
        }
        val sps = spsBaos.toByteArray()
        val pps = ppsBaos.toByteArray()
        if (sps.isEmpty() || pps.isEmpty()) return

        val dims = parseSpsDimensions(sps)
        synchronized(this) {
            if (codec != null && spsAnnexB != null && ppsAnnexB != null &&
                sps.contentEquals(spsAnnexB!!) && pps.contentEquals(ppsAnnexB!!)
            ) {
                return
            }
            spsAnnexB = sps
            ppsAnnexB = pps
            if (dims != null) {
                videoWidth = dims.first
                videoHeight = dims.second
            }
            waitingKeyframeAfterReset = true
            CrashReporter.crumb("RTMP($slotId) SPS/PPS ${videoWidth}x${videoHeight}")
            configureCodec(sps, pps)
        }
        emitLog("RTMP H.264 SPS/PPS alindi (${videoWidth}x${videoHeight})")
    }

    private fun parseSpsDimensions(sps: ByteArray): Pair<Int, Int>? {
        return try {
            var start = 0
            if (sps.size >= 4 && sps[0].toInt() == 0 && sps[1].toInt() == 0 && sps[2].toInt() == 0 && sps[3].toInt() == 1) start = 4
            else if (sps.size >= 3 && sps[0].toInt() == 0 && sps[1].toInt() == 0 && sps[2].toInt() == 1) start = 3
            if (start + 1 >= sps.size) return null

            val rbsp = ByteArrayOutputStream(sps.size)
            var z = 0
            for (i in (start + 1) until sps.size) {
                val b = sps[i].toInt() and 0xFF
                if (z == 2 && b == 0x03) { z = 0; continue }
                rbsp.write(b)
                z = if (b == 0) z + 1 else 0
            }
            val data = rbsp.toByteArray()
            val totalBits = data.size * 8
            var bitPos = 0

            fun readBit(): Int {
                if (bitPos >= totalBits) return 0
                val v = (data[bitPos ushr 3].toInt() ushr (7 - (bitPos and 7))) and 1
                bitPos += 1
                return v
            }

            fun readBits(n: Int): Int {
                var v = 0
                for (i in 0 until n) v = (v shl 1) or readBit()
                return v
            }

            fun readUe(): Int {
                var zeros = 0
                while (bitPos < totalBits && readBit() == 0) zeros += 1
                return ((1 shl zeros) - 1) + readBits(zeros)
            }

            fun readSe(): Int {
                val u = readUe()
                return if ((u and 1) == 1) (u + 1) ushr 1 else -(u ushr 1)
            }

            val profileIdc = readBits(8)
            readBits(16) // constraint_flags + reserved + level_idc
            readUe() // seq_parameter_set_id
            var chromaFormatIdc = 1
            if (profileIdc in intArrayOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chromaFormatIdc = readUe()
                if (chromaFormatIdc == 3) readBit()
                readUe(); readUe(); readBit()
                if (readBit() == 1) {
                    val count = if (chromaFormatIdc != 3) 8 else 12
                    for (i in 0 until count) {
                        if (readBit() == 1) {
                            val size = if (i < 6) 16 else 64
                            var lastScale = 8
                            var nextScale = 8
                            for (j in 0 until size) {
                                if (nextScale != 0) {
                                    nextScale = (lastScale + readSe() + 256) % 256
                                }
                                lastScale = if (nextScale == 0) lastScale else nextScale
                            }
                        }
                    }
                }
            }
            readUe() // log2_max_frame_num_minus4
            val pocType = readUe()
            if (pocType == 0) readUe()
            else if (pocType == 1) {
                readBit(); readSe(); readSe()
                val n = readUe().coerceAtMost(256)
                for (i in 0 until n) readSe()
            }
            readUe(); readBit()
            val picW = readUe()
            val picH = readUe()
            val frameMbsOnly = readBit()
            if (frameMbsOnly == 0) readBit()
            readBit()
            var cropL = 0; var cropR = 0; var cropT = 0; var cropB = 0
            if (readBit() == 1) {
                cropL = readUe(); cropR = readUe(); cropT = readUe(); cropB = readUe()
            }
            val cropUnitX = if (chromaFormatIdc == 0) 1 else if (chromaFormatIdc == 3) 1 else 2
            val cropUnitY = (2 - frameMbsOnly) * (if (chromaFormatIdc == 1) 2 else 1)
            val w = (picW + 1) * 16 - (cropL + cropR) * cropUnitX
            val h = (2 - frameMbsOnly) * (picH + 1) * 16 - (cropT + cropB) * cropUnitY
            if (w in 160..4096 && h in 120..4096) w to h else null
        } catch (_: Throwable) {
            null
        }
    }

    fun latestJpegBytes(): ByteArray? = synchronized(jpegLock) { latestJpeg }

    fun waitNextJpeg(lastSeq: Long, timeoutMs: Long = 1500L): Pair<Long, ByteArray?> {
        synchronized(jpegLock) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!stopped && latestJpegSeq <= lastSeq) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) break
                try { jpegLock.wait(rem) } catch (_: Throwable) { break }
            }
            return latestJpegSeq to latestJpeg
        }
    }

    private fun ensureMjpegReader(width: Int, height: Int): Surface? {
        val w = width.coerceIn(320, 1920)
        val h = height.coerceIn(240, 1920)
        synchronized(mjpegReaderLock) {
            val existing = mjpegReader
            if (existing != null && mjpegReaderW == w && mjpegReaderH == h) {
                return existing.surface
            }
            try { mjpegReader?.close() } catch (_: Throwable) {}
            if (mjpegThread == null) {
                val ht = HandlerThread("rtmp-mjpeg-$slotId").apply { start() }
                mjpegThread = ht
                mjpegHandler = Handler(ht.looper)
            }
            val reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 4)
            reader.setOnImageAvailableListener({ r ->
                synchronized(mjpegReaderLock) {
                    if (r !== mjpegReader) return@setOnImageAvailableListener
                    var img: Image? = null
                    try {
                        img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        val now = System.currentTimeMillis()
                        if (now - lastJpegEncodeMs < 55L) return@setOnImageAvailableListener
                        lastJpegEncodeMs = now
                        val jpeg = encodeYuvImageToJpeg(img)
                        if (jpeg != null) {
                            synchronized(jpegLock) {
                                latestJpeg = jpeg
                                latestJpegSeq += 1L
                                jpegLock.notifyAll()
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        try { img?.close() } catch (_: Throwable) {}
                    }
                }
            }, mjpegHandler)
            mjpegReader = reader
            mjpegReaderW = w
            mjpegReaderH = h
            return reader.surface
        }
    }

    private fun encodeYuvImageToJpeg(img: Image): ByteArray? {
        val planes = img.planes
        if (planes.size < 3) return null
        val iw = img.width
        val ih = img.height
        if (iw <= 0 || ih <= 0) return null
        val step = if (iw > 720 || ih > 720) 2 else 1
        val outW = (iw / step) and 0xFFFE
        val outH = (ih / step) and 0xFFFE
        if (outW < 16 || outH < 16) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride

        val nv21 = ByteArray(outW * outH * 3 / 2)
        var dst = 0
        for (r in 0 until outH) {
            val sr = r * step
            val rowOff = sr * yRow
            if (step == 1 && yPix == 1 && rowOff + outW <= yBuf.limit()) {
                yBuf.position(rowOff)
                yBuf.get(nv21, dst, outW)
                dst += outW
            } else {
                for (c in 0 until outW) {
                    val idx = rowOff + c * step * yPix
                    nv21[dst++] = if (idx < yBuf.limit()) yBuf.get(idx) else 0
                }
            }
        }
        val uvH = outH / 2
        val uvW = outW / 2
        for (r in 0 until uvH) {
            val sr = r * step
            val uOff = sr * uRow
            val vOff = sr * vRow
            for (c in 0 until uvW) {
                val sc = c * step
                val vi = vOff + sc * vPix
                val ui = uOff + sc * uPix
                nv21[dst++] = if (vi < vBuf.limit()) vBuf.get(vi) else 128.toByte()
                nv21[dst++] = if (ui < uBuf.limit()) uBuf.get(ui) else 128.toByte()
            }
        }
        val yuv = YuvImage(nv21, ImageFormat.NV21, outW, outH, null)
        val baos = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, outW, outH), 68, baos)
        return baos.toByteArray()
    }

    private fun encodeOutputBufferToJpeg(buf: ByteBuffer, info: MediaCodec.BufferInfo, fmt: MediaFormat): ByteArray? {
        val iw = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else videoWidth
        val ih = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else videoHeight
        if (iw <= 0 || ih <= 0) return null
        val stride = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) maxOf(iw, fmt.getInteger(MediaFormat.KEY_STRIDE)) else iw
        val sliceH = if (fmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) maxOf(ih, fmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT)) else ih
        val cf = if (fmt.containsKey(MediaFormat.KEY_COLOR_FORMAT)) fmt.getInteger(MediaFormat.KEY_COLOR_FORMAT) else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        val semiPlanar = (cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ||
            cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420PackedSemiPlanar ||
            cf == 21)

        val step = if (iw > 720 || ih > 720) 2 else 1
        val outW = (iw / step) and 0xFFFE
        val outH = (ih / step) and 0xFFFE
        if (outW < 16 || outH < 16) return null

        val base = info.offset
        val lim = minOf(buf.limit(), base + info.size)
        val nv21 = ByteArray(outW * outH * 3 / 2)
        var dst = 0
        for (r in 0 until outH) {
            val rowOff = base + (r * step) * stride
            if (step == 1 && rowOff + outW <= lim) {
                buf.position(rowOff)
                buf.get(nv21, dst, outW)
                dst += outW
            } else {
                for (c in 0 until outW) {
                    val idx = rowOff + c * step
                    nv21[dst++] = if (idx < lim) buf.get(idx) else 0
                }
            }
        }
        val uvBase = base + stride * sliceH
        val uvH = outH / 2
        val uvW = outW / 2
        if (semiPlanar) {
            for (r in 0 until uvH) {
                val rowOff = uvBase + (r * step) * stride
                for (c in 0 until uvW) {
                    val ui = rowOff + c * step * 2
                    val vi = ui + 1
                    nv21[dst++] = if (vi < lim) buf.get(vi) else 128.toByte()
                    nv21[dst++] = if (ui < lim) buf.get(ui) else 128.toByte()
                }
            }
        } else {
            val uStride = maxOf(iw / 2, stride / 2)
            val vBase = uvBase + uStride * (sliceH / 2)
            for (r in 0 until uvH) {
                val uRowOff = uvBase + (r * step) * uStride
                val vRowOff = vBase + (r * step) * uStride
                for (c in 0 until uvW) {
                    val sc = c * step
                    val ui = uRowOff + sc
                    val vi = vRowOff + sc
                    nv21[dst++] = if (vi < lim) buf.get(vi) else 128.toByte()
                    nv21[dst++] = if (ui < lim) buf.get(ui) else 128.toByte()
                }
            }
        }
        val yuv = YuvImage(nv21, ImageFormat.NV21, outW, outH, null)
        val baos = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, outW, outH), 68, baos)
        return baos.toByteArray()
    }

    @Synchronized
    private fun configureCodec(sps: ByteArray, pps: ByteArray) {
        val cfgW = if (videoWidth > 0) videoWidth else 1280
        val cfgH = if (videoHeight > 0) videoHeight else 720
        val outSurface = surface
        releaseCodecOnly()
        val fmt = MediaFormat.createVideoFormat("video/avc", cfgW, cfgH)
        fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
        fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        val candidates = if (outSurface != null) {
            listOf(null, "c2.android.avc.decoder", "OMX.google.h264.decoder")
        } else {
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            listOf("c2.android.avc.decoder", "OMX.google.h264.decoder", null)
        }
        for (name in candidates) {
            var c: MediaCodec? = null
            try {
                c = if (name == null) MediaCodec.createDecoderByType("video/avc") else MediaCodec.createByCodecName(name)
                c.configure(fmt, outSurface, null, 0)
                c.start()
                codec = c
                waitingKeyframeAfterReset = true
                CrashReporter.crumb("MediaCodec($slotId) started (${name ?: "default"} ${cfgW}x${cfgH} surf=${outSurface != null})")
                return
            } catch (e: Throwable) {
                try { c?.release() } catch (_: Throwable) {}
                emitLog("MediaCodec (${name ?: "default"}) hata: ${e.message}")
            }
        }
        releaseCodecOnly()
    }

    @Synchronized
    private fun releaseCodecOnly() {
        val c = codec
        codec = null
        if (c != null) {
            try { c.stop() } catch (_: Throwable) {}
            try { c.release() } catch (_: Throwable) {}
        }
    }

    @Synchronized
    private fun releaseCodec() {
        releaseCodecOnly()
        synchronized(mjpegReaderLock) {
            try { mjpegReader?.close() } catch (_: Throwable) {}
            mjpegReader = null
            mjpegReaderW = 0
            mjpegReaderH = 0
        }
        try { mjpegThread?.quitSafely() } catch (_: Throwable) {}
        mjpegThread = null
        mjpegHandler = null
        synchronized(jpegLock) {
            latestJpeg = null
            jpegLock.notifyAll()
        }
    }

    @Synchronized
    private fun feedDecoder(annexB: ByteArray, ptsUs: Long, isKey: Boolean, sps: ByteArray, pps: ByteArray) {
        if (codec == null) configureCodec(sps, pps)
        val c = codec ?: return
        if (waitingKeyframeAfterReset) {
            if (!isKey) return
            waitingKeyframeAfterReset = false
        }
        try {
            val inIdx = c.dequeueInputBuffer(8000L)
            if (inIdx >= 0) {
                val buf = c.getInputBuffer(inIdx)
                if (buf != null) {
                    buf.clear()
                    if (annexB.size <= buf.remaining()) {
                        buf.put(annexB)
                        c.queueInputBuffer(inIdx, 0, annexB.size, maxOf(0L, ptsUs), if (isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    } else {
                        c.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                    }
                }
            }
            val info = MediaCodec.BufferInfo()
            while (true) {
                val outIdx = c.dequeueOutputBuffer(info, 0L)
                when {
                    outIdx >= 0 -> {
                        val hasSurface = (surface != null)
                        if (!hasSurface && info.size >= 0) {
                            val now = System.currentTimeMillis()
                            if (now - lastJpegEncodeMs >= 55L || !loggedFirstJpeg) {
                                lastJpegEncodeMs = now
                                var jpeg: ByteArray? = null
                                var img: Image? = null
                                try {
                                    img = c.getOutputImage(outIdx)
                                    if (img != null) {
                                        jpeg = encodeYuvImageToJpeg(img)
                                    } else {
                                        val ob = c.getOutputBuffer(outIdx)
                                        if (ob != null && info.size > 0) {
                                            jpeg = encodeOutputBufferToJpeg(ob, info, c.outputFormat)
                                        }
                                    }
                                } catch (_: Throwable) {
                                } finally {
                                    try { img?.close() } catch (_: Throwable) {}
                                }
                                if (!loggedFirstVideoOut) {
                                    loggedFirstVideoOut = true
                                    CrashReporter.crumb("RTMP($slotId) FirstVideoOutput img=${img != null} jpeg=${jpeg?.size ?: 0}")
                                }
                                if (jpeg != null && jpeg.isNotEmpty()) {
                                    if (!loggedFirstJpeg) {
                                        loggedFirstJpeg = true
                                        CrashReporter.crumb("RTMP($slotId) FirstJpegReady ${jpeg.size}B")
                                    }
                                    synchronized(jpegLock) {
                                        latestJpeg = jpeg
                                        latestJpegSeq += 1L
                                        jpegLock.notifyAll()
                                    }
                                }
                            }
                        }
                        c.releaseOutputBuffer(outIdx, hasSurface)
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = c.outputFormat
                        val w = outFmt.getInteger(MediaFormat.KEY_WIDTH)
                        val h = outFmt.getInteger(MediaFormat.KEY_HEIGHT)
                        CrashReporter.crumb("MediaCodec($slotId) OutFmtChanged ${w}x${h}")
                        if (w > 0 && h > 0 && (w != videoWidth || h != videoHeight)) {
                            videoWidth = w
                            videoHeight = h
                            main.post { listenerProvider()?.onStreamState(slotId, true, peerIp, w, h) }
                        }
                    }
                    else -> break
                }
            }
        } catch (t: Throwable) {
            CrashReporter.crumb("MediaCodec($slotId) feedErr: ${t.message}")
            releaseCodec()
        }
    }

    private fun writeMuxerSample(annexB: ByteArray, ptsUs: Long, isKey: Boolean) {
        synchronized(muxLock) {
            val m = muxer ?: return
            if (muxTrackIdx < 0) return
            if (!muxStarted) {
                if (!isKey) return
                muxStarted = true
                recBasePtsUs = ptsUs
                lastMuxPtsUs = -1L
            }
            var relPts = maxOf(0L, ptsUs - recBasePtsUs)
            if (lastMuxPtsUs >= 0L && relPts <= lastMuxPtsUs) {
                recBasePtsUs = ptsUs - (lastMuxPtsUs + 40000L)
                relPts = lastMuxPtsUs + 40000L
            }
            lastMuxPtsUs = relPts
            val info = MediaCodec.BufferInfo().apply {
                offset = 0
                size = annexB.size
                presentationTimeUs = relPts
                flags = if (isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            }
            try {
                m.writeSampleData(muxTrackIdx, ByteBuffer.wrap(annexB), info)
                recBytes += annexB.size
                val now = System.currentTimeMillis()
                if (now - lastRecNotifyMs >= 1000L) {
                    lastRecNotifyMs = now
                    val elapsed = ((now - recStartMs) / 1000L).toInt()
                    val b = recBytes
                    main.post { listenerProvider()?.onRecordingProgress(slotId, b, elapsed) }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun avccToAnnexB(data: ByteArray, start: Int, lenSize: Int): Pair<ByteArray, Boolean>? {
        val baos = ByteArrayOutputStream(data.size - start + 16)
        var off = start
        var isKey = false
        while (off + lenSize <= data.size) {
            var naluLen = 0
            for (i in 0 until lenSize) {
                naluLen = (naluLen shl 8) or (data[off + i].toInt() and 0xFF)
            }
            off += lenSize
            if (naluLen <= 0 || off + naluLen > data.size) break
            val naluType = data[off].toInt() and 0x1F
            if (naluType == 5) isKey = true
            baos.write(byteArrayOf(0x00, 0x00, 0x00, 0x01))
            baos.write(data, off, naluLen)
            off += naluLen
        }
        val out = baos.toByteArray()
        return if (out.isNotEmpty()) out to isKey else null
    }

    private fun readExact(inp: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = inp.read(buf, read, count - read)
            if (n < 0) throw EOFException("Unexpected EOF")
            read += n
        }
        return buf
    }

    private fun emitLog(msg: String) {
        main.post { listenerProvider()?.onRtmpLog(slotId, msg) }
    }
}
