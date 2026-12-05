package it.sportcampro

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Button
import android.text.InputType
import android.widget.ScrollView
import android.widget.RadioGroup
import android.widget.RadioButton
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * GoPro Labs QR-based live setup for HERO8-11.
 * The camera must have GoPro Labs firmware installed and must have been paired
 * with Quik at least once. QR payload contains Wi-Fi credentials and RTMP key;
 * it is shown locally only and is not transmitted to SPORTCAM PRO servers.
 */
object GoProLabsLive {
    fun showSetup(activity: Activity) {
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
        val ssid = field("Nome rete Wi-Fi con Internet")
        val password = field("Password Wi-Fi", true)
        val rtmp = field("URL RTMPS completo YouTube (server/chiave)")
        val resolution = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        val p720 = RadioButton(activity).apply { text = "720p"; id = 720; isChecked = true }
        val p1080 = RadioButton(activity).apply { text = "1080p"; id = 1080 }
        resolution.addView(p720)
        resolution.addView(p1080)
        fields.addView(ssid)
        fields.addView(password)
        fields.addView(rtmp)
        fields.addView(TextView(activity).apply { text = "Risoluzione live"; setTextColor(Color.DKGRAY) })
        fields.addView(resolution)

        AlertDialog.Builder(activity)
            .setTitle("YouTube Live • GoPro Labs")
            .setMessage("Questa modalità usa lo streaming RTMP nativo della HERO11. Richiede firmware GoPro Labs e una rete Wi-Fi con Internet. Inserisci l'URL RTMPS completo di chiave YouTube: non inviarlo in chat.")
            .setView(ScrollView(activity).apply { addView(fields) })
            .setPositiveButton("GENERA QR") { _, _ ->
                val network = ssid.text.toString().trim()
                val pass = password.text.toString()
                val target = rtmp.text.toString().trim()
                if (network.isBlank() || pass.isBlank() || !target.startsWith("rtmps://") && !target.startsWith("rtmp://")) {
                    AlertDialog.Builder(activity).setMessage("Controlla SSID, password e URL RTMP/RTMPS completo.").setPositiveButton("OK", null).show()
                    return@setPositiveButton
                }
                val start = if (resolution.checkedRadioButtonId == 1080) "L" else "M"
                // Labs stores JOIN and RTMP FourCC values permanently on the camera.
                // !W waits for network readiness; !GM starts at 720p, !GL at 1080p.
                val payload = "*" + '$' + "JOIN=\"$network:$pass\"" + "*" + '$' + "RTMP=\"$target\"!W!G$start"
                if (payload.length > 255) {
                    AlertDialog.Builder(activity).setMessage("Il QR supera il limite di 255 caratteri previsto da GoPro Labs. Riduci la lunghezza dei dati inseriti.").setPositiveButton("OK", null).show()
                } else {
                    showQr(activity, payload, "1/1 • Configura rete e avvia live", "Inquadra questo QR con la HERO11. La rete e l'URL RTMP (inclusa la chiave) verranno memorizzati nella GoPro.")
                }
            }
            .setNegativeButton("ANNULLA", null)
            .show()
    }

    private fun showQr(activity: Activity, payload: String, title: String, instruction: String) {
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
                text = instruction
                textSize = 14f
                setTextColor(Color.DKGRAY)
                gravity = Gravity.CENTER
            })
        }
        AlertDialog.Builder(activity)
            .setTitle("Scansiona con la GoPro")
            .setView(layout)
            .setPositiveButton("CHIUDI", null)
            .show()
    }
}
