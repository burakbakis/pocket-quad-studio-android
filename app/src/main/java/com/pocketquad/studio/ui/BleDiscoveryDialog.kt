package com.pocketquad.studio.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.pocketquad.studio.protocol.DiscoveredBleCamera
import com.pocketquad.studio.studio.CameraStudioModel

class BleDiscoveryDialog(
    private val context: Context,
    private val studio: CameraStudioModel
) {
    private var dialog: AlertDialog? = null
    private var busy = false

    fun show() {
        studio.refreshHostIp()
        val prefs = context.getSharedPreferences("pqs_prefs", Context.MODE_PRIVATE)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B111C"))
            val p = dp(14)
            setPadding(p, p, p, p)
        }

        val ipLbl = TextView(context).apply {
            text = "Tablet Wi-Fi IP: ${studio.hostIp}"
            textSize = 13f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
        }

        val slotSpinner = Spinner(context).apply {
            adapter = makeDarkAdapter(context, listOf("Cam 1", "Cam 2", "Cam 3", "Cam 4"))
        }

        val qualitySpinner = Spinner(context).apply {
            adapter = makeDarkAdapter(
                context,
                listOf("720p • 4 Mbps (Tab A 2016 Onerilen)", "1080p • 8 Mbps", "1080p • 10 Mbps")
            )
        }

        val ssidInput = makeInput("Wi-Fi SSID (Tabletle ayni ag)", prefs.getString("wifi_ssid", "") ?: "")
        val passInput = makeInput("Wi-Fi Sifresi", prefs.getString("wifi_pass", "") ?: "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val manualIpInput = makeInput("Manuel Kamera IP (opsiyonel)", "")

        val scanBtn = Button(context).apply {
            text = "BLE Kameralari Tara (0xFFF0)"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0284C7"))
        }

        val statusLbl = TextView(context).apply {
            text = "Bluetooth taramasina hazir (Pocket 3 acik, Mimo kapali olsun)"
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(6), 0, dp(6))
        }

        val listRows = mutableListOf<String>()
        val listAdapter = makeDarkAdapter(context, listRows, textSizeSp = 13f)
        val listView = ListView(context).apply {
            adapter = listAdapter
            setBackgroundColor(Color.parseColor("#111B2B"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190))
        }

        fun refreshList() {
            listRows.clear()
            if (studio.ble.discovered.isEmpty()) {
                listRows.add("Henuz cihaz bulunamadi — BLE Tara butonuna basin")
            } else {
                studio.ble.discovered.forEach { d ->
                    listRows.add("${d.name} (${d.model}) • ${d.rssi} dBm  [Bagla]")
                }
            }
            listAdapter.notifyDataSetChanged()
        }

        studio.ble.onDevicesUpdated = { refreshList() }
        studio.ble.onScanStateChanged = {
            scanBtn.isEnabled = !studio.ble.isScanning && !busy
            scanBtn.text = if (studio.ble.isScanning) "Taraniyor..." else "BLE Kameralari Tara (0xFFF0)"
        }
        studio.ble.onProvisionProgress = { msg -> statusLbl.text = msg }

        scanBtn.setOnClickListener {
            statusLbl.text = "Android BLE 0xFFF0 taraniyor..."
            studio.ble.scan(4.0) { found ->
                statusLbl.text = "${found.size} DJI cihazi bulundu"
                refreshList()
            }
        }

        listView.setOnItemClickListener { _, _, pos, _ ->
            if (busy || pos >= studio.ble.discovered.size) return@setOnItemClickListener
            val dev: DiscoveredBleCamera = studio.ble.discovered[pos]
            val ssid = ssidInput.text.toString().trim()
            val pass = passInput.text.toString()
            val manualIp = manualIpInput.text.toString().trim()
            if (ssid.isEmpty()) {
                statusLbl.text = "HATA: Lutfen Wi-Fi SSID girin!"
                return@setOnItemClickListener
            }
            studio.refreshHostIp()
            ipLbl.text = "Tablet Wi-Fi IP: ${studio.hostIp}"
            if (!studio.hostIp.contains(".")) {
                statusLbl.text = "HATA: Tablet Wi-Fi IP alinamadi"
                return@setOnItemClickListener
            }

            prefs.edit().putString("wifi_ssid", ssid).putString("wifi_pass", pass).apply()

            val slotId = slotSpinner.selectedItemPosition + 1
            val qIdx = qualitySpinner.selectedItemPosition
            val res = if (qIdx == 0) "720p" else "1080p"
            val bitrate = when (qIdx) { 0 -> 4000; 2 -> 10000; else -> 8000 }

            busy = true
            scanBtn.isEnabled = false
            studio.rtmp.ensureListener(slotId)
            val rtmpUrl = studio.rtmp.rtmpUrl(studio.hostIp, slotId)
            statusLbl.text = "${dev.name} -> Cam $slotId baglaniyor ($rtmpUrl)..."

            studio.ble.provisionWifi(
                device = dev,
                ssid = ssid,
                password = pass,
                rtmpUrl = rtmpUrl,
                resolution = res,
                bitrateKbps = bitrate,
                fps = studio.syncedFps
            ) { result ->
                busy = false
                scanBtn.isEnabled = true
                if (result.error == "Kullanici iptal etti" || result.error == "Iptal edildi") {
                    statusLbl.text = "Iptal edildi"
                    return@provisionWifi
                }
                studio.connectRealCamera(slotId, dev.name, dev.model, manualIp.ifEmpty { null })
                val anyTimeout = result.acks.any { it.contains("TIMEOUT") }
                if (result.ok && !anyTimeout) {
                    statusLbl.text = "${dev.name} -> Cam $slotId hazir!"
                    dialog?.dismiss()
                } else {
                    statusLbl.text = result.error ?: "Tamamlandi (${result.acks.joinToString(" | ")})"
                }
            }
        }

        root.addView(ipLbl)
        root.addView(slotSpinner)
        root.addView(ssidInput)
        root.addView(passInput)
        root.addView(manualIpInput)
        root.addView(qualitySpinner)
        root.addView(scanBtn)
        root.addView(statusLbl)
        root.addView(listView)
        refreshList()

        val scroll = ScrollView(context).apply { addView(root) }
        dialog = AlertDialog.Builder(context)
            .setTitle("BLE & Wi-Fi Kurulum")
            .setView(scroll)
            .setNegativeButton("Kapat", null)
            .create()
        dialog?.setOnDismissListener {
            studio.ble.stopScan()
            if (busy) studio.ble.cancelProvisioning()
            studio.ble.onDevicesUpdated = null
            studio.ble.onScanStateChanged = null
            studio.ble.onProvisionProgress = null
        }
        dialog?.show()
    }

    private fun makeInput(hintText: String, initial: String): EditText = EditText(context).apply {
        hint = hintText
        setText(initial)
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        setBackgroundColor(Color.parseColor("#131D2E"))
        val p = dp(8)
        setPadding(p, p, p, p)
        textSize = 13f
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}

