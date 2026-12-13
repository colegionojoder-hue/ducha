package com.ducha.voz

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileNotFoundException
import kotlin.concurrent.thread

class VoiceService : Service() {

    private enum class Cmd(val label: String) {
        NEXT("Siguiente"),
        PREVIOUS("Anterior"),
        REPEAT("Repetir"),
        PAUSE("Pausa"),
        PLAY("Continuar"),
        VOL_UP("Volumen arriba"),
        VOL_DOWN("Volumen abajo")
    }

    companion object {
        @Volatile
        var running = false

        @Volatile
        var status = ""

        @Volatile
        var onStatus: ((String) -> Unit)? = null

        private const val CHANNEL = "modo_ducha"
        private const val NOTIF_ID = 1
        private const val RATE = 16000
        private const val GRAMMAR =
            """["celular","siguiente","anterior","repetir","repite","pausa","continuar","reproducir","volumen","arriba","abajo","sube","baja","subir","bajar","[unk]"]"""
    }

    private var started = false
    @Volatile
    private var listening = false
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var recorder: AudioRecord? = null
    private var recordThread: Thread? = null
    private var echo: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioManager
    private lateinit var nm: NotificationManager
    private var lastAction = 0L

    override fun onCreate() {
        super.onCreate()
        running = true
        status = "Cargando voz…"
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Modo Ducha", NotificationManager.IMPORTANCE_LOW)
        )
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ducha:voz").apply {
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = buildNotification("Cargando voz…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        if (!started) {
            started = true
            loadAndListen()
        }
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
                val rec = Recognizer(m, RATE.toFloat(), GRAMMAR)
                if (!running) {
                    rec.close()
                    m.close()
                    return@thread
                }
                model = m
                recognizer = rec
                listening = true
                startRecording(rec)
                update("Di «celular» y un comando")
            } catch (e: Exception) {
                update("Error: ${e.message}")
            }
        }
    }

    private fun createRecorder(source: Int, size: Int) = AudioRecord(
        source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size
    )

    // Micrófono en modo "comunicación": el sistema aplica cancelación de eco y reducción de ruido,
    // lo que ayuda a separar tu voz de la música que suena en el mismo celular.
    private fun startRecording(rec: Recognizer) {
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val size = maxOf(minBuf, RATE) * 2
        var r = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, size)
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            r = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, size)
        }
        val session = r.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            echo = AcousticEchoCanceler.create(session)?.also { it.enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            noise = NoiseSuppressor.create(session)?.also { it.enabled = true }
        }
        r.startRecording()
        recorder = r
        val input = r
        recordThread = thread(name = "voz") {
            val buf = ShortArray(1600)
            try {
                while (listening) {
                    val n = input.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n == 0) continue
                    if (rec.acceptWaveForm(buf, n)) {
                        handle(rec.result, "text")
                    } else {
                        handle(rec.partialResult, "partial")
                    }
                }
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

    private fun parse(after: String): Cmd? = when {
        "siguiente" in after -> Cmd.NEXT
        "anterior" in after -> Cmd.PREVIOUS
        "repetir" in after || "repite" in after -> Cmd.REPEAT
        "pausa" in after -> Cmd.PAUSE
        "continuar" in after || "reproducir" in after -> Cmd.PLAY
        "arriba" in after || "sube" in after || "subir" in after -> Cmd.VOL_UP
        "abajo" in after || "baja" in after || "bajar" in after -> Cmd.VOL_DOWN
        else -> null
    }

    // Corre en el hilo de grabación: reacciona apenas entiende el comando
    private fun handle(hypothesis: String?, field: String) {
        val text = try {
            JSONObject(hypothesis ?: return).optString(field)
        } catch (e: Exception) {
            return
        }
        if (!text.contains("celular")) return
        val cmd = parse(text.substringAfter("celular")) ?: return
        val now = System.currentTimeMillis()
        if (now - lastAction < 1800) return
        lastAction = now

        execute(cmd)
        buzz()
        update("✓ ${cmd.label}")
        recognizer?.reset()
    }

    private fun execute(cmd: Cmd) {
        when (cmd) {
            Cmd.NEXT -> sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            Cmd.PREVIOUS -> {
                sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                handler.postDelayed({ sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }, 300)
            }
            Cmd.REPEAT -> sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            Cmd.PAUSE -> sendKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            Cmd.PLAY -> sendKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            Cmd.VOL_UP -> volume(AudioManager.ADJUST_RAISE)
            Cmd.VOL_DOWN -> volume(AudioManager.ADJUST_LOWER)
        }
    }

    private fun sendKey(code: Int) {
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
        if (!running) return
        status = text
        onStatus?.invoke(text)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        running = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        try { recorder?.stop() } catch (e: Exception) { }
        try { recordThread?.join(1500) } catch (e: Exception) { }
        recorder?.release()
        echo?.release()
        noise?.release()
        recognizer?.close()
        model?.close()
        recorder = null
        echo = null
        noise = null
        recognizer = null
        model = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
