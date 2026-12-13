package com.ducha.voz

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private val bgTop = Color.parseColor("#0F172A")
    private val bgBottom = Color.parseColor("#1E1B4B")
    private val muted = Color.parseColor("#94A3B8")
    private val accent = Color.parseColor("#5EEAD4")

    private lateinit var circle: TextView
    private lateinit var stateLabel: TextView
    private lateinit var statusText: TextView
    private var pulse: ObjectAnimator? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgTop
        window.navigationBarColor = bgBottom

        val scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(bgTop, bgBottom))
            isFillViewport = true
            fitsSystemWindows = true
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(32))
        }
        scroll.addView(
            col,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        col.addView(text("Modo Ducha", 30f, Color.WHITE, bold = true))
        col.addView(text("Controla tu música con la voz", 14f, muted).apply { topPad(dp(4)) })

        circle = TextView(this).apply {
            text = "🎙"
            textSize = 64f
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { toggle() }
        }
        col.addView(circle, LinearLayout.LayoutParams(dp(190), dp(190)).apply { topMargin = dp(36) })

        stateLabel = text("", 20f, Color.WHITE, bold = true).apply { topPad(dp(22)) }
        statusText = text("", 14f, muted).apply { topPad(dp(6)) }
        col.addView(stateLabel)
        col.addView(statusText)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#1AFFFFFF"))
                setStroke(dp(1), Color.parseColor("#22FFFFFF"))
            }
        }
        card.addView(text("COMANDOS", 12f, muted, bold = true))
        card.addView(text("Di siempre «celular» primero", 14f, Color.parseColor("#CBD5E1")).apply { topPad(dp(4)) })
        card.addView(row("siguiente", "Pasa a la siguiente canción"))
        card.addView(row("anterior", "Canción anterior"))
        card.addView(row("repetir", "Reinicia la canción actual"))
        card.addView(row("pausa", "Pausa la música"))
        card.addView(row("continuar", "Reanuda la música"))
        card.addView(row("volumen arriba", "Sube el volumen"))
        card.addView(row("volumen abajo", "Baja el volumen"))
        col.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(32) }
        )

        setContentView(scroll)
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun TextView.topPad(px: Int) = setPadding(0, px, 0, 0)

    private fun row(cmd: String, desc: String): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(4))
        }
        r.addView(TextView(this).apply {
            text = cmd
            textSize = 15f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(dp(130), ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(TextView(this).apply {
            text = desc
            textSize = 15f
            setTextColor(Color.parseColor("#E2E8F0"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return r
    }

    override fun onResume() {
        super.onResume()
        VoiceService.onStatus = { s -> runOnUiThread { statusText.text = s } }
        render()
    }

    override fun onPause() {
        VoiceService.onStatus = null
        pulse?.cancel()
        pulse = null
        super.onPause()
    }

    private fun render() {
        val on = VoiceService.running
        circle.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (on) intArrayOf(Color.parseColor("#14B8A6"), Color.parseColor("#6366F1"))
            else intArrayOf(Color.parseColor("#334155"), Color.parseColor("#1E293B"))
        ).apply {
            shape = GradientDrawable.OVAL
            if (!on) setStroke(dp(2), Color.parseColor("#475569"))
        }
        circle.alpha = if (on) 1f else 0.85f
        stateLabel.text = if (on) "Escuchando" else "Toca para activar"
        statusText.text = if (on) VoiceService.status else "El micrófono está apagado"

        if (on) {
            if (pulse == null) {
                pulse = ObjectAnimator.ofPropertyValuesHolder(
                    circle,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.07f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.07f)
                ).apply {
                    duration = 900
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    start()
                }
            }
        } else {
            pulse?.cancel()
            pulse = null
            circle.scaleX = 1f
            circle.scaleY = 1f
        }
    }

    private fun toggle() {
        if (VoiceService.running) {
            stopService(Intent(this, VoiceService::class.java))
            VoiceService.running = false
            render()
            return
        }
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        start()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            start()
        }
    }

    private fun start() {
        VoiceService.status = "Cargando voz…"
        startForegroundService(Intent(this, VoiceService::class.java))
        VoiceService.running = true
        render()
    }
}
