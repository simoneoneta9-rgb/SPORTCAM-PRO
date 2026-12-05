package it.sportcampro

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.text.InputType
import android.widget.ScrollView
import android.widget.RadioGroup
import android.widget.RadioButton
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * GoPro Labs QR-based live setup for HERO11.
 * The QR is generated locally. Wi-Fi and RTMP details are stored by the camera.
 * GoPro does not expose a reliable RTMP authentication result to this app, so
 * the user confirms the stream in YouTube Studio and can explicitly re-enter
 * credentials when the ingest preview does not arrive.
 */
object GoProLabsLive {
    fun showSetup(activity: Activity, previousSsid: String = "", previousResolution: Int = 720) {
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
        val ssid = field("Nome rete Wi-Fi con Internet").apply { setText(previousSsid) }
        val password = field("Password Wi-Fi", true)
        val rtmp = field("URL RTMPS completo YouTube (server/chiave)")
        val resolution = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        val p720 = RadioButton(activity).apply { text = "720p"; id = 720; isChecked = previousResolution != 1080 }
        val p1080 = RadioButton(activity).apply { text = "1080p"; id = 1080; isChecked = previousResolution == 1080 }
        resolution.addView(p720)
        resolution.addView(p1080)
        fields.addView(ssid)
        fields.addView(password)
        fields.addView(rtmp)
        fields.addView(TextView(activity).apply { text = "Risoluzione live"; setTextColor(Color.DKGRAY) })
        fields.addView(resolution)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("YouTube Live • GoPro Labs")
            .setMessage("La HERO11 deve avere il firmware GoPro Labs e una rete Wi-Fi con Internet. Inserisci l'URL RTMPS completo di chiave YouTube. Non inviare la chiave in chat.")
            .setView(ScrollView(activity).apply { addView(fields) })
            .setPositiveButton("GENERA QR", null)
            .setNegativeButton("ANNULLA", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val network = ssid.text.toString().trim()
                val pass = password.text.toString()
                val target = rtmp.text.toString().trim()
                val resolutionId = resolution.checkedRadioButtonId
                val start = if (resolutionId == 1080) "L" else "M"

                val uri = try { Uri.parse(target) } catch (_: Exception) { null }
                val validUrl = uri != null &&
                    (uri.scheme.equals("rtmps", true) || uri.scheme.equals("rtmp", true)) &&
                    !uri.host.isNullOrBlank() &&
                    !uri.path.isNullOrBlank() && uri.path != "/"

                val unsafeJoinChars = listOf(':', '"', '*', '\\n', '\\r')
                val invalidNetwork = network.isBlank() || network.any { unsafeJoinChars.contains(it) }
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
                } else {
                    dialog.dismiss()
                    showQr(activity, payload, network, start, "1/1 • Configura rete e avvia live")
                }
            }
        }
        dialog.show()
    }

    private fun showQr(activity: Activity, payload: String, ssid: String, resolutionCode: String, title: String) {
        val bitmap = try {
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 900, 900)
            Bitmap.createBitmap(900, 900, Bitmap.Config.RGB_565).also { bmp ->
                for (x in 0 until 900) for (y in 0 until 900) bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        } catch (e: Exception) {
            AlertDialog.Builder(activity).setMessage("Generazione QR non riuscita: ${e.message}").setPositiveButton("OK", null).show()
            return
        }
        val resolution = if (resolutionCode == "L") 1080 else 720
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(20, 12, 20, 8)
            addView(TextView(activity).apply {
                text = title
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
                text = "Inquadra il QR con la HERO11. La GoPro memorizzerà rete Wi-Fi e URL RTMP (compresa la chiave). Poi controlla in YouTube Studio che arrivi l'anteprima."
                textSize = 14f
                setTextColor(Color.DKGRAY)
                gravity = Gravity.CENTER
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Scansiona con la GoPro")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("FATTO", null)
            .setNeutralButton("NON ARRIVA IL FLUSSO? MODIFICA DATI", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                // Ask for the RTMP key and Wi-Fi password again instead of
                // silently reusing possibly incorrect credentials.
                showSetup(activity, ssid, resolution)
            }
        }
        dialog.show()
    }
}
