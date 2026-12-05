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
import android.content.ContentValues
import android.provider.MediaStore
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.widget.FrameLayout
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import android.net.Uri
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.net.HttpURLConnection
import java.net.URL
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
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
    private lateinit var previewButton: Button
    private var highlightButtonRef: Button? = null
    private var vlc: LibVLC? = null
    private var previewPlayer: MediaPlayer? = null
    private var vlcVideoLayout: VLCVideoLayout? = null
    private var previewDialog: AlertDialog? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var previewActive = false
    private var udpReceiver: DatagramSocket? = null
    @Volatile private var udpRelayRunning = false
    private val packetLock = Any()
    private val packetBuffer = java.util.ArrayDeque<TimedPacket>()
    private var highlightPackets: MutableList<ByteArray>? = null
    private var highlightDeadlineMs = 0L
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private var recording = false
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var connectedGatt: BluetoothGatt? = null
    private val discovered = linkedMapOf<String, BluetoothDevice>()
    private val scanTimeout = Runnable { stopScan(); showCameraChoices() }
    private data class TimedPacket(val timeMs: Long, val bytes: ByteArray)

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
                    previewButton.visibility = if (commandCharacteristic != null) View.VISIBLE else View.GONE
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

        previewButton = makeButton("AVVIA ANTEPRIMA GOPRO") { askWifiCredentials() }.apply {
            visibility = View.GONE
        }
        root.addView(previewButton, buttonParams(48))

        root.addView(makeButton("YOUTUBE LIVE • GOPRO LABS") { GoProLabsLive.showSetup(this) }, buttonParams(48))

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


    private fun askWifiCredentials() {
        val saved = loadGoProCredentials()
        if (saved != null) {
            enableGoProWifi(saved.first, saved.second)
            return
        }
        showCredentialEditor()
    }

    private fun showCredentialEditor(existingSsid: String = "", existingPassword: String = "") {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            cameraStatus.text = "Anteprima Wi-Fi richiede Android 10 o successivo"
            return
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val ssid = EditText(this).apply {
            hint = "Nome rete Wi-Fi GoPro (es. GP12345678)"
            setText(existingSsid)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val password = EditText(this).apply {
            hint = "Password Wi-Fi GoPro"
            setText(existingPassword)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        fields.addView(ssid)
        fields.addView(password)
        AlertDialog.Builder(this)
            .setTitle("Collega il Wi-Fi della GoPro")
            .setMessage("Inserisci SSID e password mostrati sulla HERO11 in Preferenze > Connessioni > Informazioni fotocamera.")
            .setView(fields)
            .setPositiveButton("COLLEGA") { _, _ ->
                val networkName = ssid.text.toString().trim()
                val networkPassword = password.text.toString()
                if (networkName.isBlank() || networkPassword.isBlank()) {
                    cameraStatus.text = "Inserisci SSID e password GoPro"
                } else {
                    saveGoProCredentials(networkName, networkPassword)
                    enableGoProWifi(networkName, networkPassword)
                }
            }
            .setNegativeButton("ANNULLA", null)
            .show()
    }



    private fun getCredentialKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "SPORTCAM_PRO_GOPRO_WIFI"
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            alias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encryptCredential(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getCredentialKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decryptCredential(value: String): String {
        val packed = Base64.decode(value, Base64.NO_WRAP)
        val iv = packed.copyOfRange(0, 12)
        val encrypted = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getCredentialKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun loadGoProCredentials(): Pair<String, String>? {
        return try {
            val prefs = getSharedPreferences("sportcam_gopro_wifi", Context.MODE_PRIVATE)
            val ssid = prefs.getString("ssid_enc", null) ?: return null
            val password = prefs.getString("password_enc", null) ?: return null
            decryptCredential(ssid) to decryptCredential(password)
        } catch (_: Exception) { null }
    }

    private fun saveGoProCredentials(ssid: String, password: String) {
        try {
            getSharedPreferences("sportcam_gopro_wifi", Context.MODE_PRIVATE).edit()
                .putString("ssid_enc", encryptCredential(ssid))
                .putString("password_enc", encryptCredential(password))
                .apply()
        } catch (_: Exception) {
            cameraStatus.text = "Non riesco a salvare le credenziali su questo dispositivo"
        }
    }

    private fun enableGoProWifi(ssid: String, password: String) {
        val gatt = connectedGatt
        val characteristic = commandCharacteristic
        if (gatt == null || characteristic == null) {
            cameraStatus.text = "Collega prima la GoPro via Bluetooth"
            return
        }
        try {
            // Open GoPro Set AP Control: Command ID 0x17, payload mode=1.
            val packet = byteArrayOf(0x03, 0x17, 0x01, 0x01)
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
                cameraStatus.text = "Attivo il Wi-Fi GoPro…"
                handler.postDelayed({ requestGoProWifi(ssid, password) }, 2500L)
            } else {
                cameraStatus.text = "Attivazione Wi-Fi non riuscita ($result)"
            }
        } catch (_: SecurityException) {
            cameraStatus.text = "Permesso Bluetooth non concesso"
        }
    }

    private fun requestGoProWifi(ssid: String, password: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(password)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try { wifiCallback?.let { cm.unregisterNetworkCallback(it) } } catch (_: Exception) { }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cm.bindProcessToNetwork(network)
                runOnUiThread {
                    cameraStatus.text = "Wi-Fi GoPro collegato • avvio anteprima…"
                    startPreviewStream()
                }
            }
            override fun onUnavailable() {
                runOnUiThread { cameraStatus.text = "Connessione Wi-Fi GoPro non riuscita. Controlla password e SSID." }
            }
            override fun onLost(network: Network) {
                runOnUiThread {
                    if (previewActive) cameraStatus.text = "Connessione Wi-Fi GoPro persa"
                    stopPreviewPlayerOnly()
                }
            }
        }
        wifiCallback = callback
        cameraStatus.text = "Conferma la connessione alla rete GoPro nella finestra Android…"
        cm.requestNetwork(request, callback)
    }

    private fun startPreviewStream() {
        ioExecutor.execute {
            try {
                // Open GoPro HTTP API uses the camera's default port 80.
                // Stop a possibly stale preview session before requesting a new one.
                try {
                    val stop = URL("http://10.5.5.9:8080/gopro/camera/stream/stop").openConnection() as HttpURLConnection
                    stop.requestMethod = "GET"
                    stop.connectTimeout = 4000
                    stop.readTimeout = 4000
                    stop.responseCode
                    stop.disconnect()
                } catch (_: Exception) { }
                Thread.sleep(700)
                val connection = URL("http://10.5.5.9:8080/gopro/camera/stream/start").openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                val code = connection.responseCode
                val response = try {
                    (if (code in 200..299) connection.inputStream else connection.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                } finally {
                    connection.disconnect()
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code " + response.take(160))
                runOnUiThread { showPreviewPlayer() }
            } catch (e: Exception) {
                runOnUiThread { cameraStatus.text = "Avvio anteprima non riuscito: ${e.message ?: "errore rete"}" }
            }
        }
    }

    private fun showPreviewPlayer() {
        val videoLayout = VLCVideoLayout(this)
        vlcVideoLayout = videoLayout
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(videoLayout, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
            val saveButton = makeButton("SALVA HIGHLIGHT") { captureHighlight() }
            saveButton.isEnabled = false
            saveButton.alpha = 0.55f
            highlightButtonRef = saveButton
            addView(saveButton, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(52), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("ANTEPRIMA GOPRO • 720p / 30 fps")
            .setView(container)
            .setNegativeButton("CHIUDI") { _, _ -> stopPreview() }
            .create()
        previewDialog = dialog
        dialog.setOnDismissListener { stopPreview() }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.82f).toInt()
        )
        try {
            startUdpRelay()
            val lib = LibVLC(this, arrayListOf(
                "--no-audio",
                "--avcodec-hw=any",
                "--network-caching=350",
                "--live-caching=350",
                "--clock-jitter=0",
                "--clock-synchro=0",
                "--drop-late-frames",
                "--skip-frames"
            ))
            vlc = lib
            val player = MediaPlayer(lib)
            previewPlayer = player
            player.attachViews(videoLayout, null, false, false)
            val media = Media(lib, Uri.parse("udp://@127.0.0.1:8556"))
            media.setHWDecoderEnabled(true, false)
            media.addOption(":demux=ts")
            media.addOption(":network-caching=350")
            media.addOption(":clock-jitter=0")
            media.addOption(":clock-synchro=0")
            media.addOption(":avcodec-hw=any")
            player.media = media
            media.release()
            player.play()
            previewActive = true
            cameraStatus.text = "Anteprima GoPro • buffer highlights in preparazione"
        } catch (e: Exception) {
            cameraStatus.text = "Lettore video non avviato: ${e.message ?: "errore"}"
        }
    }

    private fun stopPreviewPlayerOnly() {
        previewActive = false
        stopUdpRelay()
        highlightButtonRef = null
        synchronized(packetLock) { packetBuffer.clear(); highlightPackets = null }
        try { previewPlayer?.stop() } catch (_: Exception) { }
        try { previewPlayer?.detachViews() } catch (_: Exception) { }
        try { previewPlayer?.release() } catch (_: Exception) { }
        previewPlayer = null
        try { vlc?.release() } catch (_: Exception) { }
        vlc = null
        vlcVideoLayout = null
        val dialog = previewDialog
        previewDialog = null
        if (dialog?.isShowing == true) dialog.dismiss()
    }

    private fun stopPreview() {
        stopPreviewPlayerOnly()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try { wifiCallback?.let { cm.unregisterNetworkCallback(it) } } catch (_: Exception) { }
        wifiCallback = null
        cm.bindProcessToNetwork(null)
        if (!ioExecutor.isShutdown) ioExecutor.execute {
            try {
                val connection = URL("http://10.5.5.9:8080/gopro/camera/stream/stop").openConnection() as HttpURLConnection
                connection.connectTimeout = 2500
                connection.readTimeout = 2500
                connection.inputStream.close()
                connection.disconnect()
            } catch (_: Exception) { }
        }
        if (::cameraStatus.isInitialized) cameraStatus.text = "Anteprima GoPro chiusa"
    }

    private fun startUdpRelay() {
        stopUdpRelay()
        val receiver = DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress("0.0.0.0", 8554)); soTimeout = 1000 }
        udpReceiver = receiver
        val sender = DatagramSocket()
        udpRelayRunning = true
        Thread({
            val buffer = ByteArray(65507)
            try {
                while (udpRelayRunning) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        receiver.receive(packet)
                        val now = SystemClock.elapsedRealtime()
                        val payload = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                        synchronized(packetLock) {
                            packetBuffer.addLast(TimedPacket(now, payload))
                            while (packetBuffer.isNotEmpty() && now - packetBuffer.first.timeMs > 15000L) packetBuffer.removeFirst()
                            if (packetBuffer.isNotEmpty() && now - packetBuffer.first.timeMs >= 14500L && highlightPackets == null) {
                                runOnUiThread {
                                    highlightButtonRef?.apply { isEnabled = true; alpha = 1f; text = "SALVA HIGHLIGHT (−15s / +10s)" }
                                }
                            }
                            val active = highlightPackets
                            if (active != null) {
                                active.add(payload)
                                if (now >= highlightDeadlineMs) { val done = active.toList(); highlightPackets = null; ioExecutor.execute { saveHighlight(done) } }
                            }
                        }
                        sender.send(DatagramPacket(payload, payload.size, InetAddress.getByName("127.0.0.1"), 8556))
                    } catch (_: java.net.SocketTimeoutException) { }
                }
            } catch (_: Exception) { if (udpRelayRunning) runOnUiThread { cameraStatus.text = "Errore nella ricezione del flusso GoPro" } }
            finally { try { receiver.close() } catch (_: Exception) { }; try { sender.close() } catch (_: Exception) { } }
        }, "SPORTCAM-UDP-RELAY").start()
    }

    private fun stopUdpRelay() { udpRelayRunning = false; try { udpReceiver?.close() } catch (_: Exception) { }; udpReceiver = null }

    private fun captureHighlight() {
        synchronized(packetLock) {
            if (highlightPackets != null) { cameraStatus.text = "È già in corso un highlight"; return }
            val now = SystemClock.elapsedRealtime()
            val available = packetBuffer.filter { now - it.timeMs <= 15000L }
            if (available.isEmpty() || now - available.first().timeMs < 14500L) { cameraStatus.text = "Attendi 15 secondi dall'avvio dell'anteprima"; return }
            highlightPackets = available.map { it.bytes }.toMutableList()
            highlightDeadlineMs = now + 10000L
            highlightButtonRef?.apply { isEnabled = false; text = "REGISTRO ALTRI 10 SECONDI…" }
            cameraStatus.text = "Highlight in acquisizione: 15 secondi precedenti + 10 successivi"
        }
    }

    private fun saveHighlight(packets: List<ByteArray>) {
        var savedUri: Uri? = null
        try {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ITALY).format(java.util.Date())
            val fileName = "HIGHLIGHT_$stamp.ts"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp2t")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SPORTCAM PRO/Highlights")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                savedUri = contentResolver.insert(collection, values)
                    ?: throw IllegalStateException("Impossibile creare il video nella Galleria")
                contentResolver.openOutputStream(savedUri!!, "w")?.use { out ->
                    packets.forEach { out.write(it) }
                    out.flush()
                } ?: throw IllegalStateException("Impossibile scrivere il video")
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                contentResolver.update(savedUri!!, ready, null, null)
            } else {
                val base = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                    ?: throw IllegalStateException("Memoria video non disponibile")
                val folder = File(base, "SPORTCAM_PRO/Highlights")
                if (!folder.exists() && !folder.mkdirs()) throw IllegalStateException("Impossibile creare la cartella")
                FileOutputStream(File(folder, fileName)).use { out ->
                    packets.forEach { out.write(it) }
                    out.fd.sync()
                }
            }
            runOnUiThread {
                cameraStatus.text = "Highlight salvato in Galleria • Filmati/SPORTCAM PRO/Highlights"
                highlightButtonRef?.apply { isEnabled = true; text = "SALVA HIGHLIGHT"; alpha = 1f }
            }
        } catch (e: Exception) {
            try { savedUri?.let { contentResolver.delete(it, null, null) } } catch (_: Exception) { }
            runOnUiThread {
                cameraStatus.text = "Salvataggio non riuscito: ${e.message ?: "errore"}"
                highlightButtonRef?.apply { isEnabled = true; text = "RIPROVA HIGHLIGHT"; alpha = 1f }
            }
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
            previewButton.visibility = View.GONE
            stopPreview()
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
        stopPreview()
        ioExecutor.shutdownNow()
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
