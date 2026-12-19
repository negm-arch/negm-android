package com.negm.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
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
import android.util.Log
import java.util.Locale

/**
 * NEGM wake-word service (v0.3).
 *
 * Fixes over v0.2:
 *  - Pauses completely while MainActivity is in front, so the app's own mic
 *    button and this service never fight over the microphone (that fight was
 *    the on/off beep loop and the "he doesn't hear me" problem).
 *  - Never calls cancel() right before startListening() (that double beep).
 *  - Longer listening window and a gentler restart backoff, so it beeps far
 *    less often and doesn't cut the user off after one second.
 *
 * Still a prototype: it uses the phone's Google speech service in a loop, not
 * an offline wake-word engine. For a production build swap the loop for Vosk
 * (Arabic model) or Picovoice Porcupine on AudioRecord frames.
 */
class WakeWordService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var lastTriggerAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var ttsReady = false
    private var pendingSpeak = false
    private var errorStreak = 0
    private var wakeReplyPending = false

    private fun status(state: String, heard: String = "") {
        getSharedPreferences("negm", Context.MODE_PRIVATE).edit()
            .putString("state", state).putString("heard", heard)
            .putLong("at", System.currentTimeMillis()).apply()
        Log.i("NEGM", "$state heard=$heard")
        updateNotification(if (heard.isBlank()) state else "$state: $heard")
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        startForeground(NOTIF_ID, buildNotification("بيسمع… قول «يا نجم»"))
        status("بيسمع… قول يا نجم")
        tts = TextToSpeech(this, this)
        if (!paused) startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        listening = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
        instance = null
        getSharedPreferences("negm", Context.MODE_PRIVATE).edit().putBoolean("wake_running", false).apply()
        super.onDestroy()
    }

    /** Called by MainActivity.onResume so the app's mic button gets the microphone. */
    fun pauseListening() {
        listening = false
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy(); recognizer = null
        status("متوقف مؤقتًا والتطبيق مفتوح")
    }

    /** Called by MainActivity.onPause. */
    fun resumeListening() {
        if (!listening && !paused) startListening()
    }

    private fun startListening() {
        if (paused) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status("خدمة التعرف على الصوت مش متاحة على الجهاز")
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
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        listening = true
        try { recognizer?.startListening(intent) }
        catch (e: Exception) { status("خطأ بدء الاستماع", e.message ?: ""); scheduleRestart(2000) }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!listening || paused) return
        handler.postDelayed({ if (listening && !paused) startListening() }, delayMs)
    }

    private fun checkWakeWord(texts: List<String>?) {
        val raw = texts?.firstOrNull()?.trim().orEmpty()
        if (raw.isNotBlank()) status("سمعت", raw)
        var n = texts?.joinToString(" ")?.lowercase(Locale.ROOT).orEmpty()
        n = n.replace(Regex("[ًٌٍَُِّْٰ]"), "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه')
            .replace('ى', 'ي').replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val compact = n.replace(" ", "")
        val variants = listOf("يا نجم", "يانجم", "يا نجمه", "يا نجمة", "يا ناجم", "negm", "najm", "يا تيدي", "تيدي", "teddy")
        val hit = variants.any { n.contains(it) || compact.contains(it.replace(" ", "")) }
        val now = System.currentTimeMillis()
        if (hit && now - lastTriggerAt > 5000) { lastTriggerAt = now; onWakeWord() }
    }

    private fun onWakeWord() {
        val vibrator = getSystemService(Vibrator::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            vibrator?.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
        wakeReplyPending = !ttsReady
        if (ttsReady) tts?.speak("معاك يا باشمهندس، اتفضل", TextToSpeech.QUEUE_FLUSH, null, "negm-wake")
        status("سمعتك يا باشمهندس ✦")
        handler.postDelayed({ if (listening && !paused) updateNotification("بيسمع… قول «يا نجم»") }, 5000)
    }

    override fun onPartialResults(partialResults: Bundle?) =
        checkWakeWord(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))

    override fun onResults(results: Bundle?) {
        checkWakeWord(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        scheduleRestart(1200)
    }

    override fun onError(error: Int) {
        errorStreak++
        val name = when (error) {
            1 -> "شبكة"; 2 -> "شبكة"; 3 -> "صوت"; 4 -> "سيرفر"; 5 -> "عميل"
            6 -> "مفيش كلام"; 7 -> "مش فاهم"; 8 -> "مشغول"; 9 -> "صلاحية"; else -> "خطأ $error"
        }
        status("بيعيد الاستماع ($name)")
        if (error == 8 || error == 5 || error == 9) { recognizer?.destroy(); recognizer = null }
        scheduleRestart(minOf(6000L, 1200L * errorStreak))
    }

    override fun onReadyForSpeech(params: Bundle?) { errorStreak = 0; status("بيسمع… قول يا نجم") }
    override fun onBeginningOfSpeech() { status("بيسمع كلامك…") }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("ar", "EG")
            ttsReady = true
            if (wakeReplyPending) {
                wakeReplyPending = false
                tts?.speak("معاك يا باشمهندس، اتفضل", TextToSpeech.QUEUE_FLUSH, null, "negm-wake")
            }
        }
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
        try { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(text)) } catch (_: Exception) {}
    }

    companion object {
        private const val CHANNEL = "negm_wake"
        private const val NOTIF_ID = 42

        @Volatile var paused = false
        @Volatile private var instance: WakeWordService? = null

        @JvmName("setPausedState") fun setPaused(p: Boolean) {
            paused = p
            val s = instance ?: return
            if (p) s.pauseListening() else s.resumeListening()
        }
    }
}
