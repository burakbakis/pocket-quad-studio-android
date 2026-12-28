package com.pocketquad.studio.protocol

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.pocketquad.studio.studio.CrashReporter
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

object NetworkInterfaceHelper {
    fun isValidIpv4(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val parts = ip.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true } && !ip.startsWith("127.") && !ip.startsWith("169.254.")
    }

    @Suppress("DEPRECATION")
    fun localWiFiIPv4(context: Context): String? {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val net = cm?.activeNetwork
                val lp = if (net != null) cm.getLinkProperties(net) else null
                if (lp != null) {
                    val v4s = lp.linkAddresses.mapNotNull { it.address as? Inet4Address }
                        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    val site = v4s.firstOrNull { it.isSiteLocalAddress } ?: v4s.firstOrNull()
                    if (site?.hostAddress != null && isValidIpv4(site.hostAddress)) {
                        return site.hostAddress
                    }
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val ip = String.format(
                    "%d.%d.%d.%d",
                    ipInt and 0xFF,
                    (ipInt ushr 8) and 0xFF,
                    (ipInt ushr 16) and 0xFF,
                    (ipInt ushr 24) and 0xFF
                )
                if (isValidIpv4(ip)) return ip
            }
        } catch (_: Throwable) {
        }

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            var fallback: String? = null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (!isValidIpv4(host)) continue
                        if (iface.name.startsWith("wlan") || iface.name.startsWith("ap") || iface.name.startsWith("swlan") || iface.name.startsWith("eth")) {
                            return host
                        }
                        if (fallback == null) fallback = host
                    }
                }
            }
            return fallback
        } catch (_: Throwable) {
            return null
        }
    }
}

data class DiscoveredBleCamera(
    val address: String,
    val name: String,
    val model: String,
    val rssi: Int
)

data class BleProvisionResult(
    val ok: Boolean,
    val name: String,
    val model: String,
    val address: String,
    val acks: List<String>,
    val error: String?
)

/**
 * Pure Android 8.1+ (API 26+) BluetoothLeScanner + BluetoothGatt DUML provisioner.
 * Requests MTU 247, serializes chunked writes via onCharacteristicWrite, enables CCCD 0x2902
 * before writing, waits for 07/46 pairing approval when 07/45 returns 00 02, and holds BLE 4s.
 */
