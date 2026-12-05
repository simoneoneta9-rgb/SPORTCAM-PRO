package it.sportcampro

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.content.pm.ActivityInfo
import android.text.InputType
import java.util.Locale
import java.util.UUID

class MainActivity : Activity() {
    private var accumulatedMs = 0L
    private var startedAtMs = 0L
    private var running = false
    private lateinit var clock: TextView
    private lateinit var startPauseButton: Button
    private lateinit var cameraStatus: TextView
    private lateinit var cameraButton: Button
    private lateinit var recordButton: Button
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private var recording = false
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var connectedGatt: BluetoothGatt? = null
    private val discovered = linkedMapOf<String, BluetoothDevice>()
    private val scanTimeout = Runnable { stopScan(); showCameraChoices() }

    private val ticker = object : Runnable {
        override fun run() {
            updateClock()
            if (running) handler.postDelayed(this, 100L)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val key = device.address ?: return
            discovered[key] = device
            runOnUiThread {
                cameraStatus.text = "GoPro trovate: ${discovered.size}"
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnUiThread {
                scanning = false
                cameraStatus.text = "Ricerca Bluetooth non riuscita (codice $errorCode)"
                cameraButton.isEnabled = true
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            runOnUiThread {
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    cameraStatus.text = "Bluetooth collegato. Verifico i servizi GoPro…"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return@runOnUiThread
                    gatt.discoverServices()
                } else {
                    cameraStatus.text = if (newState == BluetoothProfile.STATE_DISCONNECTED)
                        "GoPro disconnessa" else "Connessione GoPro non riuscita ($status)"
                    cameraButton.text = "CERCA GOPRO"
                    cameraButton.isEnabled = true
                    connectedGatt?.close()
                    connectedGatt = null
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            runOnUiThread {
                if (descriptor.uuid == CCCD_UUID && status == BluetoothGatt.GATT_SUCCESS) {
                    cameraStatus.text = "GoPro collegata • canale comandi pronto"
                }
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == GOPRO_COMMAND_RESPONSE_UUID) {
                val bytes = characteristic.value ?: byteArrayOf()
                runOnUiThread {
                    // La notifica BLE contiene prima l'header di packetizzazione,
                    // poi Command ID e infine lo status della risposta TLV.
                    // bytes[1] è quindi il Command ID (0x01 per Set Shutter),
                    // non lo status: lo status corretto è bytes[2].
                    if (bytes.size >= 3) {
                        val status = bytes[2].toInt() and 0xFF
                        val result = when (status) {
                            0 -> "comando accettato"
                            1 -> "errore GoPro"
                            2 -> "parametro non valido"
                            else -> "risposta GoPro ($status)"
                        }
                        cameraStatus.text = "GoPro: $result"
                    } else {
                        cameraStatus.text = "GoPro: risposta BLE incompleta"
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            runOnUiThread {
                val controlService = gatt.getService(GOPRO_SERVICE_UUID)
                if (status == BluetoothGatt.GATT_SUCCESS && controlService != null) {
                    commandCharacteristic = controlService.getCharacteristic(GOPRO_COMMAND_UUID)
                    val responseCharacteristic = controlService.getCharacteristic(GOPRO_COMMAND_RESPONSE_UUID)
                    if (commandCharacteristic != null && responseCharacteristic != null) {
                        val notifyEnabled = gatt.setCharacteristicNotification(responseCharacteristic, true)
                        val cccd = responseCharacteristic.getDescriptor(CCCD_UUID)
                        if (notifyEnabled && cccd != null) {
                            if (Build.VERSION.SDK_INT >= 33) {
                                gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            } else {
                                @Suppress("DEPRECATION")
                                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                @Suppress("DEPRECATION")
                                gatt.writeDescriptor(cccd)
                            }
                            cameraStatus.text = "GoPro collegata • preparo i comandi"
                        } else {
                            cameraStatus.text = "GoPro collegata • notifiche non disponibili"
                        }
                    } else {
                        cameraStatus.text = "GoPro rilevata, ma comandi BLE non disponibili"
                    }
                    cameraButton.text = "DISCONNETTI GOPRO"
                    cameraButton.isEnabled = true
                    recordButton.visibility = if (commandCharacteristic != null) View.VISIBLE else View.GONE
                } else {
                    cameraStatus.text = "Bluetooth connesso, ma servizio GoPro non rilevato"
                    cameraButton.text = "DISCONNETTI GOPRO"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setBackgroundColor(Color.rgb(12, 17, 24))
        }

        val brand = TextView(this).apply {
            text = "SPORTCAM PRO"
            textSize = 20f
            setTextColor(Color.rgb(150, 165, 180))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(brand, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(32)))

        clock = TextView(this).apply {
            text = "00:00"
            textSize = 72f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            includeFontPadding = false
        }
        root.addView(clock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(104)))

        startPauseButton = makeButton("AVVIA") { toggleTimer() }
        root.addView(startPauseButton, buttonParams(54))
        root.addView(makeButton("REGOLA TEMPO") { adjustTime() }, buttonParams(54))
        root.addView(makeButton("AZZERA") { confirmReset() }, buttonParams(48))

        cameraStatus = TextView(this).apply {
            text = "GoPro non collegata"
            textSize = 14f
            setTextColor(Color.rgb(170, 190, 205))
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            includeFontPadding = false
        }
        root.addView(cameraStatus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))

        cameraButton = makeButton("CERCA GOPRO") { onCameraButtonPressed() }
        root.addView(cameraButton, buttonParams(48))

        recordButton = makeButton("AVVIA REGISTRAZIONE GOPRO") { toggleGoProRecording() }.apply {
            visibility = View.GONE
        }
        root.addView(recordButton, buttonParams(48))

        setContentView(root)
    }

    private fun makeButton(text: String, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 16f
            isAllCaps = false
            gravity = Gravity.CENTER
            minHeight = dp(54)
            minimumHeight = dp(54)
            includeFontPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(43, 55, 70))
            setOnClickListener { action() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun buttonParams(height: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(height)
    ).apply {
        topMargin = dp(4)
        bottomMargin = dp(4)
    }

    private fun elapsedMs(): Long =
        accumulatedMs + if (running) SystemClock.elapsedRealtime() - startedAtMs else 0L

    private fun toggleTimer() {
        if (running) {
            accumulatedMs = elapsedMs()
            running = false
            handler.removeCallbacks(ticker)
            startPauseButton.text = "RIPRENDI"
        } else {
            startedAtMs = SystemClock.elapsedRealtime()
            running = true
            startPauseButton.text = "PAUSA"
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        }
        updateClock()
    }

    private fun updateClock() {
        val totalSeconds = elapsedMs() / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        clock.text = if (hours > 0) {
            String.format(Locale.ITALY, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ITALY, "%02d:%02d", minutes, seconds)
        }
    }

    private fun adjustTime() {
        val totalSeconds = elapsedMs() / 1000L
        val input = EditText(this).apply {
            hint = "Minuti:secondi (es. 12:30)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(String.format(Locale.ITALY, "%02d:%02d", totalSeconds / 60L, totalSeconds % 60L))
        }
        AlertDialog.Builder(this)
            .setTitle("Regola cronometro")
            .setView(input)
            .setPositiveButton("APPLICA") { _, _ ->
                val parts = input.text.toString().trim().split(":")
                if (parts.size == 2) {
                    val m = parts[0].toLongOrNull()
                    val s = parts[1].toLongOrNull()
                    if (m != null && s != null && m >= 0 && s in 0..59) {
                        accumulatedMs = (m * 60L + s) * 1000L
                        if (running) startedAtMs = SystemClock.elapsedRealtime()
                        updateClock()
                    }
                }
            }
            .setNegativeButton("ANNULLA", null)
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setMessage("Azzerare il cronometro?")
            .setPositiveButton("AZZERA") { _, _ ->
                running = false
                handler.removeCallbacks(ticker)
                accumulatedMs = 0L
                startedAtMs = 0L
                startPauseButton.text = "AVVIA"
                updateClock()
            }
            .setNegativeButton("ANNULLA", null)
            .show()
    }

    private fun toggleGoProRecording() {
        val gatt = connectedGatt
        val characteristic = commandCharacteristic
        if (gatt == null || characteristic == null) {
            cameraStatus.text = "Collega prima la GoPro"
            return
        }
        val nextRecording = !recording
        // Open GoPro TLV: Set Shutter command 0x01 with one-byte value.
        val packet = byteArrayOf(0x03, 0x01, 0x01, if (nextRecording) 0x01 else 0x00)
        try {
            val result = if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(characteristic, packet, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = packet
                @Suppress("DEPRECATION")
                if (gatt.writeCharacteristic(characteristic)) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
            }
            if (result == BluetoothGatt.GATT_SUCCESS) {
                recording = nextRecording
                recordButton.text = if (recording) "STOP REGISTRAZIONE GOPRO" else "AVVIA REGISTRAZIONE GOPRO"
                cameraStatus.text = if (recording) "Comando avvio inviato alla GoPro" else "Comando stop inviato alla GoPro"
            } else {
                cameraStatus.text = "Invio comando non riuscito ($result)"
            }
        } catch (_: SecurityException) {
            cameraStatus.text = "Permesso Bluetooth non concesso"
        }
    }

    private fun onCameraButtonPressed() {
        if (connectedGatt != null) {
            connectedGatt?.disconnect()
            connectedGatt?.close()
            connectedGatt = null
            cameraStatus.text = "GoPro disconnessa"
            commandCharacteristic = null
            recording = false
            recordButton.visibility = View.GONE
            recordButton.text = "AVVIA REGISTRAZIONE GOPRO"
            cameraButton.text = "CERCA GOPRO"
            return
        }
        if (!hasBluetoothPermissions()) {
            requestBluetoothPermissions()
            return
        }
        startGoProScan()
    }

    private fun hasBluetoothPermissions(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
             checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
    }

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestPermissions(arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            ), REQUEST_BLUETOOTH)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BLUETOOTH) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startGoProScan()
            } else {
                cameraStatus.text = "Permessi Bluetooth necessari per cercare la GoPro"
            }
        }
    }

    private fun startGoProScan() {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            cameraStatus.text = "Attiva il Bluetooth del tablet"
            return
        }
        scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            cameraStatus.text = "Bluetooth LE non disponibile"
            return
        }
        discovered.clear()
        scanning = true
        cameraButton.isEnabled = false
        cameraStatus.text = "Ricerca GoPro… Metti la HERO11 in modalità associazione"
        try {
            val filter = ScanFilter.Builder().setServiceUuid(android.os.ParcelUuid(GOPRO_SERVICE_UUID)).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner?.startScan(listOf(filter), settings, scanCallback)
            handler.removeCallbacks(scanTimeout)
            handler.postDelayed(scanTimeout, 15000L)
        } catch (e: SecurityException) {
            scanning = false
            cameraButton.isEnabled = true
            cameraStatus.text = "Permesso Bluetooth non concesso"
        }
    }

