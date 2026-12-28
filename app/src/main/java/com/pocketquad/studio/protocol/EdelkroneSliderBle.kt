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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native Android 8.1+ BLE GATT driver for Edelkrone SliderONE V2 / V3 / V2 Pro.
 * Handles discovery, CCCD notifications, sequential writes, manual jog, numeric move,
 * and timed S-curve A->B trajectories matching PC edelkrone_bridge.py.
 */
@SuppressLint("MissingPermission")
class EdelkroneSliderBle(private val context: Context) {

    companion object {
        val SERVICE_UUIDS = listOf(
            UUID.fromString("4baee7eb-2122-4502-98e9-1ee792bd5577"), // SliderONE V2
            UUID.fromString("4baee7eb-2122-4502-98e9-1ee792bd5595"), // SliderONE V3
            UUID.fromString("4baee7eb-2122-4502-98e9-1ee792bd5578")  // SliderONE V2 Pro
        )
        val DATA_WRITE_UUID: UUID = UUID.fromString("5a861ccb-687b-459a-af01-347792f07a0c")
        val DATA_READ_UUID: UUID = UUID.fromString("c2720639-bdfc-4b8e-896d-b5bea0479976")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun buildPacket(body: IntArray): ByteArray {
            val len = body.size + 1
            val out = ByteArray(len + 2)
            out[0] = (len and 0xFF).toByte()
            var sum = len and 0xFF
            for (i in body.indices) {
                val b = body[i] and 0xFF
                out[i + 1] = b.toByte()
                sum += b
            }
            out[len] = ((sum ushr 8) and 0xFF).toByte()
            out[len + 1] = (sum and 0xFF).toByte()
            return out
        }

        fun buildStatusGet(): ByteArray = buildPacket(intArrayOf(15))
        fun buildVersionGet(): ByteArray = buildPacket(intArrayOf(14))
        fun buildAbortMotion(): ByteArray = buildPacket(intArrayOf(12))

        fun buildManualSlide(xSpd: Double, yKf: Double = 0.9): ByteArray {
            val x = (xSpd.coerceIn(-1.0, 1.0) * 32000.0).roundToInt()
            val y = (yKf.coerceIn(-1.0, 1.0) * 32000.0).roundToInt()
            return buildPacket(
                intArrayOf(
                    13,
                    (x ushr 8) and 0xFF, x and 0xFF,
                    (y ushr 8) and 0xFF, y and 0xFF
                )
            )
        }

        fun buildNumericMove(cm: Double): ByteArray {
            val um = (cm * 1000.0).roundToInt()
            return buildPacket(
                intArrayOf(
                    42,
                    (um ushr 24) and 0xFF, (um ushr 16) and 0xFF,
                    (um ushr 8) and 0xFF, um and 0xFF
                )
            )
        }

        fun evalCurve(uRaw: Double, easing: String): Pair<Double, Double> {
            val u = uRaw.coerceIn(0.0, 1.0)
            return when (easing) {
                "linear" -> u to 1.0
                "sine" -> (0.5 * (1.0 - cos(Math.PI * u))) to (0.5 * Math.PI * sin(Math.PI * u))
                "ease_in" -> (u * u * u) to (3.0 * u * u)
                "ease_out" -> {
                    val inv = 1.0 - u
                    (1.0 - inv * inv * inv) to (3.0 * inv * inv)
                }
                else -> {
                    val inv = 1.0 - u
                    (u * u * u * (10.0 + u * (-15.0 + 6.0 * u))) to (30.0 * u * u * inv * inv)
                }
            }
        }
    }

    data class ScannedSlider(
        val name: String,
        val mac: String,
        val rssi: Int,
        val device: BluetoothDevice
    )

    data class SliderState(
        var connected: Boolean = false,
        var connecting: Boolean = false,
        var isSimulator: Boolean = true,
        var name: String = "SliderONE V2",
        var mac: String? = null,
        var firmware: String? = null,
        var battery: Int = 100,
        var moving: Boolean = false,
        var slideCm: Double = 0.0,
        var railLengthCm: Double = 20.0,
        var speedPct: Int = 50,
        var syncWithMotion: Boolean = true,
        var reconnecting: Boolean = false,
        var reconnectAttempt: Int = 0,
        var error: String? = null,
        var scanned: List<ScannedSlider> = emptyList()
    )

