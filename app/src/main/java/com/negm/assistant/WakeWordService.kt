package com.negm.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    private var errorStreak = 0
    private var wakeReplyPending = false
    private var lastStatusText = ""

    // Language fallbacks, tried in this order only when the engine rejects
    // the current one with error 12/13. "" = omit EXTRA_LANGUAGE and let the
    // engine use its own configured language. Duplicates (e.g. the device
    // language already being ar-EG) are removed so a rejected combination
    // is never retried in the same round.
    private val languageOptions: List<String> by lazy {
        listOf("ar-EG", "ar", Locale.getDefault().toLanguageTag(), "").distinct()
    }
    private var languageIndex = 0
    private val rejectedLanguages = mutableSetOf<String>()
    private var languageRetryAt = 0L
    private var restartRunnable: Runnable? = null

    private fun languageLabel(language: String): String =
        language.ifBlank { "لغة الجهاز الافتراضية" }

    private fun status(state: String, heard: String = "") {
        val text = if (heard.isBlank()) state else "$state: $heard"
        if (text == lastStatusText) return
        lastStatusText = text
        getSharedPreferences("negm", Context.MODE_PRIVATE).edit()
            .putString("state", state).putString("heard", heard)
            .putLong("at", System.currentTimeMillis()).apply()
        Log.i("NEGM", "$state heard=$heard")
        updateNotification(text)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        getSharedPreferences("negm", Context.MODE_PRIVATE).edit()
            .putBoolean("wake_running", true).apply()
        try {
            startForeground(NOTIF_ID, buildNotification(
                if (paused) "متوقف مؤقتًا والتطبيق مفتوح" else "بيسمع… قول «يا نجم»"))
        } catch (e: Exception) {
            // Android 14+ refuses a microphone foreground service without the
            // RECORD_AUDIO permission; report instead of crashing.
            status("مش قادر يبدأ الاستماع في الخلفية", e.message ?: "")
            stopSelf()
            return
        }
        tts = TextToSpeech(this, this)
        if (paused) status("متوقف مؤقتًا والتطبيق مفتوح") else startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A repeated start (or a sticky restart) must actually resume
        // listening, not just keep the foreground notification alive.
        if (!paused && !listening) startListening()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        listening = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
        if (instance === this) {
            instance = null
            try { getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) } catch (_: Exception) {}
        }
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
        val now = System.currentTimeMillis()
        if (now < languageRetryAt) {
            // Every language was rejected: stay quiet (no beep loop) until
            // the 60-second retry time, even across pause/resume.
            listening = true
            status("محرك الصوت رفض كل اللغات المتاحة — هيعيد المحاولة بعد دقيقة")
            scheduleRestart(languageRetryAt - now)
            return
        }
        if (languageRetryAt != 0L) {
            // The quiet minute is over; the user may have fixed the voice
            // settings meanwhile, so start the fallback order from scratch.
            languageRetryAt = 0L
            rejectedLanguages.clear()
            languageIndex = 0
        }
        while (languageIndex < languageOptions.size &&
            languageOptions[languageIndex] in rejectedLanguages) languageIndex++
        if (languageIndex >= languageOptions.size) {
            listening = true
            languageRetryAt = now + 60_000L
            status("محرك الصوت رفض كل اللغات المتاحة — هيعيد المحاولة بعد دقيقة")
            scheduleRestart(60_000L)
            return
        }
        listening = true
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            status("صلاحية المايك مش متاحة — فعّلها من إعدادات التطبيق")
            scheduleRestart(60_000L)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status("خدمة التعرف على الصوت مش متاحة على الجهاز — هيعيد المحاولة بعد دقيقة")
            scheduleRestart(60_000L)
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(this@WakeWordService)
            }
        }
        val language = languageOptions[languageIndex]
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (language.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        try { recognizer?.startListening(intent) }
        catch (e: Exception) { status("خطأ بدء الاستماع", e.message ?: ""); scheduleRestart(2000) }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!listening || paused) return
        // One pending restart at most, so onResults + onError (or repeated
        // errors) can never stack up overlapping startListening() calls.
        restartRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            restartRunnable = null
            if (listening && !paused) startListening()
        }
        restartRunnable = runnable
        handler.postDelayed(runnable, delayMs)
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

    override fun onPartialResults(partialResults: Bundle?) {
        // Late callbacks after pausing (app in front) must not trigger the
        // wake reply or overwrite the paused status.
        if (paused) return
        checkWakeWord(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
    }

    override fun onResults(results: Bundle?) {
        if (paused) return
        checkWakeWord(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        scheduleRestart(1200)
    }

    override fun onError(error: Int) {
        if (paused) return
        errorStreak++
        val name = when (error) {
            1 -> "شبكة"; 2 -> "شبكة"; 3 -> "صوت"; 4 -> "سيرفر"; 5 -> "عميل"
            6 -> "مفيش كلام"; 7 -> "مش فاهم"; 8 -> "المحرك مشغول"; 9 -> "صلاحية المايك مرفوضة"
            10 -> "طلبات كتير على محرك الصوت"; 11 -> "محرك الصوت فصل"
            12 -> "اللغة غير مدعومة"; 13 -> "اللغة مش متاحة حاليًا"
            else -> "خطأ $error"
        }
        if (error == 12 || error == 13) {
            // Never retry the rejected language in this round: advance to
            // the next fallback, or go quiet for 60 seconds when none is
            // left instead of beeping every few seconds forever.
            val rejected = languageOptions.getOrNull(languageIndex).orEmpty()
            rejectedLanguages += rejected
            languageIndex++
            while (languageIndex < languageOptions.size &&
                languageOptions[languageIndex] in rejectedLanguages) languageIndex++
            recognizer?.destroy(); recognizer = null
            if (languageIndex >= languageOptions.size) {
                languageRetryAt = System.currentTimeMillis() + 60_000L
                errorStreak = 0
                status("محرك الصوت رفض كل اللغات المتاحة (خطأ $error: $name) — هيعيد المحاولة بعد دقيقة")
                scheduleRestart(60_000L)
            } else {
                status("اللغة ${languageLabel(rejected)} اترفضت (خطأ $error: $name) — بيجرّب ${languageLabel(languageOptions[languageIndex])}")
                scheduleRestart(1500)
            }
            return
        }
        status("بيعيد الاستماع ($name)")
        if (error == 8 || error == 5 || error == 9) { recognizer?.destroy(); recognizer = null }
        val delay = when (error) {
            // Silence / no-match are the normal wake-word loop: restart fast.
            6, 7 -> 1200L
            // Retrying a denied mic permission every few seconds only beeps.
            9 -> 60_000L
            // Too many requests: back off properly instead of hammering.
            10 -> 30_000L
            11 -> minOf(30_000L, 5000L * errorStreak)
            else -> minOf(30_000L, 1200L * errorStreak)
        }
        scheduleRestart(delay)
    }

    override fun onReadyForSpeech(params: Bundle?) {
        if (paused) return
        // This language works: keep it for the next rounds instead of
        // re-testing the rejected ones (and beeping) every restart.
        errorStreak = 0
        languageRetryAt = 0L
        status("بيسمع… قول يا نجم")
    }
    override fun onBeginningOfSpeech() { status("بيسمع كلامك…") }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            // ar-EG voice data may be missing; fall back to generic Arabic
            // instead of silently keeping a non-Arabic voice.
            val result = tts?.setLanguage(Locale("ar", "EG")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            if (result < 0) tts?.setLanguage(Locale("ar"))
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

        // @JvmName avoids the JVM clash with the setter generated for the
        // `paused` property above (setPaused(Boolean) would be generated twice).
        @JvmName("setPausedState")
        fun setPaused(p: Boolean) {
            paused = p
            val s = instance ?: return
            if (p) s.pauseListening() else s.resumeListening()
        }
    }
}
