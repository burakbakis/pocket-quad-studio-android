package com.pocketquad.studio.protocol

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
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

object NetworkInterfaceHelper {
    fun localWiFiIPv4(context: Context): String? {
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
                if (ip != "0.0.0.0" && !ip.startsWith("169.254.")) return ip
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
                        if (host.startsWith("169.254.")) continue
                        if (iface.name.startsWith("wlan")) return host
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

    fun scan(durationSec: Double = 4.0, completion: (List<DiscoveredBleCamera>) -> Unit) {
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
                val dev = result.device ?: return
                val name = result.scanRecord?.deviceName ?: dev.name ?: return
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
        val btDev = devicesMap[device.address] ?: adapter?.getRemoteDevice(device.address)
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
                Step("PrepareStage1", DumlCodec.buildPrepareStreamStage1Packet(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0xE1, 4000L),
                Step("PrepareStage2", DumlCodec.buildPrepareStreamStage2Packet(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0x8E, 4000L),
                Step("ConnectToWiFi", DumlCodec.buildWifiConnectPacket(ssid, password, nextSeq()), DumlCodec.CmdSet.WIFI, 0x47, 14000L),
                Step("ConfigureStreaming", DumlCodec.buildConfigureStreamingPacket(rtmpUrl, bitrateKbps, fps, resolution, nextSeq()), DumlCodec.CmdSet.TRANSCODER, 0x78, 5000L),
                Step("StartLiveStream", DumlCodec.buildStartLiveStreamPacket(seq = nextSeq()), DumlCodec.CmdSet.SETTINGS, 0x8E, 5000L)
            )
            runSteps(0, steps, mutableListOf(), device, completion)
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
        completion: (BleProvisionResult) -> Unit
    ) {
        if (provisionCancelled) {
            closeGatt()
            completion(BleProvisionResult(false, device.name, device.model, device.address, acks, "Iptal edildi"))
            return
        }
        if (idx >= steps.size) {
            onProvisionProgress?.invoke("Pocket 3 RTMP baglantisi baslatiliyor (4 sn bekleniyor)...")
            main.postDelayed({
                closeGatt()
                completion(BleProvisionResult(true, device.name, device.model, device.address, acks, null))
            }, 4000L)
            return
        }

        val step = steps[idx]
        onProvisionProgress?.invoke("Adim ${idx + 1}/${steps.size}: ${step.name}")
        onDumlLog?.invoke("BLE TX: ${step.name}", step.pkt)

        waitForReply(step.cmdSet, step.cmdId, requireAck = true, timeoutMs = step.timeoutMs) { reply ->
            if (reply != null) {
                acks.add("${step.name}:${DumlCodec.formatHex(reply.payload)}")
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
                        main.postDelayed({ runSteps(idx + 1, steps, acks, device, completion) }, 150L)
                    }
                    return@waitForReply
                }
            } else {
                acks.add("${step.name}:TIMEOUT")
                onDumlLog?.invoke("BLE RX: ${step.name} TIMEOUT", ByteArray(0))
            }
            main.postDelayed({ runSteps(idx + 1, steps, acks, device, completion) }, 150L)
        }

        enqueueWrite(step.pkt)
    }

    private fun nextSeq(): Int {
        val cur = seq
        seq = (seq + 1) and 0xFFFF
        if (seq == 0) seq = 1
        return cur
    }

    private fun connectAndDiscover(device: BluetoothDevice, completion: (Boolean, String?) -> Unit) {
        connectCallback = completion
        val r = Runnable { finishDiscovery(false, "BLE baglanti zaman asimi") }
        connectTimeoutRunnable = r
        main.postDelayed(r, 12000L)

        activeGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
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

    private fun pumpWriteQueue(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (writingInFlight) return
        val next = writeQueue.removeFirstOrNull() ?: return
        writingInFlight = true
        ch.writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        ch.value = next
        if (!gatt.writeCharacteristic(ch)) {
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
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (!gatt.requestMtu(247)) {
                        gatt.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (gatt === activeGatt) {
                        closeGatt()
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
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                    negotiatedMtu = mtu
                }
                gatt.discoverServices()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            main.post {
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
                        desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(desc)
                    } else {
                        main.postDelayed({ finishDiscovery(true, null) }, 350L)
                    }
                } else {
                    finishDiscovery(true, null)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (descriptor.uuid == CCCD_UUID) {
                    main.postDelayed({ finishDiscovery(true, null) }, 350L)
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                writingInFlight = false
                val ch = writeChar ?: return@post
                pumpWriteQueue(gatt, ch)
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val chunk = characteristic.value ?: return
            main.post {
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
            }
        }
    }
}
