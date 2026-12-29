package com.pocketquad.studio.bridge

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Base64
import com.pocketquad.studio.protocol.DiscoveredBleCamera
import com.pocketquad.studio.protocol.DumlCodec
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.studio.CrashReporter
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Embedded pure-Kotlin HTTP + RFC-6455 WebSocket + MJPEG bridge on 127.0.0.1:3840.
 * Serves the exact 7-screen assets/public UI inside Android WebView and drives native Android
 * BLE, UDP/DUML, RTMP MediaCodec, Edelkrone SliderONE, and MP4/Reji XML recording.
 */
class LocalWebBridgeServer(
    private val context: Context,
    private val studio: CameraStudioModel,
    val port: Int = 3840
) {
    private val main = Handler(Looper.getMainLooper())
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val wsPool: ExecutorService = Executors.newSingleThreadExecutor()
    private val reconnectExec: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var lastProvisionPassword: String = ""
    private var serverSock: ServerSocket? = null
    @Volatile private var stopped = false

    private val wsClients = CopyOnWriteArrayList<WsClient>()
    @Volatile private var stateBroadcastPending = false
    var onRequestPermissions: (() -> Unit)? = null

    private fun ensureBlePermOrWarn(): String? {
        if (studio.ble.hasBlePermissions()) return null
        try { onRequestPermissions?.invoke() } catch (_: Throwable) {}
        return "Bluetooth / Konum izni gerekli. Lutfen tablette cikan izin onayini verip tekrar deneyin."
    }

    private val mimeTypes = mapOf(
        ".html" to "text/html; charset=utf-8",
        ".js" to "application/javascript; charset=utf-8",
        ".css" to "text/css; charset=utf-8",
        ".json" to "application/json; charset=utf-8",
        ".mp4" to "video/mp4",
        ".webm" to "video/webm",
        ".png" to "image/png",
        ".jpg" to "image/jpeg",
        ".jpeg" to "image/jpeg",
        ".svg" to "image/svg+xml",
        ".ico" to "image/x-icon"
    )

    fun start() {
        if (serverSock != null) return
        stopped = false

        studio.onStateChanged = { scheduleStateBroadcast() }
        studio.onVuEvent = { slotId, level, peak, db ->
            val obj = JSONObject().apply {
                put("type", "vu")
                put("data", JSONObject().apply {
                    put("id", slotId)
                    put("level", level)
                    put("peak", peak)
                    put("db", db)
                })
            }
            broadcastWsText(obj.toString())
        }
        studio.onDumlEvent = { entry ->
            val obj = JSONObject().apply {
                put("type", "duml")
                put("data", JSONObject().apply {
                    put("slotId", entry.slotId ?: "-")
                    put("transport", entry.transport)
                    put("label", entry.label)
                    put("hex", entry.hex)
                })
            }
            broadcastWsText(obj.toString())
        }
        studio.onNeedCameraReconnect = { cam ->
            val macVal = cam.mac
            if (macVal.isNullOrBlank() || cam.manualDisconnect) {
                cam.reconnecting = false
                studio.onStateChanged?.invoke()
            } else {
                reconnectExec.execute {
                    try {
                        if (!cam.online || cam.manualDisconnect || cam.streaming || stopped) {
                            return@execute
                        }
                        val targetSsid = studio.ssid.ifBlank { currentWifiSsid() }.trim()
                        val targetPass = lastProvisionPassword.ifBlank {
                            if (targetSsid.contains("bakis", ignoreCase = true)) "99cccccccc" else ""
                        }
                        if (targetSsid.isBlank() || targetPass.isBlank() || ensureBlePermOrWarn() != null) {
                            return@execute
                        }
                        studio.refreshHostIp(force = true)
                        if (!com.pocketquad.studio.protocol.NetworkInterfaceHelper.isValidIpv4(studio.hostIp)) {
                            return@execute
                        }
                        studio.log(cam.id, "AUTO-RECONNECT", "K${cam.id} (${cam.name}) baglantisi koptu — SD kayit korunarak yeniden baglaniliyor...")
                        val rtmpUrl = studio.rtmp.rtmpUrl(studio.hostIp, cam.id)
                        val disc = DiscoveredBleCamera(macVal, cam.deviceName ?: cam.name, cam.model, cam.rssi ?: -65)
                        val latch = CountDownLatch(1)
                        var okFlag = false
                        main.post {
                            try {
                                studio.rtmp.ensureListener(cam.id)
                                studio.ble.provisionWifi(
                                    device = disc,
                                    ssid = targetSsid,
                                    password = targetPass,
                                    rtmpUrl = rtmpUrl,
                                    resolution = studio.streamResolution,
                                    bitrateKbps = studio.streamBitrateKbps,
                                    fps = studio.syncedFps,
                                    pin = "5160"
                                ) { res ->
                                    okFlag = res.ok
                                    latch.countDown()
                                }
                            } catch (_: Throwable) {
                                latch.countDown()
                            }
                        }
                        latch.await(45000, TimeUnit.MILLISECONDS)
                        if (okFlag && cam.online && !cam.manualDisconnect) {
                            var resolvedIp: String? = null
                            for (attempt in 0 until 4) {
                                resolvedIp = studio.lookupIpByMac(macVal)
                                if (!resolvedIp.isNullOrBlank()) break
                                if (attempt == 2) {
                                    val excludedIps = studio.cameras.filter { it.id != cam.id && !it.ip.isNullOrBlank() }
                                        .mapNotNull { it.ip }.toSet()
                                    resolvedIp = studio.probePocket3IpOnSubnet(studio.hostIp, excludedIps)
                                    if (!resolvedIp.isNullOrBlank()) break
                                }
                                Thread.sleep(700)
                            }
                            resolvedIp = resolvedIp ?: cam.ip
                            if (!resolvedIp.isNullOrBlank()) {
                                val connLatch = CountDownLatch(1)
                                main.post {
                                    try {
                                        if (cam.online && !cam.manualDisconnect) {
                                            studio.connectRealCamera(cam.id, cam.deviceName ?: cam.name, cam.model, resolvedIp)
                                        }
                                    } finally {
                                        connLatch.countDown()
                                    }
                                }
                                connLatch.await(1500, TimeUnit.MILLISECONDS)
                            }
                        }
                    } catch (t: Throwable) {
                        studio.log(cam.id, "AUTO-RECONNECT", "K${cam.id} yeniden baglanma uyarisi: ${t.message}")
                    } finally {
                        cam.reconnecting = false
                        studio.onStateChanged?.invoke()
                    }
                }
            }
        }

        Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                serverSock = ss
                while (!stopped) {
                    val sock = ss.accept()
                    pool.execute { handleConnection(sock) }
                }
            } catch (_: Throwable) {
            }
        }, "local-web-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopped = true
        for (c in wsClients) c.close()
        wsClients.clear()
        try { serverSock?.close() } catch (_: Throwable) {}
        serverSock = null
        pool.shutdownNow()
        wsPool.shutdownNow()
        reconnectExec.shutdownNow()
    }

    private fun scheduleStateBroadcast() {
        if (stopped || stateBroadcastPending) return
        stateBroadcastPending = true
        main.postDelayed({
            stateBroadcastPending = false
            if (stopped || wsClients.isEmpty()) return@postDelayed
            try {
                val snap = studio.toSnapshotJson()
                val frame = JSONObject().apply {
                    put("type", "state")
                    put("data", snap)
                }.toString()
                broadcastWsText(frame)
            } catch (t: Throwable) {
                CrashReporter.crumb("stateBroadcast error: ${t.message}")
            }
        }, 55L)
    }

    private fun broadcastWsText(text: String) {
        if (wsClients.isEmpty()) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        wsPool.execute {
            for (c in wsClients) {
                if (!c.open) {
                    wsClients.remove(c)
                } else {
                    c.sendText(bytes)
                }
            }
        }
    }

    private fun handleConnection(sock: Socket) {
        try {
            sock.tcpNoDelay = true
            val inp = BufferedInputStream(sock.getInputStream(), 16384)
            val out = sock.getOutputStream()

            val requestLine = readLineCrLf(inp) ?: run { sock.close(); return }
            val parts = requestLine.split(" ")
            if (parts.size < 2) { sock.close(); return }
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val qIdx = fullTarget.indexOf('?')
            val pathname = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val queryStr = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""

            val headers = mutableMapOf<String, String>()
            while (true) {
                val h = readLineCrLf(inp) ?: break
                if (h.isEmpty()) break
                val col = h.indexOf(':')
                if (col > 0) {
                    headers[h.substring(0, col).trim().lowercase()] = h.substring(col + 1).trim()
                }
            }

            if (pathname == "/ws" && headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
                handleWebSocket(sock, inp, out, headers["sec-websocket-key"] ?: "")
                return
            }

            val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyStr = if (contentLen > 0) {
                val b = readExact(inp, minOf(contentLen, 256 * 1024))
                String(b, Charsets.UTF_8)
            } else ""

            val query = parseQuery(queryStr)
            routeHttp(method, pathname, query, headers, bodyStr, out, sock)
        } catch (_: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun routeHttp(
        method: String,
        pathname: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        bodyStr: String,
        out: OutputStream,
        sock: Socket
    ) {
        try {
            if (pathname == "/api/health" && method == "GET") {
                studio.refreshHostIp()
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("app", "Pocket Quad Studio")
                    put("bleNative", true)
                    put("android", true)
                    put("hostIp", studio.hostIp)
                })
                sock.close(); return
            }

            if (pathname == "/api/state" && method == "GET") {
                studio.refreshHostIp()
                sendJson(out, 200, studio.toSnapshotJson())
                sock.close(); return
            }

            if (pathname == "/api/crash-history" && method == "GET") {
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("hasHistory", CrashReporter.hasHistory(context))
                    put("history", CrashReporter.readHistory(context))
                })
                sock.close(); return
            }

            if (pathname == "/api/disk-info" && method == "GET") {
                val targetPath = query["path"] ?: studio.rtmp.recordingsDir.absolutePath
                sendJson(out, 200, getDiskInfo(targetPath))
                sock.close(); return
            }

            if (pathname == "/api/wifi/networks" && method == "GET") {
                val networks = JSONArray()
                val curSsid = currentWifiSsid()
                if (curSsid.isNotBlank()) {
                    networks.put(JSONObject().apply {
                        put("ssid", curSsid)
                        put("signal", 95)
                        put("auth", "Aktif Ağ")
                    })
                }
                if (studio.ssid.isNotBlank() && studio.ssid != curSsid) {
                    networks.put(JSONObject().apply {
                        put("ssid", studio.ssid)
                        put("signal", 80)
                        put("auth", "Kayıtlı")
                    })
                }
                sendJson(out, 200, JSONObject().apply { put("ok", true); put("networks", networks) })
                sock.close(); return
            }

            if (pathname == "/api/ble/scan" && method == "POST") {
                val permErr = ensureBlePermOrWarn()
                if (permErr != null) {
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", false)
                        put("error", permErr)
                        put("devices", JSONArray())
                        put("state", studio.toSnapshotJson())
                    })
                    sock.close(); return
                }
                val body = parseJson(bodyStr)
                val sec = body.optDouble("timeoutSec", 5.0).coerceIn(2.0, 12.0)
                val latch = CountDownLatch(1)
                var scanned: List<DiscoveredBleCamera> = emptyList()
                main.post {
                    try {
                        studio.ble.scan(sec) { list ->
                            scanned = list
                            studio.markBleScanResult(list)
                            latch.countDown()
                        }
                    } catch (t: Throwable) {
                        CrashReporter.crumb("ble.scan error: ${t.message}")
                        latch.countDown()
                    }
                }
                latch.await(((sec + 3.0) * 1000).toLong(), TimeUnit.MILLISECONDS)
                CrashReporter.crumb("HTTP /api/ble/scan -> ${scanned.size} cihaz (${scanned.joinToString { it.name }})")
                val devArr = JSONArray()
                for (d in scanned) {
                    devArr.put(JSONObject().apply {
                        put("id", d.address)
                        put("name", d.name)
                        put("model", d.model)
                        put("mac", d.address)
                        put("rssi", d.rssi)
                    })
                }
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("mode", "real-ble")
                    put("serviceUuid", "fff0")
                    put("devices", devArr)
                    put("state", studio.toSnapshotJson())
                })
                sock.close(); return
            }

            if (pathname == "/api/ble/known-slot" && method == "POST") {
                val body = parseJson(bodyStr)
                val mac = body.optString("mac", "")
                val slotId = if (body.has("slotId") && !body.isNull("slotId")) body.optInt("slotId") else null
                val ok = studio.setKnownDeviceSlot(mac, slotId)
                sendJson(out, if (ok) 200 else 400, JSONObject().apply {
                    put("ok", ok)
                    put("state", studio.toSnapshotJson())
                })
                sock.close(); return
            }

            if (pathname == "/api/ble/provision" && method == "POST") {
                val body = parseJson(bodyStr)
                val slotId = body.optInt("slotId", 1).coerceIn(1, 4)
                val ssidVal = body.optString("ssid", studio.ssid).trim()
                val passVal = body.optString("password", "")
                if (passVal.isNotEmpty()) lastProvisionPassword = passVal
                val pinVal = body.optString("pin", "5160")
                val manualIp = body.optString("manualIp", "").trim()
                CrashReporter.crumb("HTTP /api/ble/provision slot=$slotId manual=$manualIp tier=${studio.qualityTier}")
                if (ssidVal.isNotBlank() && ssidVal != "LocalWiFi") {
                    studio.ssid = ssidVal
                    studio.saveStudioPrefs()
                }
                studio.refreshHostIp(force = true)

                if (manualIp.isNotEmpty()) {
                    main.post { studio.connectRealCamera(slotId, "Kamera $slotId", "P3", manualIp) }
                    Thread.sleep(250)
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", true)
                        put("ip", manualIp)
                        put("name", "Kamera $slotId")
                        put("state", studio.toSnapshotJson())
                    })
                    sock.close(); return
                }

                if (!com.pocketquad.studio.protocol.NetworkInterfaceHelper.isValidIpv4(studio.hostIp)) {
                    val msg = "Tablet Wi-Fi/Hotspot IP adresi alinamadi (${studio.hostIp}). Tableti Wi-Fi agina baglayin."
                    studio.log(slotId, "BLE:ERR", msg)
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", false)
                        put("error", msg)
                        put("wifiWarning", msg)
                        put("state", studio.toSnapshotJson())
                    })
                    sock.close(); return
                }

                val devObj = body.optJSONObject("device") ?: JSONObject()
                val mac = devObj.optString("mac", devObj.optString("address", ""))
                val name = devObj.optString("name", "OsmoPocket3")
                val model = devObj.optString("model", "P3")
                val rssi = devObj.optInt("rssi", -60)
                val disc = DiscoveredBleCamera(mac, name, model, rssi)

                val permErr = ensureBlePermOrWarn()
                if (permErr != null) {
                    studio.log(slotId, "BLE:ERR", permErr)
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", false)
                        put("error", permErr)
                        put("wifiWarning", permErr)
                        put("state", studio.toSnapshotJson())
                    })
                    sock.close(); return
                }

                val latch = CountDownLatch(1)
                var resOk = false
                var errStr: String? = null
                val rtmpUrl = studio.rtmp.rtmpUrl(studio.hostIp, slotId)
                main.post {
                    try {
                        studio.rtmp.ensureListener(slotId)
                        studio.ble.provisionWifi(
                            device = disc,
                            ssid = ssidVal,
                            password = passVal,
                            rtmpUrl = rtmpUrl,
                            resolution = studio.streamResolution,
                            bitrateKbps = studio.streamBitrateKbps,
                            fps = studio.syncedFps,
                            pin = pinVal
                        ) { res ->
                            resOk = res.ok
                            errStr = res.error
                            latch.countDown()
                        }
                    } catch (t: Throwable) {
                        CrashReporter.crumb("ble.provisionWifi error: ${t.message}")
                        resOk = false
                        errStr = "BLE baglanti hatasi: ${t.message}"
                        latch.countDown()
                    }
                }
                val finished = latch.await(48000, TimeUnit.MILLISECONDS)
                if (!finished) {
                    resOk = false
                    errStr = "BLE Wi-Fi yapilandirma zaman asimina ugradi (48s)."
                }

                var resolvedIp = studio.lookupIpByMac(mac) ?: studio.camera(slotId)?.ip
                if (resOk) {
                    try {
                        val excludedIps = studio.cameras.filter { it.id != slotId && !it.ip.isNullOrBlank() }
                            .mapNotNull { it.ip }.toSet()
                        for (attempt in 0 until 12) {
                            resolvedIp = studio.camera(slotId)?.ip ?: studio.lookupIpByMac(mac)
                            if (resolvedIp != null) break
                            if (attempt == 3 || attempt == 7) {
                                resolvedIp = studio.probePocket3IpOnSubnet(studio.hostIp, excludedIps)
                                if (resolvedIp != null) break
                            }
                            Thread.sleep(500)
                        }
                        val liveStreaming = studio.camera(slotId)?.streaming == true
                        if (resolvedIp.isNullOrBlank() && !liveStreaming) {
                            resOk = false
                            errStr = "BLE Wi-Fi tamamlandi ancak kamera tablete (RTMP/IP) ulasamadi. Tablet ve kameranin ayni Wi-Fi aginda oldugunu kontrol edin."
                            studio.log(slotId, "BLE:ERR", errStr!!)
                        } else {
                            val camLatch = CountDownLatch(1)
                            main.post {
                                try {
                                    studio.connectRealCamera(slotId, name, model, resolvedIp)
                                    studio.camera(slotId)?.let { c ->
                                        c.mac = mac.uppercase()
                                        c.rssi = rssi
                                    }
                                } catch (t: Throwable) {
                                    CrashReporter.crumb("connectRealCamera error: ${t.message}")
                                } finally {
                                    camLatch.countDown()
                                }
                            }
                            camLatch.await(1500, TimeUnit.MILLISECONDS)
                        }
                    } catch (t: Throwable) {
                        CrashReporter.crumb("provision post-connect error: ${t.message}")
                    }
                } else if (!errStr.isNullOrBlank()) {
                    studio.log(slotId, "BLE:ERR", errStr!!)
                }
                CrashReporter.crumb("HTTP /api/ble/provision slot=$slotId -> ok=$resOk ip=$resolvedIp err=$errStr hostIp=${studio.hostIp}")

                sendJson(out, 200, JSONObject().apply {
                    put("ok", resOk)
                    put("name", name)
                    put("model", model)
                    put("mac", mac)
                    put("ip", resolvedIp ?: JSONObject.NULL)
                    put("error", errStr ?: JSONObject.NULL)
                    if (!resOk && !errStr.isNullOrBlank()) put("wifiWarning", errStr)
                    put("state", studio.toSnapshotJson())
                })
                sock.close(); return
            }

            if (pathname == "/api/slider/scan" && method == "POST") {
                val permErr = ensureBlePermOrWarn()
                if (permErr != null) {
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", false)
                        put("error", permErr)
                        put("slider", studio.toSnapshotJson().optJSONObject("slider"))
                    })
                    sock.close(); return
                }
                val latch = CountDownLatch(1)
                main.post {
                    try {
                        studio.sliderBle.scan(3500L) { latch.countDown() }
                    } catch (_: Throwable) {
                        latch.countDown()
                    }
                }
                latch.await(4500, TimeUnit.MILLISECONDS)
                val snap = studio.toSnapshotJson()
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("slider", snap.optJSONObject("slider"))
                })
                sock.close(); return
            }

            if (pathname == "/api/slider/connect" && method == "POST") {
                val permErr = ensureBlePermOrWarn()
                if (permErr != null) {
                    val snap = studio.toSnapshotJson()
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", false)
                        put("error", permErr)
                        put("slider", snap.optJSONObject("slider"))
                        put("state", snap)
                    })
                    sock.close(); return
                }
                val body = parseJson(bodyStr)
                val mac = body.optString("mac", "").ifBlank { null }
                main.post {
                    try {
                        studio.sliderBle.connect(mac)
                    } catch (t: Throwable) {
                        CrashReporter.crumb("slider.connect error: ${t.message}")
                    }
                }
                val deadline = System.currentTimeMillis() + 3500L
                while (System.currentTimeMillis() < deadline && !studio.sliderBle.state.connected) {
                    Thread.sleep(200)
                }
                val snap = studio.toSnapshotJson()
                sendJson(out, 200, JSONObject().apply {
                    put("ok", studio.sliderBle.state.connected)
                    put("error", studio.sliderBle.state.error ?: JSONObject.NULL)
                    put("slider", snap.optJSONObject("slider"))
                    put("state", snap)
                })
                sock.close(); return
            }

            if (pathname == "/api/slider/disconnect" && method == "POST") {
                main.post { studio.sliderBle.disconnect() }
                Thread.sleep(150)
                val snap = studio.toSnapshotJson()
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("slider", snap.optJSONObject("slider"))
                    put("state", snap)
                })
                sock.close(); return
            }

            if (pathname == "/api/studio/save-config" && method == "POST") {
                val body = parseJson(bodyStr)
                if (body.has("ssid")) studio.ssid = body.optString("ssid", studio.ssid)
                if (body.has("recordingsDir")) {
                    val rd = body.optString("recordingsDir", "")
                    if (rd.isNotBlank()) studio.rtmp.setRecordingsDir(rd)
                }
                studio.saveStudioPrefs()
                sendJson(out, 200, JSONObject().apply { put("ok", true); put("state", studio.toSnapshotJson()) })
                sock.close(); return
            }

            if (pathname == "/api/studio/reji-marker" && method == "POST") {
                val body = parseJson(bodyStr)
                val m = studio.addRejiMarker(
                    label = body.optString("label", "Marker"),
                    note = body.optString("note", ""),
                    cameraId = if (body.has("cameraId")) body.optInt("cameraId") else null
                )
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("totalMarkers", studio.rejiMarkers.size)
                    put("offsetSec", ((System.currentTimeMillis() - m.atMs) / 1000L))
                    put("marker", JSONObject().apply { put("cameraId", m.cameraId); put("label", m.label) })
                    put("state", studio.toSnapshotJson())
                })
                sock.close(); return
            }

            if (pathname == "/api/studio/export-reji" && method == "POST") {
                val body = parseJson(bodyStr)
                val td = body.optString("targetDir", "").ifBlank { null }
                sendJson(out, 200, studio.exportRejiXml(td))
                sock.close(); return
            }

            if (pathname == "/api/studio/power-save" && method == "POST") {
                val body = parseJson(bodyStr)
                val en = if (body.has("enabled")) body.optBoolean("enabled") else !studio.cameraPowerSave
                main.post { studio.setCameraPowerSave(en) }
                sendJson(out, 200, JSONObject().apply { put("ok", true); put("cameraPowerSave", en); put("state", studio.toSnapshotJson()) })
                sock.close(); return
            }

            if (pathname == "/api/camera/sync-from" && method == "POST") {
                val body = parseJson(bodyStr)
                val srcId = body.optInt("sourceCameraId", studio.selectedCameraId)
                val ok = studio.syncCameraSettingsFrom(srcId)
                sendJson(out, if (ok) 200 else 400, JSONObject().apply { put("ok", ok); put("state", studio.toSnapshotJson()) })
                sock.close(); return
            }

            if (pathname == "/api/recordings-dir") {
                if (method == "GET") {
                    sendJson(out, 200, JSONObject().apply { put("ok", true); put("recordingsDir", studio.rtmp.recordingsDir.absolutePath) })
                } else {
                    val body = parseJson(bodyStr)
                    val p = body.optString("path", "").trim()
                    if (p.isNotBlank()) {
                        studio.rtmp.setRecordingsDir(p)
                        studio.saveStudioPrefs()
                    }
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", true)
                        put("recordingsDir", studio.rtmp.recordingsDir.absolutePath)
                        put("state", studio.toSnapshotJson())
                    })
                }
                sock.close(); return
            }

            if (pathname == "/api/recordings-dir/browse" && method == "POST") {
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("cancelled", true)
                    put("recordingsDir", studio.rtmp.recordingsDir.absolutePath)
                })
                sock.close(); return
            }

            if (pathname == "/api/recordings-dir/open" && method == "POST") {
                sendJson(out, 200, JSONObject().apply {
                    put("ok", true)
                    put("recordingsDir", studio.rtmp.recordingsDir.absolutePath)
                    put("mediaCount", countMediaFiles(studio.rtmp.recordingsDir))
                })
                sock.close(); return
            }

            if (pathname == "/api/fs/list" && method == "GET") {
                val target = query["path"] ?: studio.rtmp.recordingsDir.absolutePath
                sendJson(out, 200, listDirJson(target))
                sock.close(); return
            }

            if (pathname == "/api/fs/mkdir" && method == "POST") {
                val body = parseJson(bodyStr)
                val parent = body.optString("parent", studio.rtmp.recordingsDir.absolutePath)
                val name = body.optString("name", "").trim().replace(Regex("[<>:\"/\\\\|?*]+"), "_")
                if (name.isBlank()) {
                    sendJson(out, 400, JSONObject().apply { put("ok", false); put("error", "Klasör adı gerekli") })
                } else {
                    val created = File(parent, name).apply { mkdirs() }
                    sendJson(out, 200, JSONObject().apply {
                        put("ok", true)
                        put("created", created.absolutePath)
                        put("listing", listDirJson(created.absolutePath))
                    })
                }
                sock.close(); return
            }

            val mjpegMatch = Regex("^/api/stream/(\\d+)\\.mjpeg$").find(pathname)
            if (mjpegMatch != null && method == "GET") {
                val slotId = mjpegMatch.groupValues[1].toIntOrNull() ?: 1
                serveMjpegStream(slotId, out, sock)
                return
            }

            if (method == "GET") {
                val rel = if (pathname == "/" || pathname.isBlank()) "index.html" else pathname.trimStart('/')
                if (!rel.contains("..")) {
                    val assetPath = "public/$rel"
                    if (serveAsset(assetPath, headers, out)) {
                        sock.close()
                        return
                    }
                }
            }

            val nf = "Not Found".toByteArray()
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${nf.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(nf)
            out.flush()
            sock.close()
        } catch (t: Throwable) {
            try {
                sendJson(out, 500, JSONObject().apply { put("ok", false); put("error", t.message ?: "Error") })
            } catch (_: Throwable) {}
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun serveMjpegStream(slotId: Int, out: OutputStream, sock: Socket) {
        try {
            val hdr = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.flush()
            var lastSeq = 0L
            while (!stopped && !sock.isClosed) {
                val (seq, jpg) = studio.rtmp.waitNextJpeg(slotId, lastSeq, 1200L)
                if (jpg != null && jpg.isNotEmpty()) {
                    lastSeq = seq
                    val partHdr = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
                    out.write(partHdr)
                    out.write(jpg)
                    out.write("\r\n".toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun serveAsset(assetPath: String, headers: Map<String, String>, out: OutputStream): Boolean {
        val ext = assetPath.substringAfterLast('.', "").lowercase()
        val mime = mimeTypes[".$ext"] ?: "application/octet-stream"
        val rangeHdr = headers["range"]
        if (rangeHdr != null) {
            try {
                val afd = context.assets.openFd(assetPath)
                val totalLen = afd.length
                val m = Regex("^bytes=(\\d+)-(\\d*)$").find(rangeHdr)
                if (m != null && totalLen > 0) {
                    val start = m.groupValues[1].toLong()
                    val end = if (m.groupValues[2].isNotEmpty()) minOf(m.groupValues[2].toLong(), totalLen - 1) else totalLen - 1
                    if (start < totalLen && end >= start) {
                        val len = (end - start) + 1
                        val resp = "HTTP/1.1 206 Partial Content\r\nContent-Type: $mime\r\nContent-Range: bytes $start-$end/$totalLen\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.US_ASCII))
                        afd.createInputStream().use { ins ->
                            skipExact(ins, start)
                            copyFixed(ins, out, len)
                        }
                        out.flush()
                        return true
                    }
                }
                afd.close()
            } catch (_: Throwable) {
            }
        }

        val data = try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: Throwable) {
            return false
        }
        val resp = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Length: ${data.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(resp.toByteArray(Charsets.US_ASCII))
        out.write(data)
        out.flush()
        return true
    }

    private fun handleWebSocket(sock: Socket, inp: InputStream, out: OutputStream, key: String) {
        if (key.isBlank()) { sock.close(); return }
        val acceptRaw = MessageDigest.getInstance("SHA-1")
            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        val acceptB64 = Base64.encodeToString(acceptRaw, Base64.NO_WRAP)
        val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $acceptB64\r\n\r\n"
        out.write(upgradeResp.toByteArray(Charsets.US_ASCII))
        out.flush()

        val client = WsClient(sock, out)
        wsClients.add(client)

        val initFrame = JSONObject().apply {
            put("type", "state")
            put("data", studio.toSnapshotJson())
        }.toString().toByteArray(Charsets.UTF_8)
        client.sendText(initFrame)

        try {
            while (!stopped && client.open) {
                val b0 = inp.read(); if (b0 < 0) break
                val b1 = inp.read(); if (b1 < 0) break
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    val b = readExact(inp, 2)
                    len = (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)).toLong()
                } else if (len == 127L) {
                    val b = readExact(inp, 8)
                    len = 0L
                    for (i in 0 until 8) len = (len shl 8) or (b[i].toLong() and 0xFF)
                }
                val maskKey = if (masked) readExact(inp, 4) else null
                if (len > 2 * 1024 * 1024) break
                val payload = if (len > 0) readExact(inp, len.toInt()) else ByteArray(0)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                    }
                }
                when (opcode) {
                    0x08 -> break
                    0x09 -> client.sendPong(payload)
                    0x01 -> {
                        val txt = String(payload, Charsets.UTF_8)
                        main.post {
                            try {
                                handleWsAction(txt)
                            } catch (t: Throwable) {
                                CrashReporter.crumb("WS action error: ${t.message}")
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            wsClients.remove(client)
            client.close()
        }
    }

    private fun handleWsAction(rawJson: String) {
        val msg = parseJson(rawJson)
        val type = msg.optString("type", "")
        if (type.isBlank()) return

        when (type) {
            "camera.select" -> studio.selectCamera(msg.optInt("cameraId", 1))
            "camera.rename" -> studio.renameCamera(msg.optInt("cameraId", 1), msg.optString("name", ""))
            "camera.solo" -> {
                val id = msg.optInt("cameraId", 1)
                studio.soloCameraId = if (studio.soloCameraId == id) null else id
                studio.onStateChanged?.invoke()
            }
            "camera.disconnect" -> studio.disconnectCamera(msg.optInt("cameraId", 1))
            "studio.syncAllControl" -> {
                studio.syncAllControl = msg.optBoolean("enabled", false)
                studio.onStateChanged?.invoke()
            }
            "studio.demoMode" -> {
                val next = if (msg.has("enabled")) msg.optBoolean("enabled") else !studio.demoMode
                if (next != studio.demoMode) studio.toggleDemoMode()
            }
            "studio.autoReji" -> studio.setAutoReji(
                enabled = if (msg.has("enabled")) msg.optBoolean("enabled") else null,
                targetSec = if (msg.has("targetSec")) msg.optInt("targetSec") else null
            )
            "studio.formatAndQuality" -> studio.setFormatAndQuality(
                screenFormatArg = msg.optString("screenFormat", "").ifBlank { null },
                qualityTierArg = msg.optString("qualityTier", "").ifBlank { null },
                sdResolutionArg = msg.optString("sdResolution", "").ifBlank { null }
            )
            "studio.powerSave" -> studio.setCameraPowerSave(msg.optBoolean("enabled", !studio.cameraPowerSave))
            "studio.dumlToggle" -> {
                studio.dumlEnabled = if (msg.has("enabled")) msg.optBoolean("enabled") else !studio.dumlEnabled
                studio.saveStudioPrefs()
                studio.onStateChanged?.invoke()
            }
            "studio.dumlClear" -> { studio.dumlLog.clear(); studio.onStateChanged?.invoke() }
            "studio.setSsid" -> {
                val s = msg.optString("ssid", "").trim()
                if (s.isNotBlank()) { studio.ssid = s; studio.saveStudioPrefs() }
            }
            "studio.setLockPattern" -> {
                val arr = msg.optJSONArray("pattern")
                if (arr != null && arr.length() >= 4) {
                    val p = (0 until arr.length()).mapNotNull { i -> arr.optInt(i).takeIf { it in 1..4 } }
                    if (p.size >= 4) {
                        studio.lockPattern = p
                        studio.configStore.saveLockPattern(p)
                        studio.onStateChanged?.invoke()
                    }
                }
            }
            "studio.lockStopAll" -> studio.lockStopAll()
            "studio.refreshAll" -> { studio.refreshHostIp(true); studio.onStateChanged?.invoke() }
            "studio.resetSystem" -> studio.resetSystem()

            "ptz.velocity" -> {
                val cid = if (msg.has("cameraId")) msg.optInt("cameraId") else null
                studio.setJoystick(msg.optDouble("pan", 0.0), msg.optDouble("tilt", 0.0), cid)
            }
            "ptz.recenter" -> studio.recenter(if (msg.has("cameraId")) msg.optInt("cameraId") else null)
            "ptz.flip180" -> studio.flip180(if (msg.has("cameraId")) msg.optInt("cameraId") else null)
            "ptz.zoom" -> {
                val cid = if (msg.has("cameraId")) msg.optInt("cameraId") else null
                studio.setZoom(msg.optDouble("zoom", 1.0), cid, immediate = true)
            }

            "camera.record" -> studio.toggleRecord(msg.optInt("cameraId", studio.selectedCameraId), if (msg.has("recording")) msg.optBoolean("recording") else null)
            "camera.recordAll" -> studio.toggleRecordAll()
            "camera.pcRecordAll" -> studio.togglePcRecordAll()
            "camera.syncFps" -> studio.syncFps(msg.optInt("fps", 25))
            "camera.activeTrack" -> {
                val cid = msg.optInt("cameraId", studio.selectedCameraId)
                val cObj = msg.optJSONObject("coords")
                val box = if (cObj != null) DumlCodec.TrackingBox(
                    x = cObj.optDouble("x", 0.5),
                    y = cObj.optDouble("y", 0.45),
                    w = cObj.optDouble("w", 0.16),
                    h = cObj.optDouble("h", 0.24)
                ) else null
                studio.toggleActiveTrack(cid, box)
            }
            "camera.focusMode" -> {
                val cid = if (msg.has("cameraId")) msg.optInt("cameraId") else null
                val m = if (msg.optString("mode") == "af-s") DumlCodec.FocusMode.SINGLE else DumlCodec.FocusMode.CONTINUOUS
                studio.setFocusMode(m, cid)
            }
            "camera.afTrackMode" -> {
                val cid = if (msg.has("cameraId")) msg.optInt("cameraId") else null
                val raw = msg.optString("trackMode", "default")
                val tm = when (raw) {
                    "face" -> DumlCodec.FocusTrackMode.PRIORITY
                    "showcase" -> DumlCodec.FocusTrackMode.SHOWCASE
                    else -> DumlCodec.FocusTrackMode.DEFAULT
                }
                studio.setAfTrackMode(tm, cid)
            }
            "camera.tapFocus" -> {
                val cid = msg.optInt("cameraId", studio.selectedCameraId)
                val cObj = msg.optJSONObject("coords") ?: JSONObject()
                studio.tapFocus(cid, cObj.optDouble("x", 0.5), cObj.optDouble("y", 0.5))
            }
            "camera.setting" -> {
                val cid = if (msg.has("cameraId") && !msg.isNull("cameraId") && msg.opt("cameraId").toString() != "all") msg.optInt("cameraId") else null
                val key = msg.optString("key", "")
                val value = msg.opt("value")
                if (key.isNotBlank() && value != null) studio.updateCameraSetting(cid, key, value)
            }
            "camera.syncFrom" -> studio.syncCameraSettingsFrom(msg.optInt("sourceCameraId", studio.selectedCameraId))

            "takip.lock" -> studio.setTakipLock(
                pan = if (msg.has("pan")) msg.optBoolean("pan") else null,
                tilt = if (msg.has("tilt")) msg.optBoolean("tilt") else null
            )
            "speaker.set" -> {
                val slotKey = msg.optString("slotKey", "A")
                val coords = msg.optJSONObject("coords")
                val thumb = msg.optString("thumbnail", "")
                    .ifBlank { coords?.optString("thumbnail", "") ?: "" }
                    .ifBlank { null }
                studio.setSpeakerPreset(
                    slotKey = slotKey,
                    panOverride = if (coords?.has("pan") == true) coords.optDouble("pan") else null,
                    tiltOverride = if (coords?.has("tilt") == true) coords.optDouble("tilt") else null,
                    zoomOverride = if (coords?.has("zoom") == true) coords.optDouble("zoom") else null,
                    thumbnailDataUrl = thumb
                )
            }
            "speaker.recall" -> studio.recallSpeakerPreset(msg.optString("slotKey", "A"))

            "slider.connect" -> studio.sliderBle.connect(msg.optString("mac", "").ifBlank { null })
            "slider.disconnect" -> studio.sliderBle.disconnect()
            "slider.stop" -> studio.sliderBle.stop()
            "slider.moveTo" -> studio.sliderBle.moveTo(msg.optDouble("slideCm", 0.0))
            "slider.jog" -> {
                val dir = msg.optString("dir", "stop")
                val dirInt = when (dir) { "left" -> -1; "right" -> 1; else -> 0 }
                studio.sliderBle.jog(dirInt)
            }
            "slider.config" -> {
                val patch = msg.optJSONObject("patch") ?: JSONObject()
                if (patch.has("syncWithMotion")) studio.sliderBle.state.syncWithMotion = patch.optBoolean("syncWithMotion", true)
                studio.onStateChanged?.invoke()
            }

            "motion.setPoint" -> {
                val which = msg.optString("which", "A").uppercase()
                val pt = if (which == "B") studio.motion.pointB else studio.motion.pointA
                val coords = msg.optJSONObject("coords") ?: JSONObject()
                if (coords.has("pan")) pt.pan = coords.optDouble("pan")
                if (coords.has("tilt")) pt.tilt = coords.optDouble("tilt")
                if (coords.has("zoom")) pt.zoom = coords.optDouble("zoom")
                if (coords.has("slideCm")) pt.slideCm = coords.optDouble("slideCm")
                studio.onStateChanged?.invoke()
            }
            "motion.goto" -> studio.goToMotionPoint(msg.optString("which", "A").uppercase())
            "motion.start" -> studio.startMotion()
            "motion.stop" -> studio.stopMotion()
            "motion.config" -> {
                val patch = msg.optJSONObject("patch") ?: JSONObject()
                if (patch.has("durationSec")) studio.motion.durationSec = patch.optDouble("durationSec", 15.0).coerceIn(2.0, 120.0)
                if (patch.has("easing")) studio.motion.easing = patch.optString("easing", "quintic")
                if (patch.has("loopMode")) studio.motion.loopMode = patch.optString("loopMode", "once")
                if (patch.has("ptzEnabled")) studio.motion.ptzEnabled = patch.optBoolean("ptzEnabled", true)
                if (patch.has("panLocked")) studio.motion.panLocked = patch.optBoolean("panLocked", false)
                if (patch.has("tiltLocked")) studio.motion.tiltLocked = patch.optBoolean("tiltLocked", false)
                studio.onStateChanged?.invoke()
            }
        }
    }

    private fun currentWifiSsid(): String {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val raw = wm?.connectionInfo?.ssid ?: ""
            val clean = raw.trim().removeSurrounding("\"")
            if (clean == "<unknown ssid>" || clean.isBlank()) "" else clean
        } catch (_: Throwable) {
            ""
        }
    }

    private fun getDiskInfo(targetPath: String): JSONObject {
        return try {
            val dir = File(targetPath).apply { mkdirs() }
            val probe = if (dir.exists()) dir else Environment.getExternalStorageDirectory()
            val sf = StatFs(probe.absolutePath)
            val totalBytes = sf.totalBytes
            val freeBytes = sf.availableBytes
            val usedBytes = maxOf(0L, totalBytes - freeBytes)
            val div = 1024.0 * 1024.0 * 1024.0
            val freeGb = kotlin.math.round((freeBytes / div) * 10.0) / 10.0
            val totalGb = kotlin.math.round((totalBytes / div) * 10.0) / 10.0
            val freePct = if (totalBytes > 0) ((freeBytes * 100.0) / totalBytes).toInt() else 0
            val usedPct = maxOf(0, 100 - freePct)
            JSONObject().apply {
                put("ok", true)
                put("path", dir.absolutePath)
                put("freeBytes", freeBytes)
                put("usedBytes", usedBytes)
                put("totalBytes", totalBytes)
                put("freeGb", freeGb)
                put("totalGb", totalGb)
                put("freePct", freePct)
                put("usedPct", usedPct)
            }
        } catch (_: Throwable) {
            JSONObject().apply { put("ok", false); put("freeBytes", 0); put("totalBytes", 0) }
        }
    }

    private fun countMediaFiles(dir: File): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        return dir.listFiles()?.count { f ->
            f.isFile && (f.name.endsWith(".mp4", true) || f.name.endsWith(".xml", true))
        } ?: 0
    }

    private fun listDirJson(targetPath: String): JSONObject {
        val dir = File(targetPath)
        val entries = JSONArray()
        val files = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        for (f in files) {
            if (f.name.startsWith(".")) continue
            entries.put(JSONObject().apply {
                put("name", f.name)
                put("path", f.absolutePath)
                put("isDir", f.isDirectory)
                put("size", if (f.isFile) f.length() else 0L)
            })
        }
        return JSONObject().apply {
            put("ok", true)
            put("path", dir.absolutePath)
            put("parent", dir.parent ?: dir.absolutePath)
            put("entries", entries)
            put("mediaCount", countMediaFiles(dir))
        }
    }

    private fun sendJson(out: OutputStream, status: Int, obj: JSONObject) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val reason = if (status == 200) "OK" else if (status == 400) "Bad Request" else "Error"
        val hdr = "HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun parseJson(raw: String): JSONObject {
        if (raw.isBlank()) return JSONObject()
        return try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val out = mutableMapOf<String, String>()
        for (p in qs.split('&')) {
            val eq = p.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(p.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(p.substring(eq + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun readLineCrLf(inp: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val c = inp.read()
            if (c < 0) return if (baos.size() == 0) null else String(baos.toByteArray(), Charsets.ISO_8859_1)
            if (c == '\n'.code) {
                val bytes = baos.toByteArray()
                val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.ISO_8859_1)
            }
            baos.write(c)
            prev = c
        }
    }

    private fun readExact(inp: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = inp.read(buf, off, count - off)
            if (n < 0) throw java.io.EOFException()
            off += n
        }
        return buf
    }

    private fun skipExact(ins: InputStream, bytesToSkip: Long) {
        var rem = bytesToSkip
        val scratch = ByteArray(8192)
        while (rem > 0) {
            val skipped = ins.skip(rem)
            if (skipped > 0) {
                rem -= skipped
            } else {
                val r = ins.read(scratch, 0, minOf(scratch.size.toLong(), rem).toInt())
                if (r < 0) break
                rem -= r
            }
        }
    }

    private fun copyFixed(ins: InputStream, out: OutputStream, len: Long) {
        var rem = len
        val buf = ByteArray(16384)
        while (rem > 0) {
            val r = ins.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (r < 0) break
            out.write(buf, 0, r)
            rem -= r
        }
    }

    private class WsClient(private val sock: Socket, private val out: OutputStream) {
        @Volatile var open = true
        private val writeLock = Any()

        fun sendText(payload: ByteArray) = sendFrame(0x01, payload)
        fun sendPong(payload: ByteArray) = sendFrame(0x0A, payload)

        private fun sendFrame(opcode: Int, payload: ByteArray) {
            if (!open) return
            synchronized(writeLock) {
                if (!open) return
                try {
                    val len = payload.size
                    val hdr = when {
                        len < 126 -> byteArrayOf((0x80 or opcode).toByte(), len.toByte())
                        len < 65536 -> byteArrayOf(
                            (0x80 or opcode).toByte(),
                            126.toByte(),
                            ((len ushr 8) and 0xFF).toByte(),
                            (len and 0xFF).toByte()
                        )
                        else -> byteArrayOf(
                            (0x80 or opcode).toByte(),
                            127.toByte(),
                            0, 0, 0, 0,
                            ((len ushr 24) and 0xFF).toByte(),
                            ((len ushr 16) and 0xFF).toByte(),
                            ((len ushr 8) and 0xFF).toByte(),
                            (len and 0xFF).toByte()
                        )
                    }
                    out.write(hdr)
                    out.write(payload)
                    out.flush()
                } catch (_: Throwable) {
                    close()
                }
            }
        }

        fun close() {
            open = false
            try { sock.close() } catch (_: Throwable) {}
        }
    }
}