class DumlInspectorDialog(
    private val context: Context,
    private val studio: CameraStudioModel
) {
    fun show() {
        val rows = mutableListOf<String>()
        val adapter = makeDarkAdapter(
            context,
            rows,
            textColor = Color.parseColor("#E2E8F0"),
            textSizeSp = 11.5f,
            monospace = true
        )
        val list = ListView(context).apply {
            this.adapter = adapter
            setBackgroundColor(Color.parseColor("#0B111C"))
        }

        fun reload() {
            rows.clear()
            studio.dumlLog.forEach { e ->
                val hexPart = if (e.hex.isNotEmpty()) "\n${e.hex}" else ""
                rows.add("Cam ${e.slotId ?: "-"} • ${e.transport} — ${e.label}$hexPart")
            }
            if (rows.isEmpty()) rows.add("Henuz paket kaydi yok")
            adapter.notifyDataSetChanged()
        }

        studio.onLogUpdated = { reload() }
        reload()

        val dlg = AlertDialog.Builder(context)
            .setTitle("DUML Protokol Izleyici")
            .setView(list)
            .setPositiveButton("Cokme Logu") { _, _ ->
                com.pocketquad.studio.studio.CrashReporter.showDialog(context)
            }
            .setNeutralButton("Temizle") { _, _ ->
                studio.dumlLog.clear()
                reload()
            }
            .setNegativeButton("Kapat", null)
            .create()
        dlg.setOnDismissListener { studio.onLogUpdated = null }
        dlg.show()
    }
}

private fun makeDarkAdapter(
    context: Context,
    items: List<String>,
    textColor: Int = Color.WHITE,
    textSizeSp: Float = 13.5f,
    monospace: Boolean = false
): ArrayAdapter<String> = object : ArrayAdapter<String>(
    context,
    android.R.layout.simple_spinner_dropdown_item,
    items
) {
    private fun style(view: View, dropdown: Boolean): View {
        val tv = view as? TextView ?: return view
        tv.setTextColor(textColor)
        tv.textSize = textSizeSp
        if (monospace) tv.typeface = Typeface.MONOSPACE
        tv.setBackgroundColor(if (dropdown) Color.parseColor("#131D2E") else Color.TRANSPARENT)
        val pad = (10 * context.resources.displayMetrics.density).toInt()
        tv.setPadding(pad, pad, pad, pad)
        return tv
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        style(super.getView(position, convertView, parent), dropdown = false)

    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
        style(super.getDropDownView(position, convertView, parent), dropdown = true)
}
