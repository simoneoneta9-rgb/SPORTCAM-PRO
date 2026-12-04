package it.sportcampro

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private var home = 0
    private var away = 0
    private var seconds = 0
    private var running = false
    private var half = 1
    private var homeName = "CASA"
    private var awayName = "OSPITI"
    private lateinit var clock: TextView
    private lateinit var homeScore: TextView
    private lateinit var awayScore: TextView
    private lateinit var homeTitle: TextView
    private lateinit var awayTitle: TextView
    private lateinit var timerButton: Button
    private lateinit var halfButton: Button
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (running) {
                seconds++
                updateClock()
                handler.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 16, 24, 16)
            setBackgroundColor(Color.rgb(12, 17, 24))
        }
        val brand = label("SPORTCAM PRO", 18, Color.rgb(135, 153, 170), true)
        root.addView(brand)
        val scoreboard = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; weightSum = 3f }
        val left = teamPanel(true)
        val middle = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; weightSum = 1f }
        val right = teamPanel(false)
        scoreboard.addView(left, LinearLayout.LayoutParams(0, 0, 1.15f))
        val centerParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.7f)
        scoreboard.addView(middle, centerParams)
        scoreboard.addView(right, LinearLayout.LayoutParams(0, 0, 1.15f))
        homeScore = left.findViewWithTag("score")
        awayScore = right.findViewWithTag("score")
        homeTitle = left.findViewWithTag("name")
        awayTitle = right.findViewWithTag("name")
        clock = label("00:00", 42, Color.WHITE, true)
        middle.addView(clock)
        halfButton = button("PRIMO TEMPO") { half = if (half == 1) 2 else 1; halfButton.text = if (half == 1) "PRIMO TEMPO" else "SECONDO TEMPO" }
        middle.addView(halfButton, matchParams())
        timerButton = button("AVVIA") { toggleTimer() }
        middle.addView(timerButton, matchParams())
        middle.addView(button("REGOLA TEMPO") { adjustTime() }, matchParams())
        middle.addView(button("AZZERA CRONOMETRO") { confirmResetClock() }, matchParams())
        root.addView(scoreboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(label("Tabellone locale • versione iniziale", 12, Color.rgb(105, 121, 137), false))
        setContentView(root)
    }

    private fun teamPanel(isHome: Boolean): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 8)
            setBackgroundColor(if (isHome) Color.rgb(19, 89, 67) else Color.rgb(30, 59, 104))
        }
        val name = label(if (isHome) homeName else awayName, 24, Color.WHITE, true).apply { tag = "name"; setOnClickListener { editTeam(isHome) } }
        panel.addView(name)
        val score = label("0", 76, Color.WHITE, true).apply { tag = "score" }
        panel.addView(score)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        controls.addView(button("−") { changeScore(isHome, -1) }, LinearLayout.LayoutParams(0, 66, 1f))
        controls.addView(button("+") { changeScore(isHome, 1) }, LinearLayout.LayoutParams(0, 66, 1f))
        panel.addView(controls, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 66))
        panel.addView(button("MODIFICA NOME") { editTeam(isHome) })
        return panel
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text; textSize = size.toFloat(); setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(6, 6, 6, 6)
        }

    private fun button(text: String, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(43, 55, 70))
            setOnClickListener { action() }
        }

    private fun matchParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 48).apply { topMargin = 4; bottomMargin = 4 }

    private fun changeScore(isHome: Boolean, delta: Int) {
        if (isHome) home = (home + delta).coerceAtLeast(0) else away = (away + delta).coerceAtLeast(0)
        homeScore.text = home.toString()
        awayScore.text = away.toString()
    }

    private fun editTeam(isHome: Boolean) {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(if (isHome) homeName else awayName)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this).setTitle("Nome squadra").setView(input)
            .setPositiveButton("SALVA") { _, _ ->
                val value = input.text.toString().trim().take(18)
                if (value.isNotEmpty()) {
                    if (isHome) homeName = value else awayName = value
                    homeTitle.text = homeName; awayTitle.text = awayName
                }
            }.setNegativeButton("ANNULLA", null).show()
    }

    private fun toggleTimer() {
        running = !running
        timerButton.text = if (running) "PAUSA" else "RIPRENDI"
        if (running) handler.post(tick) else handler.removeCallbacks(tick)
    }

    private fun updateClock() {
        clock.text = String.format(Locale.ITALY, "%02d:%02d", seconds / 60, seconds % 60)
    }

    private fun adjustTime() {
        val input = EditText(this).apply {
            hint = "Minuti:secondi (es. 12:30)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(String.format(Locale.ITALY, "%02d:%02d", seconds / 60, seconds % 60))
        }
        AlertDialog.Builder(this).setTitle("Imposta cronometro").setView(input)
            .setPositiveButton("APPLICA") { _, _ ->
                val parts = input.text.toString().trim().split(":")
                if (parts.size == 2) {
                    val m = parts[0].toIntOrNull(); val s = parts[1].toIntOrNull()
                    if (m != null && s != null && s in 0..59) { seconds = (m * 60 + s).coerceAtLeast(0); updateClock() }
                }
            }.setNegativeButton("ANNULLA", null).show()
    }

    private fun confirmResetClock() {
        AlertDialog.Builder(this).setMessage("Azzerare il cronometro?")
            .setPositiveButton("AZZERA") { _, _ -> running = false; handler.removeCallbacks(tick); seconds = 0; updateClock(); timerButton.text = "AVVIA" }
            .setNegativeButton("ANNULLA", null).show()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }
}
