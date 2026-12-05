package it.sportcampro

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * GoPro Labs QR setup. Credentials can optionally be remembered locally,
 * encrypted with an Android Keystore AES-GCM key.
 */
object GoProLabsLive {
    private const val PREFS = "gopro_labs_live_secure"
    private const val KEY_ALIAS = "sportcampro_gopro_live_credentials"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private data class Credentials(
        val ssid: String,
        val password: String,
        val rtmp: String,
        val resolution: Int
    )

    fun showSetup(activity: Activity) {
        val saved = loadCredentials(activity)
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 12, 32, 0)
        }
        fun field(hintText: String, secret: Boolean = false): EditText =
            EditText(activity).apply {
                hint = hintText
                setSingleLine(true)
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            }
        val ssid = field("Nome rete Wi-Fi con Internet").apply { setText(saved?.ssid.orEmpty()) }
        val password = field("Password Wi-Fi", true).apply { setText(saved?.password.orEmpty()) }
        val rtmp = field("URL RTMPS completo YouTube (server + chiave)", true).apply { setText(saved?.rtmp.orEmpty()) }
        val remember = CheckBox(activity).apply {
            text = "Ricorda le credenziali su questo tablet (salvataggio cifrato)"
            isChecked = saved != null
        }
        val resolution = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        val p720 = RadioButton(activity).apply { text = "720p"; id = 720; isChecked = (saved?.resolution ?: 720) != 1080 }
        val p1080 = RadioButton(activity).apply { text = "1080p"; id = 1080; isChecked = saved?.resolution == 1080 }
        resolution.addView(p720)
        resolution.addView(p1080)
        fields.addView(ssid)
        fields.addView(password)
        fields.addView(rtmp)
        fields.addView(TextView(activity).apply { text = "Risoluzione live"; setTextColor(Color.DKGRAY) })
        fields.addView(resolution)
        fields.addView(remember)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (saved != null) "YouTube Live • credenziali salvate" else "YouTube Live • GoPro Labs")
            .setMessage("Inserisci rete Wi-Fi e URL RTMPS completo di YouTube, compresa la chiave. Se attivi «Ricorda», i dati vengono conservati cifrati su questo tablet. Non condividerli.")
            .setView(ScrollView(activity).apply { addView(fields) })
            .setPositiveButton("GENERA QR", null)
            .setNeutralButton(if (saved != null) "DIMENTICA DATI" else null, null)
            .setNegativeButton("ANNULLA", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                clearCredentials(activity)
                ssid.text.clear()
                password.text.clear()
                rtmp.text.clear()
                remember.isChecked = false
                AlertDialog.Builder(activity).setMessage("Credenziali salvate eliminate dal tablet.")
                    .setPositiveButton("OK", null).show()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val network = ssid.text.toString().trim()
                val pass = password.text.toString()
                val target = rtmp.text.toString().trim()
                val resolutionValue = resolution.checkedRadioButtonId
                val selectedResolution = if (resolutionValue == 1080) 1080 else 720
                val start = if (selectedResolution == 1080) "L" else "M"

                val uri = try { Uri.parse(target) } catch (_: Exception) { null }
                val validUrl = uri != null &&
                    (uri.scheme.equals("rtmps", true) || uri.scheme.equals("rtmp", true)) &&
                    !uri.host.isNullOrBlank() &&
                    !uri.path.isNullOrBlank() && uri.path != "/"
                val invalidNetwork = network.isBlank() || network.any { it == ':' || it == '"' || it == '*' || it == '\\n' || it == '\\r' }
                val invalidPassword = pass.isBlank() || pass.any { it == '"' || it == '*' || it == '\\n' || it == '\\r' }
                val invalidTarget = !validUrl || target.any { it == '"' || it == '*' || it.isWhitespace() }

                if (invalidNetwork || invalidPassword || invalidTarget) {
                    val message = when {
                        invalidNetwork -> "SSID mancante o contiene caratteri non supportati dal formato QR JOIN."
                        invalidPassword -> "Password Wi-Fi mancante o contiene caratteri non supportati dal formato QR JOIN."
                        else -> "URL non valido. Inserisci l'indirizzo RTMP/RTMPS completo di server e chiave YouTube."
                    }
                    AlertDialog.Builder(activity).setTitle("Controlla i dati").setMessage(message)
                        .setPositiveButton("RIPROVA", null).show()
                    return@setOnClickListener
                }

                val payload = "*" + '$' + "JOIN=\"$network:$pass\"" + "*" + '$' + "RTMP=\"$target\"!W!G$start"
                if (payload.length > 255) {
                    AlertDialog.Builder(activity).setMessage("Il QR supera il limite di 255 caratteri previsto da GoPro Labs. Riduci la lunghezza dei dati inseriti.")
                        .setPositiveButton("RIPROVA", null).show()
                    return@setOnClickListener
                }
                if (remember.isChecked) {
                    try {
                        saveCredentials(activity, Credentials(network, pass, target, selectedResolution))
                    } catch (e: Exception) {
                        AlertDialog.Builder(activity).setTitle("Salvataggio non riuscito")
                            .setMessage("Non riesco a cifrare le credenziali su questo tablet: ${e.message ?: "errore"}. Puoi comunque continuare senza ricordarle.")
                            .setPositiveButton("CONTINUA SENZA SALVARE") { _, _ ->
                                clearCredentials(activity)
                                dialog.dismiss()
                                showQr(activity, payload, network, selectedResolution)
                            }
                            .setNegativeButton("ANNULLA", null).show()
                        return@setOnClickListener
                    }
                } else {
                    clearCredentials(activity)
                }
                dialog.dismiss()
                showQr(activity, payload, network, selectedResolution)
            }
        }
        dialog.show()
    }

    private fun showQr(activity: Activity, payload: String, ssid: String, resolution: Int) {
        val bitmap = try {
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 900, 900)
            Bitmap.createBitmap(900, 900, Bitmap.Config.RGB_565).also { bmp ->
                for (x in 0 until 900) for (y in 0 until 900) bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        } catch (e: Exception) {
            AlertDialog.Builder(activity).setMessage("Generazione QR non riuscita: ${e.message}").setPositiveButton("OK", null).show()
            return
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(20, 12, 20, 8)
            addView(TextView(activity).apply {
                text = "Inquadra il QR con la HERO11"
                textSize = 18f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
            })
            addView(ImageView(activity).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(600, 600))
            addView(TextView(activity).apply {
                text = "1. Sulla GoPro apri GoPro Labs e la funzione di lettura QR.\n2. Inquadra questo codice.\n3. Attendi che la GoPro si colleghi alla rete e invii il flusso.\n4. Apri YouTube Studio e verifica che compaia l'anteprima. Se non arriva, torna indietro e modifica i dati."
                textSize = 14f
                setTextColor(Color.DKGRAY)
                gravity = Gravity.CENTER
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Configurazione YouTube Live")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("FATTO", null)
            .setNeutralButton("NON ARRIVA IL FLUSSO? MODIFICA DATI", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                showSetup(activity)
            }
        }
        dialog.show()
    }

    private fun saveCredentials(context: Context, credentials: Credentials) {
        val plain = listOf(credentials.ssid, credentials.password, credentials.rtmp, credentials.resolution.toString())
            .joinToString("\u001F")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    private fun loadCredentials(context: Context): Credentials? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ivText = prefs.getString("iv", null) ?: return null
        val dataText = prefs.getString("data", null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(),
                GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
            val plain = String(cipher.doFinal(Base64.decode(dataText, Base64.NO_WRAP)), Charsets.UTF_8)
            val parts = plain.split("\u001F")
            if (parts.size != 4) return null
            Credentials(parts[0], parts[1], parts[2], parts[3].toIntOrNull() ?: 720)
        } catch (_: Exception) {
            clearCredentials(context)
            null
        }
    }

    private fun clearCredentials(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
