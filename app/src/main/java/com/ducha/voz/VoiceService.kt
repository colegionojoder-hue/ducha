package com.ducha.voz

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileNotFoundException
import kotlin.concurrent.thread

class VoiceService : Service(), RecognitionListener {

    companion object {
        @Volatile
        var running = false
        private const val CHANNEL = "modo_ducha"
        private const val NOTIF_ID = 1
        private const val GRAMMAR =
            """["celular","siguiente","anterior","pausa","pausar","continuar","reproducir","volumen","arriba","abajo","sube","baja","subir","bajar","[unk]"]"""
    }

    private var speech: SpeechService? = null
    private var model: Model? = null
    private lateinit var audio: AudioManager
    private lateinit var nm: NotificationManager
    private var lastAction = 0L

    override fun onCreate() {
        super.onCreate()
        running = true
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Modo Ducha", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = buildNotification("Cargando voz…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        if (speech == null) loadAndListen()
        return START_STICKY
    }

    private fun loadAndListen() {
        thread {
            try {
                val dir = File(filesDir, "model")
                val done = File(filesDir, "model.ok")
                if (!done.exists()) {
                    dir.deleteRecursively()
                    copyAsset("model", dir)
                    done.writeText("ok")
                }
                val m = Model(dir.absolutePath)
                val rec = Recognizer(m, 16000f, GRAMMAR)
                val s = SpeechService(rec, 16000f)
                if (!running) {
                    s.shutdown()
                    m.close()
                    return@thread
                }
                model = m
                speech = s
                s.startListening(this)
                update("Escuchando… di «celular» + comando")
            } catch (e: Exception) {
                update("Error: ${e.message}")
            }
        }
    }

    private fun copyAsset(path: String, dest: File) {
        val list = assets.list(path) ?: return
        if (list.isEmpty()) {
            try {
                dest.parentFile?.mkdirs()
                assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
            } catch (e: FileNotFoundException) {
                dest.mkdirs()
            }
        } else {
            dest.mkdirs()
            for (name in list) copyAsset("$path/$name", File(dest, name))
        }
    }

    private fun handle(hypothesis: String?) {
        val text = try {
            JSONObject(hypothesis ?: return).optString("text")
        } catch (e: Exception) {
            return
        }
        if (!text.contains("celular")) return
        val after = text.substringAfter("celular")
        val now = System.currentTimeMillis()
        if (now - lastAction < 1500) return

        val label: String? = when {
            "siguiente" in after -> { key(KeyEvent.KEYCODE_MEDIA_NEXT); "Siguiente" }
            "anterior" in after -> { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS); "Anterior" }
            "pausa" in after -> { key(KeyEvent.KEYCODE_MEDIA_PAUSE); "Pausa" }
            "continuar" in after || "reproducir" in after -> { key(KeyEvent.KEYCODE_MEDIA_PLAY); "Continuar" }
            "arriba" in after || "sube" in after || "subir" in after -> { volume(AudioManager.ADJUST_RAISE); "Volumen arriba" }
            "abajo" in after || "baja" in after || "bajar" in after -> { volume(AudioManager.ADJUST_LOWER); "Volumen abajo" }
            else -> null
        }
        if (label != null) {
            lastAction = now
            buzz()
            update("Último comando: $label")
        }
    }

    private fun key(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun volume(direction: Int) {
        repeat(2) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        }
    }

    @Suppress("DEPRECATION")
    private fun buzz() {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        v.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun buildNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setContentTitle("Modo Ducha")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

    private fun update(text: String) {
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onResult(hypothesis: String?) = handle(hypothesis)
    override fun onFinalResult(hypothesis: String?) = handle(hypothesis)
    override fun onPartialResult(hypothesis: String?) {}
    override fun onError(exception: Exception?) { update("Error: ${exception?.message}") }
    override fun onTimeout() {}

    override fun onDestroy() {
        running = false
        speech?.stop()
        speech?.shutdown()
        model?.close()
        speech = null
        model = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
