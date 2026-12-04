package it.sportcampro

import android.app.Activity
import android.app.AlertDialog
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

class MainActivity : Activity() {
    private var accumulatedMs = 0L
    private var startedAtMs = 0L
    private var running = false
    private lateinit var clock: TextView
    private lateinit var startPauseButton: Button
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            updateClock()
            if (running) handler.postDelayed(this, 100L)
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
            setPadding(32, 24, 32, 24)
            setBackgroundColor(Color.rgb(12, 17, 24))
        }

        val brand = TextView(this).apply {
            text = "SPORTCAM PRO"
            textSize = 22f
            setTextColor(Color.rgb(150, 165, 180))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(brand)

        clock = TextView(this).apply {
            text = "00:00"
            textSize = 76f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(8, 24, 8, 24)
        }
        root.addView(clock)

        startPauseButton = makeButton("AVVIA") { toggleTimer() }
        root.addView(startPauseButton, buttonParams())

        root.addView(makeButton("REGOLA TEMPO") { adjustTime() }, buttonParams())
        root.addView(makeButton("AZZERA") { confirmReset() }, buttonParams())

        setContentView(root)
    }

    private fun makeButton(text: String, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 17f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(43, 55, 70))
            setOnClickListener { action() }
        }

    private fun buttonParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, 58
    ).apply {
        topMargin = 6
        bottomMargin = 6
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
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val input = EditText(this).apply {
            hint = "Minuti:secondi (es. 12:30)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(String.format(Locale.ITALY, "%02d:%02d", minutes, seconds))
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

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }
}