    val state = SliderState()
    var onStateChanged: (() -> Unit)? = null
    var onLog: ((String, String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeInFlight = false
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var pollFuture: ScheduledFuture<*>? = null

    private var simVel = 0.0
    private var simTargetCm: Double? = null
    private var abRunStartMs = 0L
    private var abStartCm = 0.0
    private var abEndCm = 12.0
    private var abDurationSec = 15.0
    private var abEasing = "quintic"
    private var abActive = false
    private val maxCmPerSec = 2.15

    init {
        pollFuture = exec.scheduleAtFixedRate({ tick() }, 60, 60, TimeUnit.MILLISECONDS)
    }

    fun destroy() {
        pollFuture?.cancel(false)
        disconnect()
        exec.shutdownNow()
    }

    fun setDemoMode(enabled: Boolean) {
        if (!state.isSimulator && state.connected) return
        if (enabled) {
            state.isSimulator = true
            state.connected = true
            state.connecting = false
            state.name = "SliderONE V2 (Demo)"
            state.mac = "DEMO:C4:4F:33:6F:32:0D"
            state.firmware = "0.75-sim"
            state.battery = 96
            state.error = null
        } else if (state.isSimulator) {
            simVel = 0.0
            simTargetCm = null
            abActive = false
            state.connected = false
            state.moving = false
        }
        notifyState()
    }

    private fun adapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasBlePermissions(): Boolean {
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
        } else true
    }

    private fun safeDeviceName(dev: BluetoothDevice): String? {
        if (!hasBleConnectPerm()) return null
        return try { dev.name } catch (_: SecurityException) { null } catch (_: Throwable) { null }
    }

    fun scan(durationMs: Long = 3500L, onDone: (() -> Unit)? = null) {
        if (!hasBlePermissions()) {
            state.error = "Bluetooth / Konum izni verilmedi"
            notifyState()
            onDone?.invoke()
            return
        }
        val bt = adapter()
        val scanner = bt?.bluetoothLeScanner
        if (bt == null || !bt.isEnabled || scanner == null) {
            state.error = "Bluetooth kapali"
            notifyState()
            onDone?.invoke()
            return
        }
        val found = linkedMapOf<String, ScannedSlider>()
        state.error = null
        notifyState()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                try {
                    val dev = result.device ?: return
                    val nm = result.scanRecord?.deviceName ?: safeDeviceName(dev) ?: ""
                    val uuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
                    val matches = nm.contains("Sldr", ignoreCase = true) ||
                        nm.contains("Slider", ignoreCase = true) ||
                        uuids.any { it in SERVICE_UUIDS }
                    if (!matches) return
                    found[dev.address] = ScannedSlider(
                        name = if (nm.isNotBlank()) nm else "SliderONE V2",
                        mac = dev.address,
                        rssi = result.rssi,
                        device = dev
                    )
                } catch (_: Throwable) {
                }
            }
        }
        try {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(null, settings, cb)
            main.postDelayed({
                try { scanner.stopScan(cb) } catch (_: Throwable) {}
                state.scanned = found.values.sortedByDescending { it.rssi }
                notifyState()
                onDone?.invoke()
            }, durationMs)
        } catch (e: Throwable) {
            state.error = "Tarama hatasi: ${e.message}"
            notifyState()
            onDone?.invoke()
        }
    }

    fun connect(mac: String? = null) {
        if (!hasBleConnectPerm()) {
            state.connecting = false
            state.error = "Bluetooth baglanti izni verilmedi"
            notifyState()
            return
        }
        val picked = if (mac != null) state.scanned.firstOrNull { it.mac == mac } else state.scanned.firstOrNull()
        val bt = adapter()
        val device = picked?.device ?: mac?.let {
            try { bt?.getRemoteDevice(it) } catch (_: Throwable) { null }
        }
        if (device == null) {
            scan(3000L) {
                val first = state.scanned.firstOrNull()
                if (first != null) connectDevice(first.device, first.name)
                else {
                    state.connecting = false
                    state.error = "SliderONE bulunamadi (acik oldugundan emin olun)"
                    notifyState()
                }
            }
            return
        }
        connectDevice(device, picked?.name ?: safeDeviceName(device) ?: "SliderONE V2")
    }

    private fun connectDevice(device: BluetoothDevice, displayName: String) {
        disconnect()
        state.connecting = true
        state.isSimulator = false
        state.name = displayName
        state.mac = device.address
        state.error = null
        notifyState()

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_DISCONNECTED) {
                        state.connected = false
                        state.connecting = false
                        state.moving = false
                        state.error = "Baglanti koptu ($status)"
                        notifyState()
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        g.discoverServices()
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        state.connected = false
                        state.connecting = false
                        state.moving = false
                        notifyState()
                    }
                } catch (t: Throwable) {
                    state.connected = false
                    state.connecting = false
                    state.moving = false
                    state.error = "Slider BLE hatasi: ${t.message}"
                    notifyState()
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        state.connecting = false
                        state.error = "Servis kesfi hatasi"
                        notifyState()
                        return
                    }
                    var wChar: BluetoothGattCharacteristic? = null
                    var rChar: BluetoothGattCharacteristic? = null
                    for (svc in g.services) {
                        svc.getCharacteristic(DATA_WRITE_UUID)?.let { wChar = it }
                        svc.getCharacteristic(DATA_READ_UUID)?.let { rChar = it }
                    }
                    if (wChar == null || rChar == null) {
                        state.connecting = false
                        state.error = "Edelkrone DATA servisi bulunamadi"
                        notifyState()
                        return
                    }
                    writeChar = wChar
                    g.setCharacteristicNotification(rChar, true)
                    val desc = rChar?.getDescriptor(CCCD_UUID)
                    if (desc != null) {
                        if (Build.VERSION.SDK_INT >= 33) {
                            g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            g.writeDescriptor(desc)
                        }
                    } else {
                        markBleReady()
                    }
                } catch (t: Throwable) {
                    state.connecting = false
                    state.error = "Servis/CCCD hatasi: ${t.message}"
                    notifyState()
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                markBleReady()
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                synchronized(writeQueue) {
                    writeInFlight = false
                    drainNextWriteLocked()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                characteristic.value?.let { handleReply(it) }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                handleReply(value)
            }
        }

        gatt = try {
            if (Build.VERSION.SDK_INT >= 23) {
                device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, cb)
            }
        } catch (t: Throwable) {
            state.connecting = false
            state.error = "Slider BLE baglanamadi: ${t.message}"
            notifyState()
            null
        }
    }

    private fun markBleReady() {
        state.connected = true
        state.connecting = false
        state.error = null
        enqueueBle(buildVersionGet())
        enqueueBle(buildStatusGet())
        onLog?.invoke("SLIDER:BLE", "Baglandi: ${state.name} (${state.mac})")
        notifyState()
    }

    fun disconnect() {
        abActive = false
        simVel = 0.0
        simTargetCm = null
        try { gatt?.disconnect(); gatt?.close() } catch (_: Throwable) {}
        gatt = null
        writeChar = null
        synchronized(writeQueue) {
            writeQueue.clear()
            writeInFlight = false
        }
        state.connected = false
        state.connecting = false
        state.moving = false
        notifyState()
    }

    fun jog(dir: Int) {
        abActive = false
        simTargetCm = null
        val mag = (state.speedPct / 100.0).coerceIn(0.05, 1.0) * dir.coerceIn(-1, 1)
        if (!state.connected) return
        if (state.isSimulator) {
            simVel = mag
            state.moving = (dir != 0)
            notifyState()
        } else {
            enqueueBle(buildManualSlide(mag))
            state.moving = (dir != 0)
            notifyState()
        }
    }

    fun stop() {
        abActive = false
        simVel = 0.0
        simTargetCm = null
        state.moving = false
        if (state.connected && !state.isSimulator) {
            enqueueBle(buildAbortMotion())
        }
        notifyState()
    }

    fun moveTo(targetCm: Double) {
        val clamped = targetCm.coerceIn(0.0, state.railLengthCm)
        abActive = false
        simVel = 0.0
        if (!state.connected) return
        if (state.isSimulator) {
            simTargetCm = clamped
            state.moving = true
        } else {
            enqueueBle(buildNumericMove(clamped))
            state.moving = true
        }
        notifyState()
    }

    fun moveAB(startCm: Double, endCm: Double, durationSec: Double, easing: String = "quintic") {
        if (!state.connected) return
        abStartCm = state.slideCm
        abEndCm = endCm.coerceIn(0.0, state.railLengthCm)
        abDurationSec = durationSec.coerceAtLeast(1.0)
        abEasing = easing
        abRunStartMs = System.currentTimeMillis()
        abActive = true
        state.moving = true
        notifyState()
    }

    private fun tick() {
        if (!state.connected) return
        val dt = 0.06
        if (abActive) {
            val elapsed = (System.currentTimeMillis() - abRunStartMs) / 1000.0
            val u = (elapsed / abDurationSec).coerceIn(0.0, 1.0)
            val (posFrac, velMult) = evalCurve(u, abEasing)
            val travel = abEndCm - abStartCm
            if (u >= 1.0) {
                abActive = false
                state.moving = false
                if (state.isSimulator) {
                    state.slideCm = abEndCm
                } else {
                    enqueueBle(buildAbortMotion())
                }
                notifyState()
                return
            }
            if (state.isSimulator) {
                state.slideCm = abStartCm + travel * posFrac
                notifyState()
            } else {
                val targetNow = abStartCm + travel * posFrac
                val errCm = targetNow - state.slideCm
                val vFF = (travel / abDurationSec) * velMult
                val norm = ((vFF + errCm * 1.4) / maxCmPerSec).coerceIn(-1.0, 1.0)
                if (abs(norm) > 0.005) {
                    enqueueBle(buildManualSlide(norm))
                }
            }
            return
        }

        if (state.isSimulator) {
            val tgt = simTargetCm
            if (tgt != null) {
                val diff = tgt - state.slideCm
                val step = maxCmPerSec * (state.speedPct / 100.0) * dt
                if (abs(diff) <= step) {
                    state.slideCm = tgt
                    simTargetCm = null
                    state.moving = false
                } else {
                    state.slideCm += kotlin.math.sign(diff) * step
                }
                notifyState()
            } else if (abs(simVel) > 0.01) {
                state.slideCm = (state.slideCm + simVel * maxCmPerSec * dt).coerceIn(0.0, state.railLengthCm)
                notifyState()
            }
        } else {
            // Gentle 200ms status poll when connected to real BLE
            if ((System.currentTimeMillis() / 60L) % 4L == 0L) {
                enqueueBle(buildStatusGet())
            }
        }
    }

    private fun enqueueBle(pkt: ByteArray) {
        synchronized(writeQueue) {
            if (writeQueue.size > 6) writeQueue.removeFirst()
            writeQueue.addLast(pkt)
            if (!writeInFlight) drainNextWriteLocked()
        }
    }

    @Suppress("DEPRECATION")
    private fun drainNextWriteLocked() {
        val g = gatt ?: return
        val wc = writeChar ?: return
        val next = writeQueue.removeFirstOrNull() ?: return
        writeInFlight = true
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(wc, next, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                wc.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                wc.value = next
                g.writeCharacteristic(wc)
            }
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            writeInFlight = false
        }
    }

    private fun handleReply(raw: ByteArray) {
        if (raw.size < 4) return
        val cmdType = raw[0].toInt() and 0xFF
        if (cmdType == 1 && raw.size >= 4) {
            val maj = raw[2].toInt() and 0xFF
            val min = raw[3].toInt() and 0xFF
            state.firmware = "$maj.$min"
            notifyState()
            return
        }
        if (cmdType == 2 && raw.size >= 16) {
            val pad = if (raw.size <= 24) raw + ByteArray(25 - raw.size) else raw
            val stVal = pad[1].toInt() and 0xFF
            state.battery = (pad[2].toInt() and 0xFF).coerceIn(0, 100)
            val rawPos = ((pad[8].toInt() and 0xFF) shl 8) or (pad[9].toInt() and 0xFF)
            val relPos = (rawPos / 8000.0).coerceIn(0.0, 1.0)
            state.slideCm = (relPos * state.railLengthCm)
            state.moving = (stVal == 2 || stVal == 5 || stVal == 15)
            notifyState()
        }
    }

    private fun notifyState() {
        main.post { onStateChanged?.invoke() }
    }
}
