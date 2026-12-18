package com.negm.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Prototype wake-word service.
 *
 * Uses Android SpeechRecognizer in a restart loop (Arabic, partial results).
 * This is NOT a low-power offline wake-word engine: it can beep, needs the
 * Google speech service, may need internet, and Android/OEM battery savers
 * can stop it. A production version should swap this loop for an offline
 * engine such as Vosk (Arabic model) or Picovoice Porcupine (custom keyword,
 * needs an account/access key) feeding AudioRecord frames to the detector.
 */
class WakeWordService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var lastTriggerAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIF_ID, buildNotification("بيسمع… قول «يا نجم»"))
        tts = TextToSpeech(this, this)
        startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        listening = false
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
        super.onDestroy()
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("خدمة التعرف على الصوت مش متاحة على الجهاز ده")
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(this@WakeWordService)
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        listening = true
        try { recognizer?.startListening(intent) } catch (_: Exception) { scheduleRestart(1200) }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!listening) return
        handler.postDelayed({ if (listening) startListening() }, delayMs)
    }

    private fun checkWakeWord(texts: List<String>?) {
        val joined = texts?.joinToString(" ")?.lowercase(Locale.ROOT) ?: return
        val normalized = joined.replace("ً", "").replace("ٌ", "").replace("ٍ", "")
            .replace("َ", "").replace("ُ", "").replace("ِ", "").replace("ّ", "").replace("ْ", "")
        val hit = listOf("يا نجم", "يانجم", "نجم", "negm", "يا تيدي", "تيدي").any { normalized.contains(it) }
        val now = System.currentTimeMillis()
        if (hit && now - lastTriggerAt > 4000) {
            lastTriggerAt = now
            onWakeWord()
        }
    }

    private fun onWakeWord() {
        val vibrator = getSystemService(Vibrator::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            vibrator?.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
        tts?.speak("معاك يا باشمهندس، اتفضل", TextToSpeech.QUEUE_FLUSH, null, "negm-wake")
        updateNotification("سمعتك يا باشمهندس ✦")
        handler.postDelayed({ updateNotification("بيسمع… قول «يا نجم»") }, 5000)
        // Next step: after the wake reply, capture the following command and
        // send it to the assistant backend / Gemini, then speak the answer.
    }

    override fun onPartialResults(partialResults: Bundle?) =
        checkWakeWord(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
    override fun onResults(results: Bundle?) {
        checkWakeWord(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        scheduleRestart(350)
    }
    override fun onError(error: Int) { scheduleRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500 else 700) }
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts?.language = Locale("ar", "EG")
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "NEGM Assistant", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
                      else Notification.Builder(this)
        return builder.setContentTitle("NEGM ✦ مساعد أحمد فريد")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open).setOngoing(true).build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(text))
    }

    companion object { private const val CHANNEL = "negm_wake"; private const val NOTIF_ID = 42 }
}