@SuppressLint("MissingPermission")
class DjiBleProvisioner(private val context: Context) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val main = Handler(Looper.getMainLooper())
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter

    @Volatile var isScanning = false
        private set
    val discovered = mutableListOf<DiscoveredBleCamera>()
    private val devicesMap = mutableMapOf<String, BluetoothDevice>()

    var onScanStateChanged: (() -> Unit)? = null
    var onDevicesUpdated: (() -> Unit)? = null
    var onDumlLog: ((String, ByteArray) -> Unit)? = null
    var onProvisionProgress: ((String) -> Unit)? = null

    private var scanCallback: ScanCallback? = null
    private var scanCompletion: ((List<DiscoveredBleCamera>) -> Unit)? = null
    private var scanStopRunnable: Runnable? = null
    private var lastListPushMs = 0L

    private var activeGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var negotiatedMtu = 23
    private var provisionCancelled = false

    private val writeQueue = ArrayDeque<ByteArray>()
    private var writingInFlight = false

    private var connectCallback: ((Boolean, String?) -> Unit)? = null
    private var connectTimeoutRunnable: Runnable? = null

    private var notifyWaiter: ((DumlCodec.Frame) -> Boolean)? = null
    private var ackHandler: ((DumlCodec.Frame?) -> Unit)? = null
    private var ackTimeoutRunnable: Runnable? = null
    private val rxStream = ByteArrayOutputStream()
    private var seq = 1

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasBleConnectPerm(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun safeDeviceName(dev: BluetoothDevice): String? {
        if (!hasBleConnectPerm()) return null
        return try {
            dev.name
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun scan(durationSec: Double = 4.0, completion: (List<DiscoveredBleCamera>) -> Unit) {
        CrashReporter.crumb("BLE.scan(hasPerm=${hasBlePermissions()})")
        if (!hasBlePermissions()) {
            isScanning = false
            onScanStateChanged?.invoke()
            completion(emptyList())
            return
        }
        val adp = adapter
        val scanner = adp?.bluetoothLeScanner
        if (adp == null || !adp.isEnabled || scanner == null) {
            completion(emptyList())
            return
        }

        stopScan()
        discovered.clear()
        isScanning = true
        scanCompletion = completion
        onScanStateChanged?.invoke()
        onDevicesUpdated?.invoke()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                try {
                    val dev = result.device ?: return
                    val name = result.scanRecord?.deviceName ?: safeDeviceName(dev) ?: return
                    val uuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
                    val matchesDji = uuids.contains(SERVICE_UUID) ||
                        name.contains("Osmo", ignoreCase = true) ||
                        name.contains("Pocket", ignoreCase = true) ||
                        name.contains("DJI", ignoreCase = true)
                    if (!matchesDji) return

                    main.post {
                        devicesMap[dev.address] = dev
                        val item = DiscoveredBleCamera(
                            address = dev.address,
                            name = name,
                            model = if (name.contains("P4", true) || name.contains("Pocket4", true)) "P4 PRO" else "P3",
                            rssi = result.rssi
                        )
                        val idx = discovered.indexOfFirst { it.address == item.address }
                        val isNew = idx < 0
                        if (isNew) discovered.add(item) else discovered[idx] = item

                        val now = System.currentTimeMillis()
                        if (isNew || (now - lastListPushMs) >= 450L) {
                            lastListPushMs = now
                            onDevicesUpdated?.invoke()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
        scanCallback = cb

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build())
        try {
            scanner.startScan(filters, settings, cb)
        } catch (_: Throwable) {
            try {
                scanner.startScan(cb)
            } catch (_: Throwable) {
                isScanning = false
                scanCallback = null
                scanCompletion = null
                onScanStateChanged?.invoke()
                completion(emptyList())
                return
            }
        }

        val r = Runnable { stopScan() }
        scanStopRunnable = r
        main.postDelayed(r, (durationSec * 1000).toLong())
    }

    fun stopScan() {
        scanStopRunnable?.let { main.removeCallbacks(it) }
        scanStopRunnable = null
        val cb = scanCallback
        scanCallback = null
        if (cb != null) {
            try {
                adapter?.bluetoothLeScanner?.stopScan(cb)
            } catch (_: Throwable) {
            }
        }
        isScanning = false
        onScanStateChanged?.invoke()
        val done = scanCompletion
        scanCompletion = null
        done?.invoke(discovered.toList())
    }

    private data class Step(
        val name: String,
        val pkt: ByteArray,
        val cmdSet: Int,
        val cmdId: Int,
        val timeoutMs: Long
    )

    fun provisionWifi(
        device: DiscoveredBleCamera,
        ssid: String,
        password: String,
        rtmpUrl: String,
        resolution: String = "720p",
        bitrateKbps: Int = 4000,
        fps: Int = 25,
        pin: String = "5160",
        completion: (BleProvisionResult) -> Unit
    ) {
        CrashReporter.crumb("BLE.provisionWifi(addr=${device.address}, res=$resolution, fps=$fps)")
        if (!hasBleConnectPerm()) {
            completion(BleProvisionResult(false, device.name, device.model, device.address, emptyList(), "Bluetooth baglanti izni (BLUETOOTH_CONNECT) verilmedi"))
            return
        }
        val addr = device.address.trim().uppercase()
        val btDev = devicesMap[addr] ?: devicesMap[device.address] ?: if (addr.isNotBlank()) {
            try { adapter?.getRemoteDevice(addr) } catch (_: Throwable) { null }
        } else null
        if (btDev == null) {
            completion(BleProvisionResult(false, device.name, device.model, device.address, emptyList(), "BLE cihazi bulunamadi"))
            return
        }

        stopScan()
        rxStream.reset()
        writeQueue.clear()
        writingInFlight = false
        writeChar = null
        notifyChar = null
        negotiatedMtu = 23
        provisionCancelled = false
        onProvisionProgress?.invoke("BLE GATT baglantisi kuruluyor...")

        connectAndDiscover(btDev) { ready, errMsg ->
            if (!ready || writeChar == null) {
                closeGatt()
                completion(BleProvisionResult(false, device.name, device.model, device.address, emptyList(), errMsg ?: "FFF0/FFF4/FFF5 acilamadi"))
                return@connectAndDiscover
            }

            val steps = listOf(
                Step("SetPairingPIN", DumlCodec.buildPairingPinPacket(pin = pin, seq = nextSeq()), DumlCodec.CmdSet.WIFI, 0x45, 5000L),
                Step("PrepareStage1", DumlCodec.buildPrepareStreamStage1Packet(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0xE1, 4500L),
                Step("PrepareStage2", DumlCodec.buildPrepareStreamStage2Packet(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0x8E, 4500L),
                Step("ConnectToWiFi", DumlCodec.buildWifiConnectPacket(ssid, password, nextSeq()), DumlCodec.CmdSet.WIFI, 0x47, 24000L),
                Step("ConfigureStreaming", DumlCodec.buildConfigureStreamingPacket(rtmpUrl, bitrateKbps, fps, resolution, nextSeq()), DumlCodec.CmdSet.TRANSCODER, 0x78, 5500L),
                Step("StartLiveStream", DumlCodec.buildStartLiveStreamPacket(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0x8E, 5500L)
            )
            runSteps(0, steps, mutableListOf(), device, wifiError = null, completion = completion)
        }
    }

    fun cancelProvisioning() {
        provisionCancelled = true
        ackTimeoutRunnable?.let { main.removeCallbacks(it) }
        ackTimeoutRunnable = null
        notifyWaiter = null
        ackHandler = null
        finishDiscovery(false, "Kullanici iptal etti")
        closeGatt()
    }

    private fun runSteps(
        idx: Int,
        steps: List<Step>,
        acks: MutableList<String>,
        device: DiscoveredBleCamera,
        wifiError: String?,
        completion: (BleProvisionResult) -> Unit
    ) {
        if (provisionCancelled) {
            closeGatt()
            completion(BleProvisionResult(false, device.name, device.model, device.address, acks, "Iptal edildi"))
            return
        }
        if (idx >= steps.size) {
            if (wifiError != null) {
                closeGatt()
                completion(BleProvisionResult(false, device.name, device.model, device.address, acks, wifiError))
                return
            }
            onProvisionProgress?.invoke("Pocket 3 RTMP baglantisi baslatiliyor (3.5 sn bekleniyor)...")
            main.postDelayed({
                closeGatt()
                completion(BleProvisionResult(true, device.name, device.model, device.address, acks, null))
            }, 3500L)
            return
        }

        val step = steps[idx]
        CrashReporter.crumb("BLE.step[${idx + 1}/${steps.size}]:${step.name}")
        onProvisionProgress?.invoke("Adim ${idx + 1}/${steps.size}: ${step.name}")
        onDumlLog?.invoke("BLE TX: ${step.name}", step.pkt)

        waitForReply(step.cmdSet, step.cmdId, requireAck = true, timeoutMs = step.timeoutMs) { reply ->
            var nextWifiError = wifiError
            if (reply != null) {
                val hex = DumlCodec.formatHex(reply.payload)
                acks.add("${step.name}:$hex")
                onDumlLog?.invoke("BLE RX: ${step.name} OK", reply.payload)

                if (step.cmdSet == DumlCodec.CmdSet.WIFI && step.cmdId == 0x45 &&
                    reply.payload.size >= 2 && (reply.payload[1].toInt() and 0xFF) == 0x02
                ) {
                    onProvisionProgress?.invoke("Pocket 3 ekranindan baglantiyi ONAYLAYIN...")
                    waitForReply(DumlCodec.CmdSet.WIFI, 0x46, requireAck = false, timeoutMs = 12000L) { appr ->
                        if (appr != null) {
                            onDumlLog?.invoke("BLE RX: Pairing Onaylandi (07/46)", byteArrayOf(0x00))
                        } else {
                            onDumlLog?.invoke("BLE RX: 07/46 onay zaman asimi", ByteArray(0))
                        }
                        main.postDelayed({ runSteps(idx + 1, steps, acks, device, nextWifiError, completion) }, 150L)
                    }
                    return@waitForReply
                }

                if (step.name == "PrepareStage1" && reply.payload.isNotEmpty() && (reply.payload[0].toInt() and 0xFF) != 0x00) {
                    val stopPkt = DumlCodec.buildStopLiveStreamPacket(nextSeq())
                    onDumlLog?.invoke("BLE TX: StopLiveStream retry", stopPkt)
                    enqueueWrite(stopPkt)
                    main.postDelayed({ runSteps(idx + 1, steps, acks, device, nextWifiError, completion) }, 300L)
                    return@waitForReply
                }

                if (step.cmdSet == DumlCodec.CmdSet.WIFI && step.cmdId == 0x47) {
                    val nonZero = reply.payload.any { it.toInt() != 0 }
                    if (nonZero) {
                        nextWifiError = "Kamera Wi-Fi agina baglanamadi (${DumlCodec.formatHex(reply.payload)}). Sifreyi ve 2.4/5GHz kanalini kontrol edin."
                    }
                }
            } else {
                acks.add("${step.name}:TIMEOUT")
                onDumlLog?.invoke("BLE RX: ${step.name} TIMEOUT", ByteArray(0))
                if (step.name == "PrepareStage1") {
                    val stopPkt = DumlCodec.buildStopLiveStreamPacket(nextSeq())
                    enqueueWrite(stopPkt)
                }
                if (step.cmdSet == DumlCodec.CmdSet.WIFI && step.cmdId == 0x47) {
                    nextWifiError = "Wi-Fi baglanti yaniti zaman asimina ugradi (07/47 TIMEOUT)."
                }
            }
            main.postDelayed({ runSteps(idx + 1, steps, acks, device, nextWifiError, completion) }, 150L)
        }

        enqueueWrite(step.pkt)
    }

    private fun nextSeq(): Int {
        val cur = seq
        seq = (seq + 1) and 0xFFFF
        if (seq == 0) seq = 1
        return cur
    }

    private var gattConnectAttempt = 0

    private fun connectAndDiscover(device: BluetoothDevice, completion: (Boolean, String?) -> Unit) {
        connectCallback = completion
        gattConnectAttempt = 0
        startConnectGatt(device)
    }

    private fun startConnectGatt(device: BluetoothDevice) {
        CrashReporter.crumb("BLE.startConnectGatt(${device.address})")
        connectTimeoutRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable { finishDiscovery(false, "BLE baglanti zaman asimi") }
        connectTimeoutRunnable = r
        main.postDelayed(r, 12000L)
        if (!hasBleConnectPerm()) {
            finishDiscovery(false, "Bluetooth baglanti izni (BLUETOOTH_CONNECT) verilmedi")
            return
        }
        activeGatt = try {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (se: SecurityException) {
            finishDiscovery(false, "Bluetooth izni eksik: ${se.message}")
            return
        } catch (t: Throwable) {
            finishDiscovery(false, "BLE connectGatt hatasi: ${t.message}")
            return
        }
        if (activeGatt == null) {
            finishDiscovery(false, "BLE GATT baslatilamadi")
        }
    }

    private fun enqueueWrite(data: ByteArray) {
        val gatt = activeGatt ?: return
        val ch = writeChar ?: return
        val chunkLimit = maxOf(20, negotiatedMtu - 3)
        var off = 0
        while (off < data.size) {
            val end = minOf(off + chunkLimit, data.size)
            writeQueue.addLast(data.copyOfRange(off, end))
            off = end
        }
        pumpWriteQueue(gatt, ch)
    }

    @Suppress("DEPRECATION")
    private fun pumpWriteQueue(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (writingInFlight) return
        val next = writeQueue.removeFirstOrNull() ?: return
        writingInFlight = true
        val wt = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val started = try {
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(ch, next, wt) == BluetoothStatusCodes.SUCCESS
            } else {
                ch.writeType = wt
                ch.value = next
                gatt.writeCharacteristic(ch)
            }
        } catch (_: Throwable) {
            false
        }
        if (!started) {
            writingInFlight = false
        }
    }

    private fun waitForReply(cmdSet: Int, cmdId: Int, requireAck: Boolean, timeoutMs: Long, completion: (DumlCodec.Frame?) -> Unit) {
        ackTimeoutRunnable?.let { main.removeCallbacks(it) }
        ackHandler = completion
        notifyWaiter = { frame ->
            frame.cmdSet == cmdSet && frame.cmdId == cmdId && (!requireAck || (frame.cmdType and 0x80) != 0)
        }
        val r = Runnable {
            val pending = ackHandler ?: return@Runnable
            ackHandler = null
            notifyWaiter = null
            pending(null)
        }
        ackTimeoutRunnable = r
        main.postDelayed(r, timeoutMs)
    }

    private fun finishDiscovery(ok: Boolean, error: String?) {
        connectTimeoutRunnable?.let { main.removeCallbacks(it) }
        connectTimeoutRunnable = null
        val done = connectCallback
        connectCallback = null
        done?.invoke(ok, error)
    }

    private fun closeGatt() {
        val g = activeGatt
        activeGatt = null
        writeQueue.clear()
        writingInFlight = false
        if (g != null) {
            try {
                g.disconnect()
                g.close()
            } catch (_: Throwable) {
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                try {
                    CrashReporter.crumb("BLE.gattState(status=$status, state=$newState)")
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        val mtuOk = try { gatt.requestMtu(247) } catch (_: Throwable) { false }
                        if (!mtuOk) {
                            if (!gatt.discoverServices()) {
                                finishDiscovery(false, "BLE servis kesfi baslatilamadi")
                            }
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        if (gatt === activeGatt) {
                            val dev = gatt.device
                            val stillConnecting = connectCallback != null
                            closeGatt()
                            if (stillConnecting && status == 133 && gattConnectAttempt == 0 && !provisionCancelled && dev != null) {
                                gattConnectAttempt += 1
                                main.postDelayed({
                                    if (!provisionCancelled && connectCallback != null) startConnectGatt(dev)
                                }, 450L)
                                return@post
                            }
                            finishDiscovery(false, "BLE baglantisi koptu (status=$status)")
                            val pending = ackHandler
                            if (pending != null) {
                                ackTimeoutRunnable?.let { main.removeCallbacks(it) }
                                ackTimeoutRunnable = null
                                ackHandler = null
                                notifyWaiter = null
                                pending(null)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    closeGatt()
                    finishDiscovery(false, "BLE baglanti hatasi: ${t.message}")
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                try {
                    if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                        negotiatedMtu = mtu
                    }
                    if (!gatt.discoverServices()) {
                        finishDiscovery(false, "BLE servis kesfi baslatilamadi")
                    }
                } catch (t: Throwable) {
                    finishDiscovery(false, "BLE servis hatasi: ${t.message}")
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            main.post {
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finishDiscovery(false, "Servis kesfi basarisiz ($status)")
                        return@post
                    }
                    val svc = gatt.getService(SERVICE_UUID)
                    if (svc == null) {
                        finishDiscovery(false, "0xFFF0 servisi bulunamadi")
                        return@post
                    }
                    writeChar = svc.getCharacteristic(WRITE_UUID)
                    notifyChar = svc.getCharacteristic(NOTIFY_UUID)
                    if (writeChar == null) {
                        finishDiscovery(false, "0xFFF5 karakteristigi yok")
                        return@post
                    }
                    val nCh = notifyChar
                    if (nCh != null) {
                        gatt.setCharacteristicNotification(nCh, true)
                        val desc = nCh.getDescriptor(CCCD_UUID)
                        if (desc != null) {
                            if (Build.VERSION.SDK_INT >= 33) {
                                gatt.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            } else {
                                @Suppress("DEPRECATION")
                                desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                @Suppress("DEPRECATION")
                                gatt.writeDescriptor(desc)
                            }
                        } else {
                            main.postDelayed({ finishDiscovery(true, null) }, 350L)
                        }
                    } else {
                        finishDiscovery(true, null)
                    }
                } catch (t: Throwable) {
                    finishDiscovery(false, "BLE karakteristigi hatasi: ${t.message}")
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                try {
                    if (descriptor.uuid == CCCD_UUID) {
                        main.postDelayed({ finishDiscovery(true, null) }, 350L)
                    }
                } catch (_: Throwable) {
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                try {
                    writingInFlight = false
                    val ch = writeChar ?: return@post
                    pumpWriteQueue(gatt, ch)
                } catch (_: Throwable) {
                    writingInFlight = false
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val chunk = characteristic.value ?: return
            handleNotifyBytes(chunk)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotifyBytes(value)
        }

        private fun handleNotifyBytes(chunk: ByteArray) {
            main.post {
                try {
                    rxStream.write(chunk)
                    val all = rxStream.toByteArray()
                    val frames = DumlCodec.scanFrames(all)
                    if (frames.isNotEmpty()) {
                        rxStream.reset()
                    } else if (all.size > 2048) {
                        rxStream.reset()
                    }
                    for (frame in frames) {
                        if (frame.cmdSet == DumlCodec.CmdSet.WIFI && frame.cmdId == 0x46 && (frame.cmdType and 0x80) == 0) {
                            val ack = DumlCodec.buildPacket(
                                target = DumlCodec.Subsystem.WIFI,
                                seq = frame.seq,
                                cmdType = 0x80,
                                cmdSet = DumlCodec.CmdSet.WIFI,
                                cmdId = 0x46,
                                payload = byteArrayOf(0x00)
                            )
                            enqueueWrite(ack)
                        }
                        val waiter = notifyWaiter
                        val pending = ackHandler
                        if (waiter != null && pending != null && waiter(frame)) {
                            ackTimeoutRunnable?.let { main.removeCallbacks(it) }
                            ackTimeoutRunnable = null
                            ackHandler = null
                            notifyWaiter = null
                            pending(frame)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }
}
