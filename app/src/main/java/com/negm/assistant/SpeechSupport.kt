package com.negm.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Picks a speech-recognition engine + language combination that actually
 * works on this phone.
 *
 * Diagnosis (screenshot "بيجرّب محرك تاني (ar)…" even after enabling
 * Google voice input): the old candidate order tried the EXPLICIT Google
 * RecognitionService component first. On Samsung that component is the
 * on-device Google speech service, which only accepts languages whose
 * model is downloaded — it rejects ar-EG/ar online with error 12
 * (ERROR_LANGUAGE_NOT_SUPPORTED) no matter what the user enabled.
 * The ONLINE Google recognizer is reached through the system DEFAULT
 * service (the one the user picks in voice-input settings), so the
 * default service must be tried FIRST, then the Android 12+ on-device
 * recognizer (createOnDeviceSpeechRecognizer), then explicit components.
 */
object SpeechSupport {

    enum class Kind { DEFAULT, ON_DEVICE, EXPLICIT }

    data class Candidate(
        val kind: Kind,
        val component: ComponentName?,   // only for EXPLICIT
        val language: String,            // "" = omit, use engine's configured language
        val preferOffline: Boolean
    ) {
        val label: String
            get() {
                val engine = when (kind) {
                    Kind.DEFAULT -> "الافتراضي"
                    Kind.ON_DEVICE -> "محرك الجهاز"
                    Kind.EXPLICIT -> component?.packageName ?: "محرك صريح"
                }
                val lang = language.ifBlank { "لغة الجهاز" }
                return "$engine / $lang / " + if (preferOffline) "أوفلاين" else "أونلاين"
            }
    }

    private const val PREFS = "negm_speech"
    private const val TAG = "NEGM"

    /** Google engines first, Samsung last, everything else in between. */
    fun recognitionServices(context: Context): List<ComponentName> {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentServices(intent, PackageManager.MATCH_ALL)
            }
        } catch (e: Exception) {
            Log.w(TAG, "queryIntentServices failed", e)
            emptyList()
        }
        val components = services.mapNotNull { info ->
            val si = info.serviceInfo ?: return@mapNotNull null
            if (!si.exported) return@mapNotNull null
            ComponentName(si.packageName, si.name)
        }.distinct()
        fun rank(c: ComponentName): Int = when {
            c.packageName.startsWith("com.google.") -> 0
            c.packageName.startsWith("com.samsung.") -> 2
            else -> 1
        }
        val sorted = components.sortedBy { rank(it) }
        Log.i(TAG, "recognition services: ${sorted.joinToString { it.flattenToShortString() }}")
        return sorted
    }

    fun onDeviceAvailable(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 &&
            try { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
            catch (e: Exception) { false }

    fun candidates(context: Context): List<Candidate> {
        val services = recognitionServices(context)
        val google = services.firstOrNull { it.packageName.startsWith("com.google.") }
        val others = services.filter { it != google }

        val combos = mutableListOf<Candidate>()
        // 1) System default FIRST: this is the engine the user selected in
        //    voice-input settings; with Google selected it is the online
        //    Google recognizer, which supports ar-EG.
        combos += Candidate(Kind.DEFAULT, null, "ar-EG", false)
        combos += Candidate(Kind.DEFAULT, null, "ar", false)
        // 2) Android 12+ on-device recognizer (works if Arabic model installed).
        if (onDeviceAvailable(context)) {
            combos += Candidate(Kind.ON_DEVICE, null, "ar-EG", true)
            combos += Candidate(Kind.ON_DEVICE, null, "ar", true)
        }
        // 3) Default with NO language extra: use whatever language the user
        //    configured in the engine (often Arabic already).
        combos += Candidate(Kind.DEFAULT, null, "", false)
        // 4) Explicit Google component: on-device only on Samsung, so
        //    offline first; online as a last Google attempt.
        if (google != null) {
            combos += Candidate(Kind.EXPLICIT, google, "ar-EG", true)
            combos += Candidate(Kind.EXPLICIT, google, "ar", true)
            combos += Candidate(Kind.EXPLICIT, google, "ar-EG", false)
        }
        // 5) Any other explicit engine (Samsung last).
        for (svc in others) {
            combos += Candidate(Kind.EXPLICIT, svc, "ar-EG", false)
            combos += Candidate(Kind.EXPLICIT, svc, "", false)
        }

        val distinct = combos.distinct()
        val saved = loadWorking(context)
        return if (saved != null && saved in distinct) {
            listOf(saved) + distinct.filter { it != saved }
        } else distinct
    }

    fun createRecognizer(context: Context, candidate: Candidate): SpeechRecognizer =
        when (candidate.kind) {
            Kind.ON_DEVICE ->
                if (Build.VERSION.SDK_INT >= 31)
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
            Kind.EXPLICIT ->
                if (candidate.component != null)
                    SpeechRecognizer.createSpeechRecognizer(context, candidate.component)
                else SpeechRecognizer.createSpeechRecognizer(context)
            Kind.DEFAULT -> SpeechRecognizer.createSpeechRecognizer(context)
        }

    /** Minimal standard extras only; non-standard ones made some engines reject. */
    fun recognizerIntent(context: Context, candidate: Candidate): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (candidate.language.isNotBlank()) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, candidate.language)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, candidate.preferOffline)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

    fun saveWorking(context: Context, candidate: Candidate) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("kind", candidate.kind.name)
            .putString("pkg", candidate.component?.packageName)
            .putString("cls", candidate.component?.className)
            .putString("lang", candidate.language)
            .putBoolean("offline", candidate.preferOffline)
            .apply()
        Log.i(TAG, "working speech combo saved: ${candidate.label}")
    }

    private fun loadWorking(context: Context): Candidate? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Old format had no "kind" and saved the failing explicit Google
        // combo; ignore it so the new default-first order gets a chance.
        val kindName = p.getString("kind", null) ?: return null
        val kind = try { Kind.valueOf(kindName) } catch (e: Exception) { return null }
        val lang = p.getString("lang", null) ?: return null
        val pkg = p.getString("pkg", null)
        val cls = p.getString("cls", null)
        val component = if (pkg != null && cls != null) ComponentName(pkg, cls) else null
        return Candidate(kind, component, lang, p.getBoolean("offline", false))
    }

    fun clearWorking(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
