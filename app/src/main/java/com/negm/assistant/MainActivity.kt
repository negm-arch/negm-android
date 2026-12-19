package com.negm.assistant

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private val GOLD = Color.rgb(212, 175, 55)
    private val GOLD2 = Color.rgb(240, 210, 120)
    private val BG = Color.rgb(10, 10, 12)
    private val CARD = Color.rgb(24, 24, 28)
    private val MUTED = Color.rgb(180, 175, 165)
    private lateinit var content: FrameLayout
    private lateinit var navRow: LinearLayout
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var callStatus: TextView? = null
    private var chatBox: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var statusView: TextView? = null
    private val ticker = object : Runnable {
        override fun run() { refreshStatus(); uiHandler.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG; window.navigationBarColor = BG
        tts = TextToSpeech(this, this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(header())
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(16,16,19))
            setPadding(dp(6), dp(6), dp(6), dp(10))
        }
        root.addView(navRow)
        setContentView(root)
        buildNav(0); showHome()
        uiHandler.post(ticker)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts?.language = Locale("ar", "EG")
    }
    override fun onDestroy() { tts?.shutdown(); recognizer?.destroy(); super.onDestroy() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun cardBg(stroke: Boolean = true) = GradientDrawable().apply {
        setColor(CARD); cornerRadius = dp(18).toFloat()
        if (stroke) setStroke(dp(1), Color.rgb(90, 75, 35))
    }
    private fun goldBtn(text: String, filled: Boolean = true) = Button(this).apply {
        this.text = text; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (filled) Color.BLACK else GOLD2)
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            if (filled) setColor(GOLD) else { setColor(Color.TRANSPARENT); setStroke(dp(1), GOLD) }
        }
        setPadding(dp(18), dp(10), dp(18), dp(10))
    }
    private fun title(t: String, size: Float = 26f) = TextView(this).apply {
        text = t; textSize = size; setTextColor(GOLD2); typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
    }
    private fun body(t: String, size: Float = 16f, color: Int = Color.WHITE) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        setLineSpacing(0f, 1.35f)
    }
    private fun img(res: Int, h: Int) = ImageView(this).apply {
        setImageResource(res); scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }
    private fun scroll(child: View) = ScrollView(this).apply {
        isFillViewport = true; addView(child)
    }
    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24))
    }
    private fun spacer(h: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }

    private fun header(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10)); setBackgroundColor(Color.rgb(14,14,17))
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_emblem); scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12),0,0,0) }
        col.addView(TextView(this).apply {
            text = "NEGM ✦ أحمد فريد"; textSize = 19f; setTextColor(GOLD2)
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = "Architecture Engineer"; textSize = 12f; setTextColor(MUTED)
        })
        row.addView(col)
        return row
    }

    private fun buildNav(active: Int) {
        navRow.removeAllViews()
        val items = listOf("⌂\nالرئيسية", "💬\nشات", "🎙\nمكالمة", "✦\nأعمالي")
        items.forEachIndexed { i, label ->
            navRow.addView(Button(this).apply {
                text = label; textSize = 13f
                setTextColor(if (i == active) Color.BLACK else MUTED)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (i == active) setColor(GOLD) else setColor(Color.TRANSPARENT)
                }
                setOnClickListener {
                    buildNav(i)
                    when (i) { 0 -> showHome(); 1 -> showChat(); 2 -> showCall(); else -> showWorks() }
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
            })
        }
    }

    private fun showHome() {
        val p = page()
        p.addView(img(R.drawable.negm_logo_main, 300))
        p.addView(spacer(14))
        p.addView(title("معاك يا باشمهندس ✦"))
        p.addView(spacer(8))
        p.addView(body("مساعدك الشخصي NEGM\nقول «يا نجم» من برا التطبيق، أو كلّمني شات ومكالمة صوتية من هنا.", 16f, MUTED))
        p.addView(spacer(18))
        statusView = body("", 15f, GOLD2).apply {
            background = cardBg(); setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        p.addView(statusView)
        p.addView(spacer(16))
        p.addView(goldBtn("تشغيل الاستماع في الخلفية").apply {
            setOnClickListener { requestPermissionsAndStart() }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("إيقاف الاستماع", false).apply {
            setOnClickListener { stopService(Intent(this@MainActivity, WakeWordService::class.java)) }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("السماح بالعمل بدون تقييد البطارية", false).apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("إعدادات الإدخال الصوتي (تفعيل Google والعربي)", false).apply {
            setOnClickListener {
                try { startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                catch (e: Exception) { Toast.makeText(this@MainActivity, "افتح الإعدادات > الإدارة العامة > الإدخال الصوتي وفعّل Google", Toast.LENGTH_LONG).show() }
            }
        })
        content.removeAllViews(); content.addView(scroll(p)); refreshStatus()
    }

    private fun refreshStatus() {
        val prefs = getSharedPreferences("negm", MODE_PRIVATE)
        statusView?.text = "الحالة: " + (prefs.getString("state", "مش شغال") ?: "") +
            "\nآخر كلام سمعه: " + (prefs.getString("heard", "—") ?: "—")
    }

    // ---------- Chat ----------
    private fun showChat() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        chatScroll = ScrollView(this).apply { addView(chatBox) }
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12)); setBackgroundColor(Color.rgb(16,16,19))
        }
        val input = EditText(this).apply {
            hint = "اكتب رسالتك…"; setHintTextColor(MUTED); setTextColor(Color.WHITE)
            background = cardBg(); setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        inputRow.addView(input)
        inputRow.addView(goldBtn("إرسال").apply {
            setOnClickListener {
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) { input.setText(""); addBubble(text, true); replyTo(text) }
            }
        })
        root.addView(inputRow)
        content.removeAllViews(); content.addView(root)
        addBubble("أهلاً بيك يا باشمهندس ✦ أنا NEGM، مساعد أحمد فريد. اسألني عن أعماله، البوت، الموقع، أو السي في.", false)
    }

    private fun addBubble(text: String, mine: Boolean) {
        val bubble = TextView(this).apply {
            this.text = text; textSize = 16f; setLineSpacing(0f, 1.3f)
            setTextColor(if (mine) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                if (mine) setColor(GOLD) else { setColor(CARD); setStroke(dp(1), Color.rgb(90,75,35)) }
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                setMargins(dp(4), dp(5), dp(4), dp(5))
            }
            maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
        }
        chatBox?.addView(bubble)
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun brain(text: String): String {
        val t = text.lowercase()
        return when {
            t.contains("سلام") || t.contains("اهلا") || t.contains("أهلا") || t.contains("هاي") ->
                "أهلاً بيك يا باشمهندس ✦ معاك NEGM، تؤمر بإيه؟"
            t.contains("سي في") || t.contains("cv") || t.contains("سيرة") ->
                "السي في بتاع أحمد فريد موجود في قسم «أعمالي» تحت، تقدر تفتحه PDF على طول."
            t.contains("بوت") ->
                "بوت NEGM ARCHIVE على تليجرام: t.me/data1st_bot — داتا وملفات عمارة الأزهر منظمة للفرق الأربع."
            t.contains("موقع") || t.contains("سايت") ->
                "موقع أحمد الشخصي: negm-arch.github.io/negm-personal"
            t.contains("قناة") || t.contains("قناه") ->
                "قناة إعلانات عمارة الأزهر: t.me/arch_azhar"
            t.contains("اعمال") || t.contains("أعمال") || t.contains("مشاريع") || t.contains("شغل") ->
                "أعمال أحمد ولوحاته في قسم «أعمالي» — فيلا، تصميم، مساقط وواجهات."
            t.contains("مين") || t.contains("احمد") || t.contains("أحمد") ->
                "أحمد فريد (NEGM)، طالب هندسة العمارة بجامعة الأزهر، ليدر الدفعة، وباني بوت NEGM ARCHIVE وموقع القسم التجريبي."
            t.contains("مهم") || t.contains("مهام") ->
                "مهامك لسه بتتظبط في النسخة الجاية، دلوقتي تقدر تكلمني صوت من صفحة المكالمة."
            else -> "وصلتني رسالتك يا باشمهندس ✦ دي نسخة أولى من الشات، وقريب هرد عليك بذكاء كامل."
        }
    }

    private fun replyTo(text: String) {
        uiHandler.postDelayed({ addBubble(brain(text), false) }, 450)
    }

    // ---------- Voice call ----------
    private fun showCall() {
        val p = page().apply { gravity = Gravity.CENTER_HORIZONTAL }
        p.addView(spacer(10))
        p.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_emblem); scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply { gravity = Gravity.CENTER }
        })
        p.addView(spacer(16))
        p.addView(title("مكالمة صوتية مع NEGM"))
        p.addView(spacer(8))
        callStatus = body("دوس على المايك واتكلم، هرد عليك صوت.", 16f, MUTED)
        p.addView(callStatus)
        p.addView(spacer(26))
        p.addView(Button(this).apply {
            text = "🎙"; textSize = 40f; setTextColor(Color.BLACK)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GOLD) }
            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110)).apply { gravity = Gravity.CENTER }
            setOnClickListener { startListening() }
        })
        p.addView(spacer(22))
        p.addView(goldBtn("تشغيل النداء من برا «يا نجم»", false).apply {
            setOnClickListener { requestPermissionsAndStart() }
        })
        content.removeAllViews(); content.addView(scroll(p))
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "negm")
    }

    private var callCandidates: List<SpeechSupport.Candidate> = emptyList()
    private var callCandidateIndex = 0

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            callStatus?.text = "التعرف على الصوت مش متاح. فعّل Google Voice Typing من إعدادات الإدخال الصوتي."; return
        }
        // Wake service holds the mic; stop it so the call can listen.
        stopService(Intent(this, WakeWordService::class.java))
        if (callCandidates.isEmpty()) {
            callCandidates = SpeechSupport.candidates(this); callCandidateIndex = 0
        }
        listenWithCandidate()
    }

    private fun listenWithCandidate() {
        val candidate = callCandidates.getOrNull(callCandidateIndex)
        if (candidate == null) {
            callStatus?.text = "المايك مش قابل العربي على الجهاز ده. افتح إعدادات الإدخال الصوتي، فعّل Google ونزّل اللغة العربية، وبعدين حاول تاني."
            callCandidates = emptyList(); callCandidateIndex = 0
            return
        }
        recognizer?.destroy()
        recognizer = SpeechSupport.createRecognizer(this, candidate)
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                SpeechSupport.saveWorking(this@MainActivity, candidate)
                callStatus?.text = "سامعك… اتكلم 🎙"
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { callStatus?.text = "بفكر…" }
            override fun onError(error: Int) {
                // 12/13 = language not supported/unavailable (Samsung default
                // engine rejects ar-EG): move to the next engine/language
                // instead of retrying the same rejected combination.
                if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                    callCandidateIndex++
                    SpeechSupport.clearWorking(this@MainActivity)
                    callStatus?.text = "بيجرّب محرك صوت تاني…"
                    uiHandler.postDelayed({ listenWithCandidate() }, 800)
                } else {
                    callStatus?.text = "ما سمعتكش كويس (خطأ $error)، دوس وحاول تاني."
                }
            }
            override fun onResults(results: Bundle?) {
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull() ?: ""
                if (heard.isEmpty()) { callStatus?.text = "ما سمعتكش كويس، دوس وحاول تاني."; return }
                val reply = brain(heard)
                callStatus?.text = "قلت: $heard\n\n$reply"
                speak(reply)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val heard = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!heard.isNullOrEmpty()) callStatus?.text = "سامعك: $heard"
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        callStatus?.text = "بيجرّب: ${candidate.label}"
        try {
            recognizer?.startListening(SpeechSupport.recognizerIntent(this, candidate))
        } catch (e: Exception) {
            callCandidateIndex++
            uiHandler.postDelayed({ listenWithCandidate() }, 800)
        }
    }

    // ---------- Works / CV ----------
    private fun showWorks() {
        val p = page()
        p.addView(img(R.drawable.negm_logo_main, 240))
        p.addView(spacer(14))
        p.addView(title("أعمالي ✦"))
        p.addView(spacer(8))
        p.addView(body(
            "أحمد فريد — NEGM\nطالب هندسة العمارة، جامعة الأزهر\nليدر الدفعة • باني بوت NEGM ARCHIVE\nوموقع قسم العمارة التجريبي وموقعه الشخصي",
            16f, MUTED))
        p.addView(spacer(16))
        p.addView(goldBtn("فتح السي في PDF").apply { setOnClickListener { openCv() } })
        p.addView(spacer(10))
        p.addView(goldBtn("موقعي الشخصي", false).apply {
            setOnClickListener { openUrl("https://negm-arch.github.io/negm-personal/") }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("بوت NEGM ARCHIVE", false).apply {
            setOnClickListener { openUrl("https://t.me/data1st_bot") }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("قناة إعلانات عمارة الأزهر", false).apply {
            setOnClickListener { openUrl("https://t.me/arch_azhar") }
        })
        p.addView(spacer(20))
        p.addView(title("معرض اللوحات", 22f))
        p.addView(spacer(12))
        val works = listOf(R.drawable.work_1, R.drawable.work_2, R.drawable.work_3,
            R.drawable.work_4, R.drawable.work_5, R.drawable.work_6,
            R.drawable.work_7, R.drawable.work_8, R.drawable.work_9)
        var i = 0
        while (i < works.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0..1) {
                if (i + j < works.size) {
                    val res = works[i + j]
                    row.addView(ImageView(this).apply {
                        setImageResource(res); scaleType = ImageView.ScaleType.CENTER_CROP
                        background = cardBg()
                        layoutParams = LinearLayout.LayoutParams(0, dp(170), 1f).apply {
                            setMargins(dp(4), dp(4), dp(4), dp(4))
                        }
                        setOnClickListener { showFullImage(res) }
                    })
                }
            }
            p.addView(row); i += 2
        }
        content.removeAllViews(); content.addView(scroll(p))
    }

    private fun showFullImage(res: Int) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(ImageView(this).apply {
            setImageResource(res); scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK); setOnClickListener { dialog.dismiss() }
            layoutParams = ViewGroup.LayoutParams(-1, -1)
        })
        dialog.show()
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { Toast.makeText(this, "مش قادر يفتح اللينك", Toast.LENGTH_SHORT).show() }
    }

    private fun openCv() {
        try {
            val out = File(cacheDir, "ahmed-farid-cv.pdf")
            assets.open("ahmed-farid-cv.pdf").use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            Toast.makeText(this, "مش قادر يفتح السي في", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 7); return }
        startWakeService()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val granted = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        when {
            code == 7 && granted -> startWakeService()
            code == 9 && granted -> startListening()
            !granted -> Toast.makeText(this, "لازم صلاحية المايك عشان يسمعك", Toast.LENGTH_LONG).show()
        }
    }

    private fun startWakeService() {
        val intent = Intent(this, WakeWordService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "NEGM بيسمع… قول يا نجم", Toast.LENGTH_SHORT).show()
    }
}
