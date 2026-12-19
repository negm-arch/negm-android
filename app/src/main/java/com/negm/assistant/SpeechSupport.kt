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
 * Error 12 (ERROR_LANGUAGE_NOT_SUPPORTED) looped forever on Samsung because
 * the default recognition service there does not accept "ar-EG", and the old
 * code retried the exact same service/language/offline combination.
 *
 * Strategy:
 *  1. Enumerate installed RecognitionService providers (needs the <queries>
 *     entry in the manifest on Android 11+), preferring Google's engines
 *     over Samsung's, which is the one rejecting Arabic.
 *  2. Try candidates in order: ar-EG online, ar online, ar-EG offline,
 *     ar offline, then the phone's default locale. On error 12/13 the
 *     caller advances to the next candidate instead of looping.
 *  3. Remember the first combination that reaches onReadyForSpeech and
 *     try it first next time.
 */
object SpeechSupport {

    data class Candidate(
        val component: ComponentName?,   // null = system default service
        val language: String,
        val preferOffline: Boolean
    ) {
        val label: String
            get() = "${component?.packageName ?: "default"} / $language / " +
                if (preferOffline) "offline" else "online"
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

    fun candidates(context: Context): List<Candidate> {
        val services = recognitionServices(context)
        // Explicit Google component first, then system default, then the rest.
        val orderedServices = mutableListOf<ComponentName?>()
        services.firstOrNull { it.packageName.startsWith("com.google.") }
            ?.let { orderedServices.add(it) }
        orderedServices.add(null)
        services.filter { it !in orderedServices }.forEach { orderedServices.add(it) }

        val combos = mutableListOf<Candidate>()
        // Online Arabic first (Google online supports ar-EG), then offline
        // Arabic (only if the on-device model is installed), then default.
        for (offline in listOf(false, true)) {
            for (lang in listOf("ar-EG", "ar")) {
                for (svc in orderedServices) combos.add(Candidate(svc, lang, offline))
            }
        }
        val defaultLang = java.util.Locale.getDefault().toLanguageTag()
        if (defaultLang.isNotBlank() && !defaultLang.startsWith("ar")) {
            for (svc in orderedServices) combos.add(Candidate(svc, defaultLang, false))
        }

        val saved = loadWorking(context)
        val distinct = combos.distinct()
        return if (saved != null && saved in distinct) {
            listOf(saved) + distinct.filter { it != saved }
        } else distinct
    }

    fun createRecognizer(context: Context, candidate: Candidate): SpeechRecognizer {
        return if (candidate.component != null) {
            SpeechRecognizer.createSpeechRecognizer(context, candidate.component)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
    }

    /** Minimal intent: extra non-standard extras made some Samsung engines reject the request. */
    fun recognizerIntent(context: Context, candidate: Candidate): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, candidate.language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, candidate.language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, candidate.preferOffline)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

    fun saveWorking(context: Context, candidate: Candidate) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("pkg", candidate.component?.packageName)
            .putString("cls", candidate.component?.className)
            .putString("lang", candidate.language)
            .putBoolean("offline", candidate.preferOffline)
            .apply()
        Log.i(TAG, "working speech combo saved: ${candidate.label}")
    }

    private fun loadWorking(context: Context): Candidate? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lang = p.getString("lang", null) ?: return null
        val pkg = p.getString("pkg", null)
        val cls = p.getString("cls", null)
        val component = if (pkg != null && cls != null) ComponentName(pkg, cls) else null
        return Candidate(component, lang, p.getBoolean("offline", false))
    }

    fun clearWorking(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
