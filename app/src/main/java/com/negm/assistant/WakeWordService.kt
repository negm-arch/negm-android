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
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Wake-word service ("يا نجم").
 *
 * Error 12 fix: 12 = ERROR_LANGUAGE_NOT_SUPPORTED. Samsung's default
 * recognition service rejects ar-EG, so we (a) prefer Google's engine
 * explicitly, (b) probe supported languages via checkRecognitionSupport
 * on Android 13+, (c) fall back ar-EG -> ar -> default locale and
 * online -> offline on error 12/13 instead of retrying the same combo,
 * and (d) stop the restart loop (retry after 60 s) once every combo has
 * been rejected, instead of beeping forever.
 *
 * Still not a low-power offline wake-word engine: Google's recognizer can
 * beep on restart and may need internet unless the Arabic on-device model
 * is installed.
 */
class WakeWordService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var running = false
    private var restartPending = false
    private var lastTriggerAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var ttsReady = false
    private var pendingSpeak = false
    private var errorStreak = 0

    private var candidates: List<SpeechSupport.Candidate> = emptyList()
    private var candidateIndex = 0
    private var generation = 0          // invalidates stale watchdog timers
    private var provenCandidate = false // current combo reached onReadyForSpeech
    private var unprovenErrors = 0      // errors before onReady on this combo

    private val candidate: SpeechSupport.Candidate?
        get() = candidates.getOrNull(candidateIndex)

    private fun status(state: String, heard: String = "") {
        getSharedPreferences("negm", Context.MODE_PRIVATE).edit()
            .putString("state", state).putString("heard", heard)
            .putLong("at", System.currentTimeMillis()).apply()
        Log.i(TAG, "$state heard=$heard combo=${candidate?.label}")
        updateNotification(if (heard.isBlank()) state else "$state: $heard")
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        running = true
        startForeground(NOTIF_ID, buildNotification("بيجهّز المايك…"))
        status("بيجهّز المايك…")
        tts = TextToSpeech(this, this)
        candidates = SpeechSupport.candidates(this)
        candidateIndex = 0
        probeSupportThenStart()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false; listening = false; generation++
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
        super.onDestroy()
    }

    /**
     * Android 13+: ask the Google engine which languages it really supports
     * (installed on-device vs online) and put a supported Arabic combo first.
     * Any failure/timeout just falls through to candidate iteration.
     */
    private fun probeSupportThenStart() {
        // Probe the DEFAULT engine (the one the user selected, e.g. Google
        // online) — probing the explicit Google component only reports the
        // on-device service, which is what rejected Arabic before.
        if (Build.VERSION.SDK_INT < 33) { startListening(); return }
        var finished = false
        var probe: SpeechRecognizer? = null
        fun finish() {
            if (finished) return
            finished = true
            try { probe?.destroy() } catch (e: Exception) { }
            probe = null
            // Give the probe time to fully release the mic/engine, otherwise
            // the real session dies with ERROR_CLIENT/BUSY and never proves.
            if (running) handler.postDelayed({ if (running) startListening() }, 1200)
        }
        handler.postDelayed({ finish() }, 3500)
        try {
            val defaultCandidate = SpeechSupport.Candidate(
                SpeechSupport.Kind.DEFAULT, null, "ar-EG", false)
            probe = SpeechSupport.createRecognizer(this, defaultCandidate)
            val intent = SpeechSupport.recognizerIntent(this, defaultCandidate)
            val mainExecutor = Executor { r -> handler.post(r) }
            probe?.checkRecognitionSupport(intent, mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    val installed = support.installedOnDeviceLanguages
                    val online = support.onlineLanguages
                    val downloadable = support.supportedOnDeviceLanguages
                    Log.i(TAG, "support installed=$installed online=$online downloadable=$downloadable")
                    status("محرك الصوت: عربي أونلاين=${online.any { it.startsWith("ar") }} " +
                        "أوفلاين=${installed.any { it.startsWith("ar") }}")
                    val installedAr = listOf("ar-EG", "ar").firstOrNull { it in installed }
                    val onlineAr = listOf("ar-EG", "ar").firstOrNull { it in online }
                    val best = when {
                        onlineAr != null -> SpeechSupport.Candidate(
                            SpeechSupport.Kind.DEFAULT, null, onlineAr, false)
                        installedAr != null && SpeechSupport.onDeviceAvailable(this@WakeWordService) ->
                            SpeechSupport.Candidate(
                                SpeechSupport.Kind.ON_DEVICE, null, installedAr, true)
                        else -> null
                    }
                    if (best != null) {
                        candidates = listOf(best) + candidates.filter { it != best }
                        candidateIndex = 0
                    } else if (Build.VERSION.SDK_INT >= 34 &&
                        downloadable.any { it.startsWith("ar") }
                    ) {
                        try { probe?.triggerModelDownload(intent) } catch (e: Exception) {
                            Log.w(TAG, "triggerModelDownload failed", e)
                        }
                        status("بينزّل موديل العربي… فعّل النت واستنى شوية")
                    }
                    finish()
                }
                override fun onError(error: Int) {
                    Log.w(TAG, "checkRecognitionSupport error=$error")
                    finish()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "probe failed", e)
            finish()
        }
    }

    private fun startListening() {
        if (!running || listening) return
        val current = candidate
        if (current == null) { onAllCandidatesRejected(); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status("خدمة التعرف على الصوت مش متاحة — فعّل Google Voice Typing من الإعدادات")
            scheduleRestart(60_000)
            return
        }
        if (recognizer == null) {
            recognizer = SpeechSupport.createRecognizer(this, current).apply {
                setRecognitionListener(this@WakeWordService)
            }
        }
        listening = true
        provenCandidate = false
        status("بيجرّب: ${current.label}")
        val gen = ++generation
        try {
            recognizer?.startListening(SpeechSupport.recognizerIntent(this, current))
            // Watchdog: only for THIS session, not later restarts.
            handler.postDelayed({
                if (running && listening && gen == generation) {
                    Log.w(TAG, "watchdog: no callback in 25s proven=$provenCandidate")
                    listening = false
                    recognizer?.destroy(); recognizer = null
                    if (provenCandidate) scheduleRestart(1500)
                    else advanceCandidate("watchdog unproven")
                }
            }, 25_000)
        } catch (e: Exception) {
            listening = false
            status("خطأ بدء الاستماع", e.message ?: "")
            advanceCandidate("start exception")
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        listening = false
        if (!running || restartPending) return
        restartPending = true
        handler.postDelayed({
            restartPending = false
            if (running) startListening()
        }, delayMs)
    }

    /** Error 12/13: this service/language/offline combo is rejected — try the next one. */
    private fun advanceCandidate(reason: String) {
        listening = false
        recognizer?.destroy(); recognizer = null
        candidateIndex++
        errorStreak = 0
        unprovenErrors = 0
        SpeechSupport.clearWorking(this)
        val next = candidate
        if (next == null) {
            onAllCandidatesRejected()
        } else {
            Log.i(TAG, "advancing candidate ($reason) -> ${next.label}")
            status("بيجرّب محرك تاني: ${next.label}")
            scheduleRestart(2000)
        }
    }

    private fun onAllCandidatesRejected() {
        // Do not beep-loop forever: tell the user what to fix, retry in 60 s
        // from the top (e.g. after they install/enable Arabic voice typing).
        SpeechSupport.clearWorking(this)
        status("المايك مش قابل العربي — افتح إعدادات الإدخال الصوتي وفعّل Google ونزّل العربي")
        candidateIndex = 0
        candidates = SpeechSupport.candidates(this)
        scheduleRestart(60_000)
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
        val variants = listOf(
            "يا نجم", "يانجم", "نجم", "يا نجمه", "نجمه", "انجم", "ناجم", "يا ناجم",
            "negm", "najm", "يا تيدي", "تيدي", "يا تدي", "تدي", "teddy"
        )
        val hit = variants.any { n.contains(it) || compact.contains(it.replace(" ", "")) }
        val now = System.currentTimeMillis()
        if (hit && now - lastTriggerAt > 4000) { lastTriggerAt = now; onWakeWord() }
    }

    private fun onWakeWord() {
        val vibrator = getSystemService(Vibrator::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            vibrator?.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
        if (ttsReady) tts?.speak("معاك يا باشمهندس، اتفضل", TextToSpeech.QUEUE_FLUSH, null, "negm-wake")
        else pendingSpeak = true
        status("سمعتك يا باشمهندس ✦")
        handler.postDelayed({ updateNotification("بيسمع… قول «يا نجم»") }, 5000)
    }

    override fun onPartialResults(partialResults: Bundle?) =
        checkWakeWord(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))

    override fun onResults(results: Bundle?) {
        checkWakeWord(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        errorStreak = 0
        scheduleRestart(1000)
    }

    override fun onError(error: Int) {
        listening = false
        val name = when (error) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "مهلة شبكة"
            SpeechRecognizer.ERROR_NETWORK -> "شبكة"
            SpeechRecognizer.ERROR_AUDIO -> "صوت"
            SpeechRecognizer.ERROR_SERVER -> "سيرفر"
            SpeechRecognizer.ERROR_CLIENT -> "عميل"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "مفيش كلام"
            SpeechRecognizer.ERROR_NO_MATCH -> "مش فاهم"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "مشغول"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "صلاحية"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "طلبات كتير"
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "السيرفر فصل"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "اللغة غير مدعومة 12"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "اللغة غير متاحة 13"
            else -> "خطأ $error"
        }
        Log.w(TAG, "onError=$error ($name) combo=${candidate?.label} proven=$provenCandidate")
        when (error) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                // The whole point of the fix: never retry this combo.
                if (provenCandidate) {
                    // It worked before (model removed / went offline): one
                    // slow retry, then fall through to other combos.
                    provenCandidate = false
                    status("اللغة وقفت فجأة، بيجرّب تاني…")
                    scheduleRestart(5000)
                } else {
                    advanceCandidate(name)
                }
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                status("محتاج صلاحية المايك من إعدادات التطبيق")
                scheduleRestart(60_000)
            }
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_NO_MATCH -> {
                if (provenCandidate) {
                    // Normal silence: restart gently, do not count as failure.
                    scheduleRestart(1500)
                } else if (++unprovenErrors >= 3) {
                    advanceCandidate(name)
                } else scheduleRestart(1500)
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_AUDIO -> {
                recognizer?.destroy(); recognizer = null
                if (!provenCandidate && ++unprovenErrors >= 3) advanceCandidate(name)
                else scheduleRestart(3000)
            }
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER -> {
                errorStreak++
                val delay = minOf(30_000L, 2000L * (1 shl minOf(errorStreak, 4)))
                status("مشكلة شبكة/سيرفر ($name)، هيعيد بعد ${delay / 1000} ثانية")
                scheduleRestart(delay)
            }
            else -> {
                errorStreak++
                status("بيعيد الاستماع ($name)")
                scheduleRestart(minOf(15_000L, 2000L * errorStreak))
            }
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {
        errorStreak = 0
        unprovenErrors = 0
        provenCandidate = true
        candidate?.let { SpeechSupport.saveWorking(this, it) }
        status("بيسمع… قول يا نجم")
    }

    override fun onBeginningOfSpeech() { status("بيسمع كلامك…") }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ar", "EG"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale("ar"))
            }
            ttsReady = true
            if (pendingSpeak) {
                pendingSpeak = false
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
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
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

    companion object {
        private const val TAG = "NEGM"
        private const val CHANNEL = "negm_wake"
        private const val NOTIF_ID = 42
    }
}