    private fun stopScan() {
        if (!scanning) return
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: SecurityException) { }
        scanning = false
        cameraButton.isEnabled = true
    }

    private fun showCameraChoices() {
        if (discovered.isEmpty()) {
            cameraStatus.text = "Nessuna GoPro trovata. Verifica modalità associazione e riprova."
            return
        }
        val devices = discovered.values.toList()
        val names = devices.mapIndexed { index, device ->
            val name = try { device.name } catch (_: SecurityException) { null }
            (name ?: "GoPro rilevata") + " • " + device.address
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Seleziona la tua GoPro")
            .setItems(names) { _, which -> connectToCamera(devices[which]) }
            .setNegativeButton("ANNULLA", null)
            .show()
    }

    private fun connectToCamera(device: BluetoothDevice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestBluetoothPermissions()
            return
        }
        cameraStatus.text = "Connessione a GoPro…"
        cameraButton.isEnabled = false
        try {
            connectedGatt?.close()
            connectedGatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            cameraStatus.text = "Permesso Bluetooth non concesso"
            cameraButton.isEnabled = true
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(scanTimeout)
        stopScan()
        try {
            connectedGatt?.close()
        } catch (_: SecurityException) { }
        connectedGatt = null
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_BLUETOOTH = 410
        private val GOPRO_SERVICE_UUID: UUID = UUID.fromString("0000FEA6-0000-1000-8000-00805F9B34FB")
        private val GOPRO_COMMAND_UUID: UUID = UUID.fromString("b5f90072-aa8d-11e3-9046-0002a5d5c51b")
        private val GOPRO_COMMAND_RESPONSE_UUID: UUID = UUID.fromString("b5f90073-aa8d-11e3-9046-0002a5d5c51b")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
